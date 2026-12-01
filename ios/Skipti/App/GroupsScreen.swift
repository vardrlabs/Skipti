import SwiftUI

/// D-179: a group's colour, from its id, the same on every phone and on both
/// shells (Android's `GroupTone` in GroupsTab.kt). The first byte of the id
/// (its first two hex digits) modulo six picks one of six tones; the tile is
/// a soft fill with the group's first letter on it, and every letter clears
/// 4.5:1 on its fill in every token set (.drafts/d179/tones.py; AppearanceTests
/// measures them again).
enum GroupTone: String, CaseIterable {
    case coral, blue, teal, amber, sky, pink

    static func of(_ groupID: String) -> GroupTone {
        let byte = Int(groupID.prefix(2), radix: 16) ?? 0
        return allCases[byte % allCases.count]
    }

    /// (fill, letter) per token set: Aurora keeps D-179's tones; Norse and
    /// Vardr Labs take the same six hues, quieter (.drafts/d212/palette.py; D-220 L29: blue replaced violet, .drafts/d220/palette.py).
    var column: (fill: Tokens.Column, letter: Tokens.Column) {
        switch self {
        case .coral: return (fill: ("#FFE4DA", "#3A2119", "#261F21", "#DDDADA", "#2C2829"), letter: ("#B53F18", "#FF9C78", "#E1AA96", "#875342", "#DAAD9D"))
        case .blue: return (fill: ("#E3EBFC", "#17223D", "#1E212C", "#D7DCE4", "#262B34"), letter: ("#2F5BBF", "#93B4FF", "#ABBDE7", "#4F6089", "#B1C0E1"))
        case .teal: return (fill: ("#DDF5F0", "#12302B", "#172125", "#D1DBDD", "#1E2A2C"), letter: ("#0B7A6B", "#5FD6C4", "#7ABBB1", "#2A5B55", "#80B5AD"))
        case .amber: return (fill: ("#FFF1D6", "#33270F", "#23201E", "#D8D9D7", "#2A2926"), letter: ("#8A5A00", "#F2C063", "#D2B683", "#644E26", "#CBB48A"))
        case .sky: return (fill: ("#DFF1FB", "#10293A", "#1B222A", "#D2DBE0", "#222B31"), letter: ("#0B6A96", "#7CC9F0", "#96C0D6", "#315C70", "#9CBFD0"))
        case .pink: return (fill: ("#FFE3F0", "#3A1A2A", "#261E27", "#DCD9DF", "#2D282F"), letter: ("#A8286A", "#FF8CC2", "#E5A6C4", "#854B69", "#DFACC4"))
        }
    }

    var fill: Color { Tokens.dynamic(column.fill) }
    var letter: Color { Tokens.dynamic(column.letter) }

    /// The group's first letter, upper-cased; "?" for a name with none.
    static func initial(_ name: String) -> String {
        name.trimmingCharacters(in: .whitespaces).first.map { String($0).uppercased() } ?? "?"
    }
}

/// A group's tile: its picture, or its first letter on its tone.
struct GroupTile: View {
    let group: GroupWire
    var size: CGFloat = 48

    var body: some View {
        PictureTile(id: group.id, name: group.name, picture: GroupPictureStore.shared.byId[group.id], size: size)
    }
}

/// D-187: a group's picture when it has one: a photo, or an emoji on the
/// group's tone; its initial otherwise. Also the New group preview.
struct PictureTile: View {
    let id: String
    let name: String
    let picture: PictureDTO?
    var size: CGFloat = 48

    var body: some View {
        let tone = GroupTone.of(id)
        let theme = AppearanceState.shared.theme
        let tileShape = TileShape.of(theme, person: false)
        let shape = TileClip.shape(tileShape, size: size)
        // D-220 (L23): the shape is drawn at its own side (Norse's diamond at size x sqrt 2, so its side is the
        // tile's), centred on a `size` footprint; the letter and the emoji follow the size.
        let side = TileClip.drawnSide(tileShape, size: size)
        Group {
            if let hex = picture?.photoHex, let image = GroupPictureStore.shared.image(hex) {
                Image(uiImage: image).resizable().scaledToFill()
            } else if let emoji = picture?.emoji {
                Text(verbatim: emoji).font(.system(size: size * 0.5))
            } else {
                Text(verbatim: GroupTone.initial(name))
                    .font(TileClip.initialFont(tileShape, size: size))
                    .foregroundStyle(tone.letter)
            }
        }
        .frame(width: side, height: side)
        .background(tone.fill, in: shape)
        .clipShape(shape)
        .overlay { TileClip.edge(tileShape) }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}

/// D-179: the Groups tab (the founder's canvas, 2026-09-26): New group and
/// Join a group on top, then a card per group. Tapping a group makes it the
/// one Balance, Expenses, Add and Settle up work on and opens Balance.
/// D-265 (decisions 333, 334, 349; mock-up v1): the Sort button in the bar, Pinned first, then All groups (or, in the
/// amount sort, a section per currency and Settled); the order is core's (`GroupOrdering.layout`). Press and hold a card:
/// release it where it is for the menu (Pin or Unpin, Move up, Move down, Move to top), or drag it to move it (an unpinned
/// card only; D-265 fix wave: hand-rolled as Android's, the other cards moving aside live). VoiceOver offers the same
/// actions on each card. Android's twin is GroupsTab.kt.
struct GroupsScreen: View {
    var store: LedgerStore
    /// Opens Balance on the group just chosen (or joined).
    var onOpen: () -> Void
    /// D-248 (U30.6): a group just created: its page opens on Home's stack (`GroupOpening`), once the sheet has gone.
    var onCreated: (String) -> Void = { _ in }

