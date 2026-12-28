import AppKit
import Combine
import LeafCore
import SwiftUI

/// What the sidebar picked.
enum Shelf: Hashable {
    case all
    case wall
    case color(NotionColor)
    case tag(String)
}

/// The writing desk's settings, kept between launches.
final class DeskSettings: ObservableObject {
    enum Focus: String, CaseIterable, Identifiable {
        case off, sentence, paragraph
        var id: String { rawValue }
        var label: String { self == .off ? "全文" : self == .sentence ? "句" : "段" }
        var next: Focus { self == .off ? .sentence : self == .sentence ? .paragraph : .off }
    }

    private let defaults: UserDefaults

    @Published var focus: Focus { didSet { defaults.set(focus.rawValue, forKey: "desk.focus") } }
    @Published var typewriter: Bool { didSet { defaults.set(typewriter, forKey: "desk.typewriter") } }
    @Published var font: DeskFont { didSet { defaults.set(font.rawValue, forKey: "desk.font") } }
    @Published var style: Bool { didSet { defaults.set(style, forKey: "desk.style") } }
    @Published var origins: Bool { didSet { defaults.set(origins, forKey: "desk.origins") } }
    @Published var textSize: Double { didSet { defaults.set(textSize, forKey: "desk.size") } }

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        focus = Focus(rawValue: defaults.string(forKey: "desk.focus") ?? "") ?? .off
        typewriter = defaults.bool(forKey: "desk.typewriter")
        font = DeskFont(rawValue: defaults.string(forKey: "desk.font") ?? "") ?? .serif
        style = defaults.bool(forKey: "desk.style")
        origins = defaults.object(forKey: "desk.origins") as? Bool ?? true
        let size = defaults.double(forKey: "desk.size")
        textSize = size >= 12 && size <= 28 ? size : 17
    }
}

/// Where this run of Leaf keeps things: the real library and login, or a separate set.
struct LeafHome {
    var dir: URL
    var vault: CredentialVault
    var defaults: UserDefaults

    /// `--data <folder>` runs on that folder, `--shots` alone on a throwaway one; either way the login is
    /// only kept in memory and the settings are their own, so the real ones are never read or written.
    @MainActor
    static func fromArguments() -> LeafHome {
        let args = CommandLine.arguments
        if let i = args.firstIndex(of: "--data"), i + 1 < args.count {
            return separate(URL(fileURLWithPath: (args[i + 1] as NSString).expandingTildeInPath, isDirectory: true))
        }
        if Shots.dir != nil { return separate(FileManager.default.temporaryDirectory.appendingPathComponent("leaf-shots-\(UUID().uuidString)")) }
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        return LeafHome(dir: support.appendingPathComponent("Leaf", isDirectory: true), vault: Keychain(), defaults: .standard)
    }

    static func separate(_ dir: URL) -> LeafHome {
        let suite = "dev.chenwuyi.leaf.shots"
        let defaults = UserDefaults(suiteName: suite) ?? .standard
        defaults.removePersistentDomain(forName: suite)
        return LeafHome(dir: dir, vault: MemoryVault(), defaults: defaults)
    }
}

/// The Keychain would not keep the new login; nothing else has changed.
struct CredentialNotSaved: Error {}

/// The app's state: the local library (always), and Notion when connected. Local first: everything the
/// person sees comes from [Store]; sync runs beside it and never blocks typing.
@MainActor
final class AppModel: ObservableObject {
    static let backgroundEvery: TimeInterval = 300
    /// While an essay is open and the window in front, that one page is fetched again this often.
    static let openRefreshEvery: TimeInterval = 30
    /// Pushing waits for the pen to rest this long after a write.
    nonisolated static let pushAfter: TimeInterval = 1.5
    static let restBeforeRefresh: TimeInterval = 1.5
    /// An essay whose body isn't here yet opens without it after this long, so a slow network never keeps
    /// the desk shut; the body joins what was written meanwhile when it comes.
    static let bodyPatience: TimeInterval = 4

    /// For the app delegate, which AppKit makes.
    static weak var shared: AppModel?

    let store: Store
    let sync: SyncEngine
    let notion: LeafNotion
    let credentials: StoredCredentials
    let desk: DeskSettings
    /// Nil when another Leaf already has the library open.
    let lock: LibraryLock?

    @Published private(set) var essays: [EssayMeta] = []
    @Published private(set) var scribbles: [Scribble] = []
    @Published private(set) var connection: Connection?
    @Published private(set) var status: SyncStatus = .idle
    /// Trouble with the files on this Mac.
    @Published private(set) var problem: String?
    @Published var shelf: Shelf = .all
    @Published var selected: String? {
        didSet { if let old = oldValue, old != selected { left(old) } }
    }
    @Published var search = ""
    /// Bumps whenever the store changes, so an open desk can look for news from Notion.
    @Published private(set) var revision = 0

