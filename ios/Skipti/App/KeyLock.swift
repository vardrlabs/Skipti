import Foundation
import LocalAuthentication
import Security

/// D-269 (decisions 384 to 386, 395): the key-bound app lock, the twin of Android's KeyLock.kt. With the lock on, the
/// vault key (born in core, D-66, unchanged) is stored as a Keychain item under an access control of `.userPresence`
/// (Face ID, Touch ID or the passcode), readable only while this iPhone has a passcode: one authentication (an
/// `LAContext` that has just evaluated `.deviceOwnerAuthentication`, then one Keychain read with that context) releases
/// it into the in-memory `KeyHolder`, every vault open reads it from there (`VaultKeys.forOpen` answers `HeldKeystore`
/// while the key is bound), and the lock closing zeroes the holder. With the lock off the key is stored as before
/// (`LockKeys.plain`, the platform keystore, `KeychainKeystore`).
///
/// The phone half (`KeychainLockKeys`) sits behind `LockKeys`, and its Keychain and `LAContext` sit behind two smaller
/// seams (`BoundItem`, `LockAuthenticator`), so XCTest drives `KeyLock` (every order, every failure) and the release's
/// own mapping on fakes; the real Keychain and prompt are proven on a device.

/// What one authentication of the bound key gave.
enum LockRelease {
    /// The vault key, read with the authenticated context. The receiver wipes it.
    case key(Data)
    /// The person cancelled, or the prompt ended without an authentication.
    case refused
    /// The bound item could not be read (never the person's doing).
    case broken
    /// The bound item is gone: iOS deletes a passcode-only item when the passcode is removed.
    case invalidated
}

/// Why a release is asked for (the system prompt's reason says it).
enum LockPurpose: Equatable {
    case unlock, turnOn, turnOff
}

/// The two places the vault key can be stored, and the one authentication that releases the bound one. Android's twin
/// is `LockKeys` in KeyLock.kt.
protocol LockKeys: AnyObject {
    /// The key as stored with the lock off (no authentication), or nil when there is none.
    func plain() throws -> Data?
    /// Stores `key` with the lock off (as before D-269).
    func storePlain(_ key: Data) throws
    /// Deletes the lock-off item (no authentication needed).
    func deletePlain() throws
    /// Whether a bound item exists, or may (the key needs the person).
    func isBound() -> Bool
    /// Stores `key` as the bound item (no authentication: the `release` that follows is the read-back).
    func storeBound(_ key: Data) throws
    /// Deletes the bound item (no authentication needed).
    func deleteBound() throws
    /// One authentication that reads the bound key. On the main actor, as every lock step is (`KeyLock`).
    @MainActor func release(_ purpose: LockPurpose) async -> LockRelease
    /// D-269 fix wave (I3): whether this phone can use the lock now (a passcode is set). Without one the bound item
    /// cannot be made or read, and the lock is not available (as at launch): the key stays in today's storage.
    func canLock() -> Bool
    /// D-269 fix wave (C1, I1): one authentication that releases NO key, for the two moments the vault key must stay in
    /// today's storage while the lock is closed: a bind that could not be stored (the unlock still opens, never a lockout
    /// while the old item reads), and a vault whose key is missing (the screen that says so, with its erase, is reached
    /// only through the person). Never on the normal path. Android's twin is `LockKeys.confirm`.
    @MainActor func confirm(_ purpose: LockPurpose) async -> LockConfirm
}

/// What `LockKeys.confirm` gave.
enum LockConfirm: Equatable {
    case passed
    case refused
    /// No authentication could be asked for (no passcode).
    case unavailable
}

/// How a lock operation ended.
enum LockOutcome: Equatable {
    case opened
    case refused
    case failed(Why)

    enum Why: Equatable {
        /// The bound item is gone for good (the passcode was removed).
        case keyInvalidated
        /// The bound item could not be read, and no lock-off item is left to bind again from.
        case keyUnreadable
        /// The key could not be stored bound, or did not read back equal: nothing was changed.
        case notProtected
        /// No vault key is stored to protect.
        case noKey
    }
}

