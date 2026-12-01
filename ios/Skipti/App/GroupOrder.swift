import SwiftUI

// D-265 (decisions 333, 334, 349; ADR-0043 amended): the Groups tab's order, pins and sort, synced with the account.
// Core decides everything that is a decision: the order (`ffiOrderGroups`), and pin, unpin and move (`ffiPinGroup`,
// `ffiUnpinGroup`, `ffiMoveGroup`). This file gathers core's inputs from the vault, names the words, turns a person's act
// into the setting writes (through `SettingsSync.set`, the one write funnel), and draws the list's own pieces (the Sort
// button and its menu, a section's header, the pin, a card's amount, the drop gap and the lifted card). Android's twin
// is GroupOrder.kt (and GroupsTab.kt for the views).

/// The five sorts: the stored word (the wire's, core's), the Sort button's word, and the menu row's two lines.
enum GroupSort: String, CaseIterable, Equatable {
    case custom, newest, oldest, amount, activity

    var stored: String { rawValue }

    var button: String {
        switch self {
        case .custom: return "Custom"
        case .newest: return "Newest"
        case .oldest: return "Oldest"
        case .amount: return "Amount"
        case .activity: return "Activity"
        }
    }

    var title: String {
        switch self {
        case .custom: return "Custom"
        case .newest: return "Newest first"
        case .oldest: return "Oldest first"
        case .amount: return "Amount outstanding"
        case .activity: return "Recent activity"
        }
    }

    var hint: String {
        switch self {
        case .custom: return "your order"
        case .newest, .oldest: return "date created"
        case .amount: return "per currency"
        case .activity: return "last expense"
        }
    }

    /// What the button shows for a stored word: an unknown or missing word reads as Custom, as core reads it.
    static func parse(_ stored: String?) -> GroupSort { allCases.first { $0.stored == stored } ?? .custom }
}

/// The press-and-hold menu's rows and the VoiceOver actions on a card, in this order.
enum GroupAction: String, CaseIterable, Equatable {
    case pin = "Pin"
    case unpin = "Unpin"
    case moveUp = "Move up"
    case moveDown = "Move down"
    case moveTop = "Move to top"

    var word: String { rawValue }
}

/// The list's words, one place; Android's twin is `GroupOrderCopy` in GroupOrder.kt.
enum GroupOrderCopy {
    static let pinned = "Pinned"
    static let all = "All groups"
    static let settled = "Settled"
    static let owed = "you're owed"
    static let youOwe = "you owe"
    static let settledCaption = "settled"
    /// VoiceOver's name for the Sort button; its value is the sort's button word.
    static let sort = "Sort"

    /// A section's label: All groups, the currency's code, or Settled.
    static func label(_ kind: GroupSectionKind) -> String {
        switch kind {
        case .all: return all
        case .currency(let code): return code
        case .settled: return settled
        }
    }
}

/// What a card shows at its end in the amount sort: the amount in its filed currency and the caption.
enum GroupAmount: Equatable {
    case owed(Int64, String)
    case youOwe(Int64, String)
    case settled
    /// D-259: core marked the group's amounts too large to add up.
    case tooLarge
}

/// Where this phone keeps the three settings: UserDefaults, under the wire keys (as every synced setting since D-244;
/// the screens read them through `@AppStorage`, so a tap's or an arrival's write re-orders at once). Unset reads as
/// empty, which core reads as the default (Custom, no order, no pins).
enum GroupOrderPrefs {
    enum Order { static let storageKey = "groups.order" }
    enum Pins { static let storageKey = "groups.pins" }
    enum Sort { static let storageKey = "groups.sort" }

    static let orderKey = Order.storageKey
    static let pinsKey = Pins.storageKey
    static let sortKey = Sort.storageKey

    /// A person's act: each write through SettingsSync.set (stored here, shown at once, and with an account the setting
    /// record), then what waits goes up at once, as a settings page's close sends it: the act is finished.
    @MainActor static func write(_ writes: [GroupOrdering.Write]) {
        guard !writes.isEmpty else { return }
        for w in writes { SettingsSync.set(w.key, w.value) }
        SettingsSync.pageClosed()
    }
}

/// The pure half: core's inputs from the vault's reads, and what each act writes. Android's twin is `GroupOrdering`.
enum GroupOrdering {
    /// One setting write.
    struct Write: Equatable {
        let key: String
        let value: String
    }

    /// The records that are a group's activity: an expense (1), a payment (2), an expense's edit or deletion (5) and a
    /// balance moved off a removed person (6). Never a group operation (3) or a person's own record.
    static let activityTypes: Set<UInt8> = [
        LedgerStore.Sync.expenseType, LedgerStore.Sync.settlementType, LedgerStore.Sync.revisionType,
        LedgerStore.Sync.redistributionType,
    ]