    @State private var groups: [NamedGroupWire] = []
    /// D-210 (Task 8 look): groups whose place for this account has not arrived.
    @State private var waiting: [LedgerStore.WaitingGroup] = []
    @State private var selectedID: String?
    @State private var needsYourName = false
    /// Wave 2: the first read has landed (the reads run off the main thread): the empty words wait for it, as Android's.
    @State private var loaded = false
    @State private var creating = false
    @State private var error: String?
    /// D-210: the groups that are read-only copies: their People link is absent.
    @State private var copies: Set<String> = []
    /// D-208: the invitation being joined; its sheet hangs on this screen.
    @State private var joiningInvite: IncomingInvites.Item?
    /// D-248 (U30.6): the group the sheet made, opened once it has gone.
    @State private var createdID: String?
    /// D-265: core's ordering inputs (created, last activity, nets) and the groups core marked too large to add up.
    @State private var inputs: [GroupOrderIn] = []
    @State private var tooLarge: Set<String> = []
    /// D-265: the three settings as this phone holds them (a tap's or an arrival's write re-orders at once).
    @AppStorage(GroupOrderPrefs.orderKey) private var storedOrder = ""
    @AppStorage(GroupOrderPrefs.pinsKey) private var storedPins = ""
    @AppStorage(GroupOrderPrefs.sortKey) private var storedSort = ""
    @AppStorage(DefaultCurrency.storageKey) private var currencyRaw: String?
    /// D-265 fix wave: the press and hold (Android's twin in GroupsTab.kt): the lifted card, the card being held from its
    /// long press to its release, the card whose menu is open (drawn highlighted), the cards whose next tap is the hold's
    /// release, and where each card sits: in the list's space (the drag's geometry) and in the window (the menu's anchor).
    @State private var lift: GroupLift?
    @State private var holding: String?
    @State private var menuFor: String?
    @State private var swallowed: Set<String> = []
    @State private var slots: [String: CGRect] = [:]
    @State private var anchors: [String: CGRect] = [:]
    /// D-265 fix wave: a card's tap and its People link push from here, so a hold's release never also opens the group.
    @State private var openedGroup: OpenedGroup?
    @State private var peopleGroup: OpenedGroup?
    /// D-265 fix wave (Minor 7): core's layout and filing once per change of what they read.
    @State private var memo = GroupLayoutMemo()
    /// D-265 fix wave (Minor 5): the newest read; an older one that lands after it is dropped.
    @State private var readGeneration = 0
    @Environment(\.motionReduced) private var reduceMotion

    private var sort: GroupSort { GroupSort.parse(storedSort) }
    private var currency: String { DefaultCurrency.current(stored: currencyRaw) }

    /// The list as core orders it.
    private var layout: GroupOrderOut {
        memo.layout(inputs, order: storedOrder, pins: storedPins, sort: storedSort, currency: currency)
    }

