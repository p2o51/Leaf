import XCTest
@testable import LeafCore

/// Signing in, signing in again, moving to another database and disconnecting, with words still unsent.
final class SignInTests: SyncCase {
    private var other: Connection { Connection(workspace: "ws2", dataSourceId: "ds2", databaseName: "新库", titleProperty: "Name", wallPageId: "wall-2") }

    func test_should_keepAndSendWaitingEdits_when_signingInAgainToTheSameDatabase() async throws {
        let (page, id) = await pulled("原文")
        await edit(id, to: "改了")
        let fresh = await newEssay("新写的", "一")
        _ = await store.addScribble("墙上一句", color: .default)
        let picked = try await SyncEngine.discover(notion, token: "t").1[0]
        let c = try await SyncEngine.connection(notion, token: "t", workspace: "ws", picked: picked, current: connection)
        let asked = await store.connect(c)
        XCTAssertEqual(0, asked)
        await sync.run()
        XCTAssertEqual(["改了"], remote(page))
        XCTAssertEqual(["墙上一句"], remote(connection.wallPageId))
        let made = await store.essay(fresh)?.pageId
        XCTAssertEqual(["一"], made.flatMap(remote))
    }

    func test_should_stayOnItsWall_when_theSameDatabaseHasAnotherOne() async throws {
        let first = fake.addPage("涂鸦墙", type: "涂鸦墙")
        fake.edit(first) { _ in }
        let mine = Connection(workspace: "ws", dataSourceId: "ds", databaseName: "随笔", titleProperty: "Name", wallPageId: first)
        let picked = try await SyncEngine.discover(notion, token: "t").1[0]
        let again = try await SyncEngine.connection(notion, token: "t", workspace: "ws", picked: picked, current: mine)
        XCTAssertEqual(first, again.wallPageId)
        let new = try await SyncEngine.connection(notion, token: "t", workspace: "ws", picked: picked)
        XCTAssertEqual(connection.wallPageId, new.wallPageId)
    }

    func test_should_askAndChangeNothing_when_anotherDatabaseIsPickedWithUnsentEdits() async {
        let (_, id) = await pulled("原文")
        await edit(id, to: "改了")
        let asked = await store.connect(other)
        XCTAssertEqual(1, asked)
        let still = await store.connection
        XCTAssertEqual(connection, still)
        let kept = await words(id)
        XCTAssertEqual(["改了"], kept)
    }

    func test_should_takeOnlyTheUnsentWriting_when_itIsCarriedToAnotherDatabase() async {
        let (_, id) = await pulled("一", "二")
        _ = await pulled("别的")
        await store.saveOrigins(id, [:])
        await edit(id, 1, to: "二改")
        let asked = await store.connect(other, unsent: .carry)
        XCTAssertEqual(0, asked)
        let essays = await store.essays
        XCTAssertEqual(1, essays.count)
        XCTAssertNil(essays[0].pageId)
        let blocks = await store.blocks(essays[0].id)
        XCTAssertEqual(["一", "二改"], blocks.map(\.text))
        XCTAssertEqual([nil, nil], blocks.map(\.notionId))
        let queued = await store.outbox.map(\.kind)
        XCTAssertEqual([.saveEssay, .saveBlock, .saveBlock], queued)
        reopen()
        let after = await words(essays[0].id)
        XCTAssertEqual(["一", "二改"], after)
    }

    func test_should_askAgain_when_moreWasWrittenThanThePersonAgreedToDrop() async {
        let (_, id) = await pulled("原文")
        await edit(id, to: "改了")
        _ = await store.addScribble("又一句", color: .default)
        let asked = await store.connect(other, unsent: .discard(1))
        XCTAssertEqual(2, asked)
        let done = await store.connect(other, unsent: .discard(2))
        XCTAssertEqual(0, done)
        let left = await store.outbox.count
        XCTAssertEqual(0, left)
    }

    func test_should_sayHowManyAndClearNothing_when_disconnectingWithUnsentEdits() async {
        let (_, id) = await pulled("原文")
        await edit(id, to: "改了")
        let asked = await store.disconnect()
        XCTAssertEqual(1, asked)
        let kept = await words(id)
        XCTAssertEqual(["改了"], kept)
        let done = await store.disconnect(confirmed: 1)
        XCTAssertEqual(0, done)
        let count = await store.essays.count
        XCTAssertEqual(0, count)
        let connected = await store.connection
        XCTAssertNil(connected)
    }

    func test_should_disconnectAtOnce_when_onlyAnUntouchedEssayIsHere() async {
        _ = await store.newEssay()
        let asked = await store.disconnect()
        XCTAssertEqual(0, asked)
    }

    func test_should_sendWhatWasWrittenBefore_when_connectingForTheFirstTime() async {
        _ = await store.disconnect()
        let id = await newEssay("先写的", "一", "二")
        await store.connect(connection)
        await sync.run()
        let page = await store.essay(id)?.pageId
        XCTAssertEqual(["一", "二"], page.flatMap(remote))
    }