    /// When each group was made: its create record's time, from core's `created` (`millis:counter:device`).
    static func createdMs(_ groups: [ProjectedGroupOut]) -> [String: Int64] {
        var out: [String: Int64] = [:]
        for g in groups {
            if let ms = LedgerMeta.sinceMs(created: g.created) { out[g.group.id] = Int64(clamping: ms) }
        }
        return out
    }

    /// Recent activity, one pass over the vault's records: each group's newest expense, payment, edit or moved balance on
    /// this phone, by the record's clock (yours too: the mock-up's "the time of the group's newest expense, payment or
    /// move on this phone"). A group with none is absent.
    static func lastActivity(_ records: [RecordWire]) -> [String: Int64] {
        var out: [String: Int64] = [:]
        for r in records {
            guard let g = r.groupId, activityTypes.contains(r.recordType) else { continue }
            let at = Int64(clamping: r.hlcMillis)
            if at > (out[g] ?? Int64.min) { out[g] = at }
        }
        return out
    }

    /// Core's input, one per group in `named`: a group whose created time cannot be read sorts as the oldest (0).
    static func inputs(_ named: [NamedGroupWire], created: [String: Int64], activity: [String: Int64],
                       overview: OverviewOut?) -> [GroupOrderIn] {
        var nets: [String: [CurrencyAmountOut]] = [:]
        for g in overview?.groups ?? [] { nets[g.groupId] = g.nets }
        return named.map { n in
            let id = n.group.id
            return GroupOrderIn(id: id, name: n.group.name, settlementCurrency: n.group.settlementCurrency,
                                createdMs: created[id] ?? 0, lastActivityMs: activity[id], nets: nets[id] ?? [])
        }
    }

    /// The vault's reads for `inputs`: the projection's created times and one pass over the records. `overview` is the
    /// same `ffiOverview` Home draws. Never throws (D-265 fix wave, Minor 4): see `readOr`.
    static func read(_ store: LedgerStore, named: [NamedGroupWire], overview: OverviewOut?) -> [GroupOrderIn] {
        readOr(named, overview: overview, created: { try LedgerStore.Sync.projectGroups(store).groups },
               records: { try store.allRecords() })
    }

    /// `inputs` from the two reads; a read that fails never blanks Home or fails the Groups tab: every group is still
    /// core's input, with no created time (0) and no activity, so the stored order and pins still apply and the rest keep
    /// the vault's order. Android's twin is `GroupOrdering.readOr`.
    static func readOr(_ named: [NamedGroupWire], overview: OverviewOut?, created: () throws -> [ProjectedGroupOut],
                       records: () throws -> [RecordWire]) -> [GroupOrderIn] {
        do {
            return inputs(named, created: createdMs(try created()), activity: lastActivity(try records()), overview: overview)
        } catch {
            return inputs(named, created: [:], activity: [:], overview: overview)
        }
    }

    /// Core's order for the stored settings.
    static func layout(_ inputs: [GroupOrderIn], order: String, pins: String, sort: String, currency: String) -> GroupOrderOut {
        ffiOrderGroups(groups: inputs, order: order, pins: pins, sort: sort, defaultCurrency: currency)
    }

    /// The unpinned groups as the list shows them, every section in turn: what a move works on.
    static func visible(_ layout: GroupOrderOut) -> [String] { layout.sections.flatMap(\.ids) }

    /// Every group, pinned first then the sections: Home's grid.
    static func flat(_ layout: GroupOrderOut) -> [String] { layout.pinned + visible(layout) }

    /// `named` in `layout`'s order; a group core did not place (none should be) keeps its place after them.
    static func ordered(_ named: [NamedGroupWire], _ layout: GroupOrderOut?) -> [NamedGroupWire] {
        guard let layout else { return named }
        var byId: [String: NamedGroupWire] = [:]
        for n in named where byId[n.group.id] == nil { byId[n.group.id] = n }
        let placed = flat(layout).compactMap { byId[$0] }
        let ids = Set(placed.map(\.group.id))
        return placed + named.filter { !ids.contains($0.group.id) }
    }

    /// The currency each group's card shows its amount in, the amount sort's filing as core makes it (no pins, so a
    /// pinned group is filed too); absent for a group filed under Settled.
    static func filing(_ inputs: [GroupOrderIn], currency: String) -> [String: String] {
        let out = ffiOrderGroups(groups: inputs, order: "", pins: "", sort: GroupSort.amount.stored, defaultCurrency: currency)
        var filed: [String: String] = [:]
        for section in out.sections {
            guard case .currency(let code) = section.kind else { continue }
            for id in section.ids { filed[id] = code }
        }
        return filed
    }

