import SwiftUI

/// D-217: the hero's first line is a kicker; in Vardr Labs it takes steel (the accent), as the Look Book's hero does.
enum HeroKicker {
    static func usesSteel(_ theme: AppTheme) -> Bool { theme == .vardr }
}

/// D-180: the Balance tab's words, one place; Android's twin is
/// `OverviewCopy` in OverviewTab.kt and the D-180 tests pin both.
enum OverviewCopy {
    /// Decision 122 (the founder): a group with a change of this phone's the cloud refused (parked). One quiet line, no
    /// count, no button. Android's twin is `OverviewCopy.COULD_NOT_SYNC`.
    static let couldNotSync = "One change could not sync. It is still on this phone."
    static let getBack = "You'll get back"
    static let owe = "You owe"
    static let settled = "You're all settled up"
    static let people = "People"
    static let settleUp = "Settle up"
    static func groups(_ n: Int) -> String { n == 1 ? "1 group" : "\(n) groups" }
    /// "You get back ₹900" / "You owe €32": a currency beside the headline.
    static func chip(_ minor: Int64, _ formatted: String) -> String {
        minor > 0 ? "You get back \(formatted)" : "You owe \(formatted)"
    }
    static func verb(_ minor: Int64) -> String { minor > 0 ? "owes you" : "you owe" }
    // A group's page.
    static let totalSpent = "Total spent"
    static let yourShare = "Your share"
    static let whereItWent = "Where the money went"
    static let whoOwes = "Who owes whom"
    static let recent = "Recent"
    static let noCategory = "No category"
    static let nothingYet = "Nothing here yet. Add your first expense with the + below."
    /// D-220 (L25): the line's parts; the group page's tile row joins them through `Separator.text`. The white line
    /// over a photo keeps `settlesIn` (a white separator).
    static func settlesInParts(people: Int, currency: String) -> [String] { [GroupCopy.people(people), "settles in \(currency)"] }
    static func settlesIn(people: Int, currency: String) -> String {
        settlesInParts(people: people, currency: currency).joined(separator: Separator.meta)
    }
    static func paid(_ who: String, _ formatted: String) -> String { "\(who) paid \(formatted)" }
    /// Basis points as a whole percent for the legend ("46%"); "<1%" for a
    /// slice that rounds to nothing.
    static func percent(_ bps: UInt32) -> String {
        let whole = (bps + 50) / 100
        return whole == 0 ? "<1%" : "\(whole)%"
    }
}

/// D-180: the category tree's two levels (SPEC §8.1: parents are headers,
/// only leaves are assigned). A group's page groups by parent; D-181's
/// two-step picker uses the same answers. Android's twin: `CategoryLevels`.
enum CategoryLevels {
    static var tree: CategoryTree { ffiCategoryTreeDefault() }

    /// The parent of a leaf id; nil for an unknown id or a parent itself.
    static func parent(of leaf: String?, in tree: CategoryTree) -> String? {
        guard let leaf, let c = tree.categories.first(where: { $0.id == leaf }) else { return nil }
        return c.parent
    }

    static func name(_ id: String?, in tree: CategoryTree) -> String {
        guard let id, let c = tree.categories.first(where: { $0.id == id }) else { return OverviewCopy.noCategory }
        return c.name
    }

    /// The parents, unarchived, in the tree's order.
    static func parents(_ tree: CategoryTree) -> [(id: String, name: String)] {
        tree.categories.filter { $0.parent == nil && !$0.archived }.map { ($0.id, $0.name) }
    }

    /// D-181: a sub-category survives a change of category only if it
    /// belongs to the new one.
    static func keep(_ leaf: String?, under parent: String?, in tree: CategoryTree) -> String? {
        guard let parent, self.parent(of: leaf, in: tree) == parent else { return nil }
        return leaf
    }

    /// One parent's unarchived leaves, in the tree's order.
    static func leaves(of parent: String?, in tree: CategoryTree) -> [(id: String, name: String)] {
        guard let parent else { return [] }
        return tree.categories.filter { $0.parent == parent && !$0.archived }.map { ($0.id, $0.name) }
    }
}

/// D-181: the two-step picker's words; Android's twin is `CategoryCopy`.
enum CategoryCopy {
    static let category = "Category"
    static let subcategory = "Sub-category"
    static let none = "None"
    static let choose = "Choose one"
    static func hint(_ parent: String) -> String { "Choose one to file it under \(parent)." }
}

/// A slice colour for "Where the money went": the tones, in order (D-249: Your spending's bars too).
func sliceColour(_ index: Int) -> Color {
    let tones: [GroupTone] = [.coral, .blue, .teal, .amber, .sky, .pink]
    return tones[index % tones.count].letter
}

private func money(_ minor: Int64, _ code: String) -> String {
    (try? ffiMoneyFormat(minorUnits: minor, currencyCode: code, locale: AppLocale.current)) ?? Placeholder.none
}

/// D-180: Balance across every group (the founder's canvas): what you get back
/// or owe, one total per currency and never converted; the people behind it;
/// and each group, which opens its page.
/// Home's one read: every group with its viewer, its people and (D-210)
/// the people removed from it, named, so a removed person at zero is taken
/// out of the cards and one who still owes is named. The screen and the
/// tests read Home through this. Android's twin is `HomeOverview.load`.
/// D-223: it also returns each group's settled blocks (E4's `ffiSettledProgress`, settlement currency first), read
/// from the same records, for the ledger cards' meters. Every expense goes to core, which scopes by the group's id (one
/// rule, core's, as Android's twin and the group page's blocks).
/// D-259: one member can write records whose sums are past i64. Such a group never blanks Home: core marks it
/// `overflowed` (its card says so, it has no meter), a group whose settled meter alone is out of range has no meter,
/// and any other error still fails the read.
enum HomeOverview {
    static func load(_ store: LedgerStore) throws
        -> (named: [NamedGroupWire], overview: OverviewOut, progress: [String: [SettledProgressOut]]) {
        let named = try store.namedGroups()
        let expenses = try store.loadExpenses()
        let settlements = try store.loadSettlements().map(\.asInput)
        let redistributions = try store.loadRedistributions()
        let overview = try overview(named: named, removed: try store.removedPeople(), expenses: expenses,
                                    settlements: settlements, redistributions: redistributions)
        var progress: [String: [SettledProgressOut]] = [:]
        let overflowed = Set(overview.groups.filter(\.overflowed).map(\.groupId))
        for n in named where !overflowed.contains(n.group.id) {
            let id = n.group.id
            progress[id] = SettledSummary.blocks(
                try settledOrNone {
                    try ffiSettledProgress(expenses: expenses.map(\.asInput),
                                           settlements: settlements, redistributions: redistributions, group: id)
                },
                settlementCurrency: n.group.settlementCurrency)
        }
        return (named, overview, progress)
    }

    /// The one `ffiOverview` call Home makes: the viewer's nets per group.
    private static func overview(named: [NamedGroupWire], removed: [String: [MemberWire]], expenses: [LedgerStore.ExpenseDTO],
                                 settlements: [SettlementInput], redistributions: [RedistributionInput]) throws -> OverviewOut {
        try ffiOverview(
            groups: named.map {
                OverviewGroupIn(groupId: $0.group.id, viewer: $0.selfId, members: $0.members,
                                removed: removed[$0.group.id] ?? [])
            },
            expenses: expenses.map(\.asInput),
            settlements: settlements,
            redistributions: redistributions
        )
    }

    /// D-265: the same overview for the Groups tab's amount sort (its own vault read). Android's twin is
    /// `HomeOverview.overviewOf(store, named)`.
    static func overview(_ store: LedgerStore, named: [NamedGroupWire]) throws -> OverviewOut {
        try overview(named: named, removed: try store.removedPeople(), expenses: try store.loadExpenses(),
                     settlements: try store.loadSettlements().map(\.asInput), redistributions: try store.loadRedistributions())
    }

    /// D-259: one group's settled blocks, or none (no meter) when core says its sums are out of range (`Overflow`);
    /// any other error is thrown, as before. Android's twin is `HomeOverview.settledOrNone`.
    static func settledOrNone(_ read: () throws -> [SettledProgressOut]) throws -> [SettledProgressOut] {
        do {
            return try read()
        } catch CoreError.Overflow {
            return []
        }
    }

    /// D-259: whether core marked the group's amounts too large to add up.
    static func tooLarge(_ overview: OverviewOut?, group id: String) -> Bool {
        overview?.groups.first { $0.groupId == id }?.overflowed ?? false
    }
}

/// D-227 (a): every tab's stack stays alive on iOS (D-180), so the others read again only when the sync revision moves.
/// The completions in this file call it after their own read where another tab shows what changed: Balance's new group
/// and your name, and the group page's People (a person added or renamed: Groups' count, the names on Expenses and
/// Settle up). Android composes only the selected tab, which reads on every visit, so it has no twin.
@MainActor
enum OverviewActions {
    static func changed(_ status: SyncStatus = .shared) { status.changed() }
}

/// D-248 (U30.6, decision 185): a group just created opens its page, pushed on Home's stack, so Back lands on Home (which
/// lists it); the next thing a person does is add people or an expense there. Every create path asks once its sheet has
/// gone (New group from Home, from Groups, and the welcome's Start a group); Home opens it (`OverviewScreen`). The first
/// group's big moment is the window's overlay, so it still plays over the page. Android's twin opens the group's route.
/// D-248 fix wave (review M7): a request names the Home it is for (`root`, the shell's generation of Home's stack), so
/// only the new Home takes it: a Home being torn down for a rebuilt stack never takes the group with it, whichever sees
/// the request first. No turn of the run loop is relied on.
@MainActor @Observable
final class GroupOpening {
    static let shared = GroupOpening()

    struct Request: Equatable {
        let groupID: String
        let root: Int
    }

    private(set) var pending: Request?

    func request(_ groupID: String, root: Int) { pending = Request(groupID: groupID, root: root) }

    /// The group to open, once, for the Home of generation `root`; nil (and the request kept) for any other Home.
    func take(root: Int) -> String? {
        guard let pending, pending.root == root else { return nil }
        self.pending = nil
        return pending.groupID
    }
}

