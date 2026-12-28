import XCTest
@testable import LeafCore

/// Words that have not reached Notion yet, and everything that may happen to them on the way there.
final class KeepUnsentTests: SyncCase {
    // ---- refused, deleted there ----

    func test_should_keepTheWordsAndSendTheRest_when_notionKeepsRefusingOneBlock() async {
        let (page, id) = await pulled("一", "二")
        let refused = fake.page(page)!.blocks[0].id
        await edit(id, 0, to: "一改")
        await edit(id, 1, to: "二改")
        fake.fault = { what, _ in what == "PATCH blocks/\(refused)" ? .status(400) : nil }
        for _ in 0..<5 { await sync.run() }
        await sync.refreshBody(id)
        let kept = await words(id)
        XCTAssertEqual(["一改", "二改"], kept)
        XCTAssertEqual(["一", "二改"], remote(page))
        let status = await sync.status
        XCTAssertEqual(.needsAttention("1 处修改没传上去，下次同步再试"), status)
        fake.fault = nil
        await sync.run()
        XCTAssertEqual(["一改", "二改"], remote(page))
    }

    func test_should_bringThePageBack_when_itWasTrashedWhileWordsWaited() async {
        let (page, id) = await pulled("原文")
        await edit(id, to: "改了")
        fake.edit(page) { $0.trashed = true }
        await sync.run()
        XCTAssertEqual(["改了"], remote(page))
        let kept = await words(id)
        XCTAssertEqual(["改了"], kept)
    }

    func test_should_makeANewPage_when_theOldOneIsGoneForGood() async {
        let (page, id) = await pulled("一", "二")
        await edit(id, 1, to: "二改")
        fake.erase(page)
        await sync.run()
        let now = await store.essay(id)!.pageId!
        XCTAssertNotEqual(page, now)
        XCTAssertEqual(["一", "二改"], remote(now))
        XCTAssertEqual("文", fake.page(now)?.title)
    }

    func test_should_makeNoNewPages_when_theWholeDatabaseIsNoLongerShared() async {
        let (_, id) = await pulled("原文")
        await edit(id, to: "改了")
        fake.fault = { _, _ in .status(404) }
        for _ in 0..<4 { await sync.run() }
        XCTAssertFalse(fake.calls.contains("POST pages"))
        let kept = await words(id)
        XCTAssertEqual(["改了"], kept)
        let count = await store.essays.count
        XCTAssertEqual(1, count)
    }

    func test_should_removeTheCopy_when_theEssayWasTrashedInNotionAndNothingWaits() async {
        let (page, _) = await pulled("原文")
        fake.edit(page) { $0.trashed = true }
        await sync.run()
        let count = await store.essays.count
        XCTAssertEqual(0, count)
    }

    func test_should_writeTheEditAgain_when_itsBlockWasDeletedInNotion() async {
        let (page, id) = await pulled("一", "二", "三")
        fake.edit(page) { $0.blocks.remove(at: 1) }
        await edit(id, 1, to: "二改")
        await sync.run()
        XCTAssertEqual(["一", "二改", "三"], remote(page))
    }

    func test_should_placeANewBlock_when_itsNeighbourWasDeletedInNotion() async {
        let (page, id) = await pulled("一", "二")
        fake.edit(page) { $0.blocks.remove(at: 1) }
        var blocks = await store.blocks(id)
        blocks.append(Block(id: "new", text: "三"))
        await store.updateEssay(id, title: "文", blocks: blocks)
        await sync.run()
        XCTAssertEqual(["一", "三"], remote(page))
    }

    func test_should_leaveABlock_when_otherBlocksWerePutInsideItMeanwhile() async {
        let (page, id) = await pulled("一", "二")
        let blocks = await store.blocks(id)
        fake.edit(page) { $0.blocks[1].hasChildren = true }
        await store.removeBlocks(id, [blocks[1].id])
        await sync.run()
        XCTAssertEqual(["一", "二"], remote(page))
        await sync.refreshBody(id)
        let back = await store.blocks(id).last
        XCTAssertEqual(true, back?.fixed)
    }

    // ---- edited while a sync is under way ----

    func test_should_keepTheOpInTheQueue_when_itsTargetChangedWhileItWasOut() async {
        let (_, id) = await pulled("原文")
        await edit(id, to: "一次")
        let out = await store.nextOp(after: 0)!
        await edit(id, to: "两次")
        await store.done(out)
        let left = await store.outbox.count
        XCTAssertEqual(1, left)
    }