    /// A card's amount: the viewer's net in its filed currency (signed: above zero is owed to you), else settled.
    static func amount(_ nets: [CurrencyAmountOut], code: String?, tooLarge: Bool) -> GroupAmount {
        if tooLarge { return .tooLarge }
        guard let code else { return .settled }
        let net = nets.first { $0.currencyCode == code }?.amountMinor ?? 0
        if net > 0 { return .owed(net, code) }
        if net < 0 { return .youOwe(net == Int64.min ? Int64.max : -net, code) }
        return .settled
    }

    /// What the press-and-hold menu and VoiceOver offer on a card: a pinned card Unpin, then the moves WITHIN Pinned
    /// (D-265 fix wave: the approved mock-up's menu); an unpinned one Pin (while core would take it), then the moves that
    /// would move it among the unpinned. Only what does something.
    static func actions(_ id: String, layout: GroupOrderOut, pins: String) -> [GroupAction] {
        let pinned = layout.pinned.contains(id)
        let list = pinned ? layout.pinned : visible(layout)
        guard let at = list.firstIndex(of: id) else { return [] }
        var out: [GroupAction] = []
        if pinned { out.append(.unpin) } else if ffiPinGroup(pins: pins, groupId: id) != pins { out.append(.pin) }
        if at > 0 { out.append(.moveUp) }
        if at < list.count - 1 { out.append(.moveDown) }
        if at > 0 { out.append(.moveTop) }
        return out
    }

    /// The writes an act makes: a pin or an unpin writes `groups.pins`; a move of an unpinned card writes `groups.order`
    /// (core's move over the visible list) and, when the sort was not Custom, `groups.sort = custom` (a move is what
    /// switches it); a move of a pinned card writes `groups.pins` (core's move over the pinned cards shown; the sort is
    /// untouched). An act that changes nothing writes nothing. `sort` is the stored word.
    static func writes(_ action: GroupAction, id: String, layout: GroupOrderOut, pins: String, sort: String) -> [Write] {
        switch action {
        case .pin:
            let next = ffiPinGroup(pins: pins, groupId: id)
            return next == pins ? [] : [Write(key: GroupOrderPrefs.pinsKey, value: next)]
        case .unpin:
            let next = ffiUnpinGroup(pins: pins, groupId: id)
            return next == pins ? [] : [Write(key: GroupOrderPrefs.pinsKey, value: next)]
        case .moveUp, .moveDown, .moveTop:
            let to: GroupMove = action == .moveUp ? .up : action == .moveDown ? .down : .top
            return layout.pinned.contains(id) ? movePinned(id, to: to, layout: layout, pins: pins)
                : move(id, to: to, layout: layout, sort: sort)
        }
    }

    /// A pinned card's move: core's move over the pinned cards as shown, then any stored pin this phone does not show
    /// (a group still arriving) kept after them, so a move here never drops another phone's pin.
    private static func movePinned(_ id: String, to: GroupMove, layout: GroupOrderOut, pins: String) -> [Write] {
        let shown = layout.pinned
        let moved = ffiMoveGroup(visible: shown, groupId: id, to: to)
        guard moved != shown.joined() else { return [] }
        let chars = Array(pins)
        let kept = stride(from: 0, to: chars.count - chars.count % 32, by: 32).map { String(chars[$0..<$0 + 32]) }
            .filter { !shown.contains($0) }.joined()
        return [Write(key: GroupOrderPrefs.pinsKey, value: moved + kept)]
    }

    /// A drop: `id` lands at `index` of the visible list (its index in the result). Pinned cards are never dragged.
    static func drop(_ id: String, index: Int, layout: GroupOrderOut, sort: String) -> [Write] {
        move(id, to: .to(index: UInt32(clamping: max(index, 0))), layout: layout, sort: sort)
    }

    private static func move(_ id: String, to: GroupMove, layout: GroupOrderOut, sort: String) -> [Write] {
        let visible = visible(layout)
        guard visible.contains(id) else { return [] }
        let order = ffiMoveGroup(visible: visible, groupId: id, to: to)
        guard order != visible.joined() else { return [] }
        var out = [Write(key: GroupOrderPrefs.orderKey, value: order)]
        if sort != GroupSort.custom.stored { out.append(Write(key: GroupOrderPrefs.sortKey, value: GroupSort.custom.stored)) }
        return out
    }

