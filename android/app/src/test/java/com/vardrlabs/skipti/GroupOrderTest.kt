package com.vardrlabs.skipti

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.skipti_core.CurrencyAmountOut
import uniffi.skipti_core.GroupOrderOut
import uniffi.skipti_core.GroupSectionKind
import uniffi.skipti_core.GroupSectionOut
import uniffi.skipti_core.RecordWire
import uniffi.skipti_core.SkiptiKeystore
import uniffi.skipti_core.SkiptiVault

/**
 * D-265 (decisions 333, 334, 349): the Groups tab's order, pins and sort on Android. The words, the inputs this shell
 * hands core (created, last activity, nets) through a real vault, the order core returns for stored settings, what each
 * act writes, the drag's geometry, the amount on a card, and the source guards (core orders, the shell never does; the
 * menu, TalkBack and the drag all act through the same pure decisions). Goldens are worked by hand from the brief's rules
 * (`.drafts/052/u2/plan.md`), never read back from the implementation. iOS's twin is GroupOrderTests.swift.
 */
class GroupOrderTest {
    private val dir = Files.createTempDirectory("group-order")

    private fun tempStore(): LedgerStore {
        val keystore = object : SkiptiKeystore {
            var key: ByteArray? = null
            override fun provision(key: ByteArray) { this.key = key }
            override fun load(): ByteArray? = key
            override fun destroy() { key = null }
        }
        val path = dir.resolve("vault-${System.nanoTime()}.db").toString()
        return LedgerStore(path) { SkiptiVault.open(path, keystore) }
    }

    private fun id(c: Char) = c.toString().repeat(32)

    // ---- The words ----

    /** The plan's exact words: the sort words (stored, button, menu row, hint), the actions, the section labels and the
     *  captions. */
    @Test
    fun the_words_are_the_plans() {
        assertEquals(listOf("custom", "newest", "oldest", "amount", "activity"), GroupSort.entries.map { it.stored })
        assertEquals(listOf("Custom", "Newest", "Oldest", "Amount", "Activity"), GroupSort.entries.map { it.button })
        assertEquals(
            listOf("Custom", "Newest first", "Oldest first", "Amount outstanding", "Recent activity"),
            GroupSort.entries.map { it.title },
        )
        assertEquals(listOf("your order", "date created", "date created", "per currency", "last expense"), GroupSort.entries.map { it.hint })
        assertEquals(listOf("Pin", "Unpin", "Move up", "Move down", "Move to top"), GroupAction.entries.map { it.word })
        assertEquals("Pinned", GroupOrderCopy.PINNED)
        assertEquals("All groups", GroupOrderCopy.label(GroupSectionKind.All))
        assertEquals("USD", GroupOrderCopy.label(GroupSectionKind.Currency("USD")))
        assertEquals("Settled", GroupOrderCopy.label(GroupSectionKind.Settled))
        assertEquals(listOf("you're owed", "you owe", "settled"), listOf(GroupOrderCopy.OWED, GroupOrderCopy.YOU_OWE, GroupOrderCopy.SETTLED_CAPTION))
        // Unset or unknown reads as Custom, as core reads it.
        assertEquals(GroupSort.CUSTOM, GroupSort.parse(""))
        assertEquals(GroupSort.CUSTOM, GroupSort.parse("alphabetical"))
        assertEquals(GroupSort.AMOUNT, GroupSort.parse("amount"))
        assertEquals(listOf("groups.order", "groups.pins", "groups.sort"), listOf(SettingsSync.GROUPS_ORDER, SettingsSync.GROUPS_PINS, SettingsSync.GROUPS_SORT))
    }

    // ---- Core's inputs, through a real vault ----

    private data class Ledger(val store: LedgerStore, val ids: Map<String, String>, val t0: Long)

