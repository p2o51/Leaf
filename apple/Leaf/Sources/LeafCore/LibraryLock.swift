import Foundation

/// Keeps a second Leaf off the same library folder: each would write its own index over the other's.
/// Held until the process ends, however it ends.
public final class LibraryLock: Sendable {
    private let file: Int32

    /// Nil when another Leaf has the folder.
    public init?(dir: URL) {
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        file = open(dir.appendingPathComponent(".lock").path, O_CREAT | O_RDWR | O_CLOEXEC, 0o600)
        if file >= 0, flock(file, LOCK_EX | LOCK_NB) != 0 {
            close(file)
            return nil
        }
    }

    deinit { if file >= 0 { close(file) } }
}