    // MARK: - The drag (pure; Android's twin is the same three functions in GroupOrder.kt, one golden table)

    /// Where a lifted card would land: its index in the result, the number of the OTHER cards whose centre lies above the
    /// lifted card's centre. `centres` are the cards' centres when it was lifted, in list order.
    static func dropIndex(centres: [CGFloat], from: Int, centre: CGFloat) -> Int {
        centres.enumerated().filter { $0.offset != from && $0.element < centre }.count
    }

    /// Where the lifted card's place opens while it is held over `to`: the top of the slot it would take, in the list's
    /// coordinates (`tops` and `heights` as they were when it was lifted). Going down, the cards it passed move up and the
    /// slot ends where card `to` ended; going up, the slot starts where card `to` started. Exact with section headers
    /// between the cards too (the gaps between the cards it passed are kept).
    static func slotTop(tops: [CGFloat], heights: [CGFloat], from: Int, to: Int) -> CGFloat {
        if to > from { return tops[to] + heights[to] - heights[from] }
        if to < from { return tops[to] }
        return tops[from]
    }

    /// How far card `j` moves aside while card `from` is held over `to`: one place up or down for the cards it passed,
    /// none for the rest. One place is the lifted card's height plus the gap the moving card crosses, read from `tops`
    /// and `heights` (a section header between two cards is in that gap, so in the amount sort a card lands in the next
    /// card's place and never on a currency header).
    static func shift(_ j: Int, from: Int, to: Int, tops: [CGFloat], heights: [CGFloat]) -> CGFloat {
        if j == from { return 0 }
        if from < to, j > from, j <= to { return -(heights[from] + tops[j] - tops[j - 1] - heights[j - 1]) }
        if to < from, j >= to, j < from { return heights[from] + tops[j + 1] - tops[j] - heights[j] }
        return 0
    }

    /// Where a menu opens for an anchor (the Sort button, or a held card), in window coordinates: its trailing edge on
    /// the anchor's, kept `margin` inside the screen; below the anchor by `gap` when it fits above `bottom`, else above it
    /// when that fits below `top`, else as low as it fits. Android's twin is the same function in GroupOrder.kt.
    static func menuOrigin(anchorTop: CGFloat, anchorBottom: CGFloat, anchorRight: CGFloat, width: CGFloat, height: CGFloat,
                           screenWidth: CGFloat, top: CGFloat, bottom: CGFloat, gap: CGFloat, margin: CGFloat) -> CGPoint {
        let x = min(max(anchorRight - width, margin), screenWidth - margin - width)
        let below = anchorBottom + gap
        let above = anchorTop - gap - height
        let y: CGFloat
        if below + height <= bottom { y = below } else if above >= top { y = above } else { y = max(top, bottom - height) }
        return CGPoint(x: x, y: y)
    }
}

/// D-265 fix wave: a card held up: which, from which place in the visible list, how far it moved, whether past the touch
/// slop, and where every visible card sat when it was lifted (tops and heights in the list's space). Android's twin is
/// `GroupLift` in GroupsTab.kt.
struct GroupLift: Equatable {
    let id: String
    let from: Int
    var dy: CGFloat = 0
    var moved = false
    let tops: [CGFloat]
    let heights: [CGFloat]

    /// How long a press is held before the card lifts (SwiftUI's long press), and how far the lifted card moves before it
    /// is a drag rather than a hold released where it was (Android's touch slop, 8 dp).
    static let holdSeconds = 0.5
    static let slop: CGFloat = 8

    var centres: [CGFloat] { tops.indices.map { tops[$0] + heights[$0] / 2 } }
    /// Where it would land now (core's `To { index }`).
    var target: Int { GroupOrdering.dropIndex(centres: centres, from: from, centre: centres[from] + dy) }
}

/// D-265 fix wave (Minor 7): the list's core calls once per change of what they read, not once per body evaluation, as
/// Android's `remember` keys them: the layout (inputs, the three settings, the currency) and the amount sort's filing
/// (inputs, the currency). A reference the screen holds in `@State`; it is not observed (a cache, never a source).
final class GroupLayoutMemo {
    private var layoutKey: [AnyHashable]?
    private var layoutValue: GroupOrderOut?
    private var filingKey: [AnyHashable]?
    private var filingValue: [String: String] = [:]
    /// How many times core was asked (the memo's test reads it).
    private(set) var computes = 0

    func layout(_ inputs: [GroupOrderIn], order: String, pins: String, sort: String, currency: String) -> GroupOrderOut {
        let key: [AnyHashable] = [inputs, order, pins, sort, currency]
        if let layoutValue, layoutKey == key { return layoutValue }
        computes += 1
        let out = GroupOrdering.layout(inputs, order: order, pins: pins, sort: sort, currency: currency)
        layoutKey = key
        layoutValue = out
        return out
    }

