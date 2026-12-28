import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import LeafCore

/// A small in-memory Notion for sync tests: pages in one data source, each with top-level blocks. It keeps
/// Notion's own rules where Leaf depends on them: pages of 100, a trashed page takes no edits, a property
/// the database lacks is refused, a block can't be placed after one that is gone, a token can be turned down.
final class FakeNotion: NotionTransport, @unchecked Sendable {
    struct FakeBlock {
        var id: String
        var type: String
        var text: String
        var hasChildren = false
        var bold = false
        var color = "default"
    }
    struct FakePage {
        var id: String
        var title: String
        var type: String
        var edited: String
        var blocks: [FakeBlock]
        var color: String?
        var pinned = false
        var trashed = false
        var created = "2026-11-01T00:00:00.000Z"
    }
    /// What a request meets instead of a plain answer.
    enum Fault {
        case status(Int, retryAfter: Int? = nil)
        /// Never reached Notion.
        case offline
        /// Notion did it, but the answer never came back.
        case answerLost
    }

    private let lock = NSLock()
    private var allPages: [FakePage] = []
    var calls: [String] = []
    private var counter = 0
    var schema: [String: String] = ["Name": "title", "类型": "select", "卡片颜色": "select", "置顶": "checkbox"]
    private var titleName: String { schema.first { $0.value == "title" }!.key }
    /// Tokens Notion takes; nil takes any.
    var tokens: Set<String>?
    /// Looks at each request ("PATCH blocks/x") and its body, and may make it fail.
    var fault: (@Sendable (String, JSON) -> Fault?)?
    /// Runs before a request is answered, with nothing locked: the place to type in the middle of a sync.
    var before: (@Sendable (String) async -> Void)?
    /// Runs once Notion did what was asked and before Leaf hears of it.
    var after: (@Sendable (String) async -> Void)?

    var pages: [FakePage] { lock.withLock { allPages.filter { !$0.trashed } } }
    func page(_ id: String) -> FakePage? { pages.first { $0.id == id } }
    func isTrashed(_ id: String) -> Bool { lock.withLock { allPages.first { $0.id == id }?.trashed == true } }

    func edit(_ id: String, _ change: (inout FakePage) -> Void) {
        lock.withLock {
            guard let i = allPages.firstIndex(where: { $0.id == id }) else { return }
            change(&allPages[i])
            counter += 1
            allPages[i].edited = "2026-11-09T10:\(String(format: "%02d", counter % 60)):00.000Z"
        }
    }

    /// Gone for good, as after emptying the trash or taking the page away from the integration.
    func erase(_ id: String) { lock.withLock { allPages.removeAll { $0.id == id } } }

    func addPage(_ title: String, type: String = "随笔", blocks: [(String, String)] = []) -> String {
        lock.withLock {
            counter += 1
            let id = "page-\(counter)"
            allPages.append(FakePage(id: id, title: title, type: type, edited: "2026-11-08T10:00:0\(counter % 10).000Z", blocks: blocks.map { counter += 1; return FakeBlock(id: "blk-\(counter)", type: $0.0, text: $0.1) }))
            return id
        }
    }

    func send(_ request: URLRequest) async throws -> (Int, Int?, Data) {
        let method = request.httpMethod ?? "GET"
        let path = request.url!.path.replacingOccurrences(of: "/v1/", with: "")
        let what = "\(method) \(path)"
        let body = request.httpBody.flatMap { try? JSONSerialization.jsonObject(with: $0) as? JSON } ?? [:]
        lock.withLock { calls.append(what) }
        await before?(what)
        try Task.checkCancellation()
        let token = (request.value(forHTTPHeaderField: "Authorization") ?? "").replacingOccurrences(of: "Bearer ", with: "")
        if let tokens, !tokens.contains(token) { return (401, nil, Data("{}".utf8)) }
        let fault = fault?(what, body)
        switch fault {
        case .status(let code, let retryAfter): return (code, retryAfter, Data("{}".utf8))
        case .offline: throw URLError(.notConnectedToInternet)
        case .answerLost, nil: break
        }
        let answer = lock.withLock { answer(method, path, body, request) }
        await after?(what)
        if case .answerLost = fault { throw URLError(.timedOut) }
        // As URLSession does: a cancelled task hears nothing, though Notion has done the work.
        if Task.isCancelled { throw URLError(.cancelled) }
        return answer
    }

