import SwiftUI

/// D-183: the Add sheet's words (the founder's canvas); Android's twin is
/// `AddSheetCopy` in AddExpenseScreen.kt.
/// D-235 round 3 (decision 110 a): core's free-text bound (`check::TEXT_MAX_CHARS`, counted in Unicode scalars as
/// Rust's `chars()` counts them) on the note field of Add and Edit expense. A longer note is cut at the last whole
/// character (grapheme) that keeps it within the bound, so an emoji is never split. Android's twin caps the same field.
enum NoteLimit {
    static let maxScalars = 1_000

    static func capped(_ text: String) -> String {
        guard text.unicodeScalars.count > maxScalars else { return text }
        var out = ""
        var scalars = 0
        for character in text {
            let n = character.unicodeScalars.count
            if scalars + n > maxScalars { break }
            out.append(character)
            scalars += n
        }
        return out
    }

    /// Within core's bound (nil passes).
    static func fits(_ note: String?) -> Bool { (note?.unicodeScalars.count ?? 0) <= maxScalars }

    /// The store's refusal (decision 112): core's own wording for the same rule, into the save-error state.
    static func check(_ note: String?) throws {
        guard fits(note) else { throw CoreError.InvalidInput("a text longer than \(maxScalars) characters") }
    }
}

enum AddSheetCopy {
    static let howMuch = "How much?"
    static let whatFor = "What was it for?"
    /// D-249 (U10): the row and its choice page are the ledger (Just me or a group); was "Group".
    static let ledger = "Ledger"
    // D-225 T6 (Design 11): the split card's label and its two choice rows (the choice pages' titles), Android's words.
    static let split = "Split"
    static let splitType = "Split type"
    static let paidBy = "Paid by"

    /// D-225 T6 (A6, A8, the founder 2026-10-17): the four hints under the split card, in the kicker style, one table on
    /// both phones (CategoryWiringTests reads Android's AddSheetCopy for the same four). No dashes.
    static let sharesHint = "WEIGHTS, NOT AMOUNTS: 2 ADULTS + 1 CHILD AS 2:2:1"
    static let payerOnlyHint = "One person paid, nobody owes: logged in the group"
    static let percentageHint = "Percentages must add up to 100"
    static let adjustmentHint = "Equal split, plus or minus each adjustment"

    /// The hint a split kind shows under the split card; nil for the kinds that need none (Equal, Exact, Itemised).
    static func hint(_ kind: AddExpenseScreen.SplitKind) -> String? {
        switch kind {
        case .percentage: return percentageHint
        case .shares: return sharesHint
        case .adjustment: return adjustmentHint
        case .payerOnly: return payerOnlyHint
        case .equal, .exact, .itemised: return nil
        }
    }

    /// The live line under the split: what this expense does for you.
    static func summary(effect: Int64, formatted: String) -> String {
        effect > 0 ? "You’ll get back \(formatted)"
            : (effect < 0 ? "You’ll owe \(formatted)" : "Nothing changes for you")
    }
    /// Core's effect of the expense as it stands (ffiYourEffect), for you;
    /// nil when core cannot say.
    static func summary(_ expense: ExpenseInput, viewer: String, locale: LocaleTag = AppLocale.current) -> String? {
        guard let effect = try? ffiYourEffect(expense: expense, viewer: viewer),
              let formatted = try? ffiMoneyFormat(
                  minorUnits: abs(effect.amountMinor), currencyCode: effect.currencyCode, locale: locale
              ) else { return nil }
        return summary(effect: effect.amountMinor, formatted: formatted)
    }
}

/// D-225 (Design 11), D-249 (U10): the Ledger row on Add and Edit expense, Just me first, then the groups this phone can
/// add to. A new expense with a group to choose gets a chooser (a value with a chevron, opening the Ledger page); Just me
/// alone, or any edit (an edit stays in its own ledger, D-142, decision 191), shows it as a plain value. There is always a
/// row: Just me takes an expense when no group can (the two "belong to a group" lines went). Android's twin is
/// `AddExpenseRows` in AddExpenseScreen.kt.
enum AddExpenseRows {
    enum LedgerRow: Equatable {
        case chooser, plain
    }

    static func ledgerRow(editing: Bool, writableCount: Int) -> LedgerRow {
        !editing && writableCount > 0 ? .chooser : .plain
    }

    /// The ledger a new expense opens on: Just me when no group can take it, or when Add was opened from Your spending;
    /// otherwise the group shown (GUARANTEES #2: the default path for people with groups is unchanged).
    static func startsOnJustMe(fromSpending: Bool, writableCount: Int) -> Bool { fromSpending || writableCount == 0 }

    /// Just me has nothing to split: the Split section, the kind's hint, the itemised cards and the summary line are not
    /// drawn; "Only you. Nothing to split." is.
    static func showsSplit(justMe: Bool) -> Bool { !justMe }
}

/// D-248 (U30.2, decisions 184 and 203): every amount a person types is read by core's typed parser
/// (`ffiMoneyParseTyped`), given the phone's decimal mark: on a ',' phone one ',' and no '.' is the decimal mark (a
/// decimal-comma keyboard can enter an amount) and "1.234" is refused as ambiguous; on a '.' phone any ',' is refused
/// (an English "1,500" is never 1.500 KD). A field that still holds no amount says so in words, with an example in the
/// phone's own mark, and every field starts from core's entry form in that mark (`digits`). Android's twin is
/// `AmountEntry` in AddExpenseScreen.kt.
enum AmountEntry {
    /// A typed amount refused in words (the save-error state shows `words`).
    struct Refusal: Error, Equatable {
        let words: String
    }

    /// The amount field's hint (U29.4: drawn in `groundFaint`, never the system's placeholder colour).
    static let hint = "0"

    /// The phone's decimal mark: ',' where its region writes one, else '.' (the two core's typed parser reads).
    static func mark(_ locale: Locale = .autoupdatingCurrent) -> String {
        locale.decimalSeparator == "," ? "," : "."
    }

    /// `minor` as a person types it on this phone: core's entry form in the phone's mark ("12,50" on a ',' phone,
    /// "1.005" KWD on a '.' one), which the typed parser reads back exactly. What Edit, Settle up's Another amount and
    /// Redistribute start from. Nil for a currency core does not know.
    static func digits(_ minor: Int64, currency: String, locale: Locale = .autoupdatingCurrent) -> String? {
        try? ffiMoneyTypedDigits(minorUnits: minor, currencyCode: currency, decimalMark: mark(locale))
    }

    /// An example amount in `currency`'s own decimals: core's entry form of 1,250 minor units in the phone's mark
    /// ("12.50"; "1250" in JPY; "1,250" in KWD on a ',' phone), built by core (review M3: never a mark swapped into a
    /// formatted string). Nil for a currency core does not know (no example is made up).
    static func example(currency: String, locale: Locale = .autoupdatingCurrent) -> String? {
        digits(1_250, currency: currency, locale: locale)
    }

    static func likeWords(currency: String, locale: Locale = .autoupdatingCurrent) -> String {
        guard let example = example(currency: currency, locale: locale) else { return "Enter an amount." }
        return "Enter an amount like \(example)."
    }

    /// U30.3: an exact row left blank at Save.
    static func forPerson(_ name: String) -> String { "Enter an amount for \(name)." }

    /// Core's minor units for `text` typed on this phone, or nil while it is not an amount (the live lines).
    static func minor(_ text: String, currency: String, locale: Locale = .autoupdatingCurrent) -> Int64? {
        try? ffiMoneyParseTyped(text: text, currencyCode: currency, decimalMark: mark(locale))
    }

    /// Save's read: core's minor units, or a `Refusal` in words. Too large keeps core's own error (SplitWords' words).
    static func parse(_ text: String, currency: String, locale: Locale = .autoupdatingCurrent) throws -> Int64 {
        do {
            return try ffiMoneyParseTyped(text: text, currencyCode: currency, decimalMark: mark(locale))
        } catch CoreError.Overflow {
            throw CoreError.Overflow
        } catch {
            throw Refusal(words: likeWords(currency: currency, locale: locale))
        }
    }

    static func isBlank(_ text: String?) -> Bool { (text ?? "").trimmingCharacters(in: .whitespaces).isEmpty }
}

/// D-184: why a split cannot be saved, in words, with core's amounts. A
/// tester read "expected=3000000, got=2500000" (core's message, in minor
/// units) when four exact amounts came to ₹25,000 of ₹30,000. Android's twin
/// is `SplitWords` in AddExpenseScreen.kt.
enum SplitWords {
    /// The words for a split core refused; nil for an error that is not
    /// about the split.
    static func message(_ e: CoreError, currency: String, locale: LocaleTag = AppLocale.current) -> String? {
        func money(_ minor: Int64) -> String {
            (try? ffiMoneyFormat(minorUnits: minor, currencyCode: currency, locale: locale)) ?? Placeholder.none
        }
        switch e {
        case let .ExactSumMismatch(expected, got): return sums("amounts", expected, got, money)
        case let .TotalMismatch(expected, got): return sums("items", expected, got, money)
        case let .PercentMismatch(gotBps):
            return "The percentages add up to \(percent(gotBps)). They need to make 100%."
        case .EmptyParticipants: return "Choose at least one person to split with."
        case .DuplicateParticipant: return "Someone is in this split twice."
        case .UnknownParticipant: return "Someone in this split is not in the group."
        case .NonPositiveWeight: return "Every share and percentage needs to be more than zero."
        case .NegativeTotal: return "The amount cannot be below zero."
        case .DeltasExceedTotal: return "The adjustments come to more than the whole expense."
        case .LineAmountNonPositive: return "Every item needs an amount above zero."
        case .EmptyLineAssignment: return "Every item needs at least one person."
        case .Overflow: return "That amount is too large."
        default: return nil
        }
    }

    /// The words while the split does not add up yet, for the live line;
    /// nil for anything else (those wait for Save).
    static func live(_ e: Error, currency: String, locale: LocaleTag = AppLocale.current) -> String? {
        guard let e = e as? CoreError else { return nil }
        switch e {
        case .ExactSumMismatch, .TotalMismatch, .PercentMismatch:
            return message(e, currency: currency, locale: locale)
        default: return nil
        }
    }

    private static func sums(_ what: String, _ expected: Int64, _ got: Int64, _ money: (Int64) -> String) -> String {
        got < expected
            ? "The \(what) add up to \(money(got)) of \(money(expected)). \(money(expected - got)) is still to assign."
            : "The \(what) add up to \(money(got)), \(money(got - expected)) more than the \(money(expected)) spent."
    }

    /// Basis points as a percentage: 9000 -> "90%", 9050 -> "90.5%". Whole
    /// numbers only; no float (ADR-0002).
    static func percent(_ bps: UInt64) -> String {
        let whole = bps / 100
        let rest = bps % 100
        if rest == 0 { return "\(whole)%" }
        if rest % 10 == 0 { return "\(whole).\(rest / 10)%" }
        return "\(whole)." + (rest < 10 ? "0" : "") + "\(rest)%"
    }
}

/// §5.3/§5.4's add-expense core loop: a Transaction with a Split. Amounts
/// enter as DECIMAL STRINGS and become integer minor units through
/// `ffiMoneyParseTyped` (D-248, `AmountEntry`), never through a float (ADR-0002). Split types
/// are core's full SplitSpec enum (D-42); shares are COMPUTED by core
/// (`ffiSplitCompute`) and persisted through the vault loop, so the
/// balance line recomputes from what was persisted.
///
/// D-267 (decisions 357 to 360, 367, 377 to 379, 387): Add expense in three calm pages and a finish, the approved
/// prototype. Page 1 is the amount on the phone's number pad and what it was for (Next; a new expense needs a note), page
/// 2 the details arriving filled in (the category core suggests from the note with two recents, When?, the ledger by
/// today's rule, Split and Add expense), page 3 the split alone (Paid by, Equal / Exact / Shares / More, Who's in, the
/// result line, Add expense held until the split adds up). Just me ends on page 2. A new expense ends on the finish (the
/// done check drawing itself, "Added", one line, Go to Balance and Add another); an edit opens on its last page filled
/// in, keeps its ledger and its date (decisions 191, 367), and saves and closes with the toast as before. The step model
/// is `AddFlow`, the words `AddFlowCopy`, the measures `AddFlowLook` (AddFlow.swift). Android's twin is
/// `AddExpenseScreen` in AddExpenseScreen.kt.
struct AddExpenseScreen: View {
    @Environment(\.dismiss) private var dismiss
    /// D-267: the one motion door this screen reads (the pages, the amount's travel, the shake, the segments).
    @Environment(\.motionReduced) private var reduceMotion