/// The group page Home pushes for `GroupOpening`.
/// D-265 fix wave (Minor 5): what Home reads in one pass off the main thread.
struct HomeRead {
    let named: [NamedGroupWire]
    let overview: OverviewOut
    let progress: [String: [SettledProgressOut]]
    let feed: ActivityFeed.Loaded
    let order: [GroupOrderIn]
    /// D-268 (decisions 372, 380): the hero's two group rows, core's, from the same overview and names.
    let insights: OverviewInsightsOut
}

struct OpenedGroup: Hashable, Identifiable {
    let id: String
}

struct OverviewScreen: View {
    /// D-248 fix wave (review M7): this Home's generation (HomeShell's `roots[.balance]`): it takes only a
    /// `GroupOpening` request made for it.
    var root = 0
    var onSettle: () -> Void
    /// D-272: the hero's "See all N groups" opens the Groups tab (the shell's).
    var onSeeGroups: () -> Void = {}
    /// D-272 (decision 411): whether the headline (the date and greeting) has scrolled under the bar, where the bar's
    /// inline "Balance" takes over (`BalanceHeadline.titleShown`).
    @State private var titleShown = false
    @Environment(\.motionReduced) private var reduceMotion

    @State private var groups: [NamedGroupWire] = []
    /// D-265: core's ordering inputs, read with Home, and the Groups tab's three settings: "Your ledgers" shows the
    /// Groups tab's order (pins, then the sort), and follows a tap or an arrival at once.
    @State private var orderInputs: [GroupOrderIn] = []
    /// D-265 fix wave (Minor 7): core's layout once per change of what it reads, not once per body evaluation.
    @State private var orderMemo = GroupLayoutMemo()
    /// D-265 fix wave (Minor 5): the newest read; an older one that lands after it is dropped.
    @State private var homeGeneration = 0
    @AppStorage(GroupOrderPrefs.orderKey) private var storedOrder = ""
    @AppStorage(GroupOrderPrefs.pinsKey) private var storedPins = ""
    @AppStorage(GroupOrderPrefs.sortKey) private var storedSort = ""
    @AppStorage(DefaultCurrency.storageKey) private var currencyRaw: String?
    @State private var overview: OverviewOut?
    /// D-268: the growing hero's group rows (core's), read with Home.
    @State private var insights: OverviewInsightsOut?
    /// D-223: each group's settled blocks (the cards' meters) and Lately's read, both from `load()`.
    @State private var progress: [String: [SettledProgressOut]] = [:]
    @State private var lately = ActivityFeed.Loaded()
    /// R4: the clock Lately's relative words are read against. Every `load()` takes a fresh one, so a kept-alive Home
    /// that comes back on screen shows the current minutes (Android's `HomeKeep` re-reads the same way).
    @State private var nowMs: UInt64 = RelativeWhen.nowMs
    /// R4: false until Home's first appearance, which the `.task` below already reads for; later ones re-read.
    @State private var appearedOnce = false
    /// The expense a Lately row opened; its destination hangs on the always-present container (CLAUDE.md 10.1).
    @State private var latelyOpen: LatelyOpen?
    /// "See all" (A1): the whole-ledger Activity, pushed from the same container (the card can vanish, M1).
    @State private var seeAll = false
    /// D-248 (U30.6): the group just created, pushed from the same container.
    @State private var openedGroup: OpenedGroup?
    /// The group Home's own New group made, opened once its sheet has gone.
    @State private var createdID: String?
    @State private var needsYourName = false
    @State private var askingName = false
    @State private var creating = false
    @State private var loaded = false
    @State private var error: String?
    /// C2: nil until read; `.none` shows the card that asks for a username.
    @State private var usernameState: UsernameState?
    /// C2: the card's step, owned here and presented from the outer Group:
    /// the cards sit in branches a sync can flip (empty Home becomes the
    /// list), and a sheet on a card was torn down with it (the D-208 class).
    @State private var pickingUsername = false
    /// D-249 (decisions 163, 189): Your spending, read with Home; the card's switch and Spending on Home are this phone's.
    @State private var spending: SpendingLoad.Loaded?
    @State private var spendingFailed = false
    @AppStorage(SpendingPrefs.viewKey) private var spendingViewRaw = SpendingPrefs.justMeRaw
    @AppStorage(SpendingPrefs.onHomeKey) private var spendingOnHome = true
    @State private var openSpending = false
    /// The no-group hero's quiet links (decision 165), pushed from the always-present container (the hero goes once a
    /// group exists).
    @State private var joining = false
    @State private var importing = false
    @State private var myName: String?
    @State private var myAvatar: Avatar = .none
    /// The tile's name and picture follow a profile change (the welcome saves your name while Home waits under it).
    @AppStorage(LedgerStore.profileRevisionKey) private var profileRevision = 0

    private var store: LedgerStore { LedgerStore.defaultStore() }

    private var spendingView: Binding<SpendingView> {
        Binding(get: { SpendingPrefs.view(spendingViewRaw) }, set: { spendingViewRaw = SpendingPrefs.raw($0) })
    }

    /// D-250: Home's people keyed by name and currency, each repeat numbered (`MotionKeys.unique`).
    static func personKeys(_ people: [PersonNetOut]) -> [String] {
        MotionKeys.unique(people.map { "\($0.name)/\($0.currencyCode)" })
    }

    /// D-250: what Home shows, for RowsMotion: the hero's kind, the ledger cards, the spending card, Lately's entries and
    /// the people.
    private var homeShape: [String] {
        let hero = loaded && error == nil && HomeHero.kind(groupCount: groups.count) == .noGroup ? "ask"
            : (overview?.totals.isEmpty == false ? "owes" : "settled")
        // D-268, D-272: + the hero's facts as one block (they appear and leave as a block; Android's MovingRows key).
        return [hero, spendingOnHome ? "spending" : "none"] + (heroFacts.isEmpty ? [] : ["facts"]) + groups.map(\.group.id)
            + lately.entries.map(\.id) + Self.personKeys(overview?.people ?? [])
    }

