import Foundation

/// Leaf's local library on this Mac: every essay's card, each essay's body, the wall, and the queue of
/// changes waiting for Notion. Local first: the editor writes here and never waits on the network.
///
/// Plain JSON files under one folder (index.json, bodies/<id>.json, origins/<id>.txt), written
/// atomically, the index (with the queue) always before the bodies: a crash in between leaves at worst an
/// op with nothing to send, never words nobody will send. A file that can't be read is moved into
/// broken-<time>/ rather than written over, see [recover]. Leaf's library is hundreds of essays, not
/// millions, and files keep the store free of dependencies and readable when something goes wrong. An
/// actor, so every read-check-write (like [replaceBodyIfUnchanged]) is one step typing can't slip into.
public actor Store {
    struct Index: Codable {
        var essays: [EssayMeta] = []
        var scribbles: [Scribble] = []
        var outbox: [OutboxOp] = []
        var nextSeq: Int64 = 1
        var connection: Connection?
    }

    let dir: URL
    private var index = Index()
    private var bodies: [String: [Block]] = [:]
    private let clock: @Sendable () -> Int64
    private let newId: @Sendable () -> String
    private var listeners: [UUID: @Sendable () -> Void] = [:]

    public init(dir: URL, clock: @escaping @Sendable () -> Int64 = { Date().millis }, newId: @escaping @Sendable () -> String = { UUID().uuidString.lowercased() }) {
        self.dir = dir
        self.clock = clock
        self.newId = newId
        let fm = FileManager.default
        try? fm.createDirectory(at: dir.appendingPathComponent("bodies"), withIntermediateDirectories: true)
        try? fm.createDirectory(at: dir.appendingPathComponent("origins"), withIntermediateDirectories: true)
        let url = dir.appendingPathComponent("index.json")
        let last = dir.appendingPathComponent("index.previous.json")
        let data = try? Data(contentsOf: url)
        if let data, let loaded = try? JSONDecoder().decode(Index.self, from: data) {
            index = loaded
            // New essays left empty when Leaf was quit with one open.
            index.essays.removeAll { Self.untouched($0) }
            // The last index known to read back, for the day this one doesn't.
            try? data.write(to: last, options: .atomic)
        } else if fm.fileExists(atPath: url.path) || fm.fileExists(atPath: last.path) {
            let (found, safe) = Self.recover(dir, now: clock())
            index = found
            frozen = !safe
            problem = safe ? Self.recoveredMessage : Self.notSavedMessage
        }
    }

    static let recoveredMessage = "本地目录文件坏了，已从备份找回；坏掉的那份留在 Leaf 文件夹里"
    static let notSavedMessage = "写不进这台 Mac 的磁盘，刚写的还没存下来"

    /// Something about the files on this Mac the person should know, or nil.
    public private(set) var problem: String?
    /// The broken index could not be moved aside, so nothing may be written over it.
    private var frozen = false

    /// The index can't be read: put it aside, go back to the one from Leaf's last start, and pick up what
    /// that one doesn't know from the bodies, which each have their own file. Notion fills in the rest.
    /// False when the broken file could not be put aside.
    private static func recover(_ dir: URL, now: Int64) -> (Index, Bool) {
        let fm = FileManager.default
        let url = dir.appendingPathComponent("index.json")
        let last = dir.appendingPathComponent("index.previous.json")
        if fm.fileExists(atPath: url.path) {
            guard setAside(url, in: dir, now: now) else { return (Index(), false) }
        }
        var index = (try? Data(contentsOf: last)).flatMap { try? JSONDecoder().decode(Index.self, from: $0) } ?? Index()
        let since = written(last)
        func queue(_ kind: OutboxOp.Kind, _ target: String) {
            guard index.connection != nil, !index.outbox.contains(where: { $0.kind == kind && $0.target == target }) else { return }
            index.outbox.append(OutboxOp(seq: index.nextSeq, kind: kind, target: target))
            index.nextSeq += 1
        }
        let files = (try? fm.contentsOfDirectory(at: dir.appendingPathComponent("bodies"), includingPropertiesForKeys: nil)) ?? []
        for file in files.sorted(by: { $0.path < $1.path }) where file.pathExtension == "json" {
            guard var blocks = (try? Data(contentsOf: file)).flatMap({ try? JSONDecoder().decode([Block].self, from: $0) }) else { continue }
            let id = file.deletingPathExtension().lastPathComponent
            let worded = blocks.filter { NotionJSON.textTypes.contains($0.type) && !$0.fixed && !$0.text.isEmpty }
            if index.essays.contains(where: { safe($0.id) == id }) {
                // Written since that index: its ops are lost with the broken one, so all its words go again.
                if written(file) > since { worded.forEach { queue(.saveBlock, $0.id) } }
            } else if worded.contains(where: { $0.notionId == nil }) {
                // Words Notion never got, in an essay only the broken index knew.
                for i in blocks.indices { blocks[i].notionId = nil }
                guard let data = try? JSONEncoder().encode(blocks), (try? data.write(to: file, options: .atomic)) != nil else { continue }
                index.essays.insert(EssayMeta(id: id, title: "找回的随笔", editedAt: now, createdAt: now - 1, preview: preview(blocks), bodyLoaded: true), at: 0)
                queue(.saveEssay, id)
                worded.forEach { queue(.saveBlock, $0.id) }
            }
        }
        return (index, true)
    }

    private static func written(_ url: URL) -> Date {
        (try? FileManager.default.attributesOfItem(atPath: url.path)[.modificationDate] as? Date) ?? .distantPast
    }

    @discardableResult
    private static func setAside(_ url: URL, in dir: URL, now: Int64) -> Bool {
        let folder = dir.appendingPathComponent("broken-\(now)")
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return (try? FileManager.default.moveItem(at: url, to: folder.appendingPathComponent(url.lastPathComponent))) != nil
    }

    /// Called after every change, off the actor; the app reloads what it shows.
    @discardableResult
    public func observe(_ listener: @escaping @Sendable () -> Void) -> UUID {
        let id = UUID()
        listeners[id] = listener
        return id
    }

    private func changed() {
        save()
        for l in listeners.values { l() }
    }

    /// The index first, then the bodies it speaks of. What can't be written stays due and is tried again
    /// with the next change; meanwhile [problem] says so.
    private func save() {
        if frozen { return }
        var ok = (try? JSONEncoder().encode(index).write(to: dir.appendingPathComponent("index.json"), options: .atomic)) != nil
        for id in unwritten {
            guard let blocks = bodies[id] else { unwritten.remove(id); continue }
            if (try? JSONEncoder().encode(blocks).write(to: bodyURL(id), options: .atomic)) != nil {
                unwritten.remove(id)
            } else {
                ok = false
            }
        }
        if !ok { problem = Self.notSavedMessage } else if problem == Self.notSavedMessage { problem = nil }
    }

    /// Bodies changed in memory and not yet in their files.
    private var unwritten: Set<String> = []

    private func bodyURL(_ id: String) -> URL {
        dir.appendingPathComponent("bodies").appendingPathComponent(Self.safe(id) + ".json")
    }

    static func safe(_ id: String) -> String {
        String(id.map { $0.isLetter || $0.isNumber || $0 == "-" || $0 == "_" ? $0 : "_" })
    }

    // ---- reads ----

    public var connection: Connection? { index.connection }
    public var essays: [EssayMeta] { index.essays }
    public var scribbles: [Scribble] { index.scribbles }
    public var outbox: [OutboxOp] { index.outbox }

    public func essay(_ id: String) -> EssayMeta? { index.essays.first { $0.id == id } }

    /// An essay's title and blocks in one step, so a desk never shows one of them older than the other.
    public func page(_ essayId: String) -> (title: String, blocks: [Block], bodyLoaded: Bool)? {
        let list = blocks(essayId)
        return essay(essayId).map { ($0.title, list, $0.bodyLoaded || $0.pageId == nil) }
    }

    public func blocks(_ essayId: String) -> [Block] {
        if let cached = bodies[essayId] { return cached }
        let url = bodyURL(essayId)
        if let loaded = (try? Data(contentsOf: url)).flatMap({ try? JSONDecoder().decode([Block].self, from: $0) }) {
            bodies[essayId] = loaded
            return loaded
        }
        if FileManager.default.fileExists(atPath: url.path) {
            // Unreadable is not empty: keep the file, and have Notion's copy fetched again.
            Self.setAside(url, in: dir, now: clock())
            if var meta = essay(essayId) {
                meta.bodyLoaded = false
                replaceMeta(meta)
            }
            problem = Self.recoveredMessage
        }
        bodies[essayId] = []
        return []
    }

    /// Changes the body in memory; [save] (or [changed]) puts it on the disk, after the index.
    private func setBlocks(_ essayId: String, _ blocks: [Block]) {
        bodies[essayId] = blocks
        unwritten.insert(essayId)
    }

    private func dropBody(_ essayId: String) {
        bodies[essayId] = nil
        unwritten.remove(essayId)
        try? FileManager.default.removeItem(at: bodyURL(essayId))
        try? FileManager.default.removeItem(at: originsURL(essayId))
    }

    /// Every target with a change still waiting: local ids and, for deletes, Notion ids.
    public func pendingTargets() -> Set<String> { Set(index.outbox.map(\.target)) }

    // ---- writes from the app ----

    public func newEssay() -> EssayMeta {
        let now = clock()
        let meta = EssayMeta(id: newId(), editedAt: now, createdAt: now, bodyLoaded: true)
        index.essays.insert(meta, at: 0)
        setBlocks(meta.id, [])
        // Nothing for Notion yet: its page is made with the first thing written or chosen.
        changed()
        return meta
    }

    /// As ⌘N left it: nothing written or chosen, ever (each change moves editedAt).
    private static func untouched(_ meta: EssayMeta) -> Bool {
        meta.pageId == nil && meta.sent == nil && meta.createdAt == meta.editedAt && meta.title.isEmpty && meta.preview.isEmpty
            && meta.color == .default && !meta.pinned
    }

    /// Drops a new essay nobody wrote in, when its desk is left.
    public func discardIfUntouched(_ essayId: String) {
        guard let meta = essay(essayId), Self.untouched(meta), blocks(essayId).isEmpty else { return }
        // Should a last word still arrive from its desk, the essay is back.
        letGo[essayId] = (meta, [])
        index.essays.removeAll { $0.id == essayId }
        dropBody(essayId)
        changed()
    }

    /// Writes the essay's card fields and body; nil leaves a field alone. [base] is what the editor had been
    /// showing: only blocks that differ from it are the writer's changes, so an editor holding an older copy
    /// (Notion's news not taken in yet, a second window) never puts its old words back over newer ones.
    /// Blocks it doesn't mention stay; only the ones in [gone] are removed.
    public func updateEssay(_ essayId: String, title: String? = nil, color: NotionColor? = nil, pinned: Bool? = nil, blocks: [Block]? = nil, base: [Block]? = nil, gone: Set<String> = []) {
        let body = blocks.map { merge(essayId, $0, base: base, gone: gone) }
        if essay(essayId) == nil, let kept = letGo[essayId], title != nil || body.map({ !$0.sends.isEmpty }) == true {
            // Deleted in Notion while it was being written in: the words win, so it stays, page and all, and
            // sending it brings the page back.
            letGo[essayId] = nil
            replaceMeta(kept.meta)
            setBlocks(essayId, kept.blocks)
            return updateEssay(essayId, title: title, color: color, pinned: pinned, blocks: blocks, base: base, gone: gone)
        }
        guard var meta = essay(essayId) else { return }
        var fields = Set<EssayField>()
        if let title, meta.title != title { meta.title = title; fields.insert(.title) }
        if let color, meta.color != color { meta.color = color; fields.insert(.color) }
        if let pinned, meta.pinned != pinned { meta.pinned = pinned; fields.insert(.pinned) }
        if !fields.isEmpty { queue(.saveEssay, essayId, fields) }
        let wrote = body.map { !$0.sends.isEmpty || !$0.removed.isEmpty } == true
        if let body, wrote {
            setBlocks(essayId, body.blocks)
            meta.preview = Self.preview(body.blocks)
            // New blocks before the deletions, so a restyled paragraph is never missing from Notion.
            body.sends.forEach { queue(.saveBlock, $0) }
            body.deletes.forEach { queue(.deleteBlock, $0) }
        }
        if fields.isEmpty && !wrote { return }
        meta.editedAt = clock()
        replaceMeta(meta)
        changed()
    }

    private struct Merged {
        var blocks: [Block] = []
        /// Local ids to send, local ids removed, Notion ids to delete.
        var sends: [String] = []
        var removed: Set<String> = []
        var deletes: [String] = []
    }

    private func merge(_ essayId: String, _ rows: [Block], base: [Block]?, gone: Set<String>) -> Merged {
        let stored = blocks(essayId)
        let old = Dictionary(stored.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        let seen = Dictionary((base ?? []).map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        var out = Merged()
        for block in rows {
            let touched = seen[block.id].map { !$0.sameContent(block) } ?? true
            var row = block
            // The stored block is the authority on where it lives in Notion, even when that is nowhere yet:
            // a restyle cleared its id, and the editor's older copy must not bring it back.
            row.notionId = nil
            row.sent = nil
            if let before = old[block.id] {
                if !touched || before.sameContent(block) { out.blocks.append(before); continue }
                row.url = before.url
                row.sent = before.sent
                row.notionId = before.notionId
                if before.type != row.type, let notionId = before.notionId {
                    // Notion can't change a block's type in place: it goes out as a new block in the same
                    // spot, and the old one is deleted.
                    row.notionId = nil
                    out.deletes.append(notionId)
                }
            } else if !touched {
                // Deleted elsewhere, and not written in here.
                continue
            }
            out.blocks.append(row)
            out.sends.append(row.id)
        }
        for id in gone {
            guard let block = old[id] else { continue }
            // Deleted here as it used to be, but newer words arrived in it: those stay.
            if let was = seen[id], !was.sameContent(block) { continue }
            out.removed.insert(id)
            if let notionId = block.notionId { out.deletes.append(notionId) }
        }
        // Blocks the editor never saw (fetched meanwhile, say) stay after the one that preceded them, or at
        // their old index.
        let placed = Set(rows.map(\.id)).union(out.removed)
        for (i, block) in stored.enumerated() where !placed.contains(block.id) {
            if i > 0, let at = out.blocks.firstIndex(where: { $0.id == stored[i - 1].id }) {
                out.blocks.insert(block, at: at + 1)
            } else {
                out.blocks.insert(block, at: min(i, out.blocks.count))
            }
        }
        return out
    }

    /// Essays that went because Notion deleted them, for a desk that still has one open and is written in.
    private var letGo: [String: (meta: EssayMeta, blocks: [Block])] = [:]

    public func removeBlocks(_ essayId: String, _ ids: Set<String>) {
        let current = blocks(essayId)
        let gone = current.filter { ids.contains($0.id) }
        if gone.isEmpty { return }
        setBlocks(essayId, current.filter { !ids.contains($0.id) })
        if var meta = essay(essayId) {
            meta.editedAt = clock()
            meta.preview = Self.preview(blocks(essayId))
            replaceMeta(meta)
        }
        for b in gone { if let n = b.notionId { queue(.deleteBlock, n) } }
        changed()
    }

    public func deleteEssay(_ essayId: String) {
        letGo[essayId] = nil
        guard let meta = essay(essayId) else { return }
        index.essays.removeAll { $0.id == essayId }
        index.outbox.removeAll { $0.target == essayId && $0.kind == .saveEssay }
        let blockIds = Set(blocks(essayId).map(\.id))
        index.outbox.removeAll { $0.kind == .saveBlock && blockIds.contains($0.target) }
        dropBody(essayId)
        if let page = meta.pageId { queue(.deleteEssay, page) }
        changed()
    }

    /// Puts an essay into the library as it is, without queueing anything: for sample data (the screenshot
    /// run) only. Real essays come from [newEssay] or from Notion.
    public func seed(_ meta: EssayMeta, blocks: [Block]) {
        replaceMeta(meta)
        setBlocks(meta.id, blocks)
        changed()
    }

    public func addScribble(_ text: String, color: NotionColor) -> Scribble {
        let s = Scribble(id: newId(), text: text, color: color, createdAt: clock())
        index.scribbles.insert(s, at: 0)
        queue(.saveScribble, s.id)
        changed()
        return s
    }

    // ---- 来源 marks (this Mac only) ----

    private func originsURL(_ id: String) -> URL {
        dir.appendingPathComponent("origins").appendingPathComponent(Self.safe(id) + ".txt")
    }

    public func origins(_ essayId: String) -> [String: [OriginSpan]] {
        (try? String(contentsOf: originsURL(essayId), encoding: .utf8)).map(DeskOrigins.decode) ?? [:]
    }

    public func saveOrigins(_ essayId: String, _ spans: [String: [OriginSpan]]) {
        if essay(essayId) == nil { return }
        try? DeskOrigins.encode(spans).write(to: originsURL(essayId), atomically: true, encoding: .utf8)
    }

    // ---- outbox ----

    private func queue(_ kind: OutboxOp.Kind, _ target: String, _ fields: Set<EssayField>? = nil) {
        guard index.connection != nil else { return }
        if let i = index.outbox.firstIndex(where: { $0.kind == kind && $0.target == target }) {
            // One op per target is enough, but a push that is out with the older words must not take it off.
            index.outbox[i].rev = (index.outbox[i].rev ?? 0) + 1
            index.outbox[i].fields = fields.flatMap { index.outbox[i].fields?.union($0) }
            return
        }
        var op = OutboxOp(seq: index.nextSeq, kind: kind, target: target)
        op.fields = fields
        index.outbox.append(op)
        index.nextSeq += 1
    }

    /// The first op after [seq]; the push steps over what Notion refuses.
    func nextOp(after seq: Int64) -> OutboxOp? { index.outbox.first { $0.seq > seq } }

    /// Takes [op] off the queue, unless its target changed since [op] was read: then it goes out again.
    func done(_ op: OutboxOp) {
        guard let i = index.outbox.firstIndex(where: { $0.seq == op.seq }), index.outbox[i].rev == op.rev else { return }
        index.outbox.remove(at: i)
        changed()
    }

    func failedOnce(_ seq: Int64) {
        if let i = index.outbox.firstIndex(where: { $0.seq == seq }) {
            index.outbox[i].attempts += 1
            save()
        }
    }

    /// Whether anything of this essay, its card or a block, waits to go out.
    func waits(_ essayId: String) -> Bool {
        if index.outbox.isEmpty { return false }
        let targets = pendingTargets()
        return targets.contains(essayId) || blocks(essayId).contains { targets.contains($0.id) }
    }

    // ---- writes from sync ----

    func replaceMeta(_ meta: EssayMeta) {
        if let i = index.essays.firstIndex(where: { $0.id == meta.id }) {
            index.essays[i] = meta
        } else {
            index.essays.append(meta)
        }
    }

    /// The card's words before the body is loaded; an essay written in meanwhile knows better.
    func setPreview(_ essayId: String, _ text: String) {
        guard var meta = essay(essayId), !meta.bodyLoaded, !waits(essayId), meta.preview != text else { return }
        meta.preview = text
        replaceMeta(meta)
        changed()
    }

    /// Remembers what is about to be created, on the disk, before Notion is asked to; nil once Notion said no.
    func sending(essay id: String, _ sent: Sent?) {
        guard var meta = essay(id) else { return }
        meta.sent = sent
        replaceMeta(meta)
        save()
    }

    func sending(block id: String, in essayId: String, _ sent: Sent?) {
        var list = blocks(essayId)
        guard let i = list.firstIndex(where: { $0.id == id }) else { return }
        list[i].sent = sent
        setBlocks(essayId, list)
        save()
    }

    func sending(scribble id: String, _ sent: Sent?) {
        guard let i = index.scribbles.firstIndex(where: { $0.id == id }) else { return }
        index.scribbles[i].sent = sent
        save()
    }

    // Each link ties a row to what Notion made for it without writing the row back, so words typed while
    // the call was out survive. False when the row is gone (or restyled) and the new thing has no owner.

    func link(essay id: String, page: String) -> Bool {
        guard var meta = essay(id) else { return false }
        meta.pageId = page
        meta.sent = nil
        replaceMeta(meta)
        changed()
        return true
    }

    func link(block id: String, in essayId: String, type: String, to notionId: String) -> Bool {
        var list = blocks(essayId)
        guard let i = list.firstIndex(where: { $0.id == id }) else { return false }
        list[i].sent = nil
        let fits = list[i].type == type
        if fits { list[i].notionId = notionId }
        setBlocks(essayId, list)
        save()
        return fits
    }

    func link(scribble id: String, to notionId: String) -> Bool {
        guard let i = index.scribbles.firstIndex(where: { $0.id == id }) else { return false }
        index.scribbles[i].notionId = notionId
        index.scribbles[i].sent = nil
        changed()
        return true
    }

    /// The block was deleted in Notion while newer words waited here: it is made again.
    func unlink(block id: String, in essayId: String) {
        var list = blocks(essayId)
        guard let i = list.firstIndex(where: { $0.id == id }) else { return }
        list[i].notionId = nil
        setBlocks(essayId, list)
        save()
    }

    /// The database's title field got another name in Notion.
    func setTitleProperty(_ name: String, in dataSourceId: String) {
        guard index.connection?.dataSourceId == dataSourceId, index.connection?.titleProperty != name else { return }
        index.connection?.titleProperty = name
        changed()
    }

    /// The page is gone from Notion for good while unsent words wait here: the essay goes up as a new one.
    func forgetPage(_ essayId: String) {
        guard var meta = essay(essayId) else { return }
        meta.pageId = nil
        replaceMeta(meta)
        var list = blocks(essayId)
        for i in list.indices { list[i].notionId = nil }
        setBlocks(essayId, list)
        queueWhole(essayId)
        changed()
    }

    private static func sendable(_ block: Block) -> Bool {
        NotionJSON.textTypes.contains(block.type) || block.type == Block.divider
    }

    private func queueWhole(_ essayId: String) {
        queue(.saveEssay, essayId)
        for block in blocks(essayId) where Self.sendable(block) { queue(.saveBlock, block.id) }
    }

    /// Every Notion block some essay here holds, or is about to delete.
    func knownBlocks() -> Set<String> {
        pendingTargets().union(index.essays.flatMap { blocks($0.id).compactMap(\.notionId) })
    }

    func essayHolding(block blockId: String) -> String? {
        for meta in index.essays where blocks(meta.id).contains(where: { $0.id == blockId }) { return meta.id }
        return nil
    }

    /// Essays whose page Notion's list no longer has and that hold nothing unsent.
    func missing(from pages: Set<String>) -> [EssayMeta] {
        index.essays.filter { $0.pageId.map { !pages.contains($0) } == true && !waits($0.id) }
    }

    /// Lets go of an essay deleted in Notion, unless something was written in it since.
    func removeEssay(_ id: String) {
        if waits(id) { return }
        if let meta = essay(id) { letGo[id] = (meta, blocks(id)) }
        index.essays.removeAll { $0.id == id }
        dropBody(id)
        changed()
    }

    func scribble(_ id: String) -> Scribble? { index.scribbles.first { $0.id == id } }

    /// The wall as Notion has it, in one step, so a line added here meanwhile stays.
    func mirrorWall(_ remote: [RemoteScribble]) {
        let local = index.scribbles
        let waiting = pendingTargets()
        let byBlock = Dictionary(local.compactMap { s in s.notionId.map { ($0, s) } }, uniquingKeysWith: { a, _ in a })
        var out: [Scribble] = remote.map { r in
            guard var s = byBlock[r.blockId] else {
                return Scribble(id: newId(), notionId: r.blockId, text: r.text, color: r.color, createdAt: r.createdAt, imageUrl: r.imageUrl)
            }
            if waiting.contains(s.id) { return s }
            s.text = r.text
            s.color = r.color
            s.imageUrl = r.imageUrl ?? s.imageUrl
            return s
        }
        // Written here and not yet in Notion: keep them.
        out += local.filter { $0.notionId == nil || (waiting.contains($0.id) && !remote.map(\.blockId).contains($0.notionId!)) }
        out.sort { $0.createdAt > $1.createdAt }
        if out == local { return }
        index.scribbles = out
        changed()
    }

    /// The essay cards as Notion has them, in one step; an essay with anything unsent is left alone.
    /// Returns the essays whose preview has to be fetched, in Notion's order.
    func mirrorEssays(_ rows: [RemoteRow]) -> [EssayMeta] {
        let waiting = pendingTargets()
        let byPage = Dictionary(index.essays.compactMap { e in e.pageId.map { ($0, e) } }, uniquingKeysWith: { a, _ in a })
        var needPreview: [EssayMeta] = []
        for r in rows {
            // Deleted here and not yet trashed in Notion: pulling it back would undo the delete.
            if waiting.contains(r.pageId) { continue }
            let mine = byPage[r.pageId]
            if let mine, waits(mine.id) { continue }
            let changed = mine == nil || mine!.editedAt != r.editedAt
            let meta = EssayMeta(
                id: mine?.id ?? newId(), pageId: r.pageId, title: r.title, color: r.color, pinned: r.pinned,
                editedAt: r.editedAt, createdAt: r.createdAt ?? mine?.createdAt, tags: r.tags,
                preview: mine?.preview ?? "", bodyLoaded: mine?.bodyLoaded == true && !changed, coverUrl: r.coverUrl
            )
            replaceMeta(meta)
            if changed || (meta.preview.isEmpty && !meta.bodyLoaded) { needPreview.append(meta) }
        }
        if !rows.isEmpty { changed() }
        return needPreview
    }

    /// Replaces the body with what Notion has, unless it changed since [expected] was read or something of
    /// it waits to go out: typing during the fetch wins over the fetched body.
    @discardableResult
    func replaceBodyIfUnchanged(_ essayId: String, page: String, expected: [Block], with fresh: [Block]) -> Bool {
        guard var meta = essay(essayId), meta.pageId == page, blocks(essayId) == expected, !waits(essayId) else { return false }
        let unsent = expected.filter { $0.notionId == nil && Self.sendable($0) }
        if !unsent.isEmpty {
            // Words Notion never got and nobody queued (their op was lost): send them, don't drop them.
            unsent.forEach { queue(.saveBlock, $0.id) }
            changed()
            return false
        }
        let preview = Self.preview(fresh)
        if meta.bodyLoaded, meta.preview == preview, fresh == expected { return true }
        setBlocks(essayId, fresh)
        meta.bodyLoaded = true
        meta.preview = preview
        replaceMeta(meta)
        changed()
        return true
    }

    /// How many essays, wall lines and deletions Notion does not have yet.
    public func unsentCount() -> Int {
        let holders = Dictionary(index.outbox.isEmpty ? [] : index.essays.flatMap { e in blocks(e.id).map { ($0.id, e.id) } }, uniquingKeysWith: { a, _ in a })
        return Set(index.outbox.compactMap { op in
            switch op.kind {
            case .saveBlock: return holders[op.target]
            case .saveEssay: return essay(op.target)?.id
            case .saveScribble: return scribble(op.target)?.id
            case .deleteBlock, .deleteEssay: return op.target
            }
        }).count
    }

    /// Points the library at a database. Signing in again to the one it has keeps everything here, and what
    /// waits goes on waiting. Connecting for the first time queues what was written before. Moving to
    /// another database drops the old one's copy; changes that never reached it need the person's word
    /// first ([unsent]). Returns 0 once connected, or how many changes that is about, with nothing changed.
    @discardableResult
    public func connect(_ connection: Connection, unsent: Unsent? = nil) -> Int {
        let old = index.connection
        if old?.dataSourceId == connection.dataSourceId {
            index.connection = connection
            changed()
            return 0
        }
        if old == nil {
            index.connection = connection
            for note in index.scribbles where note.notionId == nil { queue(.saveScribble, note.id) }
            for meta in index.essays where meta.pageId == nil && !Self.untouched(meta) { queueWhole(meta.id) }
            changed()
            return 0
        }
        if unsent != .carry {
            var agreed = 0
            if case .discard(let count) = unsent { agreed = count }
            let count = unsentCount()
            if count > agreed { return count }
        }
        let waiting = pendingTargets()
        let notes = unsent == .carry ? index.scribbles.filter { waiting.contains($0.id) } : []
        let essays = unsent == .carry ? index.essays.filter { waits($0.id) } : []
        let before = index.essays
        var next = Index(connection: connection)
        next.nextSeq = index.nextSeq
        // Old page and block ids mean nothing in the new database. The bodies go into new files under new
        // ids, so that dying halfway leaves either the old library or the new one, never a mix.
        next.scribbles = notes.map { var s = $0; s.notionId = nil; s.sent = nil; return s }
        var moved: [String: [Block]] = [:]
        var spans: [String: [String: [OriginSpan]]] = [:]
        for var meta in essays {
            let list = blocks(meta.id).map { var b = $0; b.notionId = nil; b.sent = nil; return b }
            let marks = origins(meta.id)
            meta.id = newId()
            spans[meta.id] = marks
            meta.pageId = nil
            meta.sent = nil
            meta.bodyLoaded = true
            moved[meta.id] = list
            next.essays.append(meta)
        }
        index = next
        letGo = [:]
        for (id, list) in moved { setBlocks(id, list) }
        for note in index.scribbles { queue(.saveScribble, note.id) }
        for meta in index.essays { queueWhole(meta.id) }
        changed()
        for (id, marks) in spans where !marks.isEmpty { saveOrigins(id, marks) }
        for meta in before { dropBody(meta.id) }
        return 0
    }

    /// Forgets the connection and every local copy; Notion keeps everything. When more than [confirmed]
    /// unsent changes would go with them it does nothing and returns how many there are.
    @discardableResult
    public func disconnect(confirmed: Int = 0) -> Int {
        let count = unsentCount()
        if count > confirmed { return count }
        let before = index.essays
        index = Index(nextSeq: index.nextSeq)
        letGo = [:]
        changed()
        for meta in before { dropBody(meta.id) }
        return 0
    }

    static func preview(_ blocks: [Block]) -> String {
        String(blocks.filter { DeskText.editableTypes.contains($0.type) }.map(\.text).joined(separator: " ")
            .trimmingCharacters(in: .whitespacesAndNewlines).prefix(400))
    }
}
