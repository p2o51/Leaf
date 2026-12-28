import Foundation

/// Where the sync engine gets its token, and a fresh one after Notion answers 401 (OAuth refresh).
/// The Mac app backs it with the Keychain; nothing in LeafCore keeps a secret.
public protocol Credentials: Sendable {
    func token() async -> String?
    /// A token to retry with after [stale] was turned down, or nil (pasted tokens can't be refreshed).
    func refreshed(stale: String) async -> String?
}

public enum SyncStatus: Equatable, Sendable {
    case idle
    case running
    /// Will retry by itself (offline, rate limited).
    case waiting(String)
    /// Needs the person: the token stopped working or the database is no longer shared.
    case needsAttention(String)
}

public enum RunResult: Sendable { case done, retryLater, stopped }

/// Notion's answers that are about one change, not the connection: the rest of the queue still goes out.
private func isRefusal(_ failure: Error) -> Bool {
    (failure as? NotionFailure).map { $0 == .invalidInput || $0 == .notFound } == true
}

/// Moves changes between the local [Store] and Notion, after Android's SyncEngine. Push drains the outbox
/// in order; pull mirrors the wall and the essay rows and never overwrites anything still waiting to go
/// out. A change that can't be sent stays in the outbox, which is also what keeps the pull off it. Bodies
/// are fetched one essay at a time: the open one, when it opens and while it stays open.
public actor SyncEngine {
    let store: Store
    let notion: LeafNotion
    let credentials: Credentials
    let newId: @Sendable () -> String
    let clock: @Sendable () -> Int64
    public private(set) var status: SyncStatus = .idle
    private var onStatus: (@Sendable (SyncStatus) -> Void)?

    public init(store: Store, notion: LeafNotion, credentials: Credentials, clock: @escaping @Sendable () -> Int64 = { Date().millis }, newId: @escaping @Sendable () -> String = { UUID().uuidString.lowercased() }) {
        self.store = store
        self.notion = notion
        self.credentials = credentials
        self.clock = clock
        self.newId = newId
    }

    public func observe(_ f: @escaping @Sendable (SyncStatus) -> Void) { onStatus = f }

    private func set(_ s: SyncStatus) {
        status = s
        onStatus?(s)
    }

    // ---- turns ----

    private var busy = false
    private var queue: [CheckedContinuation<Void, Never>] = []
    private var current: Task<RunResult, Never>?
    private var leaving = 0

    private func takeTurn() async {
        if !busy { busy = true; return }
        await withCheckedContinuation { queue.append($0) }
    }

    private func endTurn() {
        if queue.isEmpty { busy = false } else { queue.removeFirst().resume() }
    }

    /// Push, then (unless [pull] is false) pull the wall and the rows. One run at a time; a run asked for
    /// while one is going waits for it. Cancelling the caller doesn't cut a run short: cut off between
    /// Notion making a page and Leaf hearing its id, it would leave a page nobody knows.
    @discardableResult
    public func run(pull: Bool = true) async -> RunResult {
        await Task {
            await takeTurn()
            defer { endTurn() }
            if leaving > 0 { return .retryLater }
            let work = Task { await sync(pull: pull) }
            current = work
            defer { current = nil }
            return await work.value
        }.value
    }

    /// Runs [change] with no sync under way, for swapping the database underneath. The sync in progress is
    /// cancelled rather than waited for: it can sit in a backoff for minutes, and what it was doing is for
    /// a database Leaf is leaving.
    public func alone<T: Sendable>(_ change: @Sendable () async throws -> T) async rethrows -> T {
        leaving += 1
        current?.cancel()
        await takeTurn()
        defer { leaving -= 1; endTurn() }
        return try await change()
    }

    private func withToken<T>(_ body: (String) async throws -> T) async throws -> T {
        guard let token = await credentials.token() else { throw NotionFailure.unauthorized }
        do {
            return try await body(token)
        } catch NotionFailure.unauthorized {
            guard let fresh = await credentials.refreshed(stale: token) else { throw NotionFailure.unauthorized }
            return try await body(fresh)
        }
    }

    private func sync(pull: Bool) async -> RunResult {
        guard let c = await store.connection else { return .done }
        set(.running)
        do {
            var unsent = 0
            try await withToken { token in
                unsent = try await push(token, c)
                if pull { try await self.pull(token, c) }
            }
            set(unsent == 0 ? .idle : .needsAttention("\(unsent) 处修改没传上去，下次同步再试"))
            return .done
        } catch {
            if Task.isCancelled {
                set(.idle)
                return .retryLater
            }
            switch error as? NotionFailure ?? .unavailable {
            case .rateLimited, .unavailable:
                set(.waiting(NotionFailure.unavailable.message))
                return .retryLater
            case let failure:
                set(.needsAttention(failure.message))
                return .stopped
            }
        }
    }

    // ---- push ----

    /// Sends everything waiting, in order. Returns how many essays and wall lines could not be sent.
    func push(_ token: String, _ c: Connection) async throws -> Int {
        var unsent = Set<String>()
        // A change Notion refuses must not block the queue: it is stepped over and stays in it for the next
        // run. Dropping it would let the next pull write over the words.
        var steppedOver: Int64 = 0
        while let op = await store.nextOp(after: steppedOver) {
            try Task.checkCancellation()
            do {
                try await apply(token, c, op)
                await store.done(op)
            } catch where isRefusal(error) {
                // Only a removal carries nothing the person wrote, so only that may be let go.
                if [.deleteBlock, .deleteEssay].contains(op.kind), op.attempts >= 2 {
                    await store.done(op)
                } else {
                    await store.failedOnce(op.seq)
                    let holder = op.kind == .saveBlock ? await store.essayHolding(block: op.target) : nil
                    unsent.insert(holder ?? op.target)
                    steppedOver = op.seq
                }
            }
        }
        return unsent.count
    }

    private func apply(_ token: String, _ c: Connection, _ op: OutboxOp) async throws {
        switch op.kind {
        case .deleteBlock:
            // Someone put blocks inside it since: deleting it would take their words along. It comes back
            // to the desk, shown, with the next fetch.
            if try await notion.hasChildren(token, op.target) { return }
            try await notion.deleteBlock(token, op.target)
        case .deleteEssay:
            try await notion.trashPage(token, op.target)
        case .saveEssay:
            try await mending(token, c, op.target) { try await self.pushEssay(token, $0, op) }
        case .saveBlock:
            guard let essayId = await store.essayHolding(block: op.target) else { return }
            try await mending(token, c, essayId) { try await self.pushBlock(token, $0, essayId, op.target) }
        case .saveScribble:
            try await pushScribble(token, c, op.target)
        }
    }

    /// Runs [push] and, when Notion refuses, mends what can be mended and tries once more. A page deleted
    /// there meanwhile comes back: between a deletion and words that never got there, the words win. A
    /// field of Leaf's deleted from the database is added again, and a renamed title field is looked up.
    private func mending(_ token: String, _ c: Connection, _ essayId: String, _ push: (Connection) async throws -> Void) async throws {
        do {
            try await push(c)
        } catch where isRefusal(error) {
            var c = c
            let page = await store.essay(essayId)?.pageId
            var state = PageState.here
            if let page { state = try await notion.pageState(token, page, in: c.dataSourceId) }
            switch state {
            case .elsewhere:
                throw error
            case .here:
                let source = try await notion.dataSource(token, c.dataSourceId)
                let renamed = source.titleProperty != nil && source.titleProperty != c.titleProperty
                if !renamed && LeafSchema.missingProperties(source) == nil { throw error }
                if LeafSchema.taken(source).isEmpty { _ = try await notion.ensureSchema(token, source) }
                c.titleProperty = source.titleProperty ?? c.titleProperty
                await store.setTitleProperty(c.titleProperty, in: c.dataSourceId)
            case .trashed:
                try await notion.restorePage(token, page!)
            case .missing:
                // Only when it is really the page: a database no longer shared hides every page.
                _ = try await notion.dataSource(token, c.dataSourceId)
                await store.forgetPage(essayId)
            }
            try await push(c)
        }
    }

    private func now(_ type: String, _ text: String) -> Sent { Sent(type: type, text: text, at: clock()) }

    /// Runs a request that creates something. When Notion clearly said no, nothing was made and the note
    /// that it was asked is taken back; in any other case the note stays for the next try.
    private func creating<T>(_ request: () async throws -> T, takeBack: () async -> Void) async throws -> T {
        do {
            return try await request()
        } catch let failure as NotionFailure where failure != .unavailable && failure != .invalidResponse {
            await takeBack()
            throw failure
        }
    }

    /// The essay's page, created when it has none yet; nil when the essay is gone.
    private func page(_ token: String, _ c: Connection, _ essayId: String) async throws -> String? {
        guard let meta = await store.essay(essayId) else { return nil }
        if let id = meta.pageId { return id }
        var id: String?
        if let sent = meta.sent { id = try await lostPage(token, c, sent) }
        if id == nil {
            await store.sending(essay: essayId, now("page", meta.title))
            id = try await creating({
                try await notion.createPage(token, dataSourceId: c.dataSourceId, titleProperty: c.titleProperty, title: meta.title, type: LeafSchema.typeEssay)
            }, takeBack: { await store.sending(essay: essayId, nil) })
        }
        if await store.link(essay: essayId, page: id!) { return id }
        // Deleted here while it was being created.
        try await notion.trashPage(token, id!)
        return nil
    }

    /// The page an unanswered create may have made: Leaf doesn't know it, it has that title and nothing in
    /// it, and it is about as old.
    private func lostPage(_ token: String, _ c: Connection, _ sent: Sent) async throws -> String? {
        let known = Set(await store.essays.compactMap(\.pageId))
        let margin: Int64 = 10 * 60_000
        for row in try await notion.rows(token, dataSourceId: c.dataSourceId, titleProperty: c.titleProperty)
        where !row.isWall && !known.contains(row.pageId) && row.title == sent.text && (row.createdAt ?? 0) >= sent.at - margin {
            if try await notion.children(token, row.pageId, limit: 1).isEmpty { return row.pageId }
        }
        return nil
    }

    private func pushEssay(_ token: String, _ c: Connection, _ op: OutboxOp) async throws {
        let had = await store.essay(op.target)?.pageId != nil
        guard let page = try await page(token, c, op.target), let meta = await store.essay(op.target) else { return }
        // A page made just now has none of the card's fields yet, whatever this op is about.
        let fields = had ? op.fields ?? [.title, .color, .pinned] : [.title, .color, .pinned]
        try await notion.updateEssay(token, titleProperty: c.titleProperty, pageId: page, title: meta.title, color: meta.color, pinned: meta.pinned, fields: fields)
    }

    private func pushBlock(_ token: String, _ c: Connection, _ essayId: String, _ blockId: String) async throws {
        guard let row = await store.blocks(essayId).first(where: { $0.id == blockId }) else { return }
        let isDivider = row.type == Block.divider
        guard NotionJSON.textTypes.contains(row.type) || isDivider else { return }
        if let known = row.notionId {
            if isDivider || row.fixed { return }
            do {
                try await notion.updateBlock(token, known, NotionJSON.textUpdate(row.type, row.text, row.color))
                return
            } catch where isRefusal(error) {
                guard let page = await store.essay(essayId)?.pageId,
                      try await notion.pageState(token, page, in: c.dataSourceId) != .trashed,
                      try await notion.isGone(token, known) else { throw error }
                // Deleted in Notion while the edit waited here: the words are written again.
                await store.unlink(block: blockId, in: essayId)
            }
        }
        guard let page = try await page(token, c, essayId) else { return }
        if let sent = row.sent, let made = try await lostBlock(token, page, sent) {
            if await !store.link(block: blockId, in: essayId, type: sent.type, to: made) { try await notion.deleteBlock(token, made) }
            // Linked with the words of back then; the ones it has now follow.
            return try await pushBlock(token, c, essayId, blockId)
        }
        let json = isDivider ? NotionJSON.divider() : NotionJSON.textBlock(row.type, row.text, row.color)
        await store.sending(block: blockId, in: essayId, now(row.type, row.text))
        let made = try await creating({ try await append(token, page, essayId, blockId, json) }, takeBack: { await store.sending(block: blockId, in: essayId, nil) })
        // Removed, or restyled into another type, meanwhile: this block has no use, so it goes again.
        if await !store.link(block: blockId, in: essayId, type: row.type, to: made) { try await notion.deleteBlock(token, made) }
    }

    /// Writes a new block after its nearest neighbour Notion has. A neighbour deleted there can't be written
    /// after; the next one up is tried instead, or the new block could never be sent.
    private func append(_ token: String, _ page: String, _ essayId: String, _ blockId: String, _ json: JSON) async throws -> String {
        let all = await store.blocks(essayId)
        guard let position = all.firstIndex(where: { $0.id == blockId }) else { throw NotionFailure.notFound }
        for neighbour in all[..<position].reversed().compactMap(\.notionId) {
            do {
                return try await notion.append(token, page, [json], after: neighbour)[0]
            } catch where isRefusal(error) {
                guard try await notion.isGone(token, neighbour) else { throw error }
            }
        }
        // Nothing synced before it but something after: it is the new first block.
        return try await notion.append(token, page, [json], atStart: all[(position + 1)...].contains { $0.notionId != nil })[0]
    }

    private func lostBlock(_ token: String, _ page: String, _ sent: Sent) async throws -> String? {
        let known = await store.knownBlocks()
        return try await notion.essayBody(token, page).first { !known.contains($0.blockId) && $0.type == sent.type && $0.text == sent.text }?.blockId
    }

    private func pushScribble(_ token: String, _ c: Connection, _ id: String) async throws {
        guard let row = await store.scribble(id) else { return }
        if let block = row.notionId {
            do {
                try await notion.updateBlock(token, block, NotionJSON.textUpdate("paragraph", row.text, row.color))
                return
            } catch where isRefusal(error) {
                guard try await notion.isGone(token, block) else { throw error }
            }
        }
        var made: String?
        if row.sent != nil {
            let known = Set(await store.scribbles.compactMap(\.notionId))
            made = try await notion.wallScribbles(token, c.wallPageId).first { !known.contains($0.blockId) && $0.imageUrl == nil && $0.text == row.text }?.blockId
        }
        if made == nil {
            await store.sending(scribble: id, now("paragraph", row.text))
            made = try await creating({ try await notion.append(token, c.wallPageId, [NotionJSON.textBlock("paragraph", row.text, row.color)])[0] },
                                      takeBack: { await store.sending(scribble: id, nil) })
        }
        if await !store.link(scribble: id, to: made!) { try await notion.deleteBlock(token, made!) }
    }

    // ---- pull ----

    func pull(_ token: String, _ c: Connection) async throws {
        await store.mirrorWall(try await notion.wallScribbles(token, c.wallPageId))
        try await pullEssays(token, c)
    }

    private func pullEssays(_ token: String, _ c: Connection) async throws {
        let rows = try await notion.rows(token, dataSourceId: c.dataSourceId, titleProperty: c.titleProperty)
            .filter { !$0.isWall && $0.pageId != c.wallPageId }
        // Every row shows at once; previews follow, newest first, three at a time.
        let needPreview = await store.mirrorEssays(rows)
        // A page edited while the list was read in parts can slip through between two of them, so a page
        // that isn't in the list is asked for before the copy here goes.
        for meta in await store.missing(from: Set(rows.map(\.pageId))) {
            if try await notion.pageState(token, meta.pageId!, in: c.dataSourceId) != .here { await store.removeEssay(meta.id) }
        }
        for start in stride(from: 0, to: needPreview.count, by: 3) {
            try await withThrowingTaskGroup(of: (String, String).self) { group in
                for meta in needPreview[start..<min(start + 3, needPreview.count)] {
                    group.addTask { [notion] in
                        let blocks = try await notion.children(token, meta.pageId!, limit: 8).compactMap(NotionJSON.bodyBlock)
                        let text = blocks.filter { NotionJSON.textTypes.contains($0.type) }.map(\.text).joined(separator: " ")
                        return (meta.id, String(text.trimmingCharacters(in: .whitespacesAndNewlines).prefix(400)))
                    }
                }
                for try await (id, text) in group { await store.setPreview(id, text) }
            }
        }
    }

    /// Loads one essay's body unless it is loaded already or has edits still waiting to go out.
    public func loadBody(_ essayId: String) async { await fetchBody(essayId, again: false) }

    /// Fetches the open essay's body again, so edits made elsewhere (Notion, the phone) reach this window.
    /// Only that one page, and only while nothing of it waits to go out.
    public func refreshBody(_ essayId: String) async { await fetchBody(essayId, again: true) }

    /// Doesn't wait for its turn behind a run, which can take minutes on a first sync or offline: the store
    /// only takes the fetched body when nothing here changed meanwhile.
    private func fetchBody(_ essayId: String, again: Bool) async {
        // The blocks first: reading them is what finds out that their file is broken.
        let before = await store.blocks(essayId)
        guard await store.connection != nil, let meta = await store.essay(essayId), let page = meta.pageId else { return }
        if meta.bodyLoaded && !again { return }
        if await store.waits(essayId) { return }
        let waiting = await store.pendingTargets()
        guard let remote = try? await withToken({ try await notion.essayBody($0, page) }) else { return }
        // Blocks already known keep their local id, so an edit made from the old list still lands on them.
        let known = Dictionary(before.compactMap { b in b.notionId.map { ($0, b.id) } }, uniquingKeysWith: { a, _ in a })
        // A block deleted here whose deleteBlock hasn't gone out is still in Notion; its op targets the
        // Notion id, so drop it from the fetched body rather than bring it back.
        let fresh = remote.filter { !waiting.contains($0.blockId) }.map { r in
            Block(id: known[r.blockId] ?? newId(), notionId: r.blockId, type: r.type, text: r.text, color: r.color, fixed: r.fixed, url: r.url)
        }
        await store.replaceBodyIfUnchanged(essayId, page: page, expected: before, with: fresh)
    }

    // ---- connecting ----

    /// Step 1: check the token and list the databases shared with it.
    public static func discover(_ notion: LeafNotion, token: String) async throws -> (String, [DataSourceInfo]) {
        let workspace = try await notion.workspaceName(token)
        return (workspace, try await notion.dataSources(token))
    }

    /// Step 2: add missing fields, find the 涂鸦墙 row (or create it). The caller saves the credential,
    /// then hands the result to [Store.connect] and runs a sync.
    public static func connection(_ notion: LeafNotion, token: String, workspace: String, picked: DataSourceInfo) async throws -> Connection {
        let source = try await notion.ensureSchema(token, try await notion.dataSource(token, picked.id))
        guard let title = source.titleProperty else { throw NotionFailure.invalidResponse }
        let wall: String
        if let found = try await notion.rows(token, dataSourceId: source.id, titleProperty: title).filter(\.isWall).min(by: { $0.editedAt < $1.editedAt }) {
            wall = found.pageId
        } else {
            wall = try await notion.createPage(token, dataSourceId: source.id, titleProperty: title, title: LeafSchema.wallTitle, type: LeafSchema.typeWall)
        }
        return Connection(workspace: workspace, dataSourceId: source.id, databaseName: source.name, titleProperty: title, wallPageId: wall)
    }
}