    var body: some View {
        // A container, not a Group: a Group hands its modifiers (the sheets
        // below) to whichever branch shows, so a branch flip tore them down.
        ZStack {
            if needsYourName {
                empty(title: String(localized: "Add your name"),
                      detail: String(localized: "This ledger has a group from before names existed. Add your name once; you will see yourself as \"Name (You)\".")) {
                    Button("Add your name") { askingName = true }.buttonStyle(PrimaryButtonStyle())
                }
            } else {
                // D-268 (decision 375): in Aurora Balance ends on its scene, the page's last child bleeding under the tab
                // bar to the scroller's end; a page shorter than the screen still ends on it (the content fills the
                // viewport and the scene sits at its foot). D-272 (decision 411): every word on Balance's night sky is a
                // star zone (`starZone`: no star under it), and the sky's one soft fade from the top (`BalanceVeil`) keeps
                // the curtains under it to its floor: no scrim per word.
                GeometryReader { viewport in
                let scene = BalanceSky.shows(AppearanceState.shared.theme) && loaded
                ScrollView {
                  VStack(alignment: .leading, spacing: 0) {
                    VStack(alignment: .leading, spacing: 14) {
                        // D-272 (decision 411): no large title (and so no Norse ornament under one): the date and the
                        // greeting are the page's headline, in the bar's band beside the account glyph at rest.
                        headline
                        VStack(alignment: .leading, spacing: 14) {
                        // C2: an account signed in before usernames were asked.
                        // D-254 look fix (item 1): only once the account is approved.
                        if UsernameCard.shows(usernameState, approval: Approval.shared.state) {
                            UsernameCard { pickingUsername = true }
                        }
                        // D-249 (decision 165): with no group yet the hero asks; it replaces the old empty state.
                        if loaded && error == nil && HomeHero.kind(groupCount: groups.count) == .noGroup {
                            noGroupHero
                        } else if let overview {
                            // D-268 (decision 364): the hero grows only as far as it has something to say.
                            growingHero(overview)
                        }
                        }
                        // D-223 (Design 1, L52): "Your ledgers" and the grid; the old per-group scroller went (L55).
                        if !groups.isEmpty {
                            section(LedgerCopy.title)
                            let ledgers = GroupOrdering.ordered(groups, orderMemo.layout(
                                orderInputs, order: storedOrder, pins: storedPins, sort: storedSort,
                                currency: DefaultCurrency.current(stored: currencyRaw)))
                            LedgerGrid(count: ledgers.count) { i in AnyView(ledgerCard(ledgers[i])) }
                        }
                        // D-249 (decision 163): Your spending, full width under the ledgers; Spending on Home hides it.
                        if loaded && spendingOnHome {
                            section(SpendingCopy.title)
                            SpendingCard(loaded: spending, failed: spendingFailed, view: spendingView, name: myName, avatar: myAvatar) {
                                openSpending = true
                            }
                        }
                        // D-223 (L53): the newest three of the feed; hidden when there is none.
                        if !lately.entries.isEmpty {
                            LatelyCard(feed: lately, nowMs: nowMs, onSeeAll: { seeAll = true }) { latelyOpen = $0 }
                        }
                        if let people = overview?.people, !people.isEmpty {
                            section(OverviewCopy.people)
                            // D-250: keyed by the person and currency (`personKeys`), never the place: a person settled
                            // leaves and the rest close up.
                            let keyed = Array(zip(Self.personKeys(people), people))
                            VStack(spacing: 0) {
                                ForEach(Array(keyed.enumerated()), id: \.element.0) { i, pair in
                                    if i > 0 { Divider().overlay(Tokens.hairline) }
                                    personRow(pair.1)
                                }
                            }
                            .glassCard(padding: 14)
                        }
                        if let error {
                            Text(verbatim: error).font(TypeRole.body()).foregroundStyle(Tokens.owed).glassCard()
                                .transition(.reveal)
                        }
                    }
                    // D-250: Home's rows move: a ledger card, a person, a Lately entry, the hero's kind; the error line
                    // rises in. (Amounts roll by themselves, MoneyChange.)
                    .rowsMotion(homeShape)
                    .reveals(error)
                    if scene {
                        // D-268: the scene ends the page: at least the stack's 14 above it, and the rest of a short page.
                        Spacer(minLength: 14)
                        BalanceSceneView(width: viewport.size.width)
                            .padding(.horizontal, -BalanceSky.side)
                            // Its last points run under the tab bar to the scroller's end: the page's bottom padding and
                            // the bar's room (`ShellBar.reserved`), not the home indicator's (Android's scene likewise
                            // ends at the system navigation bar: the look's pairs measured it).
                            .padding(.bottom, -(16 + ShellBar.reserved))
                    }
                  }
                    // The content fills the viewport (less the page padding, the headline's band added) when the scene ends it.
                    .frame(minHeight: scene ? viewport.size.height - BalanceHeadline.topInset - 16 : nil, alignment: .top)
                    .padding(.horizontal, 16)
                    .padding(.bottom, 16)
                    // D-272: the content starts at the bar's top, not under it (`BalanceHeadline.topInset`).
                    .padding(.top, BalanceHeadline.topInset)
                    .shellScrollTop() // D-205
                }
                // Decision 393: Balance's sky reads its words' zones (WordZonesKey) and shades its stars out of them.
                .backgroundPreferenceValue(WordZonesKey.self) { zones in PageArt(sky: .balance, zones: zones) }
                }
            }
        }
        .navigationTitle("Balance")
        // D-272 (decision 411): no large title; the bar's inline "Balance" shows once the headline has scrolled under the
        // bar (Android's TabRootScaffold `headline`), in TitleStyle's inline font, faded as the large title's was.
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .principal) {
                BalanceInlineTitle()
                    .opacity(titleShown ? 1 : 0)
                    .animation(reduceMotion ? nil : .easeInOut(duration: 0.15), value: titleShown)
                    .accessibilityHidden(!titleShown)
                    .barTint()
            }
        }
        .navigationDestination(item: $latelyOpen) { open in
            ExpenseDetailView(store: store, expenseID: open.expenseID, named: open.named)
        }
        .navigationDestination(isPresented: $seeAll) {
            ActivityScreen(store: store, group: nil)
        }
        .navigationDestination(item: $openedGroup) { opened in
            GroupPageScreen(groupID: opened.id)
        }
        .navigationDestination(isPresented: $openSpending) { SpendingScreen() }
        .navigationDestination(isPresented: $joining) {
            JoinPasteScreen(store: store) { _ in
                NotificationCenter.default.post(name: .skiptiLedgerImported, object: nil)
            }
        }
        .navigationDestination(isPresented: $importing) { ImportFlowScreen() }
        .onChange(of: spendingViewRaw) { loadSpending() }
        .onChange(of: profileRevision) { loadSpending() }
        // D-248 (U30.6): a group made elsewhere (Groups, the welcome) opens here, on Home's stack.
        .onChange(of: GroupOpening.shared.pending, initial: true) { _, _ in
            if let id = GroupOpening.shared.take(root: root) { openedGroup = OpenedGroup(id: id) }
        }
        .task(id: SyncStatus.shared.revision) {
            load()
            await loadUsername()
        }
        .onAppear {
            // R4: back from a pushed screen or another tab: read again, so Lately's words are current.
            if appearedOnce { load() }
            appearedOnce = true
        }
        .sheet(isPresented: $creating, onDismiss: {
            // D-248 (U30.6): the new group's page, once the sheet has gone.
            if let id = createdID { createdID = nil; openedGroup = OpenedGroup(id: id) }
        }) {
            NavigationStack {
                CreateGroupSheet(store: store, needsYourName: (try? store.ensureSelf())?.name == nil) { created in
                    createdID = created.group.id
                    creating = false
                    load()
                    OverviewActions.changed()
                }
            }
        }
        .usernamePickSheet(isPresented: $pickingUsername, store: store) { Task { await loadUsername() } }
        .sheet(isPresented: $askingName) {
            NavigationStack {
                YourNameSheet(store: store) {
                    askingName = false
                    load()
                    OverviewActions.changed()
                }
            }
        }
    }

    /// Runs on every sync revision: once the account has a username it never
    /// loses one (C2: changed, never removed), so the cloud is not asked again.
    /// A failed read (nil) keeps what was known (UsernameState.merge).
    private func loadUsername() async {
        guard Account.shared.isSignedIn else { usernameState = nil; return }
        if let known = usernameState, known != UsernameState.none { return }
        let read = await People.accountUsername()
        usernameState = UsernameState.merge(known: usernameState, read: read, signedIn: Account.shared.isSignedIn)
    }

    /// D-265 fix wave (Minor 5): Home's reads run off the main thread (measured on a 3,000-record vault, the fix wave's
    /// report: about 190 ms on the simulator's main thread, 785 ms the first time), then land on it together; a read
    /// that a newer one overtook is dropped. Android's twin reads on `Dispatchers.IO`.
    private func load() {
        let store = self.store
        homeGeneration += 1
        let generation = homeGeneration
        DispatchQueue.global(qos: .userInitiated).async {
            let read: Result<HomeRead, Error>
            do {
                let home = try HomeOverview.load(store)
                // Views-extra 2: Lately is read here, inside Home's own catch: a failed read is the error line (the last
                // good Home stays, as Android's), never an empty feed. Home only reads it; Activity marks it seen. Only
                // with groups (Android's condition): every entry is a group's, and the read reaches `ensureSelf`, which
                // would write the self record on a fresh phone.
                let feed = home.named.isEmpty ? ActivityFeed.Loaded() : try ActivityFeed.load(store, group: nil)
                let order = GroupOrdering.read(store, named: home.named, overview: home.overview)
                read = .success(HomeRead(named: home.named, overview: home.overview, progress: home.progress, feed: feed,
                                         order: order, insights: ffiOverviewInsights(overview: home.overview, named: home.named)))
            } catch {
                read = .failure(error)
            }
            DispatchQueue.main.async {
                guard generation == homeGeneration else { return }
                switch read {
                case .success(let home):
                    overview = home.overview
                    groups = home.named
                    orderInputs = home.order
                    insights = home.insights
                    progress = home.progress
                    lately = home.feed
                    nowMs = RelativeWhen.nowMs
                    needsYourName = false
                    error = nil
                    loadSpending()
                case .failure(LedgerStore.GroupStoreError.needsYourName):
                    needsYourName = true
                case .failure(let error):
                    self.error = String(localized: "Could not load the ledger. \(String(describing: error))")
                }
                loaded = true
            }
        }
    }

    /// D-249: this month's Your spending in the card's view, your name and picture for its tile. A failed read says so on
    /// the card (fix wave M2: never "Nothing yet this month", which is not known).
    private func loadSpending() {
        (spending, spendingFailed) = SpendingLoad.cardRead {
            try SpendingLoad.load(store, month: .current(), view: SpendingPrefs.view(spendingViewRaw))
        }
        let me = try? store.loadSelf()
        myName = me?.name
        myAvatar = (try? store.loadAvatar()) ?? .none
    }

    /// D-249 (decision 165): the hero with no group yet: it asks, if they want to. One filled button; Join and Import are
    /// quiet links opening today's flows. Just me never counts in the hero.
    private var noGroupHero: some View {
        heroCard(kicker: NoGroupHeroCopy.kicker) {
            VStack(alignment: .leading, spacing: 4) {
                Text(verbatim: NoGroupHeroCopy.title).font(TypeRole.display(28, weight: 700)).foregroundStyle(Tokens.onHero)
                heroDim(Text(verbatim: NoGroupHeroCopy.line))
            }
            Button(NoGroupHeroCopy.create) { creating = true }
                .buttonStyle(HeroButtonStyle())
            HStack(spacing: 6) {
                Spacer(minLength: 0)
                heroLink(NoGroupHeroCopy.join) { joining = true }
                heroDim(Text(verbatim: Separator.meta)).accessibilityHidden(true)
                heroLink(NoGroupHeroCopy.importLink) { importing = true }
                Spacer(minLength: 0)
            }
        }
    }

    /// D-249: the no-group hero's dim lines, in the hero line's face.
    private func heroDim(_ text: Text) -> some View {
        text.font(TypeRole.body(TypeScale.heroLine)).foregroundStyle(Tokens.onHero.opacity(0.82))
    }

    /// The hero's card (D-249; D-268: the no-group hero's, and the growing hero's ground in Norse and Vardr Labs through
    /// the same `HeroGround`): the kicker, the content, the clipped art and Norse's glow.
    private func heroCard<Content: View>(kicker: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            Text(verbatim: kicker)
                .microLabelFont(TypeScale.dateLine)
                .foregroundStyle(HeroKicker.usesSteel(AppearanceState.shared.theme) ? Tokens.accent : Tokens.onHero.opacity(0.82))
            content()
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .modifier(HeroGround(onSky: false))
    }

    private func heroLink(_ title: String, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(verbatim: title)
                .font(TypeRole.label(TypeScale.heroLine))
                .underline()
                .foregroundStyle(Tokens.onHero)
                .frame(minHeight: 44)
                .padding(.horizontal, 6)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    /// D-272 (decision 411): the page's headline: the date and the greeting (D-206), stopping short of the bar's account
    /// glyph (`BalanceHero.headlineEnd`), its lines star zones on the night sky; its bottom against the bar's top decides
    /// when the bar's inline title shows. Android's TabRootScaffold `headline` with `HomeGreeting`.
    private var headline: some View {
        HomeGreeting(store: store, skyRuns: true)
            .padding(.trailing, BalanceHero.headlineEnd)
            .background {
                GeometryReader { g in
                    Color.clear.onChange(of: g.frame(in: .global).maxY, initial: true) { _, bottom in
                        let shown = BalanceHeadline.titleShown(bottomBelowBarTop: bottom - BalanceHeadline.barTop,
                                                               height: g.size.height)
                        if shown != titleShown { titleShown = shown }
                    }
                }
            }
    }

    /// D-268, D-272 (decision 411, direction A "Calm"): the hero says one thing big. One short kicker, the big number (the
    /// mixed state's two, each with its word; the settled line), any other currency on one quiet line, ONE line of
    /// context (the group count and this month's spend), the two facts side by side (owes you most, you owe most:
    /// decision 372's rows; soft surfaces, no tile and no border), then Settle up as one filled pill with "See all N
    /// groups" beside it. The same layout in every theme, on the page's own ground in the page's inks (Norse and Vardr
    /// Labs drop D-268's hero card: the calmer, and their inks are the page's own, already measured there). Every word on
    /// Balance's night sky is a star zone. Android's twin is `GrowingHero`.
    private func growingHero(_ o: OverviewOut) -> some View {
        let state = BalanceHero.state(o.totals)
        let facts = heroFacts
        let spentText = spending?.out.currencies.first.flatMap { c in
            BalanceHero.spentShows(c, spendingOnHome: spendingOnHome) ? money(Int64(c.totalMinor.magnitude), c.currencyCode) : nil
        }
        let kicker = BalanceHero.kicker(state)
        let others = BalanceHero.others(o.totals)
        // iOS only, past Android's largest text (200%): the facts and the actions stack (`stacks`), so no name breaks
        // mid-word in a half-width column and Settle up never wraps into a blob (the fix wave's look at AX5).
        let stacked = BalanceHero.stacks(AppearanceState.shared.contentSizeCategory)
        let factRow = stacked ? AnyLayout(VStackLayout(alignment: .leading, spacing: BalanceHero.factGap))
            : AnyLayout(HStackLayout(alignment: .top, spacing: BalanceHero.factGap))
        let actionRow = stacked ? AnyLayout(VStackLayout(alignment: .leading, spacing: 0))
            : AnyLayout(HStackLayout(spacing: BalanceHero.actionGap))
        return VStack(alignment: .leading, spacing: 0) {
            if let kicker {
                Text(verbatim: kicker).font(TypeRole.body(TypeScale.balanceLine, weight: 500)).foregroundStyle(Tokens.textDim)
                    .starZone()
            }
            Group {
                switch state {
                case .owed, .owe:
                    bigAmount(BalanceHero.amounts(o.totals)[0], size: TypeScale.balanceAmount, ink: Tokens.text).starZone()
                case .mixed:
                    FlowLayout(spacing: BalanceHero.twoGap, lineSpacing: BalanceHero.gap) {
                        ForEach(BalanceHero.amounts(o.totals), id: \.currencyCode) { a in
                            VStack(alignment: .leading, spacing: 0) {
                                bigAmount(a, size: TypeScale.balanceAmounts, ink: Tokens.text)
                                Text(verbatim: a.amountMinor > 0 ? BalanceHeroCopy.owed : BalanceHeroCopy.owe)
                                    .font(TypeRole.body(TypeScale.balanceLine, weight: 500)).foregroundStyle(Tokens.textDim)
                            }
                            .accessibilityElement(children: .combine)
                            .starZone()
                        }
                    }
                case .settled:
                    Text(verbatim: OverviewCopy.settled).font(TypeRole.display(TypeScale.balanceSettled, weight: 700))
                        .foregroundStyle(Tokens.text)
                        .starZone()
                }
            }
            .padding(.top, kicker == nil ? 0 : BalanceHero.gap)
            // Every other currency (never converted, never hidden), one quiet line.
            if !others.isEmpty {
                Separator.text(others.map { OverviewCopy.chip($0.amountMinor, money(Int64($0.amountMinor.magnitude), $0.currencyCode)) },
                               size: TypeScale.balanceLine)
                    .font(TypeRole.body(TypeScale.balanceLine)).foregroundStyle(Tokens.textDim)
                    .starZone()
                    .padding(.top, BalanceHero.gap)
            }
            Separator.text(BalanceHero.context(groups: groups.count, spent: spentText), size: TypeScale.balanceLine)
                .font(TypeRole.body(TypeScale.balanceLine)).foregroundStyle(Tokens.textDim)
                .starZone()
                .padding(.top, BalanceHero.contextAbove)
            if !facts.isEmpty {
                // The artboard's two columns: a missing fact leaves its column empty.
                factRow {
                    ForEach(facts, id: \.kind.key) { heroFact($0) }
                    if facts.count == 1 && !stacked { Color.clear.frame(maxWidth: .infinity, maxHeight: 0) }
                }
                .fixedSize(horizontal: false, vertical: true)
                .padding(.top, BalanceHero.factsAbove)
            }
            actionRow {
                // Decision 411 (supersedes 376's chip): Settle up is one filled primary pill.
                if BalanceHero.settles(state) {
                    Button(OverviewCopy.settleUp, action: onSettle)
                        .buttonStyle(PrimaryButtonStyle(compact: true, pill: true))
                        .accessibilityHint(Text(verbatim: BalanceHeroCopy.settleHint))
                }
                Button(action: onSeeGroups) {
                    Text(verbatim: BalanceHeroCopy.seeAllLine(groups.count))
                        .font(TypeRole.label(TypeScale.balanceLine)).foregroundStyle(Tokens.groundAccent)
                        .starZone()
                        .frame(minHeight: 48)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityHint(Text(verbatim: BalanceHeroCopy.openGroups))
            }
            .padding(.top, BalanceHero.actionsAbove)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.top, BalanceHero.heroAbove)
        .padding(.bottom, BalanceHero.heroBelow)
    }

    /// D-268, D-272: the hero's facts from core's insights (decisions 372, 380).
    private var heroFacts: [BalanceHero.Fact] {
        guard let overview else { return [] }
        return BalanceHero.facts(BalanceHero.state(overview.totals), insights: insights)
    }

    /// D-268: a big amount: core's string of its size (the direction is the kicker's or the word's), rolling when it
    /// changes (D-250), shrinking to fit (never cut), tracked as the prototype's -0.03 em.
    private func bigAmount(_ a: CurrencyAmountOut, size: CGFloat, ink: Color) -> some View {
        let drawn = TypeRole.numericUIFont(size, weight: 700, relativeTo: .largeTitle,
                                           category: AppearanceState.shared.contentSizeCategory,
                                           theme: AppearanceState.shared.theme).pointSize
        return Text(verbatim: money(Int64(a.amountMinor.magnitude), a.currencyCode))
            .font(TypeRole.numeric(size, weight: 700, relativeTo: .largeTitle))
            .tracking(drawn * BalanceHero.amountTracking)
            .foregroundStyle(ink)
            .minimumScaleFactor(0.6).lineLimit(1)
            .moneyChange(a.amountMinor)
    }

    /// D-272: one fact, a soft surface (the theme's card ground without its rim, shadow, edge or frame marks: decision
    /// 411's "no borders"): a dot in the fact's colour and its title, the group, the amount in its colour (colour is never
    /// the only carrier: the title says the direction). A tap opens the group. Android's twin is `HeroFact`.
    private func heroFact(_ fact: BalanceHero.Fact) -> some View {
        let theme = AppearanceState.shared.theme
        let ink = fact.kind == .owedMost ? Tokens.owing : Tokens.owed
        return Button {
            openedGroup = OpenedGroup(id: fact.groupId)
        } label: {
            VStack(alignment: .leading, spacing: BalanceHero.factLineGap) {
                HStack(spacing: BalanceHero.dotGap) {
                    Circle().fill(ink).frame(width: BalanceHero.dot, height: BalanceHero.dot)
                    Text(verbatim: fact.title).font(TypeRole.body(TypeScale.factTitle)).foregroundStyle(Tokens.textDim)
                }
                // Two lines before an ellipsis: a long group name at a large text size wraps (the look at AX medium).
                Text(verbatim: fact.value).font(TypeRole.name(TypeScale.factName)).foregroundStyle(Tokens.text)
                    .lineLimit(2).truncationMode(.tail)
                Text(verbatim: money(BalanceHero.shownMinor(fact), fact.currency))
                    .font(TypeRole.numeric(TypeScale.factAmount, weight: 600)).foregroundStyle(ink)
                    .lineLimit(1).minimumScaleFactor(0.6)
                    .moneyChange(fact.minor)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .padding(BalanceHero.factPad)
            .glassCard(radius: BalanceHero.factRadius, padding: 0, soft: true)
            .contentShape(ThemeArt.cardShape(theme, radius: BalanceHero.factRadius))
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityHint(Text(verbatim: BalanceHeroCopy.openGroup))
    }

    private func personRow(_ p: PersonNetOut) -> some View {
        let names = p.groupIds.compactMap { id in groups.first { $0.group.id == id }?.group.name }
        let colour = p.netMinor > 0 ? Tokens.owing : Tokens.owed
        return HStack(spacing: 12) {
            // D-213 (fix wave 2): the shared avatar, so it follows the theme's person shape.
            PersonAvatar(name: p.name, size: 40)
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: p.name).font(TypeRole.name(16)).foregroundStyle(Tokens.text)
                Text(verbatim: names.joined(separator: ", ")).font(TypeRole.body(13)).foregroundStyle(Tokens.textDim)
            }
            Spacer(minLength: 8)
            VStack(alignment: .trailing, spacing: 2) {
                Text(verbatim: OverviewCopy.verb(p.netMinor)).font(TypeRole.label(12)).foregroundStyle(colour)
                Text(verbatim: money(Int64(p.netMinor.magnitude), p.currencyCode))
                    .font(TypeRole.numeric(17, weight: 600)).foregroundStyle(colour)
                    .moneyChange(p.netMinor)
            }
        }
        .padding(.vertical, 10)
        .accessibilityElement(children: .combine)
    }

    /// D-223 (L54): a group's ledger card; the whole card opens the group's page.
    private func ledgerCard(_ named: NamedGroupWire) -> some View {
        NavigationLink {
            GroupPageScreen(groupID: named.group.id)
        } label: {
            LedgerCard(name: named.group.name,
                       nets: overview?.groups.first { $0.groupId == named.group.id }?.nets ?? [],
                       blocks: progress[named.group.id] ?? [],
                       tooLarge: HomeOverview.tooLarge(overview, group: named.group.id)) { size in
                GroupTile(group: named.group, size: size)
            }
        }
        .buttonStyle(.plain)
        .accessibilityHint(Text(verbatim: GroupsCopy.openHint))
    }

    private func section(_ text: String) -> some View {
        // D-272: Home's section labels are star zones on Balance's night sky (the label's own bounds, under its top padding).
        Text(verbatim: text).sectionLabel().foregroundStyle(Tokens.text).starZone().padding(.top, 4)
    }

    private func empty<A: View>(title: String, detail: String, @ViewBuilder action: () -> A) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            // D-272: the headline here too (Android's TabRootScaffold shows it over every state but the first read), then
            // the empty state's words, star zones on the night sky.
            headline
            VStack(alignment: .leading, spacing: 12) {
                Text(verbatim: title).font(TypeRole.name(TypeScale.emptyTitle)).foregroundStyle(Tokens.text).starZone()
                Text(verbatim: detail).font(TypeRole.body()).foregroundStyle(Tokens.textDim).starZone()
                action()
            }
        }
        .padding(.horizontal, 16)
        .padding(.bottom, 16)
        .padding(.top, BalanceHeadline.topInset)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        // D-268 (decision 375): Balance's root draws its own sky (Aurora: the 150 twinkling stars), the empty state too;
        // decision 393: shading its stars out of the words' zones.
        .backgroundPreferenceValue(WordZonesKey.self) { zones in PageArt(sky: .balance, zones: zones) }
    }
}

