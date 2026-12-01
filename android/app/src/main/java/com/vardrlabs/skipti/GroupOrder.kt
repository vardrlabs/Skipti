package com.vardrlabs.skipti

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import uniffi.skipti_core.CurrencyAmountOut
import uniffi.skipti_core.GroupMove
import uniffi.skipti_core.GroupOrderIn
import uniffi.skipti_core.GroupOrderOut
import uniffi.skipti_core.GroupSectionKind
import uniffi.skipti_core.NamedGroupWire
import uniffi.skipti_core.OverviewOut
import uniffi.skipti_core.ProjectedGroupOut
import uniffi.skipti_core.RecordWire
import uniffi.skipti_core.ffiMoveGroup
import uniffi.skipti_core.ffiOrderGroups
import uniffi.skipti_core.ffiPinGroup
import uniffi.skipti_core.ffiUnpinGroup

/*
 * D-265 (decisions 333, 334, 349; ADR-0043 amended): the Groups tab's order, pins and sort, synced with the account.
 * Core decides everything that is a decision: the order (`ffiOrderGroups`), and pin, unpin and move (`ffiPinGroup`,
 * `ffiUnpinGroup`, `ffiMoveGroup`). This file gathers core's inputs from the vault, names the words, and turns a person's
 * act into the setting writes, which go through SettingsSync.set (the one write funnel). iOS's twin is GroupOrder.swift.
 */

/** The five sorts: the stored word (the wire's, core's), the Sort button's word, and the menu row's two lines. */
enum class GroupSort(val stored: String, val button: String, val title: String, val hint: String) {
    CUSTOM("custom", "Custom", "Custom", "your order"),
    NEWEST("newest", "Newest", "Newest first", "date created"),
    OLDEST("oldest", "Oldest", "Oldest first", "date created"),
    AMOUNT("amount", "Amount", "Amount outstanding", "per currency"),
    ACTIVITY("activity", "Activity", "Recent activity", "last expense"),
    ;

    companion object {
        /** What the button shows for a stored word: an unknown or missing word reads as Custom, as core reads it. */
        fun parse(stored: String?): GroupSort = entries.firstOrNull { it.stored == stored } ?: CUSTOM
    }
}

/** The press-and-hold menu's rows and the TalkBack actions on a card, in this order. */
enum class GroupAction(val word: String) {
    PIN("Pin"),
    UNPIN("Unpin"),
    MOVE_UP("Move up"),
    MOVE_DOWN("Move down"),
    MOVE_TOP("Move to top"),
}

/** The list's words, one place; iOS's twin is `GroupOrderCopy`. */
object GroupOrderCopy {
    const val PINNED = "Pinned"
    const val ALL = "All groups"
    const val SETTLED = "Settled"
    const val OWED = "you're owed"
    const val YOU_OWE = "you owe"
    const val SETTLED_CAPTION = "settled"
    /** TalkBack's name for the Sort button; its state is the sort's button word. */
    const val SORT = "Sort"

    /** A section's label: All groups, the currency's code, or Settled. */
    fun label(kind: GroupSectionKind): String = when (kind) {
        is GroupSectionKind.All -> ALL
        is GroupSectionKind.Currency -> kind.code
        is GroupSectionKind.Settled -> SETTLED
    }
}

/** What a card shows at its end in the amount sort: the amount in its filed currency and the caption. */
sealed interface GroupAmount {
    data class Owed(val minor: Long, val code: String) : GroupAmount
    data class YouOwe(val minor: Long, val code: String) : GroupAmount
    object Settled : GroupAmount
    /** D-259: core marked the group's amounts too large to add up. */
    object TooLarge : GroupAmount
}

/** Where this phone keeps the three settings (the funnel writes them, SettingsSync's table names them), and their live
 *  state: every reader recomposes when a tap or an arrival changes one. Unset reads as empty, which core reads as the
 *  default (Custom, no order, no pins). */
object GroupOrderPrefs {
    internal const val PREFS = "skipti-groups"
    internal const val ORDER = "order"
    internal const val PINS = "pins"
    internal const val SORT = "sort"

