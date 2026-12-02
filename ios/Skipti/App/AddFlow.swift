import Foundation

/*
 * D-267 (decisions 357 to 360, the founder's; 367, 377 to 379, 387): Add expense in three calm pages and a finish, the
 * approved prototype (`.drafts/052/addflow/addflow-v1.html`, version 6). This file holds the pure parts: the words
 * (`AddFlowCopy`), the measures and timings (`AddFlowLook`) and the step model (`AddFlow`); the pages are drawn by
 * `AddExpenseScreen`. Android's twin is AddFlow.kt; its AddFlowTest reads this file's two tables and compares them, value
 * for value (this file is the source).
 */

/// D-267: every word the add flow draws, one table Android mirrors. No dash anywhere (the em dash gate).
enum AddFlowCopy {
    // The bar.
    static let titleAmount = "New expense"
    static let titleEdit = "Edit expense"
    static let titleDetails = "Details"
    static let titleSplit = "Split"
    static func stepOf(_ step: Int, _ steps: Int) -> String { "\(step) of \(steps)" }

    // Page 1.
    static let ask = "How much we talking?"
    static let notePlaceholder = AddSheetCopy.whatFor
    static let noteHelpEmpty = "Needed: it is how you find this later."
    static let noteHelpFilled = "Suggestions on the next page come from this, on your phone."
    static let noteNudge = "Add a few words, like “Groceries at Trader Joe’s”, so you can find it later."
    /// The currency pill: the code and these words, joined by the theme's separator (`Separator.text`).
    static let tapToChange = "tap to change"
    static let next = "Next"

    // The amount card (pages 2 and 3).
    static let edit = "Edit"
    static let noNote = "No note"
    static let cardSpoken = "Change the amount or the note"

    // Page 2.
    static let category = "Category"
    static let allCategories = "All categories"
    static let fromYourNote = "from your note"
    /// A chosen tile's state as Android's TalkBack says it (D-267 fix wave); VoiceOver says this word for the selected
    /// trait the tile carries here.
    static let selected = "Selected"
    static let noCategory = "No category"
    static let when = "When?"
    static let today = "Today"
    static let yesterday = "Yesterday"
    static let pickADay = "Pick a day"
    static let ledger = AddSheetCopy.ledger
    static let change = "Change"
    static let done = "Done"
    static let newGroup = "New group"
    static let newGroupDetail = "Name it now, add people later"
    static let groupNamePlaceholder = "Group name, like Ski weekend"
    static let yourNamePlaceholder = "Your name"
    static let createAndUse = "Create and use"
    static let cancel = "Cancel"
    static let split = "Split"
    static let add = "Add expense"
    static let save = "Save changes"
    static let equallyWith = "equally with"
    static func equallyWith(_ count: Int) -> String { "\(equallyWith as String) \(count)" }
    static func addSub(_ payer: String, _ how: String) -> String { "\(payer) paid, \(how)" }

    // Page 3.
    static let paidBy = AddSheetCopy.paidBy
    static let equal = "Equal"
    static let exact = "Exact"
    static let shares = "Shares"
    static let more = "More"
    static let percent = "Percent"
    static let adjust = "Adjust"
    static let items = "Items"
    static let payerOnly = "Payer only"
    static let whosIn = "Who's in"
    static let tapToLeaveOut = "Tap to leave someone out"
    static let paid = "Paid"
    static let `in` = "In"
    static let leftOut = "Left out"
    static let out = "Out"
    static let you = "You"
    static let getBack = "You get back"
    static func owe(_ first: String) -> String { "You owe \(first)" }
    static let nothingChanges = "Nothing changes for you"
    static let leftToShare = "Left to share out"
    static let tooMuchBy = "Too much by"

    // How it was split (the finish line and the page 2 buttons' second lines).
    static let howJustMe = "Just me"
    static let howEqually = "split equally"
    static func howWays(_ count: Int) -> String { "split \(count) ways" }
    static let howOnlyYou = "only you"
    static let howExact = "exact amounts"
    static let howShares = "by shares"
    static let howPercent = "by percent"
    static let howAdjust = "by adjustment"
    static let howItems = "by items"
    static let howPayerOnly = "payer only"