    func filing(_ inputs: [GroupOrderIn], currency: String) -> [String: String] {
        let key: [AnyHashable] = [inputs, currency]
        if filingKey == key { return filingValue }
        computes += 1
        filingValue = GroupOrdering.filing(inputs, currency: currency)
        filingKey = key
        return filingValue
    }
}

/// D-265 fix wave: the two menus' one surface (the mock-up's: radius 16, a hairline edge, 6 padding, rows 12 by 10 with
/// radius 10, a title and its hint 16 apart) and where they open (8 from the anchor, 16 inside the screen). The Sort menu
/// and the press-and-hold menu are each a fixed width, measured in DoneMomentsTests' width table. Android's twin is
/// `GroupMenu` in GroupOrder.kt (its GroupOrderTest reads these lines).
enum GroupMenu {
    static let sortWidth: CGFloat = 304
    static let holdWidth: CGFloat = 220
    static let radius: CGFloat = 16
    static let pad: CGFloat = 6
    static let rowRadius: CGFloat = 10
    static let rowPadH: CGFloat = 12
    static let rowPadV: CGFloat = 10
    static let hintGap: CGFloat = 16
    static let rowMin: CGFloat = 44
    static let gap: CGFloat = 8
    static let margin: CGFloat = 16
    /// The space between a title and its hint when the hint drops under it.
    static let hintUnder: CGFloat = 2

    /// A menu row's one decision: its hint sits beside its title when the two and the gap fit the row's room, else
    /// under it. The width tables hold every Sort row to "beside" at the default text size.
    static func beside(title: CGFloat, hint: CGFloat, room: CGFloat) -> Bool { title + hintGap + hint <= room }

    /// The room a row's words have in a menu `width` wide: the panel's padding and the row's, each side.
    static func room(_ width: CGFloat) -> CGFloat { width - 2 * pad - 2 * rowPadH }
}

// MARK: - The views

/// A section's label and how many cards it holds (the mock-up's "Pinned 2"), one VoiceOver heading.
struct GroupSectionHeader: View {
    let label: String
    let count: Int

    var body: some View {
        HStack(alignment: .firstTextBaseline) {
            Text(verbatim: label).sectionLabel().foregroundStyle(Tokens.textDim)
            Spacer(minLength: 8)
            Text(verbatim: "\(count)").microLabelFont().foregroundStyle(Tokens.textDim)
        }
        .padding(.top, 4)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isHeader)
    }
}

/// The Sort button, the bar's item before the account glyph: the sort in use and a chevron, in the accent on the
/// surface. Its menu of the five sorts (title left, hint right, the one in use on the accent's soft fill) is the Group
/// menu, opened below the button's 44 pt frame (D-265 fix wave: Android's twin anchors to the same frame).
struct GroupSortButton: View {
    let sort: GroupSort
    let onPick: (GroupSort) -> Void
    @State private var frame: CGRect = .zero

    var body: some View {
        let shape = ThemeArt.pillShape(AppearanceState.shared.theme)
        Button {
            GroupMenuHost.shared.show(GroupMenuRequest(anchor: frame, width: GroupMenu.sortWidth, rows: GroupSort.allCases.map { option in
                GroupMenuRow(id: option.stored, title: option.title, hint: option.hint, on: option == sort) { onPick(option) }
            }))
        } label: {
            HStack(spacing: 6) {
                Text(verbatim: sort.button)
                    .font(TypeRole.body(TypeScale.pill, weight: 500))
                    .lineLimit(1)
                    .fixedSize()
                LucideIcon(glyph: .chevronRight, size: 12).rotationEffect(.degrees(90))
            }
            .foregroundStyle(Tokens.accent)
            .padding(.horizontal, 12)
            .padding(.vertical, 7)
            .background(Tokens.surface, in: shape)
            .overlay(shape.stroke(Tokens.hairline, lineWidth: 1))
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { frame = $0 }
        .accessibilityLabel(Text(verbatim: GroupOrderCopy.sort))
        .accessibilityValue(Text(verbatim: sort.button))
    }
}

/// Lucide's pin on a pinned card, in the watch colour (white over a photo).
struct GroupPinGlyph: View {
    var onPhoto = false

