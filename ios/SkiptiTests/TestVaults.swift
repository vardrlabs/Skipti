import XCTest
@testable import Skipti

/// D-271: the ONE place a test makes a temporary vault (or any scratch folder) on disk.
///
/// Before D-271 about 50 tests made `temporaryDirectory/<tag>-<UUID>` folders with a vault inside and most never
/// removed them: 28,081 of them (1.4 GB) sat in the gate simulator's app `tmp/` after nine days. A test now asks
/// `TestVaults.directory(_:for:)`: the folder is made under one root (`tmp/skipti-test-vaults`) and its removal is
/// registered with `addTeardownBlock`, so it goes when the test ends, passed or failed. The vault file and its
/// SQLCipher side files (`-wal`, `-shm`, `-journal`) live inside the folder, so one removal takes them all.
/// (The Keychain item `KeychainKeystore` uses is one shared item, not one per path, so there is none per vault to remove.)
///
/// The guards: `TestVaultsObserver` (the bundle's principal class, `NSPrincipalClass` in Info.plist) looks at the root
/// after every test and removes and records anything left; `ZLeakGuardTests` (last by name) fails the run naming each
/// leaking test; `TestVaultsSourceGuardTests` fails a test file that makes a folder in `temporaryDirectory` itself.
/// Limits: a crashed or killed test process cannot clean up (the next run removes the stale root and logs how many
/// folders it found), and a leak by app code that writes outside the root is not seen here.
enum TestVaults {
    static let root: URL = FileManager.default.temporaryDirectory.appendingPathComponent("skipti-test-vaults", isDirectory: true)

    /// A fresh folder `<tag>-<UUID>` under the root, removed when `test` ends.
    @discardableResult
    static func directory(_ tag: String, for test: XCTestCase) -> URL {
        let dir = root.appendingPathComponent("\(tag)-\(UUID().uuidString)", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        test.addTeardownBlock { try? FileManager.default.removeItem(at: dir) }
        return dir
    }

    /// A path for a vault file inside a fresh folder.
    static func path(_ tag: String, file: String = "vault.db", for test: XCTestCase) -> String {
        directory(tag, for: test).appendingPathComponent(file).path
    }

    /// What is in the root now (folder names).
    static func leftovers() -> [String] {
        ((try? FileManager.default.contentsOfDirectory(atPath: root.path)) ?? []).sorted()
    }

    private static let lock = NSLock()
    private static var leaked: [String] = []
    private static var stale = 0

    static func record(leak: String) { lock.withLock { leaked.append(leak) } }
    static var recordedLeaks: [String] { lock.withLock { leaked } }
    static var staleAtStart: Int { lock.withLock { stale } }
    static func setStale(_ n: Int) { lock.withLock { stale = n } }
}

/// The principal class of the test bundle: it watches the root after every test.
@objc(TestVaultsObserver)
final class TestVaultsObserver: NSObject, XCTestObservation {
    override init() {
        super.init()
        XCTestObservationCenter.shared.addTestObserver(self)
    }

    func testBundleWillStart(_ testBundle: Bundle) {
        let found = TestVaults.leftovers().count
        TestVaults.setStale(found)
        if found > 0 {
            print("TestVaults: removed \(found) folder(s) left by an earlier, interrupted run")
            try? FileManager.default.removeItem(at: TestVaults.root)
        }
    }

    func testCaseDidFinish(_ testCase: XCTestCase) {
        let left = TestVaults.leftovers()
        guard !left.isEmpty else { return }
        TestVaults.record(leak: "\(testCase.name) left \(left.joined(separator: ", "))")
        try? FileManager.default.removeItem(at: TestVaults.root)
    }

    func testBundleDidFinish(_ testBundle: Bundle) {
        try? FileManager.default.removeItem(at: TestVaults.root)
    }
}

/// Named `Z...` so it runs after every other class: XCTest orders classes by name. It reports what the observer found.
final class ZLeakGuardTests: XCTestCase {
    func testNoTestLeavesAVaultBehind() {
        XCTAssertEqual(TestVaults.recordedLeaks, [], "every temporary vault is removed by the test that made it")
        XCTAssertEqual(TestVaults.leftovers(), [], "nothing is left in the test vault root")
    }
}

final class TestVaultsSourceGuardTests: XCTestCase {
    /// A test makes its scratch folders through `TestVaults`; only this file names `temporaryDirectory`.
    func testNoTestFileMakesItsOwnTemporaryFolder() throws {
        let dir = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        let files = try FileManager.default.contentsOfDirectory(atPath: dir.path).filter { $0.hasSuffix(".swift") }
        XCTAssertGreaterThan(files.count, 30, "the guard must see the test files")
        var offenders: [String] = []
        for file in files where file != "TestVaults.swift" {
            let text = try String(contentsOf: dir.appendingPathComponent(file), encoding: .utf8)
            if text.contains("temporaryDirectory") || text.contains("NSTemporaryDirectory") { offenders.append(file) }
        }
        XCTAssertEqual(offenders, [], "make temporary vaults with TestVaults.directory(_:for:), which removes them")
    }

    /// Cleanup is real: the folder exists during the test and the registered removal deletes it.
    func testTheHelperMakesAndRemovesItsFolder() throws {
        let dir = TestVaults.directory("probe", for: self)
        XCTAssertTrue(FileManager.default.fileExists(atPath: dir.path))
        XCTAssertTrue(dir.path.hasPrefix(TestVaults.root.path))
        XCTAssertTrue(FileManager.default.createFile(atPath: dir.appendingPathComponent("v.db-wal").path, contents: Data([1])))
        try FileManager.default.removeItem(at: dir)
        XCTAssertFalse(FileManager.default.fileExists(atPath: dir.path))
    }
}
