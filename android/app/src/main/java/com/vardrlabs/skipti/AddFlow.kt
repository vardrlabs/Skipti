package com.vardrlabs.skipti

import com.vardrlabs.skipti.AddExpenseUi.SplitDraft
import uniffi.skipti_core.CategoryTree
import uniffi.skipti_core.CoreException
import uniffi.skipti_core.MerchantTable
import uniffi.skipti_core.ProjectedExpenseOut
import uniffi.skipti_core.WhenChoice
import uniffi.skipti_core.ffiMerchantTableBundled
import uniffi.skipti_core.ffiRecentCategories
import uniffi.skipti_core.ffiSuggestCategoryForNote
import uniffi.skipti_core.ffiWhenTimestamp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/*
 * D-267 (decisions 357 to 360, the founder's; 367, 377 to 379): Add expense in three calm pages and a finish, the
 * approved prototype (`.drafts/052/addflow/addflow-v1.html`, version 6). This file holds the pure parts: the words
 * ([AddFlowCopy]), the measures and timings ([AddFlowLook]) and the step model ([AddFlow]); the pages are drawn in
 * AddFlowPages.kt and hosted by `AddExpenseScreen`. iOS's twin mirrors these three tables value for value.
 */

/** D-267: every word the add flow draws, one table iOS mirrors. No dash anywhere (the em dash gate). */
object AddFlowCopy {
    // The bar.
    const val TITLE_AMOUNT = "New expense"
    const val TITLE_EDIT = "Edit expense"
    const val TITLE_DETAILS = "Details"
    const val TITLE_SPLIT = "Split"
    fun stepOf(step: Int, steps: Int): String = "$step of $steps"

    // Page 1.
    const val ASK = "How much we talking?"
    const val NOTE_PLACEHOLDER = AddSheetCopy.WHAT_FOR
    const val NOTE_HELP_EMPTY = "Needed: it is how you find this later."
    const val NOTE_HELP_FILLED = "Suggestions on the next page come from this, on your phone."
    const val NOTE_NUDGE = "Add a few words, like “Groceries at Trader Joe’s”, so you can find it later."
    /** The currency pill: the code and these words, joined by the theme's separator (`Separator.annotated`). */
    const val TAP_TO_CHANGE = "tap to change"
    const val NEXT = "Next"

    // The amount card (pages 2 and 3).
    const val EDIT = "Edit"
    const val NO_NOTE = "No note"
    const val CARD_SPOKEN = "Change the amount or the note"

    // Page 2.
    const val CATEGORY = "Category"
    const val ALL_CATEGORIES = "All categories"
    const val FROM_YOUR_NOTE = "from your note"
    /** A chosen tile's state to TalkBack (D-267 fix wave): VoiceOver's own word for iOS's selected trait. */
    const val SELECTED = "Selected"
    const val NO_CATEGORY = "No category"
    const val WHEN = "When?"
    const val TODAY = "Today"
    const val YESTERDAY = "Yesterday"
    const val PICK_A_DAY = "Pick a day"
    const val LEDGER = AddSheetCopy.LEDGER
    const val CHANGE = "Change"
    const val DONE = "Done"
    const val NEW_GROUP = "New group"
    const val NEW_GROUP_DETAIL = "Name it now, add people later"
    const val GROUP_NAME_PLACEHOLDER = "Group name, like Ski weekend"
    const val YOUR_NAME_PLACEHOLDER = "Your name"
    const val CREATE_AND_USE = "Create and use"
    const val CANCEL = "Cancel"
    const val SPLIT = "Split"
    const val ADD = "Add expense"
    const val SAVE = "Save changes"
    const val EQUALLY_WITH = "equally with"
    fun equallyWith(count: Int): String = "$EQUALLY_WITH $count"
    fun addSub(payer: String, how: String): String = "$payer paid, $how"