/// The lock's key steps (decisions 384 to 386), pure over `LockKeys` and a `KeyHolder`, the twin of Android's
/// `KeyLock`. Every step keeps one rule: nothing is deleted until what replaces it has been read back by an
/// authenticated read, so a crash, a cancel or a failure at any point leaves at least one readable copy of the key; a
/// refused or failed authentication changes nothing that matters and never erases (CLAUDE.md 10).
///
/// The read-back on iOS: adding the bound item needs no authentication (only reading it does), so the ONE
/// authentication a step allows is the read that brings the new item back before the old one is deleted.
///
/// An unlock whose bound item is gone (`invalidated`) while a lock-off item still reads binds again from that item, as
/// a broken one does (a missing item with the bound marker set is also what a step cut short leaves, since the marker
/// is written before the item). Since D-269's fix wave Android does the same (I3), so this is no longer an asymmetry.
@MainActor
final class KeyLock {
    private let keys: LockKeys
    private let holder: KeyHolder
    /// D-269 fix wave (decisions 397, 398): writes "the notice was answered". Called only once a bound key read back
    /// equal through an authentication (a bind's read-back, or an unlock of a key already bound), never on a refusal, a
    /// failure or the fallback that keeps today's storage.
    private let answered: () -> Void

    init(keys: LockKeys, holder: KeyHolder = .shared, answered: @escaping () -> Void = {}) {
        self.keys = keys
        self.holder = holder
        self.answered = answered
    }

    /// The lock screen's Unlock. `lockOn` is the stored setting; `vaultExists` says whether the ledger's file is there. A
    /// bound key is released into the holder (and a lock-off item a step cut short left is settled). An install whose
    /// lock is on but whose key is not yet bound migrates here (decision 386): bound, read back by the one
    /// authentication, and only then the old item deleted. Decision 398: until the notice is answered the lock screen
    /// says so first, so this one authentication both opens and binds.
    ///
    /// D-269 fix wave: a bind that cannot be made (stored, read back) never keeps the lock closed while the old item
    /// reads (C1): the key stays in today's storage and one authentication (`LockKeys.confirm`) opens. A lock-off read
    /// that throws is "unreadable", never "no key" (I1). A bound item that is gone or broken, with the old item still
    /// readable, is deleted and bound again (I3); without a passcode the old item simply opens.
    func unlock(lockOn: Bool, vaultExists: Bool = true) async -> LockOutcome {
        if keys.isBound() {
            switch await keys.release(.unlock) {
            case .key(var key):
                defer { Self.wipe(&key) }
                return openWith(key, lockOn: lockOn)
            case .refused:
                return .refused
            case .invalidated:
                return await settleDeadBound(lockOn: lockOn, otherwise: .keyInvalidated)
            case .broken:
                return await settleDeadBound(lockOn: lockOn, otherwise: .keyUnreadable)
            }
        }
        // Nothing bound. I1: a read that throws is not "no key" (it may read the next time): fail closed, say so.
        let read: Data?
        do { read = try keys.plain() } catch { return .failed(.keyUnreadable) }
        guard var plain = read else {
            // Nothing stored at all. No ledger: nothing to protect. A ledger with no key cannot open, and the screen
            // that says so (with its erase) is reached only after an authentication (I1).
            return vaultExists ? await gate(.unlock) : .opened
        }
        defer { Self.wipe(&plain) }
        if !lockOn { return .opened }
        // No passcode: no bound item can be made, and the lock is not available (as at launch).
        if !keys.canLock() { return .opened }
        return await bind(plain, purpose: .unlock, opensAnyway: true) { try? self.keys.deletePlain() }
    }

