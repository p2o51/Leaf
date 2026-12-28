import AppKit
import AuthenticationServices
import LeafCore
import Security
import SwiftUI

struct SettingsView: View {
    var body: some View {
        TabView {
            ConnectionPane().tabItem { Label("Notion", systemImage: "link") }
            AppearancePane().tabItem { Label("写作台", systemImage: "square.and.pencil") }
        }
        .frame(width: 520, height: 400)
    }
}

struct AppearancePane: View {
    @EnvironmentObject var desk: DeskSettings

    var body: some View {
        Form {
            Picker("字体", selection: $desk.font) { ForEach(DeskFont.allCases) { Text($0.label).tag($0) } }
            Slider(value: $desk.textSize, in: 13...24, step: 1) { Text("字号 \(Int(desk.textSize))") }
            Picker("专注", selection: $desk.focus) { ForEach(DeskSettings.Focus.allCases) { Text($0.label).tag($0) } }
            Toggle("打字机", isOn: $desk.typewriter)
            Toggle("文风检查", isOn: $desk.style)
            Toggle("显示来源（粘贴的字）", isOn: $desk.origins)
            Text("字体是 IBM Plex（OFL），中文跟随系统字体。来源标记只存在这台 Mac 上，不写进 Notion。")
                .font(.caption).foregroundStyle(.secondary)
        }
        .padding()
    }
}

/// Connect: sign in with Notion (through the shared OAuth relay) or paste an integration token, then
/// pick the database.
struct ConnectionPane: View {
    @EnvironmentObject var model: AppModel
    @State private var token = ""
    @State private var credential: NotionCredential?
    @State private var workspace = ""
    @State private var sources: [DataSourceInfo] = []
    @State private var picked: String?
    @State private var busy = false
    @State private var error: String?
    @State private var auth = WebAuth()
    /// Unsent changes that need a word before they are dropped or moved; nil when nothing is asked.
    @State private var question: Question?

    enum Question {
        case disconnect(Int)
        case move(Int, from: String)

        var title: String {
            switch self {
            case .disconnect(let count): return "\(count) 处修改还没传到 Notion"
            case .move(let count, let from): return "\(count) 处修改还没传到「\(from)」"
            }
        }
    }

    var body: some View {
        Form {
            if let c = model.connection, credential == nil {
                LabeledContent("工作区", value: c.workspace)
                LabeledContent("数据库", value: c.databaseName)
                Button("重新登录") { Task { await signIn() } }.disabled(busy)
                Button("断开连接") { Task { await disconnect() } }.disabled(busy)
                Text("重新登录不会动这台 Mac 上的随笔，没传完的会接着传。断开后这台 Mac 上的副本会删掉，Notion 里的不动。")
                    .font(.caption).foregroundStyle(.secondary)
                if case .needsAttention(let message) = model.status { Text(message).foregroundStyle(.orange) }
            } else if credential != nil {
                Picker("用哪个数据库", selection: $picked) {
                    Text("请选择").tag(String?.none)
                    ForEach(sources) { Text($0.name).tag(Optional($0.id)) }
                }
                Button("连接") { Task { await connect() } }.disabled(picked == nil || busy)
                Button("取消") { credential = nil; error = nil }.disabled(busy)
                Text("Leaf 会在缺字段时补上「类型」「卡片颜色」「置顶」，并找到或新建「涂鸦墙」那一行。")
                    .font(.caption).foregroundStyle(.secondary)
            } else {
                Button("用 Notion 登录") { Task { await signIn() } }.disabled(busy)
                Divider()
                SecureField("或者粘贴内部集成 token（ntn_…）", text: $token)
                Button("用 token 连接") { Task { await use(.integration(token.trimmingCharacters(in: .whitespacesAndNewlines))) } }
                    .disabled(token.trimmingCharacters(in: .whitespaces).isEmpty || busy)
            }
            if busy { ProgressView().controlSize(.small) }
            if let error { Text(error).foregroundStyle(.orange) }
        }
        .padding()
        .alert(question?.title ?? "", isPresented: Binding(get: { question != nil }, set: { if !$0 { question = nil } }), presenting: question) { question in
            switch question {
            case .disconnect(let count):
                Button("断开并丢弃", role: .destructive) { Task { await disconnect(confirmed: count) } }
            case .move(let count, _):
                Button("传到新库") { Task { await connect(.carry) } }
                Button("丢弃", role: .destructive) { Task { await connect(.discard(count)) } }
            }
            Button("取消", role: .cancel) {}
        }
    }