    /// D-128: what happens after a successful save. Inside the iOS tab
    /// shell this screen is a tab ROOT, where `dismiss()` does nothing:
    /// the saved expense would sit behind a form that never went away.
    /// The shell passes a hook that switches to Balance, matching Android.
    /// Arg-mounted (`--add`) it stays nil and the old dismiss applies.
    /// D-267: for a new expense it is the finish's Go to Balance.
    var onSaved: (() -> Void)?

    /// D-267: a new expense was saved (the finish shows; Go to Balance is `onSaved`).
    var onAdded: (() -> Void)?

    /// D-267: Cancel, on page 1 and on every page of an edit (the screen owns its bar's left control); nil dismisses.
    var onCancel: (() -> Void)?

    /// D-142: set when this form EDITS a stored expense (from the Expenses
    /// list or its detail page) instead of adding one. It opens filled in,
    /// in the expense's own group, and saving writes one revision holding
    /// only what changed (`ExpenseEditing.revision`), or nothing at all.
    let editing: ExpenseEditTarget?

    /// D-249: Add opened from Your spending starts on Just me.
    let startOnJustMe: Bool

    init(onSaved: (() -> Void)? = nil, onAdded: (() -> Void)? = nil, onCancel: (() -> Void)? = nil,
         editing: ExpenseEditTarget? = nil, startOnJustMe: Bool = false) {
        self.onSaved = onSaved
        self.onAdded = onAdded
        self.onCancel = onCancel
        self.editing = editing
        self.startOnJustMe = startOnJustMe
        // D-267: an edit opens on its last page (page 2 for Just me), a new expense on page 1.
        _step = State(initialValue: AddFlow.opening(editing: editing != nil, justMe: editing.map { $0.expense.expense.group == nil } ?? false))
    }

    enum SplitKind: String, CaseIterable, Identifiable {
        case equal = "Equal"
        case exact = "Exact"
        case percentage = "Percentage"
        case shares = "Shares"
        case adjustment = "Adjustment"
        case itemised = "Itemised"
        case payerOnly = "Payer only"
        var id: String { rawValue }
    }

    struct ItemLineDraft: Identifiable {
        let id = UUID()
        var amount = ""
        var who: Set<String> = []
    }

    /// D-267: what the finish shows: its one line's parts and the note line.
    struct FinishWords: Equatable {
        let parts: [String]
        let sub: String
    }

    static let promotedCurrencies = ["INR", "USD", "EUR", "GBP", "JPY", "AED", "SGD", "AUD", "CAD"]

    @State private var amountText = ""
    /// D-165: a fresh form starts in the default currency; a group's own
    /// settlement currency replaces it once the group loads.
    @State private var currency = DefaultCurrency.current
    @State private var note = ""
    @State private var kind: SplitKind = .equal
    @State private var participants: Set<String> = []
    /// D-135: the selected group's people and who paid. No fixture people.
    @State private var named: NamedGroupWire?
    @State private var payer: String = ""
    @State private var exactEntries: [String: String] = [:]
    @State private var percentageEntries: [String: String] = [:]
    @State private var shareEntries: [String: String] = [:]
    @State private var adjustmentEntries: [String: String] = [:]
    @State private var itemLines: [ItemLineDraft] = []
    @State private var taxText = ""
    @State private var tipText = ""
    @State private var error: String?
    @State private var saved = false
    /// D-142: an edit is filled in once, not again on every appearance.
    @State private var prefilled = false
    /// §8.1's category: picked from the default tree's assignable leaves.
    /// Stored as the leaf ID on the record; the list resolves the name.
    @State private var selectedCategoryID: String?
    /// D-181: the first of the two steps of All categories (nil: follow the chosen leaf's).
    @State private var categoryParent: String?
    private let categoryTree = CategoryLevels.tree
    /// D-183: every group, for the Ledger section.
    @State private var groups: [NamedGroupWire] = []
    /// D-225 T6 (Design 11): the currency list page the pill opens.
    @State private var listingCurrencies = false
    /// D-248 (U29.3): the amount takes the keyboard when a NEW expense opens (never on Edit), once per round.
    @FocusState private var amountFocused: Bool
    @FocusState private var noteFocused: Bool
    @State private var focusedOnce = false
    /// D-249 (U10): the expense goes to Just me (no group, you paid, the whole is yours); decided once per form.
    @State private var justMe = false
    @State private var ledgerDecided = false
    /// Decision 193: each group's create identity (core's projection), for the ledger rows' "Since {Month Year}".
    @State private var ledgerCreated: [String: String] = [:]
    @State private var myName: String?
    @State private var myAvatar: Avatar = .none

    // D-267: the step model's state. The page, how it last moved, Next's nudge and its shake count, When?, the inline
    // ledger list and new group, the payer chips, the finish, the round (Add another starts a new one), the amount's trip.
    @State private var step: AddStep?
    @State private var move: PageMove = .cut
    @State private var nudged = false
    @State private var shakes = 0
    @State private var whenPick: WhenPick = .today
    @State private var pickedDay: AddDay?
    @State private var ledgerOpen = false
    @State private var newGroupOpen = false
    @State private var newGroupName = ""
    @State private var yourName = ""
    @State private var creatingGroup = false
    @State private var payerOpen = false
    @State private var finish: FinishWords?
    @State private var round = 0
    /// The person chose the category (a tile or All categories): page 2 no longer fills it from the note.
    @State private var categoryPicked = false
    /// Core's suggestion for the note as it was at the last Next, and the two recents beside it (core's).
    @State private var suggestion: String?
    @State private var recents: [String] = []
    @State private var recentPool: [ProjectedExpenseOut] = []
    /// The one motion moment's trips (each Next from page 1 is one), whether one is under way, and its two ends.
    @State private var trips = 0
    /// D-267 fix wave: when the page last changed (uptime ms), for the bar's settle rule.
    @State private var pageChangedAt: Int64 = 0
    @State private var travelling = false
    @State private var travelFrom: CGRect?
    @State private var travelTo: CGRect?
    /// The pushed pages the form opens.
    @State private var choosingCategory = false
    @State private var choosingSubcategory = false
    @State private var thenSubcategory = false
    @State private var choosingMore = false
    @State private var choosingDay = false

    /// The coordinate space the amount's two ends are measured in.
    private static let space = "addFlow"

    private var editingMode: Bool { editing != nil }

    /// D-250: the form's shape, for RowsMotion: which ledger, which kind, who is in, Itemised's lines, which lines show
    /// (never what is typed).
    private var formShape: [String] {
        [justMe ? "me" : (named?.group.id ?? "none"), kind.rawValue, payer, payerOpen ? "payers" : "none",
         resultLine == nil ? "none" : "result"] + participants.sorted() + itemLines.map(\.id.uuidString)
    }

    /// Add's VoiceOver hint (D-267 fix wave: one twin string with Android's TalkBack hint).
    private var saveHint: String { AddFlow.addHint(editing: editing != nil) }

    private var members: [(id: String, name: String)] {
        guard let named else { return [] }
        return named.members.map { ($0.id, LedgerStore.label(for: $0.id, in: named)) }
    }

    private func nameOf(_ id: String) -> String { members.first { $0.id == id }?.name ?? "" }

    private func spokenName(_ id: String) -> String { id == named?.selfId ? AddFlowCopy.you : nameOf(id) }

    /// Core's minor units for what is typed, and whether Next and Add can go.
    private var amountMinor: Int64? { AmountEntry.minor(amountText, currency: currency) }
    private var amountReady: Bool { (amountMinor ?? 0) > 0 }
    /// Add (and Save) wait while the split does not add up (core's live refusal), for a group's expense.
    private var held: Bool { !justMe && AddFlow.addHeld(liveProblem) }
    private var canAdd: Bool { amountReady && !saved && (named != nil || justMe) && !held }

    private func money(_ minor: Int64, _ code: String) -> String {
        (try? ffiMoneyFormat(minorUnits: minor, currencyCode: code, locale: AppLocale.current)) ?? Placeholder.none
    }

    /// Core's amount as the card draws it.
    private var cardAmount: String { money(amountMinor ?? 0, currency) }

    var body: some View {
        Group {
            if let finish {
                AddFinish(words: finish, onBalance: { if let onSaved { onSaved() } else { dismiss() } }, onAnother: { again() })
                    .toolbar(.hidden, for: .navigationBar)
            } else {
                flow
            }
        }
        .task { loadGroup() }
        .onAppear {
            // D-248 (U29.3): a new expense starts at its amount, once (not again back from a choice page, not on Edit).
            if AmountFocus.focusesOnOpen(editing: editing != nil, already: focusedOnce) {
                focusedOnce = true
                amountFocused = true
            }
        }
        .onChange(of: round) {
            // D-267: Add another: the amount takes the keyboard again, once.
            if AmountFocus.focusesOnOpen(editing: editing != nil, already: focusedOnce) {
                focusedOnce = true
                amountFocused = true
            }
        }
    }

    // MARK: - The flow