    /// The bound item cannot be released (`why`). A lock-off item (a step cut short, or the passcode rescue) still holds
    /// the key: with the lock on and usable, the dead item goes and the key is bound again (one more authentication);
    /// with the lock off or no passcode, the dead item goes and the old item opens. Without a readable old item, fail
    /// closed and delete nothing (a read that throws is "unreadable": it is no proof).
    private func settleDeadBound(lockOn: Bool, otherwise why: LockOutcome.Why) async -> LockOutcome {
        let read: Data?
        do { read = try keys.plain() } catch { return .failed(.keyUnreadable) }
        guard var plain = read else { return .failed(why) }
        defer { Self.wipe(&plain) }
        try? keys.deleteBound()
        if lockOn, keys.canLock() {
            return await bind(plain, purpose: .unlock, opensAnyway: true) { try? self.keys.deletePlain() }
        }
        return fromToday(plain, .opened)
    }

    /// The App lock page turned the lock on (after its confirmation): the key is bound, the one authentication reads it
    /// back, `commitOn` stores the setting, and only then is the lock-off item deleted. Refused or failed: the lock
    /// stays off, unchanged. D-269 fix wave (M2): SKIPTI is unlocked while the prompt is up, so the holder carries the
    /// key through it (an open then reads the item just stored as bound); it is zeroed again when the turn-on does not
    /// finish.
    func turnOn(commitOn: @escaping () -> Void) async -> LockOutcome {
        if keys.isBound() {
            commitOn()
            return .opened
        }
        guard var plain = plainOrNil() else { return .failed(.noKey) }
        defer { Self.wipe(&plain) }
        let carried = !holder.isHeld && (try? holder.put(plain)) != nil
        let outcome = await bind(plain, purpose: .turnOn, opensAnyway: false) {
            commitOn()
            try? self.keys.deletePlain()
        }
        if carried, outcome != .opened { holder.zero() }
        return outcome
    }

    /// The App lock page turned the lock off (after its confirmation): one authentication releases the key, it is
    /// stored as before and read back, `commitOff` stores the setting, then the bound item goes and the holder is
    /// zeroed. Refused or failed: the lock stays on, unchanged.
    func turnOff(commitOff: () -> Void) async -> LockOutcome {
        if !keys.isBound() {
            commitOff()
            holder.zero()
            return .opened
        }
        var released: Data
        switch await keys.release(.turnOff) {
        case .key(let key): released = key
        case .refused: return .refused
        case .invalidated: return .failed(.keyInvalidated)
        case .broken: return .failed(.keyUnreadable)
        }
        defer { Self.wipe(&released) }
        if holder.isHeld {
            guard var held = try? holder.read() else { return .failed(.notProtected) }
            let same = Self.same(held, released)
            Self.wipe(&held)
            if !same { return .failed(.notProtected) }
        }
        do {
            if var existing = try keys.plain() {
                let same = Self.same(existing, released)
                Self.wipe(&existing)
                if !same { return .failed(.notProtected) }
            } else {
                try keys.storePlain(released)
            }
            guard var back = try keys.plain() else { return .failed(.notProtected) }
            let same = Self.same(back, released)
            Self.wipe(&back)
            if !same { return .failed(.notProtected) }
        } catch {
            return .failed(.notProtected)
        }
        commitOff()
        try? keys.deleteBound()
        holder.zero()
        return .opened
    }

    /// The passcode was removed while SKIPTI held the key (iOS deletes the bound item with it): the held key is stored
    /// as before so the ledger is not lost with the item. Answers whether it did. Nothing happens unless the key is
    /// bound AND held.
    func keepWithoutScreenLock() -> Bool {
        guard keys.isBound(), holder.isHeld, var key = try? holder.read() else { return false }
        defer { Self.wipe(&key) }
        do {
            if var existing = try keys.plain() {
                Self.wipe(&existing)
            } else {
                try keys.storePlain(key)
            }
            guard var back = try keys.plain() else { return false }
            let same = Self.same(back, key)
            Self.wipe(&back)
            guard same else { return false }
            try keys.deleteBound()
            return true
        } catch {
            return false
        }
    }