extension OverviewCopy {
    static let settledShort = "Settled"
    static let openExpense = "Opens the expense, to edit or delete it"
}

extension GroupTone {
    /// A person's avatar tone: the sum of the name's Unicode scalars
    /// (lower-cased) modulo six, so the same name looks the same on both
    /// shells and on every launch (Swift's `hashValue` changes per launch).
    static func person(_ name: String) -> GroupTone {
        let sum = name.lowercased().unicodeScalars.reduce(0) { $0 &+ Int($1.value) }
        return allCases[sum % allCases.count]
    }
}

/// The hero's button: an `onHero` fill with the hero ground's own colour for the words.
private struct HeroButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        HeroButtonBody(configuration: configuration)
    }
}

/// D-212: drawn in a View (as `PrimaryButtonBody`), so the `AppearanceState`
/// reads in `TypeRole` and the radius are tracked and a theme change redraws it.
private struct HeroButtonBody: View {
    let configuration: ButtonStyle.Configuration

    var body: some View {
        let theme = AppearanceState.shared.theme
        if ButtonLook.of(theme) == .outlined {
            // D-220 (L24): Vardr Labs' hero button is outlined like its main button: transparent, a 1 pt onHero
            // border, the words onHero, uppercase at .08 em, square; pressed, an onHero film at the chips' opacity
            // (art.py section 14 measures words and film).
            configuration.label
                .font(TypeRole.label(16))
                .textCase(ButtonLook.labelCase(theme, keepsCase: false))
                .tracking(ButtonLook.tracking(16))
                .frame(maxWidth: .infinity)
                .padding(.vertical, 12)
                .contentShape(Rectangle())
                .foregroundStyle(Tokens.onHero)
                .background(Tokens.onHero.opacity(configuration.isPressed ? Aurora.heroChipOpacity : 0))
                .overlay(Rectangle().strokeBorder(Tokens.onHero, lineWidth: 1))
        } else {
            configuration.label
                .font(TypeRole.label(16))
                .frame(maxWidth: .infinity)
                .padding(.vertical, 12)
                .background(Tokens.onHero.opacity(configuration.isPressed ? 0.85 : 1), in: ThemeArt.controlShape(theme))
                .foregroundStyle(Tokens.heroStart)
        }
    }
}

