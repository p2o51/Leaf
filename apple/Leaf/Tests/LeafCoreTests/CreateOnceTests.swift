import XCTest
@testable import LeafCore

/// Creating is the one thing that must not be done twice: when the answer is lost, or Leaf is, the next try
/// looks for what the last one made.
final class CreateOnceTests: SyncCase {
    private func isAppend(_ what: String) -> Bool { what.hasPrefix("PATCH blocks/") && what.hasSuffix("/children") }

    func test_should_makeOnePageAndOneBlock_when_theAnswersAreLost() async {
        let id = await newEssay("雨", "一", "二")
        let page = Once(), block = Once()
        fake.fault = { [self] what, _ in
            if what == "POST pages", page.first() { return .answerLost }
            return isAppend(what) && block.first() ? .answerLost : nil
        }
        for _ in 0..<3 { await sync.run() }
        XCTAssertEqual([["一", "二"]], fake.pages.filter { $0.title == "雨" }.map { $0.blocks.map(\.text) })
        let essays = await store.essays.map(\.id)
        XCTAssertEqual([id], essays)
    }

    func test_should_makeOnePageAndOneBlock_when_notionAnswers502AfterDoingIt() async {
        _ = await newEssay("雨", "一")
        // 502 and done: the fake's answer is dropped, then the client sees the gateway's error.
        let odd = SyncEngine(store: store, notion: notion(Gateway(fake: fake)), credentials: FixedCredentials())
        for _ in 0..<4 { await odd.run() }
        XCTAssertEqual([["一"]], fake.pages.filter { $0.title == "雨" }.map { $0.blocks.map(\.text) })
    }

    private struct Gateway: NotionTransport {
        let fake: FakeNotion
        let page = Once()
        let block = Once()
        func send(_ request: URLRequest) async throws -> (Int, Int?, Data) {
            let answer = try await fake.send(request)
            let path = request.url!.path
            if request.httpMethod == "POST", path.hasSuffix("/pages"), page.first() { return (502, nil, Data()) }
            if request.httpMethod == "PATCH", path.hasSuffix("/children"), block.first() { return (504, nil, Data()) }
            return answer
        }
    }

    func test_should_makeOneOfEach_when_leafDiesBeforeWritingDownTheId() async {
        let id = await newEssay("雨", "一")
        _ = await store.addScribble("墙上一句", color: .default)
        for stop in ["POST pages", "PATCH blocks/", "PATCH blocks/\(connection.wallPageId)/children"] {
            // What is on the disk at the moment Notion has done it is what the next start finds.
            let copy = dir.appendingPathExtension("copy"), dir = dir!, once = Once(), fake = fake!
            fake.after = { what in
                guard what.hasPrefix(stop), what == "POST pages" || what.hasSuffix("/children"), once.first() else { return }
                try! FileManager.default.copyItem(at: dir, to: copy)
                // Dead: nothing more is asked of Notion.
                fake.fault = { _, _ in .offline }
            }
            await sync.run(pull: false)
            fake.after = nil
            fake.fault = nil
            try! FileManager.default.removeItem(at: dir)
            try! FileManager.default.moveItem(at: copy, to: dir)
            reopen()
        }
        await sync.run()
        XCTAssertEqual([["一"]], fake.pages.filter { $0.title == "雨" }.map { $0.blocks.map(\.text) })
        XCTAssertEqual(["墙上一句"], remote(connection.wallPageId))
        let essays = await store.essays.map(\.id)
        XCTAssertEqual([id], essays)
    }

    func test_should_sendTheNewerWords_when_theLostBlockWasEditedSince() async {
        let id = await newEssay("雨", "一")
        let once = Once()
        fake.fault = { [self] what, _ in isAppend(what) && once.first() ? .answerLost : nil }
        await sync.run()
        var blocks = await store.blocks(id)
        blocks[0].text = "一改"
        await store.updateEssay(id, title: "雨", blocks: blocks)
        await sync.run()
        let page = await store.essay(id)!.pageId!
        XCTAssertEqual(["一改"], remote(page))
    }

    func test_should_notTakeAnotherPageForItsOwn_when_thePhoneWroteOneWithTheSameTitle() async {
        let once = Once(), fake = fake!
        fake.fault = { what, _ in what == "POST pages" && once.first() ? .offline : nil }
        let id = await newEssay("雨", "一")
        await sync.run()
        let phones = fake.addPage("雨", blocks: [("paragraph", "手机写的")])
        await sync.run()
        let mine = await store.essay(id)!.pageId!
        XCTAssertNotEqual(phones, mine)
        XCTAssertEqual(["手机写的"], remote(phones))
        XCTAssertEqual(["一"], remote(mine))
    }

    func test_should_finishTheRun_when_theOneWhoAskedForItIsCancelled() async {
        _ = await newEssay("雨", "一")
        let sync = sync!, asked = Task { await sync.run(pull: false) }
        fake.after = { what in if what == "POST pages" { asked.cancel() } }
        _ = await asked.value
        await sync.run()
        XCTAssertEqual([["一"]], fake.pages.filter { $0.title == "雨" }.map { $0.blocks.map(\.text) })
        XCTAssertEqual(1, fake.calls.filter { $0 == "POST pages" }.count)
    }

    func test_should_tryAgain_when_notionIsBusyOrAway() async {
        let id = await newEssay("雨", "一")
        let busy = Once(), down = Once()
        fake.fault = { what, _ in
            if what == "POST pages", busy.first() { return .status(429, retryAfter: 0) }
            return what.hasPrefix("PATCH pages/") && down.first() ? .status(503) : nil
        }
        let result = await sync.run()
        XCTAssertEqual(.done, result)
        fake.fault = { _, _ in .offline }
        await edit(id, to: "二")
        let offline = await sync.run()
        XCTAssertEqual(.retryLater, offline)
        let left = await store.outbox.count
        XCTAssertGreaterThan(left, 0)
        fake.fault = nil
        await sync.run()
        let page = await store.essay(id)!.pageId!
        XCTAssertEqual(["二"], remote(page))
    }
}