    // Page 3.
    const val PAID_BY = AddSheetCopy.PAID_BY
    const val EQUAL = "Equal"
    const val EXACT = "Exact"
    const val SHARES = "Shares"
    const val MORE = "More"
    const val PERCENT = "Percent"
    const val ADJUST = "Adjust"
    const val ITEMS = "Items"
    const val PAYER_ONLY = "Payer only"
    const val WHOS_IN = "Who's in"
    const val TAP_TO_LEAVE_OUT = "Tap to leave someone out"
    const val PAID = "Paid"
    const val IN = "In"
    const val LEFT_OUT = "Left out"
    const val OUT = "Out"
    const val YOU = "You"
    const val GET_BACK = "You get back"
    fun owe(first: String): String = "You owe $first"
    const val NOTHING_CHANGES = "Nothing changes for you"
    const val LEFT_TO_SHARE = "Left to share out"
    const val TOO_MUCH_BY = "Too much by"

    // How it was split (the finish line and the page 2 buttons' second lines).
    const val HOW_JUST_ME = "Just me"
    const val HOW_EQUALLY = "split equally"
    fun howWays(count: Int): String = "split $count ways"
    const val HOW_ONLY_YOU = "only you"
    const val HOW_EXACT = "exact amounts"
    const val HOW_SHARES = "by shares"
    const val HOW_PERCENT = "by percent"
    const val HOW_ADJUST = "by adjustment"
    const val HOW_ITEMS = "by items"
    const val HOW_PAYER_ONLY = "payer only"

    // The finish.
    const val ADDED = "Added"
    const val GO_TO_BALANCE = "Go to Balance"
    const val ADD_ANOTHER = "Add another"

    // Add's hint to TalkBack and VoiceOver (D-267 fix wave: one twin string; iOS's words since D-143).
    const val ADD_HINT = "Records this expense in your ledger. It does not move money."
    const val SAVE_HINT = "Records this change in your ledger. The earlier version is kept."
    fun finishSub(note: String, ledger: String): String = if (note.isBlank()) "In $ledger" else "${note.trim()} in $ledger"

    /** Every fixed word above, for the em dash and twin tables (the functions at a sample value). */
    val all: List<String> = listOf(
        TITLE_AMOUNT, TITLE_EDIT, TITLE_DETAILS, TITLE_SPLIT, stepOf(1, 3), ASK, NOTE_PLACEHOLDER, NOTE_HELP_EMPTY,
        NOTE_HELP_FILLED, NOTE_NUDGE, TAP_TO_CHANGE, NEXT, EDIT, NO_NOTE, CARD_SPOKEN, CATEGORY, ALL_CATEGORIES,
        FROM_YOUR_NOTE, NO_CATEGORY, WHEN, TODAY, YESTERDAY, PICK_A_DAY, LEDGER, CHANGE, DONE, NEW_GROUP, NEW_GROUP_DETAIL,
        GROUP_NAME_PLACEHOLDER, YOUR_NAME_PLACEHOLDER, CREATE_AND_USE, CANCEL, SPLIT, ADD, SAVE, equallyWith(4),
        addSub(YOU, HOW_EQUALLY), PAID_BY, EQUAL, EXACT, SHARES,
        MORE, PERCENT, ADJUST, ITEMS, PAYER_ONLY, WHOS_IN, TAP_TO_LEAVE_OUT, PAID, IN, LEFT_OUT, OUT, YOU, GET_BACK,
        owe("Sam"), NOTHING_CHANGES, LEFT_TO_SHARE, TOO_MUCH_BY, HOW_JUST_ME, HOW_EQUALLY, howWays(3), HOW_ONLY_YOU,
        HOW_EXACT, HOW_SHARES, HOW_PERCENT, HOW_ADJUST, HOW_ITEMS, HOW_PAYER_ONLY, ADDED, GO_TO_BALANCE, ADD_ANOTHER, ADD_HINT, SAVE_HINT,
        finishSub("Groceries", "Brooklyn apartment"), finishSub("", "Just me"),
    )
}