    private func answer(_ method: String, _ path: String, _ body: JSON, _ request: URLRequest) -> (Int, Int?, Data) {
        let parts = path.split(separator: "/").map(String.init)
        let refused: (Int, Int?, Data) = (400, nil, Data("{}".utf8))
        let missing: (Int, Int?, Data) = (404, nil, Data("{}".utf8))
        func ok(_ json: Any) -> (Int, Int?, Data) { (200, nil, try! JSONSerialization.data(withJSONObject: json)) }
        func blockJSON(_ b: FakeBlock) -> JSON {
            ["object": "block", "id": b.id, "type": b.type, "created_time": "2026-11-08T10:00:00.000Z", "has_children": b.hasChildren,
             b.type: ["rich_text": b.text.isEmpty ? [] : [["type": "text", "plain_text": b.text, "text": ["content": b.text], "annotations": ["bold": b.bold]] as JSON], "color": b.color] as JSON]
        }
        func text(_ value: JSON?) -> String {
            ((value?["rich_text"] as? [JSON]) ?? []).map { ($0["text"] as? JSON)?["content"] as? String ?? "" }.joined()
        }
        func pageJSON(_ p: FakePage) -> JSON {
            ["object": "page", "id": p.id, "in_trash": p.trashed, "last_edited_time": p.edited, "created_time": p.created,
             "parent": ["type": "data_source_id", "data_source_id": "ds"],
             "properties": [titleName: ["type": "title", "title": [["plain_text": p.title]]],
                            "类型": ["type": "select", "select": ["name": p.type]],
                            "卡片颜色": ["type": "select", "select": p.color.map { ["name": $0] as Any } ?? NSNull()],
                            "置顶": ["type": "checkbox", "checkbox": p.pinned]] as JSON]
        }
        /// Notion's paging: up to page_size (100 at most) from start_cursor on.
        func paged(_ all: [JSON], size: Int?, cursor: String?) -> (Int, Int?, Data) {
            let from = cursor.flatMap { Int($0.dropFirst(2)) } ?? 0
            let to = min(all.count, from + min(size ?? 100, 100))
            let more = to < all.count
            return ok(["object": "list", "results": Array(all[min(from, to)..<to]), "has_more": more, "next_cursor": more ? "c-\(to)" as Any : NSNull()])
        }
        func source() -> JSON {
            ["object": "data_source", "id": "ds", "title": [["plain_text": "随笔"]],
             "properties": Dictionary(uniqueKeysWithValues: schema.map { ($0.key, ["id": $0.key, "name": $0.key, "type": $0.value]) })]
        }
        func write(_ props: JSON, _ p: inout FakePage) -> Bool {
            if props.keys.contains(where: { schema[$0] == nil }) { return false }
            if let t = (props[titleName] as? JSON)?["title"] as? [JSON] { p.title = t.compactMap { ($0["text"] as? JSON)?["content"] as? String }.joined() }
            if let c = props["卡片颜色"] as? JSON { p.color = (c["select"] as? JSON)?["name"] as? String }
            if let v = (props["置顶"] as? JSON)?["checkbox"] as? Bool { p.pinned = v }
            if let t = ((props["类型"] as? JSON)?["select"] as? JSON)?["name"] as? String { p.type = t }
            return true
        }
        switch (method, parts.first) {
        case ("GET", "users"):
            return ok(["object": "user", "bot": ["workspace_name": "ws"]])
        case ("POST", "search"):
            return ok(["results": [source()], "has_more": false])
        case ("GET", "data_sources"):
            return ok(source())
        case ("PATCH", "data_sources"):
            for (name, value) in body["properties"] as? JSON ?? [:] { schema[name] = (value as? JSON)?.keys.first }
            return ok(source())
        case ("POST", "pages"):
            counter += 1
            var p = FakePage(id: "page-\(counter)", title: "", type: "随笔", edited: "2026-11-08T11:00:00.000Z", blocks: [])
            // Notion rounds created_time down to the minute.
            p.created = ISO8601DateFormatter().string(from: Date(timeIntervalSince1970: (Date().timeIntervalSince1970 / 60).rounded(.down) * 60))
            guard write(body["properties"] as? JSON ?? [:], &p) else { return refused }
            allPages.append(p)
            return ok(pageJSON(p))
        case ("GET", "pages"):
            return allPages.first { $0.id == parts[1] }.map { ok(pageJSON($0)) } ?? missing
        case ("PATCH", "pages"):
            guard let i = allPages.firstIndex(where: { $0.id == parts[1] }) else { return missing }
            if let trash = body["in_trash"] as? Bool { allPages[i].trashed = trash }
            if allPages[i].trashed { return body["properties"] == nil ? ok(pageJSON(allPages[i])) : refused }
            guard write(body["properties"] as? JSON ?? [:], &allPages[i]) else { return refused }
            return ok(pageJSON(allPages[i]))
        case ("POST", "data_sources"):
            return paged(allPages.filter { !$0.trashed }.map(pageJSON), size: body["page_size"] as? Int, cursor: body["start_cursor"] as? String)
        case ("PATCH", "blocks") where parts.count == 3:
            guard let i = allPages.firstIndex(where: { $0.id == parts[1] }) else { return missing }
            if allPages[i].trashed { return refused }
            var at = allPages[i].blocks.count
            if let pos = body["position"] as? JSON {
                if pos["type"] as? String == "start" { at = 0 }
                if let after = (pos["after_block"] as? JSON)?["id"] as? String {
                    guard let k = allPages[i].blocks.firstIndex(where: { $0.id == after }) else { return refused }
                    at = k + 1
                }
            }
            var created: [JSON] = []
            for child in body["children"] as? [JSON] ?? [] {
                counter += 1
                let type = child["type"] as! String
                let value = child[type] as? JSON
                if ((value?["rich_text"] as? [JSON]) ?? []).contains(where: { (($0["text"] as? JSON)?["content"] as? String ?? "").utf16.count > 2000 }) { return refused }
                let b = FakeBlock(id: "blk-\(counter)", type: type, text: text(value), color: value?["color"] as? String ?? "default")
                allPages[i].blocks.insert(b, at: at)
                at += 1
                created.append(blockJSON(b))
            }
            return ok(["results": created])
        case ("PATCH", "blocks"):
            for i in allPages.indices {
                if let k = allPages[i].blocks.firstIndex(where: { $0.id == parts[1] }) {
                    if allPages[i].trashed { return refused }
                    let type = allPages[i].blocks[k].type
                    guard let value = body[type] as? JSON else { return refused }
                    allPages[i].blocks[k].text = text(value)
                    allPages[i].blocks[k].bold = false
                    return ok(blockJSON(allPages[i].blocks[k]))
                }
            }
            return missing
        case ("DELETE", "blocks"):
            for i in allPages.indices {
                guard let k = allPages[i].blocks.firstIndex(where: { $0.id == parts[1] }) else { continue }
                if allPages[i].trashed { return refused }
                allPages[i].blocks.remove(at: k)
                return ok(["object": "block", "id": parts[1]])
            }
            return missing
        case ("GET", "blocks") where parts.count == 2:
            for p in allPages { if let b = p.blocks.first(where: { $0.id == parts[1] }) { return ok(blockJSON(b)) } }
            return missing
        case ("GET", "blocks"):
            guard let p = allPages.first(where: { $0.id == parts[1] }) else { return missing }
            let query = URLComponents(url: request.url!, resolvingAgainstBaseURL: false)?.queryItems ?? []
            func value(_ name: String) -> String? { query.first { $0.name == name }?.value }
            return paged(p.blocks.map(blockJSON), size: value("page_size").flatMap(Int.init), cursor: value("start_cursor"))
        default:
            return refused
        }
    }
}

struct FixedCredentials: Credentials {
    func token() async -> String? { "ntn_test" }
    func refreshed(stale: String) async throws -> String? { nil }
}