/// The hero card's ground (D-249's, shared by both heroes since D-268): padding 20, the clipped art and Norse's edge glow.
/// D-268: on Balance's sky (Aurora) the growing hero has none (the whole page is the hero's sky, as drawn).
private struct HeroGround: ViewModifier {
    let onSky: Bool

    func body(content: Content) -> some View {
        if onSky {
            content
        } else {
            content
                .padding(20)
                .background { HeroArt().clipShape(ThemeArt.cardShape(AppearanceState.shared.theme)) }
                // D-243 (T7): Norse's edge glow, outside the clipped art.
                .norseEdgeGlow()
        }
    }
}

/// D-272 (decision 411): the bar's inline "Balance" on the Balance tab, which has no large title: UIKit's own inline
/// title, drawn as the bar's principal item (TitleStyle's inline font, tracking and ink), so it can wait until the headline
/// has scrolled under the bar.
private struct BalanceInlineTitle: View {
    var body: some View {
        let theme = AppearanceState.shared.theme
        let font = TitleStyle.font(large: false, theme: theme, category: AppearanceState.shared.contentSizeCategory)
        Text(verbatim: BalanceHeadline.title)
            .font(Font(font))
            .tracking(font.pointSize * TitleStyle.tracking(theme))
            .foregroundStyle(Tokens.text)
            .lineLimit(1)
            // What UIKit's own inline title gives: a header to VoiceOver, and the large content viewer at the largest sizes.
            .accessibilityAddTraits(.isHeader)
            .accessibilityShowsLargeContentViewer()
    }
}

/// D-180: one group's page: its tone, three numbers, where the money went, who
/// owes whom (the balance lines, rate staleness included), and the newest
/// expenses. Opening it makes it the group Add, Expenses and Settle up use.
struct GroupPageScreen: View {
    let groupID: String

    @State private var named: NamedGroupWire?
    @State private var stats: GroupStatsOut?
    @State private var lines: [BalanceLineOut] = []
    /// D-221 (S2): the group's open pairwise payments (every member's frame), the next card's muted count.
    @State private var remaining = 0
    @State private var recent: [ProjectedExpenseOut] = []
    /// D-221: core's settled progress, one block per currency (the settlement currency first), and the milestone
    /// shown now, both read with the page.
    @State private var progress: [SettledProgressOut] = []
    @State private var milestone: Milestones.Shown?
    /// D-221 (Design 12, S8): a play waiting for the page to be seen, the play on screen, and whether the page is on
    /// screen in its stack. What the last load saw is `SettledMemory`'s (per group, memory only: nothing is stored, so
    /// the app after it was closed never plays on a first load).
    @State private var celebrationPending = false
    @State private var celebration: CelebrationPlay?
    @State private var appeared = false
    @Environment(\.artVisible) private var artVisible
    @Environment(\.scenePhase) private var phase
    @Environment(\.motionReduced) private var reduceMotion
    @State private var error: String?
    /// D-187: the group's picture, chosen from its tile.
    @State private var choosingPicture = false
    @State private var pictureError: String?
    /// D-210: the cloud, roles and requests of this group; a request's review
    /// sheet is owned here and hangs on the always-present ScrollView.
    @State private var people = GroupPeople()
    @State private var review: RemovalTarget?
    @State private var cardBusy = false
    @ObservedObject private var roles = GroupRoles.shared
    @ObservedObject private var notices = Notices.shared
    @Environment(\.openSettleTab) private var openSettle
    @Environment(\.dismiss) private var dismiss

    private var store: LedgerStore { LedgerStore.defaultStore() }

    /// D-210: a copy of a group this account was removed from, or that was
    /// deleted: nothing can be added to it.
    private var readOnly: LedgerStore.ReadOnly? { people.readOnly }

    /// A read of the group failed (the screen says so): whether it is a copy
    /// is not known, so nothing that changes it is offered (fail closed). The
    /// banner and the copy's own actions need the mark itself.
    @State private var loadFailed = false
    /// Every name the group's history needs (`historyNames`): removed people too.
    @State private var historyNames: [String: String] = [:]
    /// Decision 122: a record of this group the cloud refused is parked on this phone (`CloudRecords.hasParked`).
    @State private var parkedHere = false
    private var isCopy: Bool { readOnly != nil || loadFailed }
    /// What a refreshed card line needs: what each request's person owes.
    @State private var cardBalances: [String: String] = [:]

    private var viewerName: String { named?.members.first { $0.id == named?.selfId }?.name ?? "" }

    private var rows: [PersonRow] {
        guard let named else { return [] }
        return PeopleRoles.rows(
            members: named.members, selfId: named.selfId, viewerYou: people.viewerYou, claims: people.claims,
            roles: roles.roles[groupID], yourPlaces: roles.roles[groupID]?.places?.you, otherYouIds: people.otherYouIds,
            createdHere: people.createdHere)
    }

    /// D-250: what the page's rows are, for RowsMotion: the next payment (its person and currency), the request
    /// cards, the balance lines' currencies and the recent expenses.
    private var pageShape: [String] {
        let pick = GroupNext.pick(lines: lines).map { "\($0.currencyCode)/\($0.entry.id)" } ?? "none"
        return [pick] + cards.map(\.id) + lines.map(\.currencyCode) + recent.map(\.id)
    }

