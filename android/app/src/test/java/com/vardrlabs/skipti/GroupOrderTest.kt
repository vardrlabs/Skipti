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
        // D-265 fix wave: a pinned card's moves WITHIN Pinned (pinned C, E; visible D, B, A).
        assertEquals(listOf(GroupAction.UNPIN, GroupAction.MOVE_DOWN), GroupOrdering.actions(c, twoPinned, c + e))
        assertEquals(listOf(GroupAction.UNPIN, GroupAction.MOVE_UP, GroupAction.MOVE_TOP), GroupOrdering.actions(e, twoPinned, c + e))
    }

    private val e = id('e')
    private val f = id('f')

    /** Pinned C, E; visible D, B, A. */
    private val twoPinned = GroupOrderOut(listOf(c, e), listOf(GroupSectionOut(GroupSectionKind.All, listOf(d, b, a))))

    /** D-265 fix wave: a pinned card's move writes `groups.pins` only (core's move over the pinned cards shown; the sort is
     *  untouched in every sort), and a stored pin this phone does not show (F, a group still arriving) is kept after them;
     *  a move that moves nothing writes nothing; a pinned card is still never dropped. By hand. */
    @Test
    fun a_pinned_cards_moves_write_the_pins() {
        fun w(v: String) = GroupOrdering.Write(SettingsSync.GROUPS_PINS, v)
        assertEquals(listOf(w(e + c + f)), GroupOrdering.writes(GroupAction.MOVE_UP, e, twoPinned, c + e + f, "newest"))
        assertEquals(listOf(w(e + c + f)), GroupOrdering.writes(GroupAction.MOVE_TOP, e, twoPinned, c + f + e, "amount"))
        assertEquals(listOf(w(e + c)), GroupOrdering.writes(GroupAction.MOVE_DOWN, c, twoPinned, c + e, "custom"))
        assertEquals("first already", emptyList<GroupOrdering.Write>(), GroupOrdering.writes(GroupAction.MOVE_UP, c, twoPinned, c + e, "custom"))
        assertEquals("last already", emptyList<GroupOrdering.Write>(), GroupOrdering.writes(GroupAction.MOVE_DOWN, e, twoPinned, c + e, "custom"))
        assertEquals("no drag in Pinned", emptyList<GroupOrdering.Write>(), GroupOrdering.drop(e, 0, twoPinned, "custom"))
        for (write in GroupOrdering.writes(GroupAction.MOVE_UP, e, twoPinned, c + e + f, "newest")) {
            assertTrue(write.toString(), SettingsSync.accepts(write.key, write.value))
        }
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

    /** D-265 fix wave: the drag's and the menu's geometry, worked by hand, one line each: the function, the fixture (four
     *  cards 100 tall: `even` 14 apart, centres 50, 164, 278, 392; `headed` with a 34 header and its 14 between cards 1
     *  and 2), its arguments, the result. iOS's GroupOrderTests holds the same table (`geometryGoldens`), read below. */
    private val geometryGoldens = """
        even: tops 0 114 228 342; heights 100 100 100 100
        headed: tops 0 114 262 376; heights 100 100 100 100
        dropIndex even 1 164 = 1
        dropIndex even 1 277 = 1
        dropIndex even 1 279 = 2
        dropIndex even 1 278 = 1
        dropIndex even 1 900 = 3
        dropIndex even 1 49 = 0
        dropIndex even 1 -500 = 0
        dropIndex headed 0 330 = 2
        shift even 1 3 = 0 0 -114 -114
        shift even 3 1 = 0 114 114 0
        shift even 2 2 = 0 0 0 0
        shift headed 0 3 = 0 -114 -148 -114
        shift headed 3 0 = 114 148 114 0
        shift headed 1 2 = 0 0 -148 0
        slotTop even 1 3 = 342
        slotTop even 3 0 = 0
        slotTop even 1 1 = 114
        slotTop headed 0 3 = 376
        slotTop headed 3 1 = 114
        menu 100 144 359 296 300 402 0 760 8 16 = 63 152
        menu 500 640 386 220 200 402 50 760 8 16 = 166 292
        menu 100 700 386 220 250 402 50 760 8 16 = 166 510
        menu 0 44 200 296 100 402 0 760 8 16 = 16 52
        beside 100 100 216 = 1
        beside 100 100 215 = 0
    """.trimIndent()

    /** Runs a goldens table through this shell's functions; the number of lines checked. */
    private fun runGoldens(table: String): Int {
        fun nums(text: String) = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.map { it.toFloat() }
        val fixtures = HashMap<String, Pair<List<Float>, List<Float>>>()
        var checked = 0
        for (raw in table.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (":" in line) {
                val (name, rest) = line.split(":")
                val (tops, heights) = rest.split(";")
                fixtures[name.trim()] = nums(tops.trim().removePrefix("tops")) to nums(heights.trim().removePrefix("heights"))
                continue
            }
            val (call, want) = line.split("=")
            val words = call.trim().split(" ")
            val got: List<Float> = when (words[0]) {
                "menu" -> {
                    val v = nums(words.drop(1).joinToString(" "))
                    GroupOrdering.menuOrigin(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8], v[9]).toList()
                }
                // A menu row's hint beside its title: the title, the 16 gap and the hint within the room (1), else not (0).
                "beside" -> {
                    val v = nums(words.drop(1).joinToString(" "))
                    listOf(if (GroupMenu.beside(v[0], v[1], v[2])) 1f else 0f)
                }
                else -> {
                    val (tops, heights) = fixtures.getValue(words[1])
                    val from = words[2].toInt()
                    when (words[0]) {
                        "dropIndex" -> listOf(GroupOrdering.dropIndex(tops.indices.map { tops[it] + heights[it] / 2 }, from, words[3].toFloat()).toFloat())
                        "shift" -> tops.indices.map { GroupOrdering.shift(it, from, words[3].toInt(), tops, heights) }
                        "slotTop" -> listOf(GroupOrdering.slotTop(tops, heights, from, words[3].toInt()))
                        else -> error("unknown golden: $line")
                    }
                }
            }
            val expected = nums(want)
            assertEquals(line, expected.size, got.size)
            for (i in expected.indices) assertEquals(line, expected[i], got[i], 0.001f)
            checked++
        }
        return checked
    }

    /** Where a lifted card lands (its centre past another's), how the others move aside (one place, the step counting a
     *  section header between them, so a card never lands on a currency header), the slot it opens, and where a menu
     *  opens (below its anchor, else above, else as low as it fits; inside the screen's margin). */
    @Test
    fun the_drag_geometry() {
        assertEquals("every line checked", 25, runGoldens(geometryGoldens))
        // GroupLift reads its centres from the tops and heights it was lifted with.
        val tops = listOf(0f, 114f, 228f, 342f)
        val heights = listOf(100f, 100f, 100f, 100f)
        val lift = GroupLift.of(b, 1, tops.zip(heights)).copy(dy = 120f, moved = true)
        assertEquals(listOf(50f, 164f, 278f, 392f), lift.centres)
        assertEquals("164 + 120 = 284 is past 278", 2, lift.target)
    }

    /** Wave 2: a hold survives only the list it was lifted from (the same cards, the lifted one in its place); a read or
     *  a sync arrival that changes the list mid-hold cancels it (no drop, no menu). The same cases as iOS's
     *  testAHoldEndsWhenTheListChangesUnderIt. */
    @Test
    fun a_hold_ends_when_the_list_changes_under_it() {
        assertTrue(GroupOrdering.holdSurvives(b, 1, 3, listOf(a, b, c)))
        assertFalse("moved", GroupOrdering.holdSurvives(b, 1, 3, listOf(b, a, c)))
        assertFalse("one left", GroupOrdering.holdSurvives(b, 1, 3, listOf(a, b)))
        assertFalse("one came", GroupOrdering.holdSurvives(b, 1, 3, listOf(a, b, c, d)))
        assertFalse("out of range", GroupOrdering.holdSurvives(b, 3, 3, listOf(a, b, c)))
        assertFalse("no index", GroupOrdering.holdSurvives(b, -1, 3, listOf(a, b, c)))
        val tab = main("GroupsTab.kt")
        assertTrue("LaunchedEffect(visible) {\n        val l = lift\n        if (l != null && !GroupOrdering.holdSurvives(l.id, l.from, l.tops.size, visible)) {\n            lift = null\n            holding = null" in tab)
        assertTrue("a gesture restarted by the change is no release", "if (visibleNow != visible) return@detectDragGesturesAfterLongPress" in tab)
    }

    /** Wave 2: the menu's frame is the anchor's (window coordinates from the screen's top): the status bar's bottom to the
     *  tab bar's top in the edge-to-edge root view, less the gap; never the popup's visible display frame. The pixel_5
     *  look: root 2340, status 63, bar 330, gap 22 gives 63 to 1988 (the display frame gave about 1717 and put a menu
     *  above a card with room below). The window holds the shadow's reach around the panel, placed from the panel. */
    @Test
    fun a_menu_is_placed_in_the_anchors_frame() {
        assertEquals(63f to 1988f, GroupOrdering.menuBounds(2340f, 63f, 330f, 22f))
        val tab = main("GroupsTab.kt")
        val provider = tab.substringAfter("override fun calculatePosition(").substringBefore("\n    Popup(")
        assertTrue("val (upper, lower) = GroupOrdering.menuBounds(root.height.toFloat(), top.toFloat(), bar, GroupMenu.GAP * px)" in provider)
        assertFalse("never the display frame", "windowSize.height" in provider || "windowSize.width" in provider)
        assertTrue("popupContentSize.width - 2 * reach, popupContentSize.height - 2 * reach, root.width.toFloat()," in provider)
        assertTrue("return IntOffset((x - reach).roundToInt(), (y - reach).roundToInt())" in provider)
        assertTrue("SkiptiWindowLocals { Box(Modifier.padding(GroupMenu.SHADOW_REACH.dp)) { GroupMenuPanel(width, rows, dark, onClose) } }" in tab)
        assertTrue(".shadow(GroupMenu.SHADOW.dp, shape)" in tab)
        assertTrue("its room unclipped", "properties = PopupProperties(focusable = true, clippingEnabled = false)" in tab)
        assertTrue("the shadow fits its room", GroupMenu.SHADOW * 2 <= GroupMenu.SHADOW_REACH * 2)
    }

    /** Wave 2: a card lifts after 0.5 s on both phones (iOS's `GroupLift.holdSeconds`), not the platform's timeout: the
     *  list's gestures read a view configuration with that timeout. */
    @Test
    fun a_card_lifts_after_half_a_second() {
        assertEquals(500L, GroupMenu.HOLD_MILLIS)
        val ios = java.io.File("../../ios/Skipti/App/GroupOrder.swift").readText()
        val seconds = Regex("""static let holdSeconds = ([0-9.]+)""").find(ios)!!.groupValues[1].toDouble()
        assertEquals("iOS's hold", GroupMenu.HOLD_MILLIS, (seconds * 1000).toLong())
        val tab = main("GroupsTab.kt")
        assertTrue("override val longPressTimeoutMillis: Long get() = GroupMenu.HOLD_MILLIS" in tab)
        assertTrue("if (groups.isNotEmpty()) CompositionLocalProvider(LocalViewConfiguration provides holdConfig) {" in tab)
    }

    /** The twins: iOS's GroupOrderTests holds the same goldens table line for line, and its `GroupMenu` the same menu
     *  values as this shell's (the project's parity style: this test reads the Swift files). */
    @Test
    fun the_geometry_and_the_menu_are_ios_own() {
        val tests = java.io.File("../../ios/SkiptiTests/GroupOrderTests.swift").readText()
        val swift = tests.substringAfter("static let geometryGoldens = \"\"\"\n").substringBefore("\"\"\"")
        assertEquals(geometryGoldens.lines().map { it.trim() }, swift.trimEnd().lines().map { it.trim() })
        val order = java.io.File("../../ios/Skipti/App/GroupOrder.swift").readText()
        for ((name, value) in listOf(
            "sortWidth" to GroupMenu.SORT_WIDTH, "holdWidth" to GroupMenu.HOLD_WIDTH, "radius" to GroupMenu.RADIUS,
            "pad" to GroupMenu.PAD, "rowRadius" to GroupMenu.ROW_RADIUS, "rowPadH" to GroupMenu.ROW_PAD_H,
            "rowPadV" to GroupMenu.ROW_PAD_V, "hintGap" to GroupMenu.HINT_GAP, "rowMin" to GroupMenu.ROW_MIN,
            "gap" to GroupMenu.GAP, "margin" to GroupMenu.MARGIN, "hintUnder" to GroupMenu.HINT_UNDER,
        )) {
            assertTrue("iOS's GroupMenu.$name is $value", "    static let $name: CGFloat = $value\n" in order)
        }
        assertTrue("iOS's hold", "static let holdSeconds = 0.5" in order)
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
        // D-265 fix wave (Minor 9): Long.MIN_VALUE has no magnitude in a Long; it reads as the largest (iOS's guard).
        assertEquals(GroupAmount.YouOwe(Long.MAX_VALUE, "EUR"), GroupOrdering.amount(listOf(CurrencyAmountOut("EUR", Long.MIN_VALUE)), "EUR", false))
        assertEquals(GroupAmount.YouOwe(Long.MAX_VALUE, "EUR"), GroupOrdering.amount(listOf(CurrencyAmountOut("EUR", Long.MIN_VALUE + 1)), "EUR", false))
    }

    /** D-265 fix wave (Minor 4): a failed read of the order's inputs never blanks Home or fails the Groups tab: every
     *  group is still core's input (no created time, no activity, its nets), so the stored order and pins still apply;
     *  either read failing falls back, and a read that works is the inputs as before. */
    @Test
    fun a_failed_order_read_falls_back_to_the_vaults_order() {
        val (store, ids, _) = ledger()
        val named = store.namedGroups()
        val overview = HomeOverview.overviewOf(store, named)
        val boom: () -> Nothing = { throw IllegalStateException("injected") }
        for (inputs in listOf(
            GroupOrdering.readOr(named, overview, boom, { store.allRecords() }),
            GroupOrdering.readOr(named, overview, { store.projectGroups().groups }, boom),
        )) {
            assertEquals(named.map { it.group.id }, inputs.map { it.id })
            assertTrue(inputs.all { it.createdMs == 0L && it.lastActivityMs == null })
            assertEquals("the nets still travel", listOf(CurrencyAmountOut("EUR", -10_000)), inputs.single { it.id == ids.getValue("B") }.nets)
            // The stored settings still apply: pinned C, and B moved first.
            val out = GroupOrdering.layout(inputs, ids.getValue("B"), ids.getValue("C"), "custom", "USD")
            assertEquals(listOf(ids.getValue("C")), out.pinned)
            assertEquals(ids.getValue("B"), GroupOrdering.visible(out).last())
            assertEquals(3, GroupOrdering.visible(out).size)
        }
        assertEquals("a read that works", GroupOrdering.read(store, named, overview), GroupOrdering.readOr(named, overview, { store.projectGroups().groups }, { store.allRecords() }))
        assertTrue(GroupOrdering.read(store, named, overview).any { it.createdMs != 0L })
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
        // D-265 fix wave: the menu's rows are the actions, in our own Group menu (no Material dropdown), placed by the
        // one pure decision; the sort menu is the same surface; the move aside steps by the lifted tops and heights.
        assertTrue("the menu's rows", "actions.map { a -> GroupMenuRow(a.word) { perform(a, id) } }" in tab)
        assertFalse("no Material dropdown", "DropdownMenu" in tab)
        assertEquals("one popup, placed by core-free geometry", 1, tab.split("Popup(popupPositionProvider = provider").size - 1)
        assertTrue("val (x, y) = GroupOrdering.menuOrigin(" in tab)
        assertEquals("the Sort menu and the hold menu", 2, tab.split("GroupMenuPopup(\n").size - 1)
        assertTrue("GroupOrdering.shift(index, l.from, l.target, l.tops, l.heights)" in tab)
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