    private func disconnect(confirmed: Int = 0) async {
        busy = true
        defer { busy = false }
        let count = await model.disconnect(confirmed: confirmed)
        if count > 0 { question = .disconnect(count) }
    }

    private func signIn() async {
        busy = true
        defer { busy = false }
        error = nil
        let relay = NotionOAuthRelay()
        var bytes = [UInt8](repeating: 0, count: 24)
        _ = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        let state = bytes.map { String(format: "%02x", $0) }.joined()
        do {
            let callback = try await auth.start(relay.startURL(state: state), scheme: NotionOAuthConfig.scheme)
            switch NotionOAuthRelay.code(from: callback, expectedState: state) {
            case .success(nil): return
            case .success(let code?):
                let credential = try await relay.exchange(code: code)
                await use(credential)
            case .failure: error = "Notion 没有完成授权，请再试一次"
            }
        } catch let e as NotionFailure {
            error = e.message
        } catch {
            // Closed the sign-in window: nothing to say.
        }
    }

    private func use(_ c: NotionCredential) async {
        busy = true
        defer { busy = false }
        error = nil
        do {
            let (ws, list) = try await SyncEngine.discover(model.notion, token: c.accessToken)
            workspace = ws
            sources = list
            credential = c
            picked = list.count == 1 ? list[0].id : nil
            // Signing in again: straight back to the database Leaf already uses.
            if let current = model.connection, list.contains(where: { $0.id == current.dataSourceId }) {
                picked = current.dataSourceId
                await connect()
            }
            if list.isEmpty { error = "这个连接还看不到数据库：在 Notion 里把数据库分享给它" }
        } catch let e as NotionFailure {
            error = e.message
        } catch {
            self.error = NotionFailure.unavailable.message
        }
    }

    private func connect(_ unsent: Unsent? = nil) async {
        guard let c = credential, let id = picked, let source = sources.first(where: { $0.id == id }) else { return }
        busy = true
        defer { busy = false }
        do {
            let asked = try await model.connect(credential: c, workspace: workspace, picked: source, unsent: unsent)
            if asked > 0 {
                question = .move(asked, from: model.connection?.databaseName ?? "Notion")
                return
            }
            credential = nil
            token = ""
        } catch let e as NotionFailure {
            error = e.message
        } catch is CredentialNotSaved {
            error = "钥匙串没收下这次登录，别的都没动，请再试一次"
        } catch {
            self.error = NotionFailure.unavailable.message
        }
    }
}

/// ASWebAuthenticationSession catches the relay's `leaf://notion-oauth` redirect itself.
final class WebAuth: NSObject, ASWebAuthenticationPresentationContextProviding {
    private var session: ASWebAuthenticationSession?

    @MainActor
    func start(_ url: URL, scheme: String) async throws -> URL {
        try await withCheckedThrowingContinuation { continuation in
            // Answered once: a session that won't start may also call its handler.
            let once = Answer(continuation)
            let s = ASWebAuthenticationSession(url: url, callbackURLScheme: scheme) { @Sendable callback, error in
                once.give(callback.map(Result.success) ?? .failure(error ?? CancellationError()))
            }
            s.presentationContextProvider = self
            s.prefersEphemeralWebBrowserSession = false
            session = s
            if !s.start() { once.give(.failure(CancellationError())) }
        }
    }

    private final class Answer: @unchecked Sendable {
        private let lock = NSLock()
        private var continuation: CheckedContinuation<URL, Error>?
        init(_ c: CheckedContinuation<URL, Error>) { continuation = c }
        func give(_ result: Result<URL, Error>) {
            let c = lock.withLock { defer { continuation = nil }; return continuation }
            c?.resume(with: result)
        }
    }

    func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        MainActor.assumeIsolated { NSApp.keyWindow ?? NSApp.windows.first ?? ASPresentationAnchor() }
    }
}