/** D-267: the add flow's measures (dp, sp) and timings (ms), from the approved prototype's CSS; iOS's twin takes the same
 *  numbers in points. Sizes the app's [TypeScale] already holds are named from it (the prototype's 24 ask is
 *  `displayName`, its 13 help line `footnote`, 14 `detail`, 15 `prose`); the rest are this flow's own. */
object AddFlowLook {
    /** Page 1's question, 600. */
    const val ASK_SIZE = TypeScale.displayName
    /** Page 1's typed amount, 600, tabular (the prototype's 68). */
    const val BIG_AMOUNT = 68f
    /** The amount on the card of pages 2 and 3, 600 (the prototype's 30). */
    const val CARD_AMOUNT = 30f
    /** At the largest text sizes the card's amount shrinks to fit, down to this share of its size (never cut). D-267 fix
     *  wave phase B: 0.3, not 0.5: iOS's re-look found "$1,234,567.89" cut at AX5 with 0.5 (Android's 2.0 never needs it). */
    const val CARD_AMOUNT_MIN_SCALE = 0.3f
    /** The note field's text (17) and its corner. */
    const val NOTE_SIZE = 17f
    const val NOTE_RADIUS = 16
    /** Help and nudge lines under the note, the card's note line, the tile and chip words. */
    const val HELP_SIZE = TypeScale.footnote
    const val CARD_NOTE_SIZE = TypeScale.prose
    const val TILE_SIZE = TypeScale.footnote
    const val WHY_SIZE = 11f
    const val META_SIZE = 12f
    const val SUB_SIZE = 12f
    const val SECTION_SIZE = TypeScale.prose
    const val SEGMENT_SIZE = TypeScale.segment
    /** At the largest text sizes a segment's word shrinks to fit, down to this share of its size (never cut). */
    const val SEGMENT_MIN_SCALE = 0.6f
    const val RESULT_SIZE = TypeScale.prose
    /** The finish: "Added" at the app's other done screens' 28 (signed in, erased), its line at 17, the note line at 14. */
    const val FINISH_TITLE = TypeScale.lockTitle
    const val FINISH_LINE = 17f
    const val FINISH_SUB = TypeScale.detail

    /** Gaps: page content 18 apart, a section's label 10 over its body, the tiles 8 apart, the side 20. */
    const val PAGE_GAP = 18
    const val SECTION_GAP = 10
    const val TILE_GAP = 8
    const val TILE_MIN_HEIGHT = 82
    /** A tile's side padding: 2, not the prototype's 6, so every leaf name fits a 360 dp phone's tile in whole words in
     *  Vardr Labs too (the width table measured "Subscriptions" 87.9 in 87.3 at 6, "Uncategorised" 93.3 in 91.3 at 4). */
    const val TILE_PAD_H = 2
    const val TILE_GLYPH = 34
    const val CARD_RADIUS = 18
    const val ROW_RADIUS = 16
    const val TILE_RADIUS = 16
    const val AVATAR = 44
    const val AVATAR_SMALL = 30
    const val THUMB = 40
    const val EXACT_FIELD_WIDTH = 102
    const val PROGRESS_HEIGHT = 3
    const val PROGRESS_GAP = 6
    /** Page 2's two buttons share the row 1 : 1.25 (Split : Add expense), 10 apart. */
    const val SPLIT_WEIGHT = 1f
    const val ADD_WEIGHT = 1.25f
    const val BAR_GAP = 10

    /** The one motion moment: the amount travels from page 1's middle into the card, 520 ms on (.16, 1, .3, 1). */
    const val AMOUNT_TRAVEL_MS = 520
    val TRAVEL_EASE = listOf(0.16, 1.0, 0.3, 1.0)

    /** D-267 fix wave: a page change takes the next tap on the bar's actions only once this long has passed (the
     *  travel's time), so a quick second tap on Next or Split never lands on the next page's Add. */
    const val PAGE_SETTLE_MS = 520