    var body: some View {
        LucideIcon(glyph: .pin, size: 16)
            .foregroundStyle(onPhoto ? Color.white : Tokens.watch)
            .accessibilityLabel(Text(verbatim: GroupOrderCopy.pinned))
    }
}

/// The lifted card's grip, six dots in the faint colour (the mock-up's drawing).
struct GroupGripGlyph: View {
    var body: some View {
        Canvas { context, size in
            let r = size.width * 1.6 / 24
            for x in [9.0, 15.0] {
                for y in [6.0, 12.0, 18.0] {
                    let c = CGPoint(x: size.width * x / 24, y: size.height * y / 24)
                    context.fill(Path(ellipseIn: CGRect(x: c.x - r, y: c.y - r, width: 2 * r, height: 2 * r)),
                                 with: .color(Tokens.textFaint))
                }
            }
        }
        .frame(width: 18, height: 18)
        .accessibilityHidden(true)
    }
}

/// A card's end in the amount sort: core's amount in the owing colour (owed to you) or the owed colour (you owe), its
/// caption under it in the faint colour; Settled is the caption alone. White over a photo.
struct GroupAmountEnd: View {
    let amount: GroupAmount
    var onPhoto = false

    var body: some View {
        let faint = onPhoto ? Color.white.opacity(0.85) : Tokens.textFaint
        VStack(alignment: .trailing, spacing: 2) {
            switch amount {
            case .owed(let minor, let code):
                Text(verbatim: RolesMoney.format(minor, code) ?? "")
                    .font(TypeRole.numeric(TypeScale.detail, weight: 500))
                    .foregroundStyle(onPhoto ? Color.white : Tokens.owing)
                Text(verbatim: GroupOrderCopy.owed).font(TypeRole.body(TypeScale.footnote)).foregroundStyle(faint)
            case .youOwe(let minor, let code):
                Text(verbatim: RolesMoney.format(minor, code) ?? "")
                    .font(TypeRole.numeric(TypeScale.detail, weight: 500))
                    .foregroundStyle(onPhoto ? Color.white : Tokens.owed)
                Text(verbatim: GroupOrderCopy.youOwe).font(TypeRole.body(TypeScale.footnote)).foregroundStyle(faint)
            case .settled:
                Text(verbatim: GroupOrderCopy.settledCaption).font(TypeRole.body(TypeScale.footnote)).foregroundStyle(faint)
            case .tooLarge:
                Text(verbatim: LedgerCopy.tooLarge)
                    .font(TypeRole.body(TypeScale.footnote))
                    .foregroundStyle(faint)
                    .multilineTextAlignment(.trailing)
                    .frame(maxWidth: 120, alignment: .trailing)
            }
        }
        .accessibilityElement(children: .combine)
    }
}

/// Where a dragged card will land: a dashed outline in the card's own shape, the lifted card's height.
struct GroupDropGap: View {
    let height: CGFloat

    var body: some View {
        ThemeArt.cardShape(AppearanceState.shared.theme)
            .stroke(Tokens.accent.opacity(0.6), style: StrokeStyle(lineWidth: 1.5, dash: [6, 5]))
            .frame(maxWidth: .infinity)
            .frame(height: max(height, 48))
            .accessibilityHidden(true)
    }
}

/// D-265 fix wave: one row of a Group menu: its words (a hint beside or under them), whether it is the one in use, and
/// what it does.
struct GroupMenuRow: Identifiable {
    let id: String
    let title: String
    var hint: String? = nil
    var on = false
    let act: () -> Void
}

/// A menu to open: the anchor it opens from (window coordinates), its width, its rows, and what to do when it closes.
struct GroupMenuRequest {
    let anchor: CGRect
    let width: CGFloat
    let rows: [GroupMenuRow]
    var onClose: () -> Void = {}
}

/// D-265 fix wave: where the Groups tab's two menus are drawn: HomeShell's top layer (`GroupMenuLayer`), over the bars,
/// so a menu opens BELOW the Sort button (a popover from the bar covered it) and below a held card, as Android's popup.
@MainActor
@Observable
final class GroupMenuHost {
    static let shared = GroupMenuHost()
    private(set) var request: GroupMenuRequest?

    func show(_ request: GroupMenuRequest) {
        self.request?.onClose()
        self.request = request
    }

    func close() {
        let closing = request
        request = nil
        closing?.onClose()
    }
}

/// The layer HomeShell draws over everything while a menu is open: a clear catch that closes it on a tap anywhere else,
/// and the panel where `GroupOrdering.menuOrigin` places it (below the anchor, else above, inside the screen and clear of
/// the tab bar).
struct GroupMenuLayer: View {
    let host: GroupMenuHost
    @State private var height: CGFloat = 0

