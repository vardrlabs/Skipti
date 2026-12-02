import Foundation

/// D-269 (decisions 384 to 386): the ONE place the app gets the keystore for its vault. Every vault open goes through
/// `VaultGate.open(path:)`, which asks `forOpen(path:)`; every erase asks `forErase(path:)`. Nothing else in the app
/// makes a `KeychainKeystore` (a source guard in KeyLockTests counts it), so XCTest can put a fake behind every open
/// path by swapping `platform`, and the key-bound lock (Tasks 2 and 3) changes only `forOpen`.
///
/// D-269 Task 3: `forOpen` answers the held key while the vault key is bound (`bound`); `forErase` removes every copy.
/// Android's twin is `VaultKeys` in VaultKeys.kt.
enum VaultKeys {
    private static let lock = NSLock()
    private static var provider: (String) -> SkiptiKeystore = { _ in KeychainKeystore() }

    /// The platform keystore for a vault path: the Keychain. A test swaps it for its own vault path only and keeps the
    /// previous provider for every other path (the hosted suite runs inside the app, whose own vault must keep its key).
    static var platform: (String) -> SkiptiKeystore {
        get { lock.withLock { provider } }
        set { lock.withLock { provider = newValue } }
    }

    private static var boundCheck: (String) -> Bool = { path in
        isApp(path) && KeychainLockKeys.app().isBound()
    }
    private static var boundEraser: (String) -> Void = { path in
        guard isApp(path) else { return }
        try? KeychainLockKeys.app().deleteBound()
        BoundMarker().clear()
        PendingToken.Defaults().clear()
        // D-269 fix wave (decision 398 with 394's rule): the notice answered for this ledger goes with it.
        UserDefaults.standard.removeObject(forKey: AppLock.noticeKey)
    }

    /// D-269 Task 3 (decision 384): whether the vault key at a path is stored BOUND (the lock is on and the key needs
    /// the person): the bound marker, or a bound Keychain item. Only the app's own vault can be bound; a test swaps it
    /// for its own path. Android's twin is `VaultKeys.bound`.
    static var bound: (String) -> Bool {
        get { lock.withLock { boundCheck } }
        set { lock.withLock { boundCheck = newValue } }
    }

    /// D-269 Task 3: what an erase removes beside the platform keystore's item: the bound item, its marker and the
    /// pending FCM token (nothing of the erased ledger stays). None needs authentication.
    static var eraseBound: (String) -> Void {
        get { lock.withLock { boundEraser } }
        set { lock.withLock { boundEraser = newValue } }
    }

    /// The app's own vault (the one a bound key can belong to).
    static func isApp(_ path: String) -> Bool {
        URL(fileURLWithPath: path).standardizedFileURL.path
            == URL(fileURLWithPath: AppearanceDefault.defaultVaultPath()).standardizedFileURL.path
    }

    /// What a vault open reads its key from: while the key is bound, ONLY the in-memory holder (filled by one
    /// authentication at the unlock, zeroed when the lock closes: it throws while empty, so a locked open fails closed
    /// and core never provisions a new key over a bound one); otherwise the platform keystore, as before.
    static func forOpen(path: String) -> SkiptiKeystore {
        bound(path) ? HeldKeystore(holder: .shared) : platform(path)
    }

    /// What an erase destroys: the platform keystore's item, the bound item and its marker, the pending token and the
    /// held key, whatever the lock's state (deleting needs no authentication, so an erase works while the lock is
    /// closed). Every part is tried; the first failure is thrown after the rest ran.
    static func forErase(path: String) -> SkiptiKeystore {
        ErasingKeystore(platform: platform(path)) { eraseBound(path) }
    }

    /// The vault at `path` cannot open without the person now: its key is bound and not held. The no-user paths wait
    /// on it (decision 385).
    static func needsUser(path: String) -> Bool { bound(path) && !KeyHolder.shared.isHeld }
}

/// D-269 Task 3: the erase's keystore. `destroy` removes the platform item, then (even if that threw) the bound copies
/// and the held key; the platform's failure is rethrown once the rest ran. It never loads or provisions.
final class ErasingKeystore: SkiptiKeystore, @unchecked Sendable {
    private let platform: SkiptiKeystore
    private let rest: () -> Void

    init(platform: SkiptiKeystore, rest: @escaping () -> Void) {
        self.platform = platform
        self.rest = rest
    }

    func provision(key: Data) throws -> () { try platform.provision(key: key) }
    func load() throws -> Data? { try platform.load() }

    func destroy() throws -> () {
        var first: Error?
        do { try platform.destroy() } catch { first = error }
        rest()
        KeyHolder.shared.zero()
        if let first { throw first }
    }
}