    /** Next with no note: the field shakes once, 360 ms on the same ease, through these (time, dp) points. */
    const val SHAKE_MS = 360
    val SHAKE_POINTS: List<Pair<Double, Double>> = listOf(0.0 to 0.0, 0.2 to -6.0, 0.45 to 5.0, 0.7 to -3.0, 1.0 to 0.0)

    /** The shake's offset at [t] (0 to 1), straight between [SHAKE_POINTS]. */
    fun shake(t: Double): Double {
        if (t <= 0.0 || t >= 1.0) return 0.0
        val i = SHAKE_POINTS.indexOfFirst { it.first >= t }
        val (t1, x1) = SHAKE_POINTS[i]
        val (t0, x0) = SHAKE_POINTS[i - 1]
        return x0 + (x1 - x0) * (t - t0) / (t1 - t0)
    }
}

/** D-267: the three pages, in order (the finish is drawn over them once saved). */
enum class AddStep { AMOUNT, DETAILS, SPLIT }

/** D-267: what Next on page 1 does. */
enum class NextResult { GO, NUDGE, HELD }

/** D-267: the bar's left control: Cancel leaves the form, Back goes a page back (the bar's back chevron). */
enum class LeftAction { CANCEL, BACK }

/** D-267: page 3's split control (decision 359): Equal, Exact and Shares, then More (Percent, Adjust, Items, Payer only). */
enum class SplitChip(val label: String) {
    EQUAL(AddFlowCopy.EQUAL), EXACT(AddFlowCopy.EXACT), SHARES(AddFlowCopy.SHARES), MORE(AddFlowCopy.MORE)
}

/** D-267: When? on page 2. */
enum class WhenPick(val label: String) { TODAY(AddFlowCopy.TODAY), YESTERDAY(AddFlowCopy.YESTERDAY), DAY(AddFlowCopy.PICK_A_DAY) }

/** D-267: the result line under Who's in: its words, core's amount (null for none) and how it is drawn. */
data class AddResult(val label: String, val amount: String?, val tone: Tone) {
    enum class Tone { GET, OWE, WARN, PLAIN }
}

/**
 * D-267: the add flow's step model, pure (the JVM tests drive every rule here). The pages, Next's note check (a NEW
 * expense needs a note, any one character that is not a space; an edit never forces one), Just me ending on page 2, Edit
 * opening on its last page, Add held while the split does not add up, the split control, Who's in, When?'s core call and
 * the category tiles. The twin of iOS's `AddFlow`.
 */
object AddFlow {
    fun steps(justMe: Boolean): Int = if (justMe) 2 else 3

    fun last(justMe: Boolean): AddStep = if (justMe) AddStep.DETAILS else AddStep.SPLIT

    /** A new expense opens on page 1; an edit on its last page, everything filled in (decision 357). */
    fun opening(editing: Boolean, justMe: Boolean): AddStep = if (editing) last(justMe) else AddStep.AMOUNT

    fun noteRequired(editing: Boolean): Boolean = !editing

    /** Any one character that is not a space passes; an edit passes with none. */
    fun notePasses(note: String, editing: Boolean): Boolean = !noteRequired(editing) || note.isNotBlank()

    /** Next needs an amount above zero; with one, an empty note on a new expense nudges instead of moving on. */
    fun next(amountReady: Boolean, note: String, editing: Boolean): NextResult = when {
        !amountReady -> NextResult.HELD
        !notePasses(note, editing) -> NextResult.NUDGE
        else -> NextResult.GO
    }

    /** The page Next or Split goes to; null where the form ends (Just me's page 2, page 3). */
    fun forward(step: AddStep, justMe: Boolean): AddStep? = when (step) {
        AddStep.AMOUNT -> AddStep.DETAILS
        AddStep.DETAILS -> if (justMe) null else AddStep.SPLIT
        AddStep.SPLIT -> null
    }

