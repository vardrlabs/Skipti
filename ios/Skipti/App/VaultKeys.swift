import Foundation

/// D-269 (decisions 384 to 386): the ONE place the app gets the keystore for its vault. Every vault open goes through
/// `VaultGate.open(path:)`, which asks `forOpen(path:)`; every erase asks `forErase(path:)`. Nothing else in the app
/// makes a `KeychainKeystore` (a source guard in KeyLockTests counts it), so XCTest can put a fake behind every open
/// path by swapping `platform`, and the key-bound lock (Tasks 2 and 3) changes only `forOpen`.
///
/// Today both answer with the platform keystore, so the app behaves exactly as before: the Keychain item as
/// `KeychainKeystore` stores it. Android's twin is `VaultKeys` in VaultKeys.kt.
enum VaultKeys {
    private static let lock = NSLock()
    private static var provider: (String) -> SkiptiKeystore = { _ in KeychainKeystore() }

    /// The platform keystore for a vault path: the Keychain. A test swaps it for its own vault path only and keeps the
    /// previous provider for every other path (the hosted suite runs inside the app, whose own vault must keep its key).
    static var platform: (String) -> SkiptiKeystore {
        get { lock.withLock { provider } }
        set { lock.withLock { provider = newValue } }
    }

    /// What a vault open reads its key from. Today the platform keystore itself.
    static func forOpen(path: String) -> SkiptiKeystore { platform(path) }

    /// What an erase destroys: always the platform keystore, held key or not (deleting the item needs no
    /// authentication, so an erase works while the lock is closed).
    static func forErase(path: String) -> SkiptiKeystore { platform(path) }
}

/// D-269 (decision 384): the unwrapped vault key while the app is unlocked, in memory only, in one buffer. Not used to
/// gate anything yet (the platform keystore still answers every open); `HeldKeystore` is how the key-bound lock will
/// read it.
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

/// D-269 (decision 384): a keystore that answers from a `KeyHolder`, for the key-bound lock's opens (Tasks 2 and 3).
/// Not wired into `VaultKeys` yet. It never makes or stores a key: keys are born in core (D-66) and provisioned through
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