/// D-269 (decision 384): the unwrapped vault key while the app is unlocked, in memory only, in one buffer. Every open of
/// a bound vault reads it through `HeldKeystore` (D-269 Task 3).
///
/// `read` fails closed: a holder that holds nothing (never filled, or zeroed) THROWS. It never answers an empty key,
/// and never nil (nil would make skrin provision a new key, which `HeldKeystore` refuses anyway).
///
/// What zeroing can and cannot promise in a managed language: `zero` overwrites this holder's own buffer in place with
/// `memset_s` (which the compiler may not drop), and the buffer is allocated once, written in place and never handed
/// out, so no copy-on-write duplicate of it exists. It cannot reach copies made elsewhere: the `Data` a caller passed
/// to `put`, the bytes UniFFI lowers into a `RustBuffer` for core on every open (core zeroes its own `VaultKey`, D-236),
/// SQLCipher's copy inside an open connection, registers, or pages the OS swapped or compressed. `read`'s copy is
/// zeroed when that `Data` is released (a zeroing deallocator), unless something copied it first. Nothing is locked
/// into RAM (`mlock`). A memory dump of a running, unlocked app is outside the threat model (decision 384; A6/A7 assume
/// a locked or stolen phone).
final class KeyHolder: @unchecked Sendable {
    static let shared = KeyHolder()
    static let keyLength = 32
    /// Why a read of an empty holder fails (a `StoreError.Keystore`, so the recovery screen's describer names it).
    static let notHeld = "the vault key is not held: SKIPTI is locked"
    static let wrongLength = "a held vault key must be 32 bytes"

    private let lock = NSLock()
    /// The one buffer. Written only through `withUnsafeMutableBytes` (in place) and never reassigned or copied out.
    private var bytes = [UInt8](repeating: 0, count: KeyHolder.keyLength)
    private var held = false

    var isHeld: Bool { lock.withLock { held } }

    /// Holds `key` (exactly 32 bytes; anything else throws and leaves the holder as it was).
    func put(_ key: Data) throws {
        guard key.count == Self.keyLength else { throw StoreError.Keystore(Self.wrongLength) }
        lock.lock()
        defer { lock.unlock() }
        bytes.withUnsafeMutableBytes { dst in
            key.withUnsafeBytes { src in dst.copyMemory(from: src) }
        }
        held = true
    }

    /// A copy of the held key for one open, zeroed when it is released. Throws when nothing is held (fails closed).
    func read() throws -> Data {
        lock.lock()
        defer { lock.unlock() }
        guard held else { throw StoreError.Keystore(Self.notHeld) }
        let count = Self.keyLength
        let copy = UnsafeMutableRawPointer.allocate(byteCount: count, alignment: 1)
        bytes.withUnsafeBytes { src in copy.copyMemory(from: src.baseAddress!, byteCount: count) }
        return Data(bytesNoCopy: copy, count: count, deallocator: .custom { pointer, length in
            _ = memset_s(pointer, length, 0, length)
            pointer.deallocate()
        })
    }

    /// Overwrites the held bytes in place, then forgets them. Idempotent: zeroing an empty holder is a no-op.
    func zero() {
        lock.lock()
        defer { lock.unlock() }
        Self.wipe(&bytes)
        held = false
    }

    /// Overwrites a buffer in place with `memset_s`, which the optimiser may not remove.
    static func wipe(_ buffer: inout [UInt8]) {
        buffer.withUnsafeMutableBytes { raw in
            guard let base = raw.baseAddress else { return }
            _ = memset_s(base, raw.count, 0, raw.count)
        }
    }

    #if DEBUG
    /// For the tests only: a fresh copy of the raw buffer as it stands, held or not (proves `zero` overwrote it). D-269
    /// Task 2 (Task 1's review): Debug builds only, because the copy has no zeroing deallocator; a Release build has no
    /// way to copy the key out of the holder.
    func storageSnapshot() -> [UInt8] { lock.withLock { bytes.map { $0 } } }
    #endif
}

/// D-269 (decision 384): a keystore that answers from a `KeyHolder`, for the key-bound lock's opens (`VaultKeys.forOpen`
/// while the key is bound). It never makes or stores a key: keys are born in core (D-66) and provisioned through
/// the platform keystore, so `provision` refuses; `destroy` zeroes the holder (the platform item is `forErase`'s).
final class HeldKeystore: SkiptiKeystore, @unchecked Sendable {
    static let refusesProvision = "a held key is never provisioned: keys are made in core and kept by the platform"
    let holder: KeyHolder

    init(holder: KeyHolder = .shared) {
        self.holder = holder
    }

    func provision(key: Data) throws -> () {
        throw StoreError.Keystore(Self.refusesProvision)
    }

    func load() throws -> Data? {
        try holder.read()
    }

    func destroy() throws -> () {
        holder.zero()
    }
}