    /** The page Back, the amount card or the system back goes to; null on page 1. */
    fun back(step: AddStep): AddStep? = when (step) {
        AddStep.AMOUNT -> null
        AddStep.DETAILS -> AddStep.AMOUNT
        AddStep.SPLIT -> AddStep.DETAILS
    }

    /** How the pages change: page 1 to page 2 is a cut, the amount's travel into the card being that move (the one motion
     *  moment, the prototype's); every other step forward pushes and back goes back, as the app's pages do. */
    fun pageMove(from: AddStep, to: AddStep): PageMove = when {
        from == to -> PageMove.CUT
        from == AddStep.AMOUNT && to == AddStep.DETAILS -> PageMove.CUT
        to.ordinal > from.ordinal -> PageMove.PUSH
        else -> PageMove.BACK
    }

    /** Cancel on page 1 and on every page of an edit (it opens filled in on its last page: Cancel leaves it unchanged);
     *  a new expense's later pages go back. */
    fun left(step: AddStep, editing: Boolean): LeftAction = if (editing || step == AddStep.AMOUNT) LeftAction.CANCEL else LeftAction.BACK

    fun title(step: AddStep, editing: Boolean): String = when (step) {
        AddStep.AMOUNT -> if (editing) AddFlowCopy.TITLE_EDIT else AddFlowCopy.TITLE_AMOUNT
        AddStep.DETAILS -> AddFlowCopy.TITLE_DETAILS
        AddStep.SPLIT -> AddFlowCopy.TITLE_SPLIT
    }

    fun stepLabel(step: AddStep, justMe: Boolean): String = AddFlowCopy.stepOf(step.ordinal + 1, steps(justMe))

    /** Page 2 shows Split beside Add expense, or Add expense alone for Just me (which ends there). */
    fun showsSplitButton(justMe: Boolean): Boolean = !justMe

    fun addLabel(editing: Boolean): String = if (editing) AddFlowCopy.SAVE else AddFlowCopy.ADD

    /** Add (and Save) wait while the split does not add up (Exact's "Left to share out", a percentage short of 100);
     *  [problem] is core's live refusal, null when the split computes. */
    fun addHeld(problem: Throwable?): Boolean =
        problem is CoreException.ExactSumMismatch || problem is CoreException.TotalMismatch || problem is CoreException.PercentMismatch

    /** The finish follows a new expense; an edit saves and closes with the toast, as before (nothing was "Added"). */
    fun finishes(editing: Boolean): Boolean = !editing

    // ---- Page 1's note ----

    /** The line under the note: the nudge after an empty Next, else what the note is for; an edit with no note says
     *  nothing (it is not needed there). */
    fun noteHelp(note: String, nudged: Boolean, editing: Boolean): String? = when {
        nudged && note.isBlank() -> AddFlowCopy.NOTE_NUDGE
        note.isNotBlank() -> AddFlowCopy.NOTE_HELP_FILLED
        editing -> null
        else -> AddFlowCopy.NOTE_HELP_EMPTY
    }

    /** The field stays amber until a character is typed. */
    fun nudgeShows(note: String, nudged: Boolean): Boolean = nudged && note.isBlank()

    // ---- Page 3's split control ----

    fun chip(draft: SplitDraft): SplitChip = when (draft) {
        SplitDraft.Equal -> SplitChip.EQUAL
        is SplitDraft.Exact -> SplitChip.EXACT
        is SplitDraft.Shares -> SplitChip.SHARES
        is SplitDraft.Percentage, is SplitDraft.Adjustment, is SplitDraft.Itemised, SplitDraft.PayerOnly -> SplitChip.MORE
    }

    /** More's kinds in decision 359's order and words. */
    val moreKinds: List<Pair<String, SplitDraft>> = listOf(
        AddFlowCopy.PERCENT to SplitDraft.Percentage(),
        AddFlowCopy.ADJUST to SplitDraft.Adjustment(),
        AddFlowCopy.ITEMS to SplitDraft.Itemised(),
        AddFlowCopy.PAYER_ONLY to SplitDraft.PayerOnly,
    )

