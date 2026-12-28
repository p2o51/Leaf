import XCTest
@testable import LeafCore

/// The same essay written in from two places: Notion or the phone, or a second window here.
final class OtherHandsTests: SyncCase {
    /// The desk's write: what it shows now, over what it showed.
    private func desk(_ id: String, _ base: [Block], gone: Set<String> = [], _ change: (inout [Block]) -> Void) async {
        var blocks = base
        change(&blocks)
        await store.updateEssay(id, blocks: blocks, base: base, gone: gone)
    }

    func test_should_keepTheirEdit_when_theDeskHasNotTakenItInYet() async {
        let (page, id) = await pulled("一", "二")
        let shown = await store.blocks(id)
        fake.edit(page) { $0.blocks[0].text = "一（手机改的）"; $0.blocks.append(.init(id: "phone", type: "paragraph", text: "三（手机写的）")) }
        await sync.refreshBody(id)
        await desk(id, shown) { $0[1].text = "二改" }
        await sync.run()
        XCTAssertEqual(["一（手机改的）", "二改", "三（手机写的）"], remote(page))
        let kept = await words(id)
        XCTAssertEqual(["一（手机改的）", "二改", "三（手机写的）"], kept)
    }

    func test_should_notBringBackTheirDeletion_when_theDeskStillShowsTheBlock() async {
        let (page, id) = await pulled("一", "二")
        let shown = await store.blocks(id)
        fake.edit(page) { $0.blocks.remove(at: 0) }
        await sync.refreshBody(id)
        await desk(id, shown) { $0[1].text = "二改" }
        await sync.run()
        XCTAssertEqual(["二改"], remote(page))
    }

    func test_should_writeABlockAgain_when_itWasEditedHereAndDeletedThere() async {
        let (page, id) = await pulled("一", "二")
        let shown = await store.blocks(id)
        fake.edit(page) { $0.blocks.remove(at: 0) }
        await sync.refreshBody(id)
        await desk(id, shown) { $0[0].text = "一改" }
        await sync.run()
        XCTAssertEqual(["一改", "二"], remote(page))
    }

    func test_should_keepTheirNewerWords_when_theOldOnesAreDeletedHere() async {
        let (page, id) = await pulled("一", "二")
        let shown = await store.blocks(id)
        fake.edit(page) { $0.blocks[0].text = "一，又写了很多" }
        await sync.refreshBody(id)
        await desk(id, shown, gone: [shown[0].id]) { $0.remove(at: 0) }
        await sync.run()
        XCTAssertEqual(["一，又写了很多", "二"], remote(page))
    }

    func test_should_keepBothWindowsWords_when_eachEditsItsOwnParagraph() async {
        let (page, id) = await pulled("一", "二")
        let shown = await store.blocks(id)
        await desk(id, shown) { $0[0].text = "窗口甲" }
        await desk(id, shown) { $0[1].text = "窗口乙" }
        await sync.run()
        XCTAssertEqual(["窗口甲", "窗口乙"], remote(page))
    }

    func test_should_keepWhatIsTyped_when_theOpenEssayWasJustTrashedInNotion() async {
        let (page, id) = await pulled("一", "二")
        let shown = await store.blocks(id)
        fake.edit(page) { $0.trashed = true }
        await sync.run()
        let gone = await store.essay(id)
        XCTAssertNil(gone)
        await desk(id, shown) { $0[1].text = "二改" }
        await sync.run()
        XCTAssertEqual(["一", "二改"], remote(page))
        let count = await store.essays.count
        XCTAssertEqual(1, count)
    }

    func test_should_stayDeleted_when_theDeskWritesAnEssayDeletedHere() async {
        let (page, id) = await pulled("一")
        let shown = await store.blocks(id)
        await store.deleteEssay(id)
        await desk(id, shown) { $0[0].text = "一改" }
        await sync.run()
        let count = await store.essays.count
        XCTAssertEqual(0, count)
        XCTAssertTrue(fake.isTrashed(page))
    }

    // ---- new essays nobody wrote in ----

    func test_should_makeNoPage_when_aNewEssayIsLeftUntouched() async {
        let id = await store.newEssay().id
        await sync.run()
        XCTAssertFalse(fake.calls.contains("POST pages"))
        await store.discardIfUntouched(id)
        let count = await store.essays.count
        XCTAssertEqual(0, count)
    }

    func test_should_dropTheEmptyEssay_when_leafWasQuitWithItOpen() async {
        _ = await store.newEssay()
        let kept = await newEssay("", "只有正文")
        reopen()
        let left = await store.essays.map(\.id)
        XCTAssertEqual([kept], left)
    }

    func test_should_makeThePage_when_onlyAColourWasChosenOrOnlyWordsWritten() async {
        let coloured = await store.newEssay().id
        await store.updateEssay(coloured, color: .blue)
        await store.discardIfUntouched(coloured)
        _ = await newEssay("", "只有正文")
        await sync.run()
        XCTAssertEqual(["蓝", nil], fake.pages.filter { $0.type == "随笔" }.map(\.color))
        XCTAssertEqual([[], ["只有正文"]], fake.pages.filter { $0.type == "随笔" }.map { $0.blocks.map(\.text) })
    }
}