    /// A bound release succeeded with `key`.
    private func openWith(_ key: Data, lockOn: Bool) -> LockOutcome {
        var plain = plainOrNil()
        defer { if plain != nil { Self.wipe(&plain!) } }
        do {
            try holder.put(key)
        } catch {
            return .failed(.keyUnreadable)
        }
        // Decision 398: a key already bound read back through the person: the notice counts as answered.
        answered()
        if let old = plain, !Self.same(old, key) {
            // Two different keys: never possible by construction. Delete neither; the vault decides (a wrong key fails
            // the open, and the recovery screen says so honestly).
            return .opened
        }
        if lockOn {
            // A delete that fails leaves the old item for the next unlock to settle; the unlock still opens.
            if plain != nil { try? keys.deletePlain() }
        } else {
            // The lock is off but the bound item survived (a turn-off cut short): finish it. The bound item is deleted
            // only once the lock-off one reads back equal; until then the key stays held and bound.
            if plain == nil {
                let same: Bool
                do {
                    try keys.storePlain(key)
                    if var back = try keys.plain() {
                        same = Self.same(back, key)
                        Self.wipe(&back)
                    } else {
                        same = false
                    }
                } catch {
                    same = false
                }
                if !same { return .opened }
            }
            try? keys.deleteBound()
            holder.zero()
        }
        return .opened
    }

    /// Binds `plain`: store, then the one authentication reads the new item back; only an equal read-back holds the
    /// key, marks the notice answered and runs `after` (which deletes the lock-off item). Anything else deletes the new
    /// bound item and leaves the old one exactly as it was.
    ///
    /// `opensAnyway` (the unlock, C1): a bind that could not be made never keeps the lock closed while the old item
    /// reads. A read-back of another key followed an authentication, so it opens at once; a store or a read-back that
    /// failed opens after one authentication of its own (`gate`). The key then stays in today's storage, the notice
    /// unanswered, and the next unlock tries the bind again. The turn-on (`opensAnyway` false) fails instead: SKIPTI is
    /// open, and the lock simply stays off.
    private func bind(_ plain: Data, purpose: LockPurpose, opensAnyway: Bool,
                      after: @escaping () -> Void) async -> LockOutcome {
        do {
            try keys.storeBound(plain)
        } catch {
            try? keys.deleteBound()
            return opensAnyway ? fromToday(plain, await gate(purpose)) : .failed(.notProtected)
        }
        switch await keys.release(purpose) {
        case .key(var read):
            defer { Self.wipe(&read) }
            guard Self.same(read, plain), (try? holder.put(read)) != nil else {
                try? keys.deleteBound()
                // The person authenticated (the item released a key); the old item still holds the right one.
                return opensAnyway ? fromToday(plain, .opened) : .failed(.notProtected)
            }
            // The key is bound and read back: the notice is answered, and what follows (the setting, the old item's
            // delete) failing leaves an older state the next unlock settles, never a lost key.
            answered()
            after()
            return .opened
        case .refused:
            try? keys.deleteBound()
            return .refused
        case .invalidated, .broken:
            try? keys.deleteBound()
            return opensAnyway ? fromToday(plain, await gate(purpose)) : .failed(.notProtected)
        }
    }

    /// C1 and I1: the key stays in today's storage, and the lock opens only after one authentication that releases no
    /// key. A phone with no passcode has no lock to ask with (as at launch): it opens.
    private func gate(_ purpose: LockPurpose) async -> LockOutcome {
        switch await keys.confirm(purpose) {
        case .passed: return .opened
        case .refused: return .refused
        case .unavailable: return keys.canLock() ? .failed(.notProtected) : .opened
        }
    }

    /// Verification (5): the lock opens with the key in today's storage. A bound leftover whose delete threw (the marker
    /// stays set while the item's state is unknown) still reads as bound, so every open would ask the empty holder
    /// (NOT_HELD) and land on the recovery screen, with its erase, while the old item reads. The old key is held
    /// instead, so the opens read it until the next unlock settles the leftover. Android's twin is `fromToday`.
    private func fromToday(_ plain: Data, _ outcome: LockOutcome) -> LockOutcome {
        guard outcome == .opened, keys.isBound() else { return outcome }
        return (try? holder.put(plain)) != nil ? outcome : .failed(.keyUnreadable)
    }