    // The finish.
    static let added = "Added"
    static let goToBalance = "Go to Balance"
    static let addAnother = "Add another"

    // Add's hint to VoiceOver and TalkBack (D-267 fix wave: one twin string; iOS's words since D-143).
    static let addHint = "Records this expense in your ledger. It does not move money."
    static let saveHint = "Records this change in your ledger. The earlier version is kept."
    static func finishSub(_ note: String, _ ledger: String) -> String {
        let trimmed = note.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? "In \(ledger)" : "\(trimmed) in \(ledger)"
    }

    /// Every fixed word above, for the em dash and twin tables (the functions at a sample value).
    static let all: [String] = [
        titleAmount, titleEdit, titleDetails, titleSplit, stepOf(1, 3), ask, notePlaceholder, noteHelpEmpty,
        noteHelpFilled, noteNudge, tapToChange, next, edit, noNote, cardSpoken, category, allCategories,
        fromYourNote, noCategory, when, today, yesterday, pickADay, ledger, change, done, newGroup, newGroupDetail,
        groupNamePlaceholder, yourNamePlaceholder, createAndUse, cancel, split, add, save, equallyWith(4),
        addSub(you, howEqually), paidBy, equal, exact, shares,
        more, percent, adjust, items, payerOnly, whosIn, tapToLeaveOut, paid, `in`, leftOut, out, you, getBack,
        owe("Sam"), nothingChanges, leftToShare, tooMuchBy, howJustMe, howEqually, howWays(3), howOnlyYou,
        howExact, howShares, howPercent, howAdjust, howItems, howPayerOnly, added, goToBalance, addAnother, addHint, saveHint,
        finishSub("Groceries", "Brooklyn apartment"), finishSub("", "Just me"),
    ]
}

/// D-267: the add flow's measures (points) and timings (ms), from the approved prototype's CSS; Android's twin takes the
/// same numbers in dp and sp. Sizes the app's `TypeScale` already holds are named from it (the prototype's 24 ask is
/// `displayName`, its 13 help line `footnote`, 14 `detail`, 15 `prose`); the rest are this flow's own.
enum AddFlowLook {
    /// Page 1's question, 600.
    static let askSize = TypeScale.displayName
    /// Page 1's typed amount, 600, tabular (the prototype's 68).
    static let bigAmount: CGFloat = 68
    /// The amount on the card of pages 2 and 3, 600 (the prototype's 30).
    static let cardAmount: CGFloat = 30
    /// At the largest text sizes the card's amount shrinks to fit, down to this share of its size (never cut). D-267 fix
    /// wave phase B: 0.3, not 0.5: the re-look found "$1,234,567.89" cut to "$1,234,56..." at AX5 with 0.5 (it fits at 0.3).
    static let cardAmountMinScale: CGFloat = 0.3
    /// The note field's text (17) and its corner.
    static let noteSize: CGFloat = 17
    static let noteRadius: CGFloat = 16
    /// Help and nudge lines under the note, the card's note line, the tile and chip words.
    static let helpSize = TypeScale.footnote
    static let cardNoteSize = TypeScale.prose
    static let tileSize = TypeScale.footnote
    static let whySize: CGFloat = 11
    static let metaSize: CGFloat = 12
    static let subSize: CGFloat = 12
    static let sectionSize = TypeScale.prose
    static let segmentSize = TypeScale.segment
    /// At the largest text sizes a segment's word shrinks to fit, down to this share of its size (never cut).
    static let segmentMinScale: CGFloat = 0.6
    static let resultSize = TypeScale.prose
    /// The finish: "Added" at the app's other done screens' 28 (signed in, erased), its line at 17, the note line at 14.
    static let finishTitle = TypeScale.lockTitle
    static let finishLine: CGFloat = 17
    static let finishSub = TypeScale.detail