    private var cards: [RequestCardItem] {
        guard named != nil, people.shared, !isCopy else { return [] }
        return RequestCards.cards(items: notices.requests(in: groupID), rows: rows)
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                if let named {
                    if let readOnly { ReadOnlyBanner(group: named.group.name, mark: readOnly) }
                    // D-221 (Q16 a, Design 7): the bare header, the Settled card, the stats as a row, the milestone, the
                    // next payment, then the request cards and everything below as before.
                    header(named)
                    if let pictureError {
                        Text(verbatim: pictureError).font(TypeRole.body()).foregroundStyle(Tokens.owed)
                    }
                    // Decision 122: one quiet line under the header, as the header's own meta line.
                    if parkedHere {
                        Text(verbatim: OverviewCopy.couldNotSync)
                            .font(TypeRole.body(TypeScale.detail)).foregroundStyle(Tokens.textDim)
                    }
                    if !progress.isEmpty { SettledCard(blocks: progress) }
                    statsRow(named, lines.first)
                    if let milestone { MilestoneCard(shown: milestone) }
                    if !isCopy, let pick = GroupNext.pick(lines: lines) {
                        GroupNextCard(
                            store: store, named: named, history: historyNames, pick: pick,
                            remaining: remaining,
                            onRecorded: {
                                error = nil
                                load()
                                SyncStatus.shared.changed()
                            },
                            onError: { error = $0 })
                    }
                    ForEach(cards) { card in
                        RequestCardView(
                            card: card, canSettleUp: lines.contains { $0.viewerNetMinor != 0 }, balance: cardBalances[card.item.id], busy: cardBusy,
                            onDecline: { decline(card.item, named) },
                            onReview: { openReview(card.item, named) },
                            onSettle: openSettle)
                            .requestCardSurface()
                    }
                    if let stats, !stats.categories.isEmpty { categories(stats) }
                    if !lines.isEmpty {
                        Text(verbatim: OverviewCopy.whoOwes).sectionLabel().foregroundStyle(Tokens.text)
                        ForEach(lines, id: \.currencyCode) { line in
                            BalanceLineView(line: line, names: LedgerStore.balanceNames(named, history: historyNames), viewerID: named.selfId).glassCard()
                        }
                    }
                    Text(verbatim: OverviewCopy.recent).sectionLabel().foregroundStyle(Tokens.text)
                    if recent.isEmpty {
                        Text(verbatim: OverviewCopy.nothingYet).font(TypeRole.body()).foregroundStyle(Tokens.textDim).glassCard()
                    } else {
                        VStack(spacing: 0) {
                            // D-250: keyed by the expense, so a new one slides in at the top and the rest move down.
                            ForEach(Array(recent.enumerated()), id: \.element.id) { i, e in
                                if i > 0 { Divider().overlay(Tokens.hairline) }
                                if isCopy {
                                    recentRow(e, named, chevron: false)
                                } else {
                                    NavigationLink {
                                        ExpenseDetailView(store: store, expenseID: e.id, named: named)
                                    } label: {
                                        recentRow(e, named)
                                    }
                                    .buttonStyle(.plain)
                                    .accessibilityHint(Text(verbatim: OverviewCopy.openExpense))
                                }
                            }
                        }
                        .glassCard(padding: 14)
                    }
                    // D-196: what the others did here (D-189's list, for this group).
                    NavigationLink {
                        ActivityScreen(store: store, group: groupID)
                    } label: { Text(verbatim: ActivityFeed.groupTitle) }
                        .buttonStyle(SecondaryButtonStyle())
                    if let readOnly {
                        ReadOnlyActions(store: store, group: named, mark: readOnly) { dismiss() }
                    } else if !loadFailed {
                        NavigationLink {
                            PeopleScreen(store: store, groupID: groupID) { load(); OverviewActions.changed() }
                        } label: { Text(verbatim: GroupsCopy.people(named.group.name)) }
                            .buttonStyle(SecondaryButtonStyle())
                        // D-210: the name, picture and currency, and deleting the group.
                        NavigationLink {
                            GroupSettingsScreen(store: store, groupID: groupID) { dismiss() }
                        } label: { Text(verbatim: RolesCopy.groupSettingsTitle) }
                            .buttonStyle(SecondaryButtonStyle())
                    }
                }
                // D-247 fix wave (I1): a held settle whose write failed (its window ended, the page went, SKIPTI left
                // the front) says so here too, as on Settle up.
                if let error = error ?? SettleHold.shared.failure {
                    Text(verbatim: error).font(TypeRole.body()).foregroundStyle(Tokens.owed).glassCard()
                        .transition(.reveal)
                }
            }
            // D-250: the next card going or coming, the recent rows, the request cards and the error line move.
            .rowsMotion(pageShape)
            .reveals(error ?? SettleHold.shared.failure)
            .padding(16)
            .modifier(CelebrationDim(play: celebration))
        }
        // D-221 (Design 12): the celebration over the page, in its own overlay; it never takes a touch (GUARANTEES #2).
        .overlay {
            if let celebration, let named {
                CelebrationOverlay(play: celebration, groupName: named.group.name).id(celebration)
            }
        }
        .auroraBackground()
        .navigationTitle(named?.group.name ?? "")
        .navigationBarTitleDisplayMode(.inline)
        // D-180: the canvas keeps the bar under a group's page.
        .keepsShellBar()
        .task(id: SyncStatus.shared.revision) { load() }
        // D-247: a settle held, undone or written from the next card; leaving the page lands a held one.
        .onChange(of: SettleHold.shared.revision) { load() }
        .landsHeldSettle(visible: artVisible)
        // D-221 (Design 12): a play waits until the page is seen, then runs for CelebrationTiming.total; leaving the
        // page (pushed over, its tab hidden) ends it.
        .onAppear { appeared = true; playIfSeen() }
        .onDisappear { appeared = false; celebration = nil }
        .onChange(of: artVisible) { if !artVisible { celebration = nil }; playIfSeen() }
        // S8: the app leaving the foreground ends a play (Android ends it on pause).
        .onChange(of: phase) { if phase != .active { celebration = nil }; playIfSeen() }
        .onChange(of: celebrationPending) { playIfSeen() }
        .task(id: celebration) {
            guard celebration != nil else { return }
            do {
                try await Task.sleep(for: .seconds(CelebrationTiming.total))
                celebration = nil
            } catch {}
        }
        // A request coming or going changes the card's balance line.
        .task(id: notices.requests(in: groupID).map(\.id)) {
            cardBalances = RequestCards.balanceLines(store: store, group: groupID, items: notices.requests(in: groupID))
        }
        .sheet(isPresented: $choosingPicture) {
            GroupPictureSheet(onChosen: { emoji, jpeg in setPicture(emoji, jpeg) }, onError: { pictureError = $0 })
        }
        .sheet(item: $review) { target in
            if let named {
                RemovalSheet(
                    store: store, named: named, target: target, shared: people.shared,
                    onFinished: { review = nil; load() },
                    onClose: { review = nil })
            }
        }
    }

    /// D-221 (Design 12): a pending play starts once the page is seen: on screen in its stack, its tab shown, the app
    /// active. Still under Reduce Motion or Less motion (D-239: power saving does not still it).
    private func playIfSeen() {
        guard celebrationPending, appeared, artVisible, phase == .active else { return }
        celebrationPending = false
        celebration = CelebrationPlay(startedAt: Date().timeIntervalSinceReferenceDate,
                                      still: !Celebration.showsBurst(reduceMotion: reduceMotion))
    }

    private func openReview(_ item: Notices.Item, _ named: NamedGroupWire) {
        guard let id = item.memberId, let row = rows.first(where: { $0.place == id }) else { return }
        review = RemovalTarget(member: row.member, you: row.you, place: row.place,
                               mayRemove: RequestCards.mayRemove(rows: rows, member: id), request: item)
    }

    private func decline(_ item: Notices.Item, _ named: NamedGroupWire) {
        cardBusy = true
        Task {
            defer { cardBusy = false }
            do {
                try await RoleCalls.decline(item, group: named, byName: viewerName)
                error = nil
            } catch {
                self.error = RolesCopy.failure(error, person: true)
            }
        }
    }

    /// D-187: writes the picture as a group record and pushes it.
    private func setPicture(_ emoji: String?, _ jpeg: Data?) {
        do {
            try store.setGroupPicture(groupID: groupID, emoji: emoji, jpeg: jpeg)
            GroupPictureStore.shared.load(store)
            pictureError = nil
            CloudSync.shared.ledgerChanged()
            // D-224 (Design 7): "Use letter" (no emoji, no photo) removes the picture.
            DoneCenter.shared.post(DoneMoments.line(
                emoji == nil && jpeg == nil ? DoneCopy.groupPictureRemoved : DoneCopy.groupPictureSaved))
        } catch {
            pictureError = GroupPictures.tooBig
        }
    }

    private func load() {
        // The roles this phone last heard, offline too.
        roles.load(groupID)
        do {
            // D-210: read strictly, before anything else: a copy is never the
            // group Add and Settle up work on, and an unreadable mark shows
            // nothing rather than a page that could be added to.
            let loaded = try GroupPeople.load(store: store, groupID: groupID)
            if loaded.readOnly == nil { try store.selectGroup(id: groupID) }
            guard let n = try store.namedGroups().first(where: { $0.group.id == groupID }) else { return }
            let all = try store.loadExpenses().filter { $0.group == groupID }
            // D-247: a settle held for Undo counts as recorded (the next card moves on, the meter moves).
            let settlements = try store.loadSettlements().map(\.asInput) + SettleHold.shared.held.map(\.asInput)
            let redistributions = try store.loadRedistributions()
            let tree = CategoryLevels.tree
            stats = try ffiGroupStats(
                expenses: all.map {
                    StatsExpenseIn(expense: $0.asInput,
                                   category: CategoryLevels.parent(of: $0.category, in: tree))
                },
                viewer: n.selfId
            )
            let removed = try store.removedIds(group: groupID)
            func line(_ viewer: String) throws -> [BalanceLineOut] {
                try ffiBalanceLine(expenses: all.map(\.asInput), settlements: settlements, redistributions: redistributions,
                                   removed: removed, viewer: viewer, group: groupID)
            }
            lines = try line(n.selfId)
                .sorted { ($0.viewerNetMinor.magnitude, $0.currencyCode) > ($1.viewerNetMinor.magnitude, $1.currencyCode) }
            // D-221 (S2): the pick reads your frame. D-247 (decision 168): the count is the plan's length (core's
            // fewest payments, the plan Settle up shows).
            remaining = GroupNext.planCount(lines: lines)
            // D-180: core's projection (edits applied, deletions out), so a
            // row opens the expense itself, to read, edit or delete.
            let live = try store.projectedExpenses().expenses.filter { !$0.deleted && $0.expense.group == groupID }
            recent = Array(live
                .sorted { ($0.timestampMs ?? $0.addedAtMs) > ($1.timestampMs ?? $1.addedAtMs) }
                .prefix(5))
            // D-221 (Design 1, 11): core measures the money; the milestones read the live expenses' two dates.
            progress = SettledSummary.blocks(
                try ffiSettledProgress(expenses: all.map(\.asInput), settlements: settlements,
                                       redistributions: redistributions, group: groupID),
                settlementCurrency: n.group.settlementCurrency)
            // D-221 (Design 12): the load only decides; the page plays it when seen (playIfSeen), never from here.
            let after = SettledSummary.allSettled(progress)
            let before = SettledMemory.shared.see(groupID, settled: after)
            celebrationPending = Celebration.pending(was: celebrationPending, before: before, after: after, isCopy: loaded.readOnly != nil)
            milestone = Milestones.current(
                live.map { MilestoneExpense(addedAtMs: $0.addedAtMs, dateMs: $0.timestampMs ?? $0.addedAtMs) },
                now: UInt64(Date().timeIntervalSince1970 * 1000))
            historyNames = try store.historyNames(group: groupID)
            parkedHere = try CloudRecords.hasParked(store, group: groupID)
            people = loaded
            named = n
            cardBalances = RequestCards.balanceLines(store: store, group: groupID, items: notices.requests(in: groupID))
            loadFailed = false
            error = nil
        } catch {
            loadFailed = true
            // The last good page stays (an open sheet hangs on it); the
            // error says the reload failed.
            self.error = String(localized: "Could not load the group. \(String(describing: error))")
        }
    }

    /// D-221 (Q16 a, the founder): the header is bare, on the page itself: the photo band when the group has a photo,
    /// else the tile row. No card and no tone tint; the stats are a row of their own under the Settled card.
    @ViewBuilder
    private func header(_ n: NamedGroupWire) -> some View {
        if let photo = GroupPictureStore.shared.byId[n.group.id]?.photoHex.flatMap(GroupPictureStore.shared.image) {
            photoBand(n, photo)
        } else {
            tileRow(n)
        }
    }

    /// D-187 (the founder): the group's photo edge to edge across the top of
    /// the page (D-221: the header is bare), the name white over `PhotoCard`'s
    /// gradient; tapping the photo changes it.
    private func photoBand(_ n: NamedGroupWire, _ photo: UIImage) -> some View {
        ZStack(alignment: .bottomLeading) {
            Button { choosingPicture = true } label: {
                PhotoBackdrop(photo: photo).frame(maxWidth: .infinity).frame(height: PhotoCard.headerHeight)
            }
            .buttonStyle(.plain)
            // D-234 (L9): a copy's picture takes no tap and is not a button; never disabled (SwiftUI fades its label).
            .allowsHitTesting(!isCopy)
            .accessibilityLabel(Text(verbatim: GroupPictures.title))
            .accessibilityHidden(isCopy)
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: n.group.name).font(TypeRole.display(TypeScale.displayName, weight: 700)).foregroundStyle(.white)
                Text(verbatim: OverviewCopy.settlesIn(people: n.members.count, currency: n.group.settlementCurrency))
                    .font(TypeRole.body(TypeScale.detail)).foregroundStyle(.white)
            }
            .padding(14)
            .allowsHitTesting(false)
        }
        .overlay(alignment: .topTrailing) {
            if !isCopy {
                NavigationLink {
                    PeopleScreen(store: store, groupID: groupID) { load(); OverviewActions.changed() }
                } label: {
                    Image(uiImage: LucideGlyph.userPlus.templateImage())
                        .renderingMode(.template)
                        .frame(width: 40, height: 40)
                        .themePill(.photo)
                        .padding(8)
                }
                .accessibilityLabel(Text(verbatim: MemberCopy.addPeople))
            }
        }
        .photoFrame(radius: 18)
    }

    private func tileRow(_ n: NamedGroupWire) -> some View {
        HStack(spacing: 14) {
            // D-187: the tile chooses the group's picture.
            // D-221 (S5): laid out by its drawn side (Norse's diamond overflowed the margin and crowded the name).
            Button { choosingPicture = true } label: {
                GroupTile(group: n.group, size: ThemeArt.m("groupTile"))
                    .tileFootprint(TileShape.of(AppearanceState.shared.theme, person: false), size: ThemeArt.m("groupTile"))
            }
                .buttonStyle(.plain)
                // D-234 (L9): a copy's tile takes no tap and is not a button; never disabled (SwiftUI fades its label).
                .allowsHitTesting(!isCopy)
                .accessibilityLabel(Text(verbatim: GroupPictures.title))
                .accessibilityHidden(isCopy)
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: n.group.name).font(TypeRole.display(TypeScale.displayName, weight: 700)).foregroundStyle(Tokens.text)
                // D-220 (L25): the line's separator is Norse's gold rune, as on every body-drawn meta line.
                Separator.text(OverviewCopy.settlesInParts(people: n.members.count, currency: n.group.settlementCurrency), size: TypeScale.detail)
                    .font(TypeRole.body(TypeScale.detail)).foregroundStyle(Tokens.textDim)
            }
            Spacer(minLength: 0)
            // D-186 (the founder): add people right from the group.
            if !isCopy {
                NavigationLink {
                    PeopleScreen(store: store, groupID: groupID) { load(); OverviewActions.changed() }
                } label: {
                    Image(uiImage: LucideGlyph.userPlus.templateImage())
                        .renderingMode(.template)
                        .foregroundStyle(Tokens.accent)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel(Text(verbatim: MemberCopy.addPeople))
            }
        }
    }

    private func statsRow(_ n: NamedGroupWire, _ net: BalanceLineOut?) -> some View {
        HStack(spacing: 8) {
            stat(OverviewCopy.totalSpent, stats?.spent.first.map { money($0.amountMinor, $0.currencyCode) } ?? money(0, n.group.settlementCurrency), Tokens.text,
                 minor: stats?.spent.first?.amountMinor ?? 0)
            stat(OverviewCopy.yourShare, stats?.yourShare.first.map { money($0.amountMinor, $0.currencyCode) } ?? money(0, n.group.settlementCurrency), Tokens.text,
                 minor: stats?.yourShare.first?.amountMinor ?? 0)
            if let net, net.viewerNetMinor != 0 {
                stat(net.viewerNetMinor > 0 ? OverviewCopy.getBack : OverviewCopy.owe,
                     money(Int64(net.viewerNetMinor.magnitude), net.currencyCode),
                     net.viewerNetMinor > 0 ? Tokens.owing : Tokens.owed, minor: net.viewerNetMinor)
            } else {
                stat(OverviewCopy.settledShort, Placeholder.none, Tokens.textDim, minor: 0)
            }
        }
    }

    /// D-250: `minor`, core's signed minor units behind `value`, rolls the number when it changes.
    private func stat(_ label: String, _ value: String, _ colour: Color, minor: Int64) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(verbatim: label).font(TypeRole.body(12)).foregroundStyle(Tokens.textDim).lineLimit(1).minimumScaleFactor(0.8)
            Text(verbatim: value).font(TypeRole.numeric(TypeScale.statValue, weight: 600)).foregroundStyle(colour).lineLimit(1).minimumScaleFactor(0.6)
                .moneyChange(minor)
                // D-228 decision 43: the placeholder value (the Settled tile, a money fallback) is spoken as "none".
                .accessibilityLabel(Text(verbatim: Placeholder.spoken(value)))
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(10)
        .background(Tokens.surface.opacity(0.8), in: ThemeArt.panelShape(AppearanceState.shared.theme, radius: 14))
        .accessibilityElement(children: .combine)
    }

    private func categories(_ s: GroupStatsOut) -> some View {
        let tree = CategoryLevels.tree
        return VStack(alignment: .leading, spacing: 10) {
            Text(verbatim: OverviewCopy.whereItWent).sectionLabel().foregroundStyle(Tokens.text)
            GeometryReader { geo in
                HStack(spacing: 2) {
                    ForEach(Array(s.categories.enumerated()), id: \.offset) { i, c in
                        sliceColour(i).frame(width: max(2, (geo.size.width - CGFloat(s.categories.count - 1) * 2) * CGFloat(c.basisPoints) / 10_000))
                    }
                }
            }
            .frame(height: 10)
            .clipShape(ThemeArt.meterShape(AppearanceState.shared.theme))
            .accessibilityHidden(true)
            FlowLayout(spacing: 12) {
                ForEach(Array(s.categories.enumerated()), id: \.offset) { i, c in
                    HStack(spacing: 6) {
                        ThemeArt.swatchShape(AppearanceState.shared.theme).fill(sliceColour(i)).frame(width: 8, height: 8)
                        Text(verbatim: CategoryLevels.name(c.category, in: tree)).foregroundStyle(Tokens.textDim)
                        Text(verbatim: OverviewCopy.percent(c.basisPoints)).foregroundStyle(Tokens.text)
                    }
                    .font(TypeRole.body(13))
                    .accessibilityElement(children: .combine)
                }
            }
        }
        .glassCard()
    }

    private func recentRow(_ e: ProjectedExpenseOut, _ n: NamedGroupWire, chevron: Bool = true) -> some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: (e.note?.isEmpty == false ? e.note : nil) ?? CategoryLevels.name(e.category, in: CategoryLevels.tree))
                    .font(TypeRole.name(15)).foregroundStyle(Tokens.text).lineLimit(1)
                Text(verbatim: OverviewCopy.paid(LedgerStore.label(for: e.expense.payer, in: n, history: historyNames),
                                                 money(e.expense.paidMinor, e.expense.currencyCode)))
                    .font(TypeRole.body(13)).foregroundStyle(Tokens.textDim)
            }
            Spacer()
            if chevron {
                RowChevron()
            }
        }
        .contentShape(Rectangle())
        .padding(.vertical, 9)
        .accessibilityElement(children: .combine)
    }
}