    /** Four groups made a minute apart (A INR, B EUR, C INR, D INR), with: A you paid ₹1,000 for two (you are owed
     *  ₹500), B Ana paid €200 for two (you owe €100), C nothing, D you paid ₹3,000 for three (you are owed ₹2,000).
     *  Their expenses were written at t0 + 10 h (A), + 5 h (B) and + 1 h (D). */
    private fun ledger(): Ledger {
        val store = tempStore()
        val t0 = 1_780_000_000_000L
        store.setYourName("Sam", t0 - 1_000)
        val made = linkedMapOf<String, uniffi.skipti_core.NamedGroupWire>()
        for ((i, spec) in listOf(Triple("A", "INR", listOf("Ana")), Triple("B", "EUR", listOf("Ana")), Triple("C", "INR", listOf("Ana")), Triple("D", "INR", listOf("Ana", "Rui"))).withIndex()) {
            made[spec.first] = store.createGroup(spec.first, spec.second, spec.third, t0 + i * 60_000L)
        }
        fun pay(name: String, byYou: Boolean, minor: Long, at: Long) {
            val g = made.getValue(name)
            val ids = g.members.map { it.id }
            val payer = if (byYou) g.selfId else ids.first { it != g.selfId }
            val each = minor / ids.size
            store.appendExpense(
                ExpenseDTO(
                    payer = payer, paidMinor = minor, currencyCode = g.group.settlementCurrency, group = g.group.id,
                    shares = ids.map { ExpenseDTO.ShareDTO(it, each) }, note = "x", timestampMs = at, category = null, addedBy = payer,
                ),
                at,
            )
        }
        // Oldest first: the record clock never goes back, so a later write at an earlier time would read as later.
        pay("D", true, 300_000, t0 + 3_600_000)
        pay("B", false, 20_000, t0 + 18_000_000)
        pay("A", true, 100_000, t0 + 36_000_000)
        return Ledger(store, made.mapValues { it.value.group.id }, t0)
    }

    /** The inputs: created from core's projection (each create record's time), last activity from one pass over the
     *  records (A, B and D's expenses; C none), nets from the overview Home draws. */
    @Test
    fun the_inputs_come_from_the_vault() {
        val (store, ids, t0) = ledger()
        val named = store.namedGroups()
        val inputs = GroupOrdering.read(store, named, HomeOverview.overviewOf(store, named)).associateBy { it.id }
        for ((i, name) in listOf("A", "B", "C", "D").withIndex()) assertEquals(name, t0 + i * 60_000L, inputs.getValue(ids.getValue(name)).createdMs)
        assertEquals(t0 + 36_000_000, inputs.getValue(ids.getValue("A")).lastActivityMs)
        assertEquals(t0 + 18_000_000, inputs.getValue(ids.getValue("B")).lastActivityMs)
        assertEquals(null, inputs.getValue(ids.getValue("C")).lastActivityMs)
        assertEquals(t0 + 3_600_000, inputs.getValue(ids.getValue("D")).lastActivityMs)
        assertEquals(listOf(CurrencyAmountOut("INR", 50_000)), inputs.getValue(ids.getValue("A")).nets)
        assertEquals(listOf(CurrencyAmountOut("EUR", -10_000)), inputs.getValue(ids.getValue("B")).nets)
        assertEquals(emptyList<CurrencyAmountOut>(), inputs.getValue(ids.getValue("C")).nets)
        assertEquals(listOf(CurrencyAmountOut("INR", 200_000)), inputs.getValue(ids.getValue("D")).nets)
        assertEquals("the settlement currency travels", "EUR", inputs.getValue(ids.getValue("B")).settlementCurrency)
    }