    private func plainOrNil() -> Data? { (try? keys.plain()) ?? nil }

    /// Equal bytes, compared in constant time.
    static func same(_ a: Data, _ b: Data) -> Bool {
        guard a.count == b.count else { return false }
        var diff: UInt8 = 0
        for (x, y) in zip(a, b) { diff |= x ^ y }
        return diff == 0
    }

    /// Overwrites a key copy in place, best effort (D-269 fix wave, M6): only this copy. A `Data` taken out of an enum
    /// payload (`case .key(var key)`) shares storage with it, so `resetBytes` copies on write and zeroes the copy; the
    /// Keychain's own buffer cannot be zeroed at all. Within decision 384's threat model (a running, unlocked app's
    /// memory is outside it).
    static func wipe(_ data: inout Data) {
        data.resetBytes(in: 0..<data.count)
    }
}

// MARK: - The no-user paths (decision 385)

/// D-269 (decision 385): the paths that would open the vault with nobody present (FCM's token refresh, an approved push
/// heard in front) wait while the key is bound and not held. A new token is kept in `PendingToken` (a push address,
/// already sent to Google) and written at the unlock; an approved push is not read now (the unlock's front reads the
/// approval again). Android's twin is `LockedPaths` in KeyLock.kt.
enum LockedPaths {
    static func newToken(_ token: String, waits: Bool, pending: PendingTokenStore, deliver: (String) -> Void) {
        if waits { pending.put(token) } else { deliver(token) }
    }

    static func approvedPush(waits: Bool, read: () -> Void) {
        if !waits { read() }
    }
}

/// Where the one pending FCM token waits, outside the vault.
protocol PendingTokenStore: AnyObject {
    func get() -> String?
    func put(_ token: String)
    func clear()
}

/// The one pending FCM token (decision 385), in this app's defaults (never the vault, which is closed while it waits).
enum PendingToken {
    static let key = "push/pending-token"

    final class Defaults: PendingTokenStore {
        let defaults: UserDefaults
        init(_ defaults: UserDefaults = .standard) { self.defaults = defaults }
        func get() -> String? { defaults.string(forKey: PendingToken.key) }
        func put(_ token: String) { defaults.set(token, forKey: PendingToken.key) }
        func clear() { defaults.removeObject(forKey: PendingToken.key) }
    }

    /// At the unlock: the waiting token is delivered, then forgotten; a delivery that throws keeps it for the next.
    /// D-269 fix wave (M7): so does one that did not take it (`deliver` answers false: Push is not running yet at a
    /// cold launch's unlock), so the token waits for the next unlock instead of being dropped.
    static func flush(_ store: PendingTokenStore, deliver: (String) throws -> Bool) rethrows {
        guard let token = store.get() else { return }
        if try deliver(token) { store.clear() }
    }
}

// MARK: - The phone's half

/// The bound item's Keychain calls, a seam for the tests (the real one needs a passcode).
protocol BoundItem: AnyObject {
    /// Adds the item under the access control (replacing any). No authentication.
    func add(_ key: Data) -> OSStatus
    /// Reads the item with an authenticated context (no prompt: the context has just evaluated).
    func copy(using context: LAContext) -> (OSStatus, Data?)
    /// Whether the item exists, asked without reading it and without any prompt.
    func presence() -> OSStatus
    func delete() -> OSStatus
}

/// What one evaluation of `.deviceOwnerAuthentication` gave.
enum LockAuthentication {
    case passed(LAContext)
    case refused
    /// This iPhone has no passcode now.
    case noPasscode
}

/// The one prompt, a seam for the tests.
protocol LockAuthenticator: AnyObject {
    func authenticate(reason: String) async -> LockAuthentication
    /// D-269 fix wave: whether this iPhone has a passcode now (no prompt).
    func canAuthenticate() -> Bool
}

