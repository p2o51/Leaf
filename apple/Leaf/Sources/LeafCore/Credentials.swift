import Foundation

/// Where the sync engine gets its token, and a fresh one after Notion answers 401 (OAuth refresh).
/// The Mac app backs it with the Keychain; nothing in LeafCore writes a secret to a file.
public protocol Credentials: Sendable {
    func token() async -> String?
    /// A token to retry with after [stale] was turned down, or nil when only signing in again helps (a
    /// pasted token can't be refreshed). Throws when the refresh failed for now.
    func refreshed(stale: String) async throws -> String?
}

/// The one place a credential is kept.
public protocol CredentialVault: Sendable {
    func read() -> NotionCredential?
    func write(_ credential: NotionCredential) -> Bool
    func clear()
}

/// A vault that forgets with the process: for tests, the screenshot run and a separate data folder.
public final class MemoryVault: CredentialVault, @unchecked Sendable {
    private let lock = NSLock()
    private var held: NotionCredential?

    public init(_ credential: NotionCredential? = nil) { held = credential }

    public func read() -> NotionCredential? { lock.withLock { held } }
    public func write(_ credential: NotionCredential) -> Bool { lock.withLock { held = credential }; return true }
    public func clear() { lock.withLock { held = nil } }
}

/// The signed-in credential. Each refresh rotates both tokens and spends the old pair, so only one runs at
/// a time, it is never cut short, and the new pair is held here even when the vault won't take it.
public actor StoredCredentials: Credentials {
    private let vault: CredentialVault
    private let relay: NotionOAuthRelay
    private var held: NotionCredential?
    private var unsaved = false
    private var refreshing: Task<NotionCredential, Error>?

    public init(vault: CredentialVault, relay: NotionOAuthRelay = NotionOAuthRelay()) {
        self.vault = vault
        self.relay = relay
    }

    public func current() -> NotionCredential? {
        if held == nil { held = vault.read() }
        if unsaved, let held { unsaved = !vault.write(held) }
        return held
    }

    public func token() -> String? { current()?.accessToken }

    /// Signed in, or in again. False when the vault wouldn't keep it; then nothing has changed.
    public func replace(with credential: NotionCredential) -> Bool {
        guard vault.write(credential) else { return false }
        held = credential
        unsaved = false
        return true
    }

    public func clear() {
        vault.clear()
        held = nil
        unsaved = false
    }

    public func refreshed(stale: String) async throws -> String? {
        guard let old = current() else { return nil }
        // Somebody else refreshed it, or signed in again, in the meantime.
        if old.accessToken != stale { return old.accessToken }
        guard case .oauth(_, let spent) = old else { return nil }
        let job = refreshing ?? Task { [relay] in try await relay.refresh(spent) }
        refreshing = job
        let answer = await job.result
        if refreshing == job { refreshing = nil }
        // Signed in again or disconnected while the relay was asked: the new pair belongs to nothing current.
        guard held == old else { return held?.accessToken == stale ? nil : held?.accessToken }
        do {
            let fresh = try answer.get()
            held = fresh
            unsaved = !vault.write(fresh)
            return fresh.accessToken
        } catch NotionFailure.unauthorized {
            return nil
        }
    }
}
