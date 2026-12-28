import XCTest
@testable import LeafCore

/// The desk's one text and the essay's blocks, there and back.
final class DeskPageTests: XCTestCase {
    private var n = 0
    private func newId() -> String { n += 1; return "n\(n)" }
    private func p(_ id: String, _ text: String, _ type: String = "paragraph") -> Block { Block(id: id, notionId: "N" + id, type: type, text: text) }
    private let photo = Block(id: "ph", notionId: "Nph", type: "image", text: "照片")
    private let card = "\u{FFFC}"

    /// Changes the laid-out text and takes it back in.
    private func write(_ title: String, _ blocks: [Block], _ change: (String) -> String) -> DeskWrite? {
        var page = DeskPage(title: title, blocks: blocks)
        return page.take(change(page.layout([:]).text), origins: [], newId: newId)
    }

    // The four cases Android has for empty paragraphs.

    func test_should_keepEmptyParagraphs_when_anotherParagraphIsEdited() {
        let blocks = [p("s0", ""), p("a", "一"), p("s1", ""), p("s2", ""), p("b", "二"), p("s3", "")]
        let text = DeskText.render(blocks).text
        let (same, none) = DeskText.update(blocks, text, newId: newId)
        XCTAssertEqual(blocks, same)
        XCTAssertTrue(none.isEmpty)
        let (out, gone) = DeskText.update(blocks, text.replacingOccurrences(of: "二", with: "二改了"), newId: newId)
        XCTAssertEqual(["s0", "a", "s1", "s2", "b", "s3"], out.map(\.id))
        XCTAssertEqual("二改了", out[4].text)
        XCTAssertTrue(gone.isEmpty)
    }

    func test_should_dropOnlyTheSpacer_when_itsBlankLinesAreDeleted() {
        let (out, gone) = DeskText.update([p("a", "一"), p("s", ""), p("b", "二")], "一\n\n二", newId: newId)
        XCTAssertEqual(["a", "b"], out.map(\.id))
        XCTAssertEqual(["s"], gone)
    }

    func test_should_writeIntoTheSpacer_when_wordsAreTypedThere() {
        let (out, gone) = DeskText.update([p("a", "一"), p("s", ""), p("b", "二")], "一\n\n中间\n\n二", newId: newId)
        XCTAssertEqual(["a", "s", "b"], out.map(\.id))
        XCTAssertEqual("中间", out[1].text)
        XCTAssertTrue(gone.isEmpty)
    }

    func test_should_keepTheOnlyBlock_when_aNewEssayIsStillEmpty() {
        let (same, none) = DeskText.update([p("a", "")], "", newId: newId)
        XCTAssertEqual(["a"], same.map(\.id))
        XCTAssertTrue(none.isEmpty)
        let (out, gone) = DeskText.update([p("a", "")], "第一句", newId: newId)
        XCTAssertEqual(["a"], out.map(\.id))
        XCTAssertTrue(gone.isEmpty)
    }

    // The whole page.

    func test_should_changeNothing_when_aPageIsReadBackAsItWasLaidOut() {
        let pages: [[Block]] = [
            [], [p("a", "")], [photo], [p("a", "一"), photo], [photo, p("a", "一")], [photo, photo.with(id: "p2")],
            [p("s0", ""), p("a", "一"), p("s1", ""), photo, p("s2", ""), p("s3", ""), photo.with(id: "p2"), p("s4", "")],
            [p("a", "一\n软换行"), p("b", "二", "heading_2"), p("c", "三", "bulleted_list_item"), p("d", "四", "numbered_list_item"), p("e", "五", "quote")],
        ]
        for blocks in pages {
            let out = write("题目", blocks) { $0 }
            XCTAssertEqual(blocks, out?.blocks)
            XCTAssertEqual([], out?.gone)
            XCTAssertNil(out?.title)
        }
    }

    func test_should_touchOnlyTheEditedBlock_when_thePageHasPhotosAndSpacers() {
        let blocks = [p("s0", ""), p("a", "一"), p("s1", ""), photo, p("s2", ""), p("b", "二"), p("s3", "")]
        let out = write("题目", blocks) { $0.replacingOccurrences(of: "二", with: "二改") }
        XCTAssertEqual(blocks.map(\.id), out?.blocks.map(\.id))
        XCTAssertEqual([], out?.gone)
        XCTAssertEqual("二改", out?.blocks[5].text)
    }

    func test_should_keepWhatWasTyped_when_aPhotoIsPulledUpOntoTheTitleLine() {
        let out = write("题目", [photo]) { $0.replacingOccurrences(of: "题目\n\n", with: "题目改了") + "后面" }
        XCTAssertEqual("题目改了", out?.title)
        XCTAssertEqual(["照片", "后面"], out?.blocks.map(\.text))
        XCTAssertEqual([], out?.gone)
    }

    func test_should_notRewriteTheTitle_when_notionHoldsItOnTwoLines() {
        let out = write("上\n下", [p("a", "一")]) { $0 + "改" }
        XCTAssertNil(out?.title)
        XCTAssertEqual(["一改"], out?.blocks.map(\.text))
    }

    func test_should_onlyShowABlock_when_itsWordsHoldTheCardCharacter() {
        let blocks = [p("a", "字\(card)字"), p("b", "二")]
        let out = write("题目", blocks) { $0 + "改" }
        XCTAssertEqual(["字\(card)字", "二改"], out?.blocks.map(\.text))
    }

    func test_should_putWordsWhereTheyAreTyped_when_enterIsPressedInBetween() {
        let out = write("", []) { _ in "新的一篇\n第一行\n\n\n\n第二段\n" }
        XCTAssertEqual("新的一篇", out?.title)
        XCTAssertEqual(["第一行", "第二段"], out?.blocks.map(\.text))
    }

    func test_should_keepPasteMarks_when_spacersComeBefore() {
        var page = DeskPage(title: "题", blocks: [p("s", ""), p("a", "一二")])
        let spans = ["a": [OriginSpan(start: 1, end: 2, origin: .pasted)]]
        let (text, origins) = page.layout(spans)
        XCTAssertEqual(spans["a"], page.take(text, origins: origins)?.origins["a"])
    }
}

extension DeskPageTests {
    func test_should_keepTheCursorAtItsWords_when_newsComesInAboveIt() {
        let old = "题\n\n一\n\n二二", new = "题\n\n一，又写了很多\n\n二二"
        XCTAssertEqual(new.utf16.count - 1, DeskPage.carry(old.utf16.count - 1, from: old, to: new))
        XCTAssertEqual(2, DeskPage.carry(2, from: old, to: new))
        XCTAssertEqual(1, DeskPage.carry(1, from: old, to: old + "\n\n三"))
        XCTAssertEqual(2, DeskPage.carry(5, from: "一二三四五", to: "一二"))
    }
}

private extension Block {
    func with(id: String) -> Block { var b = self; b.id = id; return b }
}
