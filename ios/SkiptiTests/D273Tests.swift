import FirebaseFirestore
import XCTest
@testable import Skipti

/// D-273 (decisions 270, 317, 405, 406; ADR-0044): App Check in monitoring mode and the per-group record cap with its
/// version gate. Android's twin is D273Test.
final class D273Tests: XCTestCase {
    private func repo(_ path: String) throws -> String {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().appendingPathComponent(path)
        return try String(contentsOf: url, encoding: .utf8)
    }

    private func slice(_ text: String, from: String, to: String) throws -> String {
        let after = try XCTUnwrap(text.components(separatedBy: from).dropFirst().first, "anchor \(from)")
        return try XCTUnwrap(after.components(separatedBy: to).first, "anchor \(to)")
    }

    private let device = String(repeating: "d", count: 32)
    private let group = String(repeating: "e", count: 32)

    private func record(_ counter: UInt32, group g: String?) -> RecordWire {
        RecordWire(version: 1, recordType: 1, groupId: g, epoch: 0, hlcMillis: 1_790_000_000_000, hlcCounter: counter,
                   hlcDeviceId: device, authorDeviceId: device, nonceSession: Data([0, 0, 0, 1]), flags: 0, blob: Data("{}".utf8))
    }

    // MARK: the cap is the rules' own

    func testTheCapAndTheCounterAreExactlyTheRules() throws {
        let rules = try repo("firebase/firestore.rules")
        let cap = try slice(rules, from: "function recordCap() {\n      return ", to: ";")
        XCTAssertEqual(Int(cap), RecordCap.cap)
        XCTAssertEqual(RecordCap.cap, 2000)
        let quota = try slice(rules, from: "function validQuota(groupId) {", to: "\n    }\n")
        let fields = try slice(quota, from: "hasOnly([", to: "])").split(separator: ",").map {
            $0.trimmingCharacters(in: .whitespaces).trimmingCharacters(in: CharacterSet(charactersIn: "'"))
        }
        XCTAssertEqual(fields, RecordCap.fields)
        let most = try XCTUnwrap(Int(try slice(quota, from: "q.records.size() <= ", to: "\n")))
        XCTAssertLessThanOrEqual(RecordCap.chunk, most, "a chunk's ids fit the counter's list")
        XCTAssertTrue(rules.contains("match /quota/{name} {"))
        XCTAssertTrue(rules.contains("name == '\(RecordCap.document)'"))
        XCTAssertEqual(Set(RecordCap.counterData(RecordCap.plan(nil, want: 1), start: nil, ids: ["a"]).keys), Set(RecordCap.fields))
    }

    // MARK: the plan (values re-derived by hand from the rules' arithmetic)

    func testThePlanTakesWhatTheWindowHoldsAndAsksForANewWindowWhenFull() {
        typealias C = RecordCap.Counter
        let cases: [(C?, Int, RecordCap.Plan)] = [
            (nil, 1, .init(take: 1, n: 1, fresh: true)),
            (nil, 99, .init(take: 99, n: 99, fresh: true)),
            (nil, 5000, .init(take: 2000, n: 2000, fresh: true)),
            (C(n: 10, startMs: 5), 5, .init(take: 5, n: 15, fresh: false)),
            (C(n: 1995, startMs: 5), 99, .init(take: 5, n: 2000, fresh: false)),
            (C(n: 1999, startMs: 5), 1, .init(take: 1, n: 2000, fresh: false)),
            (C(n: 2000, startMs: 5), 3, .init(take: 3, n: 3, fresh: true)),
            (C(n: 2400, startMs: 5), 1, .init(take: 1, n: 1, fresh: true)),
            (nil, 0, .init(take: 1, n: 1, fresh: true)),
        ]
        for (counter, want, plan) in cases {
            XCTAssertEqual(RecordCap.plan(counter, want: want), plan, "\(String(describing: counter)) want \(want)")
        }
    }

