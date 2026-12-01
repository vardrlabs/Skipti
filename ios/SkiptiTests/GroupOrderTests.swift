import XCTest
@testable import Skipti

/// D-265 (decisions 333, 334, 349): the Groups tab's order, pins and sort on iOS. The words, the inputs this shell hands
/// core (created, last activity, nets) through a real vault, the order core returns for stored settings, what each act
/// writes, the drop gap's side, the amount on a card, the pin's drawing, and the source guards (core orders, the shell
/// never does; the menu, VoiceOver and the drag act through the same pure decisions). Goldens are worked by hand from
/// the plan's rules (`.drafts/052/u2/plan.md`), never read back from the implementation; they are the same goldens as
/// Android's twin, GroupOrderTest.kt.
final class GroupOrderTests: XCTestCase {
    private func tempStore() throws -> LedgerStore {
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("grouporder-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return LedgerStore(path: dir.appendingPathComponent("vault.db").path)
    }

    private func id(_ c: Character) -> String { String(repeating: String(c), count: 32) }

    private func appSource(_ file: String) throws -> String {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("Skipti/App").appendingPathComponent(file)
        return try String(contentsOf: url, encoding: .utf8)
    }

    // MARK: - The words

    /// The plan's exact words: the sort words (stored, button, menu row, hint), the actions, the section labels and the
    /// captions; an unset or unknown sort reads as Custom, as core reads it.
    func testTheWordsAreThePlans() {
        XCTAssertEqual(GroupSort.allCases.map(\.stored), ["custom", "newest", "oldest", "amount", "activity"])
        XCTAssertEqual(GroupSort.allCases.map(\.button), ["Custom", "Newest", "Oldest", "Amount", "Activity"])
        XCTAssertEqual(GroupSort.allCases.map(\.title), ["Custom", "Newest first", "Oldest first", "Amount outstanding", "Recent activity"])
        XCTAssertEqual(GroupSort.allCases.map(\.hint), ["your order", "date created", "date created", "per currency", "last expense"])
        XCTAssertEqual(GroupAction.allCases.map(\.word), ["Pin", "Unpin", "Move up", "Move down", "Move to top"])
        XCTAssertEqual(GroupOrderCopy.pinned, "Pinned")
        XCTAssertEqual(GroupOrderCopy.label(.all), "All groups")
        XCTAssertEqual(GroupOrderCopy.label(.currency(code: "USD")), "USD")
        XCTAssertEqual(GroupOrderCopy.label(.settled), "Settled")
        XCTAssertEqual([GroupOrderCopy.owed, GroupOrderCopy.youOwe, GroupOrderCopy.settledCaption], ["you're owed", "you owe", "settled"])
        XCTAssertEqual(GroupOrderCopy.sort, "Sort")
        XCTAssertEqual(GroupSort.parse(""), .custom)
        XCTAssertEqual(GroupSort.parse(nil), .custom)
        XCTAssertEqual(GroupSort.parse("alphabetical"), .custom)
        XCTAssertEqual(GroupSort.parse("amount"), .amount)
        XCTAssertEqual([GroupOrderPrefs.orderKey, GroupOrderPrefs.pinsKey, GroupOrderPrefs.sortKey],
                       ["groups.order", "groups.pins", "groups.sort"])
    }

    // MARK: - Core's inputs, through a real vault

    private struct Ledger {
        let store: LedgerStore
        let ids: [String: String]
        let t0: Int64
    }

    /// Four groups made a minute apart (A INR, B EUR, C INR, D INR), with: A you paid ₹1,000 for two (you are owed
    /// ₹500), B Ana paid €200 for two (you owe €100), C nothing, D you paid ₹3,000 for three (you are owed ₹2,000).
    /// Their expenses were written at t0 + 10 h (A), + 5 h (B) and + 1 h (D). Android's twin builds the same ledger.
    private func ledger() throws -> Ledger {
        let store = try tempStore()
        let t0: Int64 = 1_780_000_000_000
        _ = try store.setYourName("Sam", nowMs: UInt64(t0 - 1_000))
        var made: [String: NamedGroupWire] = [:]
        let specs: [(String, String, [String])] = [("A", "INR", ["Ana"]), ("B", "EUR", ["Ana"]), ("C", "INR", ["Ana"]),
                                                   ("D", "INR", ["Ana", "Rui"])]
        for (i, spec) in specs.enumerated() {
            made[spec.0] = try store.createGroup(name: spec.0, settlementCurrency: spec.1, people: spec.2,
                                                 nowMs: UInt64(t0 + Int64(i) * 60_000))
        }
        func pay(_ name: String, byYou: Bool, _ minor: Int64, at: Int64) throws {
            let g = try XCTUnwrap(made[name])
            let ids = g.members.map(\.id)
            let payer = byYou ? g.selfId : try XCTUnwrap(ids.first { $0 != g.selfId })
            let each = minor / Int64(ids.count)
            _ = try store.appendExpense(LedgerStore.ExpenseDTO(
                payer: payer, paidMinor: minor, currencyCode: g.group.settlementCurrency, group: g.group.id,
                conversion: nil, shares: ids.map { .init(id: $0, amountMinor: each) }, note: "x",
                timestampMs: UInt64(at), category: nil, addedBy: payer
            ), nowMs: UInt64(at))
        }
        // Oldest first: the record clock never goes back, so a later write at an earlier time would read as later.
        try pay("D", byYou: true, 300_000, at: t0 + 3_600_000)
        try pay("B", byYou: false, 20_000, at: t0 + 18_000_000)
        try pay("A", byYou: true, 100_000, at: t0 + 36_000_000)
        return Ledger(store: store, ids: made.mapValues(\.group.id), t0: t0)
    }

    private func inputs(_ l: Ledger) throws -> [GroupOrderIn] {
        let named = try l.store.namedGroups()
        return GroupOrdering.read(l.store, named: named, overview: try HomeOverview.overview(l.store, named: named))
    }

    /// The inputs: created from core's projection (each create record's time), last activity from one pass over the
    /// records (A, B and D's expenses; C none), nets from the overview Home draws.
    func testTheInputsComeFromTheVault() throws {
        let l = try ledger()
        let byId = Dictionary(uniqueKeysWithValues: try inputs(l).map { ($0.id, $0) })
        func input(_ name: String) throws -> GroupOrderIn { try XCTUnwrap(byId[try XCTUnwrap(l.ids[name])]) }
        for (i, name) in ["A", "B", "C", "D"].enumerated() {
            XCTAssertEqual(try input(name).createdMs, l.t0 + Int64(i) * 60_000, name)
        }
        XCTAssertEqual(try input("A").lastActivityMs, l.t0 + 36_000_000)
        XCTAssertEqual(try input("B").lastActivityMs, l.t0 + 18_000_000)
        XCTAssertNil(try input("C").lastActivityMs)
        XCTAssertEqual(try input("D").lastActivityMs, l.t0 + 3_600_000)
        XCTAssertEqual(try input("A").nets, [CurrencyAmountOut(currencyCode: "INR", amountMinor: 50_000)])
        XCTAssertEqual(try input("B").nets, [CurrencyAmountOut(currencyCode: "EUR", amountMinor: -10_000)])
        XCTAssertEqual(try input("C").nets, [])
        XCTAssertEqual(try input("D").nets, [CurrencyAmountOut(currencyCode: "INR", amountMinor: 200_000)])
        XCTAssertEqual(try input("B").settlementCurrency, "EUR", "the settlement currency travels")
    }

    /// The screen's question to core, for stored settings, answered through the real core: each sort's visible ids,
    /// pins first and nowhere else, a custom order with a group missing from it (on top), and the amount sort's sections
    /// (EUR, INR by code; largest first; settled last). Worked by hand from the plan's rules.
    func testStoredSettingsGiveTheExpectedListThroughCore() throws {
        let l = try ledger()
        let inputs = try inputs(l)
        let names = Dictionary(uniqueKeysWithValues: l.ids.map { ($0.value, $0.key) })
        func shown(_ order: String, _ pins: String, _ sort: String, _ currency: String = "USD") -> [String] {
            let out = GroupOrdering.layout(inputs, order: order, pins: pins, sort: sort, currency: currency)
            return ["Pinned: " + out.pinned.compactMap { names[$0] }.joined(separator: " ")]
                + out.sections.map { GroupOrderCopy.label($0.kind) + ": " + $0.ids.compactMap { names[$0] }.joined(separator: " ") }
        }
        let (a, b, c, d) = (l.ids["A"]!, l.ids["B"]!, l.ids["C"]!, l.ids["D"]!)
        XCTAssertEqual(shown("", "", ""), ["Pinned: ", "All groups: D C B A"])
        XCTAssertEqual(shown("", "", "newest"), ["Pinned: ", "All groups: D C B A"])
        XCTAssertEqual(shown("", "", "oldest"), ["Pinned: ", "All groups: A B C D"])
        XCTAssertEqual(shown("", "", "activity"), ["Pinned: ", "All groups: A B D C"])
        XCTAssertEqual(shown("", "", "amount"), ["Pinned: ", "EUR: B", "INR: D A", "Settled: C"])
        XCTAssertEqual(shown("", "", "amount", "INR"), ["Pinned: ", "INR: D A", "EUR: B", "Settled: C"],
                       "the default currency's section first")
        XCTAssertEqual(shown(b + a, c, "custom"), ["Pinned: C", "All groups: D B A"],
                       "pinned C; D is missing from the order, so it comes first")
        XCTAssertEqual(shown("", d + a, "amount"), ["Pinned: D A", "EUR: B", "Settled: C"], "pins keep their order in every sort")
        // Home's grid: pins, then the sections.
        let named = try l.store.namedGroups()
        let layout = GroupOrdering.layout(inputs, order: b + a, pins: c, sort: "custom", currency: "USD")
        XCTAssertEqual(GroupOrdering.ordered(named, layout).map(\.group.name), ["C", "D", "B", "A"])
        XCTAssertEqual(GroupOrdering.ordered(named, nil), named, "no layout: the read order")
    }

    /// One pass: the newest record of an activity kind per group; a group op (3), a personal record and an older record
    /// never count.
    func testLastActivityIsTheNewestActivityRecord() {
        func rec(_ group: String?, _ type: UInt8, _ ms: UInt64) -> RecordWire {
            RecordWire(version: 1, recordType: type, groupId: group, epoch: 0, hlcMillis: ms, hlcCounter: 0,
                       hlcDeviceId: id("e"), authorDeviceId: id("e"), nonceSession: Data([1, 2, 3, 4]), flags: 0, blob: Data())
        }
        let g = id("a"), h = id("b")
        let records = [rec(g, 1, 100), rec(g, 2, 300), rec(g, 5, 200), rec(g, 3, 900), rec(nil, 1, 999), rec(h, 6, 50), rec(h, 3, 70)]
        XCTAssertEqual(GroupOrdering.lastActivity(records), [g: 300, h: 50])
        XCTAssertEqual(GroupOrdering.lastActivity([rec(g, 5, 400), rec(g, 1, 10)]), [g: 400])
        XCTAssertEqual(GroupOrdering.lastActivity([rec(g, 3, 1), rec(nil, 2, 5)]), [:])
    }

    // MARK: - The acts

    private var a: String { id("a") }
    private var b: String { id("b") }
    private var c: String { id("c") }
    private var d: String { id("d") }

    /// Pinned C; visible D, B, A (one All section).
    private var shown: GroupOrderOut {
        GroupOrderOut(pinned: [c], sections: [GroupSectionOut(kind: .all, ids: [d, b, a])])
    }

    /// The menu and VoiceOver offer only what does something: a pinned card Unpin alone; the first card no Move up or
    /// Move to top; the last no Move down; Pin only while core would take it (never past 64 pinned).
    func testTheActionsOfferedAreTheOnesThatDoSomething() {
        XCTAssertEqual(GroupOrdering.actions(c, layout: shown, pins: c), [.unpin])
        XCTAssertEqual(GroupOrdering.actions(d, layout: shown, pins: c), [.pin, .moveDown])
        XCTAssertEqual(GroupOrdering.actions(b, layout: shown, pins: c), [.pin, .moveUp, .moveDown, .moveTop])
        XCTAssertEqual(GroupOrdering.actions(a, layout: shown, pins: c), [.pin, .moveUp, .moveTop])
        let full = (0..<64).map { String(format: "%032x", $0 + 1000) }.joined()
        XCTAssertEqual(GroupOrdering.actions(b, layout: shown, pins: full), [.moveUp, .moveDown, .moveTop], "64 pinned: no Pin")
        XCTAssertEqual(GroupOrdering.actions(id("e"), layout: shown, pins: c), [], "a group the list does not show: nothing")
        let one = GroupOrderOut(pinned: [], sections: [GroupSectionOut(kind: .all, ids: [a])])
        XCTAssertEqual(GroupOrdering.actions(a, layout: one, pins: ""), [.pin], "one alone: no move at all")
        // D-265 fix wave: a pinned card's moves WITHIN Pinned (pinned C, E; visible D, B, A).
        XCTAssertEqual(GroupOrdering.actions(c, layout: twoPinned, pins: c + e), [.unpin, .moveDown])
        XCTAssertEqual(GroupOrdering.actions(e, layout: twoPinned, pins: c + e), [.unpin, .moveUp, .moveTop])
    }

    private var e: String { id("e") }
    private var f: String { id("f") }

    /// Pinned C, E; visible D, B, A.
    private var twoPinned: GroupOrderOut {
        GroupOrderOut(pinned: [c, e], sections: [GroupSectionOut(kind: .all, ids: [d, b, a])])
    }

    /// D-265 fix wave: a pinned card's move writes `groups.pins` only (core's move over the pinned cards shown; the sort is
    /// untouched in every sort), and a stored pin this phone does not show (F, a group still arriving) is kept after them;
    /// a move that moves nothing writes nothing; a pinned card is still never dropped. By hand; Android's twin is
    /// `a_pinned_cards_moves_write_the_pins`.
    func testAPinnedCardsMovesWriteThePins() {
        func w(_ v: String) -> GroupOrdering.Write { GroupOrdering.Write(key: "groups.pins", value: v) }
        XCTAssertEqual(GroupOrdering.writes(.moveUp, id: e, layout: twoPinned, pins: c + e + f, sort: "newest"), [w(e + c + f)])
        XCTAssertEqual(GroupOrdering.writes(.moveTop, id: e, layout: twoPinned, pins: c + f + e, sort: "amount"), [w(e + c + f)])
        XCTAssertEqual(GroupOrdering.writes(.moveDown, id: c, layout: twoPinned, pins: c + e, sort: "custom"), [w(e + c)])
        XCTAssertEqual(GroupOrdering.writes(.moveUp, id: c, layout: twoPinned, pins: c + e, sort: "custom"), [], "first already")
        XCTAssertEqual(GroupOrdering.writes(.moveDown, id: e, layout: twoPinned, pins: c + e, sort: "custom"), [], "last already")
        XCTAssertEqual(GroupOrdering.drop(e, index: 0, layout: twoPinned, sort: "custom"), [], "no drag in Pinned")
        for write in GroupOrdering.writes(.moveUp, id: e, layout: twoPinned, pins: c + e + f, sort: "newest") {
            XCTAssertTrue(SettingsSync.accepts(write.key, write.value), "\(write)")
        }
    }

    /// What each act writes, by hand: a move writes the visible order with the move applied and, unless the sort was
    /// Custom, `groups.sort = custom`; a pin appends; an unpin of the last pin writes the EMPTY list (a value); an act
    /// that changes nothing writes nothing.
    func testEachActWritesTheseSettings() {
        func w(_ k: String, _ v: String) -> GroupOrdering.Write { GroupOrdering.Write(key: k, value: v) }
        let order = "groups.order", pins = "groups.pins", sort = "groups.sort"
        XCTAssertEqual(GroupOrdering.writes(.moveUp, id: b, layout: shown, pins: c, sort: "newest"), [w(order, b + d + a), w(sort, "custom")])
        XCTAssertEqual(GroupOrdering.writes(.moveUp, id: b, layout: shown, pins: c, sort: "custom"), [w(order, b + d + a)])
        XCTAssertEqual(GroupOrdering.writes(.moveUp, id: b, layout: shown, pins: c, sort: ""), [w(order, b + d + a), w(sort, "custom")],
                       "unset is custom too (core reads it so), and the sort is written")
        XCTAssertEqual(GroupOrdering.writes(.moveDown, id: b, layout: shown, pins: c, sort: "custom"), [w(order, d + a + b)])
        XCTAssertEqual(GroupOrdering.writes(.moveTop, id: a, layout: shown, pins: c, sort: "amount"), [w(order, a + d + b), w(sort, "custom")])
        XCTAssertEqual(GroupOrdering.writes(.moveUp, id: d, layout: shown, pins: c, sort: "newest"), [], "nothing moves: nothing written")
        XCTAssertEqual(GroupOrdering.writes(.pin, id: a, layout: shown, pins: c, sort: "custom"), [w(pins, c + a)])
        XCTAssertEqual(GroupOrdering.writes(.unpin, id: c, layout: shown, pins: c, sort: "custom"), [w(pins, "")])
        XCTAssertEqual(GroupOrdering.writes(.pin, id: c, layout: shown, pins: c, sort: "custom"), [], "already pinned: nothing")
        // A drop lands at its index in the result.
        XCTAssertEqual(GroupOrdering.drop(d, index: 2, layout: shown, sort: "oldest"), [w(order, b + a + d), w(sort, "custom")])
        XCTAssertEqual(GroupOrdering.drop(a, index: 0, layout: shown, sort: "custom"), [w(order, a + d + b)])
        XCTAssertEqual(GroupOrdering.drop(b, index: 1, layout: shown, sort: "newest"), [], "dropped where it was: nothing")
        XCTAssertEqual(GroupOrdering.drop(c, index: 0, layout: shown, sort: "custom"), [], "a pinned card is never dragged")
        // Across the amount sort's sections: the visible list is every section in turn.
        let amount = GroupOrderOut(pinned: [], sections: [
            GroupSectionOut(kind: .currency(code: "EUR"), ids: [b]), GroupSectionOut(kind: .currency(code: "INR"), ids: [d, a]),
            GroupSectionOut(kind: .settled, ids: [c]),
        ])
        XCTAssertEqual(GroupOrdering.writes(.moveUp, id: c, layout: amount, pins: "", sort: "amount"), [w(order, b + d + c + a), w(sort, "custom")])
        // Every value written passes the setting rule (SettingsSync would record it).
        for write in GroupOrdering.writes(.unpin, id: c, layout: shown, pins: c, sort: "custom")
            + GroupOrdering.drop(d, index: 2, layout: shown, sort: "oldest") {
            XCTAssertTrue(SettingsSync.accepts(write.key, write.value), "\(write)")
        }
    }

    /// D-265 fix wave: the drag's and the menu's geometry, worked by hand, one line each: the function, the fixture (four
    /// cards 100 tall: `even` 14 apart, centres 50, 164, 278, 392; `headed` with a 34 header and its 14 between cards 1
    /// and 2), its arguments, the result. Copied verbatim from Android's GroupOrderTest, whose parity test reads it here.
    static let geometryGoldens = """
        even: tops 0 114 228 342; heights 100 100 100 100
        headed: tops 0 114 262 376; heights 100 100 100 100
        dropIndex even 1 164 = 1
        dropIndex even 1 277 = 1
        dropIndex even 1 279 = 2
        dropIndex even 1 278 = 1
        dropIndex even 1 900 = 3
        dropIndex even 1 49 = 0
        dropIndex even 1 -500 = 0
        dropIndex headed 0 330 = 2
        shift even 1 3 = 0 0 -114 -114
        shift even 3 1 = 0 114 114 0
        shift even 2 2 = 0 0 0 0
        shift headed 0 3 = 0 -114 -148 -114
        shift headed 3 0 = 114 148 114 0
        shift headed 1 2 = 0 0 -148 0
        slotTop even 1 3 = 342
        slotTop even 3 0 = 0
        slotTop even 1 1 = 114
        slotTop headed 0 3 = 376
        slotTop headed 3 1 = 114
        menu 100 144 359 296 300 402 0 760 8 16 = 63 152
        menu 500 640 386 220 200 402 50 760 8 16 = 166 292
        menu 100 700 386 220 250 402 50 760 8 16 = 166 510
        menu 0 44 200 296 100 402 0 760 8 16 = 16 52
        beside 100 100 216 = 1
        beside 100 100 215 = 0
        """

    /// Runs a goldens table through this shell's functions; the number of lines checked.
    private func runGoldens(_ table: String) throws -> Int {
        func nums(_ text: String) -> [CGFloat] {
            text.split(separator: " ").compactMap { Double($0) }.map { CGFloat($0) }
        }
        var fixtures: [String: (tops: [CGFloat], heights: [CGFloat])] = [:]
        var checked = 0
        for raw in table.split(separator: "\n") {
            let line = raw.trimmingCharacters(in: .whitespaces)
            if line.isEmpty { continue }
            if line.contains(":") {
                let halves = line.split(separator: ":")
                let parts = halves[1].split(separator: ";").map { $0.trimmingCharacters(in: .whitespaces) }
                fixtures[halves[0].trimmingCharacters(in: .whitespaces)] =
                    (nums(String(parts[0].dropFirst("tops".count))), nums(String(parts[1].dropFirst("heights".count))))
                continue
            }
            let sides = line.split(separator: "=")
            let words = sides[0].split(separator: " ").map(String.init)
            let got: [CGFloat]
            if words[0] == "beside" {
                // A menu row's hint beside its title: the title, the 16 gap and the hint within the room (1), else not (0).
                let v = nums(words.dropFirst().joined(separator: " "))
                got = [GroupMenu.beside(title: v[0], hint: v[1], room: v[2]) ? 1 : 0]
            } else if words[0] == "menu" {
                let v = nums(words.dropFirst().joined(separator: " "))
                let p = GroupOrdering.menuOrigin(anchorTop: v[0], anchorBottom: v[1], anchorRight: v[2], width: v[3], height: v[4],
                                                 screenWidth: v[5], top: v[6], bottom: v[7], gap: v[8], margin: v[9])
                got = [p.x, p.y]
            } else {
                let fixture = try XCTUnwrap(fixtures[words[1]], line)
                let from = try XCTUnwrap(Int(words[2]))
                switch words[0] {
                case "dropIndex":
                    let centres = fixture.tops.indices.map { fixture.tops[$0] + fixture.heights[$0] / 2 }
                    got = [CGFloat(GroupOrdering.dropIndex(centres: centres, from: from, centre: try XCTUnwrap(nums(words[3]).first)))]
                case "shift":
                    let to = try XCTUnwrap(Int(words[3]))
                    got = fixture.tops.indices.map {
                        GroupOrdering.shift($0, from: from, to: to, tops: fixture.tops, heights: fixture.heights)
                    }
                case "slotTop":
                    got = [GroupOrdering.slotTop(tops: fixture.tops, heights: fixture.heights, from: from, to: try XCTUnwrap(Int(words[3])))]
                default:
                    XCTFail("unknown golden: \(line)")
                    continue
                }
            }
            let expected = nums(String(sides[1]))
            XCTAssertEqual(expected.count, got.count, line)
            for (want, have) in zip(expected, got) { XCTAssertEqual(want, have, accuracy: 0.001, line) }
            checked += 1
        }
        return checked
    }

    /// Where a lifted card lands (its centre past another's), how the others move aside (one place, the step counting a
    /// section header between them, so a card never lands on a currency header), the slot it opens, and where a menu
    /// opens (below its anchor, else above, else as low as it fits; inside the screen's margin). Android's twin is
    /// `the_drag_geometry`, on the same table.
    func testTheDragGeometry() throws {
        XCTAssertEqual(try runGoldens(Self.geometryGoldens), 25, "every line checked")
        let lift = GroupLift(id: b, from: 1, dy: 120, moved: true, tops: [0, 114, 228, 342], heights: [100, 100, 100, 100])
        XCTAssertEqual(lift.centres, [50, 164, 278, 392])
        XCTAssertEqual(lift.target, 2, "164 + 120 = 284 is past 278")
    }

    /// Wave 2: a hold survives only the list it was lifted from (the same cards, the lifted one in its place); a list
    /// that changes under it, or the held card's view torn down, ends it (no drop, no menu), so the list never stays
    /// unscrollable. The same cases as Android's `a_hold_ends_when_the_list_changes_under_it`.
    func testAHoldEndsWhenTheListChangesUnderIt() throws {
        XCTAssertTrue(GroupOrdering.holdSurvives(id: b, from: 1, count: 3, visible: [a, b, c]))
        XCTAssertFalse(GroupOrdering.holdSurvives(id: b, from: 1, count: 3, visible: [b, a, c]), "moved")
        XCTAssertFalse(GroupOrdering.holdSurvives(id: b, from: 1, count: 3, visible: [a, b]), "one left")
        XCTAssertFalse(GroupOrdering.holdSurvives(id: b, from: 1, count: 3, visible: [a, b, c, d]), "one came")
        XCTAssertFalse(GroupOrdering.holdSurvives(id: b, from: 3, count: 3, visible: [a, b, c]), "out of range")
        XCTAssertFalse(GroupOrdering.holdSurvives(id: b, from: -1, count: 3, visible: [a, b, c]), "no index")
        let screen = try appSource("GroupsScreen.swift")
        XCTAssertTrue(screen.contains(".onChange(of: GroupOrdering.visible(layout)) { _, now in"))
        XCTAssertTrue(screen.contains(
            "if let l = lift, !GroupOrdering.holdSurvives(id: l.id, from: l.from, count: l.tops.count, visible: now) {\n                cancelHold()"),
            "a changed list cancels the hold")
        XCTAssertTrue(screen.contains(".onDisappear { if holding == id { cancelHold() } }"), "a torn-down card ends its hold")
        let cancel = try XCTUnwrap(screen.components(separatedBy: "private func cancelHold() {").dropFirst().first?
            .components(separatedBy: "\n    }\n").first)
        XCTAssertTrue(cancel.contains("holding = nil") && cancel.contains("lift = nil"))
    }

    /// Wave 2 (the controller's decision, a recorded asymmetry): iOS 17 holds a card only to open its menu; there is no
    /// drag (its Move items reorder), because a SwiftUI drag after a long press stops the list scrolling. iOS 18 keeps
    /// UIKit's recogniser.
    func testIOS17HoldsWithoutADrag() throws {
        let order = try appSource("GroupOrder.swift")
        let hold = try XCTUnwrap(order.components(separatedBy: "struct GroupHold: ViewModifier {").dropFirst().first?
            .components(separatedBy: "\n}\n").first)
        let seventeen = try XCTUnwrap(hold.components(separatedBy: "} else {").dropFirst().first)
        XCTAssertFalse(seventeen.contains("DragGesture"), "no drag on iOS 17")
        XCTAssertTrue(seventeen.contains(".onLongPressGesture(minimumDuration: GroupLift.holdSeconds) {"))
        XCTAssertTrue(hold.contains("if #available(iOS 18, *) {") && hold.contains(".gesture(GroupHoldRecognizer("))
        XCTAssertEqual(GroupLift.holdSeconds, 0.5, "Android's 500 ms")
    }

    /// Wave 2: the Groups tab's empty words wait for its first read (which runs off the main thread), and your own record
    /// is read on the main thread before the read leaves it: two reads never mint two, and New group's name step is known
    /// before any tap.
    func testTheFirstReadDecidesTheEmptyWordsAndTheNameStep() throws {
        let screen = try appSource("GroupsScreen.swift")
        XCTAssertTrue(screen.contains("if loaded && groups.isEmpty && waiting.isEmpty && error == nil {"))
        let reload = try XCTUnwrap(screen.components(separatedBy: "    private func reload() {").dropFirst().first?
            .components(separatedBy: "\n    }\n").first)
        let ensure = try XCTUnwrap(reload.range(of: "needsYourName = try store.ensureSelf().name == nil"))
        let away = try XCTUnwrap(reload.range(of: "DispatchQueue.global(qos: .userInitiated).async {"))
        XCTAssertLessThan(ensure.lowerBound, away.lowerBound, "you are read on the main thread first")
        XCTAssertTrue(reload.contains("                loaded = true\n                switch read {"), "the landing marks the read")
        let read = try XCTUnwrap(screen.components(separatedBy: "static func read(_ store: LedgerStore) throws -> GroupsRead {")
            .dropFirst().first?.components(separatedBy: "\n    }\n").first)
        XCTAssertFalse(read.contains("ensureSelf"), "never off the main thread")
    }

    /// D-265 fix wave (Minor 7): the list asks core once per change of what it reads (the layout: inputs, the three
    /// settings, the currency; the filing: inputs, the currency), not once per body evaluation; a change asks again.
    func testTheListAsksCoreOncePerChange() throws {
        let l = try ledger()
        let inputs = try inputs(l)
        let memo = GroupLayoutMemo()
        let first = memo.layout(inputs, order: "", pins: "", sort: "newest", currency: "USD")
        for _ in 0..<5 { XCTAssertEqual(memo.layout(inputs, order: "", pins: "", sort: "newest", currency: "USD"), first) }
        XCTAssertEqual(memo.computes, 1, "five body evaluations, one question")
        let oldest = memo.layout(inputs, order: "", pins: "", sort: "oldest", currency: "USD")
        XCTAssertEqual(memo.computes, 2, "a new sort asks again")
        XCTAssertEqual(oldest, GroupOrdering.layout(inputs, order: "", pins: "", sort: "oldest", currency: "USD"))
        _ = memo.layout(inputs, order: "", pins: try XCTUnwrap(l.ids["C"]), sort: "oldest", currency: "USD")
        XCTAssertEqual(memo.computes, 3, "a new pin asks again")
        let filed = memo.filing(inputs, currency: "USD")
        _ = memo.filing(inputs, currency: "USD")
        XCTAssertEqual(memo.computes, 4, "the filing too, once")
        XCTAssertEqual(filed, GroupOrdering.filing(inputs, currency: "USD"))
        _ = memo.filing(inputs, currency: "INR")
        XCTAssertEqual(memo.computes, 5)
    }

    // MARK: - The amount on a card

    /// Above zero is owed to you, below you owe (the amount shown as a magnitude), nothing in the filed currency is
    /// settled, and a group core marked too large says so.
    func testACardsAmount() {
        let nets = [CurrencyAmountOut(currencyCode: "INR", amountMinor: 50_000), CurrencyAmountOut(currencyCode: "EUR", amountMinor: -31_040)]
        XCTAssertEqual(GroupOrdering.amount(nets, code: "INR", tooLarge: false), .owed(50_000, "INR"))
        XCTAssertEqual(GroupOrdering.amount(nets, code: "EUR", tooLarge: false), .youOwe(31_040, "EUR"))
        XCTAssertEqual(GroupOrdering.amount(nets, code: nil, tooLarge: false), .settled)
        XCTAssertEqual(GroupOrdering.amount(nets, code: "USD", tooLarge: false), .settled)
        XCTAssertEqual(GroupOrdering.amount([], code: nil, tooLarge: true), .tooLarge)
        // D-265 fix wave (Minor 9, Android's new twin): Int64.min has no magnitude in an Int64; it reads as the largest.
        XCTAssertEqual(GroupOrdering.amount([CurrencyAmountOut(currencyCode: "EUR", amountMinor: Int64.min)], code: "EUR", tooLarge: false),
                       .youOwe(Int64.max, "EUR"))
        XCTAssertEqual(GroupOrdering.amount([CurrencyAmountOut(currencyCode: "EUR", amountMinor: Int64.min + 1)], code: "EUR", tooLarge: false),
                       .youOwe(Int64.max, "EUR"))
    }

    /// D-265 fix wave (Minor 4): a failed read of the order's inputs never blanks Home or fails the Groups tab: every group
    /// is still core's input (no created time, no activity, its nets), so the stored order and pins still apply; either
    /// read failing falls back, and a read that works is the inputs as before. Android's twin is
    /// `a_failed_order_read_falls_back_to_the_vaults_order`.
    func testAFailedOrderReadFallsBackToTheVaultsOrder() throws {
        let l = try ledger()
        let named = try l.store.namedGroups()
        let overview = try HomeOverview.overview(l.store, named: named)
        struct Injected: Error {}
        let fallbacks = [
            GroupOrdering.readOr(named, overview: overview, created: { throw Injected() }, records: { try l.store.allRecords() }),
            GroupOrdering.readOr(named, overview: overview, created: { try LedgerStore.Sync.projectGroups(l.store).groups },
                                 records: { throw Injected() }),
        ]
        let (b, c) = (try XCTUnwrap(l.ids["B"]), try XCTUnwrap(l.ids["C"]))
        for inputs in fallbacks {
            XCTAssertEqual(inputs.map(\.id), named.map(\.group.id))
            XCTAssertTrue(inputs.allSatisfy { $0.createdMs == 0 && $0.lastActivityMs == nil })
            XCTAssertEqual(inputs.first { $0.id == b }?.nets, [CurrencyAmountOut(currencyCode: "EUR", amountMinor: -10_000)],
                           "the nets still travel")
            let out = GroupOrdering.layout(inputs, order: b, pins: c, sort: "custom", currency: "USD")
            XCTAssertEqual(out.pinned, [c])
            XCTAssertEqual(GroupOrdering.visible(out).last, b)
            XCTAssertEqual(GroupOrdering.visible(out).count, 3)
        }
        let read = GroupOrdering.read(l.store, named: named, overview: overview)
        XCTAssertEqual(read, GroupOrdering.readOr(named, overview: overview, created: { try LedgerStore.Sync.projectGroups(l.store).groups },
                                                   records: { try l.store.allRecords() }), "a read that works")
        XCTAssertTrue(read.contains { $0.createdMs != 0 })
    }

    /// The filing a pinned card's amount uses is core's amount sort with no pins: the settlement currency when its net
    /// there is not zero, else the largest net, else settled.
    func testTheFilingIsCores() throws {
        let l = try ledger()
        let filed = GroupOrdering.filing(try inputs(l), currency: "USD")
        XCTAssertEqual(l.ids.mapValues { filed[$0] }, ["A": "INR", "B": "EUR", "C": nil, "D": "INR"])
    }

    // MARK: - The pin

    /// Lucide's `pin`, from upstream's SVG (lucide-static v1.59.0, read 2026-12-01; a copy at `.drafts/052/u2/lucide/`):
    /// its two paths verbatim, in upstream's order; it parses, and its ink spans 5 to 19 across and 2 to 22 down.
    func testThePinIsLucidesOwnPath() throws {
        XCTAssertEqual(LucideGlyph.pin.rawValue, "pin")
        XCTAssertEqual(LucideGlyph.pin.pathData, [
            "M12 17v5",
            "M9 10.76a2 2 0 0 1-1.11 1.79l-1.78.9A2 2 0 0 0 5 15.24V16a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1v-.76a2 2 0 0 0-1.11-1.79l-1.78-.9A2 2 0 0 1 15 10.76V7a1 1 0 0 1 1-1 2 2 0 0 0 0-4H8a2 2 0 0 0 0 4 1 1 0 0 1 1 1z",
        ])
        for d in LucideGlyph.pin.pathData { XCTAssertNoThrow(try SVGPath.parse(d)) }
        let box = LucideGlyph.pin.path().cgPath.boundingBoxOfPath
        XCTAssertEqual(box.minX, 5, accuracy: 0.01)
        XCTAssertEqual(box.maxX, 19, accuracy: 0.01)
        XCTAssertEqual(box.minY, 2, accuracy: 0.01)
        XCTAssertEqual(box.maxY, 22, accuracy: 0.01)
    }

    // MARK: - Source guards

    /// One decision, one place: neither file sorts groups (core's `ffiOrderGroups` does), and the moves and pins are
    /// core's own functions; the tab and Home's grid both ask core.
    func testTheShellNeverOrdersGroupsItself() throws {
        let order = try appSource("GroupOrder.swift")
        let screen = try appSource("GroupsScreen.swift")
        for (name, text) in [("GroupOrder.swift", order), ("GroupsScreen.swift", screen)] {
            for sorting in [".sorted", ".sort(", ".reversed()", ".sort {"] {
                XCTAssertFalse(text.contains(sorting), "\(name): \(sorting)")
            }
        }
        XCTAssertTrue(order.contains("ffiOrderGroups(groups: inputs, order: order, pins: pins, sort: sort, defaultCurrency: currency)"))
        XCTAssertTrue(order.contains("ffiMoveGroup(visible: visible, groupId: id, to: to)"))
        XCTAssertTrue(order.contains("ffiPinGroup(pins: pins, groupId: id)") && order.contains("ffiUnpinGroup(pins: pins, groupId: id)"))
        XCTAssertTrue(screen.contains("memo.layout(inputs, order: storedOrder, pins: storedPins, sort: storedSort, currency: currency)"),
                      "the tab asks core, through the memo")
        XCTAssertTrue(order.contains("let out = GroupOrdering.layout(inputs, order: order, pins: pins, sort: sort, currency: currency)"),
                      "the memo asks core")
        let home = try appSource("OverviewScreen.swift")
        let grid = [
            "let ledgers = GroupOrdering.ordered(groups, orderMemo.layout(",
            "    orderInputs, order: storedOrder, pins: storedPins, sort: storedSort,",
            "    currency: DefaultCurrency.current(stored: currencyRaw)))",
            "LedgerGrid(count: ledgers.count) { i in AnyView(ledgerCard(ledgers[i])) }",
        ].map { String(repeating: " ", count: 28) + $0 }.joined(separator: "\n")
        XCTAssertTrue(home.contains(grid), "Home's grid draws the same order")
    }

    /// The menu, VoiceOver and the drag act through the same decisions: one actions list per card from
    /// `GroupOrdering.actions`, the context menu lists it, both card kinds carry it as VoiceOver actions, a drop goes
    /// through core's move, and every write goes through SettingsSync.set, then goes up at once. The settings are read
    /// through `@AppStorage`, so a tap's or an arrival's write (`applyFromAccount`) re-orders the list without a relaunch.
    func testTheMenuVoiceOverAndDragShareTheDecisions() throws {
        let screen = try appSource("GroupsScreen.swift")
        let order = try appSource("GroupOrder.swift")
        XCTAssertTrue(screen.contains("let actions = GroupOrdering.actions(id, layout: layout, pins: storedPins)"))
        // D-265 fix wave: the press-and-hold menu is our own Group menu (no system context menu), its rows the actions;
        // the Sort menu is the same surface, drawn by HomeShell's layer where `menuOrigin` places it.
        let menu = try XCTUnwrap(screen.components(separatedBy: "private func openMenu(_ id: String) {").dropFirst().first?
            .components(separatedBy: "\n    }\n").first)
        XCTAssertTrue(menu.contains("let actions = GroupOrdering.actions(id, layout: layout, pins: storedPins)"))
        XCTAssertTrue(menu.contains("rows: actions.map { action in GroupMenuRow(id: action.rawValue, title: action.word) { act(action, id) } }"))
        XCTAssertEqual((screen + order).components(separatedBy: "GroupMenuHost.shared.show(").count - 1, 2, "the hold menu and the Sort menu")
        XCTAssertTrue(order.contains("let origin = GroupOrdering.menuOrigin("))
        XCTAssertTrue(try appSource("HomeShell.swift").contains(".overlay { GroupMenuLayer(host: GroupMenuHost.shared) }"))
        for gone in [".contextMenu", ".onDrag", ".onDrop", ".draggable", ".dropDestination", ".popover"] {
            XCTAssertFalse(screen.contains(gone) || order.contains(gone), gone)
        }
        XCTAssertEqual(screen.components(separatedBy: ".groupCardActions(actions) { act($0, named.group.id) }").count - 1, 2,
                       "both card kinds carry the VoiceOver actions")
        XCTAssertTrue(screen.contains("GroupOrderPrefs.write(GroupOrdering.drop(id, index: held.target, layout: layout, sort: storedSort))"))
        XCTAssertTrue(screen.contains("GroupOrderPrefs.write(GroupOrdering.writes(action, id: id, layout: layout, pins: storedPins, sort: storedSort))"))
        XCTAssertTrue(screen.contains("GroupOrdering.shift(index, from: l.from, to: l.target, tops: l.tops, heights: l.heights)"))
        for key in ["orderKey", "pinsKey", "sortKey"] {
            XCTAssertTrue(screen.contains("@AppStorage(GroupOrderPrefs.\(key)) private var"), key)
            XCTAssertTrue(try appSource("OverviewScreen.swift").contains("@AppStorage(GroupOrderPrefs.\(key)) private var"), key)
        }
        XCTAssertTrue(order.contains("for w in writes { SettingsSync.set(w.key, w.value) }\n        SettingsSync.pageClosed()"))
        let modifier = try XCTUnwrap(order.components(separatedBy: "func groupCardActions(").dropFirst().first)
        XCTAssertTrue(modifier.contains("accessibilityActions {"))
        XCTAssertTrue(modifier.contains("Button { act(action) } label: { Text(verbatim: action.word) }"))
        // Every card is held (a pinned one only for its menu); only an unpinned card is lifted (it has an index).
        let card = try XCTUnwrap(screen.components(separatedBy: "private func orderedCard(").dropFirst().first?
            .components(separatedBy: "\n    }\n").first)
        XCTAssertEqual(card.components(separatedBy: ".modifier(GroupHold(").count - 1, 1)
        XCTAssertTrue(screen.contains("guard let index else { lift = nil; return }"))
        XCTAssertTrue(screen.contains("index: pinned.contains(id) ? nil : at[id], visible: visible, layout: layout)"))
    }
}
