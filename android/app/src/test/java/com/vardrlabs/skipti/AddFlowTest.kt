package com.vardrlabs.skipti

import com.vardrlabs.skipti.AddExpenseUi.SplitDraft
import java.nio.file.Files
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import uniffi.skipti_core.CoreException
import uniffi.skipti_core.SkiptiKeystore
import uniffi.skipti_core.SkiptiVault
import uniffi.skipti_core.WhenChoice
import uniffi.skipti_core.WhenException
import uniffi.skipti_core.ffiWhenTimestamp

/**
 * D-267 (decisions 357 to 360, 367, 377 to 379): the add flow's step model, its words and measures, and the screen's
 * guards, against the REAL core (the host dylib) where a rule is core's. iOS's twin (Task 3) mirrors each table.
 */
class AddFlowTest {

    private fun src(name: String) = java.io.File("src/main/java/com/vardrlabs/skipti/$name").readText()

    // ---- The pages ----

    /** A NEW expense needs a note, any one character that is not a space; an edit never forces one; no amount holds. */
    @Test
    fun the_note_is_required_for_a_new_expense_only() {
        assertEquals(NextResult.NUDGE, AddFlow.next(amountReady = true, note = "", editing = false))
        assertEquals("a space is not a word", NextResult.NUDGE, AddFlow.next(amountReady = true, note = "   ", editing = false))
        assertEquals("any one character passes", NextResult.GO, AddFlow.next(amountReady = true, note = "x", editing = false))
        assertEquals(NextResult.GO, AddFlow.next(amountReady = true, note = "Groceries at Trader Joe's", editing = false))
        assertEquals("Edit never forces a note", NextResult.GO, AddFlow.next(amountReady = true, note = "", editing = true))
        assertEquals("no amount: Next waits", NextResult.HELD, AddFlow.next(amountReady = false, note = "x", editing = false))
        assertEquals(NextResult.HELD, AddFlow.next(amountReady = false, note = "", editing = true))
        assertTrue(AddFlow.noteRequired(editing = false))
        assertFalse(AddFlow.noteRequired(editing = true))
        // The line under the field: what it is for, the nudge after an empty Next, nothing on an edit with no note.
        assertEquals(AddFlowCopy.NOTE_HELP_EMPTY, AddFlow.noteHelp("", nudged = false, editing = false))
        assertEquals(AddFlowCopy.NOTE_NUDGE, AddFlow.noteHelp("", nudged = true, editing = false))
        assertEquals(AddFlowCopy.NOTE_NUDGE, AddFlow.noteHelp("  ", nudged = true, editing = false))
        assertEquals("one character ends the nudge", AddFlowCopy.NOTE_HELP_FILLED, AddFlow.noteHelp("a", nudged = true, editing = false))
        assertNull(AddFlow.noteHelp("", nudged = false, editing = true))
        assertTrue(AddFlow.nudgeShows("", nudged = true))
        assertFalse(AddFlow.nudgeShows("a", nudged = true))
        assertFalse(AddFlow.nudgeShows("", nudged = false))
    }

    /** A new expense opens on page 1; an edit on its last page (page 3, or page 2 for Just me), filled in. */
    @Test
    fun edit_opens_on_the_last_page_and_a_new_expense_on_the_first() {
        assertEquals(AddStep.AMOUNT, AddFlow.opening(editing = false, justMe = false))
        assertEquals(AddStep.AMOUNT, AddFlow.opening(editing = false, justMe = true))
        assertEquals(AddStep.SPLIT, AddFlow.opening(editing = true, justMe = false))
        assertEquals("Just me's last page is page 2", AddStep.DETAILS, AddFlow.opening(editing = true, justMe = true))
        assertEquals(LeftAction.CANCEL, AddFlow.left(AddStep.AMOUNT, editing = false))
        assertEquals(LeftAction.BACK, AddFlow.left(AddStep.DETAILS, editing = false))
        assertEquals(LeftAction.BACK, AddFlow.left(AddStep.SPLIT, editing = false))
        assertEquals("an edit leaves unchanged from any page", LeftAction.CANCEL, AddFlow.left(AddStep.DETAILS, editing = true))
        assertFalse(AddFlow.finishes(editing = true))
        assertTrue(AddFlow.finishes(editing = false))
        assertEquals(AddFlowCopy.SAVE, AddFlow.addLabel(editing = true))
        assertEquals(AddFlowCopy.ADD, AddFlow.addLabel(editing = false))
    }

    /** Just me ends on page 2: two steps, no Split button, nothing after page 2. A group goes on to page 3. */
    @Test
    fun just_me_ends_on_page_two() {
        assertEquals(2, AddFlow.steps(justMe = true))
        assertEquals(3, AddFlow.steps(justMe = false))
        assertNull(AddFlow.forward(AddStep.DETAILS, justMe = true))
        assertEquals(AddStep.SPLIT, AddFlow.forward(AddStep.DETAILS, justMe = false))
        assertEquals(AddStep.DETAILS, AddFlow.forward(AddStep.AMOUNT, justMe = true))
        assertNull(AddFlow.forward(AddStep.SPLIT, justMe = false))
        assertFalse(AddFlow.showsSplitButton(justMe = true))
        assertTrue(AddFlow.showsSplitButton(justMe = false))
        assertEquals(AddStep.DETAILS, AddFlow.back(AddStep.SPLIT))
        assertEquals(AddStep.AMOUNT, AddFlow.back(AddStep.DETAILS))
        assertNull(AddFlow.back(AddStep.AMOUNT))
        assertEquals("2 of 2", AddFlow.stepLabel(AddStep.DETAILS, justMe = true))
        assertEquals("3 of 3", AddFlow.stepLabel(AddStep.SPLIT, justMe = false))
        assertEquals("1 of 3", AddFlow.stepLabel(AddStep.AMOUNT, justMe = false))
        assertEquals(AddFlowCopy.TITLE_DETAILS, AddFlow.title(AddStep.DETAILS, editing = false))
        assertEquals(AddFlowCopy.TITLE_SPLIT, AddFlow.title(AddStep.SPLIT, editing = true))
    }