    /** The More kind's word while one is chosen (drawn under the control), else null. */
    fun moreLabel(draft: SplitDraft): String? = moreKinds.firstOrNull { it.second::class == draft::class }?.first

    /** A chip's tap: the kind it names, keeping its entries when it is the kind already chosen; More opens its page
     *  (null). */
    fun pick(chip: SplitChip, draft: SplitDraft, participants: Set<String> = emptySet()): SplitDraft? = when (chip) {
        SplitChip.EQUAL -> SplitDraft.Equal
        SplitChip.EXACT -> draft as? SplitDraft.Exact ?: SplitDraft.Exact()
        SplitChip.SHARES -> draft as? SplitDraft.Shares ?: SplitDraft.Shares(participants.associateWith { ONE_SHARE })
        SplitChip.MORE -> null
    }

    /** Shares starts at one share each for the people in (an equal split until a weight changes), so its result line
     *  reads at once and no blank weight counts as none. */
    const val ONE_SHARE = "1"

    /** D-267 fix wave (decision 387 (10), iOS's `sharesBroughtBack`): a person brought back into a Shares split (tapped
     *  back in, or made the payer) starts at one share, never blank; someone with a weight keeps it; any other kind is
     *  untouched. */
    fun sharesBroughtBack(id: String, draft: SplitDraft): SplitDraft {
        if (draft !is SplitDraft.Shares || !draft.weights[id].isNullOrBlank()) return draft
        return SplitDraft.Shares(draft.weights + (id to ONE_SHARE))
    }

    /** D-267 fix wave (decision 387 (11), iOS's `choose`): the kind already chosen, its entries afresh for new people (a
     *  ledger change, a new group, a reload); Shares starts at one share each, never at none. */
    fun freshKind(draft: SplitDraft, participants: Set<String>): SplitDraft = when (draft) {
        is SplitDraft.Shares -> SplitDraft.Shares(participants.associateWith { ONE_SHARE })
        else -> AddExpenseUi.allKinds.first { it::class == draft::class }
    }

    /** D-267 fix wave: whether the bar's actions take a tap [sinceChangeMs] after the page last changed (a quick second
     *  tap on Next or Split would otherwise land on the next page's Add, which sits where they were). */
    fun takesTap(sinceChangeMs: Long): Boolean = sinceChangeMs >= AddFlowLook.PAGE_SETTLE_MS

    /** D-267 fix wave: page 2's line under the buttons while Add is held: the same problem line page 3 shows. */
    fun heldReason(held: Boolean, result: AddResult?): AddResult? = result?.takeIf { held && it.tone == AddResult.Tone.WARN }

    /** Add's hint to TalkBack (iOS's VoiceOver hint, the same words). */
    fun addHint(editing: Boolean): String = if (editing) AddFlowCopy.SAVE_HINT else AddFlowCopy.ADD_HINT

    /** A More kind picked on its page: kept as it is when already chosen, else fresh. */
    fun pickMore(label: String, draft: SplitDraft): SplitDraft {
        val kind = moreKinds.first { it.first == label }.second
        return if (kind::class == draft::class) draft else kind
    }

    // ---- Who's in ----

    /** A tap on a person: in or out. Whoever paid stays in, and the last one in stays in (prototype: tap to leave out). */
    fun toggle(id: String, participants: Set<String>, payer: String): Set<String> = when {
        id == payer -> participants
        id in participants -> if (participants.size > 1) participants - id else participants
        else -> participants + id
    }

    /** A new payer is in the split. */
    fun withPayer(payer: String, participants: Set<String>): Set<String> = participants + payer

    fun status(id: String, payer: String, participants: Set<String>): String = when {
        id == payer -> AddFlowCopy.PAID
        id in participants -> AddFlowCopy.IN
        else -> AddFlowCopy.LEFT_OUT
    }

    fun firstName(name: String): String = name.trim().substringBefore(" ").ifEmpty { name }

    // ---- How it was split ----