    func testOnlyAFullCounterInsideItsWindowReadsAsTheCap() {
        let start: Int64 = 1_790_000_000_000
        let full = RecordCap.Counter(n: 2000, startMs: start)
        let fresh = RecordCap.plan(full, want: 1)
        let edge = start + 86_400_000 + 3_600_000
        XCTAssertTrue(RecordCap.isCapRefusal(counter: full, plan: fresh, nowMs: start + 60_000))
        XCTAssertTrue(RecordCap.isCapRefusal(counter: full, plan: fresh, nowMs: edge - 1))
        XCTAssertFalse(RecordCap.isCapRefusal(counter: full, plan: fresh, nowMs: edge), "a day and an hour on: a plain refusal")
        let room = RecordCap.Counter(n: 10, startMs: start)
        XCTAssertFalse(RecordCap.isCapRefusal(counter: room, plan: RecordCap.plan(room, want: 1), nowMs: start), "room left")
        XCTAssertFalse(RecordCap.isCapRefusal(counter: nil, plan: RecordCap.plan(nil, want: 1), nowMs: start), "no counter")
    }

    func testTheCounterIsReadAndWrittenAsTheRulesWantIt() throws {
        let stamp = Timestamp(seconds: 1_790_000_000, nanoseconds: 123_000_000)
        XCTAssertEqual(RecordCap.counter(["n": 12, "start": stamp, "records": ["x"]]), .init(n: 12, startMs: 1_790_000_000_123))
        XCTAssertNil(RecordCap.counter(nil))
        XCTAssertEqual(RecordCap.counter(["start": stamp]), .init(n: 2000, startMs: 1_790_000_000_123), "no n reads as full")
        let fresh = RecordCap.counterData(.init(take: 2, n: 2, fresh: true), start: stamp, ids: ["a", "b"])
        XCTAssertEqual(fresh["n"] as? Int, 2)
        XCTAssertEqual(fresh["records"] as? [String], ["a", "b"])
        XCTAssertTrue(fresh["start"] is FieldValue, "a new window starts at the server's time")
        let next = RecordCap.counterData(.init(take: 1, n: 13, fresh: false), start: stamp, ids: ["c"])
        XCTAssertEqual(next["start"] as? Timestamp, stamp, "the window's own start, unchanged")
        XCTAssertEqual(next["n"] as? Int, 13)
    }

    // MARK: what the phone does with the cap

    @MainActor
    func testTheCapReachedLeavesTheRestWaitingNeverParked() async {
        let records = (0..<3).map { record($0, group: group) }
        var tried: [String] = []
        let one = await CloudSync.uploadOneByOne(records, write: { r in
            tried.append(CloudRecords.documentId(r))
            if r.hlcCounter == 1 { throw RecordCap.Reached() }
        }, onServer: { _ in .notThere })
        XCTAssertTrue(one.capped)
        XCTAssertFalse(one.offline)
        XCTAssertEqual(one.uploaded, [CloudRecords.documentId(records[0])])
        XCTAssertEqual(one.refused, [], "nothing parked")
        XCTAssertEqual(tried.count, 2, "the record after it is not tried")
    }

    func testTheCappedGroupsAndTheGroupOrder() {
        XCTAssertEqual(RecordCap.nextCapped(before: ["a", "b", "c"], reached: ["d"], wroteTo: ["b"], waiting: ["a", "b", "d"]),
                       ["a", "d"], "c has nothing waiting, b went up, d reached it now")
        XCTAssertEqual(RecordCap.nextCapped(before: [], reached: [], wroteTo: [], waiting: ["a"]), [])
        let mixed = [record(0, group: "g2"), record(1, group: nil), record(2, group: "g1"), record(3, group: "g2")]
        XCTAssertEqual(RecordCap.groupOrder(mixed), ["g2", "g1"])
    }