    /** The screen's question to core, for stored settings, answered through the real core: each sort's visible ids,
     *  pins first and nowhere else, a custom order with a group missing from it (on top), and the amount sort's sections
     *  (EUR, INR by code; largest first; settled last). Worked by hand from the plan's rules. */
    @Test
    fun stored_settings_give_the_expected_list_through_core() {
        val (store, ids, _) = ledger()
        val named = store.namedGroups()
        val inputs = GroupOrdering.read(store, named, HomeOverview.overviewOf(store, named))
        fun names(list: List<String>) = list.map { v -> ids.entries.first { it.value == v }.key }
        fun shown(order: String, pins: String, sort: String, currency: String = "USD"): List<Pair<String, List<String>>> {
            val out = GroupOrdering.layout(inputs, order, pins, sort, currency)
            return listOf("Pinned" to names(out.pinned)) + out.sections.map { GroupOrderCopy.label(it.kind) to names(it.ids) }
        }
        val (a, b, c, d) = listOf("A", "B", "C", "D").map { ids.getValue(it) }
        assertEquals(listOf("Pinned" to emptyList(), "All groups" to listOf("D", "C", "B", "A")), shown("", "", ""))
        assertEquals(listOf("Pinned" to emptyList(), "All groups" to listOf("D", "C", "B", "A")), shown("", "", "newest"))
        assertEquals(listOf("Pinned" to emptyList(), "All groups" to listOf("A", "B", "C", "D")), shown("", "", "oldest"))
        assertEquals(listOf("Pinned" to emptyList(), "All groups" to listOf("A", "B", "D", "C")), shown("", "", "activity"))
        assertEquals(
            listOf("Pinned" to emptyList(), "EUR" to listOf("B"), "INR" to listOf("D", "A"), "Settled" to listOf("C")),
            shown("", "", "amount"),
        )
        assertEquals("the default currency's section first", listOf("Pinned" to emptyList(), "INR" to listOf("D", "A"), "EUR" to listOf("B"), "Settled" to listOf("C")), shown("", "", "amount", "INR"))
        assertEquals(
            "pinned C; D is missing from the order, so it comes first",
            listOf("Pinned" to listOf("C"), "All groups" to listOf("D", "B", "A")),
            shown(b + a, c, "custom"),
        )
        assertEquals(
            "pins keep their order in every sort",
            listOf("Pinned" to listOf("D", "A"), "EUR" to listOf("B"), "Settled" to listOf("C")),
            shown("", d + a, "amount"),
        )
        // Home's grid: pins, then the sections.
        val layout = GroupOrdering.layout(inputs, b + a, c, "custom", "USD")
        assertEquals(listOf("C", "D", "B", "A"), GroupOrdering.ordered(named, layout).map { it.group.name })
        assertEquals("no layout: the read order", named, GroupOrdering.ordered(named, null))
    }

    /** One pass: the newest record of an activity kind per group; a group op (3), a personal record and an older record
     *  never count. */
    @Test
    fun last_activity_is_the_newest_activity_record() {
        fun rec(group: String?, type: UByte, ms: Long) = RecordWire(
            version = 1u, recordType = type, groupId = group, epoch = 0u, hlcMillis = ms.toULong(), hlcCounter = 0u,
            hlcDeviceId = "e".repeat(32), authorDeviceId = "e".repeat(32), nonceSession = byteArrayOf(1, 2, 3, 4), flags = 0u, blob = byteArrayOf(),
        )
        val g = id('a')
        val h = id('b')
        val records = listOf(
            rec(g, 1u, 100), rec(g, 2u, 300), rec(g, 5u, 200), rec(g, 3u, 900), rec(null, 1u, 999),
            rec(h, 6u, 50), rec(h, 3u, 70),
        )
        assertEquals(mapOf(g to 300L, h to 50L), GroupOrdering.lastActivity(records))
        assertEquals(mapOf(g to 400L), GroupOrdering.lastActivity(listOf(rec(g, 5u, 400), rec(g, 1u, 10))))
        assertEquals(emptyMap<String, Long>(), GroupOrdering.lastActivity(listOf(rec(g, 3u, 1), rec(null, 2u, 5))))
    }

    // ---- The acts ----

    private val a = id('a')
    private val b = id('b')
    private val c = id('c')
    private val d = id('d')

    /** Pinned C; visible D, B, A (one All section). */
    private val shown = GroupOrderOut(listOf(c), listOf(GroupSectionOut(GroupSectionKind.All, listOf(d, b, a))))