    /** The finish line's last part and the page 2 buttons' second lines. */
    fun how(justMe: Boolean, draft: SplitDraft, inCount: Int, everyone: Int): String = when {
        justMe -> AddFlowCopy.HOW_JUST_ME
        draft is SplitDraft.Equal -> when {
            inCount <= 1 -> AddFlowCopy.HOW_ONLY_YOU
            inCount == everyone -> AddFlowCopy.HOW_EQUALLY
            else -> AddFlowCopy.howWays(inCount)
        }
        draft is SplitDraft.Exact -> AddFlowCopy.HOW_EXACT
        draft is SplitDraft.Shares -> AddFlowCopy.HOW_SHARES
        draft is SplitDraft.Percentage -> AddFlowCopy.HOW_PERCENT
        draft is SplitDraft.Adjustment -> AddFlowCopy.HOW_ADJUST
        draft is SplitDraft.Itemised -> AddFlowCopy.HOW_ITEMS
        else -> AddFlowCopy.HOW_PAYER_ONLY
    }

    /** The finish line: "split 4 ways" in place of "split equally" (it names the count, as the prototype's does). */
    fun finishHow(justMe: Boolean, draft: SplitDraft, inCount: Int): String =
        if (!justMe && draft is SplitDraft.Equal && inCount > 1) AddFlowCopy.howWays(inCount) else how(justMe, draft, inCount, inCount)

    /** Page 2's Split button's second line: "equally with 4" while the split is the equal one, else how it is split. */
    fun splitSub(draft: SplitDraft, inCount: Int, everyone: Int): String =
        if (draft is SplitDraft.Equal && inCount == everyone && inCount > 1) AddFlowCopy.equallyWith(inCount) else how(false, draft, inCount, everyone)

    /** Page 2's Add expense second line, with a group: who paid and how ("You paid, split equally"). */
    fun addSub(payerName: String, payerIsYou: Boolean, draft: SplitDraft, inCount: Int, everyone: Int): String =
        AddFlowCopy.addSub(if (payerIsYou) AddFlowCopy.YOU else firstName(payerName), how(false, draft, inCount, everyone))

    /** The finish's one line: core's amount, the category's name when there is one, how it was split. */
    fun finishParts(amount: String, category: String?, how: String): List<String> = listOfNotNull(amount, category, how)

    // ---- The result line ----

    /** What the expense does for you ([effect] core's, `ffiYourEffect`, [formatted] its absolute amount), or, while the
     *  split does not add up, how far off it is ([problem], core's live refusal; [money] core's formatter). */
    fun result(effect: Long?, formatted: String?, payerIsYou: Boolean, payerName: String, problem: Throwable?, money: (Long) -> String, currency: String): AddResult? {
        if (problem is CoreException.ExactSumMismatch) {
            return if (problem.got < problem.expected) AddResult(AddFlowCopy.LEFT_TO_SHARE, money(problem.expected - problem.got), AddResult.Tone.WARN)
            else AddResult(AddFlowCopy.TOO_MUCH_BY, money(problem.got - problem.expected), AddResult.Tone.WARN)
        }
        if (problem != null) return SplitWords.live(problem, currency)?.let { AddResult(it, null, AddResult.Tone.WARN) }
        if (effect == null) return null
        return when {
            effect > 0 -> AddResult(AddFlowCopy.GET_BACK, formatted, AddResult.Tone.GET)
            effect < 0 -> AddResult(if (payerIsYou) AddFlowCopy.NOTHING_CHANGES else AddFlowCopy.owe(firstName(payerName)), formatted, AddResult.Tone.OWE)
            else -> AddResult(AddFlowCopy.NOTHING_CHANGES, null, AddResult.Tone.PLAIN)
        }
    }

    // ---- When? ----