    func test_should_sendTheNewerWords_when_aBlockIsEditedWhileItIsBeingCreated() async {
        let id = await newEssay("雨", "一")
        let s = store!, once = Once()
        fake.after = { what in
            guard what.hasPrefix("PATCH blocks/"), what.hasSuffix("children"), once.first() else { return }
            var blocks = await s.blocks(id)
            blocks[0].text = "一，后来改的"
            await s.updateEssay(id, title: "雨", blocks: blocks)
        }
        await sync.run()
        let page = await store.essay(id)!.pageId!
        XCTAssertEqual(["一，后来改的"], remote(page))
    }

    func test_should_leaveNoPage_when_theEssayIsDeletedWhileItIsBeingCreated() async {
        let id = await newEssay("雨", "一")
        let s = store!
        fake.after = { what in if what == "POST pages" { await s.deleteEssay(id) } }
        await sync.run()
        let count = await store.essays.count
        XCTAssertEqual(0, count)
        XCTAssertFalse(fake.pages.contains { $0.title == "雨" })
    }

    func test_should_keepTitleAndPin_when_changedWhileTheListIsRead() async {
        let (page, id) = await pulled("原文")
        fake.edit(page) { $0.title = "别处改的" }
        let s = store!, once = Once()
        fake.after = { what in if what == "POST data_sources/ds/query", once.first() { await s.updateEssay(id, title: "刚写的题目", pinned: true) } }
        await sync.run()
        let title = await store.essay(id)?.title
        XCTAssertEqual("刚写的题目", title)
        await sync.run()
        XCTAssertEqual("刚写的题目", fake.page(page)?.title)
    }

    func test_should_keepAWallLine_when_addedWhileTheWallIsRead() async {
        _ = await store.addScribble("一", color: .default)
        let s = store!, once = Once(), wall = connection.wallPageId
        fake.after = { what in if what == "GET blocks/\(wall)/children", once.first() { _ = await s.addScribble("二", color: .default) } }
        await sync.run()
        await sync.run()
        let notes = await store.scribbles.map(\.text).sorted()
        XCTAssertEqual(["一", "二"], notes)
        XCTAssertEqual(["一", "二"], remote(wall)?.sorted())
    }

    // ---- lists that are not whole ----

    func test_should_removeNothing_when_notionsListIsNotWhole() async {
        _ = await pulled("原文")
        for odd in ["{}", "{\"results\": [], \"has_more\": true}"] {
            let broken = SyncEngine(store: store, notion: notion(OddList(fake: fake, answer: odd)), credentials: FixedCredentials())
            await broken.run()
            let count = await store.essays.count
            XCTAssertEqual(1, count, odd)
        }
    }

    func test_should_keepAnEssay_when_itSlippedOutOfTheListButItsPageIsThere() async {
        _ = await pulled("原文")
        let empty = SyncEngine(store: store, notion: notion(OddList(fake: fake, answer: "{\"results\": [], \"has_more\": false}")), credentials: FixedCredentials())
        await empty.run()
        let count = await store.essays.count
        XCTAssertEqual(1, count)
    }

    private struct OddList: NotionTransport {
        let fake: FakeNotion
        let answer: String
        func send(_ request: URLRequest) async throws -> (Int, Int?, Data) {
            request.url!.path.hasSuffix("query") ? (200, nil, Data(answer.utf8)) : try await fake.send(request)
        }
    }

    func test_should_readAndSendEverything_when_listsAreLongerThanOnePage() async {
        for n in 0..<230 { _ = fake.addPage("篇\(n)") }
        let page = fake.addPage("长", blocks: (0..<250).map { ("paragraph", "段\($0)") })
        await sync.run()
        let count = await store.essays.count
        XCTAssertEqual(231, count)
        let id = await store.essays.first { $0.pageId == page }!.id
        await sync.loadBody(id)
        await edit(id, 249, to: "最后一段")
        await sync.run()
        XCTAssertEqual(250, remote(page)?.count)
        XCTAssertEqual("最后一段", remote(page)?.last)
    }

    func test_should_sendAllOfAParagraph_when_itIsLongerThanNotionTakesInOnePiece() async {
        let long = String(repeating: "字🙂", count: 1700)
        let id = await newEssay("长", long)
        await sync.run()
        let page = await store.essay(id)!.pageId!
        XCTAssertEqual([long], remote(page))
    }
}