    /** The menu and TalkBack offer only what does something: a pinned card Unpin alone; the first card no Move up or
     *  Move to top; the last no Move down; Pin only while core would take it (never past 64 pinned). */
    @Test
    fun the_actions_offered_are_the_ones_that_do_something() {
        assertEquals(listOf(GroupAction.UNPIN), GroupOrdering.actions(c, shown, c))
        assertEquals(listOf(GroupAction.PIN, GroupAction.MOVE_DOWN), GroupOrdering.actions(d, shown, c))
        assertEquals(listOf(GroupAction.PIN, GroupAction.MOVE_UP, GroupAction.MOVE_DOWN, GroupAction.MOVE_TOP), GroupOrdering.actions(b, shown, c))
        assertEquals(listOf(GroupAction.PIN, GroupAction.MOVE_UP, GroupAction.MOVE_TOP), GroupOrdering.actions(a, shown, c))
        val full = (0 until 64).joinToString("") { "%032x".format(it + 1000) }
        assertEquals("64 pinned: no Pin", listOf(GroupAction.MOVE_UP, GroupAction.MOVE_DOWN, GroupAction.MOVE_TOP), GroupOrdering.actions(b, shown, full))
        assertEquals("a group the list does not show: nothing", emptyList<GroupAction>(), GroupOrdering.actions(id('e'), shown, c))
        // One alone: no move at all.
        val one = GroupOrderOut(emptyList(), listOf(GroupSectionOut(GroupSectionKind.All, listOf(a))))
        assertEquals(listOf(GroupAction.PIN), GroupOrdering.actions(a, one, ""))
    }

    /** What each act writes, by hand: a move writes the visible order with the move applied and, unless the sort was
     *  Custom, `groups.sort = custom`; a pin appends; an unpin of the last pin writes the EMPTY list (a value); an act that
     *  changes nothing writes nothing. */
    @Test
    fun each_act_writes_these_settings() {
        fun w(k: String, v: String) = GroupOrdering.Write(k, v)
        val order = SettingsSync.GROUPS_ORDER
        val pins = SettingsSync.GROUPS_PINS
        val sort = SettingsSync.GROUPS_SORT
        assertEquals(listOf(w(order, b + d + a), w(sort, "custom")), GroupOrdering.writes(GroupAction.MOVE_UP, b, shown, c, "newest"))
        assertEquals(listOf(w(order, b + d + a)), GroupOrdering.writes(GroupAction.MOVE_UP, b, shown, c, "custom"))
        assertEquals("unset is custom too (core reads it so), and the sort is written", listOf(w(order, b + d + a), w(sort, "custom")), GroupOrdering.writes(GroupAction.MOVE_UP, b, shown, c, ""))
        assertEquals(listOf(w(order, d + a + b)), GroupOrdering.writes(GroupAction.MOVE_DOWN, b, shown, c, "custom"))
        assertEquals(listOf(w(order, a + d + b), w(sort, "custom")), GroupOrdering.writes(GroupAction.MOVE_TOP, a, shown, c, "amount"))
        assertEquals("nothing moves: nothing written", emptyList<GroupOrdering.Write>(), GroupOrdering.writes(GroupAction.MOVE_UP, d, shown, c, "newest"))
        assertEquals(listOf(w(pins, c + a)), GroupOrdering.writes(GroupAction.PIN, a, shown, c, "custom"))
        assertEquals(listOf(w(pins, "")), GroupOrdering.writes(GroupAction.UNPIN, c, shown, c, "custom"))
        assertEquals("already pinned: nothing", emptyList<GroupOrdering.Write>(), GroupOrdering.writes(GroupAction.PIN, c, shown, c, "custom"))
        // A drop lands at its index in the result.
        assertEquals(listOf(w(order, b + a + d), w(sort, "custom")), GroupOrdering.drop(d, 2, shown, "oldest"))
        assertEquals(listOf(w(order, a + d + b)), GroupOrdering.drop(a, 0, shown, "custom"))
        assertEquals("dropped where it was: nothing", emptyList<GroupOrdering.Write>(), GroupOrdering.drop(b, 1, shown, "newest"))
        assertEquals("a pinned card is never dragged", emptyList<GroupOrdering.Write>(), GroupOrdering.drop(c, 0, shown, "custom"))
        // Across the amount sort's sections: the visible list is every section in turn.
        val amount = GroupOrderOut(emptyList(), listOf(GroupSectionOut(GroupSectionKind.Currency("EUR"), listOf(b)), GroupSectionOut(GroupSectionKind.Currency("INR"), listOf(d, a)), GroupSectionOut(GroupSectionKind.Settled, listOf(c))))
        assertEquals(listOf(w(order, b + d + c + a), w(sort, "custom")), GroupOrdering.writes(GroupAction.MOVE_UP, c, amount, "", "amount"))
        // Every value written passes the setting rule (SettingsSync would record it).
        for (write in GroupOrdering.writes(GroupAction.UNPIN, c, shown, c, "custom") + GroupOrdering.drop(d, 2, shown, "oldest")) {
            assertTrue(write.toString(), SettingsSync.accepts(write.key, write.value))
        }
    }