    /// Gaps: page content 18 apart, a section's label 10 over its body, the tiles 8 apart, the side 20.
    static let pageGap: CGFloat = 18
    static let sectionGap: CGFloat = 10
    static let tileGap: CGFloat = 8
    static let tileMinHeight: CGFloat = 82
    /// A tile's side padding: 2, not the prototype's 6, so every leaf name fits the narrowest phone's tile in whole words
    /// in Vardr Labs too (decision 387 (14), the width tables).
    static let tilePadH: CGFloat = 2
    static let tileGlyph: CGFloat = 34
    static let cardRadius: CGFloat = 18
    static let rowRadius: CGFloat = 16
    static let tileRadius: CGFloat = 16
    static let avatar: CGFloat = 44
    static let avatarSmall: CGFloat = 30
    static let thumb: CGFloat = 40
    static let exactFieldWidth: CGFloat = 102
    static let progressHeight: CGFloat = 3
    static let progressGap: CGFloat = 6
    /// Page 2's two buttons share the row 1 : 1.25 (Split : Add expense), 10 apart.
    static let splitWeight: CGFloat = 1
    static let addWeight: CGFloat = 1.25
    static let barGap: CGFloat = 10

    /// The one motion moment: the amount travels from page 1's middle into the card, 520 ms on (.16, 1, .3, 1).
    static let amountTravelMs = 520
    static let travelEase: [Double] = [0.16, 1.0, 0.3, 1.0]

    /// D-267 fix wave: a page change takes the next tap on the bar's actions only once this long has passed (the
    /// travel's time), so a quick second tap on Next or Split never lands on the next page's Add.
    static let pageSettleMs = 520

    /// Next with no note: the field shakes once, 360 ms on the same ease, through these (time, point) points.
    static let shakeMs = 360
    static let shakePoints: [(Double, Double)] = [(0.0, 0.0), (0.2, -6.0), (0.45, 5.0), (0.7, -3.0), (1.0, 0.0)]

    /// The shake's offset at `t` (0 to 1), straight between `shakePoints`.
    static func shake(_ t: Double) -> Double {
        if t <= 0 || t >= 1 { return 0 }
        guard let i = shakePoints.firstIndex(where: { $0.0 >= t }), i > 0 else { return 0 }
        let (t1, x1) = shakePoints[i]
        let (t0, x0) = shakePoints[i - 1]
        return x0 + (x1 - x0) * (t - t0) / (t1 - t0)
    }
}

/// D-267: the three pages, in order (the finish is drawn over them once saved).
enum AddStep: Int, CaseIterable {
    case amount, details, split
}

/// D-267: what Next on page 1 does.
enum NextResult: Equatable {
    case go, nudge, held
}

/// D-267: the bar's left control: Cancel leaves the form, Back goes a page back (the theme's back chevron).
enum LeftAction: Equatable {
    case cancel, back
}

/// D-267: how the pages change (Android's `PageMove`, the three the add flow uses): a push, a back, or a cut.
enum PageMove: Equatable {
    case push, back, cut
}

/// D-267: page 3's split control (decision 359): Equal, Exact and Shares, then More (Percent, Adjust, Items, Payer only).
enum SplitChip: CaseIterable {
    case equal, exact, shares, more

    var label: String {
        switch self {
        case .equal: return AddFlowCopy.equal
        case .exact: return AddFlowCopy.exact
        case .shares: return AddFlowCopy.shares
        case .more: return AddFlowCopy.more
        }
    }
}

/// D-267: When? on page 2.
enum WhenPick: CaseIterable {
    case today, yesterday, day

    var label: String {
        switch self {
        case .today: return AddFlowCopy.today
        case .yesterday: return AddFlowCopy.yesterday
        case .day: return AddFlowCopy.pickADay
        }
    }
}

/// D-267: the result line under Who's in: its words, core's amount (nil for none) and how it is drawn.
struct AddResult: Equatable {
    enum Tone: Equatable {
        case get, owe, warn, plain
    }

    let label: String
    let amount: String?
    let tone: Tone
}

/// D-267: a local calendar day (When?'s picked day, the day picker's cells): proleptic Gregorian, no time, no zone.
struct AddDay: Hashable, Comparable {
    let year: Int
    let month: Int
    let day: Int

    static func < (a: AddDay, b: AddDay) -> Bool { (a.year, a.month, a.day) < (b.year, b.month, b.day) }

    /// A calendar for the day arithmetic and the words: Gregorian at UTC (a day is never moved by a zone).
    static let calendar: Calendar = {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone(identifier: "UTC")!
        return c
    }()

