import XCTest
@testable import LeafCore

/// The library's files when something went wrong with them.
final class StoreFilesTests: SyncCase {
    private var indexFile: URL { dir.appendingPathComponent("index.json") }
    private func bodyFile(_ id: String) -> URL { dir.appendingPathComponent("bodies/\(id).json") }
    private func breakFile(_ url: URL) { try! Data("{\"essays\": [".utf8).write(to: url) }
    private func setAside() -> [String] {
        let folders = (try? FileManager.default.contentsOfDirectory(atPath: dir.path).filter { $0.hasPrefix("broken-") }) ?? []
        return folders.flatMap { (try? FileManager.default.contentsOfDirectory(atPath: dir.appendingPathComponent($0).path)) ?? [] }
    }

    func test_should_goBackToTheLastGoodIndex_when_theIndexCannotBeRead() async {
        let id = await newEssay("旧的", "字")
        reopen()
        _ = await store.essays
        breakFile(indexFile)
        reopen()
        _ = await store.addScribble("新", color: .default)
        reopen()
        let titles = await store.essays.map(\.title)
        let kept = await words(id)
        XCTAssertEqual(["旧的"], titles)
        XCTAssertEqual(["字"], kept)
        XCTAssertEqual(["index.json"], setAside())
    }

    func test_should_findUnsentWritingInItsBody_when_noIndexIsLeft() async {
        let id = await newEssay("没传上去的", "一", "二")
        breakFile(indexFile)
        breakFile(dir.appendingPathComponent("index.previous.json"))
        reopen()
        let kept = await words(id)
        let problem = await store.problem
        XCTAssertEqual(["一", "二"], kept)
        XCTAssertNotNil(problem)
        await store.connect(connection)
        await sync.run()
        XCTAssertEqual([["一", "二"]], fake.pages.filter { $0.type == "随笔" }.map { $0.blocks.map(\.text) })
    }

    func test_should_sendWordsWrittenAfterTheLastGoodIndex_when_theirQueueIsLost() async throws {
        let (page, id) = await pulled("原文")
        reopen()
        _ = await store.essays
        try await Task.sleep(nanoseconds: 20_000_000)
        await edit(id, to: "改了")
        breakFile(indexFile)
        reopen()
        await sync.run()
        XCTAssertEqual(["改了"], remote(page))
    }

    func test_should_fetchTheBodyAgain_when_itsFileCannotBeRead() async {
        let (page, id) = await pulled("原文")
        breakFile(bodyFile(id))
        reopen()
        await sync.loadBody(id)
        let kept = await words(id)
        XCTAssertEqual(["原文"], kept)
        XCTAssertEqual(["原文"], remote(page))
        XCTAssertEqual(["\(id).json"], setAside())
    }

    func test_should_writeTheQueueBeforeTheBody_when_anEssayIsSaved() async throws {
        let (_, id) = await pulled("原文")
        // The body can't be written: what a crash right after the index leaves behind.
        let bodies = dir.appendingPathComponent("bodies").path
        try FileManager.default.setAttributes([.posixPermissions: 0o500], ofItemAtPath: bodies)
        await edit(id, to: "改了")
        let onDisk = try JSONDecoder().decode(Store.Index.self, from: Data(contentsOf: indexFile))
        XCTAssertEqual([.saveBlock], onDisk.outbox.map(\.kind))
        let problem = await store.problem
        XCTAssertEqual(Store.notSavedMessage, problem)
        // Room again: the next change writes what was still due.
        try FileManager.default.setAttributes([.posixPermissions: 0o700], ofItemAtPath: bodies)
        _ = await store.addScribble("x", color: .default)
        let after = await store.problem
        XCTAssertNil(after)
        reopen()
        let kept = await words(id)
        XCTAssertEqual(["改了"], kept)
    }

    func test_should_refuseTheFolder_when_anotherLeafHasIt() {
        var first = LibraryLock(dir: dir)
        XCTAssertNotNil(first)
        XCTAssertNil(LibraryLock(dir: dir))
        first = nil
        XCTAssertNotNil(LibraryLock(dir: dir))
    }
}
