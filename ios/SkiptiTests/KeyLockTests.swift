import XCTest
@testable import Skipti

/// D-269 Task 1 (decisions 384 to 386): the ground for the key-bound lock, with no behaviour change yet. The one
/// keystore seam every vault open and erase goes through (`VaultKeys`), the in-memory key holder that fails closed
/// (`KeyHolder`, `HeldKeystore`), and the launch flags' booleans-only mirrors (`LaunchMirror`). Android's twin is
/// KeyLockTest.kt.
final class KeyLockTests: XCTestCase {
    private var dirs: [URL] = []
    private var suites: [String] = []
    private var savedPlatform: ((String) -> SkiptiKeystore)?

    override func setUp() {
        super.setUp()
        savedPlatform = VaultKeys.platform
    }

    override func tearDown() {
        if let savedPlatform { VaultKeys.platform = savedPlatform }
        for dir in dirs { try? FileManager.default.removeItem(at: dir) }
        for suite in suites { UserDefaults().removePersistentDomain(forName: suite) }
        super.tearDown()
    }

    private func tempPath() -> String {
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("keylock-\(UUID().uuidString)", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        dirs.append(dir)
        return dir.appendingPathComponent("vault.db").path
    }

    /// The platform keystore contract in memory, counting what the vault asked of it.
    final class CountingKeystore: SkiptiKeystore, @unchecked Sendable {
        var key: Data?
        var loads = 0
        var provisions = 0
        var destroyed = false
        func provision(key: Data) throws { provisions += 1; self.key = key }
        func load() throws -> Data? { loads += 1; return key }
        func destroy() throws { destroyed = true; key = nil }
    }

    /// Puts `keystore` behind every open of the vault at `path` only; every other vault (the test host app's own)
    /// keeps the provider it had (routes stack: the latest for a path wins; tearDown puts the app's provider back).
    private func route(_ path: String, to keystore: SkiptiKeystore) {
        let previous = VaultKeys.platform
        VaultKeys.platform = { $0 == path ? keystore : previous($0) }
    }

    private func appSources() throws -> [(name: String, text: String)] {
        let app = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("Skipti/App")
        let names = try FileManager.default.contentsOfDirectory(atPath: app.path).filter { $0.hasSuffix(".swift") }.sorted()
        return try names.map { ($0, try String(contentsOf: app.appendingPathComponent($0), encoding: .utf8)) }
    }

    private func count(_ needle: String, in text: String) -> Int { text.components(separatedBy: needle).count - 1 }

    // MARK: - The seam

    /// No app file makes its own Keychain keystore or opens the vault past the gate: every open asks
    /// `VaultGate.open(path:)` (which asks `VaultKeys.forOpen`), every erase `VaultKeys.forErase`. A new direct open
    /// fails here; a new open through the seam changes the pinned count on purpose.
    func testEveryVaultOpenGoesThroughTheOneSeam() throws {
        var keychain: [String: Int] = [:]
        var rawOpens: [String: Int] = [:]
        var ownKeystore: [String] = []
        var opens = 0
        var erases = 0
        // D-269 Task 2 (Task 1's review): every two-argument `VaultGate.open(` call, on one line or across several
        // (`.dotMatchesLineSeparators`, whitespace and newlines between the parts), names the keystore it passes. Only
        // VaultSmoke's wrong-key negative may pass one, and only its `FixedKeyKeystore`.
        let passesKeystore = try NSRegularExpression(
            pattern: #"VaultGate\.open\(\s*path:[^;{}]*?,\s*keystore:\s*([A-Za-z_][A-Za-z0-9_.]*)"#,
            options: [.dotMatchesLineSeparators])
        for (name, text) in try appSources() {
            let made = count("KeychainKeystore()", in: text)
            if made > 0 { keychain[name] = made }
            let raw = count("SkiptiVault.open(", in: text)
            if raw > 0 { rawOpens[name] = raw }
            if name != "VaultGate.swift" {
                for match in passesKeystore.matches(in: text, range: NSRange(text.startIndex..., in: text)) {
                    let keystore = (text as NSString).substring(with: match.range(at: 1))
                    ownKeystore.append("\(name): \(keystore)")
                }
            }
            if name != "VaultGate.swift" { opens += count("VaultGate.open(path: ", in: text) }
            erases += count("VaultKeys.forErase(path: ", in: text)
        }
        XCTAssertEqual(keychain, ["VaultKeys.swift": 1], "the Keychain keystore is made in VaultKeys alone")
        XCTAssertEqual(rawOpens, ["VaultGate.swift": 1], "the vault opens only inside VaultGate")
        XCTAssertEqual(ownKeystore, ["VaultSmoke.swift: FixedKeyKeystore"],
                       "no app call passes its own keystore to the gate but the smoke's wrong-key negative")
        XCTAssertEqual(opens, 44, "the app's vault opens (D-269 moved 44 onto the seam); a new one is counted on purpose")
        XCTAssertEqual(erases, 2, "the deliberate erase and the recovery erase")
        let gate = try XCTUnwrap(try appSources().first { $0.name == "VaultGate.swift" }?.text)
        XCTAssertTrue(gate.contains("try open(path: path, keystore: VaultKeys.forOpen(path: path))"))
    }

    /// A fake behind the seam answers every open path: LedgerStore's kv and expense reads and writes, the groups, the
    /// erase. The fake provisions the vault's key, so a second, empty fake cannot open it (the seam's keystore is the
    /// one that was used, never the Keychain).
    func testAFakeKeystoreReachesEveryOpenPath() throws {
        let path = tempPath()
        let fake = CountingKeystore()
        route(path, to: fake)
        let store = LedgerStore(path: path)

        try store.kvSet(key: "probe/a", value: Data([7]))
        XCTAssertEqual(fake.provisions, 1, "the first open provisions through the fake")
        XCTAssertEqual(try store.kvGet(key: "probe/a"), Data([7]))
        try store.setKvFlag(key: "probe/flag")
        XCTAssertTrue(try store.kvFlag(key: "probe/flag"))
        XCTAssertEqual(try store.loadExpenses(), [])
        _ = try store.ensureSelf()
        XCTAssertGreaterThanOrEqual(fake.loads, 6, "every open loaded its key from the fake")
        XCTAssertEqual(fake.provisions, 1, "and only the first provisioned")

        // The seam's keystore is the one in use: an empty one cannot open the vault the fake keyed.
        route(path, to: CountingKeystore())
        XCTAssertThrowsError(try store.kvGet(key: "probe/a")) { error in
            XCTAssertEqual(error as? StoreError, .WrongKey)
        }

        // The erase destroys through the seam too.
        route(path, to: fake)
        try LedgerErase.erase(vaultPath: path, keystore: VaultKeys.forErase(path: path))
        XCTAssertTrue(fake.destroyed)
        XCTAssertFalse(FileManager.default.fileExists(atPath: path))
    }

    /// Another vault's opens keep the provider they had: a test routes only its own path.
    func testRoutingOneVaultLeavesEveryOtherOnItsProvider() throws {
        let mine = tempPath()
        let other = tempPath()
        let fake = CountingKeystore()
        let otherFake = CountingKeystore()
        VaultKeys.platform = { $0 == other ? otherFake : CountingKeystore() }
        route(mine, to: fake)
        try LedgerStore(path: other).kvSet(key: "probe/b", value: Data([1]))
        XCTAssertEqual(otherFake.provisions, 1)
        XCTAssertEqual(fake.provisions, 0, "the other vault never reached my fake")
    }

    // MARK: - The key holder

    private let sampleKey = Data((0..<32).map { UInt8($0 &* 7 &+ 3) })

    func testTheHolderHoldsReadsAndZeroes() throws {
        let holder = KeyHolder()
        XCTAssertFalse(holder.isHeld)
        try holder.put(sampleKey)
        XCTAssertTrue(holder.isHeld)
        XCTAssertEqual(try holder.read(), sampleKey)
        XCTAssertEqual(try holder.read(), sampleKey, "a read never consumes the key: every open of one unlock reads it")
        XCTAssertEqual(holder.storageSnapshot(), [UInt8](sampleKey))

        holder.zero()
        XCTAssertFalse(holder.isHeld)
        XCTAssertEqual(holder.storageSnapshot(), [UInt8](repeating: 0, count: 32), "zero overwrote the bytes in place")
        // Idempotent.
        holder.zero()
        XCTAssertFalse(holder.isHeld)
        XCTAssertEqual(holder.storageSnapshot(), [UInt8](repeating: 0, count: 32))
        // A new unlock fills it again.
        try holder.put(sampleKey)
        XCTAssertEqual(try holder.read(), sampleKey)
    }

    /// Fails closed: an empty or zeroed holder throws, never an empty key, never nil.
    func testAnEmptyOrZeroedHolderFailsClosed() throws {
        let holder = KeyHolder()
        XCTAssertThrowsError(try holder.read()) { error in
            XCTAssertEqual(error as? StoreError, .Keystore(KeyHolder.notHeld))
        }
        try holder.put(sampleKey)
        holder.zero()
        XCTAssertThrowsError(try holder.read()) { error in
            XCTAssertEqual(error as? StoreError, .Keystore(KeyHolder.notHeld))
        }
        // A key of the wrong length is refused and leaves the holder as it was.
        XCTAssertThrowsError(try holder.put(Data(repeating: 1, count: 31)))
        XCTAssertThrowsError(try holder.put(Data()))
        XCTAssertFalse(holder.isHeld)
        try holder.put(sampleKey)
        XCTAssertThrowsError(try holder.put(Data(repeating: 1, count: 33)))
        XCTAssertEqual(try holder.read(), sampleKey, "a refused put keeps the held key")
    }

    func testTheWipeOverwritesTheBufferItself() {
        var buffer: [UInt8] = [9, 8, 7, 6, 5]
        KeyHolder.wipe(&buffer)
        XCTAssertEqual(buffer, [0, 0, 0, 0, 0])
        var empty: [UInt8] = []
        KeyHolder.wipe(&empty)
        XCTAssertEqual(empty, [])
    }

    /// The held keystore never provisions (keys are made in core, kept by the platform), and its destroy zeroes.
    func testTheHeldKeystoreNeverProvisionsAndDestroyZeroes() throws {
        let holder = KeyHolder()
        let held = HeldKeystore(holder: holder)
        XCTAssertThrowsError(try held.provision(key: sampleKey)) { error in
            XCTAssertEqual(error as? StoreError, .Keystore(HeldKeystore.refusesProvision))
        }
        XCTAssertFalse(holder.isHeld, "a refused provision holds nothing")
        XCTAssertThrowsError(try held.load(), "an empty holder loads nothing: an error, never nil")
        try holder.put(sampleKey)
        XCTAssertEqual(try held.load(), sampleKey)
        try held.destroy()
        XCTAssertFalse(holder.isHeld)
        XCTAssertEqual(holder.storageSnapshot(), [UInt8](repeating: 0, count: 32))
    }

    /// The whole loop: a vault keyed by the platform opens from the holder while it holds the key; once zeroed, every
    /// open (the gate, and a LedgerStore read and write) throws, the vault file is untouched (never re-keyed), and a
    /// read never comes back empty.
    func testAZeroedHolderMakesEveryOpenFailClosed() throws {
        let path = tempPath()
        let platform = CountingKeystore()
        route(path, to: platform)
        let store = LedgerStore(path: path)
        try store.kvSet(key: "probe/c", value: Data([5]))
        let key = try XCTUnwrap(platform.key)

        let holder = KeyHolder()
        try holder.put(key)
        route(path, to: HeldKeystore(holder: holder))
        XCTAssertEqual(try store.kvGet(key: "probe/c"), Data([5]), "the held key opens the vault")

        holder.zero()
        let before = try Data(contentsOf: URL(fileURLWithPath: path))
        XCTAssertThrowsError(try VaultGate.open(path: path)) { error in
            // Core names the source of a keystore error ("keystore: ..."); the holder's reason is carried through.
            guard case .Keystore(let message) = error as? StoreError else { return XCTFail("\(error)") }
            XCTAssertTrue(message.contains(KeyHolder.notHeld), message)
        }
        XCTAssertThrowsError(try store.kvGet(key: "probe/c"), "a read throws, never nil")
        XCTAssertThrowsError(try store.loadExpenses(), "never an empty ledger")
        XCTAssertThrowsError(try store.kvSet(key: "probe/c", value: Data([6])))
        XCTAssertEqual(try Data(contentsOf: URL(fileURLWithPath: path)), before, "nothing was written or re-keyed")

        // The platform keystore still opens it: nothing was lost.
        route(path, to: platform)
        XCTAssertEqual(try store.kvGet(key: "probe/c"), Data([5]))
    }

    // MARK: - The launch flags' mirrors

    private func mirror(for path: String) -> LaunchMirror {
        let suite = "keylock-\(UUID().uuidString)"
        suites.append(suite)
        let mirror = LaunchMirror(defaults: UserDefaults(suiteName: suite)!, vaultPath: path)
        LaunchMirror.attach(mirror)
        addTeardownBlock { LaunchMirror.detach(mirror) }
        return mirror
    }

    /// The flags mirrored are exactly the vault reads the launch makes before the lock decides (`loadGate`).
    func testTheMirroredFlagsAreTheLaunchsReadsBeforeTheLock() throws {
        let shell = try XCTUnwrap(try appSources().first { $0.name == "SkiptiApp.swift" }?.text)
        let gate = try XCTUnwrap(shell.components(separatedBy: "private func loadGate(retry: Bool = false) {").last?
            // D-269 Task 3, amended on purpose: the lock now decides in `loadGate` before the vault opens; these reads
            // follow in `openVault`, once the lock is open (the mirrors are seeded there).
            .components(separatedBy: "LaunchFirebase.run(").first)
        for read in ["VaultRecovery.launch(store)", "Account.ownerRead(store)", "Account.signedInMark(store)",
                     "Push.deleteOwed(store)", "WelcomeGate.pending(store)"] {
            XCTAssertTrue(gate.contains(read), read)
        }
        XCTAssertEqual(Set(LaunchFlag.allCases.map(\.vaultKey)), [
            "onboarding/complete", "account/firebase-uid", "account/signed-in", "welcome/pending", "push/delete-owed",
        ])
    }

    func testTheLaunchedAndWelcomeMirrorsFollowTheVault() throws {
        let path = tempPath()
        route(path, to: CountingKeystore())
        let store = LedgerStore(path: path)
        let mirror = mirror(for: path)
        XCTAssertNil(mirror.read(.launchedBefore))
        XCTAssertNil(mirror.read(.welcomePending))

        XCTAssertEqual(VaultRecovery.launch(store), .opened(launchedBefore: false))
        XCTAssertEqual(mirror.read(.launchedBefore), true, "the first launch's mark")
        XCTAssertEqual(mirror.read(.welcomePending), true, "the first launch marks the welcome")
        XCTAssertEqual(VaultRecovery.launch(store), .opened(launchedBefore: true))
        XCTAssertEqual(mirror.read(.launchedBefore), true)

        try WelcomeGate.clear(store)
        XCTAssertEqual(mirror.read(.welcomePending), false, "closing first run clears it")
        try WelcomeGate.mark(store)
        XCTAssertEqual(mirror.read(.welcomePending), true)
    }

    func testTheAccountAndSignedInMirrorsFollowTheVaultThroughSignOut() throws {
        let path = tempPath()
        route(path, to: CountingKeystore())
        let store = LedgerStore(path: path)
        let mirror = mirror(for: path)

        try store.kvSet(key: Account.ownerKey, value: Data("uid-tim".utf8))
        XCTAssertEqual(mirror.read(.hasAccount), true)
        Account.setSignedInMark(store, true)
        XCTAssertEqual(mirror.read(.signedIn), true)

        // A sign-out writes "0": the mirror says signed out, and the owner stays (D-168), so does its mirror.
        Account.setSignedInMark(store, false)
        XCTAssertEqual(mirror.read(.signedIn), false)
        XCTAssertEqual(mirror.read(.hasAccount), true)
        XCTAssertEqual(Account.signedInMark(store), false)

        // Absent stays absent: an empty mark is "never written".
        try store.kvSet(key: Account.signedInKey, value: Data())
        XCTAssertNil(mirror.read(.signedIn))
        XCTAssertNil(Account.signedInMark(store))
        try store.kvSet(key: Account.ownerKey, value: Data())
        XCTAssertEqual(mirror.read(.hasAccount), false)
    }

    func testTheDeleteOwedMirrorFollowsTheVault() throws {
        let path = tempPath()
        route(path, to: CountingKeystore())
        let store = LedgerStore(path: path)
        let mirror = mirror(for: path)
        try store.kvSet(key: Push.deleteOwedKey, value: Data("1".utf8))
        XCTAssertEqual(mirror.read(.deleteOwed), true)
        XCTAssertEqual(Push.deleteOwed(store), true)
        try store.kvSet(key: Push.deleteOwedKey, value: Data())
        XCTAssertEqual(mirror.read(.deleteOwed), false)
        XCTAssertEqual(Push.deleteOwed(store), false)
    }

    /// The erase forgets every mirror (absent, as on a new install), and the mirror holds booleans only.
    func testTheEraseForgetsEveryMirrorAndTheMirrorHoldsBooleansOnly() throws {
        let path = tempPath()
        let keystore = CountingKeystore()
        route(path, to: keystore)
        let store = LedgerStore(path: path)
        let mirror = mirror(for: path)
        _ = VaultRecovery.launch(store)
        try store.kvSet(key: Account.ownerKey, value: Data("uid-tim".utf8))
        Account.setSignedInMark(store, true)
        try store.kvSet(key: Push.deleteOwedKey, value: Data("1".utf8))
        let written = mirror.defaults.dictionaryRepresentation().filter { $0.key.hasPrefix("launch-mirror/") }
        XCTAssertEqual(Set(written.keys), Set(LaunchFlag.allCases.map(\.rawValue)))
        for (name, value) in written {
            XCTAssertTrue(value is Bool, "\(name) is a boolean")
            XCTAssertFalse("\(value)".contains("uid"), "no vault value leaves the vault")
        }

        try LedgerErase.erase(vaultPath: path, keystore: VaultKeys.forErase(path: path))
        for flag in LaunchFlag.allCases { XCTAssertNil(mirror.read(flag), "\(flag) forgotten with the vault") }
    }

    /// Negatives: a vault write that failed never moves the mirror, and another vault's writes never touch it.
    func testAFailedWriteOrAnotherVaultNeverMovesTheMirror() throws {
        let path = tempPath()
        route(path, to: CountingKeystore())
        let store = LedgerStore(path: path)
        let mirror = mirror(for: path)
        Account.setSignedInMark(store, true)

        route(path, to: HeldKeystore(holder: KeyHolder()))
        XCTAssertThrowsError(try store.kvSet(key: Account.signedInKey, value: Data("0".utf8)))
        XCTAssertEqual(mirror.read(.signedIn), true, "the vault still says signed in, so does the mirror")

        let other = tempPath()
        route(other, to: CountingKeystore())
        try LedgerStore(path: other).kvSet(key: Account.signedInKey, value: Data("0".utf8))
        try LedgerStore(path: other).kvSet(key: Account.ownerKey, value: Data("uid-ada".utf8))
        XCTAssertEqual(mirror.read(.signedIn), true)
        XCTAssertNil(mirror.read(.hasAccount))
    }

    /// No app file writes a mirrored key past `LedgerStore.kvSet` / `setKvFlag` (where the mirror follows): each key's
    /// literal is written once (its constant), and no direct `vault.kvSet` names one.
    func testEveryMirroredKeyIsWrittenOnlyWhereTheMirrorFollows() throws {
        let sources = try appSources()
        for flag in LaunchFlag.allCases {
            let literal = "\"\(flag.vaultKey)\""
            let code = sources.flatMap { $0.text.components(separatedBy: "\n") }
                .filter { !$0.trimmingCharacters(in: .whitespaces).hasPrefix("//") }
            let total = code.reduce(0) { $0 + count(literal, in: $1) }
            XCTAssertEqual(total, 1, "\(flag.vaultKey) appears once in code, as its constant")
        }
        let names = ["launchedFlag", "ownerKey", "signedInKey", "WelcomeGate.pendingKey", "deleteOwedKey"]
        for (name, text) in sources {
            for line in text.components(separatedBy: "\n") where line.contains("vault.kvSet(") {
                for key in names { XCTAssertFalse(line.contains(key), "\(name): \(line)") }
            }
        }
        let shell = try XCTUnwrap(sources.first { $0.name == "SkiptiApp.swift" }?.text)
        XCTAssertTrue(shell.contains(
            "try vault.kvSet(key: key, value: Data([1]))\n        // D-269 (decision 385): a launch flag's mirror follows the vault, only once the write succeeded.\n        LaunchMirror.follow(path: vaultPath, key: key, value: Data([1]))"))
        XCTAssertTrue(shell.contains(
            "try vault.kvSet(key: key, value: value)\n        // D-269 (decision 385): a launch flag's mirror follows the vault, only once the write succeeded.\n        LaunchMirror.follow(path: vaultPath, key: key, value: value)"))
    }
}