// MARK: - D-268 (decisions 364, 372 to 376), D-272 (decision 411): the Balance sky's and the hero's twin tables

/// D-268: Balance's own sky (Aurora only) and its scene's placement. Android's twin is `BalanceSky` (BalanceSky.kt);
/// its BalanceSkyTest reads these values. Decision 388: the stars at the prototype's strength. D-272 (decision 411,
/// direction A "Calm"): ONE soft fade from the top of the night sky replaces decision 393's per-run scrims: `Tokens.bg`
/// over the curtains and the stars, fixed to the screen like the sky, from `veilTop` at the top to `veilTop` x
/// `veilShapeMid` / `veilShapeTop` at `veilMid` of the fade and 0 at `veilShapeEnd` / `veilShapeScreen` of the sky (the
/// approved artboard's `.veil`, its shape kept). `veilTop` is derived (.drafts/052/u5/sky_floors.py --272, 8-bit): the
/// least at which EVERY row of the sky holds text 7:1, textDim 4.5:1 and groundAccent 4.5:1 over its brightest
/// stacked-curtain pixel at `auroraBalanceCurtains`, with what a star can still reach through the star mask: 0.56
/// (textDim 4.531 at 92 pt; 0.55 fails, 4.471). None at dawn (no stars; the curtains keep every floor). Decision 393's
/// star mask stays (the fade alone would need 0.70 over an unmasked star): every word run is a zone, its bounds +
/// `zonePad`, falling to nothing over `zoneFeather`.
enum BalanceSky {
    static let starStrength: Double = 1.0
    /// Android only: where a glass card cannot blur (below API 31) the stars draw at this (iOS's material always blurs).
    /// Decision 393 re-derived it over Balance's brighter curtains: 0.47 (0.48 fails owed, 4.450).
    static let noBlurStarStrength: Double = 0.47
    static let veilTop: Double = 0.56
    static let veilLight: Double = 0.0
    static let veilMid: Double = 0.55
    static let veilShapeTop: Double = 0.62
    static let veilShapeMid: Double = 0.40
    static let veilShapeEnd: Double = 560
    static let veilShapeScreen: Double = 844
    static let zonePad: CGFloat = 4
    static let zoneFeather: CGFloat = 16
    /// The scene cancels the content's two 16 pt sides to run edge to edge.
    static let side: CGFloat = 16
}