    /// The day at noon UTC, for the formatter.
    var date: Date { AddDay.calendar.date(from: DateComponents(year: year, month: month, day: day, hour: 12))! }

    /// The local day of the instant `ms` in `zone`.
    static func of(ms: Int64, zone: TimeZone) -> AddDay {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = zone
        let parts = c.dateComponents([.year, .month, .day], from: Date(timeIntervalSince1970: TimeInterval(ms) / 1000))
        return AddDay(year: parts.year!, month: parts.month!, day: parts.day!)
    }

    /// The day `n` days later (earlier for a negative `n`).
    func adding(days n: Int) -> AddDay {
        let d = AddDay.calendar.date(byAdding: .day, value: n, to: date)!
        let parts = AddDay.calendar.dateComponents([.year, .month, .day], from: d)
        return AddDay(year: parts.year!, month: parts.month!, day: parts.day!)
    }
}

/// D-267: a month of the day picker.
struct AddMonth: Hashable, Comparable {
    let year: Int
    let month: Int

    static func < (a: AddMonth, b: AddMonth) -> Bool { (a.year, a.month) < (b.year, b.month) }

    static func of(_ day: AddDay) -> AddMonth { AddMonth(year: day.year, month: day.month) }

    func adding(months n: Int) -> AddMonth {
        let index = year * 12 + (month - 1) + n
        return AddMonth(year: index / 12, month: index % 12 + 1)
    }

    var length: Int {
        AddDay.calendar.range(of: .day, in: .month, for: AddDay(year: year, month: month, day: 1).date)!.count
    }

    func day(_ d: Int) -> AddDay { AddDay(year: year, month: month, day: d) }
}

/**
 * D-267: the add flow's step model, pure (the XCTests drive every rule here). The pages, Next's note check (a NEW
 * expense needs a note, any one character that is not a space; an edit never forces one), Just me ending on page 2, Edit
 * opening on its last page, Add held while the split does not add up, the split control, Who's in, When?'s core call and
 * the category tiles. The twin of Android's `AddFlow`.
 */
enum AddFlow {
    typealias Kind = AddExpenseScreen.SplitKind

    static func steps(justMe: Bool) -> Int { justMe ? 2 : 3 }

    static func last(justMe: Bool) -> AddStep { justMe ? .details : .split }

    /// A new expense opens on page 1; an edit on its last page, everything filled in (decision 357).
    static func opening(editing: Bool, justMe: Bool) -> AddStep { editing ? last(justMe: justMe) : .amount }

    static func noteRequired(editing: Bool) -> Bool { !editing }

