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
     *  thread. [overview] is the same `ffiOverview` Home draws. */
    fun read(store: LedgerStore, named: List<NamedGroupWire>, overview: OverviewOut?): List<GroupOrderIn> =
        inputs(named, createdMs(store.projectGroups().groups), lastActivity(store.allRecords()), overview)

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
            net < 0 -> GroupAmount.YouOwe(-net, code!!)
            else -> GroupAmount.Settled
        }
    }

    /** What the press-and-hold menu and TalkBack offer on a card: a pinned card Unpin only (pinned cards keep their pin
     *  order); an unpinned one Pin (while core would take it), then the moves that would move it. */
    fun actions(id: String, layout: GroupOrderOut, pins: String): List<GroupAction> {
        if (id in layout.pinned) return listOf(GroupAction.UNPIN)
        val visible = visible(layout)
        val at = visible.indexOf(id)
        if (at < 0) return emptyList()
        return buildList {
            if (ffiPinGroup(pins, id) != pins) add(GroupAction.PIN)
            if (at > 0) add(GroupAction.MOVE_UP)
            if (at < visible.size - 1) add(GroupAction.MOVE_DOWN)
            if (at > 0) add(GroupAction.MOVE_TOP)
        }
    }

    /** The writes an act makes: a pin or an unpin writes `groups.pins`; a move writes `groups.order` (core's move over
     *  the visible list) and, when the sort was not Custom, `groups.sort = custom` (a move is what switches it). An act
     *  that changes nothing writes nothing. [sort] is the stored word. */
    fun writes(action: GroupAction, id: String, layout: GroupOrderOut, pins: String, sort: String): List<Write> = when (action) {
        GroupAction.PIN -> ffiPinGroup(pins, id).let { if (it == pins) emptyList() else listOf(Write(SettingsSync.GROUPS_PINS, it)) }
        GroupAction.UNPIN -> ffiUnpinGroup(pins, id).let { if (it == pins) emptyList() else listOf(Write(SettingsSync.GROUPS_PINS, it)) }
        GroupAction.MOVE_UP -> move(id, GroupMove.Up, layout, sort)
        GroupAction.MOVE_DOWN -> move(id, GroupMove.Down, layout, sort)
        GroupAction.MOVE_TOP -> move(id, GroupMove.Top, layout, sort)
    }

    /** A drop: [id] lands at [index] of the visible list (its index in the result). */
    fun drop(id: String, index: Int, layout: GroupOrderOut, sort: String): List<Write> =
        move(id, GroupMove.To(maxOf(index, 0).toUInt()), layout, sort)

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
     *  the slot ends where card [to] ended; going up, the slot starts where card [to] started. */
    fun slotTop(tops: List<Float>, heights: List<Float>, from: Int, to: Int, gap: Float): Float = when {
        to > from -> tops[to] + heights[to] - heights[from]
        to < from -> tops[to]
        else -> tops[from]
    }

    /** How far card [j] moves aside while card [from] is held over [to]: one place ([step], the lifted card's height and
     *  the gap) up or down for the cards it passed, none for the rest. */
    fun shift(j: Int, from: Int, to: Int, step: Float): Float = when {
        j == from -> 0f
        from < to && j in (from + 1)..to -> -step
        to < from && j in to until from -> step
        else -> 0f
    }
}
