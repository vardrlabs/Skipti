import SwiftUI
import XCTest
@testable import Skipti

/// D-267 (decisions 357 to 360, 367, 377 to 379, 387): the add flow's step model, its words and measures, and the screen's
/// guards, against the REAL core where a rule is core's. The twin of Android's AddFlowTest; Android's reads this file's
/// app twin, AddFlow.swift, as the source of the copy and look tables.
final class AddFlowTests: XCTestCase {
    private typealias Kind = AddExpenseScreen.SplitKind
    private var dir: URL!
    private let us = Locale(identifier: "en_US")
    private let uk = Locale(identifier: "en_GB")
    private let utc = TimeZone(identifier: "UTC")!

    override func setUpWithError() throws {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("addflow-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: dir)
    }

    private func appSource(_ file: String) throws -> String {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("Skipti/App/\(file)")
        return try String(contentsOf: url, encoding: .utf8)
    }

    /// The text after the first `from`, up to the first `to` after it.
    private func slice(_ text: String, from: String, to: String) throws -> String {
        let after = try XCTUnwrap(text.components(separatedBy: from).dropFirst().first, "anchor \(from)")
        return try XCTUnwrap(after.components(separatedBy: to).first, "anchor \(to)")
    }

    private func count(_ text: String, _ needle: String) -> Int { text.components(separatedBy: needle).count - 1 }

    /// Epoch milliseconds of a wall-clock time in `zone` (Foundation's own zone rules: the goldens never come from core).
    private func ms(_ y: Int, _ mo: Int, _ d: Int, _ h: Int, _ mi: Int, _ s: Int = 0, zone: TimeZone) -> UInt64 {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = zone
        let date = c.date(from: DateComponents(year: y, month: mo, day: d, hour: h, minute: mi, second: s))!
        return UInt64(date.timeIntervalSince1970 * 1000)
    }

    // MARK: - The pages

    /// A NEW expense needs a note, any one character that is not a space; an edit never forces one; no amount holds.
    func testTheNoteIsRequiredForANewExpenseOnly() {
        XCTAssertEqual(AddFlow.next(amountReady: true, note: "", editing: false), .nudge)
        XCTAssertEqual(AddFlow.next(amountReady: true, note: "   ", editing: false), .nudge, "a space is not a word")
        XCTAssertEqual(AddFlow.next(amountReady: true, note: "x", editing: false), .go, "any one character passes")
        XCTAssertEqual(AddFlow.next(amountReady: true, note: "Groceries at Trader Joe's", editing: false), .go)
        XCTAssertEqual(AddFlow.next(amountReady: true, note: "", editing: true), .go, "Edit never forces a note")
        XCTAssertEqual(AddFlow.next(amountReady: false, note: "x", editing: false), .held, "no amount: Next waits")
        XCTAssertEqual(AddFlow.next(amountReady: false, note: "", editing: true), .held)
        XCTAssertTrue(AddFlow.noteRequired(editing: false))
        XCTAssertFalse(AddFlow.noteRequired(editing: true))
        // The line under the field: what it is for, the nudge after an empty Next, nothing on an edit with no note.
        XCTAssertEqual(AddFlow.noteHelp("", nudged: false, editing: false), AddFlowCopy.noteHelpEmpty)
        XCTAssertEqual(AddFlow.noteHelp("", nudged: true, editing: false), AddFlowCopy.noteNudge)
        XCTAssertEqual(AddFlow.noteHelp("  ", nudged: true, editing: false), AddFlowCopy.noteNudge)
        XCTAssertEqual(AddFlow.noteHelp("a", nudged: true, editing: false), AddFlowCopy.noteHelpFilled, "one character ends the nudge")
        XCTAssertNil(AddFlow.noteHelp("", nudged: false, editing: true))
        XCTAssertTrue(AddFlow.nudgeShows("", nudged: true))
        XCTAssertFalse(AddFlow.nudgeShows("a", nudged: true))
        XCTAssertFalse(AddFlow.nudgeShows("", nudged: false))
    }

    /// A new expense opens on page 1; an edit on its last page (page 3, or page 2 for Just me), filled in.
    func testEditOpensOnTheLastPageAndANewExpenseOnTheFirst() {
        XCTAssertEqual(AddFlow.opening(editing: false, justMe: false), .amount)
        XCTAssertEqual(AddFlow.opening(editing: false, justMe: true), .amount)
        XCTAssertEqual(AddFlow.opening(editing: true, justMe: false), .split)
        XCTAssertEqual(AddFlow.opening(editing: true, justMe: true), .details, "Just me's last page is page 2")
        XCTAssertEqual(AddFlow.left(.amount, editing: false), .cancel)
        XCTAssertEqual(AddFlow.left(.details, editing: false), .back)
        XCTAssertEqual(AddFlow.left(.split, editing: false), .back)
        XCTAssertEqual(AddFlow.left(.details, editing: true), .cancel, "an edit leaves unchanged from any page")
        XCTAssertFalse(AddFlow.finishes(editing: true))
        XCTAssertTrue(AddFlow.finishes(editing: false))
        XCTAssertEqual(AddFlow.addLabel(editing: true), AddFlowCopy.save)
        XCTAssertEqual(AddFlow.addLabel(editing: false), AddFlowCopy.add)
        // The screen opens there: its first page is the step model's opening, set as it is made.
        let screen = try? appSource("AddExpenseScreen.swift")
        XCTAssertTrue(screen?.contains("_step = State(initialValue: AddFlow.opening(editing: editing != nil, justMe: editing.map { $0.expense.expense.group == nil } ?? false))") == true)
    }

    /// Just me ends on page 2: two steps, no Split button, nothing after page 2. A group goes on to page 3.
    func testJustMeEndsOnPageTwo() {
        XCTAssertEqual(AddFlow.steps(justMe: true), 2)
        XCTAssertEqual(AddFlow.steps(justMe: false), 3)
        XCTAssertNil(AddFlow.forward(.details, justMe: true))
        XCTAssertEqual(AddFlow.forward(.details, justMe: false), .split)
        XCTAssertEqual(AddFlow.forward(.amount, justMe: true), .details)
        XCTAssertNil(AddFlow.forward(.split, justMe: false))
        XCTAssertFalse(AddFlow.showsSplitButton(justMe: true))
        XCTAssertTrue(AddFlow.showsSplitButton(justMe: false))
        XCTAssertEqual(AddFlow.back(.split), .details)
        XCTAssertEqual(AddFlow.back(.details), .amount)
        XCTAssertNil(AddFlow.back(.amount))
        XCTAssertEqual(AddFlow.stepLabel(.details, justMe: true), "2 of 2")
        XCTAssertEqual(AddFlow.stepLabel(.split, justMe: false), "3 of 3")
        XCTAssertEqual(AddFlow.stepLabel(.amount, justMe: false), "1 of 3")
        XCTAssertEqual(AddFlow.title(.details, editing: false), AddFlowCopy.titleDetails)
        XCTAssertEqual(AddFlow.title(.split, editing: true), AddFlowCopy.titleSplit)
        XCTAssertEqual(AddFlow.title(.amount, editing: true), AddFlowCopy.titleEdit)
    }

    /// The live split as the screen builds it (blanks as none), and core's answer.
    private func live(_ kind: Kind, exact: [String: String] = [:], percentage: [String: String] = [:]) -> Error? {
        let me = String(repeating: "a", count: 32), sam = String(repeating: "b", count: 32)
        do {
            let spec = try AmountEntry.spec(kind: kind, roster: [me, sam], payer: me, currency: "USD", blanksAsZero: true,
                                            name: { _ in "" }, exact: exact.mapKeys([me, sam]), percentage: percentage.mapKeys([me, sam]),
                                            shares: [:], adjustment: [:], lines: [], tax: "", tip: "", locale: us)
            _ = try ffiSplitCompute(totalMinor: 8_420, currencyCode: "USD", members: [me, sam], spec: spec)
            return nil
        } catch {
            return error
        }
    }

    /// Add waits while Exact does not add up (core's refusal), and goes once it does; Equal never holds it. D-267 (decision
    /// 387 (10)): a Percent row left blank is none on the live line, so core's PercentMismatch holds Add with core's line.
    func testExactHoldsAddUntilItAddsUp() throws {
        let short = live(.exact, exact: ["0": "40"])
        XCTAssertTrue(short is CoreError, "core refuses the short split")
        if case .ExactSumMismatch? = short as? CoreError {} else { XCTFail("\(String(describing: short))") }
        XCTAssertTrue(AddFlow.addHeld(short))
        let over = live(.exact, exact: ["0": "80", "1": "10"])
        XCTAssertTrue(AddFlow.addHeld(over))
        let even = live(.exact, exact: ["0": "44.20", "1": "40"])
        XCTAssertNil(even, "it adds up")
        XCTAssertFalse(AddFlow.addHeld(even))
        XCTAssertFalse(AddFlow.addHeld(live(.equal)), "Equal computes")
        XCTAssertTrue(AddFlow.addHeld(live(.percentage, percentage: ["0": "50", "1": "20"])), "a percentage short of 100")
        // The rough edge (decision 387 (10)): a blank Percent row is held, with core's own problem line.
        let blank = live(.percentage, percentage: ["0": "50"])
        XCTAssertTrue(AddFlow.addHeld(blank), "a blank Percent row holds Add")
        XCTAssertEqual(AddFlow.result(effect: nil, formatted: nil, payerIsYou: true, payerName: "You", problem: blank,
                                      money: { "\($0)" }, currency: "USD")?.label,
                       "The percentages add up to 50%. They need to make 100%.")
        XCTAssertFalse(AddFlow.addHeld(live(.percentage, percentage: ["0": "50", "1": "50"])), "it adds up")
        // Save still wants a whole number in each row (blanks are never read as none there).
        XCTAssertThrowsError(try AmountEntry.spec(kind: .percentage, roster: ["a", "b"], payer: "a", currency: "USD", blanksAsZero: false,
                                                  name: { _ in "" }, exact: [:], percentage: ["a": "50"], shares: [:], adjustment: [:],
                                                  lines: [], tax: "", tip: "", locale: us))
        // The negative: a refusal that is not about the split adding up (an amount not read) never holds Add; Save says it.
        XCTAssertFalse(AddFlow.addHeld(AmountEntry.Refusal(words: "Enter an amount like 12.50.")))
        XCTAssertFalse(AddFlow.addHeld(CoreError.InvalidInput("x")))
        XCTAssertFalse(AddFlow.addHeld(nil))
        // The result line says how far off, with core's amounts.
        let money = { (minor: Int64) in (try? ffiMoneyFormat(minorUnits: minor, currencyCode: "USD", locale: .enUs)) ?? "" }
        let left = try XCTUnwrap(AddFlow.result(effect: nil, formatted: nil, payerIsYou: true, payerName: "You", problem: short,
                                                money: money, currency: "USD"))
        XCTAssertEqual(left.label, AddFlowCopy.leftToShare)
        XCTAssertEqual(left.amount, money(4_420))
        XCTAssertEqual(left.tone, .warn)
        let too = try XCTUnwrap(AddFlow.result(effect: nil, formatted: nil, payerIsYou: true, payerName: "You", problem: over,
                                               money: money, currency: "USD"))
        XCTAssertEqual(too.label, AddFlowCopy.tooMuchBy)
        XCTAssertEqual(too.amount, money(580))
        // The screen holds Add on exactly that, for a group's expense.
        let screen = try appSource("AddExpenseScreen.swift")
        XCTAssertTrue(screen.contains("private var held: Bool { !justMe && AddFlow.addHeld(liveProblem) }"))
        XCTAssertTrue(screen.contains("private var canAdd: Bool { amountReady && !saved && (named != nil || justMe) && !held }"))
        XCTAssertEqual(count(screen, ".disabled(!canAdd)"), 3, "every Add and Save waits")
        XCTAssertTrue(screen.contains("if blanksAsZero && isBlank(text) { return IdBps(id: id, bps: 0) }"))
    }

    func testTheResultLineSaysWhatTheExpenseDoesForYou() {
        let money = { (minor: Int64) in "\(minor)" }
        XCTAssertEqual(AddFlow.result(effect: 6_315, formatted: "63.15", payerIsYou: true, payerName: "You", problem: nil, money: money, currency: "USD"),
                       AddResult(label: AddFlowCopy.getBack, amount: "63.15", tone: .get))
        XCTAssertEqual(AddFlow.result(effect: -2_105, formatted: "21.05", payerIsYou: false, payerName: "Sam Rivera", problem: nil, money: money, currency: "USD"),
                       AddResult(label: "You owe Sam", amount: "21.05", tone: .owe))
        // You paid and still come out behind (an adjustment): the words say nothing changes, the amount in the owe colour
        // (Android's twin). The sabotage run found this branch unpinned.
        XCTAssertEqual(AddFlow.result(effect: -500, formatted: "5.00", payerIsYou: true, payerName: "You", problem: nil, money: money, currency: "USD"),
                       AddResult(label: AddFlowCopy.nothingChanges, amount: "5.00", tone: .owe))
        XCTAssertEqual(AddFlow.result(effect: 0, formatted: "0.00", payerIsYou: true, payerName: "You", problem: nil, money: money, currency: "USD"),
                       AddResult(label: AddFlowCopy.nothingChanges, amount: nil, tone: .plain))
        XCTAssertNil(AddFlow.result(effect: nil, formatted: nil, payerIsYou: true, payerName: "You", problem: nil, money: money, currency: "USD"),
                     "nothing to say before core can compute")
    }

    // MARK: - When?

    /// Each pick is its core call: Today, Yesterday, a picked day's year, month and day.
    func testWhenChoicesMapToTheRightCoreCall() throws {
        XCTAssertEqual(AddFlow.whenChoice(.today, day: nil), .today)
        XCTAssertEqual(AddFlow.whenChoice(.yesterday, day: AddDay(year: 2026, month: 1, day: 1)), .yesterday)
        XCTAssertEqual(AddFlow.whenChoice(.day, day: AddDay(year: 2026, month: 11, day: 25)), .day(year: 2026, month: 11, day: 25))
        XCTAssertNil(AddFlow.whenChoice(.day, day: nil), "Pick a day needs a day")
        // In a fixed zone: Today is now, Yesterday a day earlier at the same time of day (goldens from Foundation, not core).
        let now = ms(2026, 12, 1, 20, 42, 5, zone: utc)
        XCTAssertEqual(try AddFlow.timestamp(.today, nowMs: now, zone: utc), now)
        XCTAssertEqual(try AddFlow.timestamp(.yesterday, nowMs: now, zone: utc), ms(2026, 11, 30, 20, 42, 5, zone: utc))
        XCTAssertEqual(try AddFlow.timestamp(.day(year: 2026, month: 11, day: 25), nowMs: now, zone: utc), ms(2026, 11, 25, 20, 42, 5, zone: utc))
        // A future day is never offered; core refuses one (the negative).
        XCTAssertFalse(AddFlow.dayOffered(AddDay(year: 2026, month: 12, day: 2), today: AddDay(year: 2026, month: 12, day: 1)))
        XCTAssertTrue(AddFlow.dayOffered(AddDay(year: 2026, month: 12, day: 1), today: AddDay(year: 2026, month: 12, day: 1)))
        XCTAssertFalse(AddFlow.dayOffered(AddDay(year: 2027, month: 1, day: 1), today: AddDay(year: 2026, month: 12, day: 31)))
        XCTAssertThrowsError(try AddFlow.timestamp(.day(year: 2026, month: 12, day: 2), nowMs: now, zone: utc)) { error in
            XCTAssertEqual(error as? WhenError, .FutureDay)
        }
        // The screen saves core's time on both paths.
        let save = try slice(try appSource("AddExpenseScreen.swift"), from: "    private func save() {", to: "\n    }\n")
        XCTAssertTrue(save.contains("guard let choice = AddFlow.whenChoice(whenPick, day: pickedDay) else { throw WhenError.InvalidDay }"))
        XCTAssertTrue(save.contains("whenMs = try AddFlow.timestamp(choice, nowMs: UInt64(Self.nowMs), zone: .current)"))  // D-267 fix wave: new only
    }

    /// Decision 377: across a daylight saving change the second call (the zone's offset at the first answer) keeps the
    /// local day; one call with today's offset alone lands on the day before (golden: Foundation's own zone rules).
    func testYesterdayKeepsItsDayAcrossADaylightSavingChange() throws {
        let ny = TimeZone(identifier: "America/New_York")!
        // 2026-03-08 is the US spring-forward Sunday; 00:30 on the 9th is EDT (-4), 00:30 on the 8th EST (-5).
        let now = ms(2026, 3, 9, 0, 30, zone: ny)
        let want = ms(2026, 3, 8, 0, 30, zone: ny)
        XCTAssertEqual(try AddFlow.timestamp(.yesterday, nowMs: now, zone: ny), want)
        let once = try ffiWhenTimestamp(choice: .yesterday, nowMs: now, offsetNowMinutes: -240, offsetTargetMinutes: -240)
        XCTAssertNotEqual(once, want, "one call alone is an hour off")
        XCTAssertEqual(AddDay.of(ms: Int64(once), zone: ny), AddDay(year: 2026, month: 3, day: 7))
        // No change between the days: one offset, the same answer as the plain day.
        let summer = ms(2026, 7, 9, 9, 0, zone: ny)
        XCTAssertEqual(try AddFlow.timestamp(.yesterday, nowMs: summer, zone: ny), ms(2026, 7, 8, 9, 0, zone: ny))
    }

    /// The day's words: the When? line, the card's chip, an edit's saved day (Today, Yesterday, or the day).
    func testADayIsSaidInTheLocale() {
        let nov25 = AddDay(year: 2026, month: 11, day: 25)
        XCTAssertEqual(AddFlow.dayLine(nov25, locale: us), "Wed, Nov 25")
        XCTAssertEqual(AddFlow.dayChip(nov25, locale: us), "Nov 25")
        XCTAssertEqual(AddFlow.whenChip(.today, day: nil, locale: us), AddFlowCopy.today)
        XCTAssertEqual(AddFlow.whenChip(.day, day: nov25, locale: us), "Nov 25")
        let now = Int64(ms(2026, 12, 1, 12, 0, zone: utc))
        XCTAssertEqual(AddFlow.savedDay(ms: now - 3_600_000, nowMs: now, zone: utc, locale: us), AddFlowCopy.today)
        XCTAssertEqual(AddFlow.savedDay(ms: now - 86_400_000, nowMs: now, zone: utc, locale: us), AddFlowCopy.yesterday)
        XCTAssertEqual(AddFlow.savedDay(ms: Int64(ms(2026, 11, 25, 9, 0, zone: utc)), nowMs: now, zone: utc, locale: us), "Wed, Nov 25")
        // Across a month and a year.
        XCTAssertEqual(AddDay(year: 2026, month: 1, day: 1).adding(days: -1), AddDay(year: 2025, month: 12, day: 31))
        XCTAssertEqual(AddMonth(year: 2026, month: 1).adding(months: -1), AddMonth(year: 2025, month: 12))
    }

    /// Pick a day's month: weeks from the locale's first day, every cell in a week of seven, the month's days in order.
    func testTheDayPickerLaysOutAMonth() {
        let nov = AddMonth(year: 2026, month: 11) // 1 November 2026 is a Sunday.
        let usWeeks = DayPicker.weeks(nov, locale: us)
        XCTAssertEqual(usWeeks[0][0], AddDay(year: 2026, month: 11, day: 1), "Sunday first: no lead")
        let ukWeeks = DayPicker.weeks(nov, locale: uk)
        XCTAssertEqual(ukWeeks[0].filter { $0 == nil }.count, 6, "Monday first: six blanks lead")
        XCTAssertEqual(ukWeeks[0][6], AddDay(year: 2026, month: 11, day: 1))
        for weeks in [usWeeks, ukWeeks] {
            XCTAssertTrue(weeks.allSatisfy { $0.count == 7 })
            XCTAssertEqual(weeks.flatMap { $0 }.compactMap { $0 }, (1...30).map { nov.day($0) })
        }
        XCTAssertEqual(DayPicker.weekdays(us), ["S", "M", "T", "W", "T", "F", "S"])
        XCTAssertEqual(DayPicker.weekdays(uk), ["M", "T", "W", "T", "F", "S", "S"])
        XCTAssertEqual(DayPicker.title(nov, locale: us), "November 2026")
        XCTAssertEqual(AddMonth(year: 2026, month: 2).length, 28)
        XCTAssertEqual(AddMonth(year: 2028, month: 2).length, 29)
    }

    // MARK: - Category

    /// The tiles: core's suggestion, then the recents, three at most; a pick from All categories leads; page 2 arrives
    /// with the suggestion chosen unless the person chose; a chosen tile tapped again clears it.
    func testTheCategoryTilesAndTheirChoice() {
        XCTAssertEqual(AddFlow.tiles(suggestion: "s", recents: ["r1", "r2"], picked: nil), ["s", "r1", "r2"])
        XCTAssertEqual(AddFlow.tiles(suggestion: nil, recents: ["r1", "r2"], picked: nil), ["r1", "r2"], "no suggestion: the recents")
        XCTAssertEqual(AddFlow.tiles(suggestion: "s", recents: ["s", "r2"], picked: nil), ["s", "r2"], "never twice")
        XCTAssertEqual(AddFlow.tiles(suggestion: "s", recents: ["r1", "r2"], picked: "p"), ["p", "s", "r1"], "a pick leads")
        XCTAssertEqual(AddFlow.tiles(suggestion: "s", recents: ["r1", "r2"], picked: "r1"), ["s", "r1", "r2"], "a pick already shown stays put")
        XCTAssertEqual(AddFlow.tiles(suggestion: nil, recents: [], picked: nil), [])
        XCTAssertEqual(AddFlow.tiles(suggestion: "s", recents: ["r1", "r2", "r3"], picked: nil), ["s", "r1", "r2"], "three at most")
        XCTAssertEqual(AddFlow.arriving(nil, picked: false, suggestion: "s"), "s", "arrives filled in")
        XCTAssertEqual(AddFlow.arriving("s1", picked: false, suggestion: "s2"), "s2", "a new note's suggestion replaces the old one")
        XCTAssertEqual(AddFlow.arriving("mine", picked: true, suggestion: "s"), "mine", "the person's choice stays")
        XCTAssertEqual(AddFlow.tap("x", current: nil), "x")
        XCTAssertNil(AddFlow.tap("x", current: "x"), "tapped again: no category")
        XCTAssertEqual(AddFlow.tap("y", current: "x"), "y")
    }

    /// Core suggests from the note (decision 378) and the recents come from the ledger, the suggestion left out.
    func testTheSuggestionAndTheRecentsAreCores() throws {
        let tree = CategoryLevels.tree
        let groceries = AddFlow.suggestion("Groceries at Trader Joe's", tree: tree)
        XCTAssertEqual(CategoryLevels.name(groceries, in: tree), "Groceries")
        XCTAssertNil(AddFlow.suggestion("", tree: tree), "nothing to suggest from")
        XCTAssertNil(AddFlow.suggestion("   ", tree: tree))
        let store = LedgerStore(path: dir.appendingPathComponent("v.db").path)
        let me = try store.setYourName("Asha").id
        let leaves = tree.categories.filter { $0.parent != nil && !$0.archived }
        let older = try XCTUnwrap(leaves.first { $0.id != groceries }).id
        let newer = try XCTUnwrap(leaves.last { $0.id != groceries && $0.id != older }).id
        _ = try store.appendExpense(JustMeExpense.dto(you: me, totalMinor: 1_000, currency: "USD", note: "a", category: older, nowMs: 1_000_000))
        _ = try store.appendExpense(JustMeExpense.dto(you: me, totalMinor: 1_000, currency: "USD", note: "b", category: groceries, nowMs: 2_000_000))
        _ = try store.appendExpense(JustMeExpense.dto(you: me, totalMinor: 1_000, currency: "USD", note: "c", category: newer, nowMs: 3_000_000))
        var pool = try store.projectedExpenses().expenses
        XCTAssertEqual(AddFlow.recents(pool, tree: tree, suggestion: groceries), [newer, older], "newest first, the suggestion out")
        // Two at most, whatever the ledger holds (the sabotage run found the limit unpinned with only two candidates).
        let third = try XCTUnwrap(leaves.first { ![groceries, older, newer].contains($0.id) }).id
        _ = try store.appendExpense(JustMeExpense.dto(you: me, totalMinor: 1_000, currency: "USD", note: "d", category: third, nowMs: 4_000_000))
        pool = try store.projectedExpenses().expenses
        XCTAssertEqual(AddFlow.recents(pool, tree: tree, suggestion: groceries), [third, newer], "the two newest")
        pool = Array(pool.filter { $0.category != third })
        XCTAssertEqual(AddFlow.tiles(suggestion: groceries, recents: AddFlow.recents(pool, tree: tree, suggestion: groceries), picked: nil),
                       [groceries, newer, older].compactMap { $0 })
        // The screen reads the recents with the ledger (a new expense, an edit) and again at each Next and Add another,
        // so an edit's page 2 shows them beside its category, as Android's does.
        let screen = try appSource("AddExpenseScreen.swift")
        XCTAssertEqual(count(screen, "recents = AddFlow.recents(recentPool, tree: categoryTree, suggestion: suggestion)"), 3)
        XCTAssertEqual(count(screen, "recents = AddFlow.recents(recentPool, tree: categoryTree, suggestion: nil)"), 1)
    }

    // MARK: - The split

    /// Decision 359's control: Equal, Exact, Shares, then More holding Percent, Adjust, Items and Payer only. Shares
    /// starts at one share each, and a person brought back into Shares starts at one (decision 387 (10), (11)).
    func testTheSplitControlAndMore() {
        XCTAssertEqual(SplitChip.allCases.map(\.label), ["Equal", "Exact", "Shares", "More"])
        XCTAssertEqual(AddFlow.moreKinds.map(\.0), ["Percent", "Adjust", "Items", "Payer only"])
        XCTAssertEqual(AddFlow.moreKinds.map(\.1), [.percentage, .adjustment, .itemised, .payerOnly])
        XCTAssertEqual(AddFlow.chip(.equal), .equal)
        XCTAssertEqual(AddFlow.chip(.exact), .exact)
        XCTAssertEqual(AddFlow.chip(.shares), .shares)
        for more: Kind in [.percentage, .adjustment, .itemised, .payerOnly] {
            XCTAssertEqual(AddFlow.chip(more), .more)
            XCTAssertNotNil(AddFlow.moreLabel(more))
        }
        XCTAssertNil(AddFlow.moreLabel(.exact))
        XCTAssertNil(AddFlow.pick(.more, .equal), "More opens its page")
        XCTAssertEqual(AddFlow.pick(.exact, .shares), .exact)
        XCTAssertEqual(AddFlow.pick(.equal, .exact), .equal)
        XCTAssertFalse(AddFlow.freshEntries(.exact, current: .exact), "the kind already chosen keeps its entries")
        XCTAssertTrue(AddFlow.freshEntries(.exact, current: .shares))
        XCTAssertEqual(AddFlow.startShares(["a", "b"]), ["a": "1", "b": "1"], "Shares starts at one each")
        XCTAssertEqual(AddFlow.pickMore("Percent", .percentage), .percentage)
        XCTAssertEqual(AddFlow.pickMore("Payer only", .percentage), .payerOnly)
        // Brought back into Shares: one share, never blank; a weight kept; any other kind untouched.
        XCTAssertEqual(AddFlow.sharesBroughtBack("c", kind: .shares, entries: ["a": "2"]), ["a": "2", "c": "1"])
        XCTAssertEqual(AddFlow.sharesBroughtBack("c", kind: .shares, entries: ["c": " "]), ["c": "1"])
        XCTAssertEqual(AddFlow.sharesBroughtBack("a", kind: .shares, entries: ["a": "2"]), ["a": "2"])
        XCTAssertEqual(AddFlow.sharesBroughtBack("c", kind: .exact, entries: [:]), [:])
        // The screen wires both: a newly chosen Shares starts at one each, a tap back in and a new payer start at one.
        let screen = (try? appSource("AddExpenseScreen.swift")) ?? ""
        XCTAssertTrue(screen.contains("case .shares: shareEntries = AddFlow.startShares(participants)"))
        XCTAssertTrue(screen.contains("if participants.contains(id) { shareEntries = AddFlow.sharesBroughtBack(id, kind: kind, entries: shareEntries) }"))
        XCTAssertTrue(screen.contains("shareEntries = AddFlow.sharesBroughtBack(member.id, kind: kind, entries: shareEntries)"))
    }

    /// Who's in: a tap leaves someone out or brings them back; whoever paid stays in, and so does the last one in.
    func testWhosInKeepsThePayerAndTheLastOne() {
        let all: Set<String> = ["you", "sam", "luna"]
        XCTAssertEqual(AddFlow.toggle("sam", participants: all, payer: "you"), ["you", "luna"])
        XCTAssertEqual(AddFlow.toggle("sam", participants: ["you", "luna"], payer: "you"), all)
        XCTAssertEqual(AddFlow.toggle("you", participants: all, payer: "you"), all, "the payer stays in")
        XCTAssertEqual(AddFlow.toggle("sam", participants: ["sam"], payer: "you"), ["sam"], "the last one in stays")
        XCTAssertEqual(AddFlow.withPayer("sam", participants: ["you"]), ["you", "sam"])
        XCTAssertEqual(AddFlow.status("you", payer: "you", participants: all), AddFlowCopy.paid)
        XCTAssertEqual(AddFlow.status("sam", payer: "you", participants: all), AddFlowCopy.in)
        XCTAssertEqual(AddFlow.status("theo", payer: "you", participants: all), AddFlowCopy.leftOut)
    }

    /// How it was split, in the page 2 buttons and the finish line (the prototype's words).
    func testHowItWasSplitIsSaidTheSameEverywhere() {
        XCTAssertEqual(AddFlow.how(justMe: false, kind: .equal, inCount: 4, everyone: 4), "split equally")
        XCTAssertEqual(AddFlow.how(justMe: false, kind: .equal, inCount: 3, everyone: 4), "split 3 ways")
        XCTAssertEqual(AddFlow.how(justMe: false, kind: .equal, inCount: 1, everyone: 4), "only you")
        XCTAssertEqual(AddFlow.how(justMe: true, kind: .equal, inCount: 1, everyone: 1), "Just me")
        XCTAssertEqual(AddFlow.how(justMe: false, kind: .exact, inCount: 4, everyone: 4), "exact amounts")
        XCTAssertEqual(AddFlow.how(justMe: false, kind: .shares, inCount: 4, everyone: 4), "by shares")
        XCTAssertEqual(AddFlow.how(justMe: false, kind: .percentage, inCount: 4, everyone: 4), "by percent")
        XCTAssertEqual(AddFlow.how(justMe: false, kind: .adjustment, inCount: 4, everyone: 4), "by adjustment")
        XCTAssertEqual(AddFlow.how(justMe: false, kind: .itemised, inCount: 4, everyone: 4), "by items")
        XCTAssertEqual(AddFlow.how(justMe: false, kind: .payerOnly, inCount: 4, everyone: 4), "payer only")
        XCTAssertEqual(AddFlow.splitSub(kind: .equal, inCount: 4, everyone: 4), "equally with 4")
        XCTAssertEqual(AddFlow.splitSub(kind: .equal, inCount: 3, everyone: 4), "split 3 ways")
        XCTAssertEqual(AddFlow.splitSub(kind: .equal, inCount: 1, everyone: 1), "only you", "a group of one: never \"equally with 1\"")
        XCTAssertEqual(AddFlow.addSub(payerName: "Asha Rao", payerIsYou: true, kind: .equal, inCount: 4, everyone: 4), "You paid, split equally")
        XCTAssertEqual(AddFlow.addSub(payerName: "Sam Rivera", payerIsYou: false, kind: .exact, inCount: 4, everyone: 4), "Sam paid, exact amounts")
        XCTAssertEqual(AddFlow.finishHow(justMe: false, kind: .equal, inCount: 4), "split 4 ways", "the finish names the count")
        XCTAssertEqual(AddFlow.finishHow(justMe: true, kind: .equal, inCount: 0), "Just me")
        XCTAssertEqual(AddFlow.finishParts(amount: "$84.20", category: "Groceries", how: "split 4 ways"), ["$84.20", "Groceries", "split 4 ways"])
        XCTAssertEqual(AddFlow.finishParts(amount: "$84.20", category: nil, how: "Just me"), ["$84.20", "Just me"], "no category, left out")
        XCTAssertEqual(AddFlowCopy.finishSub("Groceries at Trader Joe's", "Brooklyn apartment"), "Groceries at Trader Joe's in Brooklyn apartment")
        XCTAssertEqual(AddFlowCopy.finishSub("", "Just me"), "In Just me")
        XCTAssertEqual(AddFlow.firstName("Sam Rivera"), "Sam")
        XCTAssertEqual(AddFlow.firstName("  Luna  "), "Luna")
    }

    // MARK: - The words and the measures (the source of Android's twin tables)

    /// The prototype's words, verbatim; no dash in any (the em dash gate).
    func testTheCopyTableIsThePrototypes() {
        XCTAssertEqual(AddFlowCopy.ask, "How much we talking?")
        XCTAssertEqual(AddFlowCopy.notePlaceholder, "What was it for?")
        XCTAssertEqual(AddFlowCopy.noteNudge, "Add a few words, like \u{201C}Groceries at Trader Joe\u{2019}s\u{201D}, so you can find it later.")
        XCTAssertEqual(AddFlowCopy.noteHelpEmpty, "Needed: it is how you find this later.")
        XCTAssertEqual(AddFlowCopy.noteHelpFilled, "Suggestions on the next page come from this, on your phone.")
        XCTAssertEqual(AddFlowCopy.fromYourNote, "from your note")
        XCTAssertEqual(AddFlowCopy.allCategories, "All categories")
        XCTAssertEqual(WhenPick.allCases.map(\.label), ["Today", "Yesterday", "Pick a day"])
        XCTAssertEqual(AddFlowCopy.newGroupDetail, "Name it now, add people later")
        XCTAssertEqual(AddFlowCopy.groupNamePlaceholder, "Group name, like Ski weekend")
        XCTAssertEqual(AddFlowCopy.createAndUse, "Create and use")
        XCTAssertEqual(AddFlowCopy.whosIn, "Who's in")
        XCTAssertEqual(AddFlowCopy.tapToLeaveOut, "Tap to leave someone out")
        XCTAssertEqual(AddFlowCopy.leftToShare, "Left to share out")
        XCTAssertEqual(AddFlowCopy.added, "Added")
        XCTAssertEqual(AddFlowCopy.goToBalance, "Go to Balance")
        XCTAssertEqual(AddFlowCopy.addAnother, "Add another")
        XCTAssertEqual(AddFlowCopy.equallyWith(4), "equally with 4")
        XCTAssertEqual(AddFlowCopy.stepOf(2, 3), "2 of 3")
        XCTAssertEqual(AddStep.allCases.map { AddFlow.title($0, editing: false) }, ["New expense", "Details", "Split"])
        XCTAssertGreaterThanOrEqual(AddFlowCopy.all.count, 60, "the table holds the words")
        for words in AddFlowCopy.all {
            XCTAssertFalse(words.contains("\u{2014}") || words.contains("\u{2013}"), "no dash in \(words)")
            XCTAssertEqual(words.trimmingCharacters(in: .whitespaces), words, "no stray space in \(words)")
        }
        XCTAssertEqual(DayPicker.previous, "Previous month")
        XCTAssertEqual(DayPicker.next, "Next month")
    }

    /// The measures and timings Android takes in dp: the prototype's numbers, the shared scale where it has the size.
    func testTheLookTableIsThePrototypes() {
        XCTAssertEqual(AddFlowLook.askSize, TypeScale.displayName)
        XCTAssertEqual(AddFlowLook.bigAmount, 68)
        XCTAssertEqual(AddFlowLook.cardAmount, 30)
        XCTAssertEqual(AddFlowLook.noteSize, 17)
        XCTAssertEqual(AddFlowLook.segmentSize, TypeScale.segment)
        XCTAssertEqual(AddFlowLook.tileSize, TypeScale.footnote)
        XCTAssertEqual(AddFlowLook.sectionSize, TypeScale.prose)
        XCTAssertEqual(AddFlowLook.finishTitle, TypeScale.lockTitle)
        XCTAssertEqual(AddFlowLook.tilePadH, 2)
        XCTAssertEqual(AddFlowLook.amountTravelMs, 520)
        XCTAssertEqual(AddFlowLook.travelEase, [0.16, 1.0, 0.3, 1.0])
        XCTAssertEqual(AddFlowLook.shakeMs, 360)
        XCTAssertEqual(AddFlowLook.addWeight / AddFlowLook.splitWeight, 1.25)
        // The shake goes through the prototype's keyframes and rests at zero.
        XCTAssertEqual(AddFlowLook.shake(0), 0)
        XCTAssertEqual(AddFlowLook.shake(0.2), -6, accuracy: 1e-9)
        XCTAssertEqual(AddFlowLook.shake(0.45), 5, accuracy: 1e-9)
        XCTAssertEqual(AddFlowLook.shake(0.7), -3, accuracy: 1e-9)
        XCTAssertEqual(AddFlowLook.shake(1), 0)
        XCTAssertEqual(AddFlowLook.shake(0.325), -0.5, accuracy: 1e-9)
        // A button's second line: the label's colour at .75, padded 12 a side and 8 above and below (Android's
        // `SUB_ALPHA` and `SubPadding`).
        XCTAssertEqual(ActionWords<EmptyView>.subAlpha, 0.75)
        XCTAssertEqual(ActionWords<EmptyView>.subPadH, 12)
        XCTAssertEqual(ActionWords<EmptyView>.subPadV, 8)
    }

    // MARK: - Widths: every fixed-width row fits the narrowest phones in every theme

    private let slack: CGFloat = 2

    private func width(_ text: String, face: TypeRole.Face, weight: CGFloat, size: CGFloat, tracking: CGFloat = 0) -> CGFloat {
        let font = TypeRole.base(face, size: size, weight: weight, tabular: false)
        return NSAttributedString(string: text, attributes: [.font: font, .kern: tracking * size]).size().width
    }

    /// D-267: When? and the split control, a category tile with every live leaf of the bundled tree, "from your note", and
    /// page 2's two buttons (each label, every fixed second line), in every theme on a 375 pt iPhone and a 360 dp Android
    /// phone at the default text size, `slack` in hand. Android's twin measures the same rows on the same fonts.
    func testEveryFixedRowOfTheAddFlowFitsTheNarrowestPhones() {
        var measured = 0
        for theme in AppTheme.allCases {
            let body = TypeRole.face(.body, theme: theme)
            let label = TypeRole.face(.label, theme: theme)
            for phone: CGFloat in [375, 360] {
                let page = phone - 40
                func segmentRoom(_ n: Int) -> CGFloat { (page - 6 - 3 * CGFloat(n - 1)) / CGFloat(n) - 12 }
                for options in [WhenPick.allCases.map(\.label), SplitChip.allCases.map(\.label)] {
                    let room = segmentRoom(options.count) - slack
                    for o in options {
                        let w = width(o, face: body, weight: 500, size: AddFlowLook.segmentSize)
                        XCTAssertLessThanOrEqual(w, room, "\(theme) \(phone) segment \(o)")
                        measured += 1
                    }
                }
                let tile = (page - 2 * AddFlowLook.tileGap) / 3 - 2 * AddFlowLook.tilePadH - slack
                for leaf in CategoryLevels.tree.categories where leaf.parent != nil && !leaf.archived {
                    let lines = GreedyWrap.lines(leaf.name, width: tile) { self.width($0, face: body, weight: 500, size: AddFlowLook.tileSize) }
                    XCTAssertTrue(lines.count <= 2 && lines.allSatisfy { width($0, face: body, weight: 500, size: AddFlowLook.tileSize) <= tile },
                                  "\(theme) \(phone) tile \(leaf.name): \(lines) in \(tile)")
                    measured += 1
                }
                XCTAssertLessThanOrEqual(width(AddFlowCopy.fromYourNote, face: body, weight: 500, size: AddFlowLook.whySize), tile)
                // Page 2's two buttons, 1 : 1.25 with 10 between, padded 12 a side.
                let bar = phone - 40 - AddFlowLook.barGap
                let pad = 2 * ActionWords<EmptyView>.subPadH
                let total = AddFlowLook.splitWeight + AddFlowLook.addWeight
                let splitRoom = bar * AddFlowLook.splitWeight / total - pad - slack
                let addRoom = bar * AddFlowLook.addWeight / total - pad - slack
                let outlined = ButtonLook.of(theme) == .outlined
                func labelWidth(_ text: String) -> CGFloat {
                    outlined ? width(text.uppercased(), face: label, weight: 600, size: 17, tracking: 0.08) : width(text, face: label, weight: 600, size: 17)
                }
                XCTAssertLessThanOrEqual(labelWidth(AddFlowCopy.split), splitRoom, "\(theme) \(phone) Split")
                XCTAssertLessThanOrEqual(labelWidth(AddFlowCopy.add), addRoom, "\(theme) \(phone) Add expense")
                XCTAssertLessThanOrEqual(labelWidth(AddFlowCopy.save), addRoom, "\(theme) \(phone) Save changes")
                for kind in Kind.allCases {
                    for inCount in [1, 9, 12] {
                        let s = AddFlow.splitSub(kind: kind, inCount: inCount, everyone: 12)
                        let a = AddFlow.addSub(payerName: "You", payerIsYou: true, kind: kind, inCount: inCount, everyone: 12)
                        XCTAssertLessThanOrEqual(width(s, face: body, weight: 400, size: AddFlowLook.subSize), splitRoom, "\(theme) \(phone) '\(s)'")
                        XCTAssertLessThanOrEqual(width(a, face: body, weight: 400, size: AddFlowLook.subSize), addRoom, "\(theme) \(phone) '\(a)'")
                        measured += 2
                    }
                }
            }
        }
        XCTAssertGreaterThan(measured, 200, "the table is not empty: \(measured)")
        // The negative: the instrument sees a wrap (the widest When? word does not fit a segment of eight).
        XCTAssertGreaterThan(width("Yesterday", face: .sans, weight: 500, size: AddFlowLook.segmentSize), (320 - 6 - 21) / 8 - 12 - slack)
    }

    // MARK: - The screen's guards

    /// Every write goes through the store, which runs core's money check and the note bound first (CLAUDE.md 10); a new
    /// expense's When? is its timestamp, core's, on both paths; the screen never writes the vault itself.
    func testTheSaveWritesThroughTheStoreWithCoresTime() throws {
        let t = try appSource("AddExpenseScreen.swift")
        let save = try slice(t, from: "    private func save() {", to: "\n    }\n")
        XCTAssertTrue(save.contains("timestampMs: whenMs,"), "a group's expense at that time")
        // D-267 fix wave: only a new expense asks core for its time (an edit never computes one, nor fails on one).
        XCTAssertTrue(save.contains("if editing == nil {\n                guard let choice = AddFlow.whenChoice(whenPick, day: pickedDay) else { throw WhenError.InvalidDay }\n                whenMs = try AddFlow.timestamp("))
        XCTAssertEqual(count(save, "AddFlow.timestamp("), 1, "one call to core's When?")
        XCTAssertTrue(save.contains("try saveJustMe(total: total, whenMs: whenMs)"))
        let justMe = try slice(t, from: "    private func saveJustMe(total: Int64, whenMs: UInt64) throws {", to: "\n    }\n")
        XCTAssertTrue(justMe.contains("note: note.isEmpty ? nil : note, category: selectedCategoryID,\n                                                         nowMs: whenMs))"),
                      "Just me's at that time")
        XCTAssertEqual(count(save, ".appendExpense(") + count(justMe, ".appendExpense("), 2, "two appends, both the store's")
        for raw in ["kvSet(", "putRecord(", "openVault(", "VaultGate.open("] { XCTAssertFalse(t.contains(raw), "the screen writes the vault: \(raw)") }
        let append = try slice(try appSource("LedgerStore.swift"), from: "    func appendExpense(", to: "\n    }\n")
        let check = try XCTUnwrap(append.range(of: "try ffiCheckExpense("))
        let note = try XCTUnwrap(append.range(of: "try NoteLimit.check(expense.note)"))
        let write = try XCTUnwrap(append.range(of: "vault.kvSet("))
        XCTAssertLessThan(check.lowerBound, write.lowerBound, "the store checks first")
        XCTAssertLessThan(note.lowerBound, write.lowerBound, "and the note bound")
        // An edit keeps its date: no timestamp goes into the revision (decision 367).
        let revision = try slice(try appSource("ExpenseEditing.swift"), from: "    static func revision(", to: "\n    }\n")
        XCTAssertFalse(revision.lowercased().contains("timestamp"), "a revision carries no date")
    }

    /// The finish is the app's done check (a moment: still under Reduce Motion and Less motion, D-239), then "Added", the
    /// line and the two actions; an edit saves and closes with its toast instead, and a new expense posts no toast.
    func testTheFinishIsTheAppsDoneCheck() throws {
        let t = try appSource("AddExpenseScreen.swift")
        let finish = try slice(t, from: "private struct AddFinish: View {", to: "\n}\n")
        XCTAssertTrue(finish.contains("DoneCheck(.screen)"))
        let order = ["DoneCheck(.screen)", "AddFlowCopy.added", "Text(verbatim: AddFlowCopy.goToBalance) }\n                        .buttonStyle(PrimaryButtonStyle())",
                     "Text(verbatim: AddFlowCopy.addAnother) }\n                        .buttonStyle(SecondaryButtonStyle())"]
        var last = finish.startIndex
        for piece in order {
            let found = try XCTUnwrap(finish.range(of: piece, range: last..<finish.endIndex), piece)
            last = found.upperBound
        }
        let check = try slice(try appSource("DoneMoments.swift"), from: "struct DoneCheck: View {", to: "\n}\n")
        XCTAssertTrue(check.contains("let tick = MotionClock.momentTicks(reduceMotion: reduceMotion, active: phase == .active)"), "the check is a moment")
        XCTAssertEqual(count(t, "DoneCenter.shared.post(DoneMoments.expense(edited: true"), 2, "an edit posts its toast and closes (a group's, Just me's)")
        XCTAssertEqual(count(t, "DoneMoments.expense(edited: false"), 0, "a new expense posts no toast: the finish says it")
        XCTAssertEqual(count(t, "showFinish(total: total)"), 2, "a new expense ends on the finish (a group's, Just me's)")
        XCTAssertTrue(t.contains("AddFinish(words: finish, onBalance: { if let onSaved { onSaved() } else { dismiss() } }, onAnother: { again() })"),
                      "Go to Balance is onSaved")
        // The shell: the finish's Go to Balance is the old onSaved, and a new expense tells Balance at once.
        let shell = try appSource("HomeShell.swift")
        XCTAssertTrue(shell.contains("}, onAdded: { SyncStatus.shared.changed() }, onCancel: { adding = false },"))
    }

    /// The one motion moment, the shake and the pages pass the door: a cut under Reduce Motion and Less motion. Page 1 to
    /// page 2 is a cut (the amount's travel is the move); the others push and go back.
    func testTheMotionPassesTheDoor() throws {
        let t = try appSource("AddExpenseScreen.swift")
        XCTAssertTrue(t.contains(".animation(ChangeMotion.animation(.page, reduced: reduceMotion || move == .cut), value: step)"))
        XCTAssertTrue(t.contains(".animation(reduceMotion ? nil : Self.travelAnimation, value: trips)"))
        XCTAssertTrue(t.contains(".animation(reduceMotion ? nil : Self.shakeAnimation) { $0.modifier(ShakeOffset(progress: Double(shakes))) }"))
        XCTAssertTrue(t.contains("travelling = !reduceMotion"), "no travel when motion is reduced")
        XCTAssertEqual(count(t, "@Environment(\\.motionReduced) private var reduceMotion"), 1, "one door")
        XCTAssertFalse(t.contains("withAnimation"), "nothing animates behind the door")
        XCTAssertEqual(AddFlow.pageMove(from: .amount, to: .details), .cut, "page 1 to 2: the amount's travel is the move")
        XCTAssertEqual(AddFlow.pageMove(from: .details, to: .split), .push)
        XCTAssertEqual(AddFlow.pageMove(from: .split, to: .details), .back)
        XCTAssertEqual(AddFlow.pageMove(from: .details, to: .amount), .back)
        XCTAssertEqual(AddFlow.pageMove(from: .amount, to: .split), .push)
        XCTAssertEqual(AddFlow.pageMove(from: .split, to: .split), .cut)
        XCTAssertTrue(t.contains(".opacity(shown == .details && travelling ? 0 : 1)"), "the card's amount waits while the copy travels")
        XCTAssertEqual(count(t, "trips += 1"), 1, "one Next is one trip")
        // The trip ends once its time has run, so the card's own amount shows again (the look found it hidden for good).
        let trip = try slice(t, from: "        .task(id: trips) {", to: "\n        }\n")
        XCTAssertTrue(trip.contains("try? await Task.sleep(for: .milliseconds(AddFlowLook.amountTravelMs))"))
        XCTAssertTrue(trip.contains("travelling = false"))
        // The curves are the table's.
        XCTAssertTrue(t.contains("return .timingCurve(e[0], e[1], e[2], e[3], duration: Double(AddFlowLook.amountTravelMs) / 1000)"))
        XCTAssertTrue(t.contains("return .timingCurve(e[0], e[1], e[2], e[3], duration: Double(AddFlowLook.shakeMs) / 1000)"))
    }

    /// The note field takes no more than core does, and the amount is read by core with the phone's mark; every amount
    /// drawn is core's.
    func testTheFieldsKeepCoresRules() throws {
        let t = try appSource("AddExpenseScreen.swift")
        XCTAssertTrue(t.contains("let capped = NoteLimit.capped(typed)\n                        if capped != typed { note = capped }"))
        XCTAssertTrue(t.contains("private var amountMinor: Int64? { AmountEntry.minor(amountText, currency: currency) }"))
        XCTAssertTrue(t.contains(".keyboardType(.decimalPad)\n                .focused($amountFocused)"))
        XCTAssertTrue(t.contains(".textInputAutocapitalization(.sentences)\n                    .submitLabel(.next)"), "the note brings the letter keyboard")
        XCTAssertTrue(t.contains("private var cardAmount: String { money(amountMinor ?? 0, currency) }"), "every amount drawn is core's")
        XCTAssertTrue(t.contains("(try? ffiMoneyFormat(minorUnits: minor, currencyCode: code, locale: AppLocale.current)) ?? Placeholder.none"))
        XCTAssertTrue(t.contains("let total = try AmountEntry.parse(amountText, currency: currency)"), "Save reads through core's typed parser")
    }

    // MARK: - D-267 fix wave: the twin review's findings

    /// A page change takes the next tap on the bar's actions only once it has settled (the travel's 520 ms), so a quick
    /// second tap on Next or Split never lands on the next page's Add (both phones; Android's twin).
    func testAQuickSecondTapNeverLandsOnTheNextPagesAdd() throws {
        XCTAssertEqual(AddFlowLook.pageSettleMs, 520)
        XCTAssertFalse(AddFlow.takesTap(sinceChangeMs: 0), "the tap right after a page change")
        XCTAssertFalse(AddFlow.takesTap(sinceChangeMs: Int64(AddFlowLook.pageSettleMs) - 1))
        XCTAssertTrue(AddFlow.takesTap(sinceChangeMs: Int64(AddFlowLook.pageSettleMs)), "once settled")
        XCTAssertTrue(AddFlow.takesTap(sinceChangeMs: 60_000), "an edit opened long ago")
        let t = try appSource("AddExpenseScreen.swift")
        let goTo = try slice(t, from: "    private func goTo(_ next: AddStep, then: (() -> Void)? = nil) {", to: "\n    }\n")
        XCTAssertTrue(goTo.contains("pageChangedAt = Self.uptimeMs"), "every page change is timed")
        XCTAssertTrue(t.contains("if AddFlow.takesTap(sinceChangeMs: Self.uptimeMs - pageChangedAt) { action() }"))
        let bar = try slice(t, from: "    private func actions(_ step: AddStep) -> some View {", to: "\n    }\n")
        XCTAssertTrue(bar.contains("Button { settled { next() } }"), "Next")
        XCTAssertTrue(bar.contains("Button { settled { goTo(.split) } }"), "Split")
        XCTAssertEqual(count(bar, "Button { settled { save() } }"), 3, "every Add and Save")
        XCTAssertFalse(bar.contains("Button { save() }"), "no bare save in the bar")
    }

    /// Page 2 shows why Add is held: the same problem line page 3 shows, over the two buttons; nothing when it is not held,
    /// and never a line that is not a problem. Add's VoiceOver hint is one twin string with Android's TalkBack hint.
    func testPageTwoSaysWhyAddIsHeldAndAddHasItsHint() throws {
        let warn = AddResult(label: AddFlowCopy.leftToShare, amount: "$5.00", tone: .warn)
        XCTAssertEqual(AddFlow.heldReason(held: true, result: warn), warn)
        XCTAssertNil(AddFlow.heldReason(held: false, result: warn), "not held")
        XCTAssertNil(AddFlow.heldReason(held: true, result: nil), "no line")
        XCTAssertNil(AddFlow.heldReason(held: true, result: AddResult(label: AddFlowCopy.getBack, amount: "$1.00", tone: .get)),
                     "never a line that is not a problem")
        let t = try appSource("AddExpenseScreen.swift")
        XCTAssertTrue(t.contains("if let reason = AddFlow.heldReason(held: held, result: resultLine) { ResultLine(result: reason) }"))
        XCTAssertTrue(t.contains("if let resultLine { ResultLine(result: resultLine) }"), "page 3 draws the same line")
        XCTAssertEqual(AddFlow.addHint(editing: false), "Records this expense in your ledger. It does not move money.")
        XCTAssertEqual(AddFlow.addHint(editing: true), "Records this change in your ledger. The earlier version is kept.")
        XCTAssertTrue(t.contains("private var saveHint: String { AddFlow.addHint(editing: editing != nil) }"))
        XCTAssertEqual(count(t, ".accessibilityHint(saveHint)"), 3, "every Add and Save carries it")
        XCTAssertEqual(AddFlow.spoken(warn), "Left to share out, $5.00")
        XCTAssertEqual(AddFlow.spoken(AddResult(label: AddFlowCopy.nothingChanges, amount: nil, tone: .plain)), AddFlowCopy.nothingChanges)
    }

    /// Screen readers: a category tile is a selected button on both phones; the help line and the result line are announced
    /// politely when they change, as Android's live regions announce the same two lines.
    func testBothPhonesReadTheTilesAndLinesAlike() throws {
        let t = try appSource("AddExpenseScreen.swift")
        let tile = try slice(t, from: "private struct CategoryTile: View {", to: "\n}\n")
        XCTAssertTrue(tile.contains(".accessibilityAddTraits(chosen ? [.isButton, .isSelected] : .isButton)"))
        XCTAssertTrue(t.contains(".onChange(of: AddFlow.noteHelp(note, nudged: nudged, editing: editingMode)) { _, help in\n            if step == .amount, let help { Self.announce(help) }"))
        XCTAssertTrue(t.contains("Self.announce(AddFlow.spoken(line))"))
        XCTAssertTrue(t.contains("spoken.accessibilitySpeechAnnouncementPriority = .low"))
    }

    /// At the largest text sizes the card's amount (to 0.5) and a two-line button's label (to 0.6) shrink to fit, never
    /// cut, on both phones; the back chevron is the label colour, as Android's and D-217's bar chevron.
    func testLargeTextShrinksAmountsAndLabelsAndTheChevronIsTheLabelColour() throws {
        XCTAssertEqual(AddFlowLook.cardAmountMinScale, 0.5)
        XCTAssertEqual(AddFlowLook.segmentMinScale, 0.6)
        let t = try appSource("AddExpenseScreen.swift")
        XCTAssertTrue(t.contains(".minimumScaleFactor(AddFlowLook.cardAmountMinScale)"))
        XCTAssertTrue(try appSource("DesignTokens.swift").contains("label.lineLimit(1).minimumScaleFactor(AddFlowLook.segmentMinScale)"))
        XCTAssertTrue(t.contains("LucideIcon(glyph: .chevronLeft, size: 22)\n                    .foregroundStyle(Tokens.text)"))
        XCTAssertFalse(try slice(t, from: "    private var leftControl: some View {", to: "\n    }\n").contains("groundAccent"))
    }

    // MARK: - A whole new expense, through the real store

    /// Amount, note, Next, Add saves: page 2 arrives filled in (core's category from the note, today's group, When?), and
    /// the expense is stored with Yesterday's time and the suggested category (decision 379).
    func testAmountNoteNextAddSaves() throws {
        let store = LedgerStore(path: dir.appendingPathComponent("v.db").path)
        _ = try store.setYourName("Asha")
        let group = try store.createGroup(name: "Brooklyn apartment", settlementCurrency: "USD", people: ["Sam Rivera", "Luna Park"])
        let note = "Groceries at Trader Joe's"
        let amount = try XCTUnwrap(AmountEntry.minor("84.20", currency: "USD", locale: us))
        XCTAssertEqual(AddFlow.next(amountReady: amount > 0, note: note, editing: false), .go)
        let tree = CategoryLevels.tree
        let category = AddFlow.arriving(nil, picked: false, suggestion: AddFlow.suggestion(note, tree: tree))
        XCTAssertEqual(CategoryLevels.name(category, in: tree), "Groceries")
        let now = ms(2026, 12, 1, 20, 0, zone: utc)
        let whenMs = try AddFlow.timestamp(try XCTUnwrap(AddFlow.whenChoice(.yesterday, day: nil)), nowMs: now, zone: utc)
        let roster = group.group.members.sorted()
        let spec = try AmountEntry.spec(kind: .equal, roster: roster, payer: group.selfId, currency: "USD", blanksAsZero: false,
                                        name: { _ in "" }, exact: [:], percentage: [:], shares: [:], adjustment: [:], lines: [],
                                        tax: "", tip: "", locale: us)
        let shares = try ffiSplitCompute(totalMinor: amount, currencyCode: "USD", members: roster, spec: spec)
        _ = try store.appendExpense(LedgerStore.ExpenseDTO(
            payer: group.selfId, paidMinor: amount, currencyCode: "USD", group: group.group.id, conversion: nil,
            shares: shares.map { .init(id: $0.id, amountMinor: $0.minorUnits) }, note: note, timestampMs: whenMs,
            category: category, addedBy: group.selfId))
        let saved = try XCTUnwrap(try store.projectedExpenses().expenses.first)
        XCTAssertEqual(saved.timestampMs, whenMs)
        XCTAssertEqual(saved.timestampMs, ms(2026, 11, 30, 20, 0, zone: utc))
        XCTAssertEqual(saved.category, category)
        XCTAssertEqual(saved.expense.paidMinor, 8_420)
        XCTAssertEqual(saved.expense.shares.count, 3, "core split it three ways")
        // The finish line, from core's amount.
        let parts = AddFlow.finishParts(amount: try ffiMoneyFormat(minorUnits: saved.expense.paidMinor, currencyCode: "USD", locale: .enUs),
                                        category: CategoryLevels.name(saved.category, in: tree),
                                        how: AddFlow.finishHow(justMe: false, kind: .equal, inCount: 3))
        XCTAssertEqual(parts, ["$84.20", "Groceries", "split 3 ways"])
    }
}

private extension Dictionary where Key == String, Value == String {
    /// "0" and "1" as the first and second id of `ids` (the tests' two people).
    func mapKeys(_ ids: [String]) -> [String: String] {
        Dictionary(uniqueKeysWithValues: map { (ids[Int($0.key) ?? 0], $0.value) })
    }
}