    /// The desk opened last, for the screenshot run.
    weak var openDesk: DeskController?
    /// Every desk there is: each window has its own.
    let desks = NSHashTable<DeskController>.weakObjects()
    var lastEdit = Date.distantPast

    private var pushTask: Task<Void, Never>?
    private var writes: Task<Void, Never>?
    private var retryAfter: TimeInterval = 15
    private var timers: [Timer] = []

    init(home given: LeafHome? = nil, notion: LeafNotion = LeafNotion()) {
        let home = given ?? .fromArguments()
        self.notion = notion
        lock = LibraryLock(dir: home.dir)
        store = Store(dir: home.dir)
        desk = DeskSettings(defaults: home.defaults)
        credentials = StoredCredentials(vault: home.vault)
        sync = SyncEngine(store: store, notion: notion, credentials: credentials)
        Self.shared = self
        guard lock != nil else {
            // Without the library to itself this Leaf only says so and quits.
            DispatchQueue.main.async {
                NSLog("another Leaf has %@", home.dir.path)
                let alert = NSAlert()
                alert.messageText = "Leaf 已经开着了"
                alert.informativeText = "另一个 Leaf 正在用同一份随笔。两个一起写会互相盖掉，所以这一个先退出。"
                alert.runModal()
                NSApp.terminate(nil)
            }
            return
        }
        Task {
            await store.observe { [weak self] in Task { @MainActor in await self?.reload() } }
            await sync.observe { [weak self] s in Task { @MainActor in self?.status = s } }
            await reload()
            await runSync()
        }
        timers.append(Timer.scheduledTimer(withTimeInterval: Self.backgroundEvery, repeats: true) { [weak self] _ in
            Task { @MainActor in await self?.runSync() }
        })
        timers.append(Timer.scheduledTimer(withTimeInterval: Self.openRefreshEvery, repeats: true) { [weak self] _ in
            Task { @MainActor in await self?.refreshOpen() }
        })
        NotificationCenter.default.addObserver(forName: NSApplication.didBecomeActiveNotification, object: nil, queue: .main) { [weak self] _ in
            // Back at the window: the open essay is fetched first, the rest follows.
            Task { @MainActor in
                await self?.refreshOpen(force: true)
                await self?.runSync()
            }
        }
    }

    func reload() async {
        let list = await store.essays
        essays = list.sorted { a, b in a.pinned != b.pinned ? a.pinned : a.editedAt > b.editedAt }
        scribbles = await store.scribbles
        connection = await store.connection
        problem = await store.problem
        revision += 1
        await closeIfGone()
    }

    /// The open essay was deleted in Notion: its desk closes, unless something is being written in it (the
    /// write then keeps the essay).
    private func closeIfGone() async {
        guard let id = selected, await store.essay(id) == nil else { return }
        await settle()
        guard await store.essay(id) == nil, selected == id, !desks.allObjects.contains(where: { $0.essayId == id && $0.unwritten }) else { return }
        selected = nil
    }

    var tags: [String] {
        Array(Set(essays.flatMap(\.tags))).sorted { $0.localizedStandardCompare($1) == .orderedAscending }
    }

    var colors: [NotionColor] {
        NotionColor.allCases.filter { c in c != .default && essays.contains { $0.color == c } }
    }

    var shown: [EssayMeta] {
        let q = search.trimmingCharacters(in: .whitespaces)
        return essays.filter { e in
            switch shelf {
            case .all, .wall: break
            case .color(let c): if e.color != c { return false }
            case .tag(let t): if !e.tags.contains(t) { return false }
            }
            return q.isEmpty || e.title.localizedCaseInsensitiveContains(q) || e.preview.localizedCaseInsensitiveContains(q)
        }
    }

    // ---- writing ----

    func newEssay() {
        Task {
            let meta = await store.newEssay()
            shelf = .all
            selected = meta.id
        }
    }

    /// Makes sure the essay's body is here, for a desk about to show it.
    func open(_ essayId: String) async {
        await settle()
        guard let page = await store.page(essayId) else { return }
        if page.bodyLoaded { return }
        let fetch = Task { await sync.loadBody(essayId) }
        // A body Leaf has, only maybe not the newest: show it now, the desk takes the news in.
        if !page.blocks.isEmpty { return }
        await withCheckedContinuation { (done: CheckedContinuation<Void, Never>) in
            var waiting = true
            func go() { if waiting { waiting = false; done.resume() } }
            Task { await fetch.value; go() }
            Task { try? await Task.sleep(nanoseconds: UInt64(Self.bodyPatience * 1_000_000_000)); go() }
        }
    }