    /** Add waits while Exact does not add up (core's refusal), and goes once it does; Equal never holds it. */
    @Test
    fun exact_holds_add_until_it_adds_up() {
        val me = "a".repeat(32)
        val sam = "b".repeat(32)
        fun live(draft: SplitDraft) = runCatching {
            AddExpenseUi.buildExpense("84.20", "USD", "Groceries", null, setOf(me, sam), AddExpenseUi.liveDraft(draft, setOf(me, sam)), me, "g")
        }.exceptionOrNull()
        val short = live(SplitDraft.Exact(mapOf(me to "40")))
        assertTrue("core refuses the short split", short is CoreException.ExactSumMismatch)
        assertTrue(AddFlow.addHeld(short))
        val over = live(SplitDraft.Exact(mapOf(me to "80", sam to "10")))
        assertTrue(AddFlow.addHeld(over))
        val even = live(SplitDraft.Exact(mapOf(me to "44.20", sam to "40")))
        assertNull("it adds up", even)
        assertFalse(AddFlow.addHeld(even))
        assertFalse("Equal computes", AddFlow.addHeld(live(SplitDraft.Equal)))
        assertTrue("a percentage short of 100", AddFlow.addHeld(live(SplitDraft.Percentage(mapOf(me to "50", sam to "20")))))
        // D-267 fix wave (decision 387 (10), iOS's twin): a blank Percent row is held, with core's own problem line.
        val blank = live(SplitDraft.Percentage(mapOf(me to "50")))
        assertTrue("a blank Percent row holds Add", AddFlow.addHeld(blank))
        assertEquals("The percentages add up to 50%. They need to make 100%.",
            AddFlow.result(null, null, true, "You", blank, { it.toString() }, "USD")?.label)
        assertFalse("it adds up", AddFlow.addHeld(live(SplitDraft.Percentage(mapOf(me to "50", sam to "50")))))
        assertEquals("a blank row reads as none", SplitDraft.Percentage(mapOf(me to "50", sam to "0")),
            AddExpenseUi.liveDraft(SplitDraft.Percentage(mapOf(me to "50", sam to " ")), setOf(me, sam)))
        // Save still wants a whole number in each row (blanks are never read as none there).
        assertTrue(runCatching {
            AddExpenseUi.buildExpense("84.20", "USD", "Groceries", null, setOf(me, sam), SplitDraft.Percentage(mapOf(me to "50")), me, "g")
        }.exceptionOrNull() is IllegalArgumentException)
        // The negative: a refusal that is not about the split adding up (an amount not read) never holds Add; Save says it.
        assertFalse(AddFlow.addHeld(AmountEntry.Refusal("Enter an amount like 12.50.")))
        assertFalse(AddFlow.addHeld(IllegalStateException("x")))
        // The result line says how far off, with core's amounts.
        val money = { minor: Long -> BalanceUi.moneyFormat(minor, "USD", uniffi.skipti_core.LocaleTag.EN_US) }
        val left = AddFlow.result(null, null, true, "You", short, money, "USD")!!
        assertEquals(AddFlowCopy.LEFT_TO_SHARE, left.label)
        assertEquals(money(4420), left.amount)
        assertEquals(AddResult.Tone.WARN, left.tone)
        val too = AddFlow.result(null, null, true, "You", over, money, "USD")!!
        assertEquals(AddFlowCopy.TOO_MUCH_BY, too.label)
        assertEquals(money(580), too.amount)
    }

    @Test
    fun the_result_line_says_what_the_expense_does_for_you() {
        val money = { minor: Long -> minor.toString() }
        assertEquals(AddResult(AddFlowCopy.GET_BACK, "63.15", AddResult.Tone.GET), AddFlow.result(6315, "63.15", true, "You", null, money, "USD"))
        assertEquals(AddResult("You owe Sam", "21.05", AddResult.Tone.OWE), AddFlow.result(-2105, "21.05", false, "Sam Rivera", null, money, "USD"))
        assertEquals(AddResult(AddFlowCopy.NOTHING_CHANGES, null, AddResult.Tone.PLAIN), AddFlow.result(0, "0.00", true, "You", null, money, "USD"))
        assertNull("nothing to say before core can compute", AddFlow.result(null, null, true, "You", null, money, "USD"))
    }

    // ---- When? ----

