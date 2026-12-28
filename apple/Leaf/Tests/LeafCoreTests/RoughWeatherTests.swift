import XCTest
@testable import LeafCore

/// Everything at once, in many orders: writing, writing from the phone, lost answers, no network, Leaf
/// killed and started again. Whatever the order, once the weather clears every word is in Notion, once.
final class RoughWeatherTests: SyncCase {
    /// The same numbers for the same seed, so a failure can be run again.
    private struct Dice: RandomNumberGenerator {
        var state: UInt64
        mutating func next() -> UInt64 {
            state &+= 0x9E37_79B9_7F4A_7C15
            var z = state
            z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
            z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
            return z ^ (z >> 31)
        }
    }

    private final class Weather: @unchecked Sendable {
        private let lock = NSLock()
        private var dice: Dice
        private var rough = 0
        init(_ seed: UInt64) { dice = Dice(state: seed &+ 1_000_000) }
        func set(_ percent: Int) { lock.withLock { rough = percent } }
        func fault() -> FakeNotion.Fault? {
            lock.withLock {
                guard Int.random(in: 0..<100, using: &dice) < rough else { return nil }
                return [.answerLost, .answerLost, .offline, .status(503), .status(429, retryAfter: 0), .status(409)].randomElement(using: &dice)
            }
        }
    }

    func test_should_haveEveryWordOnce_when_anythingGoesWrongInAnyOrder() async throws {
        for seed in UInt64(1)...(ProcessInfo.processInfo.environment["LEAF_SEEDS"].flatMap(UInt64.init) ?? 60) {
            try await tearDown()
            try await setUp()
            await storm(seed)
            if testRun?.failureCount != 0 { return }
        }
    }

    private func storm(_ seed: UInt64) async {
        var dice = Dice(state: seed)
        let weather = Weather(seed)
        fake.fault = { _, _ in weather.fault() }
        var n = 0
        func word() -> String { n += 1; return "词\(n)。" }
        var written: [String] = [], thrownAway = Set<String>()
        for _ in 0..<2 { let w = word(); written.append(w); _ = fake.addPage("手机\(n)", blocks: [("paragraph", w), ("image", "")]) }
        /// What each desk was last showing: often older than the store.
        var desks: [String: [Block]] = [:]

        for _ in 0..<50 {
            weather.set(30)
            let essays = await store.essays
            let id = essays.randomElement(using: &dice)?.id
            switch Int.random(in: 0..<12, using: &dice) {
            case 0:
                let w = word()
                written.append(w)
                _ = await newEssay("篇\(n)", w)
            case 1...4:
                guard let id else { continue }
                // Only words the desk shows can be written into, as in the app.
                let base: [Block]
                if let shown = desks[id] { base = shown } else { base = await store.blocks(id) }
                var blocks = base
                let w = word()
                written.append(w)
                let own = blocks.indices.filter { DeskText.editable(blocks[$0]) }
                if let i = own.randomElement(using: &dice), Bool.random(using: &dice) {
                    blocks[i].text += w
                    if Int.random(in: 0..<4, using: &dice) == 0 { blocks[i].type = blocks[i].type == "quote" ? "paragraph" : "quote" }
                } else {
                    blocks.insert(Block(id: UUID().uuidString, text: w), at: Int.random(in: 0...blocks.count, using: &dice))
                }
                await store.updateEssay(id, blocks: blocks, base: base)
                desks[id] = blocks
            case 5:
                guard let id else { continue }
                let base = await store.blocks(id)
                guard let gone = base.filter(DeskText.editable).randomElement(using: &dice) else { continue }
                gone.text.split(separator: "。").forEach { thrownAway.insert($0 + "。") }
                await store.updateEssay(id, blocks: base.filter { $0.id != gone.id }, base: base, gone: [gone.id])
                desks[id] = nil
            case 6:
                // Not into a page just made whose answer got lost: with words from the phone in it, Leaf
                // rightly doesn't take it for its own, and there are two.
                guard let page = fake.pages.filter({ $0.type == "随笔" && !$0.blocks.isEmpty }).randomElement(using: &dice)?.id else { continue }
                let w = word()
                written.append(w)
                let n = n
                fake.edit(page) { $0.blocks.insert(.init(id: "phone-\(n)", type: "paragraph", text: w), at: $0.blocks.count / 2) }
            case 7:
                let w = word()
                written.append(w)
                _ = await store.addScribble(w, color: .default)
            case 8:
                desks = [:]
                reopen()
            case 9:
                if let id { await sync.refreshBody(id) }
            case 10:
                // The desk took the news in.
                if let id { desks[id] = nil }
            default:
                await sync.run(pull: Bool.random(using: &dice))
            }
        }
        weather.set(0)
        for _ in 0..<3 { await sync.run() }
        let left = await store.outbox
        XCTAssertTrue(left.isEmpty, "seed \(seed): \(left)")
        for meta in await store.essays {
            await sync.refreshBody(meta.id)
            let here = await words(meta.id)
            XCTAssertEqual(meta.pageId.flatMap(remote), here, "seed \(seed)")
        }
        let there = fake.pages.flatMap(\.blocks).map(\.text).joined()
        for w in written where !thrownAway.contains(w) {
            XCTAssertEqual(1, there.components(separatedBy: w).count - 1, "seed \(seed): \(w)")
        }
        let titles = fake.pages.map(\.title)
        XCTAssertEqual(Set(titles).count, titles.count, "seed \(seed): a page twice")
        XCTAssertEqual(2, fake.pages.filter { $0.blocks.contains { $0.type == "image" } }.count, "seed \(seed): photos")
    }
}