/// The real prompt: a fresh `LAContext` every time, evaluated once.
final class DeviceOwnerAuthenticator: LockAuthenticator {
    func authenticate(reason: String) async -> LockAuthentication {
        let context = LAContext()
        do {
            return try await context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: reason)
                ? .passed(context) : .refused
        } catch let error as LAError where error.code == .passcodeNotSet {
            return .noPasscode
        } catch {
            return .refused
        }
    }

    func canAuthenticate() -> Bool { LAContext().canEvaluatePolicy(.deviceOwnerAuthentication, error: nil) }
}

/// The real bound item: a generic password beside the lock-off one (same service, its own account), under
/// `SecAccessControlCreateWithFlags(nil, kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly, .userPresence, ...)`: never
/// synced, never in a backup, readable only after Face ID, Touch ID or the passcode, and deleted by iOS when the passcode
/// is removed.
final class KeychainBoundItem: BoundItem {
    static let account = "database-key-bound"

    /// D-269 fix wave (M9): with the lock off every vault open (46 sites) asked the Keychain whether a bound item
    /// exists. An answer of "absent" is now kept for the process: only "absent" (an item that exists, or any odd answer,
    /// is asked again every time, so this can never turn a bound key into "no key"), and `add` forgets it before it adds
    /// (nothing else in this process can make the item; the passcode's removal only ever deletes it).
    private static let absence = NSLock()
    private static var knownAbsent = false

    static func forgetAbsence() { absence.withLock { knownAbsent = false } }
    static var absenceKnown: Bool { absence.withLock { knownAbsent } }

    private func query() -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: KeychainKeystore.service,
            kSecAttrAccount as String: Self.account,
        ]
    }

    func add(_ key: Data) -> OSStatus {
        Self.forgetAbsence()
        SecItemDelete(query() as CFDictionary)
        var error: Unmanaged<CFError>?
        guard let access = SecAccessControlCreateWithFlags(
            nil, kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly, .userPresence, &error
        ) else {
            error?.release()
            return errSecParam
        }
        var attributes = query()
        attributes[kSecValueData as String] = key
        attributes[kSecAttrAccessControl as String] = access
        return SecItemAdd(attributes as CFDictionary, nil)
    }

    func copy(using context: LAContext) -> (OSStatus, Data?) {
        var request = query()
        request[kSecReturnData as String] = true
        request[kSecMatchLimit as String] = kSecMatchLimitOne
        request[kSecUseAuthenticationContext as String] = context
        var item: CFTypeRef?
        let status = SecItemCopyMatching(request as CFDictionary, &item)
        return (status, item as? Data)
    }

    func presence() -> OSStatus {
        if Self.absenceKnown { return errSecItemNotFound }
        // Attributes only, and a context that may not show any interface: a passcode-only item answers without a prompt.
        let quiet = LAContext()
        quiet.interactionNotAllowed = true
        var request = query()
        request[kSecReturnAttributes as String] = true
        request[kSecMatchLimit as String] = kSecMatchLimitOne
        request[kSecUseAuthenticationContext as String] = quiet
        var item: CFTypeRef?
        let status = SecItemCopyMatching(request as CFDictionary, &item)
        if status == errSecItemNotFound { Self.absence.withLock { Self.knownAbsent = true } }
        return status
    }

    func delete() -> OSStatus { SecItemDelete(query() as CFDictionary) }
}

/// The marker that says the key is (or may be) stored bound, outside the Keychain: iOS deletes the bound item itself
/// when the passcode is removed, and the marker is what lets the app tell that cause apart (decision 395) and refuse to
/// make a new key over it. Written BEFORE the item and cleared AFTER it, so it never lags the item.
final class BoundMarker {
    static let key = "vaultkey.bound"
    let defaults: UserDefaults
    init(_ defaults: UserDefaults = .standard) { self.defaults = defaults }
    var isSet: Bool { defaults.bool(forKey: Self.key) }
    func set() { defaults.set(true, forKey: Self.key) }
    func clear() { defaults.removeObject(forKey: Self.key) }
}