    func testTheCappedSetIsKeptInTheVault() throws {
        let store = LedgerStore(path: TestVaults.directory("d273-capped", for: self).appendingPathComponent("vault.db").path)
        XCTAssertEqual(try RecordCap.capped(store), [])
        XCTAssertFalse(try RecordCap.clearCapped(store))
        try RecordCap.saveCapped(store, ["g1", "g2"])
        XCTAssertEqual(try RecordCap.capped(store), ["g1", "g2"])
        XCTAssertTrue(try RecordCap.clearCapped(store))
        XCTAssertEqual(try RecordCap.capped(store), [])
    }

    func testTheVersionGateUnparksAGroupsRecordsOnceAndLeavesPersonalOnesParked() throws {
        let store = LedgerStore(path: TestVaults.directory("d273-unpark", for: self).appendingPathComponent("vault.db").path)
        let inGroup = record(1, group: group)
        let personal = record(2, group: nil)
        XCTAssertTrue(try LedgerStore.Sync.applyRecord(store, inGroup))
        XCTAssertTrue(try LedgerStore.Sync.applyRecord(store, personal))
        let now: Int64 = 1_790_000_000_000
        let ids = [CloudRecords.documentId(inGroup), CloudRecords.documentId(personal)]
        try CloudRecords.park(store, Set(ids), nowMs: now)
        try CloudRecords.park(store, Set(ids), nowMs: now)
        XCTAssertTrue(try RecordCap.unparkGroupsOnce(store))
        XCTAssertEqual(Set(try CloudRecords.parked(store).keys), [ids[1]], "the group's record is unparked, the personal one is not")
        try CloudRecords.park(store, [ids[0]], nowMs: now)
        XCTAssertFalse(try RecordCap.unparkGroupsOnce(store), "once per install")
        XCTAssertEqual(Set(try CloudRecords.parked(store).keys), Set(ids))
    }

    // MARK: the push writes every group record counted (source guards)

    func testThePushCountsEveryGroupRecordAndBatchesOnlyPersonalOnes() throws {
        let sync = try repo("ios/Skipti/App/CloudSync.swift")
        let push = try slice(sync, from: "static func pushAll(", to: "\n    /// D-235 round 2: what one record's upload came to.")
        XCTAssertTrue(push.contains("let personal = pending.filter { $0.groupId == nil }"))
        XCTAssertTrue(push.contains("forDocument: collection(uid: uid, groupId: nil).document(CloudRecords.documentId(record)))"))
        XCTAssertEqual(push.components(separatedBy: "batch.setData(").count - 1, 1, "one plain batch: personal records")
        XCTAssertTrue(push.contains("let took = try await countedWrite(chunk, groupId: groupId, uid: uid, notices: notices)"))
        XCTAssertTrue(push.contains("_ = try await countedWrite([record], groupId: groupId, uid: uid, notices: notices)"))
        XCTAssertTrue(push.contains("} catch is RecordCap.Reached {\n                    capped.insert(groupId)\n                    continue groups"))
        XCTAssertTrue(push.contains("if (try? RecordCap.unparkGroupsOnce(store)) == true"))
        let counted = try slice(sync, from: "static func countedWrite(", to: "\n    /// D-258 (G-26, decision 269)")
        XCTAssertTrue(counted.contains("transaction.getDocument(quota)"))
        XCTAssertTrue(counted.contains("let plan = RecordCap.plan(counter, want: records.count)"))
        XCTAssertTrue(counted.contains("let taken = Array(records.prefix(plan.take))"))
        XCTAssertTrue(counted.contains("forDocument: quota)"))
        XCTAssertTrue(counted.contains("RecordCap.isCapRefusal(counter: seen.counter, plan: plan, nowMs: CloudRecords.nowMs())"))
        XCTAssertTrue(sync.contains("if failure is RecordCap.Reached { return (uploaded, written, refused, false, nil, flag, true) }"))
    }