    var body: some View {
        GeometryReader { proxy in
            if let request = host.request {
                let frame = proxy.frame(in: .global)
                let origin = GroupOrdering.menuOrigin(
                    anchorTop: request.anchor.minY, anchorBottom: request.anchor.maxY, anchorRight: request.anchor.maxX,
                    width: request.width, height: height, screenWidth: frame.maxX, top: frame.minY,
                    bottom: frame.maxY - ShellBar.reserved - GroupMenu.gap, gap: GroupMenu.gap, margin: GroupMenu.margin)
                ZStack(alignment: .topLeading) {
                    Color.black.opacity(0.001)
                        .ignoresSafeArea()
                        .onTapGesture { host.close() }
                        .accessibilityHidden(true)
                    GroupMenuPanel(width: request.width, rows: request.rows) { host.close() }
                        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
                        .opacity(height > 0 ? 1 : 0)
                        .offset(x: origin.x - frame.minX, y: origin.y - frame.minY)
                }
            }
        }
        .onChange(of: host.request == nil) { _, closed in if closed { height = 0 } }
    }
}

/// The menu's surface (both menus, the mock-up's): the raised surface in the theme's panel shape (Norse's notch), a
/// hairline edge, 6 in; rows 12 by 10, the one in use on the accent's soft fill in its own panel shape, in the accent.
struct GroupMenuPanel: View {
    let width: CGFloat
    let rows: [GroupMenuRow]
    let close: () -> Void

    var body: some View {
        let theme = AppearanceState.shared.theme
        let shape = ThemeArt.panelShape(theme, radius: GroupMenu.radius, continuous: true)
        VStack(spacing: 0) {
            ForEach(rows) { row in
                Button {
                    close()
                    row.act()
                } label: {
                    GroupMenuTitleHint {
                        Text(verbatim: row.title)
                            .font(TypeRole.body())
                            .foregroundStyle(row.on ? Tokens.accent : Tokens.text)
                        if let hint = row.hint {
                            Text(verbatim: hint)
                                .font(TypeRole.body(TypeScale.footnote))
                                .foregroundStyle(row.on ? Tokens.accent : Tokens.textDim)
                        }
                    }
                    .padding(.horizontal, GroupMenu.rowPadH)
                    .padding(.vertical, GroupMenu.rowPadV)
                    .frame(maxWidth: .infinity, minHeight: GroupMenu.rowMin, alignment: .leading)
                    .background(row.on ? Tokens.accentSoft : Color.clear,
                                in: ThemeArt.panelShape(theme, radius: GroupMenu.rowRadius, continuous: true))
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(row.on ? .isSelected : [])
            }
        }
        .padding(GroupMenu.pad)
        .frame(width: width)
        .background(Tokens.surfaceRaised, in: shape)
        .overlay(shape.stroke(Tokens.hairline, lineWidth: 1))
        .shadow(color: Color.black.opacity(0.35), radius: 22, x: 0, y: 10)
        .accessibilityAddTraits(.isModal)
        .accessibilityAction(.escape) { close() }
    }
}

/// A menu row's words: the title at the start and the hint at the end when both fit the row with the gap between, else
/// the hint under the title (never cut). The decision is `GroupMenu.beside`, the width table's too.
struct GroupMenuTitleHint: Layout {
    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        guard subviews.count == 2 else {
            let one = subviews.first?.sizeThatFits(ProposedViewSize(width: proposal.width, height: nil)) ?? .zero
            return CGSize(width: proposal.width ?? one.width, height: one.height)
        }
        let title = subviews[0].sizeThatFits(.unspecified), hint = subviews[1].sizeThatFits(.unspecified)
        let room = proposal.width ?? (title.width + GroupMenu.hintGap + hint.width)
        if GroupMenu.beside(title: title.width, hint: hint.width, room: room) {
            return CGSize(width: room, height: max(title.height, hint.height))
        }
        let wrapped = ProposedViewSize(width: room, height: nil)
        return CGSize(width: room, height: subviews[0].sizeThatFits(wrapped).height + GroupMenu.hintUnder
                      + subviews[1].sizeThatFits(wrapped).height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        guard subviews.count == 2 else {
            subviews.first?.place(at: CGPoint(x: bounds.minX, y: bounds.midY), anchor: .leading,
                                  proposal: ProposedViewSize(width: bounds.width, height: nil))
            return
        }
        let title = subviews[0].sizeThatFits(.unspecified), hint = subviews[1].sizeThatFits(.unspecified)
        if GroupMenu.beside(title: title.width, hint: hint.width, room: bounds.width) {
            subviews[0].place(at: CGPoint(x: bounds.minX, y: bounds.midY), anchor: .leading, proposal: .unspecified)
            subviews[1].place(at: CGPoint(x: bounds.maxX, y: bounds.midY), anchor: .trailing, proposal: .unspecified)
        } else {
            let wrapped = ProposedViewSize(width: bounds.width, height: nil)
            let top = subviews[0].sizeThatFits(wrapped).height
            subviews[0].place(at: CGPoint(x: bounds.minX, y: bounds.minY), anchor: .topLeading, proposal: wrapped)
            subviews[1].place(at: CGPoint(x: bounds.minX, y: bounds.minY + top + GroupMenu.hintUnder), anchor: .topLeading,
                              proposal: wrapped)
        }
    }
}

/// D-265 fix wave: a card's tap and its press and hold, hand-rolled (no system drag and drop): `began` once the press
/// has been held `GroupLift.holdSeconds`, `moved` with the finger's travel down from there, `ended` on the release (or a
/// cancel); a press let go sooner is the card's tap. Measured in the fix wave's look on iOS 27: a SwiftUI drag sequenced
/// after a long press keeps the list from scrolling (attached with `.gesture` or `.simultaneousGesture`), and a long
/// press beside a Button never begins (the Button takes the touch). So from iOS 18 the hold is UIKit's long-press
/// recogniser, which leaves scrolling alone until it begins, and the tap is a tap gesture, not a Button; before 18 (no
/// 17 runtime to look on here) SwiftUI's long press sequenced before a drag, exclusive of the tap.
struct GroupHold: ViewModifier {
    let tap: () -> Void
    let began: () -> Void
    let moved: (CGFloat) -> Void
    let ended: () -> Void
    @State private var started = false
    @GestureState private var pressing = false