/// The phone's `LockKeys`: the lock-off item through the platform keystore, the bound item, the marker, and the one
/// prompt. `isBound` is the marker OR the item, so a marker a crash lost never turns a bound key into "no key" (which
/// would make core provision a new one).
final class KeychainLockKeys: LockKeys {
    private let plainKeys: SkiptiKeystore
    private let item: BoundItem
    private let marker: BoundMarker
    private let authenticator: LockAuthenticator

    init(plainKeys: SkiptiKeystore, item: BoundItem = KeychainBoundItem(), marker: BoundMarker = BoundMarker(),
         authenticator: LockAuthenticator = DeviceOwnerAuthenticator()) {
        self.plainKeys = plainKeys
        self.item = item
        self.marker = marker
        self.authenticator = authenticator
    }

    /// The app's own vault.
    static func app() -> KeychainLockKeys {
        KeychainLockKeys(plainKeys: VaultKeys.platform(AppearanceDefault.defaultVaultPath()))
    }

    func plain() throws -> Data? { try plainKeys.load() }
    func storePlain(_ key: Data) throws { try plainKeys.provision(key: key) }
    func deletePlain() throws { try plainKeys.destroy() }

    /// The marker, or an item that exists (or that the Keychain will not say is absent: fail closed).
    func isBound() -> Bool { marker.isSet || item.presence() != errSecItemNotFound }

    func canLock() -> Bool { authenticator.canAuthenticate() }

    /// C1 and I1: one evaluation, its context invalidated at once (it releases nothing; no Keychain read follows).
    @MainActor func confirm(_ purpose: LockPurpose) async -> LockConfirm {
        switch await authenticator.authenticate(reason: AppLockCopy.promptReason(purpose)) {
        case .passed(let context):
            context.invalidate()
            return .passed
        case .refused: return .refused
        case .noPasscode: return .unavailable
        }
    }

    func storeBound(_ key: Data) throws {
        guard key.count == KeyHolder.keyLength else { throw StoreError.Keystore(KeyHolder.wrongLength) }
        marker.set()
        let status = item.add(key)
        guard status == errSecSuccess else { throw StoreError.Keystore("the bound key was not stored: \(status)") }
    }

    func deleteBound() throws {
        let status = item.delete()
        guard status == errSecSuccess || status == errSecItemNotFound else {
            throw StoreError.Keystore("the bound key was not deleted: \(status)")
        }
        marker.clear()
    }

    /// The item is looked for first (no prompt): gone means invalidated, before anyone is asked. Then one evaluation,
    /// then one read with that context, which is invalidated straight after so nothing can reuse it.
    @MainActor func release(_ purpose: LockPurpose) async -> LockRelease {
        let present = item.presence()
        if present == errSecItemNotFound { return .invalidated }
        guard present == errSecSuccess || present == errSecInteractionNotAllowed else { return .broken }
        let context: LAContext
        switch await authenticator.authenticate(reason: AppLockCopy.promptReason(purpose)) {
        case .passed(let passed): context = passed
        case .refused: return .refused
        case .noPasscode: return .invalidated
        }
        defer { context.invalidate() }
        let (status, data) = item.copy(using: context)
        switch status {
        case errSecSuccess:
            guard let data, data.count == KeyHolder.keyLength else { return .broken }
            return .key(data)
        case errSecItemNotFound: return .invalidated
        case errSecUserCanceled, errSecAuthFailed, errSecInteractionNotAllowed: return .refused
        default: return .broken
        }
    }

    /// What a launch needs before the vault opens: whether the key was bound and both copies are gone (the passcode was
    /// removed while SKIPTI did not hold the key, decision 395). Only the marker can say "it was bound".
    func lost() -> Bool {
        guard marker.isSet, item.presence() == errSecItemNotFound else { return false }
        // A lock-off read that fails is no proof the key is gone (the open then says what failed).
        do { return try plainKeys.load() == nil } catch { return false }
    }

    /// An uninstall keeps Keychain items: with no vault file, a bound item and its marker protect nothing.
    func forgetLeftovers() {
        _ = item.delete()
        marker.clear()
    }
}