    var order by mutableStateOf("")
        private set
    var pins by mutableStateOf("")
        private set
    var sort by mutableStateOf("")
        private set

    fun read(prefs: SharedPreferences): Triple<String, String, String> =
        Triple(prefs.getString(ORDER, null).orEmpty(), prefs.getString(PINS, null).orEmpty(), prefs.getString(SORT, null).orEmpty())

    fun load(context: Context) {
        val (o, p, s) = read(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE))
        order = o
        pins = p
        sort = s
    }

    /** A person's act: each write through SettingsSync.set (stored here, shown at once, and with an account the setting
     *  record), then what waits goes up at once, as a settings page's close sends it: the act is finished. */
    fun write(context: Context, writes: List<GroupOrdering.Write>) {
        if (writes.isEmpty()) return
        for (w in writes) SettingsSync.set(context, w.key, w.value)
        SettingsSync.pageClosed(context)
    }
}

/** The pure half: core's inputs from the vault's reads, and what each act writes. */
object GroupOrdering {
    /** One setting write. */
    data class Write(val key: String, val value: String)

    /** The records that are a group's activity: an expense (1), a payment (2), an expense's edit or deletion (5) and a
     *  balance moved off a removed person (6). Never a group operation (3) or a person's own record. */
    val ACTIVITY_TYPES: Set<UByte> = setOf<UByte>(1u, 2u, LedgerStore.REVISION_TYPE, LedgerStore.REDISTRIBUTION_TYPE)

    /** When each group was made: its create record's time, from core's `created` (`millis:counter:device`). */
    fun createdMs(groups: List<ProjectedGroupOut>): Map<String, Long> =
        groups.mapNotNull { g -> LedgerMeta.sinceMs(g.created)?.let { g.group.id to it } }.toMap()

    /** Recent activity, one pass over the vault's records: each group's newest expense, payment, edit or moved
     *  balance on this phone, by the record's clock (yours too: the mock-up's "the time of the group's newest expense,
     *  payment or move on this phone"). A group with none is absent. */
    fun lastActivity(records: List<RecordWire>): Map<String, Long> {
        val out = HashMap<String, Long>()
        for (r in records) {
            val g = r.groupId ?: continue
            if (r.recordType !in ACTIVITY_TYPES) continue
            val at = r.hlcMillis.toLong()
            if (at > (out[g] ?: Long.MIN_VALUE)) out[g] = at
        }
        return out
    }

    /** Core's input, one per group in [named]: a group whose created time cannot be read sorts as the oldest (0). */
    fun inputs(named: List<NamedGroupWire>, created: Map<String, Long>, activity: Map<String, Long>, overview: OverviewOut?): List<GroupOrderIn> {
        val nets = overview?.groups?.associate { it.groupId to it.nets }.orEmpty()
        return named.map { n ->
            val id = n.group.id
            GroupOrderIn(id, n.group.name, n.group.settlementCurrency, created[id] ?: 0L, activity[id], nets[id].orEmpty())
        }
    }

    /** The vault's reads for [inputs]: the projection's created times and one pass over the records. Off the main
     *  thread. [overview] is the same `ffiOverview` Home draws. Never throws (D-265 fix wave, Minor 4): see [readOr]. */
    fun read(store: LedgerStore, named: List<NamedGroupWire>, overview: OverviewOut?): List<GroupOrderIn> =
        readOr(named, overview, { store.projectGroups().groups }, { store.allRecords() })

    /** [inputs] from the two reads; a read that fails never blanks Home or fails the Groups tab: every group is still
     *  core's input, with no created time (0) and no activity, so the stored order and pins still apply and the rest
     *  keep the vault's order. iOS's twin is `GroupOrdering.readOr`. */
    fun readOr(
        named: List<NamedGroupWire>,
        overview: OverviewOut?,
        created: () -> List<ProjectedGroupOut>,
        records: () -> List<RecordWire>,
    ): List<GroupOrderIn> =
        runCatching { inputs(named, createdMs(created()), lastActivity(records()), overview) }
            .getOrElse { inputs(named, emptyMap(), emptyMap(), overview) }