    /** The core choice for a pick ([day] for Pick a day). */
    fun whenChoice(pick: WhenPick, day: LocalDate?): WhenChoice = when (pick) {
        WhenPick.TODAY -> WhenChoice.Today
        WhenPick.YESTERDAY -> WhenChoice.Yesterday
        WhenPick.DAY -> {
            val d = requireNotNull(day) { "a picked day" }
            WhenChoice.Day(d.year, d.monthValue.toUByte(), d.dayOfMonth.toUByte())
        }
    }

    private fun offsetMinutes(zone: ZoneId, ms: Long): Int = zone.rules.getOffset(Instant.ofEpochMilli(ms)).totalSeconds / 60

    /** The expense's `timestampMs` for [choice] at [nowMs] in [zone], core's (`ffiWhenTimestamp`, decision 377): once with
     *  today's offset for both, then again with the zone's offset at the instant returned when it differs (a daylight
     *  saving change between the two days). Throws core's `WhenException` (a future day is never offered). */
    fun timestamp(choice: WhenChoice, nowMs: Long, zone: ZoneId): Long {
        val now = offsetMinutes(zone, nowMs)
        val first = ffiWhenTimestamp(choice, nowMs.toULong(), now, now).toLong()
        val target = offsetMinutes(zone, first)
        return if (target == now) first else ffiWhenTimestamp(choice, nowMs.toULong(), now, target).toLong()
    }

    /** The day picker offers today and the days before it, never a later one. */
    fun dayOffered(day: LocalDate, today: LocalDate): Boolean = !day.isAfter(today)

    /** A picked day on the When? line and the card's chip ("Tue, Nov 25" / "Nov 25"), in the app's locale. */
    fun dayLine(day: LocalDate, locale: java.util.Locale): String = DateTimeFormatter.ofPattern("EEE, MMM d", locale).format(day)

    fun dayChip(day: LocalDate, locale: java.util.Locale): String = DateTimeFormatter.ofPattern("MMM d", locale).format(day)

    /** An edit's read-only When? (decision 367: a revision carries no date): Today, Yesterday, else the day. */
    fun savedDay(ms: Long, nowMs: Long, zone: ZoneId, locale: java.util.Locale): String {
        val day = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return when (day) {
            today -> AddFlowCopy.TODAY
            today.minusDays(1) -> AddFlowCopy.YESTERDAY
            else -> dayLine(day, locale)
        }
    }

    /** The card chip's When? word. */
    fun whenChip(pick: WhenPick, day: LocalDate?, locale: java.util.Locale): String =
        if (pick == WhenPick.DAY && day != null) dayChip(day, locale) else pick.label

    // ---- Category ----

    val merchants: MerchantTable by lazy { ffiMerchantTableBundled() }

    /** Core's suggestion for [note] (decision 378), null for none or a blank note. */
    fun suggestion(note: String, tree: CategoryTree, table: MerchantTable = merchants): String? =
        if (note.isBlank()) null else runCatching { ffiSuggestCategoryForNote(tree, table, note) }.getOrNull()

    /** The two most recent categories beside it (core's, the suggestion left out). */
    fun recents(expenses: List<ProjectedExpenseOut>, tree: CategoryTree, suggestion: String?): List<String> =
        runCatching { ffiRecentCategories(expenses, tree, suggestion, 2u) }.getOrDefault(emptyList())

    /** The tiles page 2 shows: the suggestion, then the recents, at most three; a category picked from All categories
     *  that is not among them leads. */
    fun tiles(suggestion: String?, recents: List<String>, picked: String?): List<String> {
        val base = (listOfNotNull(suggestion) + recents).distinct().take(3)
        return if (picked != null && picked !in base) (listOf(picked) + base).take(3) else base
    }

    /** Page 2 arrives filled in: the suggestion is chosen unless the person chose one (decision 379: a plain Add saves
     *  it). */
    fun arriving(current: String?, picked: Boolean, suggestion: String?): String? = if (picked) current else suggestion

    /** A tile's tap: chosen, or cleared when it was the one chosen (no category). */
    fun tap(tile: String, current: String?): String? = if (tile == current) null else tile
}