    private var flow: some View {
        ZStack {
            GeometryReader { geo in
                ZStack {
                    if let step {
                        page(step)
                            .id(step)
                            .zIndex(Double(step.rawValue))
                            .transition(Self.transition(move, width: geo.size.width))
                    }
                }
                .frame(width: geo.size.width, height: geo.size.height)
                // The app's page motion (Android's pageTransform; iOS's push in 0.25 s): page 1 to 2 is a cut, the
                // amount's travel being that move; a cut under Reduce Motion and Less motion.
                .animation(ChangeMotion.animation(.page, reduced: reduceMotion || move == .cut), value: step)
            }
            // The amount on its way into the card, over both pages (the card's own waits).
            TravelLayer(trips: trips, progress: Double(trips), from: travelFrom, to: travelTo,
                        shown: travelling && step == .details, amount: cardAmount)
                .animation(reduceMotion ? nil : Self.travelAnimation, value: trips)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
        }
        .coordinateSpace(name: Self.space)
        // The trip is over once the travel's time has run: the card's own amount shows again.
        .task(id: trips) {
            guard travelling else { return }
            try? await Task.sleep(for: .milliseconds(AddFlowLook.amountTravelMs))
            guard !Task.isCancelled else { return }
            travelling = false
        }
        .auroraBackground()
        .formActionBar {
            if let step { actions(step) }
        }
        // D-267 fix wave: the note's help line and the result line are announced when they change (politely), as
        // Android's live regions announce the same two lines.
        .onChange(of: AddFlow.noteHelp(note, nudged: nudged, editing: editingMode)) { _, help in
            if step == .amount, let help { Self.announce(help) }
        }
        .onChange(of: resultLine) { _, line in
            guard let line else { return }
            if step == .split || (step == .details && AddFlow.heldReason(held: held, result: line) != nil) {
                Self.announce(AddFlow.spoken(line))
            }
        }
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .navigationBarBackButtonHidden(true)
        .toolbar {
            ToolbarItem(placement: .topBarLeading) { leftControl.barTint() }
            // The step words are plain dim text, never a glass button (iOS 26 and later).
            if #available(iOS 26, *) {
                ToolbarItem(placement: .topBarTrailing) { stepWords.barTint() }
                    .sharedBackgroundVisibility(.hidden)
            } else {
                ToolbarItem(placement: .topBarTrailing) { stepWords.barTint() }
            }
        }
        .navigationDestination(isPresented: $listingCurrencies) {
            CurrencyListScreen(selection: $currency)
        }
        .navigationDestination(isPresented: $choosingCategory) {
            // D-267 (decision 387 (2)): All categories is the two steps of D-181 (a category, then only its own
            // sub-categories; only a sub-category is assigned, SPEC 8.1); a picked one leads the tiles.
            ChoicePage(title: CategoryCopy.category, options: categoryOptions,
                       chosen: shownParent) { parent in
                categoryParent = parent
                if parent == nil {
                    selectedCategoryID = nil
                    categoryPicked = true
                } else {
                    selectedCategoryID = CategoryLevels.keep(selectedCategoryID, under: parent, in: categoryTree)
                    thenSubcategory = true
                }
            }
            .onDisappear {
                if thenSubcategory {
                    thenSubcategory = false
                    choosingSubcategory = true
                }
            }
        }
        .navigationDestination(isPresented: $choosingSubcategory) {
            ChoicePage(title: CategoryCopy.subcategory,
                       options: CategoryLevels.leaves(of: shownParent, in: categoryTree).map { ChoiceOption(value: Optional($0.id), label: $0.name) },
                       chosen: selectedCategoryID) { leaf in
                selectedCategoryID = leaf
                categoryPicked = true
            }
        }
        .navigationDestination(isPresented: $choosingMore) {
            ChoicePage(title: AddFlowCopy.more, options: AddFlow.moreKinds.map { ChoiceOption(value: $0.0, label: $0.0) },
                       chosen: AddFlow.moreLabel(kind) ?? "") { label in
                choose(kind: AddFlow.pickMore(label, kind))
            }
        }
        .navigationDestination(isPresented: $choosingDay) {
            DayPickerPage(selected: pickedDay, today: AddDay.of(ms: Self.nowMs, zone: .current)) { day in
                pickedDay = day
                whenPick = .day
            }
        }
    }

    private var title: String { AddFlow.title(step ?? .amount, editing: editingMode) }

    /// All categories' first step: the category chosen there, else the chosen leaf's own.
    private var shownParent: String? { categoryParent ?? CategoryLevels.parent(of: selectedCategoryID, in: categoryTree) }

    /// The bar's left control: Cancel, or the theme's back chevron on a new expense's pages 2 and 3 (never a "Back" word).
    @ViewBuilder
    private var leftControl: some View {
        switch AddFlow.left(step ?? .amount, editing: editingMode) {
        case .cancel:
            Button(AddFlowCopy.cancel) { cancel() }.barButtonText()
        case .back:
            Button { back() } label: {
                // D-267 fix wave: the label colour, as Android's bar chevron and iOS 26's own (D-217).
                LucideIcon(glyph: .chevronLeft, size: 22)
                    .foregroundStyle(Tokens.text)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(Text(verbatim: WelcomeCopy.back))
        }
    }

    /// Where the page is in the flow ("2 of 3"), dim, at the bar's end.
    private var stepWords: some View {
        Text(verbatim: AddFlow.stepLabel(step ?? .amount, justMe: justMe))
            .font(stepFont)
            .foregroundStyle(Tokens.textDim)
            .lineLimit(1)
            // Its own width: the bar measured the item narrower than its words at the larger text sizes.
            .fixedSize()
    }

    /// The step words' face: the body face at 13 / 500, scaled like the bar's own text and stopping at its cap (20), as
    /// the bar's title and Cancel do (Android's StepBar text keeps the bar's 17 to 20 range too).
    private var stepFont: Font {
        let theme = AppearanceState.shared.theme
        let base = TypeRole.base(TypeRole.face(.body, theme: theme), size: AddFlowLook.helpSize, weight: 500, tabular: false)
        let traits = UITraitCollection(preferredContentSizeCategory: AppearanceState.shared.contentSizeCategory)
        return Font(UIFontMetrics(forTextStyle: .body).scaledFont(for: base, maximumPointSize: TitleStyle.barButtonCap, compatibleWith: traits))
    }

    /// The form's main actions under it: Next; Split beside Add expense (Add alone for Just me); Add on page 3.
    @ViewBuilder
    private func actions(_ step: AddStep) -> some View {
        switch step {
        case .amount:
            Button { settled { next() } } label: { Text(verbatim: AddFlowCopy.next) }
                .buttonStyle(PrimaryButtonStyle())
                .disabled(!amountReady)
        case .details:
            if AddFlow.showsSplitButton(justMe: justMe) {
                // D-267 fix wave: why Add is held, the same problem line page 3 shows (an amount changed on page 1 under an
                // Exact split, say).
                VStack(spacing: 8) {
                    if let reason = AddFlow.heldReason(held: held, result: resultLine) { ResultLine(result: reason) }
                    WeightedRow(weights: [AddFlowLook.splitWeight, AddFlowLook.addWeight], spacing: AddFlowLook.barGap) {
                        Button { settled { goTo(.split) } } label: { Text(verbatim: AddFlowCopy.split) }
                            .buttonStyle(SecondaryButtonStyle(sub: AddFlow.splitSub(kind: kind, inCount: participants.count, everyone: members.count)))
                        Button { settled { save() } } label: { Text(verbatim: AddFlow.addLabel(editing: editingMode)) }
                            .buttonStyle(PrimaryButtonStyle(sub: AddFlow.addSub(payerName: nameOf(payer), payerIsYou: payer == named?.selfId,
                                                                                 kind: kind, inCount: participants.count, everyone: members.count)))
                            .disabled(!canAdd)
                            .accessibilityHint(saveHint)
                    }
                }
            } else {
                Button { settled { save() } } label: { Text(verbatim: AddFlow.addLabel(editing: editingMode)) }
                    .buttonStyle(PrimaryButtonStyle())
                    .disabled(!canAdd)
                    .accessibilityHint(saveHint)
            }
        case .split:
            Button { settled { save() } } label: { Text(verbatim: AddFlow.addLabel(editing: editingMode)) }
                .buttonStyle(PrimaryButtonStyle())
                .disabled(!canAdd)
                .accessibilityHint(saveHint)
        }
    }

    @ViewBuilder
    private func page(_ shown: AddStep) -> some View {
        switch shown {
        case .amount: amountPage
        case .details: detailsPage
        case .split: splitPage
        }
    }

    /// A page's way in and out (`PageMove`): a push slides in from the trailing edge while the page under it shifts a
    /// third, a back reverses it; a cut does nothing. Higher pages draw over lower ones, so the page leaving on a back is
    /// on top. Inert by itself: the page change's animation (the door's) moves it.
    static func transition(_ move: PageMove, width: CGFloat) -> AnyTransition {
        switch move {
        case .push: return .asymmetric(insertion: .offset(x: width), removal: .offset(x: -width / 3))
        case .back: return .asymmetric(insertion: .offset(x: -width / 3), removal: .offset(x: width))
        case .cut: return .identity
        }
    }

    /// The one motion moment's curve (`AddFlowLook.travelEase`) over `amountTravelMs`; the shake takes the same ease over
    /// `shakeMs`.
    static var travelAnimation: Animation {
        let e = AddFlowLook.travelEase
        return .timingCurve(e[0], e[1], e[2], e[3], duration: Double(AddFlowLook.amountTravelMs) / 1000)
    }

    static var shakeAnimation: Animation {
        let e = AddFlowLook.travelEase
        return .timingCurve(e[0], e[1], e[2], e[3], duration: Double(AddFlowLook.shakeMs) / 1000)
    }

    static var nowMs: Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

    /// A polite announcement to VoiceOver (low priority: it waits for what is being read), Android's polite live region.
    static func announce(_ words: String) {
        var spoken = AttributedString(words)
        spoken.accessibilitySpeechAnnouncementPriority = .low
        AccessibilityNotification.Announcement(spoken).post()
    }

    /// The phone's uptime in ms (a clock that never jumps), for the settle rule.
    static var uptimeMs: Int64 { Int64(ProcessInfo.processInfo.systemUptime * 1000) }

    // MARK: - The pages

    /// Page 1: "How much we talking?", the amount on the phone's number pad (core reads it with the phone's decimal mark,
    /// `AmountEntry`), the currency pill, the note (the letter keyboard), and its help or nudge line.
    private var amountPage: some View {
        FlowPage(step: .amount, steps: AddFlow.steps(justMe: justMe), centred: true) {
            Text(verbatim: AddFlowCopy.ask)
                .font(TypeRole.name(AddFlowLook.askSize))
                .foregroundStyle(Tokens.text)
                .multilineTextAlignment(.center)
                .frame(maxWidth: .infinity)
                .accessibilityAddTraits(.isHeader)
            // D-248 (U29.4): the hint in `groundFaint` at full opacity on the page ground (the system's placeholder colour
            // is not ours), as Android's.
            TextField(text: $amountText, prompt: Text(verbatim: AmountEntry.hint).foregroundStyle(Tokens.groundFaint)) {
                Text(verbatim: "Amount")
            }
                .keyboardType(.decimalPad)
                .focused($amountFocused)
                .multilineTextAlignment(.center)
                .font(TypeRole.numeric(AddFlowLook.bigAmount, weight: 600, relativeTo: .largeTitle))
                .foregroundStyle(Tokens.text)
                .tint(Tokens.accent)
                .accessibilityLabel("Amount")
                .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.space)) } action: { travelFrom = $0 }
            // D-220 (L19): the currency pill, on the page ground; it opens the currency list page.
            Button { listingCurrencies = true } label: {
                Separator.text([currency, AddFlowCopy.tapToChange], size: TypeScale.pill)
                    .font(TypeRole.label(TypeScale.pill))
                    .padding(.horizontal, 12)
                    .padding(.vertical, 4)
                    .themePill(.accent, onPage: true)
            }
            .buttonStyle(.plain)
            .frame(maxWidth: .infinity)
            .accessibilityLabel(Text(verbatim: "Currency, \(currency)"))
            VStack(alignment: .leading, spacing: 6) {
                let shows = AddFlow.nudgeShows(note, nudged: nudged)
                let shape = ThemeArt.panelShape(AppearanceState.shared.theme, radius: AddFlowLook.noteRadius)
                TextField(text: $note, prompt: Text(verbatim: AddFlowCopy.notePlaceholder).foregroundStyle(Tokens.textFaint)) {
                    Text(verbatim: AddFlowCopy.notePlaceholder)
                }
                    .font(TypeRole.body(AddFlowLook.noteSize))
                    .foregroundStyle(Tokens.text)
                    .tint(Tokens.accent)
                    .textInputAutocapitalization(.sentences)
                    .submitLabel(.next)
                    .onSubmit { next() }
                    .focused($noteFocused)
                    .padding(14)
                    .contentShape(Rectangle())
                    .onTapGesture { noteFocused = true }
                    .background(Tokens.surface, in: shape)
                    .overlay(shape.stroke(shows ? Tokens.watch : Tokens.hairline, lineWidth: shows ? 2 : 1))
                    .animation(reduceMotion ? nil : Self.shakeAnimation) { $0.modifier(ShakeOffset(progress: Double(shakes))) }
                    // D-235 round 3 (decision 110 a): the field stops at core's bound, so Add and Edit expense
                    // can never hold a note core refuses.
                    .onChange(of: note) { _, typed in
                        let capped = NoteLimit.capped(typed)
                        if capped != typed { note = capped }
                        if !AddFlow.isBlank(typed) { nudged = false }
                    }
                if let help = AddFlow.noteHelp(note, nudged: nudged, editing: editingMode) {
                    // Broken greedily, as Android breaks it (iOS moves a word down to spare a one-word last line).
                    GreedyText(help, font: TypeRole.bodyUIFont(AddFlowLook.helpSize, category: AppearanceState.shared.contentSizeCategory,
                                                               theme: AppearanceState.shared.theme), alignment: .leading)
                        .foregroundStyle(shows ? Tokens.watch : Tokens.textDim)
                        .padding(.horizontal, 4)
                }
            }
        }
    }

    /// The amount card at the top of pages 2 and 3: core's amount, the note (or "No note"), "Edit"; on page 3 the
    /// category, the day and the ledger as chips. A tap goes a page back. Its amount waits while the copy travels.
    private func amountCard(_ shown: AddStep) -> some View {
        Button { if let previous = AddFlow.back(shown) { goTo(previous) } } label: {
            VStack(alignment: .leading, spacing: 2) {
                HStack(alignment: .top) {
                    Text(verbatim: cardAmount)
                        .font(TypeRole.numeric(AddFlowLook.cardAmount, weight: 600))
                        .foregroundStyle(Tokens.text)
                        .lineLimit(1)
                        .minimumScaleFactor(AddFlowLook.cardAmountMinScale)
                        .opacity(shown == .details && travelling ? 0 : 1)
                        .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.space)) } action: { frame in
                            if shown == .details { travelTo = frame }
                        }
                    Spacer(minLength: 12)
                    Text(verbatim: AddFlowCopy.edit)
                        .font(TypeRole.label(AddFlowLook.helpSize))
                        .foregroundStyle(Tokens.accent)
                        .padding(.top, 4)
                }
                Text(verbatim: AddFlow.isBlank(note) ? AddFlowCopy.noNote : note.trimmingCharacters(in: .whitespacesAndNewlines))
                    .font(TypeRole.body(AddFlowLook.cardNoteSize))
                    .foregroundStyle(Tokens.textDim)
                    .lineLimit(1)
                if shown == .split {
                    FlowLayout(spacing: 6) {
                        ForEach(cardMeta.filter { !$0.isEmpty }, id: \.self) { word in
                            Text(verbatim: word)
                                .font(TypeRole.body(AddFlowLook.metaSize))
                                .foregroundStyle(Tokens.textDim)
                                .lineLimit(1)
                                .padding(.horizontal, 9)
                                .padding(.vertical, 5)
                                .background(Tokens.surfaceRaised, in: ThemeArt.pillShape(AppearanceState.shared.theme))
                        }
                    }
                    .padding(.top, 8)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
            .glassCard()
        }
        .buttonStyle(.plain)
        .accessibilityHint(Text(verbatim: AddFlowCopy.cardSpoken))
    }

    /// Page 3's card chips: the category, the day, the ledger.
    private var cardMeta: [String] {
        [selectedCategoryID.map { CategoryLevels.name($0, in: categoryTree) } ?? AddFlowCopy.noCategory,
         dayWords(chip: true),
         justMe ? SpendingCopy.justMe : (named?.group.name ?? "")]
    }

    /// An edit's saved day (read only, decision 367), or When?'s chip word.
    private func dayWords(chip: Bool) -> String {
        if let editing {
            let saved = Int64(editing.expense.timestampMs ?? editing.expense.addedAtMs)
            return AddFlow.savedDay(ms: saved, nowMs: Self.nowMs, zone: .current, locale: .current)
        }
        return AddFlow.whenChip(whenPick, day: pickedDay, locale: .current)
    }

    /// Page 2: the amount card, Category (core's suggestion "from your note", two recents, All categories), When? (Today,
    /// Yesterday, Pick a day; read only on an edit), and the Ledger (today's rule, Change, New group).
    private var detailsPage: some View {
        FlowPage(step: .details, steps: AddFlow.steps(justMe: justMe)) {
            amountCard(.details)
            VStack(alignment: .leading, spacing: AddFlowLook.sectionGap) {
                SectionHead(title: AddFlowCopy.category, link: AddFlowCopy.allCategories) { choosingCategory = true }
                let tiles = AddFlow.tiles(suggestion: suggestion, recents: recents, picked: categoryPicked ? selectedCategoryID : nil)
                if tiles.isEmpty {
                    Text(verbatim: AddFlowCopy.noCategory)
                        .font(TypeRole.body(TypeScale.detail))
                        .foregroundStyle(Tokens.textDim)
                } else {
                    HStack(alignment: .top, spacing: AddFlowLook.tileGap) {
                        ForEach(tiles, id: \.self) { id in
                            CategoryTile(name: CategoryLevels.name(id, in: categoryTree), chosen: id == selectedCategoryID,
                                         why: id == suggestion) {
                                selectedCategoryID = AddFlow.tap(id, current: selectedCategoryID)
                                categoryPicked = true
                            }
                        }
                        ForEach(0..<(3 - tiles.count), id: \.self) { _ in Color.clear.frame(maxWidth: .infinity, maxHeight: 1) }
                    }
                }
            }
            VStack(alignment: .leading, spacing: AddFlowLook.sectionGap) {
                SectionHead(title: AddFlowCopy.when,
                            aside: whenPick == .day && !editingMode ? pickedDay.map { AddFlow.dayLine($0, locale: .current) } : nil)
                if editingMode {
                    // Decision 367: a revision carries no date, so an edit shows it, as it shows the ledger.
                    ListCard { ListRow(title: dayWords(chip: false)) }
                } else {
                    Segments(options: WhenPick.allCases.map(\.label), chosen: WhenPick.allCases.firstIndex(of: whenPick) ?? 0) { i in
                        let pick = WhenPick.allCases[i]
                        if pick == .day { choosingDay = true } else { whenPick = pick }
                    }
                }
            }
            ledgerSection
            if let error {
                Text(verbatim: error)
                    .font(TypeRole.body())
                    .foregroundStyle(Tokens.owed)
                    .accessibilityLabel(Text(verbatim: "Could not save. \(error)"))
                    .transition(.reveal)
            }
        }
        .reveals(error)
    }

    /// The Ledger: the chosen one as a row (Change opens the list), or the list of Just me and the groups (decision 193's
    /// rows), then New group: a name now (and yours, the first time), people later. An edit shows it plainly.
    @ViewBuilder
    private var ledgerSection: some View {
        let options = LedgerOptions.build(groups: groups, created: ledgerCreated)
        let chosen: LedgerChoice = justMe ? .justMe : .group(named?.group.id ?? "")
        let changeable = AddExpenseRows.ledgerRow(editing: editingMode, writableCount: groups.count) == .chooser
        let canChange = changeable || !editingMode
        VStack(alignment: .leading, spacing: AddFlowLook.sectionGap) {
            SectionHead(title: AddFlowCopy.ledger, link: canChange ? (ledgerOpen ? AddFlowCopy.done : AddFlowCopy.change) : nil) {
                ledgerOpen.toggle()
            }
            if !ledgerOpen, let option = options.first(where: { $0.choice == chosen }) ?? options.first {
                ListCard {
                    Button { if canChange { ledgerOpen = true } } label: {
                        LedgerRowView(option: option, myName: myName, myAvatar: myAvatar,
                                      trailingWord: canChange ? AddFlowCopy.change : nil, chosen: false)
                    }
                    .buttonStyle(.plain)
                }
            } else if ledgerOpen {
                ListCard {
                    ForEach(options) { option in
                        Button {
                            chooseLedger(option.choice)
                            ledgerOpen = false
                        } label: {
                            LedgerRowView(option: option, myName: myName, myAvatar: myAvatar, trailingWord: nil,
                                          chosen: option.choice == chosen)
                        }
                        .buttonStyle(.plain)
                        .accessibilityAddTraits(option.choice == chosen ? .isSelected : [])
                    }
                    if !editingMode {
                        newGroupRow
                    }
                }
            }
        }
        .rowsMotion("\(ledgerOpen)|\(newGroupOpen)|\(groups.count)")
    }

    /// New group inside the open ledger list: the row, or its two fields (the name, and yours when none is saved), Create
    /// and use, Cancel.
    @ViewBuilder
    private var newGroupRow: some View {
        let asksYourName = (myName ?? "").trimmingCharacters(in: .whitespaces).isEmpty
        if !newGroupOpen {
            Button { newGroupOpen = true } label: {
                HStack(spacing: ThemeArt.m("rowGap")) {
                    LucideIcon(glyph: .plus, size: 20)
                        .foregroundStyle(Tokens.accent)
                        .frame(width: ThemeArt.m("ledgerTile"), height: ThemeArt.m("ledgerTile"))
                        .background(Tokens.surfaceRaised, in: ThemeArt.panelShape(AppearanceState.shared.theme, radius: 12))
                    VStack(alignment: .leading, spacing: 3) {
                        Text(verbatim: AddFlowCopy.newGroup).font(TypeRole.name(TypeScale.ledgerName)).foregroundStyle(Tokens.text)
                        Text(verbatim: AddFlowCopy.newGroupDetail).font(TypeRole.body(TypeScale.detail)).foregroundStyle(Tokens.textDim)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .padding(.vertical, 10)
                .frame(minHeight: 52)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        } else {
            VStack(alignment: .leading, spacing: 10) {
                InlineField(text: $newGroupName, placeholder: AddFlowCopy.groupNamePlaceholder)
                if asksYourName { InlineField(text: $yourName, placeholder: AddFlowCopy.yourNamePlaceholder) }
                HStack(spacing: 8) {
                    Button { createGroup() } label: { Text(verbatim: AddFlowCopy.createAndUse) }
                        .buttonStyle(SecondaryButtonStyle())
                        .disabled(AddFlow.isBlank(newGroupName) || (asksYourName && AddFlow.isBlank(yourName)) || creatingGroup)
                    Button { newGroupOpen = false } label: {
                        Text(verbatim: AddFlowCopy.cancel)
                            .font(TypeRole.body())
                            .foregroundStyle(Tokens.accent)
                            .padding(.horizontal, 12)
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.vertical, 12)
        }
    }

    /// Page 3, the split alone: the card, Paid by (its chips open under it), Equal / Exact / Shares / More, Who's in (each
    /// person's picture, tap to leave out; Exact, Shares and More's kinds take each one's entry), then the result line,
    /// core's.
    private var splitPage: some View {
        FlowPage(step: .split, steps: 3) {
            amountCard(.split)
            VStack(alignment: .leading, spacing: 8) {
                ListCard {
                    Button { payerOpen.toggle() } label: {
                        HStack(spacing: 12) {
                            Text(verbatim: AddFlowCopy.paidBy).font(TypeRole.body(TypeScale.detail)).foregroundStyle(Tokens.textDim)
                            PersonAvatar(name: nameOf(payer), size: AddFlowLook.avatarSmall, preview: payer == named?.selfId ? myAvatar : .none)
                            Text(verbatim: spokenName(payer)).font(TypeRole.name()).foregroundStyle(Tokens.text).lineLimit(1)
                                .frame(maxWidth: .infinity, alignment: .leading)
                            Text(verbatim: payerOpen ? AddFlowCopy.done : AddFlowCopy.change)
                                .font(TypeRole.body(TypeScale.detail)).foregroundStyle(Tokens.textDim)
                        }
                        .padding(.vertical, 8)
                        .frame(minHeight: 52)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
                if payerOpen {
                    FlowLayout(spacing: 8) {
                        ForEach(members, id: \.id) { member in
                            payerChip(member)
                        }
                    }
                }
            }
            VStack(alignment: .leading, spacing: 8) {
                Segments(options: SplitChip.allCases.map(\.label), chosen: SplitChip.allCases.firstIndex(of: AddFlow.chip(kind)) ?? 0) { i in
                    if let next = AddFlow.pick(SplitChip.allCases[i], kind) { choose(kind: next) } else { choosingMore = true }
                }
                if let more = AddFlow.moreLabel(kind) {
                    Text(verbatim: more).font(TypeRole.name(AddFlowLook.sectionSize)).foregroundStyle(Tokens.text)
                }
                // A6, A8: the kind's hint in the kicker style, from the one table.
                if let hint = AddSheetCopy.hint(kind) {
                    Text(verbatim: hint)
                        .microLabelFont()
                        .foregroundStyle(Tokens.textDim)
                }
            }
            VStack(alignment: .leading, spacing: AddFlowLook.sectionGap) {
                SectionHead(title: AddFlowCopy.whosIn, aside: AddFlowCopy.tapToLeaveOut)
                ListCard {
                    ForEach(members, id: \.id) { member in
                        personRow(member)
                    }
                }
            }
            if kind == .itemised { itemisedCards }
            if let resultLine { ResultLine(result: resultLine) }
            if let error, error != resultLine?.label {
                Text(verbatim: error)
                    .font(TypeRole.body())
                    .foregroundStyle(Tokens.owed)
                    .accessibilityLabel(Text(verbatim: "Could not save. \(error)"))
                    .transition(.reveal)
            }
        }
        // D-250: the split reshaping moves (a person in or out, the kind's fields, the result line, Itemised's lines,
        // the payer chips); the save error rises in. The amount's own typing never moves anything.
        .rowsMotion(formShape)
        .reveals(error)
    }

    private func payerChip(_ member: (id: String, name: String)) -> some View {
        let chosen = member.id == payer
        let pill = ThemeArt.pillShape(AppearanceState.shared.theme)
        return Button {
            payer = member.id
            participants = AddFlow.withPayer(member.id, participants: participants)
            shareEntries = AddFlow.sharesBroughtBack(member.id, kind: kind, entries: shareEntries)
            payerOpen = false
        } label: {
            HStack(spacing: 8) {
                PersonAvatar(name: member.name, size: AddFlowLook.avatarSmall, preview: member.id == named?.selfId ? myAvatar : .none)
                Text(verbatim: member.id == named?.selfId ? AddFlowCopy.you : AddFlow.firstName(member.name))
                    .font(TypeRole.body(TypeScale.detail, weight: 500))
                    .foregroundStyle(Tokens.text)
            }
            .padding(.leading, 4)
            .padding(.trailing, 12)
            .padding(.vertical, 4)
            .background(chosen ? Tokens.accentSoft : Tokens.surface, in: pill)
            .overlay(pill.stroke(chosen ? Tokens.accent : Tokens.hairline, lineWidth: 1))
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(chosen ? .isSelected : [])
    }

    /// One person in Who's in: the picture (a check on it while in), the name and Paid / In / Left out, then their share
    /// or entry. A tap leaves them out or brings them back (`AddFlow.toggle`); a switch to VoiceOver.
    private func personRow(_ member: (id: String, name: String)) -> some View {
        let on = participants.contains(member.id)
        let status = AddFlow.status(member.id, payer: payer, participants: participants)
        return HStack(spacing: 12) {
            HStack(spacing: 12) {
                ZStack(alignment: .bottomTrailing) {
                    PersonAvatar(name: member.name, size: AddFlowLook.avatar, preview: member.id == named?.selfId ? myAvatar : .none)
                    if on {
                        LucideIcon(glyph: .check, size: 10)
                            .foregroundStyle(Tokens.onAccent)
                            .frame(width: 14, height: 14)
                            .background(Tokens.accent, in: Circle())
                            .padding(2)
                            .background(Tokens.surface, in: Circle())
                            .offset(x: 2, y: 2)
                    }
                }
                .opacity(on ? 1 : Self.outAlpha)
                VStack(alignment: .leading, spacing: 0) {
                    Text(verbatim: spokenName(member.id)).font(TypeRole.name()).foregroundStyle(Tokens.text).lineLimit(1)
                    Text(verbatim: status)
                        .font(TypeRole.body(TypeScale.footnote)).foregroundStyle(Tokens.textDim)
                }
                .opacity(on ? 1 : Self.outAlpha)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .contentShape(Rectangle())
            .onTapGesture { toggle(member.id) }
            // One switch to VoiceOver ("Sam, In", on): a tap leaves them out or brings them back.
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text(verbatim: "\(spokenName(member.id)), \(status)"))
            .accessibilityValue(Text(verbatim: on ? RowSwitch.on : RowSwitch.off))
            .accessibilityAddTraits(.isToggle)
            .accessibilityAction { toggle(member.id) }
            personTrailing(member, on: on)
        }
        .padding(.vertical, 8)
        .frame(minHeight: 60)
    }

    /// A person left out draws at the prototype's .38.
    static let outAlpha = 0.38

    /// What VoiceOver says of a Who's in switch's state.
    enum RowSwitch {
        static let on = "On"
        static let off = "Off"
    }

    @ViewBuilder
    private func personTrailing(_ member: (id: String, name: String), on: Bool) -> some View {
        let spoken = spokenName(member.id)
        if !on {
            Text(verbatim: AddFlowCopy.out).font(TypeRole.body(TypeScale.footnote)).foregroundStyle(Tokens.textFaint)
        } else {
            switch kind {
            case .exact:
                ShareField(text: entryBinding($exactEntries, member.id), placeholder: AmountEntry.digits(0, currency: currency) ?? "0",
                           spoken: "Amount for \(spoken)", keyboard: .decimalPad)
            case .shares:
                ShareField(text: entryBinding($shareEntries, member.id), placeholder: "0", spoken: "Shares for \(spoken)", keyboard: .numberPad)
            case .percentage:
                ShareField(text: entryBinding($percentageEntries, member.id), placeholder: "0", spoken: "Percent for \(spoken)", keyboard: .numberPad)
            case .adjustment:
                ShareField(text: entryBinding($adjustmentEntries, member.id), placeholder: AmountEntry.digits(0, currency: currency) ?? "0",
                           spoken: "Adjustment for \(spoken)", keyboard: .numbersAndPunctuation)
            case .equal, .itemised, .payerOnly:
                Text(verbatim: computedShares[member.id] ?? "")
                    .font(TypeRole.numeric(TypeScale.statValue, weight: 600))
                    .foregroundStyle(Tokens.text)
            }
        }
    }

    /// Itemised: a list card per line (its amount, then a switch row per person), "Add line" (secondary), and the Tax
    /// and Tip card. Android's twin is `SplitKindExtras`.
    @ViewBuilder
    private var itemisedCards: some View {
        ForEach(itemLines) { line in
            ListCard {
                FieldRow("Line amount", text: lineAmountBinding(line.id), keyboard: .decimalPad, font: shareFont)
                ForEach(members, id: \.id) { m in
                    ListRow(title: "Line for \(spokenName(m.id))", trailing: .toggle(lineMemberBinding(line.id, member: m.id)))
                }
            }
        }
        Button("Add line") { itemLines.append(ItemLineDraft()) }
            .buttonStyle(SecondaryButtonStyle())
        ListCard {
            FieldRow("Tax", text: $taxText, keyboard: .decimalPad, font: shareFont)
            FieldRow("Tip", text: $tipText, keyboard: .decimalPad, font: shareFont)
        }
    }

    /// The share fields' face (D-217: `TypeScale.shareInput`), one place for every field of the split.
    private var shareFont: Font { TypeRole.numeric(TypeScale.shareInput) }

    // MARK: - Core's split as it stands

    /// Core's split as it stands, or nil while it cannot be computed.
    private var computed: [ShareOut]? {
        guard named != nil, !payer.isEmpty, !participants.isEmpty, let total = amountMinor, total > 0 else { return nil }
        let roster = participants.sorted()
        guard let spec = try? buildSpec(roster: roster) else { return nil }
        return try? ffiSplitCompute(totalMinor: total, currencyCode: currency, members: roster, spec: spec)
    }

    /// Each person's share, core's amount formatted by core.
    private var computedShares: [String: String] {
        Dictionary((computed ?? []).map { ($0.id, money($0.minorUnits, currency)) }, uniquingKeysWith: { a, _ in a })
    }

    /// D-184: while the split does not add up, core's refusal (an exact amount, or since D-267 a percentage, not typed
    /// yet counts as nothing here; Save still wants each one). Nil when it adds up or cannot be computed yet.
    private var liveProblem: Error? {
        guard named != nil, !participants.isEmpty, let total = amountMinor, total > 0 else { return nil }
        let roster = participants.sorted()
        guard let spec = try? buildSpec(roster: roster, blanksAsZero: true) else { return nil }
        do {
            _ = try ffiSplitCompute(totalMinor: total, currencyCode: currency, members: roster, spec: spec)
            return nil
        } catch {
            return error
        }
    }

    /// D-267: the result line, core's: what the expense does for you, or how far the split is off.
    private var resultLine: AddResult? {
        var effect: CurrencyAmountOut?
        if let named, let computed, let total = amountMinor {
            let expense = ExpenseInput(payer: payer, paidMinor: total, currencyCode: currency,
                                       shares: computed.map { IdAmount(id: $0.id, amountMinor: $0.minorUnits) },
                                       group: named.group.id, conversion: nil)
            effect = try? ffiYourEffect(expense: expense, viewer: named.selfId)
        }
        return AddFlow.result(effect: effect?.amountMinor, formatted: effect.map { money(abs($0.amountMinor), $0.currencyCode) },
                              payerIsYou: payer == named?.selfId, payerName: nameOf(payer), problem: liveProblem,
                              money: { money($0, currency) }, currency: currency)
    }

    // MARK: - Moving between pages

    private func goTo(_ next: AddStep, then: (() -> Void)? = nil) {
        guard let current = step else { return }
        if current == .amount {
            amountFocused = false
            noteFocused = false
        }
        // The page's way out is set first, so the page leaving takes it; the change follows on the next turn.
        move = AddFlow.pageMove(from: current, to: next)
        pageChangedAt = Self.uptimeMs
        DispatchQueue.main.async {
            step = next
            then?()
        }
    }

    /// D-267 fix wave: the bar's actions take a tap only once the page change has settled (`AddFlow.takesTap`).
    private func settled(_ action: () -> Void) {
        if AddFlow.takesTap(sinceChangeMs: Self.uptimeMs - pageChangedAt) { action() }
    }

    private func back() {
        if let current = step, let previous = AddFlow.back(current) { goTo(previous) } else { cancel() }
    }

    private func cancel() {
        if let onCancel { onCancel() } else { dismiss() }
    }

    /// D-267: Next on page 1 (`AddFlow.next`): page 2 arrives filled in from the note, or the field nudges.
    private func next() {
        switch AddFlow.next(amountReady: amountReady, note: note, editing: editingMode) {
        case .held:
            return
        case .nudge:
            nudged = true
            shakes += 1
            noteFocused = true
        case .go:
            suggestion = AddFlow.suggestion(note, tree: categoryTree)
            recents = AddFlow.recents(recentPool, tree: categoryTree, suggestion: suggestion)
            selectedCategoryID = AddFlow.arriving(selectedCategoryID, picked: categoryPicked, suggestion: suggestion)
            goTo(.details) {
                travelling = !reduceMotion
                trips += 1
            }
        }
    }

    /// A kind chosen on the control or More's page: the kind already chosen keeps its entries, another starts afresh
    /// (Shares at one share each for the people in).
    private func choose(kind next: SplitKind) {
        if AddFlow.freshEntries(next, current: kind) {
            switch next {
            case .exact: exactEntries = [:]
            case .percentage: percentageEntries = [:]
            case .shares: shareEntries = AddFlow.startShares(participants)
            case .adjustment: adjustmentEntries = [:]
            case .itemised: itemLines = []; taxText = ""; tipText = ""
            case .equal, .payerOnly: break
            }
        }
        kind = next
    }

    /// A tap in Who's in; a person brought back into Shares starts at one share.
    private func toggle(_ id: String) {
        participants = AddFlow.toggle(id, participants: participants, payer: payer)
        if participants.contains(id) { shareEntries = AddFlow.sharesBroughtBack(id, kind: kind, entries: shareEntries) }
    }

    // MARK: - Loading and the ledger

    /// The category page's options: None first, then the default tree's categories.
    private var categoryOptions: [ChoiceOption<String?>] {
        [ChoiceOption(value: nil, label: CategoryCopy.none)]
            + CategoryLevels.parents(categoryTree).map { ChoiceOption(value: $0.id, label: $0.name) }
    }

    /// D-135: the selected group. You pay and everyone takes part by default.
    private func loadGroup() {
        // D-142: an edit opens in the expense's OWN group, filled in once.
        if let editing {
            named = editing.named
            // D-249: a Just me expense edits as Just me (decision 191: it never moves ledgers).
            justMe = editing.expense.expense.group == nil
            // D-267: the ledger section shows the expense's own ledger.
            groups = [editing.named].compactMap { $0 }
            myName = (try? editing.store.loadSelf())?.name
            myAvatar = (try? editing.store.loadAvatar()) ?? .none
            ledgerCreated = Dictionary((try? LedgerStore.Sync.projectGroups(editing.store).groups.map { ($0.group.id, $0.created) }) ?? [],
                                       uniquingKeysWith: { a, _ in a })
            recentPool = (try? editing.store.projectedExpenses().expenses) ?? []
            recents = AddFlow.recents(recentPool, tree: categoryTree, suggestion: suggestion)
            if !prefilled { applyPrefill(editing) }
            return
        }
        let store = LedgerStore.defaultStore()
        myName = (try? store.loadSelf())?.name
        myAvatar = (try? store.loadAvatar()) ?? .none
        // D-267: the projected expenses, for page 2's recent categories (core picks them).
        recentPool = (try? store.projectedExpenses().expenses) ?? []
        recents = AddFlow.recents(recentPool, tree: categoryTree, suggestion: suggestion)
        do {
            // D-183: the form can file it under any group. D-210: not a
            // read-only copy, which takes nothing new.
            let copies = Set(try store.readOnlyChecked().keys)
            let all = try store.namedGroups()
            groups = all.filter { !copies.contains($0.group.id) }
            ledgerCreated = Dictionary((try? LedgerStore.Sync.projectGroups(store).groups.map { ($0.group.id, $0.created) }) ?? [],
                                       uniquingKeysWith: { a, _ in a })
            let shown = try store.currentGroup()
            let current = shown.flatMap { s in groups.first { $0.group.id == s.group.id } } ?? groups.first
            // Filled in once: coming back from a pushed page runs this again,
            // and must keep the ledger, people and currency already chosen.
            if !ledgerDecided {
                ledgerDecided = true
                // D-249: Just me with no group to take it, or from Your spending (the read-only case, silently).
                if AddExpenseRows.startsOnJustMe(fromSpending: startOnJustMe, writableCount: groups.count) {
                    justMe = true
                } else if let current {
                    named = current
                    payer = current.selfId
                    if participants.isEmpty { participants = Set(current.group.members) }
                    // A fresh form starts in the group's settlement currency (it
                    // started in USD for an INR group, seen on the simulator).
                    if amountText.isEmpty { currency = current.group.settlementCurrency }
                }
            }
        } catch LedgerStore.GroupStoreError.needsYourName {
            // D-249: a group waits on your name; Just me does not.
            groups = []
            if !ledgerDecided { ledgerDecided = true; justMe = true }
        } catch {
            self.error = "\(error)"
        }
    }

    /// D-249: Just me (no people, the default currency unless one was picked) or a group (`choose`).
    private func chooseLedger(_ choice: LedgerChoice) {
        switch choice {
        case .justMe:
            guard !justMe else { return }
            let previousCurrency = named?.group.settlementCurrency
            justMe = true
            named = nil
            payer = ""
            participants = []
            if amountText.isEmpty || currency == previousCurrency { currency = DefaultCurrency.current }
        case .group(let id):
            choose(id)
        }
    }

    /// D-183: another group: its people, you paying, everyone in, and its
    /// currency unless one was picked for this expense.
    private func choose(_ id: String) {
        guard let next = groups.first(where: { $0.group.id == id }), justMe || next.group.id != named?.group.id else { return }
        let previousCurrency = justMe ? DefaultCurrency.current : named?.group.settlementCurrency
        justMe = false
        named = next
        payer = next.selfId
        participants = Set(next.group.members)
        exactEntries = [:]
        percentageEntries = [:]
        shareEntries = kind == .shares ? AddFlow.startShares(participants) : [:]
        adjustmentEntries = [:]
        itemLines = []
        if amountText.isEmpty || currency == previousCurrency { currency = next.group.settlementCurrency }
    }

    /// D-267: New group, right here: a name now (and yours, the first time), people later; it becomes the ledger.
    private func createGroup() {
        let name = newGroupName.trimmingCharacters(in: .whitespaces)
        guard !name.isEmpty, !creatingGroup else { return }
        let askName = (myName ?? "").trimmingCharacters(in: .whitespaces).isEmpty
        if askName && AddFlow.isBlank(yourName) { return }
        creatingGroup = true
        defer { creatingGroup = false }
        let store = LedgerStore.defaultStore()
        do {
            let created = try CreateGroup.create(
                store: store, yourName: askName ? yourName.trimmingCharacters(in: .whitespaces) : nil, name: name,
                currency: currency, people: [], emoji: nil, photo: nil
            ) { CloudSync.shared.ledgerChanged() }
            if askName { Approval.shared.nameSaved() }
            myName = (try? store.loadSelf())?.name ?? myName
            groups.append(created)
            choose(created.group.id)
            newGroupOpen = false
            newGroupName = ""
            ledgerOpen = false
        } catch let e as CoreError {
            error = GroupCopy.message(e)
        } catch {
            self.error = "\(error)"
        }
    }

    // MARK: - Bindings

    private func entryBinding(
        _ dictionary: Binding<[String: String]>,
        _ id: String
    ) -> Binding<String> {
        Binding(
            get: { dictionary.wrappedValue[id] ?? "" },
            set: { dictionary.wrappedValue[id] = $0 }
        )
    }

    private func lineAmountBinding(_ id: UUID) -> Binding<String> {
        Binding(
            get: { itemLines.first { $0.id == id }?.amount ?? "" },
            set: { value in
                if let index = itemLines.firstIndex(where: { $0.id == id }) {
                    itemLines[index].amount = value
                }
            }
        )
    }

    private func lineMemberBinding(_ id: UUID, member: String) -> Binding<Bool> {
        Binding(
            get: { itemLines.first { $0.id == id }?.who.contains(member) ?? false },
            set: { on in
                if let index = itemLines.firstIndex(where: { $0.id == id }) {
                    if on {
                        itemLines[index].who.insert(member)
                    } else {
                        itemLines[index].who.remove(member)
                    }
                }
            }
        )
    }

    // MARK: - Saving

    /// The whole point: decimal STRING → core → integer minor units; spec →
    /// core → computed shares; expense → vault → persisted. No arithmetic
    /// happens in this file.
    private func save() {
        guard !saved else { return }
        error = nil
        do {
            let total = try AmountEntry.parse(amountText, currency: currency)
            guard total > 0 else {
                throw CoreError.InvalidInput("the amount must be positive")
            }
            // D-267 (decisions 367, 377): a new expense's When? is its timestampMs, core's for the pick; an edit keeps
            // the creation's date (a revision carries none).
            // D-267 fix wave: only a new expense asks core for its time, so an edit never computes one (nor fails on one).
            let whenMs: UInt64
            if editing == nil {
                guard let choice = AddFlow.whenChoice(whenPick, day: pickedDay) else { throw WhenError.InvalidDay }
                whenMs = try AddFlow.timestamp(choice, nowMs: UInt64(Self.nowMs), zone: .current)
            } else {
                whenMs = UInt64(Self.nowMs)
            }
            if justMe {
                try saveJustMe(total: total, whenMs: whenMs)
                return
            }
            let roster = participants.sorted()
            let spec = try buildSpec(roster: roster)
            let computed = try ffiSplitCompute(
                totalMinor: total,
                currencyCode: currency,
                members: roster,
                spec: spec
            )
            if let editing {
                try saveEdit(editing, total: total, computed: computed)
                return
            }
            let dir = FileManager.default
                .urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
                .appendingPathComponent("ledger", isDirectory: true)
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            let store = LedgerStore(path: dir.appendingPathComponent("ledger-vault.db").path)
            guard let named, !payer.isEmpty else {
                throw CoreError.InvalidInput(String(localized: "Create a group first."))
            }
            let expense = LedgerStore.ExpenseDTO(
                payer: payer,
                paidMinor: total,
                currencyCode: currency,
                group: named.group.id,
                conversion: nil,
                shares: computed.map { .init(id: $0.id, amountMinor: $0.minorUnits) },
                note: note.isEmpty ? nil : note,
                timestampMs: whenMs,
                category: selectedCategoryID,
                // D-141: §5.7's "added by".
                addedBy: named.selfId
            )
            _ = try store.appendExpense(expense)
            // §10.3: fire-and-forget. The expense is SAVED locally whether
            // or not the relay is reachable; sync never blocks this flow.
            CloudSync.shared.ledgerChanged()
            saved = true
            showFinish(total: total)
        } catch let refusal as AmountEntry.Refusal {
            error = refusal.words
        } catch let e as CoreError {
            error = SplitWords.message(e, currency: currency) ?? "\(e)"
        } catch {
            self.error = "\(error)"
        }
    }

    /// D-267 (decision 360): a new expense ends on the finish: core's amount, the category, how it split, the note and
    /// the ledger. No toast (the finish says it).
    private func showFinish(total: Int64) {
        let parts = AddFlow.finishParts(amount: money(total, currency),
                                        category: selectedCategoryID.map { CategoryLevels.name($0, in: categoryTree) },
                                        how: AddFlow.finishHow(justMe: justMe, kind: kind, inCount: participants.count))
        let ledgerName = justMe ? SpendingCopy.justMe : (named?.group.name ?? "")
        amountFocused = false
        noteFocused = false
        finish = FinishWords(parts: parts, sub: AddFlowCopy.finishSub(note, ledgerName))
        onAdded?()
    }

    /// D-267: Add another: a fresh form in the same ledger, on page 1, the amount taking the keyboard again.
    private func again() {
        amountText = ""
        note = ""
        selectedCategoryID = nil
        categoryPicked = false
        categoryParent = nil
        suggestion = nil
        if let named {
            payer = named.selfId
            participants = Set(named.group.members)
        }
        kind = .equal
        exactEntries = [:]
        percentageEntries = [:]
        shareEntries = [:]
        adjustmentEntries = [:]
        itemLines = []
        taxText = ""
        tipText = ""
        whenPick = .today
        pickedDay = nil
        nudged = false
        ledgerOpen = false
        newGroupOpen = false
        payerOpen = false
        error = nil
        saved = false
        move = .cut
        step = .amount
        travelling = false
        travelTo = nil
        finish = nil
        focusedOnce = false
        round += 1
        recentPool = (try? LedgerStore.defaultStore().projectedExpenses().expenses) ?? []
        recents = AddFlow.recents(recentPool, tree: categoryTree, suggestion: nil)
    }

    /// D-249 (U10): a Just me expense, new or edited: you paid and the whole is yours, no group (the personal scope). The
    /// store runs core's `ffiCheckExpense` and the note bound before anything is written (decisions 103, 112).
    private func saveJustMe(total: Int64, whenMs: UInt64) throws {
        let store = LedgerStore.defaultStore()
        let me = try store.ensureSelf()
        if let editing {
            let money = JustMeExpense.money(payer: editing.expense.expense.payer, totalMinor: total, currency: currency)
            if let revision = ExpenseEditing.revision(editing: editing.expense, money: money, note: note,
                                                      category: selectedCategoryID, editor: me.id) {
                try editing.store.reviseExpense(revision)
                CloudSync.shared.ledgerChanged()
            }
            saved = true
            DoneCenter.shared.post(DoneMoments.expense(edited: true, note: note, paidMinor: total, currency: currency))
            if let onSaved { onSaved() } else { dismiss() }
        } else {
            _ = try store.appendExpense(JustMeExpense.dto(you: me.id, totalMinor: total, currency: currency,
                                                         note: note.isEmpty ? nil : note, category: selectedCategoryID,
                                                         nowMs: whenMs))
            CloudSync.shared.ledgerChanged()
            saved = true
            showFinish(total: total)
        }
    }

    /// D-142: the stored expense as the form's starting state.
    private func applyPrefill(_ target: ExpenseEditTarget) {
        prefilled = true
        do {
            let form = try ExpenseEditing.prefill(target.expense)
            amountText = form.amountText
            currency = form.currency
            note = form.note
            selectedCategoryID = form.categoryID
            categoryPicked = true
            categoryParent = CategoryLevels.parent(of: form.categoryID, in: categoryTree)
            payer = form.payer
            participants = form.participants
            kind = form.kind
            exactEntries = form.exactEntries
        } catch {
            self.error = "\(error)"
        }
    }

    /// D-142: an edit writes ONE revision with only what changed, or nothing
    /// when nothing did. The date and the group stay the creation's.
    private func saveEdit(_ target: ExpenseEditTarget, total: Int64, computed: [ShareOut]) throws {
        let money = ExpenseInput(
            payer: payer,
            paidMinor: total,
            currencyCode: currency,
            shares: computed.map { IdAmount(id: $0.id, amountMinor: $0.minorUnits) },
            group: target.expense.expense.group,
            conversion: nil
        )
        if let revision = ExpenseEditing.revision(
            editing: target.expense, money: money, note: note,
            category: selectedCategoryID, editor: target.named?.selfId
        ) {
            try target.store.reviseExpense(revision)
            CloudSync.shared.ledgerChanged()
        }
        saved = true
        // D-224 (Design 8, GUARANTEES #2): "Expense saved" with the new amount, then the sheet closes at once.
        DoneCenter.shared.post(DoneMoments.expense(edited: true, note: note, paidMinor: total, currency: currency))
        if let onSaved { onSaved() } else { dismiss() }
    }

    /// `blanksAsZero` (D-184) is the live line's: an exact amount not typed
    /// yet counts as nothing, so the line shows while the amounts are being
    /// filled in. Save passes false and still wants each one.
    /// D-248 (U30.3): tax, tip, an adjustment and an item's amount left blank are 0 (an item at 0 gets core's "Every item
    /// needs an amount above zero."); an exact row left blank at Save is named ("Enter an amount for Rahul."); anything
    /// typed that is not an amount gets `AmountEntry`'s words, never core's raw error.
    private func buildSpec(roster: [String], blanksAsZero: Bool = false) throws -> SplitSpecInput {
        try AmountEntry.spec(kind: kind, roster: roster, payer: payer, currency: currency, blanksAsZero: blanksAsZero,
                             name: { id in members.first { $0.id == id }?.name ?? "" },
                             exact: exactEntries, percentage: percentageEntries, shares: shareEntries,
                             adjustment: adjustmentEntries, lines: itemLines.map { ($0.amount, $0.who.sorted()) },
                             tax: taxText, tip: tipText)
    }
}

// MARK: - D-267: the add flow's pieces

/// D-267: a page of the flow: a column scrolling under the bar, 20 a side, its content `pageGap` apart, the progress bars
/// first. `centred` puts the rest in the middle of the room left (page 1).
private struct FlowPage<Content: View>: View {
    let step: AddStep
    let steps: Int
    var centred = false
    @ViewBuilder let content: Content

    /// The page's sides and its first child's distance under the bar (Android's `BarDecisions.PAGE_SIDE_WIDE`).
    static var side: CGFloat { 20 }
    static var bottom: CGFloat { 16 }

    var body: some View {
        GeometryReader { geo in
            ScrollView {
                VStack(alignment: .leading, spacing: AddFlowLook.pageGap) {
                    StepProgress(step: step, steps: steps)
                    if centred {
                        VStack(alignment: .leading, spacing: AddFlowLook.pageGap) { content }
                            .frame(maxWidth: .infinity,
                                   minHeight: max(0, geo.size.height - Self.side - Self.bottom - AddFlowLook.progressHeight - AddFlowLook.pageGap))
                    } else {
                        content
                    }
                }
                .padding(.horizontal, Self.side)
                .padding(.top, Self.side)
                .padding(.bottom, Self.bottom)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .scrollDismissesKeyboard(.interactively)
        }
    }
}

/// D-267: the progress bars: one per page, those up to this one in the accent.
private struct StepProgress: View {
    let step: AddStep
    let steps: Int

    var body: some View {
        HStack(spacing: AddFlowLook.progressGap) {
            ForEach(0..<steps, id: \.self) { i in
                ThemeArt.meterShape(AppearanceState.shared.theme)
                    .fill(i <= step.rawValue ? Tokens.accent : Tokens.hairline)
                    .frame(height: AddFlowLook.progressHeight)
            }
        }
        .accessibilityHidden(true)
    }
}

/// D-267: a section's label row: its name (the prototype's 15 at 600, decision 387 (4)), and an optional aside or link
/// at the end (All categories, Change, Done).
private struct SectionHead: View {
    let title: String
    var aside: String? = nil
    var link: String? = nil
    var onLink: (() -> Void)? = nil

    init(title: String, aside: String? = nil, link: String? = nil, onLink: (() -> Void)? = nil) {
        self.title = title
        self.aside = aside
        self.link = link
        self.onLink = onLink
    }

    var body: some View {
        HStack(alignment: .center, spacing: 12) {
            Text(verbatim: title)
                .font(TypeRole.name(AddFlowLook.sectionSize))
                .foregroundStyle(Tokens.text)
                .accessibilityAddTraits(.isHeader)
            HStack(spacing: 0) {
                Spacer(minLength: 0)
                if let aside {
                    Text(verbatim: aside)
                        .font(TypeRole.body(AddFlowLook.helpSize))
                        .foregroundStyle(Tokens.textDim)
                        .multilineTextAlignment(.trailing)
                        .lineLimit(2)
                }
                if let link, let onLink {
                    Button(action: onLink) {
                        Text(verbatim: link)
                            .font(TypeRole.body(TypeScale.detail))
                            .foregroundStyle(Tokens.groundAccent)
                            .lineLimit(1)
                            .minimumScaleFactor(AddFlowLook.segmentMinScale)
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
            }
            .frame(maxWidth: .infinity, alignment: .trailing)
        }
    }
}

/// D-267: a category tile: its initial on a small panel (decision 387 (1)), its name, and "from your note" on the
/// suggestion; the chosen one in the accent. A selected button to VoiceOver.
private struct CategoryTile: View {
    let name: String
    let chosen: Bool
    let why: Bool
    let onTap: () -> Void

    var body: some View {
        let theme = AppearanceState.shared.theme
        let shape = ThemeArt.panelShape(theme, radius: AddFlowLook.tileRadius)
        Button(action: onTap) {
            VStack(spacing: 6) {
                Text(verbatim: GroupTone.initial(name))
                    .font(TypeRole.name(AddFlowLook.sectionSize))
                    .foregroundStyle(chosen ? Tokens.onAccent : Tokens.textDim)
                    .frame(width: AddFlowLook.tileGlyph, height: AddFlowLook.tileGlyph)
                    .background(chosen ? Tokens.accent : Tokens.surfaceRaised, in: ThemeArt.panelShape(theme, radius: 11))
                Text(verbatim: name)
                    .font(TypeRole.body(AddFlowLook.tileSize, weight: 500))
                    .foregroundStyle(Tokens.text)
                    .multilineTextAlignment(.center)
                    .lineLimit(2)
                if why {
                    Text(verbatim: AddFlowCopy.fromYourNote)
                        .font(TypeRole.body(AddFlowLook.whySize))
                        .foregroundStyle(Tokens.accent)
                        .multilineTextAlignment(.center)
                        .lineLimit(2)
                }
            }
            .padding(.horizontal, AddFlowLook.tilePadH)
            .padding(.vertical, 10)
            .frame(maxWidth: .infinity, minHeight: AddFlowLook.tileMinHeight)
            .background(chosen ? Tokens.accentSoft : Tokens.surface, in: shape)
            .overlay(shape.stroke(chosen ? Tokens.accent : Tokens.hairline, lineWidth: 1))
            .contentShape(shape)
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: why ? "\(name), \(AddFlowCopy.fromYourNote)" : name))
        .accessibilityAddTraits(chosen ? [.isButton, .isSelected] : .isButton)
    }
}

/// D-267: a segmented control (When?, the split): the chosen segment on the raised fill, which slides (one pill,
/// `RowsMotion`); each a selected button to VoiceOver. At the largest text sizes a word shrinks to its segment rather than
/// being cut (`segmentMinScale`).
private struct Segments: View {
    let options: [String]
    let chosen: Int
    let onPick: (Int) -> Void
    @Namespace private var pill

    var body: some View {
        let shape = ThemeArt.controlShape(AppearanceState.shared.theme)
        HStack(spacing: 3) {
            ForEach(Array(options.enumerated()), id: \.element) { i, label in
                Button { onPick(i) } label: {
                    Text(verbatim: label)
                        .font(TypeRole.body(AddFlowLook.segmentSize, weight: 500))
                        .foregroundStyle(i == chosen ? Tokens.text : Tokens.textDim)
                        .lineLimit(1)
                        .minimumScaleFactor(AddFlowLook.segmentMinScale)
                        .padding(.horizontal, 6)
                        .padding(.vertical, 10)
                        .frame(maxWidth: .infinity, minHeight: 40)
                        .background {
                            if i == chosen {
                                shape.fill(Tokens.surfaceRaised).matchedGeometryEffect(id: "pill", in: pill)
                            }
                        }
                        .contentShape(shape)
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(i == chosen ? [.isButton, .isSelected] : .isButton)
            }
        }
        .padding(3)
        .background(Tokens.surface, in: shape)
        .overlay(shape.stroke(Tokens.hairline, lineWidth: 1))
        .rowsMotion(chosen)
    }
}

/// D-267: one ledger row: its tile (the group's picture, or yours for Just me), its name and decision 193's meta, then
/// "Change" on the closed row or a check on the chosen one.
private struct LedgerRowView: View {
    let option: LedgerChoicePage.Option
    let myName: String?
    let myAvatar: Avatar
    let trailingWord: String?
    let chosen: Bool

    var body: some View {
        HStack(spacing: ThemeArt.m("rowGap")) {
            if let group = option.group {
                GroupTile(group: group, size: ThemeArt.m("ledgerTile"))
            } else {
                SpendingTile(name: myName, avatar: myAvatar)
            }
            VStack(alignment: .leading, spacing: 3) {
                Text(verbatim: option.title).font(TypeRole.name(TypeScale.ledgerName)).foregroundStyle(Tokens.text).lineLimit(1)
                Separator.text(option.parts, size: TypeScale.detail)
                    .font(TypeRole.body(TypeScale.detail)).foregroundStyle(Tokens.textDim).lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if let trailingWord {
                Text(verbatim: trailingWord).font(TypeRole.body(TypeScale.detail)).foregroundStyle(Tokens.textDim)
            }
            if chosen {
                LucideIcon(glyph: .check, size: 20).foregroundStyle(Tokens.accent)
            }
        }
        .padding(.vertical, 10)
        .frame(minHeight: 52)
        .contentShape(Rectangle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: YouRows.spoken(title: option.title, parts: option.parts)))
        .accessibilityAddTraits(.isButton)
    }
}

/// D-267: a field inside a card (New group's name and yours): the raised fill and a hairline edge.
private struct InlineField: View {
    @Binding var text: String
    let placeholder: String

    var body: some View {
        let shape = ThemeArt.controlShape(AppearanceState.shared.theme)
        TextField(text: $text, prompt: Text(verbatim: placeholder).foregroundStyle(Tokens.textFaint)) {
            Text(verbatim: placeholder)
        }
        .font(TypeRole.body())
        .foregroundStyle(Tokens.text)
        .tint(Tokens.accent)
        .textInputAutocapitalization(.words)
        .padding(.horizontal, 12)
        .padding(.vertical, 11)
        .background(Tokens.surfaceRaised, in: shape)
        .overlay(shape.stroke(Tokens.hairline, lineWidth: 1))
    }
}

/// D-267: a person's entry in Who's in (Exact's amount, a weight, a percentage, an adjustment): the raised fill, the
/// number at the share size, ending at the right; core reads it at Add.
private struct ShareField: View {
    @Binding var text: String
    let placeholder: String
    let spoken: String
    let keyboard: UIKeyboardType
    @FocusState private var focused: Bool

    var body: some View {
        let shape = ThemeArt.controlShape(AppearanceState.shared.theme)
        TextField(text: $text, prompt: Text(verbatim: placeholder).foregroundStyle(Tokens.textFaint)) {
            Text(verbatim: spoken)
        }
        .font(TypeRole.numeric(TypeScale.shareInput, weight: 600))
        .foregroundStyle(Tokens.text)
        .tint(Tokens.accent)
        .multilineTextAlignment(.trailing)
        .keyboardType(keyboard)
        .focused($focused)
        .accessibilityLabel(Text(verbatim: spoken))
        .padding(.horizontal, 10)
        .padding(.vertical, 9)
        .frame(width: AddFlowLook.exactFieldWidth)
        .background(Tokens.surfaceRaised, in: shape)
        .overlay(shape.stroke(Tokens.hairline, lineWidth: 1))
        // A tap anywhere on the field takes the keyboard, its padding included (as FieldRow's, and Android's field).
        .contentShape(shape)
        .onTapGesture { focused = true }
    }
}

/// D-267: the result line: what the expense does for you, or how far the split is off (amber), on the raised panel.
private struct ResultLine: View {
    let result: AddResult

    var body: some View {
        let colour: Color = {
            switch result.tone {
            case .get: return Tokens.owing
            case .owe: return Tokens.owed
            case .warn: return Tokens.watch
            case .plain: return Tokens.text
            }
        }()
        HStack(spacing: 12) {
            // Broken greedily, as Android breaks it (core's longer problem lines take two).
            GreedyText(result.label, font: TypeRole.bodyUIFont(AddFlowLook.resultSize, category: AppearanceState.shared.contentSizeCategory,
                                                               theme: AppearanceState.shared.theme), alignment: .leading)
                .foregroundStyle(result.amount == nil && result.tone == .warn ? colour : Tokens.text)
                .frame(maxWidth: .infinity, alignment: .leading)
            if let amount = result.amount {
                Text(verbatim: amount)
                    .font(TypeRole.numeric(AddFlowLook.resultSize, weight: 700))
                    .foregroundStyle(colour)
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 12)
        .background(Tokens.surfaceRaised, in: ThemeArt.panelShape(AppearanceState.shared.theme, radius: 14))
        .accessibilityElement(children: .combine)
    }
}

/// D-267 (decision 360): the finish: the app's done check drawing itself (still under Reduce Motion and Less motion,
/// D-239: a moment), "Added", one line (core's amount, the category, how it was split), the note and the ledger, then Go
/// to Balance (primary) and Add another. Laid out as the app's other done screens (signed in, erased), centred.
private struct AddFinish: View {
    let words: AddExpenseScreen.FinishWords
    let onBalance: () -> Void
    let onAnother: () -> Void

    /// The line's face: the body face at 17 / 600 with tabular figures (Android's "tnum"), scaled like the body.
    private var lineFont: Font {
        let theme = AppearanceState.shared.theme
        let base = TypeRole.base(TypeRole.face(.body, theme: theme), size: AddFlowLook.finishLine, weight: 600, tabular: true)
        let traits = UITraitCollection(preferredContentSizeCategory: AppearanceState.shared.contentSizeCategory)
        return Font(UIFontMetrics(forTextStyle: .body).scaledFont(for: base, compatibleWith: traits))
    }

    var body: some View {
        GeometryReader { geo in
            ScrollView {
                VStack(spacing: 10) {
                    DoneCheck(.screen)
                    Text(verbatim: AddFlowCopy.added)
                        .font(TypeRole.display(AddFlowLook.finishTitle))
                        .foregroundStyle(Tokens.text)
                        .multilineTextAlignment(.center)
                        .accessibilityAddTraits(.isHeader)
                    Separator.text(words.parts, size: AddFlowLook.finishLine)
                        .font(lineFont)
                        .foregroundStyle(Tokens.text)
                        .multilineTextAlignment(.center)
                    Text(verbatim: words.sub)
                        .font(TypeRole.body(AddFlowLook.finishSub))
                        .foregroundStyle(Tokens.textDim)
                        .multilineTextAlignment(.center)
                    Color.clear.frame(height: 26)
                    Button { onBalance() } label: { Text(verbatim: AddFlowCopy.goToBalance) }
                        .buttonStyle(PrimaryButtonStyle())
                    Button { onAnother() } label: { Text(verbatim: AddFlowCopy.addAnother) }
                        .buttonStyle(SecondaryButtonStyle())
                }
                .padding(.horizontal, 24)
                .padding(.vertical, 40)
                .frame(maxWidth: .infinity, minHeight: geo.size.height)
            }
        }
        .auroraBackground()
    }
}

/// D-267 (decision 387 (8)): Pick a day: a month of days in the app's own type (both phones draw the same page), today and
/// the days before it offered, never a later one (`AddFlow.dayOffered`); the months before through the chevrons.
private struct DayPickerPage: View {
    let selected: AddDay?
    let today: AddDay
    let onPick: (AddDay) -> Void
    @State private var month: AddMonth
    @Environment(\.dismiss) private var dismiss

    init(selected: AddDay?, today: AddDay, onPick: @escaping (AddDay) -> Void) {
        self.selected = selected
        self.today = today
        self.onPick = onPick
        _month = State(initialValue: AddMonth.of(selected ?? today))
    }

    var body: some View {
        let locale = Locale.current
        ScrollView {
            VStack(spacing: 8) {
                HStack {
                    chevron(.chevronLeft, DayPicker.previous, enabled: true) { month = month.adding(months: -1) }
                    Text(verbatim: DayPicker.title(month, locale: locale))
                        .font(TypeRole.name())
                        .foregroundStyle(Tokens.text)
                        .frame(maxWidth: .infinity)
                    chevron(.chevronRight, DayPicker.next, enabled: month < AddMonth.of(today)) { month = month.adding(months: 1) }
                }
                HStack(spacing: 0) {
                    ForEach(Array(DayPicker.weekdays(locale).enumerated()), id: \.offset) { _, letter in
                        Text(verbatim: letter)
                            .font(TypeRole.body(TypeScale.footnote))
                            .foregroundStyle(Tokens.textDim)
                            .frame(maxWidth: .infinity)
                    }
                }
                .accessibilityHidden(true)
                ForEach(Array(DayPicker.weeks(month, locale: locale).enumerated()), id: \.offset) { _, week in
                    HStack(spacing: 0) {
                        ForEach(Array(week.enumerated()), id: \.offset) { _, day in
                            cell(day, locale: locale)
                                .frame(maxWidth: .infinity, minHeight: 44)
                        }
                    }
                }
            }
            .glassCard()
            .padding(.horizontal, 16)
            .padding(.top, CurrencyListScreen.topPadding)
            .padding(.bottom, 16)
        }
        .auroraBackground()
        .navigationTitle(Text(verbatim: AddFlowCopy.pickADay))
        .navigationBarTitleDisplayMode(.inline)
    }

    private func chevron(_ glyph: LucideGlyph, _ spoken: String, enabled: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            LucideIcon(glyph: glyph, size: 20)
                .foregroundStyle(Tokens.accent)
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .opacity(enabled ? 1 : 0.3)
        .disabled(!enabled)
        .accessibilityLabel(Text(verbatim: spoken))
    }

    @ViewBuilder
    private func cell(_ day: AddDay?, locale: Locale) -> some View {
        if let day {
            let offered = AddFlow.dayOffered(day, today: today)
            let chosen = day == selected
            Button {
                onPick(day)
                dismiss()
            } label: {
                Text(verbatim: "\(day.day)")
                    .font(TypeRole.body(16, weight: day == today || chosen ? 600 : 400))
                    .foregroundStyle(chosen ? Tokens.onAccent : (!offered ? Tokens.textFaint : (day == today ? Tokens.accent : Tokens.text)))
                    .frame(width: 40, height: 40)
                    .background(chosen ? Tokens.accent : Color.clear, in: Circle())
                    .contentShape(Circle())
            }
            .buttonStyle(.plain)
            .disabled(!offered)
            .accessibilityLabel(Text(verbatim: AddFlow.dayLine(day, locale: locale)))
            .accessibilityAddTraits(chosen ? .isSelected : [])
        } else {
            Color.clear
        }
    }
}

/// D-267: the amount on its way from page 1's middle into page 2's card: core's amount in the card's face, scaled from
/// the height of page 1's amount to the card's, its centre moving between the two (`AddFlowLook.travelEase`). `progress`
/// is the trip count, animated: what is left of the latest trip is `trips - progress`.
private struct TravelLayer: View, Animatable {
    let trips: Int
    var progress: Double
    let from: CGRect?
    let to: CGRect?
    let shown: Bool
    let amount: String

    var animatableData: Double {
        get { progress }
        set { progress = newValue }
    }

    var body: some View {
        let left = min(max(Double(trips) - progress, 0), 1)
        ZStack(alignment: .topLeading) {
            if shown, left > 0, let from, let to {
                let p = 1 - left
                let start = from.height / max(to.height, 1)
                let scale = start + (1 - start) * p
                Text(verbatim: amount)
                    .font(TypeRole.numeric(AddFlowLook.cardAmount, weight: 600))
                    .foregroundStyle(Tokens.text)
                    .lineLimit(1)
                    .fixedSize()
                    .scaleEffect(scale)
                    .position(x: from.midX + (to.midX - from.midX) * p, y: from.midY + (to.midY - from.midY) * p)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }
}

/// D-267: Next with no note shakes the field once: `AddFlowLook.shake` of the latest shake's share (the shake count,
/// animated, through its fraction); at rest it is zero.
private struct ShakeOffset: GeometryEffect {
    var progress: Double

    var animatableData: Double {
        get { progress }
        set { progress = newValue }
    }

    func effectValue(size: CGSize) -> ProjectionTransform {
        ProjectionTransform(CGAffineTransform(translationX: AddFlowLook.shake(progress - progress.rounded(.down)), y: 0))
    }
}

/// D-267: children side by side in proportion to `weights` (page 2's Split : Add expense, 1 : 1.25), `spacing` apart, as
/// tall as the tallest.
private struct WeightedRow: Layout {
    let weights: [CGFloat]
    let spacing: CGFloat

    private func widths(_ total: CGFloat, count: Int) -> [CGFloat] {
        let w = Array(weights.prefix(count)) + Array(repeating: 1, count: max(0, count - weights.count))
        let sum = w.reduce(0, +)
        let room = max(0, total - spacing * CGFloat(max(0, count - 1)))
        return w.map { room * $0 / sum }
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? 320
        let ws = widths(width, count: subviews.count)
        let height = zip(subviews, ws).map { $0.sizeThatFits(ProposedViewSize(width: $1, height: nil)).height }.max() ?? 0
        return CGSize(width: width, height: height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let ws = widths(bounds.width, count: subviews.count)
        var x = bounds.minX
        for (view, w) in zip(subviews, ws) {
            view.place(at: CGPoint(x: x, y: bounds.midY), anchor: .leading, proposal: ProposedViewSize(width: w, height: nil))
            x += w + spacing
        }
    }
}

extension AmountEntry {
    /// The split as core takes it, from the form's text (Add and Edit; pure, so the tests read it). See `buildSpec`.
    static func spec(kind: AddExpenseScreen.SplitKind, roster: [String], payer: String, currency: String, blanksAsZero: Bool,
                     name: (String) -> String, exact: [String: String], percentage: [String: String],
                     shares: [String: String], adjustment: [String: String], lines: [(amount: String, who: [String])],
                     tax: String, tip: String, locale: Locale = .autoupdatingCurrent) throws -> SplitSpecInput {
        func optional(_ text: String?) throws -> Int64 {
            if isBlank(text) { return 0 }
            return try parse(text ?? "", currency: currency, locale: locale)
        }
        func required(_ text: String?, of id: String) throws -> Int64 {
            if isBlank(text) {
                if blanksAsZero { return 0 }
                throw Refusal(words: forPerson(name(id)))
            }
            return try parse(text ?? "", currency: currency, locale: locale)
        }
        let exactEntries = exact, percentageEntries = percentage, shareEntries = shares, adjustmentEntries = adjustment
        switch kind {
        case .equal:
            return .equal
        case .payerOnly:
            return .payerOnly(payer: payer)
        case .exact:
            return .exact(entries: try roster.map { id in
                IdAmount(id: id, amountMinor: try required(exactEntries[id], of: id))
            })
        case .percentage:
            // Whole percents ("25") → basis points (2500). No floats; the
            // sum-to-100% rule is core's (D-03).
            return .percentage(entries: try roster.map { id in
                let text = percentageEntries[id] ?? ""
                // D-267 (decision 387 (10)): the live line reads a Percent row left blank as none, so core's
                // PercentMismatch holds Add with its own problem line; Save still wants a whole number in each.
                if blanksAsZero && isBlank(text) { return IdBps(id: id, bps: 0) }
                guard let percent = Int(text), percent >= 0 else {
                    throw CoreError.InvalidInput(
                        "percentage must be a whole number of percent"
                    )
                }
                return IdBps(id: id, bps: UInt64(percent) * 100)
            })
        case .shares:
            return .shares(entries: roster.map { id in
                IdWeight(id: id, weight: UInt64(shareEntries[id] ?? "0") ?? 0)
            })
        case .adjustment:
            return .adjustment(entries: try roster.map { id in
                IdAmount(id: id, amountMinor: try optional(adjustmentEntries[id]))
            })
        case .itemised:
            return .itemised(
                lines: try lines.map { line in
                    LineInput(
                        amountMinor: try optional(line.amount),
                        participants: line.who
                    )
                },
                taxMinor: try optional(tax),
                tipMinor: try optional(tip)
            )
        }
    }
}

/// D-248 (U29.3): when Add expense's amount takes the keyboard: a new expense, the first time its page appears (not back
/// from a choice page, not after a save error, never on Edit). Android's twin is `AmountFocus`.
enum AmountFocus {
    static func focusesOnOpen(editing: Bool, already: Bool) -> Bool { !editing && !already }
}