    /** Core's order for the stored settings. */
    fun layout(inputs: List<GroupOrderIn>, order: String, pins: String, sort: String, currency: String): GroupOrderOut =
        ffiOrderGroups(inputs, order, pins, sort, currency)

    /** The unpinned groups as the list shows them, every section in turn: what a move works on. */
    fun visible(layout: GroupOrderOut): List<String> = layout.sections.flatMap { it.ids }

    /** Every group, pinned first then the sections: Home's grid. */
    fun flat(layout: GroupOrderOut): List<String> = layout.pinned + visible(layout)

    /** [named] in [layout]'s order; a group core did not place (none should be) keeps its place after them. */
    fun ordered(named: List<NamedGroupWire>, layout: GroupOrderOut?): List<NamedGroupWire> {
        if (layout == null) return named
        val byId = named.associateBy { it.group.id }
        val placed = flat(layout).mapNotNull { byId[it] }
        val ids = placed.map { it.group.id }.toSet()
        return placed + named.filter { it.group.id !in ids }
    }

    /** The currency each group's card shows its amount in, the amount sort's filing as core makes it (no pins, so a
     *  pinned group is filed too); null for a group filed under Settled. */
    fun filing(inputs: List<GroupOrderIn>, currency: String): Map<String, String?> {
        val out = ffiOrderGroups(inputs, "", "", GroupSort.AMOUNT.stored, currency)
        return out.sections.flatMap { s -> s.ids.map { it to (s.kind as? GroupSectionKind.Currency)?.code } }.toMap()
    }

    /** A card's amount: the viewer's net in its filed currency (signed: above zero is owed to you), else settled. */
    fun amount(nets: List<CurrencyAmountOut>, code: String?, tooLarge: Boolean): GroupAmount {
        if (tooLarge) return GroupAmount.TooLarge
        val net = nets.firstOrNull { it.currencyCode == code }?.amountMinor ?: 0L
        return when {
            net > 0 -> GroupAmount.Owed(net, code!!)
            // The magnitude; Long.MIN_VALUE has none in a Long, so it reads as the largest (iOS's guard).
            net < 0 -> GroupAmount.YouOwe(if (net == Long.MIN_VALUE) Long.MAX_VALUE else -net, code!!)
            else -> GroupAmount.Settled
        }
    }

    /** What the press-and-hold menu and TalkBack offer on a card: a pinned card Unpin, then the moves WITHIN Pinned
     *  (D-265 fix wave: the approved mock-up's menu); an unpinned one Pin (while core would take it), then the moves that
     *  would move it among the unpinned. Only what does something. */
    fun actions(id: String, layout: GroupOrderOut, pins: String): List<GroupAction> {
        val pinned = id in layout.pinned
        val list = if (pinned) layout.pinned else visible(layout)
        val at = list.indexOf(id)
        if (at < 0) return emptyList()
        return buildList {
            if (pinned) add(GroupAction.UNPIN) else if (ffiPinGroup(pins, id) != pins) add(GroupAction.PIN)
            if (at > 0) add(GroupAction.MOVE_UP)
            if (at < list.size - 1) add(GroupAction.MOVE_DOWN)
            if (at > 0) add(GroupAction.MOVE_TOP)
        }
    }

