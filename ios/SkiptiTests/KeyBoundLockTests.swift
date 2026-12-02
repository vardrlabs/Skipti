import LocalAuthentication
import XCTest
@testable import Skipti

/// D-269 Task 3 (decisions 384 to 386, 394, 395): iOS's key-bound app lock, the twin of Android's KeyBoundLockTest.kt.
/// `KeyLock`'s every order and failure on a fake `LockKeys`; the phone half's own mapping (`KeychainLockKeys`) on a fake
/// Keychain item and a fake prompt (the real ones need a passcode and are proven on a device); `AppLock`'s closing and
/// opening; the launch's decision before the vault opens; the push paths that wait; the copy decision 395 asks for; and
/// the whole loop against the REAL core: a vault whose key is bound opens only while the holder holds it.
final class KeyBoundLockTests: XCTestCase {
    private var dirs: [URL] = []
    private var suites: [String] = []
    private var savedPlatform: ((String) -> SkiptiKeystore)?
    private var savedBound: ((String) -> Bool)?
    private var savedErase: ((String) -> Void)?

    override func setUp() {
        super.setUp()
        savedPlatform = VaultKeys.platform
        savedBound = VaultKeys.bound
        savedErase = VaultKeys.eraseBound
    }

    override func tearDown() {
        if let savedPlatform { VaultKeys.platform = savedPlatform }
        if let savedBound { VaultKeys.bound = savedBound }
        if let savedErase { VaultKeys.eraseBound = savedErase }
        KeyHolder.shared.zero()
        for dir in dirs {
            try? FileManager.default.setAttributes([.posixPermissions: 0o755], ofItemAtPath: dir.path)
            if let files = try? FileManager.default.contentsOfDirectory(atPath: dir.path) {
                for file in files {
                    try? FileManager.default.setAttributes([.posixPermissions: 0o644],
                                                           ofItemAtPath: dir.appendingPathComponent(file).path)
                }
            }
            try? FileManager.default.removeItem(at: dir)
        }
        for suite in suites { UserDefaults().removePersistentDomain(forName: suite) }
        super.tearDown()
    }

    private let key = Data((0..<32).map { UInt8(($0 * 5 + 1) & 0xff) })
    private let other = Data((0..<32).map { UInt8(($0 * 3 + 2) & 0xff) })

    private func defaults() -> UserDefaults {
        let suite = "keybound-\(UUID().uuidString)"
        suites.append(suite)
        return UserDefaults(suiteName: suite)!
    }

