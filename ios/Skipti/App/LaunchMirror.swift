import Foundation

/// D-269 (decision 385): the launch flags the launch reads from the vault BEFORE the lock decides (`loadGate` in
/// SkiptiApp.swift: whether this phone launched before, whether the vault has an account owner, the signed-in mark,
/// whether the welcome is pending, whether a push token delete is still owed), mirrored as booleans outside the vault,
/// so a key-bound lock can decide without opening it (D-269 Task 3: the lock decides before the vault opens; `seed`
/// rewrites them from each launch's open).
///
/// The vault stays the truth: the mirror is written only after a vault write of one of these keys succeeded
/// (`LedgerStore.kvSet` / `setKvFlag`, the only writers of these keys), and forgotten when the vault is erased
/// (`LedgerErase.erase`). Booleans only: never the owner's uid or any other vault value. Android's twin is
/// LaunchMirror.kt (it mirrors four: Android has no signed-in mark, decision 117 is iOS's Firebase gate).
enum LaunchFlag: String, CaseIterable {
    case launchedBefore = "launch-mirror/launched-before"
    case hasAccount = "launch-mirror/has-account"
    case signedIn = "launch-mirror/signed-in"
    case welcomePending = "launch-mirror/welcome-pending"
    case deleteOwed = "launch-mirror/delete-owed"

    /// The vault key this flag mirrors.
    var vaultKey: String {
        switch self {
        case .launchedBefore: return VaultRecovery.launchedFlag
        case .hasAccount: return Account.ownerKey
        case .signedIn: return Account.signedInKey
        case .welcomePending: return WelcomeGate.pendingKey
        case .deleteOwed: return Push.deleteOwedKey
        }
    }

    /// The boolean a vault value mirrors to, read exactly as the launch reads it; nil means absent (only the signed-in
    /// mark has an absent state: an empty value is "never written", `Account.signedInMark`).
    func mirrored(_ value: Data) -> Bool? {
        switch self {
        case .launchedBefore, .welcomePending: return value == Data([1])
        case .hasAccount, .deleteOwed: return !value.isEmpty
        case .signedIn: return value.isEmpty ? nil : value == Data("1".utf8)
        }
    }

    static func of(vaultKey: String) -> LaunchFlag? { allCases.first { $0.vaultKey == vaultKey } }
}

final class LaunchMirror: @unchecked Sendable {
    /// The app's vault and the app's own defaults.
    static let shared = LaunchMirror(defaults: .standard, vaultPath: AppearanceDefault.defaultVaultPath())

    let defaults: UserDefaults
    let vaultPath: String

    init(defaults: UserDefaults, vaultPath: String) {
        self.defaults = defaults
        self.vaultPath = Self.normal(vaultPath)
    }

    private static let lock = NSLock()
    private static var attached: [LaunchMirror] = []

    /// A test's own mirror (its own vault path and defaults suite), beside the app's.
    static func attach(_ mirror: LaunchMirror) { lock.withLock { attached.append(mirror) } }

    static func detach(_ mirror: LaunchMirror) { lock.withLock { attached.removeAll { $0 === mirror } } }

    /// The mirror of the vault at `path`, nil for any other vault (a test's, an export's).
    static func mirror(for path: String) -> LaunchMirror? {
        let path = normal(path)
        if shared.vaultPath == path { return shared }
        return lock.withLock { attached.first { $0.vaultPath == path } }
    }

    /// After a vault write of `key` succeeded: a mirrored key's mirror follows the value written.
    static func follow(path: String, key: String, value: Data) {
        guard let flag = LaunchFlag.of(vaultKey: key), let mirror = mirror(for: path) else { return }
        mirror.set(flag, flag.mirrored(value))
    }

    /// D-269 Task 3 (decisions 386, 394): the vault opened at a launch, so every flag's mirror is rewritten from it: an
    /// install from before the mirrors gets them at its first launch after the update, and a mirror a crash left one
    /// write behind is repaired. A vault value that is absent removes the mirror; a read that fails leaves that flag's
    /// mirror as it was. Android's twin is `LaunchMirror.seed`.
    static func seed(path: String, read: (String) throws -> Data?) {
        guard let mirror = mirror(for: path) else { return }
        for flag in LaunchFlag.allCases {
            let value: Data?
            do { value = try read(flag.vaultKey) } catch { continue }
            mirror.set(flag, value.flatMap { flag.mirrored($0) })
        }
    }

    /// The vault at `path` was erased: every flag of it is forgotten (absent, as on a new install).
    static func forget(vaultPath: String) {
        guard let mirror = mirror(for: vaultPath) else { return }
        for flag in LaunchFlag.allCases { mirror.set(flag, nil) }
    }

    /// The mirrored value, nil when absent.
    func read(_ flag: LaunchFlag) -> Bool? {
        defaults.object(forKey: flag.rawValue) == nil ? nil : defaults.bool(forKey: flag.rawValue)
    }

    private func set(_ flag: LaunchFlag, _ value: Bool?) {
        if let value { defaults.set(value, forKey: flag.rawValue) } else { defaults.removeObject(forKey: flag.rawValue) }
    }

    private static func normal(_ path: String) -> String { URL(fileURLWithPath: path).standardizedFileURL.path }
}
