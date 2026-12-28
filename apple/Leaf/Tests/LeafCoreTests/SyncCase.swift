import XCTest
@testable import LeafCore

/// True the first time it is asked, for faults that happen once.
final class Once: @unchecked Sendable {
    private let lock = NSLock()
    private var done = false
    func first() -> Bool { lock.withLock { defer { done = true }; return !done } }
}

/// A connected library in a throwaway folder, with a fake Notion behind it.
class SyncCase: XCTestCase {
    var dir: URL!
    var fake: FakeNotion!
    var store: Store!
    var sync: SyncEngine!
    var connection: Connection!

    var notion: LeafNotion { notion(fake) }

    func notion(_ transport: NotionTransport) -> LeafNotion {
        LeafNotion(client: NotionClient(transport: transport, base: URL(string: "http://localhost/v1/")!, intervalMillis: 0, backoffMillis: 1))
    }

    override func setUp() async throws {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("leaf-test-\(UUID().uuidString)")
        fake = FakeNotion()
        connection = Connection(workspace: "ws", dataSourceId: "ds", databaseName: "随笔", titleProperty: "Name", wallPageId: fake.addPage("涂鸦墙", type: "涂鸦墙"))
        reopen()
        await store.connect(connection)
    }

    override func tearDown() async throws { try? FileManager.default.removeItem(at: dir) }

    /// Leaf starting again on the same folder: only what reached the disk is left.
    func reopen() {
        store = Store(dir: dir)
        sync = SyncEngine(store: store, notion: notion, credentials: FixedCredentials())
    }

    /// An essay from Notion with its body loaded. Returns its page and its local id.
    func pulled(_ words: String...) async -> (page: String, id: String) {
        let page = fake.addPage("文", blocks: words.map { ("paragraph", $0) })
        await sync.run()
        let id = await store.essays.first { $0.pageId == page }!.id
        await sync.loadBody(id)
        return (page, id)
    }

    /// Changes one block's words the way the desk's write does.
    func edit(_ id: String, _ index: Int = 0, to text: String) async {
        var blocks = await store.blocks(id)
        blocks[index].text = text
        await store.updateEssay(id, title: "文", blocks: blocks)
    }

    func newEssay(_ title: String, _ words: String...) async -> String {
        let id = await store.newEssay().id
        await store.updateEssay(id, title: title, blocks: words.map { Block(id: UUID().uuidString, text: $0) })
        return id
    }

    func words(_ id: String) async -> [String] { await store.blocks(id).map(\.text) }
    func remote(_ page: String) -> [String]? { fake.page(page)?.blocks.map(\.text) }
}