    private func tempPath() -> String {
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("keybound-\(UUID().uuidString)", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        dirs.append(dir)
        return dir.appendingPathComponent("ledger-vault.db").path
    }

    /// Both items in memory, every call logged, the releases scripted (unscripted: the bound item's key).
    final class FakeKeys: LockKeys {
        var plainKey: Data?
        var boundKey: Data?
        var log: [String] = []
        var script: [LockRelease] = []
        var failStoreBound = false
        var failStorePlain = false
        /// The lock-off write returns but does not persist (only a read-back can tell).
        var lossyPlain = false
        var onRelease: () -> Void = {}
        /// D-269 fix wave: the phone has a passcode (I3); the key-less authentication's answers (C1, I1).
        var screenLock = true
        var confirms: [LockConfirm] = []
        /// I1: the lock-off read throws this many times before it reads.
        var plainThrows = 0

        init(plain: Data? = nil, bound: Data? = nil) {
            plainKey = plain
            boundKey = bound
        }

        func plain() throws -> Data? {
            if plainThrows > 0 {
                plainThrows -= 1
                throw StoreError.Keystore("keychain busy")
            }
            return plainKey
        }
        func canLock() -> Bool { screenLock }
        @MainActor func confirm(_ purpose: LockPurpose) async -> LockConfirm {
            log.append("confirm:\(purpose)")
            return confirms.isEmpty ? .passed : confirms.removeFirst()
        }
        func storePlain(_ key: Data) throws {
            log.append("storePlain")
            if failStorePlain { throw StoreError.Keystore("disk full") }
            if !lossyPlain { plainKey = key }
        }
        func deletePlain() throws { log.append("deletePlain"); plainKey = nil }
        /// Verification (5): the marker a store writes first, and a delete that throws (the marker stays).
        var marker = false
        var failDeleteBound = false
        func isBound() -> Bool { boundKey != nil || marker }
        func storeBound(_ key: Data) throws {
            log.append("storeBound")
            marker = true
            if failStoreBound { throw StoreError.Keystore("keychain refused") }
            boundKey = key
        }
        func deleteBound() throws {
            log.append("deleteBound")
            if failDeleteBound { throw StoreError.Keystore("the delete failed") }
            boundKey = nil
            marker = false
        }
        @MainActor func release(_ purpose: LockPurpose) async -> LockRelease {
            log.append("release:\(purpose)")
            onRelease()
            if !script.isEmpty { return script.removeFirst() }
            return boundKey.map { .key($0) } ?? .broken
        }
    }

    // MARK: - KeyLock: the unlock

    @MainActor
    func testTheUnlockReleasesTheBoundKeyIntoTheHolderOnce() async throws {
        let keys = FakeKeys(bound: key)
        let holder = KeyHolder()
        let outcome = await KeyLock(keys: keys, holder: holder).unlock(lockOn: true)
        XCTAssertEqual(outcome, .opened)
        XCTAssertEqual(try holder.read(), key)
        XCTAssertEqual(keys.log, ["release:unlock"], "one authentication, nothing deleted")
        XCTAssertEqual(keys.boundKey, key)
    }

    /// Negative: a cancel or a failed authentication leaves the vault closed and erases nothing.
    @MainActor
    func testACancelledOrFailedUnlockKeepsTheVaultClosedAndNeverErases() async {
        let cases: [(LockRelease, LockOutcome)] = [
            (.refused, .refused), (.invalidated, .failed(.keyInvalidated)), (.broken, .failed(.keyUnreadable)),
        ]
        for (answer, expected) in cases {
            let keys = FakeKeys(bound: key)
            keys.script = [answer]
            let holder = KeyHolder()
            let outcome = await KeyLock(keys: keys, holder: holder).unlock(lockOn: true)
            XCTAssertEqual(outcome, expected, "\(answer)")
            XCTAssertFalse(holder.isHeld, "\(answer): nothing held")
            XCTAssertEqual(keys.boundKey, key, "\(answer): the bound item is still there")
            XCTAssertEqual(keys.log, ["release:unlock"], "\(answer): nothing deleted or written")
        }
    }

    /// Decision 386: an install whose lock is on migrates at its first unlock; the old item goes only after the new one
    /// read back equal through the one authentication.
    @MainActor
    func testTheFirstUnlockMigratesAndDeletesTheOldItemOnlyAfterTheReadBack() async throws {
        let keys = FakeKeys(plain: key)
        let holder = KeyHolder()
        let outcome = await KeyLock(keys: keys, holder: holder).unlock(lockOn: true)
        XCTAssertEqual(outcome, .opened)
        XCTAssertEqual(keys.log, ["storeBound", "release:unlock", "deletePlain"])
        XCTAssertNil(keys.plainKey)
        XCTAssertEqual(keys.boundKey, key)
        XCTAssertEqual(try holder.read(), key)
    }

    /// D-269 fix wave (C1): a migration that does not read back keeps the old item, AND never keeps the lock closed while
    /// that item reads: a cancel stays locked (the person said no), anything else opens from today's storage (after the
    /// read-back's own authentication, or one key-less authentication when there was none).
    @MainActor
    func testAMigrationThatDoesNotReadBackKeepsTheOldItem() async {
        let cases: [(String, (FakeKeys) -> Void, LockOutcome)] = [
            ("cancelled", { $0.script = [.refused] }, .refused),
            ("a different key read back", { [other] in $0.script = [.key(other)] }, .opened),
            ("the new item broken", { $0.script = [.broken] }, .opened),
            ("the new item gone", { $0.script = [.invalidated] }, .opened),
            ("the key could not be stored", { $0.failStoreBound = true }, .opened),
        ]
        for (name, setUp, expected) in cases {
            let keys = FakeKeys(plain: key)
            setUp(keys)
            let holder = KeyHolder()
            var answered = 0
            let outcome = await KeyLock(keys: keys, holder: holder) { answered += 1 }.unlock(lockOn: true)
            XCTAssertEqual(outcome, expected, name)
            XCTAssertEqual(answered, 0, "\(name): the notice stays unanswered")
            XCTAssertEqual(keys.plainKey, key, "\(name): the old item is untouched")
            XCTAssertNil(keys.boundKey, "\(name): the new item is gone")
            XCTAssertFalse(holder.isHeld, "\(name): nothing held")
            XCTAssertFalse(keys.log.contains("deletePlain"), "\(name): the old item was never deleted")
        }
    }

    @MainActor
    func testAnUnlockSettlesWhatAStepCutShortLeft() async throws {
        // A turn-on or a migration cut short after the read-back: both items, the lock on: the old one goes.
        let both = FakeKeys(plain: key, bound: key)
        let opened = await KeyLock(keys: both, holder: KeyHolder()).unlock(lockOn: true)
        XCTAssertEqual(opened, .opened)
        XCTAssertNil(both.plainKey)
        XCTAssertEqual(both.boundKey, key)
        // A turn-off cut short before the lock-off item was written: the lock is off, the bound one is finished off.
        let off = FakeKeys(bound: key)
        let holder = KeyHolder()
        let finished = await KeyLock(keys: off, holder: holder).unlock(lockOn: false)
        XCTAssertEqual(finished, .opened)
        XCTAssertEqual(off.log, ["release:unlock", "storePlain", "deleteBound"])
        XCTAssertEqual(off.plainKey, key)
        XCTAssertNil(off.boundKey)
        XCTAssertFalse(holder.isHeld, "with the lock off nothing needs the holder")
        // Negative: the lock-off item cannot be written, so the bound one stays and the key stays held.
        let stuck = FakeKeys(bound: key)
        stuck.failStorePlain = true
        let holder2 = KeyHolder()
        let kept = await KeyLock(keys: stuck, holder: holder2).unlock(lockOn: false)
        XCTAssertEqual(kept, .opened)
        XCTAssertEqual(stuck.boundKey, key)
        XCTAssertTrue(holder2.isHeld)
        // Negative: written but not read back: the bound one stays too.
        let lossy = FakeKeys(bound: key)
        lossy.lossyPlain = true
        _ = await KeyLock(keys: lossy, holder: KeyHolder()).unlock(lockOn: false)
        XCTAssertEqual(lossy.boundKey, key)
    }

    @MainActor
    func testABrokenBoundItemBindsAgainFromTheOldOneAndNeverWithoutIt() async throws {
        let keys = FakeKeys(plain: key, bound: other)
        keys.script = [.broken]
        let holder = KeyHolder()
        let outcome = await KeyLock(keys: keys, holder: holder).unlock(lockOn: true)
        XCTAssertEqual(outcome, .opened)
        XCTAssertEqual(keys.log, ["release:unlock", "deleteBound", "storeBound", "release:unlock", "deletePlain"])
        XCTAssertEqual(keys.boundKey, key)
        XCTAssertEqual(try holder.read(), key)
        // Without an old item nothing is deleted: fail closed.
        let alone = FakeKeys(bound: key)
        alone.script = [.broken]
        let failed = await KeyLock(keys: alone, holder: KeyHolder()).unlock(lockOn: true)
        XCTAssertEqual(failed, .failed(.keyUnreadable))
        XCTAssertEqual(alone.boundKey, key)
        // With the lock off, the old item reads and the bound one is a leftover.
        let offLeft = FakeKeys(plain: key, bound: other)
        offLeft.script = [.broken]
        let offOpened = await KeyLock(keys: offLeft, holder: KeyHolder()).unlock(lockOn: false)
        XCTAssertEqual(offOpened, .opened)
        XCTAssertEqual(offLeft.plainKey, key)
        XCTAssertNil(offLeft.boundKey)
    }

    /// iOS's asymmetry (KeyLock's doc): the bound item gone while a lock-off item still reads (the marker is written
    /// before the item, so a step cut short leaves exactly this) binds again from it; without one the key is gone.
    @MainActor
    func testAMissingBoundItemWithAnOldOneBindsAgain() async throws {
        let keys = FakeKeys(plain: key, bound: key)
        keys.script = [.invalidated]
        let holder = KeyHolder()
        let outcome = await KeyLock(keys: keys, holder: holder).unlock(lockOn: true)
        XCTAssertEqual(outcome, .opened)
        XCTAssertEqual(keys.log, ["release:unlock", "deleteBound", "storeBound", "release:unlock", "deletePlain"])
        XCTAssertEqual(try holder.read(), key)
        let gone = FakeKeys(bound: key)
        gone.script = [.invalidated]
        let failed = await KeyLock(keys: gone, holder: KeyHolder()).unlock(lockOn: true)
        XCTAssertEqual(failed, .failed(.keyInvalidated))
        XCTAssertEqual(gone.log, ["release:unlock"], "nothing deleted")
    }

    @MainActor
    func testTwoDifferentKeysDeleteNeither() async throws {
        let keys = FakeKeys(plain: other, bound: key)
        let holder = KeyHolder()
        _ = await KeyLock(keys: keys, holder: holder).unlock(lockOn: true)
        XCTAssertEqual(keys.plainKey, other)
        XCTAssertEqual(keys.boundKey, key)
        XCTAssertEqual(try holder.read(), key, "the bound key is held: the vault decides")
    }

    @MainActor
    func testWithNoKeyStoredThereIsNothingToRelease() async {
        // D-269 fix wave (I1): with no ledger file; a ledger with no key asks first (testALedgerWithNoKey...).
        let keys = FakeKeys()
        let outcome = await KeyLock(keys: keys, holder: KeyHolder()).unlock(lockOn: true, vaultExists: false)
        XCTAssertEqual(outcome, .opened)
        XCTAssertEqual(keys.log, [])
        // The lock off and a lock-off item: nothing to bind.
        let off = FakeKeys(plain: key)
        let opened = await KeyLock(keys: off, holder: KeyHolder()).unlock(lockOn: false)
        XCTAssertEqual(opened, .opened)
        XCTAssertEqual(off.log, [])
    }

    // MARK: - D-269 fix wave: the review's Critical and Importants, on the fake

    /// C1: a bind whose store fails never locks the person out while the old item reads: one key-less authentication
    /// opens from today's storage; a refusal stays locked (never an erase); with no passcode it opens (no lock to ask with).
    @MainActor
    func testABindThatCannotBeStoredFallsBackToTodaysStorageAndOpens() async {
        let cases: [(LockConfirm, LockOutcome)] = [(.passed, .opened), (.refused, .refused), (.unavailable, .opened)]
        for (answer, expected) in cases {
            let keys = FakeKeys(plain: key)
            keys.failStoreBound = true
            keys.confirms = [answer]
            if answer == .unavailable { keys.onRelease = {} }
            let holder = KeyHolder()
            var answered = 0
            // .unavailable means no passcode: canLock answers true for the bind (it was there), false at the fallback.
            let phone = answer == .unavailable ? FlippingKeys(keys) : nil
            let outcome = await KeyLock(keys: phone ?? keys, holder: holder) { answered += 1 }.unlock(lockOn: true)
            XCTAssertEqual(outcome, expected, "\(answer)")
            XCTAssertEqual(keys.log, ["storeBound", "deleteBound", "confirm:unlock"], "\(answer)")
            XCTAssertFalse(holder.isHeld, "\(answer): nothing held (the key is not bound)")
            XCTAssertEqual(answered, 0, "\(answer): never answered")
            XCTAssertEqual(keys.plainKey, key, "\(answer): the old item is untouched")
            XCTAssertNil(keys.boundKey, "\(answer): no bound leftover")
        }
    }

    /// Verification (5): a bound leftover whose delete threw keeps the marker, so the C1 fallback holds the old key (every
    /// open reads it) instead of opening onto an empty holder (NOT_HELD) and the recovery screen while the old item
    /// reads. The same for a dead item settled without a passcode.
    @MainActor
    func testABoundLeftoverThatCannotBeDeletedNeverStrandsTheOpen() async throws {
        let keys = FakeKeys(plain: key)
        keys.failStoreBound = true
        keys.failDeleteBound = true
        let holder = KeyHolder()
        let outcome = await KeyLock(keys: keys, holder: holder).unlock(lockOn: true)
        XCTAssertEqual(outcome, .opened)
        XCTAssertTrue(keys.isBound(), "the marker stays")
        XCTAssertEqual(try holder.read(), key, "the open reads the old key from the holder")
        XCTAssertEqual(keys.plainKey, key)
        let dead = FakeKeys(plain: key, bound: other)
        dead.script = [.invalidated]
        dead.screenLock = false
        dead.failDeleteBound = true
        let holder2 = KeyHolder()
        let opened = await KeyLock(keys: dead, holder: holder2).unlock(lockOn: true)
        XCTAssertEqual(opened, .opened)
        XCTAssertEqual(try holder2.read(), key)
        // Negative: with the leftover deleted nothing is held.
        let clean = FakeKeys(plain: key)
        clean.failStoreBound = true
        let holder3 = KeyHolder()
        _ = await KeyLock(keys: clean, holder: holder3).unlock(lockOn: true)
        XCTAssertFalse(holder3.isHeld)
    }

    /// Verification (3, 4): the key-gone screen says trying again will not open it, so Try again is not its primary
    /// action (twin of Android's), and its paragraph speaks with no first person.
    @MainActor
    func testTheKeyGoneScreenDoesNotLeadWithTryAgain() throws {
        XCTAssertFalse(VaultRecovery.retryLeads(AppLockCopy.keyGone))
        XCTAssertTrue(VaultRecovery.retryLeads(VaultRecoveryCopy.wrongKey))
        let view = try source("VaultRecoveryView.swift")
        inOrder(view, ["if VaultRecovery.retryLeads(reason) {", "Button(VaultRecoveryCopy.tryAgain) { onRetry() }",
                       ".buttonStyle(PrimaryButtonStyle())", "} else {", "Button(VaultRecoveryCopy.tryAgain) { onRetry() }",
                       ".buttonStyle(SecondaryButtonStyle())", "Button(VaultRecoveryCopy.startFresh)"])
        let firstPerson = try NSRegularExpression(pattern: "\\b(us|we|our)\\b", options: .caseInsensitive)
        for line in [VaultRecoveryCopy.explainKeyGone, AppLockCopy.notice, AppLockCopy.keyGone, AppLockCopy.unlockBind] {
            XCTAssertNil(firstPerson.firstMatch(in: line, range: NSRange(line.startIndex..., in: line)), "no first person: \(line)")
        }
        XCTAssertTrue(VaultRecoveryCopy.explainKeyGone.contains("not Vardr Labs"))
        // Android's twin rule.
        let kotlin = try String(contentsOf: repo().appendingPathComponent("android/app/src/main/java/com/vardrlabs/skipti/AccountOwner.kt"),
                                encoding: .utf8)
        XCTAssertTrue(kotlin.contains("fun retryLeads(reason: String): Boolean = reason != AppLockCopy.KEY_GONE"))
    }

    /// `FakeKeys` whose passcode is there for the first question and gone after it.
    final class FlippingKeys: LockKeys {
        let inner: FakeKeys
        var asked = 0
        init(_ inner: FakeKeys) { self.inner = inner }
        func plain() throws -> Data? { try inner.plain() }
        func storePlain(_ key: Data) throws { try inner.storePlain(key) }
        func deletePlain() throws { try inner.deletePlain() }
        func isBound() -> Bool { inner.isBound() }
        func storeBound(_ key: Data) throws { try inner.storeBound(key) }
        func deleteBound() throws { try inner.deleteBound() }
        @MainActor func release(_ purpose: LockPurpose) async -> LockRelease { await inner.release(purpose) }
        func canLock() -> Bool {
            asked += 1
            return asked == 1
        }
        @MainActor func confirm(_ purpose: LockPurpose) async -> LockConfirm { await inner.confirm(purpose) }
    }

    /// I1: a lock-off read that throws is "unreadable", never "no key": nothing opens, nothing is bound or asked; the next
    /// unlock (the read works again) binds as usual.
    @MainActor
    func testALockOffReadThatThrowsNeverOpens() async throws {
        let keys = FakeKeys(plain: key)
        keys.plainThrows = 1
        let holder = KeyHolder()
        let first = await KeyLock(keys: keys, holder: holder).unlock(lockOn: true)
        XCTAssertEqual(first, .failed(.keyUnreadable))
        XCTAssertEqual(keys.log, [], "nothing asked, stored or deleted")
        XCTAssertFalse(holder.isHeld)
        let second = await KeyLock(keys: keys, holder: holder).unlock(lockOn: true)
        XCTAssertEqual(second, .opened)
        XCTAssertEqual(keys.log, ["storeBound", "release:unlock", "deletePlain"])
        // A dead bound item beside a lock-off read that throws: unreadable (no proof the key is gone), nothing deleted.
        let dead = FakeKeys(plain: key, bound: other)
        dead.script = [.invalidated]
        dead.plainThrows = 1
        let failed = await KeyLock(keys: dead, holder: KeyHolder()).unlock(lockOn: true)
        XCTAssertEqual(failed, .failed(.keyUnreadable))
        XCTAssertEqual(dead.boundKey, other)
        XCTAssertEqual(dead.plainKey, key)
    }

    /// I1: a ledger with no key at all cannot open; the screen that says so (with its erase) is reached only through an
    /// authentication. With no ledger file there is nothing to protect.
    @MainActor
    func testALedgerWithNoKeyOpensOnlyThroughAnAuthentication() async {
        for (answer, expected) in [(LockConfirm.passed, LockOutcome.opened), (.refused, .refused)] {
            let keys = FakeKeys()
            keys.confirms = [answer]
            let outcome = await KeyLock(keys: keys, holder: KeyHolder()).unlock(lockOn: true, vaultExists: true)
            XCTAssertEqual(outcome, expected, "\(answer)")
            XCTAssertEqual(keys.log, ["confirm:unlock"])
        }
        let none = FakeKeys()
        let opened = await KeyLock(keys: none, holder: KeyHolder()).unlock(lockOn: true, vaultExists: false)
        XCTAssertEqual(opened, .opened)
        XCTAssertEqual(none.log, [])
    }

    /// I3: without a passcode, a bound item that is gone or broken beside a readable old item is deleted and the old
    /// item opens (no bind that must fail); an unbound key is never bound.
    @MainActor
    func testWithoutAPasscodeTheOldItemOpensAndNothingIsBound() async {
        for answer in [LockRelease.invalidated, .broken] {
            let keys = FakeKeys(plain: key, bound: other)
            keys.script = [answer]
            keys.screenLock = false
            let outcome = await KeyLock(keys: keys, holder: KeyHolder()).unlock(lockOn: true)
            XCTAssertEqual(outcome, .opened, "\(answer)")
            XCTAssertEqual(keys.log, ["release:unlock", "deleteBound"], "\(answer)")
            XCTAssertEqual(keys.plainKey, key)
        }
        let plain = FakeKeys(plain: key)
        plain.screenLock = false
        let opened = await KeyLock(keys: plain, holder: KeyHolder()).unlock(lockOn: true)
        XCTAssertEqual(opened, .opened)
        XCTAssertEqual(plain.log, [])
    }

    /// Decisions 397 and 398: the notice counts as answered only once a bound key read back through the person: a bind's
    /// equal read-back (the unlock's or the turn-on's), or an unlock of a key already bound. Never on a refusal.
    @MainActor
    func testTheNoticeIsAnsweredOnlyAfterABoundKeyReadsBack() async {
        var answered = 0
        let migrated = FakeKeys(plain: key)
        migrated.onRelease = { XCTAssertEqual(answered, 0, "not before the read-back") }
        _ = await KeyLock(keys: migrated, holder: KeyHolder()) { answered += 1 }.unlock(lockOn: true)
        XCTAssertEqual(answered, 1)
        answered = 0
        _ = await KeyLock(keys: FakeKeys(bound: key), holder: KeyHolder()) { answered += 1 }.unlock(lockOn: true)
        XCTAssertEqual(answered, 1, "a key already bound reads as answered")
        answered = 0
        _ = await KeyLock(keys: FakeKeys(plain: key), holder: KeyHolder()) { answered += 1 }.turnOn {}
        XCTAssertEqual(answered, 1, "turning on from Off (395's question says the same) answers it")
        answered = 0
        for keys in [FakeKeys(plain: key), FakeKeys(bound: key)] {
            keys.script = [.refused]
            _ = await KeyLock(keys: keys, holder: KeyHolder()) { answered += 1 }.unlock(lockOn: true)
        }
        let refusedOn = FakeKeys(plain: key)
        refusedOn.script = [.refused]
        _ = await KeyLock(keys: refusedOn, holder: KeyHolder()) { answered += 1 }.turnOn {}
        XCTAssertEqual(answered, 0, "a refusal answers nothing")
    }

    /// M2: during the turn-on prompt SKIPTI is open, so the holder carries the key (an open reads the item just stored
    /// as bound); it is zeroed when the turn-on does not finish.
    @MainActor
    func testTheTurnOnPromptCarriesTheKey() async {
        let holder = KeyHolder()
        let keys = FakeKeys(plain: key)
        keys.onRelease = { XCTAssertTrue(holder.isHeld, "held during the prompt") }
        let on = await KeyLock(keys: keys, holder: holder).turnOn {}
        XCTAssertEqual(on, .opened)
        XCTAssertTrue(holder.isHeld)
        let holder2 = KeyHolder()
        let refused = FakeKeys(plain: key)
        refused.script = [.refused]
        let outcome = await KeyLock(keys: refused, holder: holder2).turnOn {}
        XCTAssertEqual(outcome, .refused)
        XCTAssertFalse(holder2.isHeld, "zeroed when it did not finish")
    }

    /// Decision 398 on an AppLock: the lock screen shows the notice while the next unlock would bind and it is
    /// unanswered; a refusal leaves it; the binding unlock answers it; the flag counts only with its vault file.
    @MainActor
    func testTheLockScreenShowsTheNoticeUntilItIsAnswered() async {
        XCTAssertTrue(AppLockRules.noticeShows(answered: false, keyBound: false, lockOn: true))
        XCTAssertFalse(AppLockRules.noticeShows(answered: true, keyBound: false, lockOn: true), "answered")
        XCTAssertFalse(AppLockRules.noticeShows(answered: false, keyBound: true, lockOn: true), "a key already bound")
        XCTAssertFalse(AppLockRules.noticeShows(answered: false, keyBound: false, lockOn: false), "the lock off")
        XCTAssertTrue(AppLockRules.answered(flag: true, vaultExists: true))
        XCTAssertFalse(AppLockRules.answered(flag: true, vaultExists: false), "394's rule: never without its vault file")

        let keys = FakeKeys(plain: key)
        keys.script = [.refused]
        let lock = rigged(keys)
        lock.launch(keyBound: false, vaultExists: true, available: true)
        XCTAssertTrue(lock.locked)
        XCTAssertTrue(lock.noticeShows, "an unanswered install sees the notice on its lock screen")
        lock.setActive(true)
        await lock.unlock()
        XCTAssertFalse(lock.defaults.bool(forKey: AppLock.noticeKey), "a refusal leaves it unset")
        XCTAssertTrue(lock.noticeShows)
        await lock.unlock()
        XCTAssertFalse(lock.locked)
        XCTAssertTrue(lock.defaults.bool(forKey: AppLock.noticeKey), "written after the read-back")
        XCTAssertFalse(lock.noticeShows)
        // The next close: answered and bound, the ordinary lock.
        lock.wentToBackground()
        scheduled.last?.1()
        XCTAssertTrue(lock.locked)
        XCTAssertFalse(lock.noticeShows)
        // A launch with no vault file forgets the flag (394's rule; the next ledger asks again).
        lock.launch(keyBound: false, vaultExists: false, available: true)
        XCTAssertFalse(lock.defaults.bool(forKey: AppLock.noticeKey))
        let screen = try? slice(try source("AppLock.swift"), from: "struct AppLockScreen: View {", to: "\n}\n")
        XCTAssertTrue(screen?.contains("Text(verbatim: lock.noticeShows ? AppLockCopy.notice : AppLockCopy.detail)") == true)
        XCTAssertTrue(screen?.contains("Text(verbatim: lock.noticeShows ? AppLockCopy.unlockBind : AppLockCopy.unlock)") == true)
        let keysSource = try? source("VaultKeys.swift")
        XCTAssertTrue(keysSource?.contains("UserDefaults.standard.removeObject(forKey: AppLock.noticeKey)") == true,
                      "the erase forgets the notice with the ledger")
    }

    /// M5: leaving while the unlock prompt is up (the person went Home; iOS's own prompt never backgrounds the app) is
    /// not time away, but the return is a front, so the lock screen asks again instead of leaving "Not unlocked".
    @MainActor
    func testLeavingDuringTheUnlockPromptAsksAgainOnTheReturn() async {
        let keys = FakeKeys(bound: key)
        let lock = rigged(keys)
        lock.launch(keyBound: true, vaultExists: true, available: true)
        lock.setActive(true)
        lock.cameToFront(available: true)
        let before = lock.fronts
        keys.script = [.refused]
        keys.onRelease = { [unowned lock] in MainActor.assumeIsolated { lock.setActive(false); lock.wentToBackground() } }
        await lock.unlock()
        XCTAssertTrue(lock.locked)
        XCTAssertTrue(scheduled.isEmpty, "not time away")
        lock.setActive(true)
        lock.cameToFront(available: true)
        XCTAssertEqual(lock.fronts, before + 1, "the return asks again")
        lock.setActive(false)
        lock.setActive(true)
        lock.cameToFront(available: true)
        XCTAssertEqual(lock.fronts, before + 1, "and only once")
    }

    /// M10: a second launch decision that closes brings the listeners down (only the process's first skips them).
    @MainActor
    func testALaterLaunchThatClosesBringsTheListenersDown() async {
        let lock = await unlocked(FakeKeys(bound: key))
        XCTAssertEqual(downs, 0)
        lock.launch(keyBound: true, vaultExists: true, available: true)
        XCTAssertTrue(lock.locked)
        XCTAssertEqual(downs, 1)
    }

    // MARK: - KeyLock: on and off

    @MainActor
    func testTurningOnBindsReadsBackStoresTheSettingThenDeletes() async throws {
        let keys = FakeKeys(plain: key)
        let holder = KeyHolder()
        let outcome = await KeyLock(keys: keys, holder: holder).turnOn { keys.log.append("commitOn") }
        XCTAssertEqual(outcome, .opened)
        XCTAssertEqual(keys.log, ["storeBound", "release:turnOn", "commitOn", "deletePlain"])
        XCTAssertEqual(try holder.read(), key)
        // Already bound: the setting only.
        let bound = FakeKeys(bound: key)
        var committed = false
        let again = await KeyLock(keys: bound, holder: KeyHolder()).turnOn { committed = true }
        XCTAssertEqual(again, .opened)
        XCTAssertTrue(committed)
        XCTAssertEqual(bound.log, [])
        // No key at all: nothing to protect, nothing stored.
        var none = false
        let empty = await KeyLock(keys: FakeKeys(), holder: KeyHolder()).turnOn { none = true }
        XCTAssertEqual(empty, .failed(.noKey))
        XCTAssertFalse(none)
    }

    @MainActor
    func testTurningOnThatDoesNotFinishLeavesTheLockOffAsItWas() async {
        for answer in [LockRelease.refused, .broken, .invalidated, .key(other)] {
            let keys = FakeKeys(plain: key)
            keys.script = [answer]
            var committed = false
            let outcome = await KeyLock(keys: keys, holder: KeyHolder()).turnOn { committed = true }
            XCTAssertNotEqual(outcome, .opened, "\(answer)")
            XCTAssertFalse(committed, "\(answer): the setting is not stored")
            XCTAssertEqual(keys.plainKey, key)
            XCTAssertNil(keys.boundKey)
        }
    }

    @MainActor
    func testTurningOffReleasesStoresReadsBackThenDeletesAndZeroes() async throws {
        let keys = FakeKeys(bound: key)
        let holder = KeyHolder()
        try holder.put(key)
        let outcome = await KeyLock(keys: keys, holder: holder).turnOff { keys.log.append("commitOff") }
        XCTAssertEqual(outcome, .opened)
        XCTAssertEqual(keys.log, ["release:turnOff", "storePlain", "commitOff", "deleteBound"])
        XCTAssertEqual(keys.plainKey, key)
        XCTAssertFalse(holder.isHeld)
        XCTAssertEqual(holder.storageSnapshot(), [UInt8](repeating: 0, count: 32))
    }

    @MainActor
    func testTurningOffThatDoesNotFinishLeavesTheLockOnAsItWas() async throws {
        let cases: [(String, (FakeKeys) -> Void)] = [
            ("cancelled", { $0.script = [.refused] }),
            ("invalidated", { $0.script = [.invalidated] }),
            ("broken", { $0.script = [.broken] }),
            ("not written", { $0.failStorePlain = true }),
            ("written but not read back", { $0.lossyPlain = true }),
            ("a key unlike the held one", { [other] in $0.script = [.key(other)] }),
            ("an old lock-off item unlike it", { [other] in $0.plainKey = other }),
        ]
        for (name, setUp) in cases {
            let keys = FakeKeys(bound: key)
            setUp(keys)
            let holder = KeyHolder()
            try holder.put(key)
            var committed = false
            let outcome = await KeyLock(keys: keys, holder: holder).turnOff { committed = true }
            XCTAssertNotEqual(outcome, .opened, name)
            XCTAssertFalse(committed, "\(name): the setting is not stored")
            XCTAssertEqual(keys.boundKey, key, "\(name): the bound item stays")
            XCTAssertEqual(try holder.read(), key, "\(name): the key stays held")
            XCTAssertFalse(keys.log.contains("deleteBound"), name)
        }
    }

    @MainActor
    func testAHeldKeySurvivesThePasscodeGoingAndNothingElseMovesIt() throws {
        let keys = FakeKeys(bound: key)
        let holder = KeyHolder()
        try holder.put(key)
        XCTAssertTrue(KeyLock(keys: keys, holder: holder).keepWithoutScreenLock())
        XCTAssertEqual(keys.plainKey, key)
        XCTAssertNil(keys.boundKey)
        // Negatives: not held, or not bound, changes nothing.
        let locked = FakeKeys(bound: key)
        XCTAssertFalse(KeyLock(keys: locked, holder: KeyHolder()).keepWithoutScreenLock())
        XCTAssertEqual(locked.log, [])
        let plain = FakeKeys(plain: key)
        let held = KeyHolder()
        try held.put(key)
        XCTAssertFalse(KeyLock(keys: plain, holder: held).keepWithoutScreenLock())
        XCTAssertEqual(plain.log, [])
        // A lock-off write that does not read back keeps the bound item.
        let lossy = FakeKeys(bound: key)
        lossy.lossyPlain = true
        let h3 = KeyHolder()
        try h3.put(key)
        XCTAssertFalse(KeyLock(keys: lossy, holder: h3).keepWithoutScreenLock())
        XCTAssertEqual(lossy.boundKey, key)
        // An old lock-off item unlike the held key never replaces the bound one.
        let unlike = FakeKeys(plain: other, bound: key)
        let h4 = KeyHolder()
        try h4.put(key)
        XCTAssertFalse(KeyLock(keys: unlike, holder: h4).keepWithoutScreenLock())
        XCTAssertEqual(unlike.boundKey, key)
        XCTAssertEqual(unlike.plainKey, other)
    }

    // MARK: - The phone's half on a fake Keychain and a fake prompt

    final class FakeItem: BoundItem {
        var stored: Data?
        var log: [String] = []
        var addStatus: OSStatus = errSecSuccess
        var deleteStatus: OSStatus?
        var copyStatus: OSStatus?
        var copyData: Data??
        var presenceStatus: OSStatus?
        var copiedWith: LAContext?
        func add(_ key: Data) -> OSStatus {
            log.append("add")
            if addStatus == errSecSuccess { stored = key }
            return addStatus
        }
        func copy(using context: LAContext) -> (OSStatus, Data?) {
            log.append("copy")
            copiedWith = context
            if let copyStatus { return (copyStatus, copyData ?? nil) }
            return stored.map { (errSecSuccess, $0) } ?? (errSecItemNotFound, nil)
        }
        func presence() -> OSStatus {
            log.append("presence")
            return presenceStatus ?? (stored == nil ? errSecItemNotFound : errSecSuccess)
        }
        func delete() -> OSStatus {
            log.append("delete")
            if let deleteStatus { return deleteStatus }
            let had = stored != nil
            stored = nil
            return had ? errSecSuccess : errSecItemNotFound
        }
    }

    final class FakePrompt: LockAuthenticator {
        var answer: LockAuthentication
        var reasons: [String] = []
        var given: LAContext?
        var passcode = true
        init(_ answer: LockAuthentication) { self.answer = answer }
        func canAuthenticate() -> Bool { passcode }
        func authenticate(reason: String) async -> LockAuthentication {
            reasons.append(reason)
            if case .passed(let context) = answer { given = context }
            return answer
        }
    }

    final class MemoryKeystore: SkiptiKeystore, @unchecked Sendable {
        var key: Data?
        var failLoad = false
        func provision(key: Data) throws { self.key = key }
        func load() throws -> Data? {
            if failLoad { throw StoreError.Keystore("refused") }
            return key
        }
        func destroy() throws { key = nil }
    }

    private func phoneKeys(item: FakeItem = FakeItem(), prompt: FakePrompt = FakePrompt(.refused),
                           plain: MemoryKeystore = MemoryKeystore(), marker: BoundMarker? = nil) -> KeychainLockKeys {
        KeychainLockKeys(plainKeys: plain, item: item, marker: marker ?? BoundMarker(defaults()), authenticator: prompt)
    }

    /// The release looks for the item first (no prompt), asks ONE prompt, reads once with exactly that context, and
    /// invalidates it after.
    @MainActor
    func testTheReleaseLooksFirstThenAsksOnceThenReadsWithThatContext() async {
        let item = FakeItem()
        item.stored = key
        let context = LAContext()
        let prompt = FakePrompt(.passed(context))
        let keys = phoneKeys(item: item, prompt: prompt)
        guard case .key(let read) = await keys.release(.unlock) else { return XCTFail("no key") }
        XCTAssertEqual(read, key)
        XCTAssertEqual(item.log, ["presence", "copy"])
        XCTAssertEqual(prompt.reasons, [AppLockCopy.reason])
        XCTAssertTrue(item.copiedWith === context, "read with the context that just evaluated")
        _ = await keys.release(.turnOn)
        _ = await keys.release(.turnOff)
        XCTAssertEqual(prompt.reasons, [AppLockCopy.reason, AppLockCopy.promptOn, AppLockCopy.promptOff])
    }

    @MainActor
    func testTheReleaseMapsEveryAnswer() async {
        // Gone before anyone is asked: invalidated, no prompt.
        let gone = FakePrompt(.passed(LAContext()))
        let goneItem = FakeItem()
        guard case .invalidated = await phoneKeys(item: goneItem, prompt: gone).release(.unlock) else { return XCTFail() }
        XCTAssertEqual(gone.reasons, [], "no prompt for an item that is gone")
        XCTAssertEqual(goneItem.log, ["presence"])
        // An unknown answer to the look: broken, no prompt.
        let odd = FakeItem()
        odd.presenceStatus = errSecDecode
        let oddPrompt = FakePrompt(.passed(LAContext()))
        guard case .broken = await phoneKeys(item: odd, prompt: oddPrompt).release(.unlock) else { return XCTFail() }
        XCTAssertEqual(oddPrompt.reasons, [])
        // A passcode-only item answers "interaction not allowed" to the quiet look: it is there.
        let quiet = FakeItem()
        quiet.stored = key
        quiet.presenceStatus = errSecInteractionNotAllowed
        guard case .key = await phoneKeys(item: quiet, prompt: FakePrompt(.passed(LAContext()))).release(.unlock) else {
            return XCTFail()
        }
        // Refused: nothing read.
        let refusedItem = FakeItem()
        refusedItem.stored = key
        guard case .refused = await phoneKeys(item: refusedItem, prompt: FakePrompt(.refused)).release(.unlock) else {
            return XCTFail()
        }
        XCTAssertEqual(refusedItem.log, ["presence"], "never read without the authentication")
        // No passcode now: invalidated, nothing read.
        let noPass = FakeItem()
        noPass.stored = key
        guard case .invalidated = await phoneKeys(item: noPass, prompt: FakePrompt(.noPasscode)).release(.unlock) else {
            return XCTFail()
        }
        XCTAssertEqual(noPass.log, ["presence"])
        // The read's own answers.
        let table: [(OSStatus, Data?, String)] = [
            (errSecItemNotFound, nil, "invalidated"), (errSecUserCanceled, nil, "refused"), (errSecAuthFailed, nil, "refused"),
            (errSecInteractionNotAllowed, nil, "refused"), (errSecDecode, nil, "broken"),
            (errSecSuccess, Data([1, 2, 3]), "broken"), (errSecSuccess, nil, "broken"),
        ]
        for (status, data, expected) in table {
            let item = FakeItem()
            item.stored = key
            item.copyStatus = status
            item.copyData = .some(data)
            let got: String
            switch await phoneKeys(item: item, prompt: FakePrompt(.passed(LAContext()))).release(.unlock) {
            case .key: got = "key"
            case .refused: got = "refused"
            case .broken: got = "broken"
            case .invalidated: got = "invalidated"
            }
            XCTAssertEqual(got, expected, "status \(status)")
        }
    }

    /// The marker is written before the item and cleared after it, so it never lags; `isBound` is the marker OR the
    /// item (a lost marker never reads a bound key as "no key"); a failed delete keeps the marker.
    @MainActor
    func testTheMarkerNeverLagsTheItem() throws {
        let item = FakeItem()
        let marker = BoundMarker(defaults())
        let keys = phoneKeys(item: item, marker: marker)
        XCTAssertFalse(keys.isBound())
        item.addStatus = errSecNotAvailable
        XCTAssertThrowsError(try keys.storeBound(key))
        XCTAssertTrue(marker.isSet, "set before the add, kept when it failed")
        XCTAssertTrue(keys.isBound(), "the marker alone says bound")
        item.addStatus = errSecSuccess
        try keys.storeBound(key)
        XCTAssertEqual(item.stored, key)
        marker.clear()
        XCTAssertTrue(keys.isBound(), "the item alone says bound")
        marker.set()
        item.deleteStatus = errSecDecode
        XCTAssertThrowsError(try keys.deleteBound())
        XCTAssertTrue(marker.isSet, "a failed delete keeps the marker")
        item.deleteStatus = nil
        try keys.deleteBound()
        XCTAssertFalse(marker.isSet)
        XCTAssertFalse(keys.isBound())
        XCTAssertThrowsError(try keys.storeBound(Data([1, 2])), "only a 32-byte key")
        // Fail closed: a look the Keychain answers oddly reads as bound.
        item.presenceStatus = errSecDecode
        XCTAssertTrue(keys.isBound())
    }

    /// Decision 395: "lost" only when the key was bound (the marker), the item is gone and no lock-off item reads.
    @MainActor
    func testTheKeyIsLostOnlyWhenEveryCopyIsGone() {
        let item = FakeItem()
        let marker = BoundMarker(defaults())
        let plain = MemoryKeystore()
        let keys = phoneKeys(item: item, plain: plain, marker: marker)
        XCTAssertFalse(keys.lost(), "never bound")
        marker.set()
        XCTAssertTrue(keys.lost(), "bound, the item gone, no lock-off item")
        plain.key = key
        XCTAssertFalse(keys.lost(), "a lock-off item still holds it")
        plain.key = nil
        item.stored = key
        XCTAssertFalse(keys.lost(), "the item is there")
        item.stored = nil
        plain.failLoad = true
        XCTAssertFalse(keys.lost(), "a lock-off read that fails is not proof it is gone")
        keys.forgetLeftovers()
        XCTAssertFalse(marker.isSet)
    }

    // MARK: - The launch, before the vault opens

    @MainActor
    func testTheLaunchDecidesFromTheBoundKeyAndTheVaultFile() {
        let on = LockTimeout.twoMinutes
        for timeout in LockTimeout.allCases {
            for available in [true, false] {
                for vault in [true, false] {
                    XCTAssertTrue(AppLockRules.lockedAtLaunch(timeout: timeout, available: available, keyBound: true,
                                                              vaultExists: vault), "bound \(timeout) \(available) \(vault)")
                }
            }
        }
        XCTAssertTrue(AppLockRules.lockedAtLaunch(timeout: on, available: true, keyBound: false, vaultExists: true))
        XCTAssertFalse(AppLockRules.lockedAtLaunch(timeout: on, available: true, keyBound: false, vaultExists: false),
                       "a first launch has nothing to lock")
        XCTAssertFalse(AppLockRules.lockedAtLaunch(timeout: .off, available: true, keyBound: false, vaultExists: true))
        XCTAssertFalse(AppLockRules.lockedAtLaunch(timeout: on, available: false, keyBound: false, vaultExists: true))
        // Decision 394: the mirror without its vault never counts; with it, a missing or stale mirror locks.
        XCTAssertFalse(AppLockRules.launchedBefore(vaultExists: false))
        XCTAssertTrue(AppLockRules.launchedBefore(vaultExists: true))
    }

    /// The order in the source: the lock decides from the vault file and the bound key before anything opens the vault;
    /// the open waits for the unlock; a lost key gets the recovery screen with its cause; the cloud never starts while
    /// locked; the mirrors are seeded from each launch's open.
    @MainActor
    func testTheLaunchDecidesBeforeAnythingOpensTheVault() throws {
        let app = try source("SkiptiApp.swift")
        let gate = try slice(app, from: "private func loadGate(retry: Bool = false) {", to: "    private func openVault(")
        inOrder(gate, ["let vaultExists = FileManager.default.fileExists(atPath: path)",
                       "if !vaultExists { keys.forgetLeftovers() }", "let keyBound = VaultKeys.bound(path)",
                       "let keyLost = vaultExists && keys.lost()", "guard run == gateRun else { return }",
                       "vaultError = AppLockCopy.keyGone", "lock.launch(keyBound: keyBound, vaultExists: vaultExists)",
                       "await lock.whenOpen()", "guard run == gateRun else { return }", "openVault(path: path, retry: reading)"])
        for banned in ["LedgerStore(", "VaultGate.open", "kvGet", "VaultRecovery.launch"] {
            XCTAssertFalse(gate.contains(banned), "nothing opens the vault before the lock decides: \(banned)")
        }
        XCTAssertEqual(count("lock.launch(keyBound:", in: app), 1, "one launch decision")
        XCTAssertFalse(app.contains("lock.launch()"), "the old launch after the open is gone")
        let open = try slice(app, from: "    private func openVault(path: String, retry: Bool) {", to: "\n    }\n}\n")
        inOrder(open, ["let launch = VaultRecovery.launch(store)",
                       "if case .opened = launch { LaunchMirror.seed(path: path) { try store.kvGet(key: $0) } }"])
        let scene = try slice(app, from: ".onChange(of: scenePhase) { _, phase in", to: "\n                }\n")
        inOrder(scene, ["lock.setActive(phase == .active)", "if phase == .active { lock.keepIfScreenLockGone() }",
                        "if phase == .active { lock.cameToFront() }", "updateCurtain()",
                        "CloudSync.shared.appIsActive(phase == .active && cloudMayRun)"])
        XCTAssertTrue(app.contains("private var cloudMayRun: Bool { lock.launchDecided && !lock.locked }"))
        XCTAssertTrue(app.contains(".onChange(of: lock.keyLost) { _, lost in\n                    if lost { vaultError = AppLockCopy.keyGone }"))
        XCTAssertTrue(app.contains("enabled: !verificationArg && (onboardingComplete == true || lock.locked) && vaultError == nil,"),
                      "a locked launch shows the lock over the waiting tick")
    }

    /// The decision on an AppLock of its own: a bound key or a ledger with the lock on locks before anything opens;
    /// the waiting open resumes only at the unlock.
    @MainActor
    func testTheLaunchLocksAndTheOpenWaitsForTheUnlock() async {
        let lock = rigged(FakeKeys(bound: key))
        lock.launch(keyBound: true, vaultExists: true, available: true)
        XCTAssertTrue(lock.locked)
        XCTAssertTrue(lock.launchDecided)
        XCTAssertEqual(downs, 0, "no listener ran before the launch's decision")
        var resumed = false
        let waiting = Task { @MainActor in
            await lock.whenOpen()
            resumed = true
        }
        await Task.yield()
        XCTAssertFalse(resumed, "the open waits while locked")
        lock.setActive(true)
        await lock.unlock()
        _ = await waiting.value
        XCTAssertTrue(resumed)
        // A first launch with no vault is not locked.
        let fresh = rigged(FakeKeys())
        fresh.launch(keyBound: false, vaultExists: false, available: true)
        XCTAssertFalse(fresh.locked)
    }

    // MARK: - AppLock: closing and opening

    private var downs = 0
    private var ups = 0
    private var flushes = 0
    private var heldAtDown: Bool?
    private var scheduled: [(TimeInterval, @MainActor () -> Void)] = []
    private var cancelled = 0

    @MainActor
    private func rigged(_ keys: FakeKeys, holder: KeyHolder = KeyHolder(), timeout: LockTimeout = .twoMinutes,
                        canLock: Bool = true) -> AppLock {
        let lock = AppLock()
        let store = defaults()
        store.set(timeout.rawValue, forKey: LockTimeout.storageKey)
        lock.defaults = store
        lock.holder = holder
        lock.keys = { keys }
        lock.listenersDown = { [unowned self] in self.downs += 1; self.heldAtDown = holder.isHeld }
        lock.listenersUp = { [unowned self] in self.ups += 1 }
        lock.flushToken = { [unowned self] in self.flushes += 1 }
        lock.canLockNow = { canLock }
        lock.keyBoundNow = { keys.isBound() }
        lock.vaultExistsNow = { true }
        lock.schedule = { [unowned self] seconds, run in
            self.scheduled.append((seconds, run))
            return { [unowned self] in self.cancelled += 1 }
        }
        return lock
    }

    @MainActor
    private func unlocked(_ keys: FakeKeys, holder: KeyHolder = KeyHolder(), timeout: LockTimeout = .twoMinutes) async -> AppLock {
        let lock = rigged(keys, holder: holder, timeout: timeout)
        lock.launch(keyBound: keys.isBound(), vaultExists: true, available: true)
        XCTAssertTrue(lock.locked)
        lock.setActive(true)
        lock.cameToFront(available: true)
        await lock.unlock()
        XCTAssertFalse(lock.locked)
        return lock
    }

    @MainActor
    func testTheUnlockFillsTheHolderOpensAndBringsTheListenersBack() async throws {
        let holder = KeyHolder()
        let lock = await unlocked(FakeKeys(bound: key), holder: holder)
        XCTAssertEqual(try holder.read(), key)
        XCTAssertEqual(ups, 1, "the listeners read on from the saved cursors")
        XCTAssertEqual(flushes, 1, "the waiting token is written")
        XCTAssertNil(lock.failure)
    }

    @MainActor
    func testTheBackgroundCloseZeroesTheHolderThenStopsTheListeners() async throws {
        let holder = KeyHolder()
        let lock = await unlocked(FakeKeys(bound: key), holder: holder)
        lock.setActive(false)
        lock.wentToBackground(Date(timeIntervalSince1970: 0))
        XCTAssertEqual(scheduled.count, 1)
        XCTAssertEqual(scheduled.first?.0, 120, "two minutes")
        XCTAssertTrue(holder.isHeld, "held until the timeout passes")
        scheduled[0].1()
        XCTAssertTrue(lock.locked)
        XCTAssertFalse(holder.isHeld)
        XCTAssertEqual(holder.storageSnapshot(), [UInt8](repeating: 0, count: 32))
        XCTAssertEqual(downs, 1)
        XCTAssertEqual(heldAtDown, false, "zeroed before the listeners came down")
    }

    @MainActor
    func testAReturnPastTheTimeoutClosesEvenWhenTheTimerNeverRan() async {
        let holder = KeyHolder()
        let lock = await unlocked(FakeKeys(bound: key), holder: holder)
        lock.wentToBackground(Date(timeIntervalSince1970: 0))
        lock.cameToFront(Date(timeIntervalSince1970: 121), available: true)
        XCTAssertEqual(cancelled, 1, "the timer was cancelled")
        XCTAssertTrue(lock.locked)
        XCTAssertFalse(holder.isHeld)
        XCTAssertEqual(downs, 1)
    }

    /// Immediately closes as SKIPTI leaves (iOS suspends a background app, so a zero timer could wait for the return).
    @MainActor
    func testImmediatelyClosesAsSkiptiLeaves() async {
        let holder = KeyHolder()
        let lock = await unlocked(FakeKeys(bound: key), holder: holder, timeout: .immediately)
        lock.wentToBackground()
        XCTAssertTrue(scheduled.isEmpty)
        XCTAssertTrue(lock.locked)
        XCTAssertFalse(holder.isHeld)
    }

    /// Negatives: a return inside the timeout keeps the key; an unlock while not active leaves the cloud to the scene;
    /// a lock that cannot lock (no passcode) schedules nothing.
    @MainActor
    func testWhatDoesNotCloseTheLock() async {
        let holder = KeyHolder()
        let lock = await unlocked(FakeKeys(bound: key), holder: holder)
        lock.wentToBackground(Date(timeIntervalSince1970: 0))
        lock.cameToFront(Date(timeIntervalSince1970: 60), available: true)
        XCTAssertFalse(lock.locked)
        XCTAssertTrue(holder.isHeld)
        XCTAssertEqual(downs, 0)
        ups = 0
        let quiet = rigged(FakeKeys(bound: key))
        quiet.launch(keyBound: true, vaultExists: true, available: true)
        await quiet.unlock()
        XCTAssertFalse(quiet.locked)
        XCTAssertEqual(ups, 0, "not active: the scene brings the cloud back")
        scheduled = []
        let noLock = rigged(FakeKeys(plain: key), canLock: false)
        noLock.launch(keyBound: false, vaultExists: true, available: false)
        noLock.wentToBackground()
        XCTAssertTrue(scheduled.isEmpty)
        XCTAssertFalse(noLock.locked)
    }

    @MainActor
    func testACancelledUnlockStaysLockedAndSaysSo() async {
        let holder = KeyHolder()
        let keys = FakeKeys(bound: key)
        keys.script = [.refused]
        let lock = rigged(keys, holder: holder)
        lock.launch(keyBound: true, vaultExists: true, available: true)
        lock.setActive(true)
        await lock.unlock()
        XCTAssertTrue(lock.locked)
        XCTAssertFalse(holder.isHeld)
        XCTAssertEqual(lock.failure, AppLockCopy.failed)
        XCTAssertEqual(keys.boundKey, key)
        XCTAssertFalse(lock.keyLost)
        XCTAssertEqual(flushes, 0, "nothing written while locked")
        // The key gone for good: the recovery screen with its cause (never an erase by itself), no line under Unlock.
        keys.script = [.invalidated]
        await lock.unlock()
        XCTAssertNil(lock.failure)
        XCTAssertTrue(lock.keyLost)
        XCTAssertEqual(keys.boundKey, key, "never erased")
        // Broken: its own line, not lost.
        let broken = FakeKeys(bound: key)
        broken.script = [.broken]
        let other = rigged(broken)
        other.launch(keyBound: true, vaultExists: true, available: true)
        await other.unlock()
        XCTAssertEqual(other.failure, AppLockCopy.keyUnreadable)
        XCTAssertFalse(other.keyLost)
    }

    @MainActor
    func testABackgroundMoveWhileTheUnlockPromptIsUpIsNotTimeAway() async {
        let keys = FakeKeys(bound: key)
        let lock = rigged(keys)
        keys.onRelease = { [unowned lock] in MainActor.assumeIsolated { lock.wentToBackground(Date(timeIntervalSince1970: 0)) } }
        lock.launch(keyBound: true, vaultExists: true, available: true)
        await lock.unlock()
        XCTAssertFalse(lock.locked)
        XCTAssertTrue(scheduled.isEmpty)
        lock.cameToFront(Date(timeIntervalSince1970: 10_000), available: true)
        XCTAssertFalse(lock.locked, "the passcode page was part of unlocking")
    }

    /// SKIPTI left while the turn-on prompt was up and the person finished it: the lock is on now, so the return counts
    /// that time away and closes, zeroing the key the turn-on just held.
    @MainActor
    func testLeavingDuringTheTurnOnPromptStillCountsAsTimeAway() async {
        let holder = KeyHolder()
        let keys = FakeKeys(plain: key)
        let lock = rigged(keys, holder: holder, timeout: .off)
        lock.launch(keyBound: false, vaultExists: true, available: true)
        XCTAssertFalse(lock.locked)
        keys.onRelease = { [unowned lock] in MainActor.assumeIsolated { lock.wentToBackground(Date(timeIntervalSince1970: 0)) } }
        let outcome = await lock.turnOn(.oneMinute)
        XCTAssertEqual(outcome, .opened)
        XCTAssertEqual(lock.timeout, .oneMinute)
        XCTAssertTrue(holder.isHeld, "held while still away")
        lock.cameToFront(Date(timeIntervalSince1970: 61), available: true)
        XCTAssertTrue(lock.locked)
        XCTAssertFalse(holder.isHeld)
        // Negatives: Off is not a turn-on, and a refused turn-on stores nothing.
        let refused = FakeKeys(plain: key)
        refused.script = [.refused]
        let page = rigged(refused, timeout: .off)
        let off = await page.turnOn(.off)
        XCTAssertEqual(off, .refused)
        let cancelledOn = await page.turnOn(.fiveMinutes)
        XCTAssertEqual(cancelledOn, .refused)
        XCTAssertEqual(page.timeout, .off)
    }

    @MainActor
    func testTurningOffThroughTheLockStoresOffOnlyOnceTheKeyIsBack() async {
        let holder = KeyHolder()
        let keys = FakeKeys(bound: key)
        let lock = await unlocked(keys, holder: holder)
        keys.script = [.refused]
        let cancelledOff = await lock.turnOff()
        XCTAssertEqual(cancelledOff, .refused)
        XCTAssertEqual(lock.timeout, .twoMinutes)
        let done = await lock.turnOff()
        XCTAssertEqual(done, .opened)
        XCTAssertEqual(lock.timeout, .off)
        XCTAssertEqual(keys.plainKey, key)
        XCTAssertNil(keys.boundKey)
        XCTAssertFalse(holder.isHeld)
    }

    /// The look on Android found it: a lock closed in the background asked its prompt from there. Here the lock screen
    /// asks on each front from the background (and the first activation), only while active; a prompt's own inactive
    /// moment is no front, so a cancel never re-asks by itself.
    @MainActor
    func testTheLockScreenAsksOnlyOnAFrontWhileActive() throws {
        let lock = rigged(FakeKeys(bound: key))
        XCTAssertEqual(lock.fronts, 0)
        lock.setActive(true)
        lock.cameToFront(available: true)
        XCTAssertEqual(lock.fronts, 1, "the first activation is a front")
        lock.setActive(false)
        lock.setActive(true)
        lock.cameToFront(available: true)
        XCTAssertEqual(lock.fronts, 1, "inactive and back (the prompt itself) is not")
        lock.wentToBackground()
        lock.cameToFront(available: true)
        XCTAssertEqual(lock.fronts, 2, "a return from the background is")
        let screen = try slice(try source("AppLock.swift"), from: "struct AppLockScreen: View {", to: "\n}\n")
        // Decision 398: never by itself while the notice shows (the person reads it and taps the binding Unlock).
        XCTAssertTrue(screen.contains(".task(id: lock.fronts) { if lock.active, !lock.noticeShows { await lock.unlock() } }"))
        XCTAssertFalse(screen.contains(".task { await lock.unlock() }"))
    }

    @MainActor
    func testTheBackgroundCloseFollowsTheTimeout() {
        XCTAssertEqual(AppLockRules.closesAfter(timeout: .immediately, canLock: true), 0)
        XCTAssertEqual(AppLockRules.closesAfter(timeout: .oneMinute, canLock: true), 60)
        XCTAssertEqual(AppLockRules.closesAfter(timeout: .fifteenMinutes, canLock: true), 900)
        XCTAssertNil(AppLockRules.closesAfter(timeout: .off, canLock: true))
        XCTAssertNil(AppLockRules.closesAfter(timeout: .twoMinutes, canLock: false))
    }

    /// iOS deletes the bound item when the passcode goes; the held key is stored as before at the return AND when the
    /// timer fires (which would otherwise zero the only copy left).
    @MainActor
    func testAHeldKeyIsKeptWhenThePasscodeGoes() async throws {
        let holder = KeyHolder()
        let keys = FakeKeys(bound: key)
        let lock = await unlocked(keys, holder: holder)
        lock.keepIfScreenLockGone(available: true)
        XCTAssertFalse(keys.log.contains("storePlain"), "a passcode still set changes nothing")
        lock.wentToBackground()
        XCTAssertEqual(scheduled.count, 1)
        // The passcode goes while away: the timer keeps the key instead of zeroing the only copy, and cannot lock.
        lock.canLockNow = { false }
        scheduled[0].1()
        XCTAssertEqual(keys.plainKey, key)
        XCTAssertNil(keys.boundKey)
        XCTAssertFalse(lock.locked, "no passcode: nothing to lock with")
        // At a return too (the scene's call), and a key not held is never touched.
        let keys2 = FakeKeys(bound: key)
        let lock2 = await unlocked(keys2)
        lock2.keepIfScreenLockGone(available: false)
        XCTAssertEqual(keys2.plainKey, key)
        let keys3 = FakeKeys(bound: key)
        let lock3 = rigged(keys3)
        lock3.launch(keyBound: true, vaultExists: true, available: true)
        lock3.keepIfScreenLockGone(available: false)
        XCTAssertEqual(keys3.log, [], "not held: nothing to keep")
        let timer = try slice(try source("AppLock.swift"), from: "    private func closeIfAway() {", to: "\n    }\n")
        inOrder(timer, ["keepIfScreenLockGone(available: canLockNow())",
                        "guard backgroundedAt != nil, !locked, canLockNow() else { return }", "close()"])
    }

    // MARK: - The whole loop on the real core

    /// `FakeKeys` whose lock-off item IS the vault's platform keystore, so the vault really depends on the holder once the
    /// old item is deleted.
    final class VaultKeysFake: LockKeys {
        let platform: MemoryKeystore
        var bound: Data?
        init(_ platform: MemoryKeystore) { self.platform = platform }
        func plain() throws -> Data? { try platform.load() }
        func storePlain(_ key: Data) throws { try platform.provision(key: key) }
        func deletePlain() throws { try platform.destroy() }
        func isBound() -> Bool { bound != nil }
        func storeBound(_ key: Data) throws { bound = key }
        func deleteBound() throws { bound = nil }
        @MainActor func release(_ purpose: LockPurpose) async -> LockRelease { bound.map { .key($0) } ?? .broken }
        func canLock() -> Bool { true }
        @MainActor func confirm(_ purpose: LockPurpose) async -> LockConfirm { .passed }
    }

    private func assertNotHeld(_ block: () throws -> Void, file: StaticString = #filePath, line: UInt = #line) {
        do {
            try block()
            XCTFail("a locked vault opened", file: file, line: line)
        } catch let StoreError.Keystore(message) {
            XCTAssertTrue(message.contains(KeyHolder.notHeld), message, file: file, line: line)
        } catch {
            XCTFail("\(error)", file: file, line: line)
        }
    }

    @MainActor
    func testABoundVaultOpensOnlyWhileTheHolderHoldsItsKey() async throws {
        let path = tempPath()
        let platform = MemoryKeystore()
        let previous = VaultKeys.platform
        VaultKeys.platform = { $0 == path ? platform : previous($0) }
        let keys = VaultKeysFake(platform)
        let previousBound = VaultKeys.bound
        VaultKeys.bound = { $0 == path ? keys.isBound() : previousBound($0) }
        let store = LedgerStore(path: path)
        try store.kvSet(key: "probe/k", value: Data([4]))

        let lock = AppLock()
        let prefs = defaults()
        lock.defaults = prefs
        lock.holder = .shared
        lock.keys = { keys }
        lock.listenersDown = {}
        lock.listenersUp = {}
        lock.flushToken = {}
        lock.canLockNow = { true }
        lock.schedule = { [unowned self] seconds, run in self.scheduled.append((seconds, run)); return {} }
        lock.launch(keyBound: keys.isBound(), vaultExists: FileManager.default.fileExists(atPath: path), available: true)
        XCTAssertTrue(lock.locked, "an existing ledger with the lock on locks")
        await lock.unlock()
        XCTAssertFalse(lock.locked)
        XCTAssertNil(platform.key, "migrated: the old item is gone")
        XCTAssertTrue(VaultKeys.forOpen(path: path) is HeldKeystore)
        XCTAssertEqual(try store.kvGet(key: "probe/k"), Data([4]))
        XCTAssertFalse(VaultKeys.needsUser(path: path))

        lock.wentToBackground(Date(timeIntervalSince1970: 0))
        scheduled.last?.1()
        let before = try Data(contentsOf: URL(fileURLWithPath: path))
        XCTAssertTrue(VaultKeys.needsUser(path: path))
        assertNotHeld { _ = try store.kvGet(key: "probe/k") }
        assertNotHeld { try store.kvSet(key: "probe/k", value: Data([5])) }
        XCTAssertEqual(try Data(contentsOf: URL(fileURLWithPath: path)), before, "never written or re-keyed while locked")
        XCTAssertNil(platform.key, "and no new key was provisioned")

        lock.cameToFront(Date(timeIntervalSince1970: 1), available: true)
        await lock.unlock()
        XCTAssertEqual(try store.kvGet(key: "probe/k"), Data([4]))
    }

    /// The erase removes every copy while locked: the platform item, the bound item and marker and pending token, the
    /// held key, even when the platform's destroy throws.
    @MainActor
    func testTheEraseRemovesEveryCopyOfTheKey() throws {
        let path = tempPath()
        var erasedBound = 0
        VaultKeys.eraseBound = { if $0 == path { erasedBound += 1 } }
        final class Failing: SkiptiKeystore, @unchecked Sendable {
            func provision(key: Data) throws {}
            func load() throws -> Data? { nil }
            func destroy() throws { throw StoreError.Keystore("keychain busy") }
        }
        let previous = VaultKeys.platform
        VaultKeys.platform = { $0 == path ? Failing() : previous($0) }
        try KeyHolder.shared.put(key)
        XCTAssertThrowsError(try VaultKeys.forErase(path: path).destroy(), "the platform's failure is not swallowed")
        XCTAssertEqual(erasedBound, 1)
        XCTAssertFalse(KeyHolder.shared.isHeld)
        // The app's own eraser removes the marker and the pending token (and only for the app's vault).
        let eraser = try slice(try source("VaultKeys.swift"), from: "private static var boundEraser: (String) -> Void = { path in", to: "\n    }\n")
        inOrder(eraser, ["guard isApp(path) else { return }", "try? KeychainLockKeys.app().deleteBound()",
                         "BoundMarker().clear()", "PendingToken.Defaults().clear()"])
        XCTAssertFalse(VaultKeys.isApp(path), "a test's vault is never the app's")
        XCTAssertTrue(VaultKeys.isApp(AppearanceDefault.defaultVaultPath()))
    }

    // MARK: - The push paths with nobody present

    final class MemoryPending: PendingTokenStore {
        var token: String?
        func get() -> String? { token }
        func put(_ token: String) { self.token = token }
        func clear() { token = nil }
    }

    @MainActor
    func testThePushPathsWaitWhileTheKeyWaitsForThePerson() throws {
        let pending = MemoryPending()
        var delivered: [String] = []
        LockedPaths.newToken("tok-1", waits: true, pending: pending) { delivered.append($0) }
        XCTAssertEqual(delivered, [])
        XCTAssertEqual(pending.token, "tok-1")
        LockedPaths.newToken("tok-2", waits: true, pending: pending) { delivered.append($0) }
        XCTAssertEqual(pending.token, "tok-2", "the newest waits")
        // Negative: not waiting, it goes now and nothing is kept.
        let now = MemoryPending()
        LockedPaths.newToken("tok-3", waits: false, pending: now) { delivered.append($0) }
        XCTAssertEqual(delivered, ["tok-3"])
        XCTAssertNil(now.token)
        // At the unlock it is written, then forgotten; a delivery that throws keeps it.
        XCTAssertThrowsError(try PendingToken.flush(pending) { _ in throw StoreError.Keystore("offline") })
        XCTAssertEqual(pending.token, "tok-2")
        // D-269 fix wave (M7): a delivery that did not take it (Push not running yet) keeps it too.
        PendingToken.flush(pending) { _ in false }
        XCTAssertEqual(pending.token, "tok-2")
        PendingToken.flush(pending) { delivered.append($0); return true }
        XCTAssertEqual(delivered, ["tok-3", "tok-2"])
        XCTAssertNil(pending.token)
        var read = 0
        LockedPaths.approvedPush(waits: true) { read += 1 }
        XCTAssertEqual(read, 0)
        LockedPaths.approvedPush(waits: false) { read += 1 }
        XCTAssertEqual(read, 1)
        // The real store keeps it in the app's defaults (never the vault).
        let store = PendingToken.Defaults(defaults())
        store.put("tok-4")
        XCTAssertEqual(store.get(), "tok-4")
        store.clear()
        XCTAssertNil(store.get())

        let push = try source("Push.swift")
        let received = try slice(push, from: "    nonisolated func messaging(_ messaging: Messaging, didReceiveRegistrationToken fcmToken: String?) {", to: "\n    }\n")
        XCTAssertTrue(received.contains("LockedPaths.newToken(fcmToken, waits: VaultKeys.needsUser(path: AppearanceDefault.defaultVaultPath()),"))
        XCTAssertTrue(received.contains("pending: PendingToken.Defaults()) { self.tokenArrived($0) }"))
        XCTAssertFalse(received.contains("saveToken") || received.contains("tokenWhileWaiting"), "nothing reaches the vault from here")
        let present = try slice(push, from: "        _ center: UNUserNotificationCenter, willPresent notification: UNNotification", to: "\n    }\n")
        XCTAssertTrue(present.contains("LockedPaths.approvedPush(waits: VaultKeys.needsUser(path: AppearanceDefault.defaultVaultPath())) {\n                    Approval.shared.approvedPushArrived()"))
        XCTAssertEqual(count("approvedPushArrived()", in: present), 1)
        let lock = try source("AppLock.swift")
        XCTAssertTrue(lock.contains("PendingToken.flush(PendingToken.Defaults()) { Push.shared.tokenArrived($0) }"),
                      "the unlock writes the waiting token")
        let arrived = try slice(push, from: "    func tokenArrived(_ fcmToken: String?) -> Bool {", to: "\n    }\n")
        XCTAssertTrue(arrived.contains("guard self.running else { return false }"), "M7: a token Push did not take is said so")
    }

    @MainActor
    func testTheMirrorsAreSeededFromTheVault() {
        let path = tempPath()
        let mirror = LaunchMirror(defaults: defaults(), vaultPath: path)
        LaunchMirror.attach(mirror)
        defer { LaunchMirror.detach(mirror) }
        mirror.defaults.set(true, forKey: LaunchFlag.deleteOwed.rawValue)
        let vault: [String: Data] = [VaultRecovery.launchedFlag: Data([1]), Account.ownerKey: Data("uid".utf8),
                                     WelcomeGate.pendingKey: Data([0]), Account.signedInKey: Data("0".utf8)]
        LaunchMirror.seed(path: path) { vault[$0] }
        XCTAssertEqual(mirror.read(.launchedBefore), true)
        XCTAssertEqual(mirror.read(.hasAccount), true)
        XCTAssertEqual(mirror.read(.welcomePending), false)
        XCTAssertEqual(mirror.read(.signedIn), false)
        XCTAssertNil(mirror.read(.deleteOwed), "absent in the vault, absent in the mirror")
        // A read that fails leaves the mirror as it was.
        LaunchMirror.seed(path: path) { _ in throw StoreError.Keystore("locked") }
        XCTAssertEqual(mirror.read(.launchedBefore), true)
        XCTAssertEqual(mirror.read(.hasAccount), true)
        // Another vault's seed never touches it.
        LaunchMirror.seed(path: tempPath()) { _ in Data() }
        XCTAssertEqual(mirror.read(.launchedBefore), true)
    }

    /// Task 1's I12 gap, as behaviour: a vault write that fails AFTER a successful open (the vault file read-only) never
    /// writes the mirror.
    @MainActor
    func testAMirrorIsNotWrittenWhenTheVaultWriteFailsAfterTheOpen() throws {
        let path = tempPath()
        let platform = MemoryKeystore()
        let previous = VaultKeys.platform
        VaultKeys.platform = { $0 == path ? platform : previous($0) }
        let store = LedgerStore(path: path)
        try store.kvSet(key: "probe/open", value: Data([1]))
        let mirror = LaunchMirror(defaults: defaults(), vaultPath: path)
        LaunchMirror.attach(mirror)
        defer { LaunchMirror.detach(mirror) }
        let dir = URL(fileURLWithPath: path).deletingLastPathComponent()
        let files = try FileManager.default.contentsOfDirectory(atPath: dir.path)
        for file in files {
            try FileManager.default.setAttributes([.posixPermissions: 0o444], ofItemAtPath: dir.appendingPathComponent(file).path)
        }
        try FileManager.default.setAttributes([.posixPermissions: 0o555], ofItemAtPath: dir.path)
        XCTAssertNoThrow(try store.kvGet(key: "probe/open"), "the vault still opens and reads")
        XCTAssertThrowsError(try store.kvSet(key: VaultRecovery.launchedFlag, value: Data([1])), "the write fails")
        XCTAssertThrowsError(try store.setKvFlag(key: WelcomeGate.pendingKey), "the flag write fails")
        XCTAssertNil(mirror.read(.launchedBefore), "no mirror for a write that failed")
        XCTAssertNil(mirror.read(.welcomePending))
    }

    // MARK: - The phone's half, by its source (the Keychain and the prompt run only on a device)

    @MainActor
    func testTheBoundItemIsMadeAndReleasedAsDecided() throws {
        let lock = try source("KeyLock.swift")
        let item = try slice(lock, from: "final class KeychainBoundItem: BoundItem {", to: "\n}\n")
        for needle in ["SecAccessControlCreateWithFlags(\n            nil, kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly, .userPresence, &error\n        )",
                       "attributes[kSecAttrAccessControl as String] = access",
                       "request[kSecUseAuthenticationContext as String] = context",
                       "quiet.interactionNotAllowed = true", "request[kSecReturnAttributes as String] = true",
                       "static let account = \"database-key-bound\""] {
            XCTAssertTrue(item.contains(needle), "KeychainBoundItem: \(needle)")
        }
        XCTAssertFalse(item.contains("kSecAttrSynchronizable"), "never synced")
        let release = try slice(lock, from: "    @MainActor func release(_ purpose: LockPurpose) async -> LockRelease {\n        let present", to: "\n    }\n")
        inOrder(release, [" = item.presence()", "if present == errSecItemNotFound { return .invalidated }", "await authenticator.authenticate(reason: AppLockCopy.promptReason(purpose))",
                          "defer { context.invalidate() }", "item.copy(using: context)"])
        let prompt = try slice(lock, from: "final class DeviceOwnerAuthenticator: LockAuthenticator {", to: "\n}\n")
        XCTAssertTrue(prompt.contains("let context = LAContext()"), "a fresh context every time")
        XCTAssertTrue(prompt.contains("context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: reason)"))
        // The one prompt in the app: the old key-less evaluation in AppLock is gone (CodeQL #16's iOS twin).
        var prompts: [String: Int] = [:]
        for (name, text) in try appSources() {
            let n = count(".evaluatePolicy(", in: text)
            if n > 0 { prompts[name] = n }
        }
        XCTAssertEqual(prompts, ["KeyLock.swift": 1], "the only authentication releases the key")
        XCTAssertTrue(lock.contains("func isBound() -> Bool { marker.isSet || item.presence() != errSecItemNotFound }"))
        // M9: only "absent" is kept for the process, and adding the item forgets it first.
        inOrder(item, ["    func add(_ key: Data) -> OSStatus {\n        Self.forgetAbsence()", "SecItemAdd("])
        inOrder(item, ["    func presence() -> OSStatus {\n        if Self.absenceKnown { return errSecItemNotFound }",
                       "if status == errSecItemNotFound { Self.absence.withLock { Self.knownAbsent = true } }"])
        XCTAssertEqual(count("Self.knownAbsent = true", in: item), 1, "nothing else marks it absent")
        // C1/I1: the key-less authentication is the same one prompt, its context invalidated at once, nothing read.
        let confirm = try slice(lock, from: "    @MainActor func confirm(_ purpose: LockPurpose) async -> LockConfirm {", to: "\n    }\n")
        inOrder(confirm, ["await authenticator.authenticate(reason: AppLockCopy.promptReason(purpose))",
                          "case .passed(let context):", "context.invalidate()", "return .passed"])
        XCTAssertFalse(confirm.contains("item.copy"), "it releases nothing")
        let store = try slice(lock, from: "    func storeBound(_ key: Data) throws {", to: "\n    }\n")
        inOrder(store, ["marker.set()", "let status = item.add(key)"])
        let delete = try slice(lock, from: "    func deleteBound() throws {", to: "\n    }\n")
        inOrder(delete, ["let status = item.delete()", "marker.clear()"])
        let vaultKeys = try source("VaultKeys.swift")
        XCTAssertTrue(vaultKeys.contains("bound(path) ? HeldKeystore(holder: .shared) : platform(path)"))
        XCTAssertTrue(vaultKeys.contains("isApp(path) && KeychainLockKeys.app().isBound()"))
    }

    // MARK: - Decision 395's words, on both phones

    @MainActor
    func testTurningOnSaysWhatItCanCostOnBothPhones() throws {
        XCTAssertEqual(AppLockCopy.confirmOnTitle, "Turn on app lock?")
        XCTAssertEqual(AppLockCopy.confirmOnBody,
                       "If this phone's passcode is ever removed, SKIPTI's ledger can no longer be opened on this phone, so keep a copy with an export or with sync.")
        XCTAssertEqual(AppLockCopy.confirmOn, "Turn on")
        XCTAssertEqual(AppLockCopy.keepOff, "Keep it off")
        for line in [AppLockCopy.confirmOnBody, AppLockCopy.keyGone, AppLockCopy.keyInvalidated, AppLockCopy.keyUnreadable,
                     AppLockCopy.notProtected, AppLockCopy.notTurnedOn, AppLockCopy.notTurnedOff, AppLockCopy.promptOn,
                     AppLockCopy.promptOff] {
            XCTAssertFalse(line.contains("\u{2014}") || line.contains("\u{2013}"), "no dash: \(line)")
            XCTAssertFalse(line.lowercased().contains(" we ") || line.hasPrefix("We "), "no we: \(line)")
        }
        XCTAssertTrue(AppLockCopy.keyGone.contains("passcode was removed"), "the recovery screen names the cause")
        // The page: a timeout from Off asks first, then turns the lock on through the key step; Off asks, then turns it
        // off through the key step; a timeout to a timeout writes at once.
        for timeout in LockTimeout.allCases where timeout != .off {
            XCTAssertEqual(AppLockPick.of(timeout, chosen: .off), .askOn, timeout.rawValue)
        }
        let page = try slice(try source("AppLock.swift"), from: "struct AppLockPage: View {", to: "\n}\n")
        inOrder(page, [".alert(AppLockCopy.confirmOnTitle, isPresented: Binding(", "Button(AppLockCopy.confirmOn) {",
                       "let outcome = await AppLock.shared.turnOn(choice)", "Button(AppLockCopy.keepOff, role: .cancel) {}",
                       "Text(verbatim: AppLockCopy.confirmOnBody)"])
        XCTAssertTrue(page.contains("let outcome = await AppLock.shared.turnOff()"))
        XCTAssertFalse(page.contains("stored = choice") || page.contains("stored = LockTimeout.off"),
                       "the page never writes the setting past the key steps")
        // Android's twin table carries the same words, its own platform word for the passcode (wired in the fix wave).
        let kotlin = try String(contentsOf: repo().appendingPathComponent("android/app/src/main/java/com/vardrlabs/skipti/AppLock.kt"),
                                encoding: .utf8)
        func android(_ name: String) throws -> String {
            let decl = try slice(kotlin, from: "const val \(name) =", to: "\"\n")
            return decl.components(separatedBy: "\"").dropFirst().joined(separator: "\"")
        }
        let platform = { (text: String) in text.replacingOccurrences(of: "passcode", with: "screen lock") }
        XCTAssertEqual(try android("CONFIRM_ON_TITLE"), AppLockCopy.confirmOnTitle)
        XCTAssertEqual(try android("CONFIRM_ON_BODY"), platform(AppLockCopy.confirmOnBody))
        XCTAssertEqual(try android("CONFIRM_ON"), AppLockCopy.confirmOn)
        XCTAssertEqual(try android("KEEP_OFF"), AppLockCopy.keepOff)
        XCTAssertEqual(try android("KEY_GONE"), platform(AppLockCopy.keyGone))
        XCTAssertEqual(try android("PROMPT_ON"), AppLockCopy.promptOn)
        XCTAssertEqual(try android("PROMPT_OFF"), AppLockCopy.promptOff)
        XCTAssertEqual(try android("KEY_UNREADABLE"), AppLockCopy.keyUnreadable)
        XCTAssertEqual(try android("NOT_PROTECTED"), AppLockCopy.notProtected)
        XCTAssertEqual(try android("NOT_TURNED_ON"), AppLockCopy.notTurnedOn)
        XCTAssertEqual(try android("NOT_TURNED_OFF"), AppLockCopy.notTurnedOff)
        // D-269 fix wave (decision 398): the notice's own words, the platform word swapped.
        XCTAssertEqual(try android("NOTICE_LEAD"), platform(AppLockCopy.noticeLead))
        XCTAssertEqual(try android("UNLOCK_BIND"), platform(AppLockCopy.unlockBind))
        XCTAssertEqual(AppLockCopy.notice, AppLockCopy.noticeLead + " " + AppLockCopy.confirmOnBody)
        for line in [AppLockCopy.noticeLead, AppLockCopy.notice, AppLockCopy.unlockBind, VaultRecoveryCopy.explainKeyGone] {
            XCTAssertFalse(line.contains("\u{2014}") || line.contains("\u{2013}"), "no dash: \(line)")
            XCTAssertFalse(line.lowercased().contains(" we ") || line.hasPrefix("We "), "no we: \(line)")
        }
        XCTAssertEqual(VaultRecoveryCopy.explainText(for: AppLockCopy.keyGone), VaultRecoveryCopy.explainKeyGone)
        XCTAssertEqual(VaultRecoveryCopy.explainText(for: "anything else"), VaultRecoveryCopy.explain)
        XCTAssertFalse(VaultRecoveryCopy.explainKeyGone.contains("try again first"))
        let recovery = try source("VaultRecoveryView.swift")
        XCTAssertTrue(recovery.contains("GreedyText(VaultRecoveryCopy.explainText(for: reason), font: paragraph"))
        // The failure lines as Android maps them.
        XCTAssertEqual(AppLockCopy.failed(.keyInvalidated), AppLockCopy.keyInvalidated)
        XCTAssertEqual(AppLockCopy.failed(.keyUnreadable), AppLockCopy.keyUnreadable)
        XCTAssertEqual(AppLockCopy.failed(.noKey), AppLockCopy.notProtected)
        XCTAssertNil(AppLockCopy.pageFailed(.refused, turningOn: true), "a cancel says nothing")
        XCTAssertEqual(AppLockCopy.pageFailed(.failed(.notProtected), turningOn: true), AppLockCopy.notTurnedOn)
        XCTAssertEqual(AppLockCopy.pageFailed(.failed(.keyUnreadable), turningOn: false), AppLockCopy.notTurnedOff)
        XCTAssertEqual(AppLockCopy.pageFailed(.failed(.keyInvalidated), turningOn: false), AppLockCopy.keyInvalidated)
    }

    // MARK: - Helpers

    private func repo() -> URL {
        URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
    }

    private func source(_ file: String) throws -> String {
        try String(contentsOf: repo().appendingPathComponent("ios/Skipti/App/\(file)"), encoding: .utf8)
    }

    private func appSources() throws -> [(name: String, text: String)] {
        let app = repo().appendingPathComponent("ios/Skipti/App")
        let names = try FileManager.default.contentsOfDirectory(atPath: app.path).filter { $0.hasSuffix(".swift") }.sorted()
        return try names.map { ($0, try String(contentsOf: app.appendingPathComponent($0), encoding: .utf8)) }
    }

    private func slice(_ text: String, from: String, to: String) throws -> String {
        let after = try XCTUnwrap(text.components(separatedBy: from).dropFirst().first, "anchor \(from)")
        return try XCTUnwrap(after.components(separatedBy: to).first, "anchor \(to)")
    }

    private func count(_ needle: String, in text: String) -> Int { text.components(separatedBy: needle).count - 1 }

    private func inOrder(_ text: String, _ needles: [String], file: StaticString = #filePath, line: UInt = #line) {
        var from = text.startIndex
        for needle in needles {
            guard let at = text.range(of: needle, range: from..<text.endIndex) else {
                XCTFail("not found in order: \(needle)", file: file, line: line)
                return
            }
            from = at.upperBound
        }
    }
}