    func test_should_notWaitOutABackoffNorBringRowsBack_when_disconnectingDuringASync() async {
        _ = await newEssay("雨", "一")
        fake.fault = { what, _ in what == "POST pages" ? .status(429, retryAfter: 60) : nil }
        let sync = sync!, store = store!
        let run = Task { await sync.run() }
        while !fake.calls.contains("POST pages") { await Task.yield() }
        let start = Date()
        await sync.alone { _ = await store.disconnect(confirmed: 9) }
        XCTAssertLessThan(Date().timeIntervalSince(start), 5)
        _ = await run.value
        let count = await store.essays.count
        XCTAssertEqual(0, count)
        let status = await sync.status
        XCTAssertEqual(.idle, status)
    }

    func test_should_openALocalEssayAtOnce_when_aSyncIsStuck() async {
        _ = await newEssay("雨", "一")
        let (gate, open) = AsyncStream<Void>.makeStream()
        fake.before = { what in if what == "POST pages" { for await _ in gate { break } } }
        let sync = sync!
        let run = Task { await sync.run() }
        while !fake.calls.contains("POST pages") { await Task.yield() }
        // Returning at all is the test: it used to wait for the run, which waits for the gate.
        let fresh = await store.newEssay().id
        await sync.loadBody(fresh)
        open.yield()
        _ = await run.value
    }

    // ---- tokens ----

    /// The relay: trades one refresh token, once, as Notion does.
    private final class FakeRelay: NotionTransport, @unchecked Sendable {
        private let lock = NSLock()
        private var pair = 1
        var down = false
        var asked = 0
        func send(_ request: URLRequest) async throws -> (Int, Int?, Data) {
            await Task.yield()
            return lock.withLock {
                asked += 1
                if down { return (503, nil, Data()) }
                let body = try! JSONSerialization.jsonObject(with: request.httpBody!) as! JSON
                guard body["refresh_token"] as? String == "r\(pair)" else { return (400, nil, Data()) }
                pair += 1
                return (200, nil, try! JSONSerialization.data(withJSONObject: ["access_token": "a\(pair)", "refresh_token": "r\(pair)"]))
            }
        }
    }

    private final class StuckVault: CredentialVault, @unchecked Sendable {
        func read() -> NotionCredential? { .oauth(access: "a1", refresh: "r1") }
        func write(_ credential: NotionCredential) -> Bool { false }
        func clear() {}
    }

    private func signedIn(_ relay: FakeRelay, _ vault: CredentialVault = MemoryVault(.oauth(access: "a1", refresh: "r1"))) -> StoredCredentials {
        let credentials = StoredCredentials(vault: vault, relay: NotionOAuthRelay(base: URL(string: "http://localhost")!, transport: relay))
        sync = SyncEngine(store: store, notion: notion, credentials: credentials)
        return credentials
    }

    func test_should_refreshAndGoOn_when_theTokenExpiredInTheMiddle() async {
        let relay = FakeRelay(), vault = MemoryVault(.oauth(access: "a1", refresh: "r1"))
        _ = signedIn(relay, vault)
        fake.tokens = ["a2"]
        let id = await newEssay("雨", "一")
        let result = await sync.run()
        XCTAssertEqual(.done, result)
        let page = await store.essay(id)?.pageId
        XCTAssertEqual(["一"], page.flatMap(remote))
        XCTAssertEqual(.oauth(access: "a2", refresh: "r2"), vault.read())
    }

    func test_should_askTheRelayOnce_when_severalRequestsMeetTheExpiredToken() async throws {
        let relay = FakeRelay(), credentials = signedIn(relay)
        let tokens = try await withThrowingTaskGroup(of: String?.self) { group in
            for _ in 0..<5 { group.addTask { try await credentials.refreshed(stale: "a1") } }
            return try await group.reduce(into: []) { $0.append($1) }
        }
        XCTAssertEqual(Array(repeating: "a2", count: 5), tokens)
        XCTAssertEqual(1, relay.asked)
    }

    func test_should_retryLaterAndNotAskToSignIn_when_theRelayIsAway() async {
        let relay = FakeRelay()
        _ = signedIn(relay)
        relay.down = true
        fake.tokens = ["a2"]
        let result = await sync.run()
        XCTAssertEqual(.retryLater, result)
        relay.down = false
        let again = await sync.run()
        XCTAssertEqual(.done, again)
    }

    func test_should_goOnWithTheNewPair_when_theVaultWillNotKeepIt() async {
        let relay = FakeRelay()
        _ = signedIn(relay, StuckVault())
        fake.tokens = ["a2"]
        for _ in 0..<2 {
            let result = await sync.run()
            XCTAssertEqual(.done, result)
        }
        XCTAssertEqual(1, relay.asked)
    }

    func test_should_keepEditsAndSayToSignIn_when_theLoginIsNoLongerGood() async {
        let (page, id) = await pulled("原文")
        await edit(id, to: "改了")
        let credentials = signedIn(FakeRelay(), MemoryVault(.oauth(access: "a1", refresh: "spent")))
        fake.tokens = ["good"]
        let result = await sync.run()
        XCTAssertEqual(.stopped, result)
        let status = await sync.status
        XCTAssertEqual(.needsAttention(NotionFailure.unauthorized.message), status)
        _ = await credentials.replace(with: .oauth(access: "good", refresh: "r"))
        await store.connect(connection)
        await sync.run()
        XCTAssertEqual(["改了"], remote(page))
    }
}