    func testTheGroupPageSaysTheCapWasReached() throws {
        XCTAssertEqual(OverviewCopy.capReached,
                       "This group reached its daily limit for changes. Yours are still on this phone and go up later.")
        XCTAssertFalse(OverviewCopy.capReached.contains("\u{2014}") || OverviewCopy.capReached.contains("\u{2013}"))
        let page = try repo("ios/Skipti/App/OverviewScreen.swift")
        XCTAssertTrue(page.contains("cappedHere = try RecordCap.capped(store).contains(groupID)"))
        XCTAssertTrue(page.contains("if cappedHere {\n                        Text(verbatim: OverviewCopy.capReached)"))
    }

    // MARK: App Check (monitoring)

    func testAppCheckChoosesAppAttestThenDeviceCheckAndDebugOnlyAgainstTheEmulators() {
        XCTAssertEqual(AppCheckSetup.kind(debugAllowed: false, appAttestSupported: true), .appAttest)
        XCTAssertEqual(AppCheckSetup.kind(debugAllowed: false, appAttestSupported: false), .deviceCheck)
        XCTAssertEqual(AppCheckSetup.kind(debugAllowed: true, appAttestSupported: true), .debug)
        XCTAssertEqual(AppCheckSetup.kind(debugAllowed: true, appAttestSupported: false), .debug)
    }

    @MainActor
    func testAppCheckLivesOnlyInsideTheGateAndTheDebugProviderOnlyInDebug() throws {
        let config = try repo("ios/Skipti/App/FirebaseConfig.swift")
        let configure = try slice(config, from: "@MainActor static func configure() {", to: "\n    }")
        let factory = try XCTUnwrap(configure.range(of: "AppCheck.setAppCheckProviderFactory(AppCheckSetup.factory())"))
        let firebase = try XCTUnwrap(configure.range(of: "FirebaseApp.configure(options: options)"))
        XCTAssertLessThan(factory.lowerBound, firebase.lowerBound, "the factory before Firebase, inside the one configure")
        let app = try FileManager.default.contentsOfDirectory(atPath: URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .deletingLastPathComponent().appendingPathComponent("Skipti/App").path).filter { $0.hasSuffix(".swift") }
        for file in app {
            let text = try repo("ios/Skipti/App/\(file)")
            let sets = text.components(separatedBy: "setAppCheckProviderFactory(").count - 1
            XCTAssertEqual(sets, file == "FirebaseConfig.swift" ? 1 : 0, file)
            let debug = text.components(separatedBy: "AppCheckDebugProvider").count - 1
            XCTAssertEqual(debug, file == "AppCheck.swift" ? 1 : 0, "the debug provider is named once, in AppCheck.swift: \(file)")
        }
        let check = try repo("ios/Skipti/App/AppCheck.swift")
        XCTAssertTrue(check.contains("#if DEBUG\n                return AppCheckDebugProvider(app: app)\n                #else\n                return nil"))
        XCTAssertTrue(check.contains("#if DEBUG\n        return Cloud.emulator\n        #else\n        return false"))
        let invites = try repo("ios/Skipti/App/Invites.swift")
        XCTAssertTrue(invites.contains("if let appCheck = await AppCheckSetup.token() { request.setValue(appCheck, forHTTPHeaderField: AppCheckSetup.header) }"))
        XCTAssertEqual(AppCheckSetup.header, "X-Firebase-AppCheck")
    }

    func testAppCheckRefreshesOnlyWhenUsedAndAppAttestIsEntitled() throws {
        let plist = try repo("ios/Skipti/Info.plist")
        XCTAssertTrue(plist.contains("<key>FirebaseAppCheckTokenAutoRefreshEnabled</key>\n\t<false/>"))
        let entitlements = try repo("ios/Skipti/Skipti.entitlements")
        XCTAssertTrue(entitlements.contains("<key>com.apple.developer.devicecheck.appattest-environment</key>\n\t<string>production</string>"))
    }
}