    /** Each pick is its core call: Today, Yesterday, a picked day's year, month and day. */
    @Test
    fun when_choices_map_to_the_right_core_call() {
        assertEquals(WhenChoice.Today, AddFlow.whenChoice(WhenPick.TODAY, null))
        assertEquals(WhenChoice.Yesterday, AddFlow.whenChoice(WhenPick.YESTERDAY, LocalDate.of(2026, 1, 1)))
        assertEquals(WhenChoice.Day(2026, 11.toUByte(), 25.toUByte()), AddFlow.whenChoice(WhenPick.DAY, LocalDate.of(2026, 11, 25)))
        try {
            AddFlow.whenChoice(WhenPick.DAY, null)
            fail("Pick a day needs a day")
        } catch (_: IllegalArgumentException) {
        }
        // In a fixed zone: Today is now, Yesterday a day earlier at the same time of day (goldens from java.time, not core).
        val utc = ZoneOffset.UTC
        val now = ZonedDateTime.of(2026, 12, 1, 20, 42, 5, 0, utc).toInstant().toEpochMilli()
        assertEquals(now, AddFlow.timestamp(WhenChoice.Today, now, utc))
        assertEquals(ZonedDateTime.of(2026, 11, 30, 20, 42, 5, 0, utc).toInstant().toEpochMilli(), AddFlow.timestamp(WhenChoice.Yesterday, now, utc))
        assertEquals(
            ZonedDateTime.of(2026, 11, 25, 20, 42, 5, 0, utc).toInstant().toEpochMilli(),
            AddFlow.timestamp(AddFlow.whenChoice(WhenPick.DAY, LocalDate.of(2026, 11, 25)), now, utc),
        )
        // A future day is never offered; core refuses one (the negative).
        assertFalse(AddFlow.dayOffered(LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 1)))
        assertTrue(AddFlow.dayOffered(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 1)))
        try {
            AddFlow.timestamp(AddFlow.whenChoice(WhenPick.DAY, LocalDate.of(2026, 12, 2)), now, utc)
            fail("a future day is refused")
        } catch (_: WhenException.FutureDay) {
        }
    }

    /** Decision 377: across a daylight saving change the second call (the zone's offset at the first answer) keeps the
     *  local day; one call with today's offset alone lands on the day before (golden: java.time's own zone rules). */
    @Test
    fun yesterday_keeps_its_day_across_a_daylight_saving_change() {
        val ny = ZoneId.of("America/New_York")
        // 2026-03-08 is the US spring-forward Sunday; 00:30 on the 9th is EDT (-4), 00:30 on the 8th EST (-5).
        val now = ZonedDateTime.of(2026, 3, 9, 0, 30, 0, 0, ny).toInstant().toEpochMilli()
        val want = ZonedDateTime.of(2026, 3, 8, 0, 30, 0, 0, ny).toInstant().toEpochMilli()
        assertEquals(want, AddFlow.timestamp(WhenChoice.Yesterday, now, ny))
        val once = ffiWhenTimestamp(WhenChoice.Yesterday, now.toULong(), -240, -240).toLong()
        assertNotEquals("one call alone is an hour off", want, once)
        assertEquals(LocalDate.of(2026, 3, 7), java.time.Instant.ofEpochMilli(once).atZone(ny).toLocalDate())
        // No change between the days: one offset, the same answer as the plain day.
        val summer = ZonedDateTime.of(2026, 7, 9, 9, 0, 0, 0, ny).toInstant().toEpochMilli()
        assertEquals(ZonedDateTime.of(2026, 7, 8, 9, 0, 0, 0, ny).toInstant().toEpochMilli(), AddFlow.timestamp(WhenChoice.Yesterday, summer, ny))
    }

    /** The day's words: the When? line, the card's chip, an edit's saved day (Today, Yesterday, or the day). */
    @Test
    fun a_day_is_said_in_the_locale() {
        val us = java.util.Locale.US
        assertEquals("Wed, Nov 25", AddFlow.dayLine(LocalDate.of(2026, 11, 25), us))
        assertEquals("Nov 25", AddFlow.dayChip(LocalDate.of(2026, 11, 25), us))
        assertEquals(AddFlowCopy.TODAY, AddFlow.whenChip(WhenPick.TODAY, null, us))
        assertEquals("Nov 25", AddFlow.whenChip(WhenPick.DAY, LocalDate.of(2026, 11, 25), us))
        val utc = ZoneOffset.UTC
        val now = ZonedDateTime.of(2026, 12, 1, 12, 0, 0, 0, utc).toInstant().toEpochMilli()
        assertEquals(AddFlowCopy.TODAY, AddFlow.savedDay(now - 3_600_000, now, utc, us))
        assertEquals(AddFlowCopy.YESTERDAY, AddFlow.savedDay(now - 86_400_000, now, utc, us))
        assertEquals("Wed, Nov 25", AddFlow.savedDay(ZonedDateTime.of(2026, 11, 25, 9, 0, 0, 0, utc).toInstant().toEpochMilli(), now, utc, us))
    }

    /** Pick a day's month: weeks from the locale's first day, every cell in a week of seven, the month's days in order. */
    @Test
    fun the_day_picker_lays_out_a_month() {
        val nov = YearMonth.of(2026, 11) // 1 November 2026 is a Sunday.
        val us = DayPicker.weeks(nov, java.util.Locale.US)
        assertEquals("Sunday first: no lead", LocalDate.of(2026, 11, 1), us[0][0])
        val uk = DayPicker.weeks(nov, java.util.Locale.UK)
        assertEquals("Monday first: six blanks lead", 6, uk[0].count { it == null })
        assertEquals(LocalDate.of(2026, 11, 1), uk[0][6])
        for (weeks in listOf(us, uk)) {
            assertTrue(weeks.all { it.size == 7 })
            assertEquals((1..30).map { nov.atDay(it) }, weeks.flatten().filterNotNull())
        }
        assertEquals(listOf("S", "M", "T", "W", "T", "F", "S"), DayPicker.weekdays(java.util.Locale.US))
        assertEquals("November 2026", DayPicker.title(nov, java.util.Locale.US))
    }

    // ---- Category ----

    /** The tiles: core's suggestion, then the recents, three at most; a pick from All categories leads; page 2 arrives
     *  with the suggestion chosen unless the person chose; a chosen tile tapped again clears it. */
    @Test
    fun the_category_tiles_and_their_choice() {
        assertEquals(listOf("s", "r1", "r2"), AddFlow.tiles("s", listOf("r1", "r2"), null))
        assertEquals("no suggestion: the recents", listOf("r1", "r2"), AddFlow.tiles(null, listOf("r1", "r2"), null))
        assertEquals("never twice", listOf("s", "r2"), AddFlow.tiles("s", listOf("s", "r2"), null))
        assertEquals("a pick leads", listOf("p", "s", "r1"), AddFlow.tiles("s", listOf("r1", "r2"), "p"))
        assertEquals("a pick already shown stays put", listOf("s", "r1", "r2"), AddFlow.tiles("s", listOf("r1", "r2"), "r1"))
        assertEquals(emptyList<String>(), AddFlow.tiles(null, emptyList(), null))
        // Three at most, whatever it is handed (the sabotage run found this unpinned: core gives two recents today).
        assertEquals(listOf("s", "r1", "r2"), AddFlow.tiles("s", listOf("r1", "r2", "r3"), null))
        assertEquals("arrives filled in", "s", AddFlow.arriving(null, picked = false, suggestion = "s"))
        assertEquals("a new note's suggestion replaces the old one", "s2", AddFlow.arriving("s1", picked = false, suggestion = "s2"))
        assertEquals("the person's choice stays", "mine", AddFlow.arriving("mine", picked = true, suggestion = "s"))
        assertEquals("x", AddFlow.tap("x", null))
        assertNull("tapped again: no category", AddFlow.tap("x", "x"))
        assertEquals("y", AddFlow.tap("y", "x"))
    }

    /** Core suggests from the note (decision 378) and the recents come from the ledger, the suggestion left out. */
    @Test
    fun the_suggestion_and_the_recents_are_cores() {
        val tree = CategoryLevels.tree
        val groceries = AddFlow.suggestion("Groceries at Trader Joe's", tree)
        assertEquals("Groceries", CategoryLevels.name(groceries, tree))
        assertNull("nothing to suggest from", AddFlow.suggestion("", tree))
        assertNull(AddFlow.suggestion("   ", tree))
        val fx = VaultFixture()
        val store = fx.store()
        val me = store.setYourName("Asha").id
        val leaves = tree.categories.filter { it.parent != null && !it.archived }
        val older = leaves.first { it.id != groceries }.id
        val newer = leaves.last { it.id != groceries && it.id != older }.id
        store.appendExpense(JustMeExpense.dto(me, 1_000, "USD", "a", older, nowMs = 1_000_000))
        store.appendExpense(JustMeExpense.dto(me, 1_000, "USD", "b", groceries, nowMs = 2_000_000))
        store.appendExpense(JustMeExpense.dto(me, 1_000, "USD", "c", newer, nowMs = 3_000_000))
        val pool = store.projectedExpenses().expenses
        assertEquals("newest first, the suggestion out", listOf(newer, older), AddFlow.recents(pool, tree, groceries))
        assertEquals(listOf(groceries, newer, older), AddFlow.tiles(groceries, AddFlow.recents(pool, tree, groceries), null))
    }

    // ---- The split ----

    /** Decision 359's control: Equal, Exact, Shares, then More holding Percent, Adjust, Items and Payer only. */
    @Test
    fun the_split_control_and_more() {
        assertEquals(listOf("Equal", "Exact", "Shares", "More"), SplitChip.entries.map { it.label })
        assertEquals(listOf("Percent", "Adjust", "Items", "Payer only"), AddFlow.moreKinds.map { it.first })
        assertEquals(SplitChip.EQUAL, AddFlow.chip(SplitDraft.Equal))
        assertEquals(SplitChip.EXACT, AddFlow.chip(SplitDraft.Exact()))
        assertEquals(SplitChip.SHARES, AddFlow.chip(SplitDraft.Shares()))
        for (more in listOf(SplitDraft.Percentage(), SplitDraft.Adjustment(), SplitDraft.Itemised(), SplitDraft.PayerOnly)) {
            assertEquals(SplitChip.MORE, AddFlow.chip(more))
            assertTrue(AddFlow.moreLabel(more) != null)
        }
        assertNull(AddFlow.moreLabel(SplitDraft.Exact()))
        assertNull("More opens its page", AddFlow.pick(SplitChip.MORE, SplitDraft.Equal))
        val typed = SplitDraft.Exact(mapOf("a" to "4"))
        assertEquals("the kind already chosen keeps its entries", typed, AddFlow.pick(SplitChip.EXACT, typed))
        assertEquals(SplitDraft.Exact(), AddFlow.pick(SplitChip.EXACT, SplitDraft.Shares(mapOf("a" to "2"))))
        assertEquals("Shares starts at one each", SplitDraft.Shares(mapOf("a" to "1", "b" to "1")), AddFlow.pick(SplitChip.SHARES, SplitDraft.Equal, setOf("a", "b")))
        assertEquals("and keeps its weights", SplitDraft.Shares(mapOf("a" to "2")), AddFlow.pick(SplitChip.SHARES, SplitDraft.Shares(mapOf("a" to "2")), setOf("a", "b")))
        assertEquals(SplitDraft.Equal, AddFlow.pick(SplitChip.EQUAL, typed))
        // D-267 fix wave (decision 387 (10), (11), iOS's twins): brought back into Shares, one share, never blank; a weight
        // kept; any other kind untouched. New people (a ledger change, a new group, a reload) start at one each.
        assertEquals(SplitDraft.Shares(mapOf("a" to "2", "c" to "1")), AddFlow.sharesBroughtBack("c", SplitDraft.Shares(mapOf("a" to "2"))))
        assertEquals(SplitDraft.Shares(mapOf("c" to "1")), AddFlow.sharesBroughtBack("c", SplitDraft.Shares(mapOf("c" to " "))))
        assertEquals(SplitDraft.Shares(mapOf("a" to "2")), AddFlow.sharesBroughtBack("a", SplitDraft.Shares(mapOf("a" to "2"))))
        assertEquals(SplitDraft.Exact(), AddFlow.sharesBroughtBack("c", SplitDraft.Exact()))
        assertEquals(SplitDraft.Shares(mapOf("x" to "1", "y" to "1")), AddFlow.freshKind(SplitDraft.Shares(mapOf("a" to "3")), setOf("x", "y")))
        assertEquals(SplitDraft.Exact(), AddFlow.freshKind(SplitDraft.Exact(mapOf("a" to "4")), setOf("x")))
        assertEquals(SplitDraft.Equal, AddFlow.freshKind(SplitDraft.Equal, setOf("x")))
        assertEquals(SplitDraft.Percentage(), AddFlow.freshKind(SplitDraft.Percentage(mapOf("a" to "50")), setOf("x")))
        // The screen wires each: a tap back in, a new payer, another ledger, and the reload path.
        val screen = src("AddExpenseScreen.kt")
        assertTrue("a tap back in", "if (it in participants) draft = AddFlow.sharesBroughtBack(it, draft)" in screen)
        assertTrue("a new payer", "participants = AddFlow.withPayer(it, participants)\n                                        draft = AddFlow.sharesBroughtBack(it, draft)" in screen)
        assertEquals("choose and the reload start afresh, one share each", 2, screen.split("draft = AddFlow.freshKind(draft, participants)").size - 1)
        assertFalse("no Shares without weights", "AddExpenseUi.allKinds.first { it::class == draft::class }" in screen)
        val pct = SplitDraft.Percentage(mapOf("a" to "50"))
        assertEquals(pct, AddFlow.pickMore("Percent", pct))
        assertEquals(SplitDraft.PayerOnly, AddFlow.pickMore("Payer only", pct))
    }

    /** Who's in: a tap leaves someone out or brings them back; whoever paid stays in, and so does the last one in. */
    @Test
    fun whos_in_keeps_the_payer_and_the_last_one() {
        val all = setOf("you", "sam", "luna")
        assertEquals(setOf("you", "luna"), AddFlow.toggle("sam", all, payer = "you"))
        assertEquals(all, AddFlow.toggle("sam", setOf("you", "luna"), payer = "you"))
        assertEquals("the payer stays in", all, AddFlow.toggle("you", all, payer = "you"))
        assertEquals("the last one in stays", setOf("sam"), AddFlow.toggle("sam", setOf("sam"), payer = "you"))
        assertEquals(setOf("you", "sam"), AddFlow.withPayer("sam", setOf("you")))
        assertEquals(AddFlowCopy.PAID, AddFlow.status("you", "you", all))
        assertEquals(AddFlowCopy.IN, AddFlow.status("sam", "you", all))
        assertEquals(AddFlowCopy.LEFT_OUT, AddFlow.status("theo", "you", all))
    }

    /** How it was split, in the page 2 buttons and the finish line (the prototype's words). */
    @Test
    fun how_it_was_split_is_said_the_same_everywhere() {
        assertEquals("split equally", AddFlow.how(false, SplitDraft.Equal, 4, 4))
        assertEquals("split 3 ways", AddFlow.how(false, SplitDraft.Equal, 3, 4))
        assertEquals("only you", AddFlow.how(false, SplitDraft.Equal, 1, 4))
        assertEquals("Just me", AddFlow.how(true, SplitDraft.Equal, 1, 1))
        assertEquals("exact amounts", AddFlow.how(false, SplitDraft.Exact(), 4, 4))
        assertEquals("by shares", AddFlow.how(false, SplitDraft.Shares(), 4, 4))
        assertEquals("by percent", AddFlow.how(false, SplitDraft.Percentage(), 4, 4))
        assertEquals("by adjustment", AddFlow.how(false, SplitDraft.Adjustment(), 4, 4))
        assertEquals("by items", AddFlow.how(false, SplitDraft.Itemised(), 4, 4))
        assertEquals("payer only", AddFlow.how(false, SplitDraft.PayerOnly, 4, 4))
        assertEquals("equally with 4", AddFlow.splitSub(SplitDraft.Equal, 4, 4))
        assertEquals("split 3 ways", AddFlow.splitSub(SplitDraft.Equal, 3, 4))
        assertEquals("a group of one: only you, never \"equally with 1\"", "only you", AddFlow.splitSub(SplitDraft.Equal, 1, 1))
        assertEquals("You paid, split equally", AddFlow.addSub("Asha Rao", true, SplitDraft.Equal, 4, 4))
        assertEquals("Sam paid, exact amounts", AddFlow.addSub("Sam Rivera", false, SplitDraft.Exact(), 4, 4))
        assertEquals("the finish names the count", "split 4 ways", AddFlow.finishHow(false, SplitDraft.Equal, 4))
        assertEquals("Just me", AddFlow.finishHow(true, SplitDraft.Equal, 1))
        assertEquals(listOf("$84.20", "Groceries", "split 4 ways"), AddFlow.finishParts("$84.20", "Groceries", "split 4 ways"))
        assertEquals("no category, left out", listOf("$84.20", "Just me"), AddFlow.finishParts("$84.20", null, "Just me"))
        assertEquals("Groceries at Trader Joe's in Brooklyn apartment", AddFlowCopy.finishSub("Groceries at Trader Joe's", "Brooklyn apartment"))
        assertEquals("In Just me", AddFlowCopy.finishSub("", "Just me"))
        assertEquals("Sam", AddFlow.firstName("Sam Rivera"))
    }

    // ---- The words and the measures (twin tables iOS mirrors) ----

    /** The prototype's words, verbatim; no dash in any (the em dash gate). */
    @Test
    fun the_copy_table_is_the_prototypes() {
        assertEquals("How much we talking?", AddFlowCopy.ASK)
        assertEquals("What was it for?", AddFlowCopy.NOTE_PLACEHOLDER)
        assertEquals("Add a few words, like “Groceries at Trader Joe’s”, so you can find it later.", AddFlowCopy.NOTE_NUDGE)
        assertEquals("Needed: it is how you find this later.", AddFlowCopy.NOTE_HELP_EMPTY)
        assertEquals("Suggestions on the next page come from this, on your phone.", AddFlowCopy.NOTE_HELP_FILLED)
        assertEquals("from your note", AddFlowCopy.FROM_YOUR_NOTE)
        assertEquals("All categories", AddFlowCopy.ALL_CATEGORIES)
        assertEquals(listOf("Today", "Yesterday", "Pick a day"), WhenPick.entries.map { it.label })
        assertEquals("Name it now, add people later", AddFlowCopy.NEW_GROUP_DETAIL)
        assertEquals("Group name, like Ski weekend", AddFlowCopy.GROUP_NAME_PLACEHOLDER)
        assertEquals("Create and use", AddFlowCopy.CREATE_AND_USE)
        assertEquals("Who's in", AddFlowCopy.WHOS_IN)
        assertEquals("Tap to leave someone out", AddFlowCopy.TAP_TO_LEAVE_OUT)
        assertEquals("Left to share out", AddFlowCopy.LEFT_TO_SHARE)
        assertEquals("Added", AddFlowCopy.ADDED)
        assertEquals("Go to Balance", AddFlowCopy.GO_TO_BALANCE)
        assertEquals("Add another", AddFlowCopy.ADD_ANOTHER)
        assertEquals(listOf("New expense", "Details", "Split"), AddStep.entries.map { AddFlow.title(it, editing = false) })
        assertTrue("the table holds the words", AddFlowCopy.all.size >= 60)
        for (words in AddFlowCopy.all) {
            assertFalse("no dash in $words", '—' in words || '–' in words) // em-dash-ok: the escapes build the dashes this test asserts are absent
            assertEquals("no stray space in $words", words.trim(), words)
        }
    }

    /** The measures and timings iOS takes in points: the prototype's numbers, the shared scale where it has the size. */
    @Test
    fun the_look_table_is_the_prototypes() {
        assertEquals(TypeScale.displayName, AddFlowLook.ASK_SIZE, 0f)
        assertEquals(68f, AddFlowLook.BIG_AMOUNT, 0f)
        assertEquals(30f, AddFlowLook.CARD_AMOUNT, 0f)
        assertEquals(17f, AddFlowLook.NOTE_SIZE, 0f)
        // The scale's sizes, named (the sabotage run found SEGMENT_SIZE unpinned while 18 still fits the width table).
        assertEquals(TypeScale.segment, AddFlowLook.SEGMENT_SIZE, 0f)
        assertEquals(TypeScale.footnote, AddFlowLook.TILE_SIZE, 0f)
        assertEquals(TypeScale.prose, AddFlowLook.SECTION_SIZE, 0f)
        assertEquals(520, AddFlowLook.AMOUNT_TRAVEL_MS)
        assertEquals(listOf(0.16, 1.0, 0.3, 1.0), AddFlowLook.TRAVEL_EASE)
        assertEquals(360, AddFlowLook.SHAKE_MS)
        assertEquals(1.25f / 1f, AddFlowLook.ADD_WEIGHT / AddFlowLook.SPLIT_WEIGHT, 0f)
        // The shake goes through the prototype's keyframes and rests at zero.
        assertEquals(0.0, AddFlowLook.shake(0.0), 0.0)
        assertEquals(-6.0, AddFlowLook.shake(0.2), 1e-9)
        assertEquals(5.0, AddFlowLook.shake(0.45), 1e-9)
        assertEquals(-3.0, AddFlowLook.shake(0.7), 1e-9)
        assertEquals(0.0, AddFlowLook.shake(1.0), 0.0)
        assertEquals(-0.5, AddFlowLook.shake(0.325), 1e-9)
    }

    // ---- iOS's tables are the source (Task 3): every value here matches AddFlow.swift's ----

    private val swiftFlow by lazy { java.io.File("../../ios/Skipti/App/AddFlow.swift").readText() }

    /** The body of a Swift `enum <name> {` block in AddFlow.swift, up to its closing brace at the start of a line. */
    private fun swiftEnum(name: String): String = swiftFlow.substringAfter("enum $name {\n").substringBefore("\n}\n")

    /** SNAKE_CASE to the Swift twin's lowerCamel ("TITLE_AMOUNT" to "titleAmount"). */
    private fun camel(snake: String): String =
        snake.lowercase().split("_").mapIndexed { i, w -> if (i == 0) w else w.replaceFirstChar { it.uppercase() } }.joinToString("")

    private fun statics(type: Class<*>, of: Class<*>): Map<String, Any?> = type.declaredFields
        .filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == of && it.name != "INSTANCE" && !it.name.startsWith("$") }
        .associate { f -> f.isAccessible = true; f.name to f.get(null) }

    /** D-267 (Task 3): the copy table is iOS's (AddFlow.swift is the source): every word Android draws has its twin there,
     *  letter for letter, and the functions build the same words; More's page and the day picker's words too. */
    @Test
    fun the_copy_table_is_ioss() {
        val swift = swiftEnum("AddFlowCopy")
        val sheet = java.io.File("../../ios/Skipti/App/AddExpenseScreen.swift").readText()
        val lets = Regex("""static let `?(\w+)`? = (?:"((?:[^"\\]|\\.)*)"|AddSheetCopy\.(\w+))""").findAll(swift).associate { m ->
            val value = m.groupValues[2].ifEmpty {
                Regex("""static let ${m.groupValues[3]} = "([^"]*)"""").find(sheet)!!.groupValues[1]
            }
            m.groupValues[1] to value
        }
        val ours = statics(AddFlowCopy::class.java, String::class.java)
        assertTrue("the table is whole: ${ours.size}", ours.size >= 60)
        for ((name, value) in ours) assertEquals("iOS's ${camel(name)} for $name", value, lets[camel(name)])
        assertEquals("no word only one phone draws", ours.keys.map { camel(it) }.toSet(), lets.keys)
        // The functions: the same template on both phones.
        for (template in listOf(
            "static func stepOf(_ step: Int, _ steps: Int) -> String { \"\\(step) of \\(steps)\" }",
            "static func equallyWith(_ count: Int) -> String { \"\\(equallyWith as String) \\(count)\" }",
            "static func addSub(_ payer: String, _ how: String) -> String { \"\\(payer) paid, \\(how)\" }",
            "static func owe(_ first: String) -> String { \"You owe \\(first)\" }",
            "static func howWays(_ count: Int) -> String { \"split \\(count) ways\" }",
            "return trimmed.isEmpty ? \"In \\(ledger)\" : \"\\(trimmed) in \\(ledger)\"",
        )) assertTrue(template, template in swift)
        assertEquals("2 of 3", AddFlowCopy.stepOf(2, 3))
        assertEquals("equally with 4", AddFlowCopy.equallyWith(4))
        assertEquals("You paid, split equally", AddFlowCopy.addSub("You", "split equally"))
        assertEquals("You owe Sam", AddFlowCopy.owe("Sam"))
        assertEquals("split 3 ways", AddFlowCopy.howWays(3))
        assertEquals("In Just me", AddFlowCopy.finishSub(" ", "Just me"))
        val days = swiftEnum("DayPicker")
        assertTrue("static let previous = \"${DayPicker.PREVIOUS}\"" in days)
        assertTrue("static let next = \"${DayPicker.NEXT}\"" in days)
    }

    /** D-267 (Task 3): the look table is iOS's: every measure and timing Android draws in dp, sp and ms is the Swift twin's
     *  in points and ms (named from the shared type scale where iOS names it), the travel's curve and the shake's keyframes
     *  too, and a button's second line is drawn alike. */
    @Test
    fun the_look_table_is_ioss() {
        val swift = swiftEnum("AddFlowLook")
        val lets = Regex("""static let (\w+)(?:: CGFloat)? = (TypeScale\.(\w+)|-?[0-9.]+)\n""").findAll(swift).associate { m ->
            val value = if (m.groupValues[3].isNotEmpty()) {
                TypeScale::class.java.getDeclaredField(m.groupValues[3]).getFloat(null).toDouble()
            } else m.groupValues[2].toDouble()
            m.groupValues[1] to value
        }
        val ours = statics(AddFlowLook::class.java, java.lang.Float.TYPE).mapValues { (it.value as Float).toDouble() } +
            statics(AddFlowLook::class.java, Integer.TYPE).mapValues { (it.value as Int).toDouble() }
        assertTrue("the table is whole: ${ours.size}", ours.size >= 35)
        for ((name, value) in ours) assertEquals("iOS's ${camel(name)} for $name", value, lets[camel(name)] ?: Double.NaN, 1e-6)
        assertEquals("no measure only one phone takes", ours.keys.map { camel(it) }.toSet(), lets.keys)
        assertTrue("the travel's curve", "static let travelEase: [Double] = ${AddFlowLook.TRAVEL_EASE.joinToString(", ", "[", "]")}" in swift)
        val points = AddFlowLook.SHAKE_POINTS.joinToString(", ", "[", "]") { (t, x) -> "($t, $x)" }
        assertTrue("the shake's keyframes $points", "static let shakePoints: [(Double, Double)] = $points" in swift)
        // A button's second line: .75 of the label's colour, padded 12 a side and 8 above and below (iOS's ActionWords).
        val words = java.io.File("../../ios/Skipti/App/DesignTokens.swift").readText()
        assertTrue("static var subAlpha: Double { $SUB_ALPHA }".replace("0.75f", "0.75") in words || "static var subAlpha: Double { 0.75 }" in words)
        assertEquals(0.75f, SUB_ALPHA, 0f)
        assertTrue("static var subPadH: CGFloat { ${SubPadding.calculateLeftPadding(androidx.compose.ui.unit.LayoutDirection.Ltr).value.toInt()} }" in words)
        assertTrue("static var subPadV: CGFloat { ${SubPadding.calculateTopPadding().value.toInt()} }" in words)
    }

    // ---- Widths: every fixed-width row fits the narrowest phone in every theme ----

    private val fonts = java.io.File("src/main/res/font")
    private val slack = 2.0
    private val grotesk = 1.01

    /** [text] at [size] sp in [face] at [weight], kerned, from the bundled TTFs (Space Grotesk's default instance times
     *  the bound iOS proves; Plex Mono's advance does not change with weight). */
    private fun width(text: String, face: Face, weight: Int, size: Float, tracking: Double = 0.0): Double {
        val file = when (face) {
            Face.SANS -> when {
                weight >= 700 -> "ibmplexsans_bold.ttf"
                weight >= 600 -> "ibmplexsans_semibold.ttf"
                weight >= 500 -> "ibmplexsans_medium.ttf"
                else -> "ibmplexsans_regular.ttf"
            }
            Face.GROTESK -> "spacegrotesk.ttf"
            Face.PLEX -> "ibmplexmono_medium.ttf"
            Face.CORMORANT -> "cormorantsc_semibold.ttf"
        }
        val attributes = mapOf<java.text.AttributedCharacterIterator.Attribute, Any>(
            java.awt.font.TextAttribute.SIZE to size,
            java.awt.font.TextAttribute.KERNING to java.awt.font.TextAttribute.KERNING_ON,
        )
        val font = java.awt.Font.createFont(java.awt.Font.TRUETYPE_FONT, java.io.File(fonts, file)).deriveFont(attributes)
        val styled = java.text.AttributedString(text).apply { addAttribute(java.awt.font.TextAttribute.FONT, font) }
        val drawn = java.awt.font.TextLayout(styled.iterator, java.awt.font.FontRenderContext(null, true, true)).advance.toDouble() +
            tracking * size * text.length
        return if (face == Face.GROTESK) drawn * grotesk else drawn
    }

    private fun greedy(text: String, room: Double, measure: (String) -> Double): List<String> {
        val lines = mutableListOf<String>()
        var line = ""
        for (word in text.split(" ")) {
            val longer = if (line.isEmpty()) word else "$line $word"
            if (line.isEmpty() || measure(longer) <= room) line = longer else { lines += line; line = word }
        }
        if (line.isNotEmpty()) lines += line
        return lines
    }

    private val phone = 360.0
    private val page = phone - 2 * BarDecisions.PAGE_SIDE_WIDE

    /** A segment's text room: the track's 3 a side, 3 between, 6 a side inside each segment. */
    private fun segmentRoom(count: Int): Double = (page - 6 - 3.0 * (count - 1)) / count - 12

    @Test
    fun every_fixed_row_of_the_add_flow_fits_the_narrowest_phone() {
        var measured = 0
        for (theme in AppTheme.entries) {
            val body = Type.face(Role.BODY, theme)
            val label = Type.face(Role.LABEL, theme)
            // When? and the split control, each word on one line in its segment (500).
            for (options in listOf(WhenPick.entries.map { it.label }, SplitChip.entries.map { it.label })) {
                val room = segmentRoom(options.size) - slack
                for (o in options) {
                    val w = width(o, body, 500, AddFlowLook.SEGMENT_SIZE)
                    assertTrue("$theme segment $o is $w in $room", w <= room)
                    measured++
                }
            }
            // A category tile: every live leaf of the bundled tree in two lines at 13 / 500, each word whole; "from your
            // note" on one line.
            val tile = (page - 2 * AddFlowLook.TILE_GAP) / 3 - 2 * AddFlowLook.TILE_PAD_H - slack
            for (leaf in CategoryLevels.tree.categories.filter { it.parent != null && !it.archived }) {
                val lines = greedy(leaf.name, tile) { width(it, body, 500, AddFlowLook.TILE_SIZE) }
                assertTrue("$theme tile ${leaf.name}: $lines ${lines.map { width(it, body, 500, AddFlowLook.TILE_SIZE) }} in $tile", lines.size <= 2 && lines.all { width(it, body, 500, AddFlowLook.TILE_SIZE) <= tile })
                measured++
            }
            assertTrue(width(AddFlowCopy.FROM_YOUR_NOTE, body, 500, AddFlowLook.WHY_SIZE) <= tile)
            // Page 2's two buttons, 1 : 1.25 with 10 between, padded 12 a side: the label (Vardr Labs' upper case and
            // tracking) and each fixed second line with "You" paying, every kind.
            val bar = phone - 40 - AddFlowLook.BAR_GAP
            val pad = 2.0 * SubPadding.calculateLeftPadding(androidx.compose.ui.unit.LayoutDirection.Ltr).value
            val splitRoom = bar * AddFlowLook.SPLIT_WEIGHT / (AddFlowLook.SPLIT_WEIGHT + AddFlowLook.ADD_WEIGHT) - pad - slack
            val addRoom = bar * AddFlowLook.ADD_WEIGHT / (AddFlowLook.SPLIT_WEIGHT + AddFlowLook.ADD_WEIGHT) - pad - slack
            val upper = ButtonLook.of(theme) == ButtonLook.OUTLINED
            fun labelWidth(text: String) =
                if (upper) width(ButtonLook.label(text, theme), label, 600, 17f, tracking = 0.08) else width(text, label, 600, 17f)
            assertTrue("$theme Split", labelWidth(AddFlowCopy.SPLIT) <= splitRoom)
            assertTrue("$theme ${AddFlowCopy.ADD} is ${labelWidth(AddFlowCopy.ADD)} in $addRoom", labelWidth(AddFlowCopy.ADD) <= addRoom)
            assertTrue("$theme ${AddFlowCopy.SAVE}", labelWidth(AddFlowCopy.SAVE) <= addRoom)
            val kinds = listOf(SplitDraft.Equal, SplitDraft.Exact(), SplitDraft.Shares(), SplitDraft.Percentage(), SplitDraft.Adjustment(), SplitDraft.Itemised(), SplitDraft.PayerOnly)
            for (kind in kinds) for (inCount in listOf(1, 9, 12)) {
                val splitSub = AddFlow.splitSub(kind, inCount, 12)
                val addSub = AddFlow.addSub("You", true, kind, inCount, 12)
                val ws = width(splitSub, body, 400, AddFlowLook.SUB_SIZE)
                val wa = width(addSub, body, 400, AddFlowLook.SUB_SIZE)
                assertTrue("$theme Split's '$splitSub' is $ws in $splitRoom", ws <= splitRoom)
                assertTrue("$theme Add's '$addSub' is $wa in $addRoom", wa <= addRoom)
                measured += 2
            }
        }
        assertTrue("the table is not empty: $measured", measured > 100)
        // The negative: the instrument sees a wrap (the widest When? word does not fit a segment of six).
        assertFalse(width("Yesterday", Face.SANS, 500, AddFlowLook.SEGMENT_SIZE) <= segmentRoom(8) - slack)
    }

    // ---- The screen's guards ----

    /** Every write goes through the store, which runs core's money check and the note bound first (CLAUDE.md 10); a new
     *  expense's When? is its timestamp, core's, on both paths; the screen never writes the vault itself. */
    @Test
    fun the_save_writes_through_the_store_with_cores_time() {
        val t = src("AddExpenseScreen.kt")
        val save = t.substringAfter("    fun save() {").substringBefore("\n    }\n")
        // D-267 fix wave: only a new expense asks core for its time (an edit never computes one, nor fails on one).
        assertTrue("core's time", "val whenMs = if (editing == null) AddFlow.timestamp(AddFlow.whenChoice(pick, day), System.currentTimeMillis(), ZoneId.systemDefault()) else System.currentTimeMillis()" in save)
        assertEquals("one call to core's When?", 1, save.split("AddFlow.timestamp(").size - 1)
        assertTrue("a group's expense at that time", "nowMs = whenMs," in save)
        assertTrue("Just me's at that time", "JustMeExpense.dto(me.id, total, currency, note.ifEmpty { null }, selectedCategory, nowMs = whenMs)" in save)
        assertEquals("two appends, both the store's", 2, Regex("""\.appendExpense\(""").findAll(save).count())
        for (raw in listOf("kvSet(", "putRecord(", "openVault(")) assertFalse("the screen writes the vault: $raw", raw in t)
        val append = src("LedgerStore.kt").substringAfter("    fun appendExpense(").substringBefore("\n    }\n")
        assertTrue("the store checks first", append.indexOf("ffiCheckExpense(") in 0 until append.indexOf("vault.kvSet("))
        assertTrue("and the note bound", append.indexOf("checkText(expense.note)") in 0 until append.indexOf("vault.kvSet("))
        // An edit keeps its date: no timestamp goes into the revision (decision 367).
        val revision = src("ExpenseEditing.kt").substringAfter("    fun revision(").substringBefore("\n    }\n")
        assertFalse("a revision carries no date", "timestamp" in revision.lowercase())
    }

    /** The finish is the app's done check (a moment: still under Reduce Motion and Less motion, D-239), then "Added", the
     *  line and the two actions; an edit saves and closes with its toast instead. */
    @Test
    fun the_finish_is_the_apps_done_check() {
        val t = src("AddExpenseScreen.kt")
        val finish = t.substringAfter("private fun AddFinish(").substringBefore("\n}\n")
        assertTrue("DoneCheck(DonePresentation.SCREEN, dark)" in finish)
        assertTrue(finish.indexOf("AddFlowCopy.ADDED") < finish.indexOf("PrimaryAction(AddFlowCopy.GO_TO_BALANCE"))
        assertTrue(finish.indexOf("PrimaryAction(AddFlowCopy.GO_TO_BALANCE") < finish.indexOf("SecondaryAction(AddFlowCopy.ADD_ANOTHER"))
        assertTrue("the check is a moment", "val motion = art.moment()" in src("DoneMoments.kt").substringAfter("fun DoneCheck("))
        val save = t.substringAfter("    fun save() {").substringBefore("\n    }\n")
        assertTrue("an edit posts its toast and closes", save.indexOf("DoneMoments.expense(editingId != null") in 0 until save.indexOf("finishText ="))
        assertTrue("Go to Balance is onSaved", "AddFinish(finished.dropLast(1), finished.last(), dark, onBalance = onSaved, onAnother = { again() })" in t)
    }

    /** The one motion moment and the shake pass the door: a cut under Reduce Motion and Less motion. The pages move
     *  through the app's page transform. */
    @Test
    fun the_motion_passes_the_door() {
        val t = src("AddExpenseScreen.kt")
        assertTrue("if (reduce) snap() else tween(AddFlowLook.AMOUNT_TRAVEL_MS, easing = AddFlowMotion.travelEasing)" in t)
        assertTrue("if (reduce) snap() else tween(AddFlowLook.SHAKE_MS, easing = AddFlowMotion.travelEasing)" in t)
        assertTrue("transitionSpec = { pageTransform(AddFlow.pageMove(initialState, targetState), reduce) }" in t)
        assertEquals("page 1 to 2: the amount's travel is the move", PageMove.CUT, AddFlow.pageMove(AddStep.AMOUNT, AddStep.DETAILS))
        assertEquals(PageMove.PUSH, AddFlow.pageMove(AddStep.DETAILS, AddStep.SPLIT))
        assertEquals(PageMove.BACK, AddFlow.pageMove(AddStep.SPLIT, AddStep.DETAILS))
        assertEquals(PageMove.BACK, AddFlow.pageMove(AddStep.DETAILS, AddStep.AMOUNT))
        assertEquals(PageMove.PUSH, AddFlow.pageMove(AddStep.AMOUNT, AddStep.SPLIT))
        assertTrue("the card's amount waits while the copy travels", "hidden = shown == AddStep.DETAILS && travelling" in t)
        assertEquals("one Next is one trip", 1, Regex("""trips\+\+""").findAll(t).count())
    }

    /** The note field takes no more than core does, and the amount is read by core with the phone's mark. */
    @Test
    fun the_fields_keep_cores_rules() {
        val t = src("AddExpenseScreen.kt")
        assertTrue("note = AddExpenseUi.capNote(it)" in t)
        assertTrue("val amountMinor = AmountEntry.minor(amountText, currency)" in t)
        assertTrue("keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)" in t)
        assertTrue("the note brings the letter keyboard", "KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next)" in t)
        assertTrue("every amount drawn is core's", "BalanceUi.moneyFormat(amountMinor ?: 0, currency, AppLocale.current)" in t)
        // Add and Save wait while the split does not add up (core's live refusal), for a group's expense.
        assertTrue("val held = !justMe && AddFlow.addHeld(liveProblem)" in t)
        assertTrue("val canAdd = amountReady && !saved && !saving.busy && (named != null || justMe) && !held" in t)
    }

    // ---- D-267 fix wave: the twin review's findings ----

    /** A page change takes the next tap on the bar's actions only once it has settled (the travel's 520 ms), so a quick
     *  second tap on Next or Split never lands on the next page's Add (both phones). */
    @Test
    fun a_quick_second_tap_never_lands_on_the_next_pages_add() {
        assertEquals(520, AddFlowLook.PAGE_SETTLE_MS)
        assertFalse("the tap right after a page change", AddFlow.takesTap(0))
        assertFalse(AddFlow.takesTap(AddFlowLook.PAGE_SETTLE_MS - 1L))
        assertTrue("once settled", AddFlow.takesTap(AddFlowLook.PAGE_SETTLE_MS.toLong()))
        assertTrue("an edit opened long ago", AddFlow.takesTap(60_000))
        val t = src("AddExpenseScreen.kt")
        val goTo = t.substringAfter("    fun goTo(next: AddStep) {").substringBefore("\n    }\n")
        assertTrue("every page change is timed", goTo.indexOf("pageChangedAt = SystemClock.uptimeMillis()") in 0 until goTo.indexOf("stepName = next.name"))
        assertTrue("if (AddFlow.takesTap(SystemClock.uptimeMillis() - pageChangedAt)) action()" in t)
        val bar = t.substringAfter("if (step != null) FormActionBar {").substringBefore("\n    // The pushed pages")
        assertTrue("Next", "onClick = { settled { next() } }" in bar)
        assertTrue("Split", "{ settled { goTo(AddStep.SPLIT) } }" in bar)
        assertEquals("every Add and Save", 3, bar.split("onClick = { settled { save() } }").size - 1)
        assertFalse("no bare save in the bar", "onClick = { save() }" in bar)
        assertTrue("and TalkBack's Add action", "if (canAdd) settled { save() }" in t)
    }

    /** Page 2 shows why Add is held: the same problem line page 3 shows, over the two buttons; nothing when it is not
     *  held, and never a line that is not a problem. Add carries iOS's VoiceOver hint words as its TalkBack hint. */
    @Test
    fun page_two_says_why_add_is_held_and_add_has_its_hint() {
        val warn = AddResult(AddFlowCopy.LEFT_TO_SHARE, "$5.00", AddResult.Tone.WARN)
        assertEquals(warn, AddFlow.heldReason(true, warn))
        assertNull("not held", AddFlow.heldReason(false, warn))
        assertNull("no line", AddFlow.heldReason(true, null))
        assertNull("never a line that is not a problem", AddFlow.heldReason(true, AddResult(AddFlowCopy.GET_BACK, "$1.00", AddResult.Tone.GET)))
        val t = src("AddExpenseScreen.kt")
        val details = t.substringAfter("AddStep.DETAILS -> if (AddFlow.showsSplitButton(justMe)) {").substringBefore("SecondaryAction(")
        assertTrue("AddFlow.heldReason(held, resultLine)?.let { ResultLine(it, dark) }" in details)
        assertTrue("page 3 draws the same line", "result = resultLine," in t)
        // The hint: one twin string (iOS's AddFlowCopy.addHint / saveHint, checked by the copy table test).
        assertEquals("Records this expense in your ledger. It does not move money.", AddFlow.addHint(editing = false))
        assertEquals("Records this change in your ledger. The earlier version is kept.", AddFlow.addHint(editing = true))
        assertTrue("onClick(label = AddFlow.addHint(editingMode))" in t)
        assertEquals("every Add and Save carries it", 3, t.split(".then(addSemantics)").size - 1)
        val swift = java.io.File("../../ios/Skipti/App/AddExpenseScreen.swift").readText()
        assertTrue("iOS reads the same words", "private var saveHint: String { AddFlow.addHint(editing: editing != nil) }" in swift)
    }

    /** Screen readers: a category tile is a button with its selected state on both phones (no radio), its words the name
     *  and "from your note"; the help line and the result line announce politely on both (Android's live regions, iOS's
     *  low-priority announcements of the same lines). */
    @Test
    fun both_phones_read_the_tiles_and_lines_alike() {
        val t = src("AddExpenseScreen.kt")
        val tile = t.substringAfter("private fun CategoryTile(").substringBefore("\n}\n")
        assertTrue(".clickable(role = Role.Button, onClick = onClick)" in tile)
        assertTrue("\"Selected\" on the chosen one only", ".semantics { if (chosen) stateDescription = AddFlowCopy.SELECTED }" in tile)
        assertEquals("Selected", AddFlowCopy.SELECTED)
        assertFalse("no radio", "Role.RadioButton" in tile)
        assertTrue("the initial is drawing, not words", "modifier = Modifier.clearAndSetSemantics {})" in tile)
        assertEquals("the help line and the result line", 2, t.split("liveRegion = LiveRegionMode.Polite").size - 1)
        val swift = java.io.File("../../ios/Skipti/App/AddExpenseScreen.swift").readText()
        assertTrue(".accessibilityAddTraits(chosen ? [.isButton, .isSelected] : .isButton)" in swift)
        assertTrue(".onChange(of: AddFlow.noteHelp(note, nudged: nudged, editing: editingMode)) { _, help in" in swift)
        assertTrue("Self.announce(AddFlow.spoken(line))" in swift)
        assertTrue("spoken.accessibilitySpeechAnnouncementPriority = .low" in swift)
    }

    /** At the largest text sizes the card's amount (to 0.5) and a two-line button's label (to 0.6) shrink to fit, as iOS's
     *  do, never cut; the step words stop at the bar's 20, as iOS's. */
    @Test
    fun large_text_shrinks_amounts_and_labels_and_caps_the_step_words() {
        assertEquals(0.5f, AddFlowLook.CARD_AMOUNT_MIN_SCALE, 0f)
        val card = src("AddExpenseScreen.kt").substringAfter("private fun AmountCard(").substringBefore("\n}\n")
        assertTrue("minFontSize = (AddFlowLook.CARD_AMOUNT * AddFlowLook.CARD_AMOUNT_MIN_SCALE).sp," in card)
        assertTrue("maxFontSize = AddFlowLook.CARD_AMOUNT.sp," in card)
        val words = src("GroupScreens.kt").substringAfter("internal fun ActionWords(").substringBefore("\n}\n")
        assertTrue("minFontSize = style.fontSize * AddFlowLook.SEGMENT_MIN_SCALE," in words)
        val swift = java.io.File("../../ios/Skipti/App/AddExpenseScreen.swift").readText()
        assertTrue(".minimumScaleFactor(AddFlowLook.cardAmountMinScale)" in swift)
        assertTrue("label.lineLimit(1).minimumScaleFactor(AddFlowLook.segmentMinScale)" in java.io.File("../../ios/Skipti/App/DesignTokens.swift").readText())
        // The step words: 13 scaled, no floor, 20 at most (13 x 2.0 = 26 draws at 20).
        assertEquals(13f, BarDecisions.stepTextDp(13f), 0f)
        assertEquals(20f, BarDecisions.stepTextDp(26f), 0f)
        assertEquals(11.05f, BarDecisions.stepTextDp(11.05f), 0f)
        val bar = src("SkiptiBar.kt").substringAfter("fun StepBar(").substringBefore("\n}\n")
        assertTrue("BarDecisions.stepTextDp(AddFlowLook.HELP_SIZE.sp.toDp().value)" in bar)
        // iOS's back chevron is the label colour, as Android's (D-217).
        assertTrue("LucideIcon(glyph: .chevronLeft, size: 22)\n                    .foregroundStyle(Tokens.text)" in swift)
        assertTrue("tint = Tok.text(dark)" in src("SkiptiBar.kt").substringAfter("private fun BackButton(").substringBefore("\n}\n"))
    }

    // ---- A whole new expense, through the real store ----

    private class MemoryKeystore : SkiptiKeystore {
        var key: ByteArray? = null
        override fun provision(key: ByteArray) {
            this.key = key
        }

        override fun load(): ByteArray? = key
        override fun destroy() {
            key = null
        }
    }

    private class VaultFixture {
        private val keystore = MemoryKeystore()
        val path: String = Files.createTempDirectory("add-flow-test").resolve("ledger-vault.db").toString()
        fun store(): LedgerStore = LedgerStore(path) { SkiptiVault.open(path, keystore) }
    }

    /** Amount, note, Next, Add saves: page 2 arrives filled in (core's category from the note, today's group, When?),
     *  and the expense is stored with Yesterday's time and the suggested category (decision 379). */
    @Test
    fun amount_note_next_add_saves() {
        val fx = VaultFixture()
        val store = fx.store()
        store.setYourName("Asha")
        val group = store.createGroup("Brooklyn apartment", "USD", listOf("Sam Rivera", "Luna Park"))
        val note = "Groceries at Trader Joe's"
        assertEquals(NextResult.GO, AddFlow.next(AmountEntry.minor("84.20", "USD")!! > 0, note, editing = false))
        val tree = CategoryLevels.tree
        val suggestion = AddFlow.suggestion(note, tree)
        val category = AddFlow.arriving(null, picked = false, suggestion = suggestion)
        assertEquals("Groceries", CategoryLevels.name(category, tree))
        val utc = ZoneOffset.UTC
        val now = ZonedDateTime.of(2026, 12, 1, 20, 0, 0, 0, utc).toInstant().toEpochMilli()
        val whenMs = AddFlow.timestamp(AddFlow.whenChoice(WhenPick.YESTERDAY, null), now, utc)
        val expense = AddExpenseUi.buildExpense("84.20", "USD", note, category, group.group.members.toSet(), SplitDraft.Equal,
            group.selfId, group.group.id, nowMs = whenMs, addedBy = group.selfId)
        store.appendExpense(expense)
        val saved = store.projectedExpenses().expenses.single()
        assertEquals(whenMs.toULong(), saved.timestampMs)
        assertEquals(ZonedDateTime.of(2026, 11, 30, 20, 0, 0, 0, utc).toInstant().toEpochMilli(), saved.timestampMs!!.toLong())
        assertEquals(category, saved.category)
        assertEquals(8420L, saved.expense.paidMinor)
        assertEquals("core split it three ways", 3, saved.expense.shares.size)
        // The finish line, from core's amount.
        val parts = AddFlow.finishParts(BalanceUi.moneyFormat(saved.expense.paidMinor, "USD", uniffi.skipti_core.LocaleTag.EN_US),
            CategoryLevels.name(saved.category, tree), AddFlow.finishHow(false, SplitDraft.Equal, 3))
        assertEquals(listOf("$84.20", "Groceries", "split 3 ways"), parts)
    }
}
