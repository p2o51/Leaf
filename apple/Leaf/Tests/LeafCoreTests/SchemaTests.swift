import XCTest
@testable import LeafCore

/// The database's own fields: Leaf writes only what changed here, and copes with a schema edited in Notion.
final class SchemaTests: SyncCase {
    func test_should_leaveTheTitleAlone_when_onlyThePinChangedHere() async {
        let (page, id) = await pulled("字")
        fake.edit(page) { $0.title = "手机改的题目" }
        await store.updateEssay(id, title: "文", pinned: true)
        await sync.run()
        XCTAssertEqual("手机改的题目", fake.page(page)?.title)
        XCTAssertEqual(true, fake.page(page)?.pinned)
        let title = await store.essay(id)?.title
        XCTAssertEqual("手机改的题目", title)
    }

    func test_should_leaveTheColourOptionAlone_when_onlyTheTitleChangedHere() async {
        let (page, id) = await pulled("字")
        fake.edit(page) { $0.color = "自己取的名字" }
        await store.updateEssay(id, title: "新题目")
        await sync.run()
        XCTAssertEqual("新题目", fake.page(page)?.title)
        XCTAssertEqual("自己取的名字", fake.page(page)?.color)
    }

    func test_should_sendEveryChangedField_when_theyChangedOneAfterAnother() async {
        let (page, id) = await pulled("字")
        await store.updateEssay(id, title: "新题目")
        await store.updateEssay(id, title: "新题目", color: .blue)
        await sync.run()
        XCTAssertEqual("新题目", fake.page(page)?.title)
        XCTAssertEqual("蓝", fake.page(page)?.color)
    }

    func test_should_addTheFieldAgain_when_itWasDeletedFromTheDatabase() async {
        let (page, id) = await pulled("字")
        fake.schema["置顶"] = nil
        await store.updateEssay(id, title: "文", pinned: true)
        await sync.run()
        XCTAssertEqual(true, fake.page(page)?.pinned)
        fake.schema["类型"] = nil
        _ = await newEssay("新的", "一")
        await sync.run()
        XCTAssertEqual([["一"]], fake.pages.filter { $0.title == "新的" }.map { $0.blocks.map(\.text) })
    }

    func test_should_findTheTitleField_when_itWasRenamed() async {
        let (page, id) = await pulled("字")
        fake.schema["Name"] = nil
        fake.schema["题目"] = "title"
        await store.updateEssay(id, title: "新题目")
        _ = await newEssay("又一篇", "一")
        await sync.run()
        XCTAssertEqual("新题目", fake.page(page)?.title)
        XCTAssertTrue(fake.pages.contains { $0.title == "又一篇" })
        let status = await sync.status
        XCTAssertEqual(.idle, status)
    }

    func test_should_refuseToConnect_when_aFieldOfThatNameHoldsSomethingElse() async throws {
        fake.schema["类型"] = "rich_text"
        let picked = try await SyncEngine.discover(notion, token: "t").1[0]
        do {
            _ = try await SyncEngine.connection(notion, token: "t", workspace: "ws", picked: picked)
            XCTFail("must refuse")
        } catch {
            XCTAssertEqual(.fieldTaken, error as? NotionFailure)
        }
        XCTAssertEqual("rich_text", fake.schema["类型"])
    }
}