    private static let listSpace = "groups.list"

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                if TitleOrnament.shows(AppearanceState.shared.theme) { TitleOrnament(above: 8) }
                HStack(spacing: 10) {
                    Button("New group") { creating = true }
                        .buttonStyle(PrimaryButtonStyle())
                    // D-172: for everyone; without an account the join screen
                    // says why joining needs one.
                    NavigationLink {
                        JoinPasteScreen(store: store) { _ in
                            // D-234 (decision 91): as Balance's join ends: every tab reads the ledger again from its root,
                            // on Balance (Android's join route closes the same way), so the join pages never stay here.
                            NotificationCenter.default.post(name: .skiptiLedgerImported, object: nil)
                        }
                    } label: {
                        Text(verbatim: InviteCopy.joinTitle)
                    }
                    .buttonStyle(SecondaryButtonStyle())
                }
                // D-197: invitations sent to this account.
                InvitationsList(joined: Set(groups.map(\.group.id) + waiting.map(\.id)), joining: $joiningInvite)
                if loaded && groups.isEmpty && waiting.isEmpty && error == nil {
                    Text(verbatim: GroupsCopy.empty)
                        .font(TypeRole.body())
                        .foregroundStyle(Tokens.textDim)
                        .glassCard()
                }
                if !groups.isEmpty {
                    // The list's own space: the drag's tops and heights, and the dashed slot behind the cards.
                    VStack(alignment: .leading, spacing: 14) { orderedList(layout) }
                        .coordinateSpace(.named(Self.listSpace))
                        .background(alignment: .topLeading) {
                            if let l = lift, l.moved {
                                GroupDropGap(height: l.heights[l.from])
                                    .offset(y: GroupOrdering.slotTop(tops: l.tops, heights: l.heights, from: l.from, to: l.target))
                            }
                        }
                }
                // A group still arriving: a row, nothing to tap.
                ForEach(waiting, id: \.id) { group in
                    waitingRow(group)
                }
                if let error {
                    Text(verbatim: error)
                        .font(TypeRole.body())
                        .foregroundStyle(Tokens.owed)
                        .glassCard()
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
            .shellScrollTop() // D-205
        }
        // D-265 fix wave: a lifted card moves, the list does not.
        .scrollDisabled(holding != nil)
        // Wave 2: a list that changes under a lifted card (a sync arrival, a read landing) cancels the hold.
        .onChange(of: GroupOrdering.visible(layout)) { _, now in
            if let l = lift, !GroupOrdering.holdSurvives(id: l.id, from: l.from, count: l.tops.count, visible: now) {
                cancelHold()
            }
        }
        .navigationDestination(item: $openedGroup) { opened in GroupPageScreen(groupID: opened.id) }
        .navigationDestination(item: $peopleGroup) { opened in
            PeopleScreen(store: store, groupID: opened.id) { reload(); OverviewActions.changed() }
        }
        .joinInvitationSheet($joiningInvite, store: store) {
            reload()
            onOpen()
        }
        .auroraBackground()
        .navigationTitle("Groups")
        .navigationBarTitleDisplayMode(.large)
        .toolbar {
            // D-265: the Sort button, before the account glyph (iOS 27 pins the glyph trailing; on 26 and earlier the two
            // share the trailing group). Its pill is its own, so the bar's glass is hidden behind it on 26 and later.
            if #available(iOS 26, *) {
                ToolbarItem(placement: .topBarTrailing) { sortButton.barTint() }
                    .sharedBackgroundVisibility(.hidden)
            } else {
                ToolbarItem(placement: .topBarTrailing) { sortButton.barTint() }
            }
        }
        .sheet(isPresented: $creating, onDismiss: {
            if let id = createdID { createdID = nil; onCreated(id) }
        }) {
            NavigationStack {
                CreateGroupSheet(store: store, needsYourName: needsYourName) { created in
                    createdID = created.group.id
                    creating = false
                    reload()
                    // Every screen reads the new group (Home lists it under its page).
                    OverviewActions.changed()
                }
            }
        }
        .task(id: SyncStatus.shared.revision) { reload() }
    }

    // MARK: - D-265: the order, pins and sort

    private var sortButton: some View {
        GroupSortButton(sort: sort) { picked in
            if picked.stored != storedSort {
                GroupOrderPrefs.write([GroupOrdering.Write(key: GroupOrderPrefs.sortKey, value: picked.stored)])
            }
        }
    }

    /// Pinned first, then core's sections, each under its header with its count.
    @ViewBuilder
    private func orderedList(_ layout: GroupOrderOut) -> some View {
        let byId = Dictionary(groups.map { ($0.group.id, $0) }, uniquingKeysWith: { first, _ in first })
        let visible = GroupOrdering.visible(layout)
        let at = Dictionary(visible.enumerated().map { ($0.element, $0.offset) }, uniquingKeysWith: { first, _ in first })
        let pinned = Set(layout.pinned)
        let filing = sort == .amount ? memo.filing(inputs, currency: currency) : [:]
        let nets = Dictionary(inputs.map { ($0.id, $0.nets) }, uniquingKeysWith: { first, _ in first })
        let sections: [(label: String, ids: [String])] =
            (layout.pinned.isEmpty ? [] : [(GroupOrderCopy.pinned, layout.pinned)])
            + layout.sections.map { (GroupOrderCopy.label($0.kind), $0.ids) }
        ForEach(sections, id: \.label) { section in
            GroupSectionHeader(label: section.label, count: section.ids.count)
            ForEach(section.ids, id: \.self) { id in
                if let named = byId[id] {
                    let amount = sort == .amount
                        ? GroupOrdering.amount(nets[id] ?? [], code: filing[id], tooLarge: tooLarge.contains(id)) : nil
                    orderedCard(named, pinned: pinned.contains(id), amount: amount,
                                index: pinned.contains(id) ? nil : at[id], visible: visible, layout: layout)
                }
            }
        }
    }

    /// One card with its end (the amount, the pin, or the grip while lifted), its press and hold (the menu on a release
    /// where it was; unpinned, the drag), and its VoiceOver actions: one list, core's `GroupOrdering.actions`.
    @ViewBuilder
    private func orderedCard(_ named: NamedGroupWire, pinned: Bool, amount: GroupAmount?, index: Int?, visible: [String],
                             layout: GroupOrderOut) -> some View {
        let id = named.group.id
        let actions = GroupOrdering.actions(id, layout: layout, pins: storedPins)
        let photo = GroupPictureStore.shared.byId[id]?.photoHex.flatMap { GroupPictureStore.shared.image($0) }
        let l = lift
        let lifted = l?.id == id
        let end = CardEnd(amount: amount, pinned: pinned, onPhoto: photo != nil, grip: lifted)
        let shift: CGFloat = if let l, let index, !lifted {
            GroupOrdering.shift(index, from: l.from, to: l.target, tops: l.tops, heights: l.heights)
        } else { 0 }
        card(named, photo: photo, end: end, actions: actions, raised: lifted || menuFor == id)
            .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.listSpace)) } action: { frame in
                if lift == nil { slots[id] = frame }
            }
            .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { anchors[id] = $0 }
            // Wave 2: the held card's view torn down mid-hold (moved to another section, the list swapped): its gesture
            // never ends, so the hold ends here, or the list would stay unscrollable and every later hold refused.
            .onDisappear { if holding == id { cancelHold() } }
            .scaleEffect(lifted ? 1.03 : 1)
            .rotationEffect(.degrees(lifted ? -0.6 : 0))
            .shadow(color: Color.black.opacity(lifted ? 0.45 : 0), radius: 18, x: 0, y: 12)
            .offset(y: lifted ? (l?.dy ?? 0) : shift)
            .zIndex(lifted ? 1 : 0)
            // Only while a card is held: after a drop the list is laid out in its new order at once.
            .animation(reduceMotion || l == nil ? nil : .easeInOut(duration: 0.15), value: shift)
            // The press and hold: a long press lifts the card (a pinned one is only held), a drag moves the lifted
            // card, and the release drops it or, unmoved, opens its menu.
            .modifier(GroupHold(tap: { open(id) }, began: { began(id, index: index, visible: visible) },
                                moved: { moved(id, $0) }, ended: { released(id) }))
    }

    /// Wave 2: a hold ended without a release (no drop, no menu).
    private func cancelHold() {
        holding = nil
        lift = nil
    }

    private func moved(_ id: String, _ dy: CGFloat) {
        guard var l = lift, l.id == id else { return }
        l.dy = dy
        l.moved = l.moved || abs(dy) > GroupLift.slop
        lift = l
    }

    private func began(_ id: String, index: Int?, visible: [String]) {
        guard holding == nil else { return }
        holding = id
        swallowed.insert(id)
        Haptics.play(.light)
        guard let index else { lift = nil; return }
        lift = GroupLift(id: id, from: index, tops: visible.map { slots[$0]?.minY ?? 0 },
                         heights: visible.map { slots[$0]?.height ?? 0 })
    }

    /// A hold's end: moved, the card lands where its centre is (core's move); where it was, its menu opens.
    private func released(_ id: String) {
        guard holding == id else { return }
        let held = lift
        holding = nil
        lift = nil
        if let held, held.moved {
            if held.target != held.from {
                GroupOrderPrefs.write(GroupOrdering.drop(id, index: held.target, layout: layout, sort: storedSort))
            }
        } else {
            openMenu(id)
        }
        Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(300))
            swallowed.remove(id)
        }
    }

    /// The press-and-hold menu: the card's actions (one list with VoiceOver's), the Group menu below the card.
    private func openMenu(_ id: String) {
        let actions = GroupOrdering.actions(id, layout: layout, pins: storedPins)
        guard !actions.isEmpty, let anchor = anchors[id] else { return }
        menuFor = id
        GroupMenuHost.shared.show(GroupMenuRequest(
            anchor: anchor, width: GroupMenu.holdWidth,
            rows: actions.map { action in GroupMenuRow(id: action.rawValue, title: action.word) { act(action, id) } },
            onClose: { if menuFor == id { menuFor = nil } }
        ))
    }

    /// What a card shows at its end: the grip while lifted; in the amount sort its amount (pinned or not); else the pin on
    /// a pinned card.
    private struct CardEnd {
        let amount: GroupAmount?
        let pinned: Bool
        let onPhoto: Bool
        var grip = false
        var isEmpty: Bool { !grip && amount == nil && !pinned }
    }

    @ViewBuilder
    private func endView(_ end: CardEnd) -> some View {
        if end.grip {
            GroupGripGlyph()
        } else if let amount = end.amount {
            GroupAmountEnd(amount: amount, onPhoto: end.onPhoto)
        } else if end.pinned {
            GroupPinGlyph(onPhoto: end.onPhoto)
        }
    }

    /// An act from the menu or VoiceOver, on the list as it is now.
    private func act(_ action: GroupAction, _ id: String) {
        GroupOrderPrefs.write(GroupOrdering.writes(action, id: id, layout: layout, pins: storedPins, sort: storedSort))
    }

    /// A card's tap or its People link, unless it is the release of a hold.
    private func open(_ id: String, people: Bool = false) {
        guard !swallowed.contains(id) else { return }
        if people { peopleGroup = OpenedGroup(id: id) } else { openedGroup = OpenedGroup(id: id) }
    }

    @ViewBuilder
    private func card(_ named: NamedGroupWire, photo: UIImage?, end: CardEnd, actions: [GroupAction], raised: Bool) -> some View {
        if let photo {
            photoCard(named, photo, end: end, actions: actions, raised: raised)
        } else {
            plainCard(named, end: end, actions: actions, raised: raised)
        }
    }

    /// D-187 (the founder): a group with a photo is the photo, edge to edge,
    /// its words white over `PhotoCard`'s gradient.
    private func photoCard(_ named: NamedGroupWire, _ photo: UIImage, end: CardEnd, actions: [GroupAction],
                           raised: Bool) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            // The card's tap is its press and hold's (`GroupHold`): a Button here would take the hold's touch.
            Group {
                VStack(alignment: .leading, spacing: 2) {
                    // The top band holds only the chip, on its own film (the photo pill).
                    HStack(spacing: 10) {
                        Spacer(minLength: 0)
                        // D-265: the amount or the pin, before the chip.
                        endView(end)
                        if named.group.id == selectedID {
                            Text(verbatim: GroupsCopy.showing)
                                .microLabelFont()
                                .padding(.horizontal, 10)
                                .padding(.vertical, 5)
                                .themePill(.photo)
                        }
                    }
                    .frame(height: PhotoCard.band - 16, alignment: .top)
                    Spacer(minLength: 12)
                    Text(verbatim: named.group.name)
                        .font(TypeRole.display(22, weight: 700))
                        .foregroundStyle(.white)
                    Text(verbatim: GroupsCopy.detail(people: named.members.count,
                                                     currency: named.group.settlementCurrency))
                        .font(TypeRole.body(TypeScale.detail))
                        .foregroundStyle(.white)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(Rectangle())
            }
            .groupCardOpens { open(named.group.id) }
            // D-265: the press-and-hold menu's actions, for VoiceOver.
            .groupCardActions(actions) { act($0, named.group.id) }
            if !copies.contains(named.group.id) {
                Button { open(named.group.id, people: true) } label: {
                    // D-220 fix wave (I1): 44 pt tall, the whole frame the tap (Android's 48 dp).
                    Text(verbatim: GroupsCopy.people(named.group.name))
                        .font(TypeRole.label(14))
                        .foregroundStyle(.white)
                        .underline()
                        .frame(minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
        }
        .padding(16)
        .frame(maxWidth: .infinity, minHeight: PhotoCard.cardHeight, alignment: .bottomLeading)
        .background { PhotoBackdrop(photo: photo) }
        .photoFrame(radius: nil)
        // D-265: lifted, or its menu open: the accent edge (Android's twin).
        .overlay { if raised { ThemeArt.cardShape(AppearanceState.shared.theme).stroke(Tokens.accent, lineWidth: 1) } }
    }

    private func plainCard(_ named: NamedGroupWire, end: CardEnd, actions: [GroupAction], raised: Bool) -> some View {
        // D-223 (L-D217-1): the stack spacing both shells read (12, iOS's value before).
        VStack(alignment: .leading, spacing: ThemeArt.m("groupsCardSpacing")) {
            // D-180: a group opens its page, which makes it the group Add,
            // Expenses and Settle up use.
            // The card's tap is its press and hold's (`GroupHold`): a Button here would take the hold's touch.
            Group {
                HStack(spacing: 12) {
                    GroupTile(group: named.group)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(verbatim: named.group.name)
                            .font(TypeRole.name(17))
                            .foregroundStyle(Tokens.text)
                        // D-220 (L25): Norse's gold rune between the parts.
                        Separator.text(GroupsCopy.detailParts(people: named.members.count,
                                                              currency: named.group.settlementCurrency), size: TypeScale.detail)
                            .font(TypeRole.body(TypeScale.detail))
                            .foregroundStyle(Tokens.textDim)
                    }
                    Spacer(minLength: 8)
                    if named.group.id == selectedID {
                        Text(verbatim: GroupsCopy.showing)
                            .microLabelFont()
                            .padding(.horizontal, 10)
                            .padding(.vertical, 5)
                            .themePill(.accent)
                    }
                    // D-265: the amount, the pin or the grip, at the card's end (12 after the words, Android's too).
                    if !end.isEmpty {
                        endView(end)
                    }
                }
                .contentShape(Rectangle())
            }
            .groupCardOpens { open(named.group.id) }
            // D-265: the press-and-hold menu's actions, for VoiceOver.
            .groupCardActions(actions) { act($0, named.group.id) }
            if !copies.contains(named.group.id) {
                Button { open(named.group.id, people: true) } label: {
                    // D-220 fix wave (I1): 44 pt tall, the whole frame the tap (Android's 48 dp).
                    Text(verbatim: GroupsCopy.people(named.group.name))
                        .font(TypeRole.body(TypeScale.detail))
                        .foregroundStyle(Tokens.accent)
                        .frame(minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
        }
        // D-265: lifted, or its menu open: the raised fill and the accent edge (the mock-up's; Android's twin).
        .glassCard(tint: raised ? Tokens.surfaceRaised.opacity(0.9) : nil)
        .overlay { if raised { ThemeArt.cardShape(AppearanceState.shared.theme).stroke(Tokens.accent, lineWidth: 1) } }
    }

    /// A group whose place for this account has not arrived: its tile and
    /// name, and the waiting line. No actions; it resolves when the missing
    /// records arrive.
    private func waitingRow(_ group: LedgerStore.WaitingGroup) -> some View {
        HStack(spacing: 12) {
            PictureTile(id: group.id, name: group.name, picture: nil)
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: group.name)
                    .font(TypeRole.name(17))
                    .foregroundStyle(Tokens.text)
                Text(verbatim: GroupsCopy.waiting)
                    .font(TypeRole.body(TypeScale.detail))
                    .foregroundStyle(Tokens.textDim)
            }
            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .glassCard()
        .accessibilityElement(children: .combine)
    }

    /// D-265 fix wave (Minor 5): the reads run off the main thread (measured on a 3,000-record vault, the fix wave's
    /// report: the tab's reads took more than 50 ms on the simulator's main thread), then land on it together; a read
    /// that a newer one overtook is dropped. Android's twin reads on `Dispatchers.IO`.
    private func reload() {
        let store = self.store
        // Wave 2: your own record is read (and on a fresh phone written) here, on the main thread, before the read
        // goes off it: two reads at once never mint two, and New group's name step is known before any tap.
        do {
            needsYourName = try store.ensureSelf().name == nil
        } catch {
            self.error = String(localized: "Could not load groups. \(String(describing: error))")
            loaded = true
            return
        }
        readGeneration += 1
        let generation = readGeneration
        DispatchQueue.global(qos: .userInitiated).async {
            let read = Result { try GroupsRead.read(store) }
            DispatchQueue.main.async {
                guard generation == readGeneration else { return }
                loaded = true
                switch read {
                case .success(let r):
                    copies = r.copies
                    inputs = r.inputs
                    tooLarge = r.tooLarge
                    groups = r.named
                    waiting = r.waiting
                    selectedID = r.selectedID
                    error = nil
                case .failure(LedgerStore.GroupStoreError.needsYourName):
                    needsYourName = true
                    groups = []
                    waiting = []
                    inputs = []
                case .failure(let error):
                    self.error = String(localized: "Could not load groups. \(String(describing: error))")
                }
            }
        }
    }

}

/// D-265 fix wave: everything the Groups tab reads, in one pass off the main thread.
struct GroupsRead {
    let copies: Set<String>
    let named: [NamedGroupWire]
    let inputs: [GroupOrderIn]
    let tooLarge: Set<String>
    let waiting: [LedgerStore.WaitingGroup]
    let selectedID: String?

    /// Never `ensureSelf` (Wave 2): the screen reads you on the main thread first.
    static func read(_ store: LedgerStore) throws -> GroupsRead {
        let copies = Set(try store.readOnlyChecked().keys)
        let named = try store.namedGroups()
        // D-265: the nets Home draws (one ffiOverview); a group's amounts past i64 leave its nets empty. An overview
        // that fails leaves every net empty: the order still reads.
        let overview = try? HomeOverview.overview(store, named: named)
        return GroupsRead(copies: copies, named: named,
                          inputs: GroupOrdering.read(store, named: named, overview: overview),
                          tooLarge: Set(overview?.groups.filter(\.overflowed).map(\.groupId) ?? []),
                          waiting: try store.waitingGroups(), selectedID: try store.currentGroup()?.group.id)
    }
}

/// The Groups tab's words, one place; Android's twin is `GroupsCopy` in
/// GroupsTab.kt and the D-179 tests pin both.
enum GroupsCopy {
    static let empty = "No groups yet. Make one for a trip, a flat or a dinner, or join one a friend shared."
    static let showing = "Showing"
    static let openHint = "Opens this group"
    /// D-210 (Task 8 look): a group the records name but this account has no
    /// place in yet; Android's twin has the same words.
    static let waiting = "Waiting for this group to finish arriving."
    /// D-220 (L25): the line's parts; a card's body joins them through `Separator.text` (Norse's gold rune). The
    /// white line over a photo keeps `detail` (a white separator).
    static func detailParts(people: Int, currency: String) -> [String] { [GroupCopy.people(people), currency] }
    static func detail(people: Int, currency: String) -> String {
        detailParts(people: people, currency: currency).joined(separator: Separator.meta)
    }
    static func people(_ group: String) -> String { "People in \(group)" }
}

#if DEBUG
// D-235 (C4, iOS L1, decision 108): a proof surface, Debug builds only.
/// `--groups-proof` (D-179, headless verification, not a user flow): on an
/// empty ledger, gives you a name and makes three groups (the canvas's Goa
/// trip, Flat 4B and Paris), then shows the ordinary tabs on Groups.
/// Android's twin is `GroupsProof` in GroupsTab.kt.
struct GroupsProofScreen: View {
    @State private var ready = false
    @State private var failure: String?

    var body: some View {
        if ready {
            // D-247: `--settle-look <step>` (Debug only, a look's surface): You's page for the ring, Flat 4B's page for
            // the count, else Settle up.
            switch SettleLook.step {
            case nil: HomeShell(startOn: .groups)
            case "ring", "ring-nolock": NavigationStack { AccountHubScreen(vaultPath: LedgerStore.defaultStore().path) }
            case "group":
                NavigationStack { GroupPageScreen(groupID: (try? SettleLook.flat(LedgerStore.defaultStore()).group.id) ?? "") }
            default: HomeShell(startOn: .settle)
            }
        } else if let failure {
            Text(verbatim: failure).font(TypeRole.body()).padding()
        } else {
            ProgressView().task {
                do {
                    try GroupsProof.seed(LedgerStore.defaultStore())
                    // D-265: `--order-look` adds two groups (five in two currencies) for the Groups tab's order look.
                    if GroupOrderLook.on { try GroupOrderLook.seed(LedgerStore.defaultStore()) }
                    try SettleLook.apply(LedgerStore.defaultStore())
                    ready = true
                } catch {
                    failure = "\(error)"
                }
            }
        }
    }
}

/// D-247: the look's states on top of the groups proof (`--settle-look <step>`, Debug only): `you` records every one of
/// your Goa trip and Flat 4B settles (Goa all settled; in Flat 4B you are square, Kiran still owes Meera); `partial` holds 1,200.00 of the 3,000.00 Sam owes you (the toast
/// with Undo, the remainder); `undo` holds it and takes it back ("Not recorded."); `sheet` and `toomuch` open Paris's
/// "Another amount" (the second typed over the debt).
@MainActor
enum SettleLook {
    static var step: String? {
        let args = ProcessInfo.processInfo.arguments
        guard let i = args.firstIndex(of: "--settle-look"), i + 1 < args.count else { return nil }
        return args[i + 1]
    }

    static func flat(_ store: LedgerStore) throws -> NamedGroupWire {
        guard let flat = try store.namedGroups().first(where: { $0.group.name == "Flat 4B" }) else { throw LedgerStore.LoadError.corrupt }
        return flat
    }

    static func apply(_ store: LedgerStore) throws {
        guard let step, try store.loadSettlements().isEmpty else { return }
        let sections = try SettleAll.sections(store)
        func card(_ group: String) -> (SettleSection, BalanceLineOut, ShareOut)? {
            guard let s = sections.first(where: { $0.named.group.name == group }), let line = s.lines.first,
                  let e = line.entries.first else { return nil }
            return (s, line, e)
        }
        switch step {
        case "you":
            for s in sections where ["Goa trip", "Flat 4B"].contains(s.named.group.name) {
                for line in s.lines { for e in line.entries { try SettleAll.record(store: store, entry: e, currency: line.currencyCode, named: s.named) } }
            }
        case "partial", "undo":
            guard let (s, line, e) = card("Goa trip") else { return }
            try SettleHold.shared.hold(SettleAll.settlement(for: e, currency: line.currencyCode, in: s.named, amount: 120_000),
                                       other: LedgerStore.label(for: e.id, in: s.named), store: store)
            if step == "undo", let id = SettleHold.shared.pending?.id { SettleHold.shared.undo(id) }
        default: break
        }
    }

    /// `sheet` / `toomuch`: the card whose sheet opens, once.
    static var opened = false
    static func draft(_ sections: [SettleSection]) -> OtherAmountDraft? {
        guard step == "sheet" || step == "toomuch", !opened,
              let s = sections.first(where: { $0.named.group.name == "Paris" }), let line = s.lines.first,
              let e = line.entries.first else { return nil }
        opened = true
        return OtherAmountDraft(key: SettleAll.key(named: s.named, currency: line.currencyCode, entry: e), entry: e,
                                currency: line.currencyCode, named: s.named, other: "Ana")
    }
}

/// D-265: `--groups-proof --order-look` (a look's tool, Debug builds only): after the proof's three groups, Lisbon trip (EUR,
/// where you owe) and Book club (INR, nothing spent: settled), so the Groups tab shows five groups in two currencies, every
/// sort and both amount captions. Only once, on the proof's own ledger. Android's twin is `GroupOrderLook` in
/// GroupsProof.kt (the same two groups and expense).
enum GroupOrderLook {
    static var on: Bool { ProcessInfo.processInfo.arguments.contains("--order-look") }

    static func seed(_ store: LedgerStore) throws {
        let have = Set(try store.namedGroups().map(\.group.name))
        if !have.contains("Lisbon trip") {
            let lisbon = try store.createGroup(name: "Lisbon trip", settlementCurrency: "EUR", people: ["Ana", "Rui"])
            let ids = lisbon.members.map(\.id)
            let each = Int64(31_040) / Int64(ids.count)
            let now = UInt64(Date().timeIntervalSince1970 * 1000)
            _ = try store.appendExpense(LedgerStore.ExpenseDTO(
                payer: ids[1], paidMinor: each * Int64(ids.count), currencyCode: "EUR", group: lisbon.group.id,
                conversion: nil, shares: ids.map { .init(id: $0, amountMinor: each) }, note: "Apartment",
                timestampMs: now - 3_600_000, category: nil, addedBy: ids[1]
            ))
        }
        if !have.contains("Book club") {
            _ = try store.createGroup(name: "Book club", settlementCurrency: "INR", people: ["Meera", "Kiran", "Ana"])
        }
    }
}

enum GroupsProof {
    /// Only when there is no group yet: a proof never adds to a real ledger.
    static func seed(_ store: LedgerStore) throws {
        if try store.ensureSelf().name == nil { _ = try store.setYourName("Prithvi") }
        guard try store.namedGroups().isEmpty else { return }
        _ = try store.createGroup(name: "Goa trip", settlementCurrency: "INR", people: ["Rahul", "Meera", "Sam"])
        _ = try store.createGroup(name: "Flat 4B", settlementCurrency: "INR", people: ["Meera", "Kiran"])
        _ = try store.createGroup(name: "Paris", settlementCurrency: "EUR", people: ["Ana"])
        // D-180: a few expenses, so Balance and a group's page have numbers.
        let groups = try store.namedGroups()
        let tree = ffiCategoryTreeDefault()
        func leaf(_ parent: String, _ name: String) -> String? {
            let p = tree.categories.first { $0.parent == nil && $0.name == parent }
            return tree.categories.first { $0.parent == p?.id && $0.name == name }?.id
        }
        func add(_ group: String, payer: Int, _ minor: Int64, _ code: String, _ note: String,
                 _ category: String?, hoursAgo: UInt64) throws {
            guard let g = groups.first(where: { $0.group.name == group }) else { return }
            let ids = g.members.map(\.id)
            let each = minor / Int64(ids.count)
            let now = UInt64(Date().timeIntervalSince1970 * 1000)
            _ = try store.appendExpense(LedgerStore.ExpenseDTO(
                payer: ids[payer], paidMinor: each * Int64(ids.count), currencyCode: code, group: g.group.id,
                conversion: nil, shares: ids.map { .init(id: $0, amountMinor: each) }, note: note,
                // D-189: added by whoever paid, so Activity has something to show.
                timestampMs: now - hoursAgo * 3_600_000, category: category, addedBy: ids[payer]
            ))
        }
        try add("Goa trip", payer: 0, 1_200_000, "INR", "Villa, 2 nights", leaf("Stay", "Rentals"), hoursAgo: 30)
        try add("Goa trip", payer: 1, 480_000, "INR", "Dinner at Britto's", leaf("Food & Drink", "Restaurants"), hoursAgo: 3)
        try add("Goa trip", payer: 2, 160_000, "INR", "Scooters", leaf("Travel", "Rentals"), hoursAgo: 2)
        try add("Flat 4B", payer: 0, 270_000, "INR", "Electricity", leaf("Bills & Utilities", "Electricity"), hoursAgo: 26)
        try add("Flat 4B", payer: 1, 135_000, "INR", "Groceries", leaf("Food & Drink", "Groceries"), hoursAgo: 20)
        try add("Paris", payer: 1, 6_400, "EUR", "Museum passes", leaf("Entertainment", "Events"), hoursAgo: 300)
    }
}
#endif
