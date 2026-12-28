import AppKit
import XCTest
@testable import LeafCore
@testable import LeafMac

/// The desk itself: a real text view (in a window that is never shown), typed into while things happen
/// around it. The library is a throwaway folder and the login is only in memory.
@MainActor
final class DeskTests: XCTestCase {
    private var dir: URL!
    private var fake: FakeNotion!
    private var model: AppModel!
    private var windows: [NSWindow] = []

    override func setUp() async throws {
        _ = NSApplication.shared
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("leaf-desk-\(UUID().uuidString)")
        fake = FakeNotion()
        let notion = LeafNotion(client: NotionClient(transport: fake, base: URL(string: "http://localhost/v1/")!, intervalMillis: 0, backoffMillis: 1))
        var home = LeafHome.separate(dir)
        home.vault = MemoryVault(.integration("ntn_test"))
        model = AppModel(home: home, notion: notion)
        let wall = fake.addPage("涂鸦墙", type: "涂鸦墙")
        await model.store.connect(Connection(workspace: "ws", dataSourceId: "ds", databaseName: "随笔", titleProperty: "Name", wallPageId: wall))
        await model.reload()
    }

    override func tearDown() async throws {
        windows = []
        model = nil
        try? FileManager.default.removeItem(at: dir)
    }

    private func desk(_ id: String) async -> DeskController {
        let desk = DeskController(model: model)
        let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 800, height: 600), styleMask: [.titled], backing: .buffered, defer: true)
        window.isReleasedWhenClosed = false
        window.contentView = desk.scrollView
        windows.append(window)
        model.selected = id
        await desk.open(id)
        return desk
    }

    private func pulled(_ words: String...) async -> (page: String, id: String) {
        let page = fake.addPage("文", blocks: words.map { ("paragraph", $0) })
        await model.sync.run()
        return (page, await model.store.essays.first { $0.pageId == page }!.id)
    }

    private func words(_ id: String) async -> [String] { await model.store.blocks(id).map(\.text) }

    private func wait(_ what: String, _ done: () async -> Bool) async {
        for _ in 0..<200 {
            if await done() { return }
            try? await Task.sleep(nanoseconds: 25_000_000)
        }
        XCTFail("never: \(what)")
    }

    func test_should_haveTheLastWords_when_leafIsQuitBeforeThePause() async {
        let id = await model.store.newEssay().id
        let desk = await desk(id)
        desk.insert("题目\n\n最后一个字", pasted: false)
        await model.flush()
        let again = Store(dir: dir)
        let title = await again.essay(id)?.title
        let kept = await again.blocks(id).map(\.text)
        XCTAssertEqual("题目", title)
        XCTAssertEqual(["最后一个字"], kept)
    }

    func test_should_writeInBetween_when_theWriterNeverPauses() async {
        DeskController.writeAtLeastEvery = 0.3
        defer { DeskController.writeAtLeastEvery = 5 }
        let id = await model.store.newEssay().id
        let desk = await desk(id)
        desk.insert("题目\n\n", pasted: false)
        for _ in 0..<20 {
            desk.insert("字", pasted: false)
            try? await Task.sleep(nanoseconds: 30_000_000)
        }
        let kept = await words(id)
        XCTAssertFalse(kept.isEmpty)
    }

    func test_should_leaveTheComposition_when_writingStylingAndNewsComeDuringIt() async {
        let (page, id) = await pulled("一", "二")
        let desk = await desk(id)
        desk.insert("好", pasted: false)
        desk.textView.setMarkedText("nihao", selectedRange: NSRange(location: 5, length: 0), replacementRange: NSRange(location: NSNotFound, length: 0))
        XCTAssertTrue(desk.textView.hasMarkedText())
        await wait("the finished words are written") { await words(id) == ["一", "二好"] }
        await model.sync.run(pull: false)
        fake.edit(page) { $0.blocks[0].text = "一（手机改的）" }
        await model.sync.refreshBody(id)
        model.desk.focus = .sentence
        try? await Task.sleep(nanoseconds: 2_000_000_000)
        XCTAssertTrue(desk.textView.hasMarkedText())
        XCTAssertTrue(desk.textView.string.hasSuffix("二好nihao"))
        XCTAssertEqual(["一（手机改的）", "二好"], fake.page(page)?.blocks.map(\.text))
        desk.textView.insertText("你好", replacementRange: NSRange(location: NSNotFound, length: 0))
        await wait("the words and the news are both in") { await words(id) == ["一（手机改的）", "二好你好"] }
        await wait("the desk shows the news") { desk.textView.string == "文\n\n一（手机改的）\n\n二好你好" }
        await model.sync.run()
        XCTAssertEqual(["一（手机改的）", "二好你好"], fake.page(page)?.blocks.map(\.text))
    }

    func test_should_keepTheLetters_when_leafIsQuitInTheMiddleOfAComposition() async {
        let id = await model.store.newEssay().id
        let desk = await desk(id)
        desk.insert("题\n\n字", pasted: false)
        desk.textView.setMarkedText("nihao", selectedRange: NSRange(location: 5, length: 0), replacementRange: NSRange(location: NSNotFound, length: 0))
        await model.flush()
        let kept = await words(id)
        XCTAssertEqual(["字nihao"], kept)
    }

    func test_should_stayAtItsWordsAndForgetOldUndos_when_newsComesInAbove() async {
        let (page, id) = await pulled("一", "二二")
        let desk = await desk(id)
        desk.insert("三", pasted: false)
        desk.placeCaret(after: "二")
        await wait("written") { await words(id) == ["一", "二二三"] }
        await model.sync.run(pull: false)
        fake.edit(page) { $0.blocks.insert(.init(id: "phone", type: "paragraph", text: "手机写的一段"), at: 0) }
        await model.sync.refreshBody(id)
        await wait("the desk shows the news") { desk.textView.string.contains("手机写的一段") }
        XCTAssertEqual(false, desk.textView.undoManager?.canUndo)
        desk.insert("插", pasted: false)
        XCTAssertEqual("文\n\n手机写的一段\n\n一\n\n二插二三", desk.textView.string)
        desk.textView.undoManager?.undo()
        XCTAssertEqual("文\n\n手机写的一段\n\n一\n\n二二三", desk.textView.string)
    }

    func test_should_refuseAndKeepThePhoto_when_aDeletionOrPasteWouldTouchIt() async {
        let id = await model.store.newEssay().id
        await model.store.seed(EssayMeta(id: id, title: "文", editedAt: 1, bodyLoaded: true), blocks: [Block(id: "a", text: "一"), Block(id: "p", type: "image", text: "照片"), Block(id: "b", text: "二")])
        let desk = await desk(id), view = desk.textView
        let before = view.string
        let card = (before as NSString).range(of: "\u{FFFC}")
        XCTAssertFalse(desk.textView(view, shouldChangeTextInRanges: [NSValue(range: NSRange(location: 0, length: 1)), NSValue(range: card)], replacementStrings: ["x", "x"]))
        view.selectAll(nil)
        view.deleteBackward(nil)
        XCTAssertEqual(before, view.string)
        XCTAssertEqual("一\n二", DeskTextView.clean("一\r\n\u{FFFC}二"))
        // Pulling the photo up onto the title's line, then writing on.
        view.setSelectedRange(NSRange(location: 1, length: card.location - 1))
        view.insertText("", replacementRange: view.selectedRange())
        desk.placeCaret(after: "二")
        desk.insert("改", pasted: false)
        await model.flush()
        let kept = await words(id)
        XCTAssertEqual(["照片", "二改"], kept)
    }

    func test_should_keepBothWindowsWords_when_theyShowTheSameEssay() async {
        let (page, id) = await pulled("一", "二")
        let first = await desk(id), second = await desk(id)
        first.placeCaret(after: "一")
        first.insert("甲", pasted: false)
        await model.flush()
        second.insert("乙", pasted: false)
        await model.flush()
        await wait("both show both") { [first, second].allSatisfy { $0.textView.string == "文\n\n一甲\n\n二乙" } }
        await model.sync.run()
        XCTAssertEqual(["一甲", "二乙"], fake.page(page)?.blocks.map(\.text))
    }

    func test_should_keepEachEssaysWords_when_switchingWhileTyping() async {
        let one = await model.store.newEssay().id, two = await model.store.newEssay().id
        let desk = await desk(one)
        for n in 0..<6 {
            desk.insert("\(n)", pasted: false)
            let next = n % 2 == 0 ? two : one
            model.selected = next
            await desk.open(next)
        }
        await model.flush()
        let titles = [await model.store.essay(one)?.title, await model.store.essay(two)?.title]
        XCTAssertEqual(["0", "1"], titles)
        let bodies = [await words(one), await words(two)]
        XCTAssertEqual([["24"], ["35"]], bodies)
    }

    func test_should_openANewEssay_when_aSyncIsStuckOnTheNetwork() async {
        let id = await model.store.newEssay().id
        await model.store.updateEssay(id, title: "雨")
        let (gate, open) = AsyncStream<Void>.makeStream()
        fake.before = { what in if what == "POST pages" { for await _ in gate { break } } }
        let model = model!
        let run = Task { await model.sync.run() }
        await wait("the sync is out") { fake.calls.contains("POST pages") }
        let desk = await desk(await model.store.newEssay().id)
        XCTAssertTrue(desk.textView.isEditable)
        open.finish()
        _ = await run.value
    }

    func test_should_closeTheDesk_when_itsEssayWasTrashedInNotion_butNotOverUnsentWords() async {
        let (page, id) = await pulled("一")
        let desk = await desk(id)
        desk.insert("改", pasted: false)
        fake.edit(page) { $0.trashed = true }
        await model.sync.run()
        await model.flush()
        await model.sync.run()
        XCTAssertEqual(["一改"], fake.page(page)?.blocks.map(\.text))
        XCTAssertEqual(id, model.selected)
        fake.edit(page) { $0.trashed = true }
        await model.sync.run()
        await wait("closed") { model.selected == nil }
    }

    func test_should_dropAnUntouchedEssayAndKeepATouchedOne_when_theyAreLeft() async {
        let empty = await model.store.newEssay().id, written = await model.store.newEssay().id
        let desk = await desk(empty)
        model.selected = written
        await desk.open(written)
        await wait("dropped") { await model.store.essay(empty) == nil }
        desk.insert("字", pasted: false)
        model.selected = nil
        await model.flush()
        try? await Task.sleep(nanoseconds: 100_000_000)
        let title = await model.store.essay(written)?.title
        XCTAssertEqual("字", title)
    }

    func test_should_keepTypedWordsAndTheOpenDesk_when_signingInAgain() async throws {
        let (page, id) = await pulled("一")
        let desk = await desk(id)
        desk.insert("改", pasted: false)
        let (ws, sources) = try await SyncEngine.discover(model.notion, token: "new")
        let asked = try await model.connect(credential: .integration("new"), workspace: ws, picked: sources[0])
        XCTAssertEqual(0, asked)
        XCTAssertEqual(id, model.selected)
        await wait("sent") { fake.page(page)?.blocks.map(\.text) == ["一改"] }
        let token = await model.credentials.token()
        XCTAssertEqual("new", token)
        // Typed a moment ago counts when leaving, too.
        fake.fault = { _, _ in .offline }
        desk.insert("了", pasted: false)
        let left = await model.disconnect()
        XCTAssertEqual(1, left)
        XCTAssertEqual(id, model.selected)
    }
}