    /** The writes an act makes: a pin or an unpin writes `groups.pins`; a move of an unpinned card writes `groups.order`
     *  (core's move over the visible list) and, when the sort was not Custom, `groups.sort = custom` (a move is what
     *  switches it); a move of a pinned card writes `groups.pins` (core's move over the pinned cards shown; the sort is
     *  untouched). An act that changes nothing writes nothing. [sort] is the stored word. */
    fun writes(action: GroupAction, id: String, layout: GroupOrderOut, pins: String, sort: String): List<Write> = when (action) {
        GroupAction.PIN -> ffiPinGroup(pins, id).let { if (it == pins) emptyList() else listOf(Write(SettingsSync.GROUPS_PINS, it)) }
        GroupAction.UNPIN -> ffiUnpinGroup(pins, id).let { if (it == pins) emptyList() else listOf(Write(SettingsSync.GROUPS_PINS, it)) }
        GroupAction.MOVE_UP -> if (id in layout.pinned) movePinned(id, GroupMove.Up, layout, pins) else move(id, GroupMove.Up, layout, sort)
        GroupAction.MOVE_DOWN -> if (id in layout.pinned) movePinned(id, GroupMove.Down, layout, pins) else move(id, GroupMove.Down, layout, sort)
        GroupAction.MOVE_TOP -> if (id in layout.pinned) movePinned(id, GroupMove.Top, layout, pins) else move(id, GroupMove.Top, layout, sort)
    }

    /** A drop: [id] lands at [index] of the visible list (its index in the result). Pinned cards are never dragged. */
    fun drop(id: String, index: Int, layout: GroupOrderOut, sort: String): List<Write> =
        move(id, GroupMove.To(maxOf(index, 0).toUInt()), layout, sort)

    /** A pinned card's move: core's move over the pinned cards as shown, then any stored pin this phone does not show
     *  (a group still arriving) kept after them, so a move here never drops another phone's pin. */
    private fun movePinned(id: String, to: GroupMove, layout: GroupOrderOut, pins: String): List<Write> {
        val shown = layout.pinned
        val moved = ffiMoveGroup(shown, id, to)
        if (moved == shown.joinToString("")) return emptyList()
        val kept = pins.chunked(32).filter { it !in shown }.joinToString("")
        return listOf(Write(SettingsSync.GROUPS_PINS, moved + kept))
    }

    private fun move(id: String, to: GroupMove, layout: GroupOrderOut, sort: String): List<Write> {
        val visible = visible(layout)
        if (id !in visible) return emptyList()
        val order = ffiMoveGroup(visible, id, to)
        if (order == visible.joinToString("")) return emptyList()
        return buildList {
            add(Write(SettingsSync.GROUPS_ORDER, order))
            if (sort != GroupSort.CUSTOM.stored) add(Write(SettingsSync.GROUPS_SORT, GroupSort.CUSTOM.stored))
        }
    }

    // ---- The drag (the geometry, pure) ----

    /** Where a lifted card would land: its index in the result, the number of the OTHER cards whose centre lies above
     *  the lifted card's centre. [centres] are the cards' centres when it was lifted, in list order. */
    fun dropIndex(centres: List<Float>, from: Int, centre: Float): Int =
        centres.withIndex().count { (j, c) -> j != from && c < centre }

    /** Where the lifted card's place opens while it is held over [to]: the top of the slot it would take, in the list's
     *  coordinates ([tops] and [heights] as they were when it was lifted, px). Going down, the cards it passed move up and
     *  the slot ends where card [to] ended; going up, the slot starts where card [to] started. Exact with section headers
     *  between the cards too (the gaps between the cards it passed are kept). */
    fun slotTop(tops: List<Float>, heights: List<Float>, from: Int, to: Int): Float = when {
        to > from -> tops[to] + heights[to] - heights[from]
        to < from -> tops[to]
        else -> tops[from]
    }

    /** How far card [j] moves aside while card [from] is held over [to]: one place up or down for the cards it passed,
     *  none for the rest. One place is the lifted card's height plus the gap the moving card crosses, read from [tops]
     *  and [heights] (D-265 fix wave: a section header between two cards is in that gap, so in the amount sort a card
     *  lands in the next card's place and never on a currency header). */
    fun shift(j: Int, from: Int, to: Int, tops: List<Float>, heights: List<Float>): Float = when {
        j == from -> 0f
        from < to && j in (from + 1)..to -> -(heights[from] + tops[j] - tops[j - 1] - heights[j - 1])
        to < from && j in to until from -> heights[from] + tops[j + 1] - tops[j] - heights[j]
        else -> 0f
    }

