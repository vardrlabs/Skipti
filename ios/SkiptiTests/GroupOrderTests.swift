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
        return try GroupOrdering.read(l.store, named: named, overview: try HomeOverview.overview(l.store, named: named))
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

    /// The drop gap: a drag held over a card below its own place opens the gap after that card (it lands there and that
    /// card moves up); over a card above, before it; over itself, or with no drag known, nowhere.
    func testTheDropGapOpensOnTheSideTheCardLands() {
        XCTAssertEqual(GroupOrdering.gap(from: 1, over: 3), .below)
        XCTAssertEqual(GroupOrdering.gap(from: 3, over: 0), .above)
        XCTAssertEqual(GroupOrdering.gap(from: 2, over: 2), GroupOrdering.GapSide.none)
        XCTAssertEqual(GroupOrdering.gap(from: nil, over: 2), GroupOrdering.GapSide.none)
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
        XCTAssertTrue(screen.contains("GroupOrdering.layout(inputs, order: storedOrder, pins: storedPins, sort: storedSort, currency: currency)"),
                      "the tab asks core")
        let home = try appSource("OverviewScreen.swift")
        let grid = [
            "let ledgers = GroupOrdering.ordered(groups, GroupOrdering.layout(",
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
        XCTAssertTrue(screen.contains("let actions = GroupOrdering.actions(id, layout: layout, pins: storedPins)"))
        let menu = try XCTUnwrap(screen.components(separatedBy: "private func cardMenu(_ actions: [GroupAction], _ id: String) -> some View {")
            .dropFirst().first?.components(separatedBy: "\n    }\n").first)
        XCTAssertTrue(menu.contains("ForEach(actions, id: \\.self) { action in"), "the menu's rows are the actions")
        XCTAssertTrue(menu.contains("Button { act(action, id) } label: { Text(verbatim: action.word) }"))
        XCTAssertEqual(screen.components(separatedBy: ".contextMenu { cardMenu(actions, id) }").count - 1, 2,
                       "a pinned card and an unpinned one carry the same menu")
        XCTAssertEqual(screen.components(separatedBy: ".groupCardActions(actions) { act($0, named.group.id) }").count - 1, 2,
                       "both card kinds carry the VoiceOver actions")
        XCTAssertTrue(screen.contains("GroupOrderPrefs.write(GroupOrdering.drop(dragged, index: index, layout: now, sort: storedSort))"))
        XCTAssertTrue(screen.contains("GroupOrderPrefs.write(GroupOrdering.writes(action, id: id, layout: layout, pins: storedPins, sort: storedSort))"))
        for key in ["orderKey", "pinsKey", "sortKey"] {
            XCTAssertTrue(screen.contains("@AppStorage(GroupOrderPrefs.\(key)) private var"), key)
            XCTAssertTrue(try appSource("OverviewScreen.swift").contains("@AppStorage(GroupOrderPrefs.\(key)) private var"), key)
        }
        let order = try appSource("GroupOrder.swift")
        XCTAssertTrue(order.contains("for w in writes { SettingsSync.set(w.key, w.value) }\n        SettingsSync.pageClosed()"))
        let modifier = try XCTUnwrap(order.components(separatedBy: "func groupCardActions(").dropFirst().first)
        XCTAssertTrue(modifier.contains("accessibilityActions {"))
        XCTAssertTrue(modifier.contains("Button { act(action) } label: { Text(verbatim: action.word) }"))
        // Only an unpinned card is dragged or dropped on (pinned cards keep their pin order).
        let card = try XCTUnwrap(screen.components(separatedBy: "private func orderedCard(").dropFirst().first?
            .components(separatedBy: "\n    }\n").first)
        XCTAssertTrue(card.contains("if let index {"))
        XCTAssertEqual(card.components(separatedBy: ".onDrag {").count - 1, 1)
        XCTAssertEqual(card.components(separatedBy: ".onDrop(").count - 1, 1)
        XCTAssertTrue(screen.contains("orderedCard(named, pinned: pinned, amount: amount, index: pinned ? nil : visible.firstIndex(of: id),"))
    }
}