    // ---- The drag ----

    /** Four cards 100 px tall, 14 apart (tops 0, 114, 228, 342; centres 50, 164, 278, 392): where card 1 lands and how
     *  the others move aside, by hand. */
    @Test
    fun the_drag_geometry() {
        val tops = listOf(0f, 114f, 228f, 342f)
        val heights = listOf(100f, 100f, 100f, 100f)
        val centres = listOf(50f, 164f, 278f, 392f)
        assertEquals(1, GroupOrdering.dropIndex(centres, 1, 164f))
        assertEquals(1, GroupOrdering.dropIndex(centres, 1, 277f))
        assertEquals(2, GroupOrdering.dropIndex(centres, 1, 279f))
        assertEquals("exactly on another card's centre: still before it", 1, GroupOrdering.dropIndex(centres, 1, 278f))
        assertEquals(3, GroupOrdering.dropIndex(centres, 1, 900f))
        assertEquals(0, GroupOrdering.dropIndex(centres, 1, 49f))
        assertEquals(0, GroupOrdering.dropIndex(centres, 1, -500f))
        // Down from 1 to 3: cards 2 and 3 move up one place (114), 0 stays.
        assertEquals(listOf(0f, 0f, -114f, -114f), (0..3).map { GroupOrdering.shift(it, 1, 3, 114f) })
        // Up from 3 to 1: cards 1 and 2 move down.
        assertEquals(listOf(0f, 114f, 114f, 0f), (0..3).map { GroupOrdering.shift(it, 3, 1, 114f) })
        assertEquals(listOf(0f, 0f, 0f, 0f), (0..3).map { GroupOrdering.shift(it, 2, 2, 114f) })
        // The opened slot: where card 3 ended less the lifted card's height going down; where card 0 began going up.
        assertEquals(342f, GroupOrdering.slotTop(tops, heights, 1, 3, 14f))
        assertEquals(0f, GroupOrdering.slotTop(tops, heights, 3, 0, 14f))
        assertEquals(114f, GroupOrdering.slotTop(tops, heights, 1, 1, 14f))
        // GroupLift reads its centres from the tops and heights it was lifted with.
        val lift = GroupLift.of(b, 1, tops.zip(heights)).copy(dy = 120f, moved = true)
        assertEquals(centres, lift.centres)
        assertEquals("164 + 120 = 284 is past 278", 2, lift.target)
    }

    // ---- The amount on a card ----

    /** Above zero is owed to you, below you owe (the amount shown as a magnitude), nothing in the filed currency is
     *  settled, and a group core marked too large says so. */
    @Test
    fun a_cards_amount() {
        val nets = listOf(CurrencyAmountOut("INR", 50_000), CurrencyAmountOut("EUR", -31_040))
        assertEquals(GroupAmount.Owed(50_000, "INR"), GroupOrdering.amount(nets, "INR", false))
        assertEquals(GroupAmount.YouOwe(31_040, "EUR"), GroupOrdering.amount(nets, "EUR", false))
        assertEquals(GroupAmount.Settled, GroupOrdering.amount(nets, null, false))
        assertEquals(GroupAmount.Settled, GroupOrdering.amount(nets, "USD", false))
        assertEquals(GroupAmount.TooLarge, GroupOrdering.amount(emptyList(), null, true))
    }