    func body(content: Content) -> some View {
        if #available(iOS 18, *) {
            content
                .onTapGesture { tap() }
                .gesture(GroupHoldRecognizer(began: began, moved: moved, ended: ended))
        } else {
            content
                .gesture(
                    LongPressGesture(minimumDuration: GroupLift.holdSeconds)
                        .sequenced(before: DragGesture(minimumDistance: 0, coordinateSpace: .global))
                        .updating($pressing) { value, state, _ in if case .second(true, _) = value { state = true } }
                        .onChanged { value in
                            guard case .second(true, let drag) = value else { return }
                            if !started { started = true; began() }
                            if let drag { moved(drag.translation.height) }
                        }
                        .onEnded { _ in
                            started = false
                            ended()
                        }
                        .exclusively(before: TapGesture().onEnded { tap() })
                )
                // A hold the system cancelled still ends.
                .onChange(of: pressing) { _, now in
                    if !now, started { started = false; ended() }
                }
        }
    }
}

/// The press and hold from iOS 18: UIKit's long press (held `GroupLift.holdSeconds`, then it follows the finger until
/// the release), reported in the window's space.
@available(iOS 18, *)
struct GroupHoldRecognizer: UIGestureRecognizerRepresentable {
    let began: () -> Void
    let moved: (CGFloat) -> Void
    let ended: () -> Void

    final class Coordinator {
        var startY: CGFloat = 0
    }

    func makeCoordinator(converter: CoordinateSpaceConverter) -> Coordinator { Coordinator() }

    func makeUIGestureRecognizer(context: Context) -> UILongPressGestureRecognizer {
        let recognizer = UILongPressGestureRecognizer()
        recognizer.minimumPressDuration = GroupLift.holdSeconds
        return recognizer
    }

    func handleUIGestureRecognizerAction(_ recognizer: UILongPressGestureRecognizer, context: Context) {
        let y = context.converter.location(in: .global).y
        switch recognizer.state {
        case .began:
            context.coordinator.startY = y
            began()
        case .changed:
            moved(y - context.coordinator.startY)
        case .ended, .cancelled, .failed:
            ended()
        default:
            break
        }
    }
}

extension View {
    /// D-265 fix wave: a card's words as VoiceOver's one button that opens the group (the tap itself is `GroupHold`'s).
    func groupCardOpens(_ open: @escaping () -> Void) -> some View {
        accessibilityElement(children: .combine)
            .accessibilityAddTraits(.isButton)
            .accessibilityHint(Text(verbatim: GroupsCopy.openHint))
            .accessibilityAction { open() }
    }

    /// D-265: a card's actions for VoiceOver (the actions rotor), the same list the press-and-hold menu shows.
    func groupCardActions(_ actions: [GroupAction], act: @escaping (GroupAction) -> Void) -> some View {
        accessibilityActions {
            ForEach(actions, id: \.self) { action in
                Button { act(action) } label: { Text(verbatim: action.word) }
            }
        }
    }
}