    /** Wave 2: whether a lifted card's hold still holds for the list now shown: the same cards in the same places (the
     *  lift's tops and heights, and its index, are of the list it was lifted from). A read or a sync arrival that changes
     *  the list mid-hold cancels the hold, so a card never lands where the person did not see it. iOS's twin is the same
     *  function in GroupOrder.swift. */
    fun holdSurvives(id: String, from: Int, count: Int, visible: List<String>): Boolean =
        visible.size == count && from >= 0 && from < visible.size && visible[from] == id

    /** Wave 2: the top and bottom a menu is placed between, in the anchor's frame (window coordinates from the screen's
     *  top; the app runs edge to edge): the status bar's bottom, and the tab bar's top in the root view less the gap.
     *  Never the popup's visible display frame, which starts below the status bar and ends above the navigation bar
     *  (measured: it put a menu above a card that had room below it). */
    fun menuBounds(rootHeight: Float, statusTop: Float, barInset: Float, gap: Float): Pair<Float, Float> =
        statusTop to rootHeight - barInset - gap

    /** Where a menu opens for an anchor (the Sort button, or a held card), in window coordinates: its trailing edge on
     *  the anchor's, kept [margin] inside the screen; below the anchor by [gap] when it fits above [bottom], else above
     *  it when that fits below [top], else as low as it fits. iOS's twin is the same function in GroupOrder.swift. */
    fun menuOrigin(
        anchorTop: Float, anchorBottom: Float, anchorRight: Float, width: Float, height: Float,
        screenWidth: Float, top: Float, bottom: Float, gap: Float, margin: Float,
    ): Pair<Float, Float> {
        val x = minOf(maxOf(anchorRight - width, margin), screenWidth - margin - width)
        val below = anchorBottom + gap
        val above = anchorTop - gap - height
        val y = when {
            below + height <= bottom -> below
            above >= top -> above
            else -> maxOf(top, bottom - height)
        }
        return x to y
    }
}

/** D-265 fix wave: the two menus' one surface (the mock-up's: radius 16, a hairline edge, 6 padding, rows 12 by 10 with
 *  radius 10, a title and its hint 16 apart) and where they open (8 from the anchor, 16 inside the screen). The Sort menu
 *  and the press-and-hold menu are each a fixed width, measured in DoneMomentsTest's width table. iOS's twin is
 *  `GroupMenu` in GroupOrder.swift (GroupOrderTest reads it). */
object GroupMenu {
    const val SORT_WIDTH = 304
    const val HOLD_WIDTH = 220
    const val RADIUS = 16
    const val PAD = 6
    const val ROW_RADIUS = 10
    const val ROW_PAD_H = 12
    const val ROW_PAD_V = 10
    const val HINT_GAP = 16
    const val ROW_MIN = 44
    const val GAP = 8
    const val MARGIN = 16
    /** The Sort button's distance from the account glyph's circle: iOS 27's bar, measured (the fix wave's look). */
    const val BAR_GAP = 12
    /** Wave 2: how long a press is held before a card lifts, iOS's 0.5 s (`GroupLift.holdSeconds`), not the platform's
     *  long-press timeout. */
    const val HOLD_MILLIS = 500L
    /** Wave 2: the menu window's room around its panel for the shadow (a shadow past a popup window's edge is cut into a
     *  hard band), and the shadow's elevation inside it. */
    const val SHADOW_REACH = 24
    const val SHADOW = 12
    /** The space between a title and its hint when the hint drops under it. */
    const val HINT_UNDER = 2

    /** A menu row's one decision: its hint sits beside its title when the two and the gap fit the row's room, else
     *  under it. The width tables hold every Sort row to "beside" at the default text size. Widths in dp. */
    fun beside(title: Float, hint: Float, room: Float): Boolean = title + HINT_GAP + hint <= room

    /** The same decision on px widths, for the layout ([density] px per dp). */
    fun beside(title: Float, hint: Float, room: Float, density: Float): Boolean = beside(title / density, hint / density, room / density)

    /** The room a row's words have in a menu [width] dp wide: the panel's padding and the row's, each side. */
    fun room(width: Int): Int = width - 2 * PAD - 2 * ROW_PAD_H

}