/// D-268, D-272 (decision 411, direction A "Calm"): the hero's words. The kicker is one short line now that the context
/// line says "across N groups". Android's twin is `BalanceHeroCopy`.
enum BalanceHeroCopy {
    /// The kicker over the big number, and the word under each of the mixed state's two amounts (colour is never the
    /// only carrier; SPEC 11.2).
    static let owed = "You're owed"
    static let owe = "You owe"
    /// The two facts' titles (decision 372's group rows, the artboard's words).
    static let owesYouMost = "Owes you most"
    static let youOweMost = "You owe most"
    /// The context line's two parts: "across 3 groups" and "you spent $525.50 this month" (decision 373's read).
    static let across = "across"
    static let spentBefore = "you spent"
    static let spentAfter = "this month"
    /// The text link beside Settle up: "See all 3 groups"; with one group, "See your group".
    static let seeAll = "See all"
    static let seeOne = "See your group"
    /// A fact's group core could not name (`GroupInsightOut.groupName` nil): never its id.
    static let aGroup = "A group"
    static let openGroup = "Opens the group"
    static let openGroups = "Opens Groups"
    static let settleHint = "Opens Settle up"

    static func acrossLine(_ groups: Int) -> String { "\(across) \(OverviewCopy.groups(groups))" }
    static func spentLine(_ formatted: String) -> String { "\(spentBefore) \(formatted) \(spentAfter)" }
    static func seeAllLine(_ groups: Int) -> String { groups == 1 ? seeOne : "\(seeAll) \(OverviewCopy.groups(groups))" }
}

/// D-272: the hero's measures (points; the approved artboard's CSS px). Android's twin is `BalanceHero`'s constants:
/// the extra above the kicker on top of the page stack's 14 (the artboard's 44 from the top row), the gap under the
/// kicker, the amount to the context line (its 4 + 6), the facts' top, gap, padding, corner and line gap, the dot and its
/// gap, the actions' top and gap, the room under the hero (with the stack's 14 and the label's 4, the artboard's 34 to
/// "Your ledgers"), the mixed amounts' gap. `headlineEnd`: the date and greeting stop short of the bar's account glyph
/// (its centre's 41 from the edge, half its 48 target and the bar's 8 title gap, less the page's 16 side).
enum BalanceHero {
    static let heroAbove: CGFloat = 30
    static let gap: CGFloat = 4
    static let contextAbove: CGFloat = 10
    static let factsAbove: CGFloat = 26
    static let factGap: CGFloat = 10
    static let factPad: CGFloat = 14
    static let factRadius: CGFloat = 18
    static let factLineGap: CGFloat = 4
    static let dot: CGFloat = 6
    static let dotGap: CGFloat = 6
    static let actionsAbove: CGFloat = 16
    static let actionGap: CGFloat = 16
    static let heroBelow: CGFloat = 16
    static let twoGap: CGFloat = 18
    static let headlineEnd: CGFloat = 57
    /// The big amount's tracking, em (the artboard's -1.8 px at 58, about -0.03 em).
    static let amountTracking: CGFloat = -0.03
}

/// D-272 (decision 411): Balance has no large title. Its headline (the date and greeting) is the scroll content's first
/// child, starting at the bar's top (`topInset`: the content is laid out from under the 44 pt bar, so it moves up by the
/// bar), in the bar's band beside the account glyph at rest. The bar's inline title shows once the whole headline has
/// scrolled under the bar: its bottom at or above the bar's top edge (the window's top safe area). Android's
/// `BarDecisions.headlineTitleShown` and `HEADLINE_TOP_PAD`.
enum BalanceHeadline {
    static let title = "Balance"
    /// The inline bar's height (UIKit's compact navigation bar; Android's `BarDecisions.BAR_HEIGHT`).
    static let barHeight: CGFloat = 44
    /// Where the content starts, from under the bar: at the bar's top (Android's `HEADLINE_TOP_PAD` 0, less the bar).
    static let topInset: CGFloat = -barHeight

    static func titleShown(bottomBelowBarTop: CGFloat, height: CGFloat) -> Bool { height > 0 && bottomBelowBarTop <= 0 }

    /// The bar's top edge in the window, points: the window's top safe area (the status bar).
    @MainActor static var barTop: CGFloat {
        let window = UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }.first
        return window?.safeAreaInsets.top ?? 0
    }
}

/// D-268, D-272: the hero's decisions, pure (the view draws them). Android's twin is `BalanceHero`'s functions.
extension BalanceHero {
    enum State: Equatable { case owed, owe, mixed, settled }

    /// Owed when every total is yours to get back, owe when every one is yours to pay, mixed when both, settled when
    /// core has no total (decision 381: a zero total is not one).
    static func state(_ totals: [CurrencyAmountOut]) -> State {
        if totals.isEmpty { return .settled }
        if totals.allSatisfy({ $0.amountMinor > 0 }) { return .owed }
        if totals.allSatisfy({ $0.amountMinor < 0 }) { return .owe }
        return .mixed
    }

    /// D-272: one short kicker over the one big number. The mixed state has none (each of its two amounts carries its own
    /// word, so a kicker would only repeat them) and the settled state none (its line says it).
    static func kicker(_ state: State) -> String? {
        switch state {
        case .owed: return BalanceHeroCopy.owed
        case .owe: return BalanceHeroCopy.owe
        case .mixed, .settled: return nil
        }
    }

    /// The big amounts, in core's order: owed and owe draw core's first total; mixed the first total you get back and
    /// the first you owe (the prototype's two); settled none.
    static func amounts(_ totals: [CurrencyAmountOut]) -> [CurrencyAmountOut] {
        switch state(totals) {
        case .owed, .owe: return [totals[0]]
        case .mixed:
            let shown = [totals.firstIndex { $0.amountMinor > 0 }, totals.firstIndex { $0.amountMinor < 0 }].compactMap { $0 }
            return shown.sorted().map { totals[$0] }
        case .settled: return []
        }
    }

    /// Every other total (currencies are never converted, so none is ever hidden), in core's order. D-272: drawn as one
    /// quiet line under the big number (today's "You get back ..." / "You owe ..." words), where D-268 drew chips.
    static func others(_ totals: [CurrencyAmountOut]) -> [CurrencyAmountOut] {
        let shown = amounts(totals)
        return totals.filter { t in !shown.contains(t) }
    }

    enum Kind: Equatable {
        case owedMost, oweMost
        /// The fact's key.
        var key: String {
            switch self {
            case .owedMost: return "owed"
            case .oweMost: return "owe"
            }
        }
    }

    /// D-272: one fact (decision 372's group row, amended by 380): its kind, its title, the group, the amount (core's
    /// minor units, signed as core gave them), its currency and the group it opens.
    struct Fact: Equatable {
        let kind: Kind
        let title: String
        let value: String
        let minor: Int64
        let currency: String
        let groupId: String
    }

    /// The facts that have something to say, owes-you first: core's (decisions 372, 380); a missing one leaves one fact or
    /// none; none when settled. D-272: "Spent this month" is no longer a row (it is folded into the context line).
    static func facts(_ state: State, insights: OverviewInsightsOut?) -> [Fact] {
        if state == .settled { return [] }
        var out: [Fact] = []
        if let g = insights?.owedMost {
            out.append(Fact(kind: .owedMost, title: BalanceHeroCopy.owesYouMost, value: g.groupName ?? BalanceHeroCopy.aGroup,
                            minor: g.netMinor, currency: g.currencyCode, groupId: g.groupId))
        }
        if let g = insights?.oweMost {
            out.append(Fact(kind: .oweMost, title: BalanceHeroCopy.youOweMost, value: g.groupName ?? BalanceHeroCopy.aGroup,
                            minor: g.netMinor, currency: g.currencyCode, groupId: g.groupId))
        }
        return out
    }

    /// D-272: this month's spend is in the context line while the Spending card is on Home and the month has something
    /// (decision 373's read: the card's own view, its first currency).
    static func spentShows(_ spent: CurrencySpendingOut?, spendingOnHome: Bool) -> Bool {
        spendingOnHome && (spent?.totalMinor ?? 0) != 0
    }

    /// D-272: the context line's parts, joined by the theme's meta separator: the group count, then this month's spend
    /// (`spent`: core's money string, nil when `spentShows` is false).
    static func context(groups: Int, spent: String?) -> [String] {
        [BalanceHeroCopy.acrossLine(groups)] + (spent.map { [BalanceHeroCopy.spentLine($0)] } ?? [])
    }

    /// The amount a fact draws: core's string of its size (the direction is the title's, the dot's and the colour's; no
    /// sign is added in the shell).
    static func shownMinor(_ fact: Fact) -> Int64 { Int64(fact.minor.magnitude) }

    /// Settle up shows while there is something to settle (as the old hero button did).
    static func settles(_ state: State) -> Bool { state != .settled }

    /// iOS only: from accessibility text size XL up (about 235% of the body size; Android's largest text is 200%, where
    /// the two facts keep their columns and the actions their row, as here below XL) the facts stack in one column and
    /// Settle up sits above its link: at AX5 a half-width column broke the group's name mid-word and the pill's label
    /// wrapped (the fix wave's look). D-268's `stacksAmount` drew the same line for the rows.
    static func stacks(_ category: UIContentSizeCategory) -> Bool { category >= .accessibilityExtraLarge }
}