    /** The filing a pinned card's amount uses is core's amount sort with no pins: the settlement currency when its net
     *  there is not zero, else the largest net, else settled. */
    @Test
    fun the_filing_is_cores() {
        val (store, ids, _) = ledger()
        val named = store.namedGroups()
        val inputs = GroupOrdering.read(store, named, HomeOverview.overviewOf(store, named))
        val filed = GroupOrdering.filing(inputs, "USD")
        assertEquals(mapOf("A" to "INR", "B" to "EUR", "C" to null, "D" to "INR"), ids.mapValues { filed[it.value] })
    }

    // ---- Source guards ----

    private fun main(name: String) = AppSources.walk().first { it.name == name }.readText()

    /** One decision, one place: neither file sorts groups (core's `ffiOrderGroups` does), and the moves and pins are
     *  core's own functions. */
    @Test
    fun the_shell_never_orders_groups_itself() {
        val order = main("GroupOrder.kt")
        val tab = main("GroupsTab.kt")
        for ((name, text) in listOf("GroupOrder.kt" to order, "GroupsTab.kt" to tab)) {
            for (sorting in listOf("sortedBy", "sortedWith", "sortedDescending", ".sorted()", "sortBy", "sortWith", ".reversed()")) {
                assertFalse("$name: $sorting", sorting in text)
            }
        }
        assertTrue("ffiOrderGroups(inputs, order, pins, sort, currency)" in order)
        assertTrue("ffiMoveGroup(visible, id, to)" in order)
        assertTrue("ffiPinGroup(pins, id)" in order && "ffiUnpinGroup(pins, id)" in order)
        assertTrue("the tab asks core", "GroupOrdering.layout(inputs, order, pins, sortWord, currency)" in tab)
        // Home's grid draws the same order.
        val home = main("OverviewTab.kt")
        assertTrue("GroupOrdering.layout(orderInputs, GroupOrderPrefs.order, GroupOrderPrefs.pins, GroupOrderPrefs.sort, DefaultCurrency.current)" in home)
        assertTrue("LedgerGrid(ledgers.size) { i, modifier ->\n                        val named = ledgers[i]" in home)
    }

    /** The menu, TalkBack and the drag act through the same decisions: both card kinds carry the custom actions, the
     *  menu lists the same actions, a drop goes through core's move, and every write goes through SettingsSync.set. */
    @Test
    fun the_menu_talkback_and_drag_share_the_decisions() {
        val tab = main("GroupsTab.kt")
        assertTrue("val actions = remember(layout, pins, id) { GroupOrdering.actions(id, layout, pins) }" in tab)
        assertTrue("val spoken = actions.map { a -> CustomAccessibilityAction(a.word) { perform(a, id); true } }" in tab)
        assertEquals("both card kinds", 2, tab.split(".semantics { customActions = actions }").size - 1)
        assertTrue("the menu's rows", "for (a in actions) {" in tab)
        assertTrue("detectDragGesturesAfterLongPress(" in tab)
        assertTrue("act(GroupOrdering.drop(id, held.target, l2, s2))" in tab)
        assertTrue("fun act(writes: List<GroupOrdering.Write>) = GroupOrderPrefs.write(context, writes)" in tab)
        val order = main("GroupOrder.kt")
        assertTrue("for (w in writes) SettingsSync.set(context, w.key, w.value)" in order)
        assertFalse("no editor of its own", ".edit()" in order)
        // A tap's write and an arrival both show through SettingsSync.showOnPhone, which reloads the list's settings, so
        // an order from another phone re-orders the list without a relaunch.
        val sync = main("SettingsSync.kt")
        val show = sync.substringAfter("private fun showOnPhone(context: Context, keys: List<String>) {").substringBefore("\n    }\n")
        assertTrue("if (keys.any { it in GROUPS_KEYS }) GroupOrderPrefs.load(context)" in show)
        assertEquals(setOf("groups.order", "groups.pins", "groups.sort"), SettingsSync.GROUPS_KEYS)
        assertTrue("before the first frame", "GroupOrderPrefs.load(applicationContext)" in main("AppRoot.kt"))
    }
}
