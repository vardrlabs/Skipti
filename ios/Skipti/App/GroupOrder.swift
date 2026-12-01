import SwiftUI
import UniformTypeIdentifiers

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
    /// same `ffiOverview` Home draws.
    static func read(_ store: LedgerStore, named: [NamedGroupWire], overview: OverviewOut?) throws -> [GroupOrderIn] {
        inputs(named, created: createdMs(try LedgerStore.Sync.projectGroups(store).groups),
               activity: lastActivity(try store.allRecords()), overview: overview)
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

    /// What the press-and-hold menu and VoiceOver offer on a card: a pinned card Unpin only (pinned cards keep their pin
    /// order); an unpinned one Pin (while core would take it), then the moves that would move it.
    static func actions(_ id: String, layout: GroupOrderOut, pins: String) -> [GroupAction] {
        if layout.pinned.contains(id) { return [.unpin] }
        let visible = visible(layout)
        guard let at = visible.firstIndex(of: id) else { return [] }
        var out: [GroupAction] = []
        if ffiPinGroup(pins: pins, groupId: id) != pins { out.append(.pin) }
        if at > 0 { out.append(.moveUp) }
        if at < visible.count - 1 { out.append(.moveDown) }
        if at > 0 { out.append(.moveTop) }
        return out
    }

    /// The writes an act makes: a pin or an unpin writes `groups.pins`; a move writes `groups.order` (core's move over the
    /// visible list) and, when the sort was not Custom, `groups.sort = custom` (a move is what switches it). An act that
    /// changes nothing writes nothing. `sort` is the stored word.
    static func writes(_ action: GroupAction, id: String, layout: GroupOrderOut, pins: String, sort: String) -> [Write] {
        switch action {
        case .pin:
            let next = ffiPinGroup(pins: pins, groupId: id)
            return next == pins ? [] : [Write(key: GroupOrderPrefs.pinsKey, value: next)]
        case .unpin:
            let next = ffiUnpinGroup(pins: pins, groupId: id)
            return next == pins ? [] : [Write(key: GroupOrderPrefs.pinsKey, value: next)]
        case .moveUp: return move(id, to: .up, layout: layout, sort: sort)
        case .moveDown: return move(id, to: .down, layout: layout, sort: sort)
        case .moveTop: return move(id, to: .top, layout: layout, sort: sort)
        }
    }

    /// A drop: `id` lands at `index` of the visible list (its index in the result).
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

    // MARK: - The drag (pure)

    /// Where the drop gap opens while the card from `from` is held over the card at `over` (both indexes in the visible
    /// list): going down it opens after that card (the lifted card takes its place and it moves up), going up before it;
    /// over itself, nowhere. The drop lands the card at `over` (core's `To { index }`).
    enum GapSide: Equatable { case none, above, below }

    static func gap(from: Int?, over: Int) -> GapSide {
        guard let from, from != over else { return .none }
        return over > from ? .below : .above
    }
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
/// surface, and its menu of the five sorts (title left, hint right, the one in use on the accent's soft fill).
struct GroupSortButton: View {
    let sort: GroupSort
    let onPick: (GroupSort) -> Void
    @State private var open = false

    var body: some View {
        let shape = ThemeArt.pillShape(AppearanceState.shared.theme)
        Button { open = true } label: {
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
        .accessibilityLabel(Text(verbatim: GroupOrderCopy.sort))
        .accessibilityValue(Text(verbatim: sort.button))
        .popover(isPresented: $open, arrowEdge: .top) {
            VStack(spacing: 0) {
                ForEach(GroupSort.allCases, id: \.self) { option in
                    let on = option == sort
                    Button {
                        open = false
                        onPick(option)
                    } label: {
                        HStack(spacing: 16) {
                            Text(verbatim: option.title)
                                .font(TypeRole.body())
                                .lineLimit(1)
                                .fixedSize()
                                .foregroundStyle(on ? Tokens.accent : Tokens.text)
                            Spacer(minLength: 0)
                            Text(verbatim: option.hint)
                                .font(TypeRole.body(TypeScale.footnote))
                                .foregroundStyle(on ? Tokens.accent : Tokens.textDim)
                        }
                        .padding(.horizontal, 12)
                        .padding(.vertical, 10)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .background(on ? Tokens.accentSoft : Color.clear,
                                    in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(on ? .isSelected : [])
                }
            }
            .padding(6)
            .frame(width: 320)
            .presentationCompactAdaptation(.popover)
            .presentationBackground(Tokens.surfaceRaised)
        }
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

/// The card as it rides under the finger: its tile and name, the grip, on the raised surface with the accent edge,
/// tipped and lifted as the mock-up draws it.
struct GroupLiftedCard: View {
    let named: NamedGroupWire
    let width: CGFloat

    var body: some View {
        let shape = ThemeArt.cardShape(AppearanceState.shared.theme)
        HStack(spacing: 12) {
            GroupTile(group: named.group)
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: named.group.name).font(TypeRole.name(17)).foregroundStyle(Tokens.text)
                Text(verbatim: GroupsCopy.detail(people: named.members.count, currency: named.group.settlementCurrency))
                    .font(TypeRole.body(TypeScale.detail)).foregroundStyle(Tokens.textDim)
            }
            Spacer(minLength: 8)
            GroupGripGlyph()
        }
        .padding(16)
        .frame(width: max(width, 200), alignment: .leading)
        .background(Tokens.surfaceRaised, in: shape)
        .overlay(shape.stroke(Tokens.accent, lineWidth: 1))
        .scaleEffect(1.03)
        .rotationEffect(.degrees(-0.6))
        .padding(12)
    }
}

/// A card's drop: a move (never a copy, so no plus badge rides on the lifted card), the gap shown while a drag is over
/// it, and the dragged id handed to `drop` once loaded.
struct GroupDropTarget: DropDelegate {
    let targeted: (Bool) -> Void
    let drop: @MainActor (String) -> Void

    func validateDrop(info: DropInfo) -> Bool { info.hasItemsConforming(to: GroupDragPayload.types) }
    func dropEntered(info: DropInfo) { targeted(true) }
    func dropExited(info: DropInfo) { targeted(false) }
    func dropUpdated(info: DropInfo) -> DropProposal? { DropProposal(operation: .move) }

    func performDrop(info: DropInfo) -> Bool {
        targeted(false)
        GroupDragPayload.load(info.itemProviders(for: GroupDragPayload.types), drop)
        return true
    }
}

/// The drag's payload: the group's id as plain text, read back on the drop.
enum GroupDragPayload {
    static let types: [UTType] = [.utf8PlainText, .plainText]

    static func provider(_ id: String) -> NSItemProvider { NSItemProvider(object: id as NSString) }

    /// The id a drop carries, once loaded; nil for anything that is not one group id.
    static func load(_ providers: [NSItemProvider], _ done: @escaping @MainActor (String) -> Void) {
        guard let provider = providers.first, provider.canLoadObject(ofClass: NSString.self) else { return }
        _ = provider.loadObject(ofClass: NSString.self) { object, _ in
            guard let text = object as? NSString else { return }
            let id = text as String
            guard id.count == 32 else { return }
            Task { @MainActor in done(id) }
        }
    }
}

extension View {
    /// D-265: a card's actions for VoiceOver (the actions rotor), the same list the press-and-hold menu shows.
    func groupCardActions(_ actions: [GroupAction], act: @escaping (GroupAction) -> Void) -> some View {
        accessibilityActions {
            ForEach(actions, id: \.self) { action in
                Button { act(action) } label: { Text(verbatim: action.word) }
            }
        }
    }
}