    static func isBlank(_ text: String) -> Bool { text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

    /// Any one character that is not a space passes; an edit passes with none.
    static func notePasses(_ note: String, editing: Bool) -> Bool { !noteRequired(editing: editing) || !isBlank(note) }

    /// Next needs an amount above zero; with one, an empty note on a new expense nudges instead of moving on.
    static func next(amountReady: Bool, note: String, editing: Bool) -> NextResult {
        if !amountReady { return .held }
        if !notePasses(note, editing: editing) { return .nudge }
        return .go
    }

    /// The page Next or Split goes to; nil where the form ends (Just me's page 2, page 3).
    static func forward(_ step: AddStep, justMe: Bool) -> AddStep? {
        switch step {
        case .amount: return .details
        case .details: return justMe ? nil : .split
        case .split: return nil
        }
    }

    /// The page Back, the amount card or the swipe back goes to; nil on page 1.
    static func back(_ step: AddStep) -> AddStep? {
        switch step {
        case .amount: return nil
        case .details: return .amount
        case .split: return .details
        }
    }

    /// How the pages change: page 1 to page 2 is a cut, the amount's travel into the card being that move (the one motion
    /// moment, the prototype's); every other step forward pushes and back goes back, as the app's pages do.
    static func pageMove(from: AddStep, to: AddStep) -> PageMove {
        if from == to { return .cut }
        if from == .amount && to == .details { return .cut }
        return to.rawValue > from.rawValue ? .push : .back
    }

    /// Cancel on page 1 and on every page of an edit (it opens filled in on its last page: Cancel leaves it unchanged);
    /// a new expense's later pages go back.
    static func left(_ step: AddStep, editing: Bool) -> LeftAction { editing || step == .amount ? .cancel : .back }

    static func title(_ step: AddStep, editing: Bool) -> String {
        switch step {
        case .amount: return editing ? AddFlowCopy.titleEdit : AddFlowCopy.titleAmount
        case .details: return AddFlowCopy.titleDetails
        case .split: return AddFlowCopy.titleSplit
        }
    }

    static func stepLabel(_ step: AddStep, justMe: Bool) -> String { AddFlowCopy.stepOf(step.rawValue + 1, steps(justMe: justMe)) }

    /// Page 2 shows Split beside Add expense, or Add expense alone for Just me (which ends there).
    static func showsSplitButton(justMe: Bool) -> Bool { !justMe }

    static func addLabel(editing: Bool) -> String { editing ? AddFlowCopy.save : AddFlowCopy.add }

    /// Add (and Save) wait while the split does not add up (Exact's "Left to share out", items short of the total, a
    /// percentage short of 100, a Percent row left blank counting as none); `problem` is core's live refusal, nil when
    /// the split computes (decision 387 (10)).
    static func addHeld(_ problem: Error?) -> Bool {
        guard let e = problem as? CoreError else { return false }
        switch e {
        case .ExactSumMismatch, .TotalMismatch, .PercentMismatch: return true
        default: return false
        }
    }

    /// The finish follows a new expense; an edit saves and closes with the toast, as before (nothing was "Added").
    static func finishes(editing: Bool) -> Bool { !editing }

    // MARK: Page 1's note

    /// The line under the note: the nudge after an empty Next, else what the note is for; an edit with no note says
    /// nothing (it is not needed there).
    static func noteHelp(_ note: String, nudged: Bool, editing: Bool) -> String? {
        if nudged && isBlank(note) { return AddFlowCopy.noteNudge }
        if !isBlank(note) { return AddFlowCopy.noteHelpFilled }
        if editing { return nil }
        return AddFlowCopy.noteHelpEmpty
    }

    /// The field stays amber until a character is typed.
    static func nudgeShows(_ note: String, nudged: Bool) -> Bool { nudged && isBlank(note) }

    // MARK: Page 3's split control

    static func chip(_ kind: Kind) -> SplitChip {
        switch kind {
        case .equal: return .equal
        case .exact: return .exact
        case .shares: return .shares
        case .percentage, .adjustment, .itemised, .payerOnly: return .more
        }
    }

    /// More's kinds in decision 359's order and words.
    static let moreKinds: [(String, Kind)] = [
        (AddFlowCopy.percent, .percentage),
        (AddFlowCopy.adjust, .adjustment),
        (AddFlowCopy.items, .itemised),
        (AddFlowCopy.payerOnly, .payerOnly),
    ]

    /// The More kind's word while one is chosen (drawn under the control), else nil.
    static func moreLabel(_ kind: Kind) -> String? { moreKinds.first { $0.1 == kind }?.0 }

    /// A chip's tap: the kind it names; More opens its page (nil). The screen keeps the entries of the kind already
    /// chosen and starts a newly chosen one fresh (`freshEntries`), as Android's draft does.
    static func pick(_ chip: SplitChip, _ kind: Kind) -> Kind? {
        switch chip {
        case .equal: return .equal
        case .exact: return .exact
        case .shares: return .shares
        case .more: return nil
        }
    }

    /// Whether choosing `next` while `current` is chosen starts its entries afresh (another kind) or keeps them (the
    /// same kind).
    static func freshEntries(_ next: Kind, current: Kind) -> Bool { next != current }

    /// Shares starts at one share each for the people in (an equal split until a weight changes), so its result line
    /// reads at once and no blank weight counts as none (decision 387 (11)).
    static let oneShare = "1"

    static func startShares(_ participants: Set<String>) -> [String: String] {
        Dictionary(uniqueKeysWithValues: participants.map { ($0, oneShare) })
    }

    /// A person brought back into a Shares split starts at one share, never blank (decision 387 (10), the rough edge
    /// Android still has); someone with a weight keeps it.
    static func sharesBroughtBack(_ id: String, kind: Kind, entries: [String: String]) -> [String: String] {
        guard kind == .shares, isBlank(entries[id] ?? "") else { return entries }
        var out = entries
        out[id] = oneShare
        return out
    }

    /// D-267 fix wave: whether the bar's actions take a tap `sinceChangeMs` after the page last changed (a quick second
    /// tap on Next or Split would otherwise land on the next page's Add, which sits where they were).
    static func takesTap(sinceChangeMs: Int64) -> Bool { sinceChangeMs >= Int64(AddFlowLook.pageSettleMs) }

    /// D-267 fix wave: page 2's line over the buttons while Add is held: the same problem line page 3 shows.
    static func heldReason(held: Bool, result: AddResult?) -> AddResult? {
        guard held, let result, result.tone == .warn else { return nil }
        return result
    }

    /// Add's hint to VoiceOver (Android's TalkBack hint, the same words).
    static func addHint(editing: Bool) -> String { editing ? AddFlowCopy.saveHint : AddFlowCopy.addHint }

    /// What a screen reader says for a result line (its words, then core's amount), announced when it changes.
    static func spoken(_ result: AddResult) -> String {
        if let amount = result.amount { return "\(result.label), \(amount)" }
        return result.label
    }

    /// A More kind picked on its page.
    static func pickMore(_ label: String, _ kind: Kind) -> Kind {
        moreKinds.first { $0.0 == label }?.1 ?? kind
    }

    // MARK: Who's in

    /// A tap on a person: in or out. Whoever paid stays in, and the last one in stays in (prototype: tap to leave out).
    static func toggle(_ id: String, participants: Set<String>, payer: String) -> Set<String> {
        if id == payer { return participants }
        if participants.contains(id) { return participants.count > 1 ? participants.subtracting([id]) : participants }
        return participants.union([id])
    }

    /// A new payer is in the split.
    static func withPayer(_ payer: String, participants: Set<String>) -> Set<String> { participants.union([payer]) }

    static func status(_ id: String, payer: String, participants: Set<String>) -> String {
        if id == payer { return AddFlowCopy.paid }
        if participants.contains(id) { return AddFlowCopy.in }
        return AddFlowCopy.leftOut
    }

    static func firstName(_ name: String) -> String {
        let trimmed = name.trimmingCharacters(in: .whitespaces)
        let first = trimmed.split(separator: " ", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? ""
        return first.isEmpty ? name : first
    }

    // MARK: How it was split

    /// The finish line's last part and the page 2 buttons' second lines.
    static func how(justMe: Bool, kind: Kind, inCount: Int, everyone: Int) -> String {
        if justMe { return AddFlowCopy.howJustMe }
        switch kind {
        case .equal:
            if inCount <= 1 { return AddFlowCopy.howOnlyYou }
            return inCount == everyone ? AddFlowCopy.howEqually : AddFlowCopy.howWays(inCount)
        case .exact: return AddFlowCopy.howExact
        case .shares: return AddFlowCopy.howShares
        case .percentage: return AddFlowCopy.howPercent
        case .adjustment: return AddFlowCopy.howAdjust
        case .itemised: return AddFlowCopy.howItems
        case .payerOnly: return AddFlowCopy.howPayerOnly
        }
    }

    /// The finish line: "split 4 ways" in place of "split equally" (it names the count, as the prototype's does).
    static func finishHow(justMe: Bool, kind: Kind, inCount: Int) -> String {
        !justMe && kind == .equal && inCount > 1
            ? AddFlowCopy.howWays(inCount) : how(justMe: justMe, kind: kind, inCount: inCount, everyone: inCount)
    }

    /// Page 2's Split button's second line: "equally with 4" while the split is the equal one, else how it is split.
    static func splitSub(kind: Kind, inCount: Int, everyone: Int) -> String {
        kind == .equal && inCount == everyone && inCount > 1
            ? AddFlowCopy.equallyWith(inCount) : how(justMe: false, kind: kind, inCount: inCount, everyone: everyone)
    }

    /// Page 2's Add expense second line, with a group: who paid and how ("You paid, split equally").
    static func addSub(payerName: String, payerIsYou: Bool, kind: Kind, inCount: Int, everyone: Int) -> String {
        AddFlowCopy.addSub(payerIsYou ? AddFlowCopy.you : firstName(payerName),
                           how(justMe: false, kind: kind, inCount: inCount, everyone: everyone))
    }

    /// The finish's one line: core's amount, the category's name when there is one, how it was split.
    static func finishParts(amount: String, category: String?, how: String) -> [String] {
        [amount, category, how].compactMap { $0 }
    }

    // MARK: The result line

    /// What the expense does for you (`effect` core's, `ffiYourEffect`, `formatted` its absolute amount), or, while the
    /// split does not add up, how far off it is (`problem`, core's live refusal; `money` core's formatter).
    static func result(effect: Int64?, formatted: String?, payerIsYou: Bool, payerName: String, problem: Error?,
                       money: (Int64) -> String, currency: String) -> AddResult? {
        if let e = problem as? CoreError, case let .ExactSumMismatch(expected, got) = e {
            return got < expected
                ? AddResult(label: AddFlowCopy.leftToShare, amount: money(expected - got), tone: .warn)
                : AddResult(label: AddFlowCopy.tooMuchBy, amount: money(got - expected), tone: .warn)
        }
        if let problem {
            return SplitWords.live(problem, currency: currency).map { AddResult(label: $0, amount: nil, tone: .warn) }
        }
        guard let effect else { return nil }
        if effect > 0 { return AddResult(label: AddFlowCopy.getBack, amount: formatted, tone: .get) }
        if effect < 0 {
            return AddResult(label: payerIsYou ? AddFlowCopy.nothingChanges : AddFlowCopy.owe(firstName(payerName)),
                             amount: formatted, tone: .owe)
        }
        return AddResult(label: AddFlowCopy.nothingChanges, amount: nil, tone: .plain)
    }

    // MARK: When?

    /// The core choice for a pick (`day` for Pick a day; nil there is a bug signal, read as today's choice refused).
    static func whenChoice(_ pick: WhenPick, day: AddDay?) -> WhenChoice? {
        switch pick {
        case .today: return .today
        case .yesterday: return .yesterday
        case .day:
            guard let day else { return nil }
            return .day(year: Int32(day.year), month: UInt8(day.month), day: UInt8(day.day))
        }
    }

    private static func offsetMinutes(_ zone: TimeZone, ms: UInt64) -> Int32 {
        Int32(zone.secondsFromGMT(for: Date(timeIntervalSince1970: TimeInterval(ms) / 1000)) / 60)
    }

    /// The expense's `timestampMs` for `choice` at `nowMs` in `zone`, core's (`ffiWhenTimestamp`, decision 377): once with
    /// today's offset for both, then again with the zone's offset at the instant returned when it differs (a daylight
    /// saving change between the two days). Throws core's `WhenError` (a future day is never offered).
    static func timestamp(_ choice: WhenChoice, nowMs: UInt64, zone: TimeZone) throws -> UInt64 {
        let now = offsetMinutes(zone, ms: nowMs)
        let first = try ffiWhenTimestamp(choice: choice, nowMs: nowMs, offsetNowMinutes: now, offsetTargetMinutes: now)
        let target = offsetMinutes(zone, ms: first)
        return target == now ? first
            : try ffiWhenTimestamp(choice: choice, nowMs: nowMs, offsetNowMinutes: now, offsetTargetMinutes: target)
    }

    /// The day picker offers today and the days before it, never a later one.
    static func dayOffered(_ day: AddDay, today: AddDay) -> Bool { day <= today }

    private static func formatted(_ day: AddDay, _ pattern: String, _ locale: Locale) -> String {
        let f = DateFormatter()
        f.locale = locale
        f.calendar = AddDay.calendar
        f.timeZone = AddDay.calendar.timeZone
        f.dateFormat = pattern
        return f.string(from: day.date)
    }

    /// A picked day on the When? line and the card's chip ("Wed, Nov 25" / "Nov 25"), in the phone's locale.
    static func dayLine(_ day: AddDay, locale: Locale) -> String { formatted(day, "EEE, MMM d", locale) }

    static func dayChip(_ day: AddDay, locale: Locale) -> String { formatted(day, "MMM d", locale) }

    /// An edit's read-only When? (decision 367: a revision carries no date): Today, Yesterday, else the day.
    static func savedDay(ms: Int64, nowMs: Int64, zone: TimeZone, locale: Locale) -> String {
        let day = AddDay.of(ms: ms, zone: zone)
        let today = AddDay.of(ms: nowMs, zone: zone)
        if day == today { return AddFlowCopy.today }
        if day == today.adding(days: -1) { return AddFlowCopy.yesterday }
        return dayLine(day, locale: locale)
    }

    /// The card chip's When? word.
    static func whenChip(_ pick: WhenPick, day: AddDay?, locale: Locale) -> String {
        if pick == .day, let day { return dayChip(day, locale: locale) }
        return pick.label
    }

    // MARK: Category

    static let merchants: MerchantTable = ffiMerchantTableBundled()

    /// Core's suggestion for `note` (decision 378), nil for none or a blank note.
    static func suggestion(_ note: String, tree: CategoryTree, table: MerchantTable = merchants) -> String? {
        isBlank(note) ? nil : ffiSuggestCategoryForNote(tree: tree, table: table, note: note)
    }

    /// The two most recent categories beside it (core's, the suggestion left out).
    static func recents(_ expenses: [ProjectedExpenseOut], tree: CategoryTree, suggestion: String?) -> [String] {
        ffiRecentCategories(expenses: expenses, tree: tree, exclude: suggestion, limit: 2)
    }

    /// The tiles page 2 shows: the suggestion, then the recents, at most three; a category picked from All categories
    /// that is not among them leads.
    static func tiles(suggestion: String?, recents: [String], picked: String?) -> [String] {
        var base: [String] = []
        for id in [suggestion].compactMap({ $0 }) + recents where !base.contains(id) { base.append(id) }
        base = Array(base.prefix(3))
        if let picked, !base.contains(picked) { return Array(([picked] + base).prefix(3)) }
        return base
    }

    /// Page 2 arrives filled in: the suggestion is chosen unless the person chose one (decision 379: a plain Add saves
    /// it).
    static func arriving(_ current: String?, picked: Bool, suggestion: String?) -> String? { picked ? current : suggestion }

    /// A tile's tap: chosen, or cleared when it was the one chosen (no category).
    static func tap(_ tile: String, current: String?) -> String? { tile == current ? nil : tile }
}

/// D-267: Pick a day's month, pure: its title, the weekday letters from the locale's first day, and its weeks (nil outside
/// the month). Android's twin is `DayPicker` in AddExpenseScreen.kt.
enum DayPicker {
    static let previous = "Previous month"
    static let next = "Next month"

    static func title(_ month: AddMonth, locale: Locale) -> String {
        let f = DateFormatter()
        f.locale = locale
        f.calendar = AddDay.calendar
        f.timeZone = AddDay.calendar.timeZone
        f.dateFormat = "MMMM yyyy"
        return f.string(from: month.day(1).date)
    }

    /// The locale's first day of the week, 1 Sunday to 7 Saturday (Gregorian's numbering).
    static func firstDay(_ locale: Locale) -> Int {
        var c = Calendar(identifier: .gregorian)
        c.locale = locale
        return c.firstWeekday
    }

    static func weekdays(_ locale: Locale) -> [String] {
        let f = DateFormatter()
        f.locale = locale
        let letters = f.veryShortStandaloneWeekdaySymbols ?? ["S", "M", "T", "W", "T", "F", "S"]
        let first = firstDay(locale) - 1
        return (0..<7).map { letters[(first + $0) % 7] }
    }

    static func weeks(_ month: AddMonth, locale: Locale) -> [[AddDay?]] {
        let weekday = AddDay.calendar.component(.weekday, from: month.day(1).date)
        let lead = (weekday - firstDay(locale) + 7) % 7
        let cells: [AddDay?] = Array(repeating: nil, count: lead) + (1...month.length).map { month.day($0) }
        return stride(from: 0, to: cells.count, by: 7).map { start in
            let week = Array(cells[start..<min(start + 7, cells.count)])
            return week + Array(repeating: nil, count: 7 - week.count)
        }
    }
}