    /// The desk wrote: blocks to the store (and its outbox) now, Notion once the pen rests. One after the
    /// other, so an older copy never lands on a newer one.
    func wrote(_ essayId: String, _ write: DeskWrite) {
        let before = writes
        writes = Task {
            await before?.value
            await store.updateEssay(essayId, title: write.title, blocks: write.blocks, base: write.base, gone: write.gone)
            await store.saveOrigins(essayId, write.origins)
            schedulePush()
        }
    }

    /// Waits until everything the desks handed over is in the store.
    func settle() async {
        while let last = writes {
            await last.value
            if writes == last { writes = nil }
        }
    }

    /// Everything typed so far, in every window, on this Mac's disk: before quitting, connecting, leaving.
    func flush() async {
        desks.allObjects.forEach { $0.writeNow(finishing: true) }
        await settle()
    }

    /// An essay was left: a new one nobody wrote in goes.
    private func left(_ essayId: String) {
        for desk in desks.allObjects where desk.essayId == essayId { desk.writeNow(finishing: true) }
        Task {
            await settle()
            if selected != essayId { await store.discardIfUntouched(essayId) }
        }
    }

    func schedulePush(after delay: TimeInterval = AppModel.pushAfter) {
        pushTask?.cancel()
        pushTask = Task {
            try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
            if Task.isCancelled { return }
            let result = await sync.run(pull: false)
            if !Task.isCancelled { retry(result) }
        }
    }

    /// Offline or throttled: what waits is tried again soon, then ever less often.
    private func retry(_ result: RunResult) {
        guard result == .retryLater else { retryAfter = 15; return }
        schedulePush(after: retryAfter)
        retryAfter = min(retryAfter * 2, Self.backgroundEvery)
    }

    /// ⌘S: write what the desks hold now and send it.
    func saveNow() {
        desks.allObjects.forEach { $0.writeNow() }
        schedulePush(after: 0.2)
    }

    func runSync() async {
        guard connection != nil else { return }
        retry(await sync.run())
    }

    /// 资源集中在当前这篇: only the open essay is fetched again, and only while this window is in front
    /// and the writer has paused.
    func refreshOpen(force: Bool = false) async {
        guard connection != nil, let id = selected, NSApp.isActive else { return }
        if !force && Date().timeIntervalSince(lastEdit) < Self.restBeforeRefresh { return }
        await sync.refreshBody(id)
    }

    func setColor(_ essayId: String, _ color: NotionColor) {
        Task {
            await store.updateEssay(essayId, color: color)
            schedulePush()
        }
    }

    func togglePinned(_ essayId: String) {
        Task {
            guard let meta = await store.essay(essayId) else { return }
            await store.updateEssay(essayId, pinned: !meta.pinned)
            schedulePush()
        }
    }

    func delete(_ essayId: String) {
        Task {
            if selected == essayId { selected = nil }
            await store.deleteEssay(essayId)
            schedulePush()
        }
    }

    func addScribble(_ text: String, color: NotionColor) {
        let clean = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        Task {
            _ = await store.addScribble(clean, color: color)
            schedulePush()
        }
    }

    // ---- connecting ----

    /// Connects, signs in again (everything here stays, and what waits is sent) or moves to another
    /// database. Returns 0 when done, or how many unsent changes need the person's word first, with nothing
    /// changed.
    func connect(credential: NotionCredential, workspace: String, picked: DataSourceInfo, unsent: Unsent? = nil) async throws -> Int {
        let current = await store.connection
        let moving = current != nil && current?.dataSourceId != picked.id
        if moving && unsent == nil {
            await flush()
            let count = await store.unsentCount()
            if count > 0 { return count }
        }
        let c = try await SyncEngine.connection(notion, token: credential.accessToken, workspace: workspace, picked: picked, current: current)
        await flush()
        if moving { selected = nil }
        // The login first: it is the one step that can fail, and then nothing has changed.
        let before = await credentials.current()
        let (store, credentials) = (store, credentials)
        let change: @Sendable () async throws -> Int = {
            guard await credentials.replace(with: credential) else { throw CredentialNotSaved() }
            let asked = await store.connect(c, unsent: unsent)
            if asked > 0, let before { _ = await credentials.replace(with: before) }
            return asked
        }
        let asked = try await moving ? sync.alone(change) : change()
        if asked > 0 { return asked }
        await reload()
        Task { await runSync() }
        return 0
    }

    /// Forgets the login and every local copy, unless more than [confirmed] unsent changes would go with
    /// them: then it returns how many there are and does nothing.
    func disconnect(confirmed: Int = 0) async -> Int {
        await flush()
        let count = await store.unsentCount()
        if count > confirmed { return count }
        selected = nil
        let (store, credentials) = (store, credentials)
        return await sync.alone {
            let asked = await store.disconnect(confirmed: confirmed)
            if asked == 0 { await credentials.clear() }
            return asked
        }
    }
}
