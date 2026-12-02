package com.vardrlabs.skipti

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vardrlabs.skipti.AddExpenseUi.SplitDraft
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import uniffi.skipti_core.CategoryTree
import uniffi.skipti_core.CoreException
import uniffi.skipti_core.ExpenseInput
import uniffi.skipti_core.LocaleTag
import uniffi.skipti_core.NamedGroupWire
import uniffi.skipti_core.ProjectedExpenseOut
import uniffi.skipti_core.SplitSpecInput
import uniffi.skipti_core.ffiCategoryTreeDefault
import uniffi.skipti_core.ffiMoneyParseTyped
import uniffi.skipti_core.ffiMoneyTypedDigits
import uniffi.skipti_core.ffiSplitCompute
import uniffi.skipti_core.ffiYourEffect
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.WeekFields
import kotlin.math.floor
import kotlin.math.roundToInt

/** D-183: the Add sheet's words (the founder's canvas); iOS's twin is
 *  `AddSheetCopy` in AddExpenseScreen.swift. */
object AddSheetCopy {
    const val HOW_MUCH = "How much?"
    const val WHAT_FOR = "What was it for?"
    /** D-249 (U10): the row and its choice page are the ledger (Just me or a group); was "Group". */
    const val LEDGER = "Ledger"
    // D-225 T7 (Design 11): the split card's labels and choice pages' titles, iOS's words.
    const val SPLIT = "Split"
    const val SPLIT_TYPE = "Split type"
    const val PAID_BY = "Paid by"

    /** D-225 T7 (A6, A8, the founder 2026-10-17): the four hints under the split, one table on both phones (iOS's
     *  AddSheetCopy carries the same four lines and both tests pin each to its kind). Kicker style; no dashes. */
    const val SHARES_HINT = "WEIGHTS, NOT AMOUNTS: 2 ADULTS + 1 CHILD AS 2:2:1"
    const val PAYER_ONLY_HINT = "One person paid, nobody owes: logged in the group"
    const val PERCENTAGE_HINT = "Percentages must add up to 100"
    const val ADJUSTMENT_HINT = "Equal split, plus or minus each adjustment"

    /** D-225 fix wave (M3): the hint a split kind shows under the split card; null for the kinds that need none
     *  (Equal, Exact, Itemised). The twin of iOS's `AddSheetCopy.hint(_:)`. */
    fun hint(kind: AddExpenseUi.SplitDraft): String? = when (kind) {
        is AddExpenseUi.SplitDraft.Percentage -> PERCENTAGE_HINT
        is AddExpenseUi.SplitDraft.Shares -> SHARES_HINT
        is AddExpenseUi.SplitDraft.Adjustment -> ADJUSTMENT_HINT
        AddExpenseUi.SplitDraft.PayerOnly -> PAYER_ONLY_HINT
        AddExpenseUi.SplitDraft.Equal, is AddExpenseUi.SplitDraft.Exact, is AddExpenseUi.SplitDraft.Itemised -> null
    }

    /** The live line under the split: what this expense does for you. */
    fun summary(effect: Long, formatted: String): String = when {
        effect > 0 -> "You’ll get back $formatted"
        effect < 0 -> "You’ll owe $formatted"
        else -> "Nothing changes for you"
    }

    /** Core's effect of the expense as it stands (ffiYourEffect), for you;
     *  null when core cannot say. */
    fun summary(expense: ExpenseInput, viewer: String, locale: LocaleTag = AppLocale.current): String? =
        runCatching {
            val e = ffiYourEffect(expense, viewer)
            summary(e.amountMinor, BalanceUi.moneyFormat(kotlin.math.abs(e.amountMinor), e.currencyCode, locale))
        }.getOrNull()
}

/** D-248 (U30.2, decisions 184 and 203): every amount a person types is read by core's typed parser
 *  (`ffiMoneyParseTyped`), given the phone's decimal mark: on a ',' phone one ',' and no '.' is the decimal mark (a
 *  decimal-comma keyboard can enter an amount) and "1.234" is refused as ambiguous; on a '.' phone any ',' is refused
 *  (an English "1,500" is never 1.500 KD). A field that still holds no amount says so in words, with an example in the
 *  phone's own mark, and every field starts from core's entry form in that mark ([digits]). The twin of iOS's
 *  `AmountEntry`. */
object AmountEntry {
    /** A typed amount refused in words (the save-error line shows [words]). */
    class Refusal(val words: String) : IllegalArgumentException(words) {
        override fun equals(other: Any?): Boolean = other is Refusal && other.words == words
        override fun hashCode(): Int = words.hashCode()
    }

    /** The amount field's hint (U29.4: drawn in `groundFaint` at full opacity). */
    const val HINT = "0"

    /** The phone's decimal mark: ',' where its locale writes one, else '.' (the two core's typed parser reads). */
    fun mark(locale: java.util.Locale = java.util.Locale.getDefault()): String =
        if (java.text.DecimalFormatSymbols.getInstance(locale).decimalSeparator == ',') "," else "."

    /** [minor] as a person types it on this phone: core's entry form in the phone's mark ("12,50" on a ',' phone,
     *  "1.005" KWD on a '.' one), which the typed parser reads back exactly. What Edit, Settle up's Another amount and
     *  Redistribute start from. Null for a currency core does not know. */
    fun digits(minor: Long, currency: String, locale: java.util.Locale = java.util.Locale.getDefault()): String? =
        runCatching { ffiMoneyTypedDigits(minor, currency, mark(locale)) }.getOrNull()

    /** An example amount in [currency]'s own decimals: core's entry form of 1,250 minor units in the phone's mark
     *  ("12.50"; "1250" in JPY; "1,250" in KWD on a ',' phone), built by core (review M3: never a mark swapped into a
     *  formatted string). Null for a currency core does not know (no example is made up). */
    fun example(currency: String, locale: java.util.Locale = java.util.Locale.getDefault()): String? =
        digits(1_250, currency, locale)

    fun likeWords(currency: String, locale: java.util.Locale = java.util.Locale.getDefault()): String =
        example(currency, locale)?.let { "Enter an amount like $it." } ?: "Enter an amount."

    /** U30.3: an exact row left blank at Save. */
    fun forPerson(name: String): String = "Enter an amount for $name."

    /** Core's minor units for [text] typed on this phone, or null while it is not an amount (the live lines). */
    fun minor(text: String, currency: String, locale: java.util.Locale = java.util.Locale.getDefault()): Long? =
        runCatching { ffiMoneyParseTyped(text, currency, mark(locale)) }.getOrNull()

    /** Save's read: core's minor units, or a [Refusal] in words. Too large keeps core's own error (SplitWords' words). */
    fun parse(text: String, currency: String, locale: java.util.Locale = java.util.Locale.getDefault()): Long =
        try {
            ffiMoneyParseTyped(text, currency, mark(locale))
        } catch (e: CoreException.Overflow) {
            throw e
        } catch (e: CoreException) {
            throw Refusal(likeWords(currency, locale))
        }

    fun isBlank(text: String?): Boolean = (text ?: "").isBlank()
}

/** D-248 (U29.3): when Add expense's amount takes the keyboard: a new expense, the first time its page shows (not back
 *  from a choice page, not after a save error), never on Edit. The twin of iOS's `AmountFocus`. */
object AmountFocus {
    fun focusesOnOpen(editing: Boolean, already: Boolean): Boolean = !editing && !already
}

/** D-184: why a split cannot be saved, in words, with core's amounts. A
 *  tester read "expected=3000000, got=2500000" (uniffi's message, in minor
 *  units) when four exact amounts came to ₹25,000 of ₹30,000. iOS's twin is
 *  `SplitWords` in AddExpenseScreen.swift. */
object SplitWords {
    /** The words for a split core refused; null for an error that is not
     *  about the split. */
    fun message(e: CoreException, currency: String, locale: LocaleTag = AppLocale.current): String? {
        fun money(minor: Long) = BalanceUi.moneyFormat(minor, currency, locale)
        return when (e) {
            is CoreException.ExactSumMismatch -> sums("amounts", e.expected, e.got, ::money)
            is CoreException.TotalMismatch -> sums("items", e.expected, e.got, ::money)
            is CoreException.PercentMismatch ->
                "The percentages add up to ${percent(e.gotBps)}. They need to make 100%."
            is CoreException.EmptyParticipants -> "Choose at least one person to split with."
            is CoreException.DuplicateParticipant -> "Someone is in this split twice."
            is CoreException.UnknownParticipant -> "Someone in this split is not in the group."
            is CoreException.NonPositiveWeight -> "Every share and percentage needs to be more than zero."
            is CoreException.NegativeTotal -> "The amount cannot be below zero."
            is CoreException.DeltasExceedTotal -> "The adjustments come to more than the whole expense."
            is CoreException.LineAmountNonPositive -> "Every item needs an amount above zero."
            is CoreException.EmptyLineAssignment -> "Every item needs at least one person."
            is CoreException.Overflow -> "That amount is too large."
            else -> null
        }
    }

    /** The words while the split does not add up yet, for the live line;
     *  null for anything else (those wait for Save). */
    fun live(e: Throwable, currency: String, locale: LocaleTag = AppLocale.current): String? = when (e) {
        is CoreException.ExactSumMismatch, is CoreException.TotalMismatch,
        is CoreException.PercentMismatch -> message(e as CoreException, currency, locale)
        else -> null
    }

    private fun sums(what: String, expected: Long, got: Long, money: (Long) -> String): String =
        if (got < expected) {
            "The $what add up to ${money(got)} of ${money(expected)}. " +
                "${money(expected - got)} is still to assign."
        } else {
            "The $what add up to ${money(got)}, ${money(got - expected)} more than " +
                "the ${money(expected)} spent."
        }

    /** Basis points as a percentage: 9000 -> "90%", 9050 -> "90.5%". Whole
     *  numbers only; no float (ADR-0002). */
    fun percent(bps: ULong): String {
        val whole = bps / 100u
        val rest = (bps % 100u).toInt()
        return when {
            rest == 0 -> "$whole%"
            rest % 10 == 0 -> "$whole.${rest / 10}%"
            else -> "$whole.${rest.toString().padStart(2, '0')}%"
        }
    }
}

/** D-225 (Design 11), D-249 (U10): the Ledger row on Add and Edit expense, Just me first, then the groups this phone can
 *  add to. A new expense with a group to choose gets a chooser (a value with a chevron, opening the Ledger page); Just me
 *  alone, or any edit (an edit stays in its own ledger, D-143, decision 191), shows it as a plain value. There is always a
 *  row: Just me takes an expense when no group can (the two "belong to a group" lines went). The twin of iOS's
 *  `AddExpenseRows`. */
object AddExpenseRows {
    enum class LedgerRow { CHOOSER, PLAIN }

    fun ledgerRow(editing: Boolean, writableCount: Int): LedgerRow =
        if (!editing && writableCount > 0) LedgerRow.CHOOSER else LedgerRow.PLAIN

    /** The ledger a new expense opens on: Just me when no group can take it, or when Add was opened from Your spending;
     *  otherwise the group shown (GUARANTEES #2: the default path for people with groups is unchanged). */
    fun startsOnJustMe(fromSpending: Boolean, writableCount: Int): Boolean = fromSpending || writableCount == 0

    /** Just me has nothing to split: the Split section, the kind's hint, the itemised cards and the summary line are not
     *  drawn; "Only you. Nothing to split." is. */
    fun showsSplit(justMe: Boolean): Boolean = !justMe

    /** D-249 fix wave (I1): what a re-created form (process death, a large-screen rotation, a theme switch) holds. */
    data class Reload(val group: NamedGroupWire?, val resetPeople: Boolean)

    /** D-249 fix wave (I1): the group a re-created form is on: the one chosen ([chosenId], saved with the form), else
     *  [fallback] (the group shown). Its people are kept only when [payer] and every one of [participants] are its
     *  members; otherwise (the chosen group is gone, or the saved people are another group's) they start again as a new
     *  choice of that group does: you paying, everyone in. */
    fun reload(chosenId: String?, groups: List<NamedGroupWire>, fallback: NamedGroupWire?, payer: String, participants: Set<String>): Reload {
        val group = groups.firstOrNull { it.group.id == chosenId } ?: fallback ?: return Reload(null, resetPeople = false)
        val members = group.group.members.toSet()
        val kept = payer in members && participants.isNotEmpty() && members.containsAll(participants)
        return Reload(group, resetPeople = !kept)
    }
}

/**
 * Computed data for the add-expense screen: the pure save path the JVM
 * tests drive against the REAL core, exactly like BalanceUi/ExpenseListUi.
 * No arithmetic happens here or in the composable: the decimal STRING goes
 * to core (ffiMoneyParseTyped, D-248's `AmountEntry`), the split goes to core (ffiSplitCompute),
 * and the record persists through the vault loop. A float never enters.
 */
object AddExpenseUi {
    /** D-235 round 3: core refuses free text past 1,000 characters (its write and ingest paths), so the note field takes
     *  no more: typing or pasting past it keeps the first 1,000. The twin of iOS's field. No copy says so. */
    const val NOTE_MAX_CHARS = LedgerStore.TEXT_MAX_CHARS

    /** Counted as core counts (code points), and cut at the last whole character (grapheme cluster) that fits, as
     *  iOS's field does: never a lone surrogate, never half an emoji. */
    fun capNote(text: String): String {
        if (LedgerStore.textChars(text) <= NOTE_MAX_CHARS) return text
        val limit = text.offsetByCodePoints(0, NOTE_MAX_CHARS)
        val characters = java.text.BreakIterator.getCharacterInstance().apply { setText(text) }
        val end = characters.preceding(limit + 1).takeIf { it != java.text.BreakIterator.DONE } ?: 0
        return text.substring(0, end)
    }

    val promotedCurrencies =
        listOf("INR", "USD", "EUR", "GBP", "JPY", "AED", "SGD", "AUD", "CAD")

    /**
     * uniffi 0.32's generated `message` getter prefixes the payload with the
     * field name ("v1=amount must be…"); the user gets the payload. Blank
     * messages (Overflow, EmptyParticipants) degrade to the variant name,
     * never an empty error line.
     */
    /** D-184: the draft the live line computes, where an exact amount not
     *  typed yet counts as zero. Only the live line uses it. */
    fun liveDraft(draft: SplitDraft, participants: Set<String>): SplitDraft = when (draft) {
        is SplitDraft.Exact -> SplitDraft.Exact(
            participants.associateWith { id -> draft.amounts[id]?.takeIf { it.isNotBlank() } ?: "0" },
        )
        // D-267 fix wave (decision 387 (10), iOS's `blanksAsZero`): a Percent row left blank is none here, so core's
        // PercentMismatch holds Add with its own problem line; Save still wants a whole number in each row.
        is SplitDraft.Percentage -> SplitDraft.Percentage(
            participants.associateWith { id -> draft.percents[id]?.takeIf { it.isNotBlank() } ?: "0" },
        )
        else -> draft
    }

    fun humanError(e: CoreException): String =
        (e.message ?: "").replace(Regex("^v1="), "")
            .ifBlank { e::class.simpleName ?: "could not save this expense" }


    /**
     * The split draft: what the FORM collects, per §5.4's table. Amounts are
     * decimal STRINGS until core parses them; percentages and weights are
     * whole-number STRINGS (iOS's rule: a non-integer percent is refused;
     * core takes basis points, and 12.5% has no integer basis-point value
     * without float maths, which never happens here).
     */
    @Serializable
    sealed class SplitDraft {
        abstract val label: String

        @Serializable
        object Equal : SplitDraft() {
            override val label = "Equal"
        }

        @Serializable
        data class Exact(val amounts: Map<String, String> = emptyMap()) : SplitDraft() {
            override val label = "Exact"
        }

        @Serializable
        data class Percentage(val percents: Map<String, String> = emptyMap()) : SplitDraft() {
            override val label = "Percentage"
        }

        @Serializable
        data class Shares(val weights: Map<String, String> = emptyMap()) : SplitDraft() {
            override val label = "Shares"
        }

        @Serializable
        data class Adjustment(val deltas: Map<String, String> = emptyMap()) : SplitDraft() {
            override val label = "Adjustment"
        }

        @Serializable
        data class Itemised(
            val lines: List<LineDraft> = emptyList(),
            val tax: String = "",
            val tip: String = "",
        ) : SplitDraft() {
            override val label = "Itemised"
        }

        @Serializable
        data class LineDraft(val amount: String = "", val who: Set<String> = emptySet())

        @Serializable
        object PayerOnly : SplitDraft() {
            override val label = "Payer only"
        }
    }

    /** D-225 T7: the kind a Split type choice names, fresh (its entries empty); the choice page's options are
     *  [allKinds]' labels in §5.4's order, iOS's `SplitKind.allCases`. */
    fun kind(label: String): SplitDraft = allKinds.first { it.label == label }

    val allKinds: List<SplitDraft> = listOf(
        SplitDraft.Equal,
        SplitDraft.Exact(),
        SplitDraft.Percentage(),
        SplitDraft.Shares(),
        SplitDraft.Adjustment(),
        SplitDraft.Itemised(),
        SplitDraft.PayerOnly,
    )

    /**
     * The spec builder: iOS's buildSpec, one-to-one. Every refusal here is
     * either CORE's (surfaced as CoreException) or the shell's own rule that
     * iOS also owns (whole-number percents). No arithmetic happens in this
     * file: minor units come from ffiMoneyParseTyped (`AmountEntry`), bps are integer
     * percents × 100, and the actual SPLIT is ffiSplitCompute's job.
     * D-248 (U30.3): tax, tip, an adjustment and an item's amount left blank are 0 (an item at 0 gets core's "Every item
     * needs an amount above zero."); an exact row left blank is named ("Enter an amount for Rahul.", [name] gives the
     * row's name); anything typed that is not an amount gets `AmountEntry`'s words, never core's raw error. The live
     * line's blanks are [liveDraft]'s.
     */
    fun buildSpec(
        draft: SplitDraft,
        roster: List<String>,
        currency: String,
        payer: String,
        name: (String) -> String = { it },
        locale: java.util.Locale = java.util.Locale.getDefault(),
    ): SplitSpecInput {
        fun optional(text: String?): Long = if (AmountEntry.isBlank(text)) 0 else AmountEntry.parse(text ?: "", currency, locale)
        fun required(text: String?, id: String): Long {
            if (AmountEntry.isBlank(text)) throw AmountEntry.Refusal(AmountEntry.forPerson(name(id)))
            return AmountEntry.parse(text ?: "", currency, locale)
        }

        return when (draft) {
            is SplitDraft.Equal -> SplitSpecInput.Equal

            is SplitDraft.Exact -> SplitSpecInput.Exact(
                entries = roster.map { id ->
                    uniffi.skipti_core.IdAmount(id = id, amountMinor = required(draft.amounts[id], id))
                },
            )

            is SplitDraft.Percentage -> SplitSpecInput.Percentage(
                entries = roster.map { id ->
                    val text = draft.percents[id] ?: ""
                    val percent = text.toIntOrNull()?.takeIf { it >= 0 }
                        ?: throw IllegalArgumentException(
                            "percentage must be a whole number of percent",
                        )
                    uniffi.skipti_core.IdBps(id = id, bps = (percent * 100L).toULong())
                },
            )

            is SplitDraft.Shares -> SplitSpecInput.Shares(
                entries = roster.map { id ->
                    uniffi.skipti_core.IdWeight(
                        id = id,
                        weight = (draft.weights[id] ?: "0").toULongOrNull() ?: 0uL,
                    )
                },
            )

            is SplitDraft.Adjustment -> SplitSpecInput.Adjustment(
                entries = roster.map { id ->
                    uniffi.skipti_core.IdAmount(id = id, amountMinor = optional(draft.deltas[id]))
                },
            )

            is SplitDraft.Itemised -> SplitSpecInput.Itemised(
                lines = draft.lines.map {
                    uniffi.skipti_core.LineInput(
                        amountMinor = optional(it.amount),
                        participants = it.who.sorted(),
                    )
                },
                taxMinor = optional(draft.tax),
                tipMinor = optional(draft.tip),
            )

            is SplitDraft.PayerOnly -> SplitSpecInput.PayerOnly(payer = payer)
        }
    }

    /**
     * The whole save path, headless-testable: parse → refuse-zero → compute
     * → build the record. THROWS on every invalid input; the caller decides
     * how to render it. Nothing is written here: the caller writes only
     * after this returns.
     */
    fun buildExpense(
        amountText: String,
        currency: String,
        note: String,
        category: String?,
        participants: Set<String>,
        draft: SplitDraft,
        payer: String,
        groupId: String,
        nowMs: Long = System.currentTimeMillis(),
        /** D-141: §5.7's "added by", the participant id of whoever adds it. */
        addedBy: String? = null,
        /** D-248 (U30.3): a member's name, for an exact row left blank ("Enter an amount for Rahul."). */
        name: (String) -> String = { it },
    ): ExpenseDTO {
        val total = AmountEntry.parse(amountText, currency)
        require(total > 0) { "the amount must be positive" }
        require(participants.isNotEmpty()) { "at least one member shares this expense" }
        val roster = participants.sorted()
        // Split types are core's full enum (D-42); shares are COMPUTED by
        // core: the shell never divides.
        val computed = ffiSplitCompute(total, currency, roster, buildSpec(draft, roster, currency, payer, name))
        // D-136: the payer and the group are the person's choice on the screen.
        // This used to call loadGroupsOrSeed(), so the first saved expense on a
        // fresh install wrote the fixture "Goa Trip", paid by the fixture Ada.
        return ExpenseDTO(
            payer = payer,
            paidMinor = total,
            currencyCode = currency,
            group = groupId,
            conversion = null,
            shares = computed.map { ExpenseDTO.ShareDTO(id = it.id, amountMinor = it.minorUnits) },
            note = note.ifEmpty { null },
            timestampMs = nowMs,
            category = category,
            addedBy = addedBy,
        )
    }
}

/** The split draft survives rotation and process death through the JSON
 *  saver: kotlinx handles the sealed hierarchy (D-112). */
private val splitDraftSaver = Saver<AddExpenseUi.SplitDraft, String>(
    save = { Json.encodeToString(AddExpenseUi.SplitDraft.serializer(), it) },
    restore = { Json.decodeFromString(AddExpenseUi.SplitDraft.serializer(), it) },
)

/**
 * §5.3/§5.4's add-expense screen: port of ios/Skipti/App/AddExpenseScreen.swift,
 * ALL SEVEN split types (§5.4's table; the equal-split-only interim from
 * D-110 is gone). Amounts enter as decimal STRINGS and become integer minor
 * units through ffiMoneyParseTyped (D-248), never through a float (ADR-0002), the
 * same rule that keeps ffiMoneyFormat on the render side.
 */
/** D-235 (H1): a save button's latch. [begin] is called in the tap itself, before any work is launched: true, and the
 *  latch is held, unless a save is already running. A failed save lets go ([release]); a successful one keeps it (the
 *  screen closes). Compose state, so the button reads [busy] and redraws; memory only. The twin of what iOS gets for free
 *  (its save runs on the main actor before the next tap is handled). */
class SaveLatch {
    var busy by mutableStateOf(false)
        private set

    fun begin(): Boolean {
        if (busy) return false
        busy = true
        return true
    }

    /** The save failed (or finished on a screen that stays): the button may be used again. */
    fun release() {
        busy = false
    }
}

/** D-267: what the finish shows, kept with the form (its line's parts and the note line), joined for the saver. */
private const val FINISH_JOIN = "\u0000"

/**
 * D-267 (decisions 357 to 360): Add expense in three calm pages and a finish, the approved prototype. Page 1 is the
 * amount on the phone's number pad and what it was for (Next; a new expense needs a note), page 2 the details arriving
 * filled in (the category core suggests from the note with two recents, When?, the ledger by today's rule, Split and Add
 * expense), page 3 the split alone (Paid by, Equal / Exact / Shares / More, Who's in, the result line, Add expense held
 * until the split adds up). Just me ends on page 2. A new expense ends on the finish (the done check drawing itself,
 * "Added", one line, Go to Balance and Add another); an edit opens on its last page filled in, keeps its ledger and its
 * date (decisions 191, 367), and saves and closes with the toast as before. The step model is [AddFlow]; the words
 * [AddFlowCopy]; the measures [AddFlowLook]. Every amount is core's: typed amounts read by core's typed parser
 * ([AmountEntry]), the split computed by core, every amount drawn formatted by core, every write checked by core first.
 */
@Composable
fun AddExpenseScreen(
    vaultPath: String,
    onSaved: () -> Unit = {},
    /** D-143: the id of a stored expense to EDIT instead of adding one. The
     *  form opens filled in, in the expense's own group, and saving writes one
     *  revision holding only what changed (`ExpenseEditingUi.revision`). */
    editingId: String? = null,
    onBack: (() -> Unit)? = null,
    /** D-249: Add opened from Your spending starts on Just me. */
    startOnJustMe: Boolean = false,
    /** D-267: a new expense was saved (the finish shows; Go to Balance is [onSaved]). */
    onAdded: () -> Unit = {},
) {
    val dark = isSystemInDarkTheme()
    val scope = rememberCoroutineScope()
    val reduce = rememberMotionState().reduce
    val editingMode = editingId != null
    val cancel: () -> Unit = { onBack?.invoke() }

    var amountText by rememberSaveable { mutableStateOf("") }
    // D-165: a fresh form starts in the default currency; a group's own
    // settlement currency replaces it once the group loads.
    var currency by rememberSaveable { mutableStateOf(DefaultCurrency.current) }
    var note by rememberSaveable { mutableStateOf("") }
    var selectedCategory by rememberSaveable { mutableStateOf<String?>(null) }
    /** D-267: the person chose the category (a tile or All categories): page 2 no longer fills it from the note. */
    var categoryPicked by rememberSaveable { mutableStateOf(false) }
    /** D-181: the first of the two steps on All categories (null: follow the chosen leaf's). */
    var categoryParent by rememberSaveable { mutableStateOf<String?>(null) }
    /** D-267: core's suggestion for the note as it was when page 2 was last opened. */
    var suggestion by rememberSaveable { mutableStateOf<String?>(null) }
    // D-136: the selected group's people and who paid. No fixture people.
    var participants by rememberSaveable { mutableStateOf(emptySet<String>()) }
    var payer by rememberSaveable { mutableStateOf("") }
    var named by remember { mutableStateOf<NamedGroupWire?>(null) }
    /** D-249 fix wave (I1): the chosen group's id, saved with the form (the group object is read again on a reload). */
    var chosenGroupId by rememberSaveable { mutableStateOf<String?>(null) }
    var groupLoaded by remember { mutableStateOf(false) }
    var groups by remember { mutableStateOf<List<NamedGroupWire>>(emptyList()) }
    /** D-249 (U10): the expense goes to Just me (no group, you paid, the whole is yours); decided once per form. */
    var justMe by rememberSaveable { mutableStateOf(false) }
    var ledgerDecided by rememberSaveable { mutableStateOf(false) }
    /** Decision 193: each group's create identity (core's projection), for the ledger rows' "Since {Month Year}". */
    var ledgerCreated by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var myName by remember { mutableStateOf<String?>(null) }
    var myAvatar by remember { mutableStateOf<Avatar>(Avatar.None) }
    /** D-267: the projected expenses, for page 2's recent categories (core picks them). */
    var recentPool by remember { mutableStateOf<List<ProjectedExpenseOut>>(emptyList()) }
    var listingCurrencies by rememberSaveable { mutableStateOf(false) }
    // The pushed pages a row opens, by name: "category", "subcategory", "more", "day"; null while none is open.
    var choosing by rememberSaveable { mutableStateOf<String?>(null) }
    var thenSubcategory by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var saved by rememberSaveable { mutableStateOf(false) }
    // D-235 (H1): held from the tap until the save fails (a success closes the sheet), so a double tap saves once.
    val saving = remember { SaveLatch() }
    var editing by remember { mutableStateOf<ProjectedExpenseOut?>(null) }
    var prefilled by rememberSaveable { mutableStateOf(false) }

    // D-267: the step model's state. The page (null while an edit loads), Next's nudge and its shake count, When?, the
    // inline ledger list and new group, the payer chips, the finish, and the round (Add another starts a new one).
    var stepName by rememberSaveable { mutableStateOf<String?>(if (editingMode) null else AddStep.AMOUNT.name) }
    val step = stepName?.let { AddStep.valueOf(it) }
    var nudged by rememberSaveable { mutableStateOf(false) }
    var shakes by rememberSaveable { mutableStateOf(0) }
    var whenPickName by rememberSaveable { mutableStateOf(WhenPick.TODAY.name) }
    val whenPick = WhenPick.valueOf(whenPickName)
    var pickedDayText by rememberSaveable { mutableStateOf<String?>(null) }
    val pickedDay = pickedDayText?.let { LocalDate.parse(it) }
    var ledgerOpen by rememberSaveable { mutableStateOf(false) }
    var newGroupOpen by rememberSaveable { mutableStateOf(false) }
    var newGroupName by rememberSaveable { mutableStateOf("") }
    var yourName by rememberSaveable { mutableStateOf("") }
    var creatingGroup by remember { mutableStateOf(false) }
    var payerOpen by rememberSaveable { mutableStateOf(false) }
    var finishText by rememberSaveable { mutableStateOf<String?>(null) }
    var round by rememberSaveable { mutableStateOf(0) }
    /** D-267: the one motion moment's trips (each Next from page 1 is one) and its two ends. */
    var trips by rememberSaveable { mutableStateOf(0) }
    var travelFrom by remember { mutableStateOf<Rect?>(null) }
    var travelTo by remember { mutableStateOf<Rect?>(null) }
    var hostCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    /** D-267 fix wave: when the page last changed (uptime ms), for the bar's settle rule. */
    var pageChangedAt by remember { mutableStateOf(0L) }

    // D-248 (U29.3): the amount takes the keyboard when a NEW expense opens (never on Edit), once per round.
    val amountFocus = remember { FocusRequester() }
    val noteFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    var focusedOnce by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(round) {
        if (AmountFocus.focusesOnOpen(editing = editingMode, already = focusedOnce)) {
            focusedOnce = true
            runCatching { amountFocus.requestFocus() }
            keyboard?.show()
        }
    }

    // The split draft survives rotation and process death through the JSON saver (kotlinx handles the sealed hierarchy).
    var draft by rememberSaveable(stateSaver = splitDraftSaver) {
        mutableStateOf<SplitDraft>(SplitDraft.Equal)
    }

    // §8.1's leaves, re-fetched per composition: cheap, and the tree is small.
    val tree = rememberCategoryTree()
    // D-136: the selected group. You pay and everyone takes part by default.
    LaunchedEffect(vaultPath, editingId) {
        // D-267: the projected expenses, for the recent categories (both modes).
        recentPool = withContext(Dispatchers.IO) {
            runCatching { LedgerStore(vaultPath).projectedExpenses().expenses }.getOrDefault(emptyList())
        }
        // D-143: an edit opens in the expense's OWN group, filled in once.
        if (editingId != null) {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val store = LedgerStore(vaultPath)
                    val found = store.projectedExpenses().expenses
                        .firstOrNull { it.id == editingId && !it.deleted }
                    val own = found?.let { e ->
                        store.namedGroups().firstOrNull { it.group.id == e.expense.group }
                    }
                    val me = runCatching { store.loadSelf()?.name }.getOrNull() to runCatching { store.loadAvatar() }.getOrDefault(Avatar.None)
                    val created = runCatching { store.projectGroups().groups.associate { it.group.id to it.created } }.getOrDefault(emptyMap())
                    Triple(found, own, me) to created
                }
            }
            loaded.fold(
                onSuccess = { (read, created) ->
                    val (found, own, me) = read
                    editing = found
                    named = own
                    // D-267: the ledger section shows the expense's own ledger (decision 191: an edit never moves it).
                    groups = listOfNotNull(own)
                    ledgerCreated = created
                    myName = me.first
                    myAvatar = me.second
                    // D-249: a Just me expense edits as Just me (decision 191: it never moves ledgers).
                    justMe = found != null && found.expense.group == null
                    if (found == null) {
                        error = "This expense is not in your ledger."
                    } else if (!prefilled) {
                        runCatching { ExpenseEditingUi.prefill(found) }.fold(
                            onSuccess = { form ->
                                amountText = form.amountText
                                currency = form.currency
                                note = form.note
                                selectedCategory = form.category
                                categoryPicked = true
                                payer = form.payer
                                participants = form.participants
                                draft = form.draft
                                prefilled = true
                            },
                            onFailure = { error = it.message ?: it.toString() },
                        )
                    }
                    // D-267: an edit opens on its last page, everything filled in.
                    if (stepName == null) stepName = AddFlow.opening(editing = true, justMe = justMe).name
                },
                onFailure = {
                    error = it.message ?: it.toString()
                    if (stepName == null) stepName = AddStep.AMOUNT.name
                },
            )
            groupLoaded = true
            return@LaunchedEffect
        }
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val store = LedgerStore(vaultPath)
                // D-249 fix wave (M5): read here, set on the main thread below (Compose state is never written off it).
                val me = runCatching { store.loadSelf()?.name }.getOrNull() to runCatching { store.loadAvatar() }.getOrDefault(Avatar.None)
                me to try {
                    // D-183: the form can file it under any group. D-210: not a read-only copy, which takes nothing new.
                    val copies = store.readOnlyChecked().keys
                    val all = store.namedGroups()
                    val open = all.filter { it.group.id !in copies }
                    val shown = store.currentGroup()
                    val created = runCatching { store.projectGroups().groups.associate { it.group.id to it.created } }.getOrDefault(emptyMap())
                    Triple(shown?.let { s -> open.firstOrNull { it.group.id == s.group.id } } ?: open.firstOrNull(), open, created)
                } catch (_: NeedsYourNameException) {
                    // D-249: a group waits on your name; Just me does not.
                    Triple(null, emptyList<NamedGroupWire>(), emptyMap())
                }
            }
        }
        result.fold(
            onSuccess = { (me, read) ->
                val (current, all, created) = read
                myName = me.first
                myAvatar = me.second
                groups = all
                ledgerCreated = created
                // Filled in once: coming back from a choice page or a rotation keeps the ledger, people and currency.
                if (!ledgerDecided) {
                    ledgerDecided = true
                    // D-249: Just me with no group to take it, or from Your spending (the read-only case, silently).
                    if (AddExpenseRows.startsOnJustMe(fromSpending = startOnJustMe, writableCount = all.size)) {
                        justMe = true
                    } else if (current != null) {
                        named = current
                        chosenGroupId = current.group.id
                        payer = current.selfId
                        if (participants.isEmpty()) participants = current.group.members.toSet()
                        if (amountText.isEmpty()) currency = current.group.settlementCurrency
                    }
                } else if (!justMe && named == null) {
                    // D-249 fix wave (I1): a re-created form finds its chosen group again by its saved id; people that
                    // are not that group's start again (never one group's people under another's expense).
                    val reload = AddExpenseRows.reload(chosenGroupId, all, current, payer, participants)
                    reload.group?.let { g ->
                        named = g
                        chosenGroupId = g.group.id
                        if (reload.resetPeople) {
                            payer = g.selfId
                            participants = g.group.members.toSet()
                            draft = AddFlow.freshKind(draft, participants)
                            if (amountText.isEmpty()) currency = g.group.settlementCurrency
                        }
                    }
                }
            },
            onFailure = { error = it.message?.takeIf { m -> m.isNotBlank() } ?: it.toString() },
        )
        groupLoaded = true
    }
    val members = named?.let { group ->
        group.members.map { it.id to LedgerStore.label(it.id, group) }
    } ?: emptyList()
    /** D-248 (U30.3): a member's name, for an exact row left blank at Save. */
    val nameOf: (String) -> String = { id -> members.firstOrNull { it.first == id }?.second ?: "" }

    /** D-183: another group: its people, you paying, everyone in, and its currency unless one was picked. */
    fun choose(next: NamedGroupWire) {
        if (!justMe && next.group.id == named?.group?.id) return
        val previousCurrency = if (justMe) DefaultCurrency.current else named?.group?.settlementCurrency
        justMe = false
        named = next
        chosenGroupId = next.group.id
        payer = next.selfId
        participants = next.group.members.toSet()
        draft = AddFlow.freshKind(draft, participants)
        if (amountText.isEmpty() || currency == previousCurrency) currency = next.group.settlementCurrency
    }

    /** D-249: Just me (no people, the default currency unless one was picked) or a group ([choose]). */
    fun chooseLedger(choice: LedgerChoice) {
        when (choice) {
            LedgerChoice.JustMe -> {
                if (justMe) return
                val previousCurrency = named?.group?.settlementCurrency
                justMe = true
                named = null
                chosenGroupId = null
                payer = ""
                participants = emptySet()
                if (amountText.isEmpty() || currency == previousCurrency) currency = DefaultCurrency.current
            }
            is LedgerChoice.Group -> groups.firstOrNull { it.group.id == choice.id }?.let { choose(it) }
        }
    }

    // Core's split as it stands (null while it cannot be computed), and core's live refusal while it does not add up
    // (an exact amount not typed yet counts as nothing here; Save still wants each one).
    val built = named?.let { g ->
        runCatching {
            AddExpenseUi.buildExpense(amountText, currency, note, selectedCategory, participants, draft, payer, g.group.id, name = nameOf)
        }
    }
    val liveProblem = named?.let { g ->
        runCatching {
            AddExpenseUi.buildExpense(
                amountText, currency, note, selectedCategory, participants,
                AddExpenseUi.liveDraft(draft, participants), payer, g.group.id,
            )
        }.exceptionOrNull()
    }
    val amountMinor = AmountEntry.minor(amountText, currency)
    val amountReady = (amountMinor ?: 0) > 0
    val held = !justMe && AddFlow.addHeld(liveProblem)
    val canAdd = amountReady && !saved && !saving.busy && (named != null || justMe) && !held

    fun goTo(next: AddStep) {
        if (step == AddStep.AMOUNT) {
            focusManager.clearFocus()
            keyboard?.hide()
        }
        pageChangedAt = SystemClock.uptimeMillis()
        stepName = next.name
    }

    /** D-267 fix wave: the bar's actions take a tap only once the page change has settled ([AddFlow.takesTap]). */
    fun settled(action: () -> Unit) {
        if (AddFlow.takesTap(SystemClock.uptimeMillis() - pageChangedAt)) action()
    }

    fun back() {
        val previous = step?.let { AddFlow.back(it) }
        if (previous != null) goTo(previous) else onBack?.invoke()
    }

    /** D-267: Next on page 1 ([AddFlow.next]): page 2 arrives filled in from the note, or the field nudges. */
    fun next() {
        when (AddFlow.next(amountReady, note, editingMode)) {
            NextResult.HELD -> Unit
            NextResult.NUDGE -> {
                nudged = true
                shakes++
                runCatching { noteFocus.requestFocus() }
            }
            NextResult.GO -> {
                suggestion = AddFlow.suggestion(note, tree)
                selectedCategory = AddFlow.arriving(selectedCategory, categoryPicked, suggestion)
                trips++
                goTo(AddStep.DETAILS)
            }
        }
    }

    fun save() {
        if (saved || !saving.begin()) return
        error = null
        val pick = whenPick
        val day = pickedDay
        scope.launch {
            var paid: Pair<Long, String>? = null
            val result = withContext(Dispatchers.IO) {
                try {
                    // D-267 (decisions 367, 377): a new expense's When? is its timestampMs, core's for the pick; an edit
                    // keeps the creation's date (a revision carries none).
                    // D-267 fix wave: only a new expense asks core for its time; an edit's revision carries none, so an
                    // edit never computes one (nor fails on one).
                    val whenMs = if (editing == null) AddFlow.timestamp(AddFlow.whenChoice(pick, day), System.currentTimeMillis(), ZoneId.systemDefault()) else System.currentTimeMillis()
                    if (justMe) {
                        // D-249 (U10): a Just me expense, new or edited: you paid and the whole is yours, no group (the
                        // personal scope). The store runs core's `ffiCheckExpense` and the note bound before anything is
                        // written (decisions 103, 112).
                        val total = AmountEntry.parse(amountText, currency)
                        require(total > 0) { "the amount must be positive" }
                        val store = LedgerStore(vaultPath)
                        val me = store.ensureSelf()
                        val target = editing
                        if (target != null) {
                            ExpenseEditingUi.revision(
                                editing = target,
                                money = JustMeExpense.money(target.expense.payer, total, currency),
                                note = note,
                                category = selectedCategory,
                                editor = me.id,
                            )?.let { store.reviseExpense(it) }
                        } else {
                            store.appendExpense(JustMeExpense.dto(me.id, total, currency, note.ifEmpty { null }, selectedCategory, nowMs = whenMs))
                        }
                        CloudSync.ledgerChanged(vaultPath)
                        paid = total to currency
                        return@withContext null
                    }
                    val group = named
                        ?: throw IllegalStateException("Create a group first.")
                    val expense = AddExpenseUi.buildExpense(
                        amountText = amountText,
                        currency = currency,
                        note = note,
                        category = selectedCategory,
                        participants = participants,
                        draft = draft,
                        payer = payer,
                        groupId = group.group.id,
                        nowMs = whenMs,
                        addedBy = group.selfId,
                        name = nameOf,
                    )
                    val target = editing
                    if (target != null) {
                        // D-143: ONE revision with only what changed, or nothing when nothing did; the date and the
                        // group stay the creation's.
                        ExpenseEditingUi.revision(
                            editing = target,
                            money = expense.toInput(),
                            note = note,
                            category = selectedCategory,
                            editor = group.selfId,
                        )?.let { LedgerStore(vaultPath).reviseExpense(it) }
                    } else {
                        LedgerStore(vaultPath).appendExpense(expense)
                    }
                    // §10.3: the ledger saved locally FIRST; the sync attempt is fire-and-forget.
                    CloudSync.ledgerChanged(vaultPath)
                    paid = expense.paidMinor to expense.currencyCode
                    null
                } catch (e: AmountEntry.Refusal) {
                    e.words
                } catch (e: CoreException) {
                    SplitWords.message(e, currency) ?: AddExpenseUi.humanError(e)
                } catch (e: Exception) {
                    e.message?.takeIf { it.isNotBlank() } ?: e.toString()
                }
            }
            if (result == null) {
                saved = true
                if (editingId != null) {
                    // D-224 (Design 7, 8; GUARANTEES #2): an edit's toast, posted and forgotten, then the form closes.
                    paid?.let { (minor, code) -> DoneCenter.post(DoneMoments.expense(editingId != null, note, minor, code)) }
                    onSaved()
                } else {
                    // D-267 (decision 360): a new expense ends on the finish: core's amount, the category, how it split.
                    val (minor, code) = paid ?: (0L to currency)
                    val parts = AddFlow.finishParts(
                        BalanceUi.moneyFormat(minor, code, AppLocale.current),
                        selectedCategory?.let { CategoryLevels.name(it, tree) },
                        AddFlow.finishHow(justMe, draft, participants.size),
                    )
                    val ledgerName = if (justMe) SpendingCopy.JUST_ME else named?.group?.name ?: ""
                    finishText = (parts + AddFlowCopy.finishSub(note, ledgerName)).joinToString(FINISH_JOIN)
                    onAdded()
                }
            } else {
                error = result
                saving.release()
            }
        }
    }

    /** D-267: Add another: a fresh form in the same ledger, on page 1, the amount taking the keyboard again. */
    fun again() {
        amountText = ""
        note = ""
        selectedCategory = null
        categoryPicked = false
        categoryParent = null
        suggestion = null
        named?.let { g ->
            payer = g.selfId
            participants = g.group.members.toSet()
        }
        draft = SplitDraft.Equal
        whenPickName = WhenPick.TODAY.name
        pickedDayText = null
        nudged = false
        ledgerOpen = false
        newGroupOpen = false
        payerOpen = false
        error = null
        saved = false
        saving.release()
        finishText = null
        stepName = AddStep.AMOUNT.name
        focusedOnce = false
        travelTo = null
        round++
        scope.launch {
            recentPool = withContext(Dispatchers.IO) {
                runCatching { LedgerStore(vaultPath).projectedExpenses().expenses }.getOrDefault(emptyList())
            }
        }
    }

    /** D-267: New group, right here: a name now (and yours, the first time), people later; it becomes the ledger. */
    fun createGroup() {
        val name = newGroupName.trim()
        if (name.isEmpty() || creatingGroup) return
        val askName = myName.isNullOrBlank()
        if (askName && yourName.isBlank()) return
        creatingGroup = true
        scope.launch {
            val made = withContext(Dispatchers.IO) {
                runCatching {
                    val store = LedgerStore(vaultPath)
                    val created = CreateGroup.create(store, if (askName) yourName.trim() else null, name, currency, emptyList(), null, null) {
                        CloudSync.ledgerChanged(vaultPath)
                    }
                    if (askName) Approval.nameSaved(store)
                    created to runCatching { store.loadSelf()?.name }.getOrNull()
                }
            }
            creatingGroup = false
            made.fold(
                onSuccess = { (created, me) ->
                    myName = me ?: myName
                    groups = groups + created
                    choose(created)
                    newGroupOpen = false
                    newGroupName = ""
                    ledgerOpen = false
                },
                onFailure = { error = it.message?.takeIf { m -> m.isNotBlank() } ?: it.toString() },
            )
        }
    }

    // D-267: the finish replaces the form once a new expense is saved.
    val finished = finishText?.split(FINISH_JOIN)
    BackHandler(enabled = finished == null && step != null) {
        if (AddFlow.left(step ?: AddStep.AMOUNT, editingMode) == LeftAction.CANCEL) onBack?.invoke() else back()
    }
    if (finished != null) {
        AddFinish(finished.dropLast(1), finished.last(), dark, onBalance = onSaved, onAnother = { again() })
        return
    }

    val scrolls = remember { AddStep.entries.associateWith { ScrollState(0) } }
    // The one motion moment: the amount travels from page 1's middle into page 2's card ([AddFlowLook.AMOUNT_TRAVEL_MS]).
    val travel by animateFloatAsState(
        trips.toFloat(),
        if (reduce) snap() else tween(AddFlowLook.AMOUNT_TRAVEL_MS, easing = AddFlowMotion.travelEasing),
        label = "amountTravel",
    )
    val travelLeft = (trips - travel).coerceIn(0f, 1f)
    val travelling = step == AddStep.DETAILS && travelLeft > 0f && travelFrom != null && travelTo != null
    val cardAmount = BalanceUi.moneyFormat(amountMinor ?: 0, currency, AppLocale.current)
    // The result line (page 3, and page 2 while Add is held): core's effect for you, or how far the split is off.
    val resultLine = run {
        val effect = built?.getOrNull()?.let { b -> named?.let { g -> runCatching { ffiYourEffect(b.toInput(), g.selfId) }.getOrNull() } }
        AddFlow.result(
            effect = effect?.amountMinor,
            formatted = effect?.let { BalanceUi.moneyFormat(kotlin.math.abs(it.amountMinor), it.currencyCode, AppLocale.current) },
            payerIsYou = payer == named?.selfId,
            payerName = nameOf(payer),
            problem = liveProblem,
            money = { BalanceUi.moneyFormat(it, currency, AppLocale.current) },
            currency = currency,
        )
    }
    // D-267 fix wave: Add's TalkBack hint (iOS's VoiceOver hint, the same words); its action is Add's own, guarded alike.
    val addSemantics = Modifier.semantics {
        onClick(label = AddFlow.addHint(editingMode)) {
            if (canAdd) settled { save() }
            canAdd
        }
    }

    Column(Modifier.fillMaxSize().auroraBackground(dark)) {
        Box(Modifier.weight(1f).onGloballyPositioned { hostCoords = it }) {
            if (step != null) {
                AnimatedContent(
                    targetState = step,
                    modifier = Modifier.fillMaxSize(),
                    transitionSpec = { pageTransform(AddFlow.pageMove(initialState, targetState), reduce) },
                    label = "addStep",
                ) { shown ->
                    SlidingPage {
                        var pageCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
                        val card: @Composable () -> Unit = {
                            AmountCard(
                                amount = cardAmount,
                                note = note,
                                meta = if (shown == AddStep.SPLIT) listOf(
                                    selectedCategory?.let { CategoryLevels.name(it, tree) } ?: AddFlowCopy.NO_CATEGORY,
                                    if (editingMode) AddFlow.savedDay(editing?.let { (it.timestampMs ?: it.addedAtMs).toLong() } ?: System.currentTimeMillis(), System.currentTimeMillis(), ZoneId.systemDefault(), java.util.Locale.getDefault())
                                    else AddFlow.whenChip(whenPick, pickedDay, java.util.Locale.getDefault()),
                                    if (justMe) SpendingCopy.JUST_ME else named?.group?.name ?: "",
                                ) else emptyList(),
                                hidden = shown == AddStep.DETAILS && travelling,
                                dark = dark,
                                onAmount = { c -> pageCoords?.let { p -> if (shown == AddStep.DETAILS) travelTo = p.localBoundingBoxOf(c) } },
                                onClick = { AddFlow.back(shown)?.let { goTo(it) } },
                            )
                        }
                        Box(Modifier.fillMaxSize().onGloballyPositioned { pageCoords = it }) {
                            when (shown) {
                                AddStep.AMOUNT -> AmountPage(
                                    scroll = scrolls.getValue(AddStep.AMOUNT),
                                    steps = AddFlow.steps(justMe),
                                    amountText = amountText,
                                    onAmount = { amountText = it },
                                    currency = currency,
                                    note = note,
                                    onNote = {
                                        note = AddExpenseUi.capNote(it)
                                        if (it.isNotBlank()) nudged = false
                                    },
                                    nudged = AddFlow.nudgeShows(note, nudged),
                                    help = AddFlow.noteHelp(note, nudged, editingMode),
                                    shakes = shakes,
                                    amountFocus = amountFocus,
                                    noteFocus = noteFocus,
                                    dark = dark,
                                    onCurrency = { listingCurrencies = true },
                                    onAmountPlaced = { c -> hostCoords?.let { h -> if (c.isAttached && h.isAttached) travelFrom = h.localBoundingBoxOf(c) } },
                                    onNext = { next() },
                                )
                                AddStep.DETAILS -> DetailsPage(
                                    scroll = scrolls.getValue(AddStep.DETAILS),
                                    steps = AddFlow.steps(justMe),
                                    card = card,
                                    tiles = AddFlow.tiles(suggestion, remember(recentPool, suggestion) { AddFlow.recents(recentPool, tree, suggestion) }, if (categoryPicked) selectedCategory else null)
                                        .map { it to CategoryLevels.name(it, tree) },
                                    suggestion = suggestion,
                                    category = selectedCategory,
                                    onTile = {
                                        selectedCategory = AddFlow.tap(it, selectedCategory)
                                        categoryPicked = true
                                    },
                                    onAllCategories = { choosing = "category" },
                                    editingDay = if (editingMode) AddFlow.savedDay(editing?.let { (it.timestampMs ?: it.addedAtMs).toLong() } ?: System.currentTimeMillis(), System.currentTimeMillis(), ZoneId.systemDefault(), java.util.Locale.getDefault()) else null,
                                    whenPick = whenPick,
                                    whenLine = if (whenPick == WhenPick.DAY && pickedDay != null) AddFlow.dayLine(pickedDay, java.util.Locale.getDefault()) else null,
                                    onWhen = { pick -> if (pick == WhenPick.DAY) choosing = "day" else whenPickName = pick.name },
                                    ledger = LedgerView(
                                        options = LedgerOptions.build(groups, ledgerCreated),
                                        chosen = if (justMe) LedgerChoice.JustMe else LedgerChoice.Group(named?.group?.id ?: ""),
                                        changeable = AddExpenseRows.ledgerRow(editingMode, groups.size) == AddExpenseRows.LedgerRow.CHOOSER,
                                        creatable = !editingMode,
                                        open = ledgerOpen,
                                        newGroupOpen = newGroupOpen,
                                        newGroupName = newGroupName,
                                        asksYourName = myName.isNullOrBlank(),
                                        yourName = yourName,
                                        creating = creatingGroup,
                                        myName = myName,
                                        myAvatar = myAvatar,
                                    ),
                                    onLedgerOpen = { ledgerOpen = it },
                                    onLedger = {
                                        chooseLedger(it)
                                        ledgerOpen = false
                                    },
                                    onNewGroupOpen = { newGroupOpen = it },
                                    onNewGroupName = { newGroupName = it },
                                    onYourName = { yourName = it },
                                    onCreateGroup = { createGroup() },
                                    error = error,
                                    dark = dark,
                                )
                                AddStep.SPLIT -> SplitPage(
                                    scroll = scrolls.getValue(AddStep.SPLIT),
                                    card = card,
                                    members = members,
                                    selfId = named?.selfId ?: "",
                                    myAvatar = myAvatar,
                                    payer = payer,
                                    payerOpen = payerOpen,
                                    onPayerOpen = { payerOpen = it },
                                    onPayer = {
                                        payer = it
                                        participants = AddFlow.withPayer(it, participants)
                                        draft = AddFlow.sharesBroughtBack(it, draft)
                                        payerOpen = false
                                    },
                                    draft = draft,
                                    onDraft = { draft = it },
                                    onMore = { choosing = "more" },
                                    participants = participants,
                                    onToggle = {
                                        participants = AddFlow.toggle(it, participants, payer)
                                        if (it in participants) draft = AddFlow.sharesBroughtBack(it, draft)
                                    },
                                    shares = built?.getOrNull()?.shares?.associate { it.id to BalanceUi.moneyFormat(it.amountMinor, currency, AppLocale.current) } ?: emptyMap(),
                                    currency = currency,
                                    result = resultLine,
                                    error = error,
                                    dark = dark,
                                )
                            }
                        }
                    }
                }
                // The amount on its way into the card, over both pages while they move (the card's own waits).
                if (travelling) {
                    val from = travelFrom!!
                    val to = travelTo!!
                    val p = 1f - travelLeft
                    val scale = (from.height / to.height.coerceAtLeast(1f)).let { it + (1f - it) * p }
                    val cx = from.center.x + (to.center.x - from.center.x) * p
                    val cy = from.center.y + (to.center.y - from.center.y) * p
                    Text(
                        cardAmount,
                        style = AddFlowMotion.cardAmountStyle(dark),
                        maxLines = 1,
                        modifier = Modifier
                            .offset { IntOffset((cx - to.width / 2).roundToInt(), (cy - to.height / 2).roundToInt()) }
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                            }
                            .clearAndSetSemantics {},
                    )
                }
                StepBar(
                    title = AddFlow.title(step, editingMode),
                    step = AddFlow.stepLabel(step, justMe),
                    onCancel = if (AddFlow.left(step, editingMode) == LeftAction.CANCEL) cancel else null,
                    onBack = if (AddFlow.left(step, editingMode) == LeftAction.BACK) ({ back() }) else null,
                    scroll = scrolls.getValue(step),
                )
            }
        }
        if (step != null) FormActionBar {
            when (step) {
                AddStep.AMOUNT -> PrimaryAction(AddFlowCopy.NEXT, dark, enabled = amountReady, onClick = { settled { next() } })
                AddStep.DETAILS -> if (AddFlow.showsSplitButton(justMe)) {
                    // D-267 fix wave: why Add is held, the same problem line page 3 shows (an amount changed on page 1 under
                    // an Exact split, say).
                    AddFlow.heldReason(held, resultLine)?.let { ResultLine(it, dark) }
                    Row(horizontalArrangement = Arrangement.spacedBy(AddFlowLook.BAR_GAP.dp), verticalAlignment = Alignment.CenterVertically) {
                        SecondaryAction(
                            AddFlowCopy.SPLIT, dark,
                            sub = AddFlow.splitSub(draft, participants.size, members.size),
                            modifier = Modifier.weight(AddFlowLook.SPLIT_WEIGHT),
                        ) { settled { goTo(AddStep.SPLIT) } }
                        PrimaryAction(
                            AddFlow.addLabel(editingMode), dark, enabled = canAdd,
                            sub = AddFlow.addSub(nameOf(payer), payer == named?.selfId, draft, participants.size, members.size),
                            modifier = Modifier.weight(AddFlowLook.ADD_WEIGHT).then(addSemantics),
                            onClick = { settled { save() } },
                        )
                    }
                } else {
                    PrimaryAction(AddFlow.addLabel(editingMode), dark, enabled = canAdd, modifier = Modifier.fillMaxWidth().then(addSemantics), onClick = { settled { save() } })
                }
                AddStep.SPLIT -> PrimaryAction(AddFlow.addLabel(editingMode), dark, enabled = canAdd, modifier = Modifier.fillMaxWidth().then(addSemantics), onClick = { settled { save() } })
            }
        }
    }

    // The pushed pages the form opens (each a window of its own, as the currency list).
    if (listingCurrencies) {
        CurrencyListDialog(
            selected = currency,
            dark = dark,
            onPick = {
                currency = it
                listingCurrencies = false
            },
            onClose = { listingCurrencies = false },
        )
    }
    val close = {
        choosing = if (thenSubcategory) "subcategory" else null
        thenSubcategory = false
    }
    when (choosing) {
        // D-267: All categories is the two steps of D-181 (a category, then only its own sub-categories; only a
        // sub-category is assigned, SPEC 8.1); a picked one leads the tiles.
        "category" -> ChoicePage(
            CategoryCopy.CATEGORY,
            listOf(ChoiceOption<String?>(null, CategoryCopy.NONE)) + CategoryLevels.parents(tree).map { (id, name) -> ChoiceOption<String?>(id, name) },
            chosen = categoryParent ?: CategoryLevels.parent(selectedCategory, tree),
            dark = dark,
            onPick = {
                categoryParent = it
                if (it == null) {
                    selectedCategory = null
                    categoryPicked = true
                } else {
                    selectedCategory = CategoryLevels.keep(selectedCategory, it, tree)
                    thenSubcategory = true
                }
            },
            onClose = close,
        )
        "subcategory" -> ChoicePage(
            CategoryCopy.SUBCATEGORY,
            CategoryLevels.leaves(categoryParent ?: CategoryLevels.parent(selectedCategory, tree), tree).map { (id, name) -> ChoiceOption<String?>(id, name) },
            chosen = selectedCategory,
            dark = dark,
            onPick = {
                selectedCategory = it
                categoryPicked = true
            },
            onClose = close,
        )
        "more" -> ChoicePage(
            AddFlowCopy.MORE,
            AddFlow.moreKinds.map { (label, _) -> ChoiceOption(label, label) },
            chosen = AddFlow.moreLabel(draft) ?: "",
            dark = dark,
            onPick = { draft = AddFlow.pickMore(it, draft) },
            onClose = close,
        )
        "day" -> DayPickerPage(
            selected = pickedDay,
            today = LocalDate.now(ZoneId.systemDefault()),
            dark = dark,
            onPick = {
                pickedDayText = it.toString()
                whenPickName = WhenPick.DAY.name
            },
            onClose = close,
        )
    }
}

/** D-267: the motion moment's curve and the card's amount style (the travelling copy draws in it). */
internal object AddFlowMotion {
    val travelEasing = CubicBezierEasing(
        AddFlowLook.TRAVEL_EASE[0].toFloat(), AddFlowLook.TRAVEL_EASE[1].toFloat(),
        AddFlowLook.TRAVEL_EASE[2].toFloat(), AddFlowLook.TRAVEL_EASE[3].toFloat(),
    )

    fun cardAmountStyle(dark: Boolean) = Type.numeric(AddFlowLook.CARD_AMOUNT, FontWeight.SemiBold, dark)
}

/** D-267: what the ledger section draws. */
private data class LedgerView(
    val options: List<LedgerOption>,
    val chosen: LedgerChoice,
    val changeable: Boolean,
    val creatable: Boolean,
    val open: Boolean,
    val newGroupOpen: Boolean,
    val newGroupName: String,
    val asksYourName: Boolean,
    val yourName: String,
    val creating: Boolean,
    val myName: String?,
    val myAvatar: Avatar,
)

/** D-267: a page of the flow: the Aurora ground, a column scrolling under the bar ([StepBar] reads [scroll]), the
 *  progress bars first. [centred] puts the rest in the middle of the room left (page 1). */
@Composable
private fun FlowPage(
    scroll: ScrollState,
    step: AddStep,
    steps: Int,
    dark: Boolean,
    centred: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val side = BarDecisions.PAGE_SIDE_WIDE
    val top = BarDecisions.scrollTop(side.toFloat())
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val room = maxHeight
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(scroll)
                .padding(start = side.dp, end = side.dp, top = top.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(AddFlowLook.PAGE_GAP.dp),
        ) {
            StepProgress(step, steps, dark)
            if (centred) {
                val rest = (room - top.dp - 16.dp - AddFlowLook.PROGRESS_HEIGHT.dp - AddFlowLook.PAGE_GAP.dp).coerceAtLeast(0.dp)
                Column(
                    Modifier.fillMaxWidth().heightIn(min = rest),
                    verticalArrangement = Arrangement.spacedBy(AddFlowLook.PAGE_GAP.dp, Alignment.CenterVertically),
                    content = content,
                )
            } else {
                content()
            }
        }
    }
}

/** D-267: the progress bars: one per page, those up to this one in the accent. */
@Composable
private fun StepProgress(step: AddStep, steps: Int, dark: Boolean) {
    Row(
        Modifier.fillMaxWidth().clearAndSetSemantics {},
        horizontalArrangement = Arrangement.spacedBy(AddFlowLook.PROGRESS_GAP.dp),
    ) {
        repeat(steps) { i ->
            Box(
                Modifier
                    .weight(1f)
                    .height(AddFlowLook.PROGRESS_HEIGHT.dp)
                    .background(if (i <= step.ordinal) Tok.accent(dark) else Tok.hairline(dark), ThemeArt.meterShape(Appearance.theme)),
            )
        }
    }
}

/** D-267: page 1: "How much we talking?", the amount on the phone's number pad (core reads it with the phone's
 *  decimal mark, [AmountEntry]), the currency pill, the note (the letter keyboard), and its help or nudge line. */
@Composable
private fun AmountPage(
    scroll: ScrollState,
    steps: Int,
    amountText: String,
    onAmount: (String) -> Unit,
    currency: String,
    note: String,
    onNote: (String) -> Unit,
    nudged: Boolean,
    help: String?,
    shakes: Int,
    amountFocus: FocusRequester,
    noteFocus: FocusRequester,
    dark: Boolean,
    onCurrency: () -> Unit,
    onAmountPlaced: (LayoutCoordinates) -> Unit,
    onNext: () -> Unit,
) {
    val reduce = rememberMotionState().reduce
    // Next with no note: the field shakes once ([AddFlowLook.shake]); each nudge is one more shake to play.
    val shake by animateFloatAsState(
        shakes.toFloat(),
        if (reduce) snap() else tween(AddFlowLook.SHAKE_MS, easing = AddFlowMotion.travelEasing),
        label = "noteShake",
    )
    FlowPage(scroll, AddStep.AMOUNT, steps, dark, centred = true) {
        Text(
            AddFlowCopy.ASK,
            style = Type.name(dark, AddFlowLook.ASK_SIZE.toInt()).copy(textAlign = TextAlign.Center),
            modifier = Modifier.fillMaxWidth().semantics { heading() },
        )
        val big = Type.numeric(AddFlowLook.BIG_AMOUNT, FontWeight.SemiBold, dark).copy(textAlign = TextAlign.Center)
        BasicTextField(
            value = amountText,
            onValueChange = onAmount,
            singleLine = true,
            textStyle = big,
            cursorBrush = SolidColor(Tok.accent(dark)),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(amountFocus)
                .onGloballyPositioned(onAmountPlaced)
                .semantics { contentDescription = "Amount" },
            decorationBox = { field ->
                Box(contentAlignment = Alignment.Center) {
                    // A hint, not an amount. D-248 (U29.4): `groundFaint` at full opacity on the page ground.
                    if (amountText.isEmpty()) Text(AmountEntry.HINT, style = big.copy(color = Tok.groundFaint(dark)))
                    field()
                }
            },
        )
        // D-220 (L19): the currency pill, on the page ground; it opens the currency list page.
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(
                Separator.annotated(listOf(currency, AddFlowCopy.TAP_TO_CHANGE)),
                style = Type.label(dark, 13).copy(color = ThemePills.text(PillTone.ACCENT, dark)),
                modifier = Modifier
                    .themePill(PillTone.ACCENT, dark, onPage = true)
                    .clickable(role = Role.Button, onClick = onCurrency)
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .semantics { contentDescription = "Currency, $currency" },
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val edge = if (nudged) Tok.watch(dark) else Tok.hairline(dark)
            BasicTextField(
                value = note,
                onValueChange = onNote,
                singleLine = true,
                textStyle = Type.body(dark).copy(fontSize = AddFlowLook.NOTE_SIZE.sp),
                cursorBrush = SolidColor(Tok.accent(dark)),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { onNext() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .offset { IntOffset(AddFlowLook.shake((shake - floor(shake)).toDouble()).dp.roundToPx(), 0) }
                    .focusRequester(noteFocus)
                    .semantics { contentDescription = AddFlowCopy.NOTE_PLACEHOLDER },
                decorationBox = { field ->
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .background(Tok.surface(dark), ThemeArt.panelShape(Appearance.theme, AddFlowLook.NOTE_RADIUS))
                            .border(if (nudged) 2.dp else 1.dp, edge, ThemeArt.panelShape(Appearance.theme, AddFlowLook.NOTE_RADIUS))
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                    ) {
                        if (note.isEmpty()) Text(AddFlowCopy.NOTE_PLACEHOLDER, style = Type.body(dark).copy(fontSize = AddFlowLook.NOTE_SIZE.sp, color = Tok.textFaint(dark)))
                        field()
                    }
                },
            )
            help?.let {
                Text(
                    it,
                    style = Type.body(dark).copy(fontSize = AddFlowLook.HELP_SIZE.sp, color = if (nudged) Tok.watch(dark) else Tok.textDim(dark)),
                    modifier = Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

/** D-267: the amount card at the top of pages 2 and 3: core's amount, the note (or "No note"), "Edit"; on page 3 the
 *  category, the day and the ledger as chips. A tap goes a page back. [hidden] while the travelling amount is landing. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AmountCard(
    amount: String,
    note: String,
    meta: List<String>,
    hidden: Boolean,
    dark: Boolean,
    onAmount: (LayoutCoordinates) -> Unit,
    onClick: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(ThemeArt.cardShape(Appearance.theme))
            .clickable(role = Role.Button, onClickLabel = AddFlowCopy.CARD_SPOKEN, onClick = onClick)
            .glassCard(dark),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            // The amount at its own width (the travelling copy lands on its bounds), the rest of the row before "Edit".
            Box(Modifier.weight(1f)) {
                Text(
                    amount,
                    style = AddFlowMotion.cardAmountStyle(dark),
                    maxLines = 1,
                    // D-267 fix wave: at the largest text sizes the amount shrinks to its room (iOS's floor, 0.3), never cut.
                    autoSize = TextAutoSize.StepBased(
                        minFontSize = (AddFlowLook.CARD_AMOUNT * AddFlowLook.CARD_AMOUNT_MIN_SCALE).sp,
                        maxFontSize = AddFlowLook.CARD_AMOUNT.sp,
                        stepSize = 0.2.sp,
                    ),
                    modifier = Modifier
                        .onGloballyPositioned(onAmount)
                        .graphicsLayer { alpha = if (hidden) 0f else 1f },
                )
            }
            Text(AddFlowCopy.EDIT, style = Type.label(dark, AddFlowLook.HELP_SIZE.toInt()).copy(color = Tok.accent(dark)), modifier = Modifier.padding(top = 4.dp))
        }
        Text(
            note.trim().ifEmpty { AddFlowCopy.NO_NOTE },
            style = Type.bodyDim(dark).copy(fontSize = AddFlowLook.CARD_NOTE_SIZE.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (meta.isNotEmpty()) {
            FlowRow(
                Modifier.padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                meta.filter { it.isNotEmpty() }.forEach { word ->
                    Text(
                        word.withRunes(),
                        style = Type.body(dark).copy(fontSize = AddFlowLook.META_SIZE.sp, color = Tok.textDim(dark)),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .background(Tok.surfaceRaised(dark), ThemeArt.pillShape(Appearance.theme))
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                    )
                }
            }
        }
    }
}

/** D-267: a section's label row: its name, and an optional link at the end (All categories, Change). */
@Composable
private fun SectionHead(title: String, dark: Boolean, aside: String? = null, link: String? = null, onLink: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = Type.name(dark, AddFlowLook.SECTION_SIZE.toInt()), modifier = Modifier.semantics { heading() })
        // The rest of the row, its words at the right end; an aside wraps (never under the title) at the largest sizes.
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            if (aside != null) Text(
                aside,
                style = Type.body(dark).copy(fontSize = AddFlowLook.HELP_SIZE.sp, color = Tok.textDim(dark), textAlign = TextAlign.End),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (link != null && onLink != null) {
                Text(
                    link,
                    style = Type.body(dark).copy(fontSize = TypeScale.detail.sp, color = Tok.groundAccent(dark)),
                    modifier = Modifier
                        .clickable(role = Role.Button, onClick = onLink)
                        .heightIn(min = BarDecisions.TOUCH_TARGET.dp)
                        .wrapContentHeight(Alignment.CenterVertically),
                )
            }
        }
    }
}

/** D-267: page 2: the amount card, Category (core's suggestion "from your note", two recents, All categories), When?
 *  (Today, Yesterday, Pick a day; read only on an edit), and the Ledger (today's rule, Change, New group). */
@Composable
private fun DetailsPage(
    scroll: ScrollState,
    steps: Int,
    card: @Composable () -> Unit,
    tiles: List<Pair<String, String>>,
    suggestion: String?,
    category: String?,
    onTile: (String) -> Unit,
    onAllCategories: () -> Unit,
    editingDay: String?,
    whenPick: WhenPick,
    whenLine: String?,
    onWhen: (WhenPick) -> Unit,
    ledger: LedgerView,
    onLedgerOpen: (Boolean) -> Unit,
    onLedger: (LedgerChoice) -> Unit,
    onNewGroupOpen: (Boolean) -> Unit,
    onNewGroupName: (String) -> Unit,
    onYourName: (String) -> Unit,
    onCreateGroup: () -> Unit,
    error: String?,
    dark: Boolean,
) {
    FlowPage(scroll, AddStep.DETAILS, steps, dark) {
        card()
        Column(verticalArrangement = Arrangement.spacedBy(AddFlowLook.SECTION_GAP.dp)) {
            SectionHead(AddFlowCopy.CATEGORY, dark, link = AddFlowCopy.ALL_CATEGORIES, onLink = onAllCategories)
            if (tiles.isEmpty()) {
                Text(AddFlowCopy.NO_CATEGORY, style = Type.bodyDim(dark).copy(fontSize = TypeScale.detail.sp))
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AddFlowLook.TILE_GAP.dp)) {
                    tiles.forEach { (id, name) ->
                        CategoryTile(name, chosen = id == category, why = id == suggestion, dark = dark, modifier = Modifier.weight(1f)) { onTile(id) }
                    }
                    repeat(3 - tiles.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(AddFlowLook.SECTION_GAP.dp)) {
            SectionHead(AddFlowCopy.WHEN, dark, aside = whenLine)
            if (editingDay != null) {
                // Decision 367: a revision carries no date, so an edit shows it, as it shows the ledger.
                ListCard(dark) { row { ListRow(editingDay, dark) } }
            } else {
                Segments(WhenPick.entries.map { it.label }, WhenPick.entries.indexOf(whenPick), dark) { onWhen(WhenPick.entries[it]) }
            }
        }
        LedgerSection(ledger, dark, onLedgerOpen, onLedger, onNewGroupOpen, onNewGroupName, onYourName, onCreateGroup)
        error?.let { ErrorLine(it, dark) }
    }
}

/** D-267: a category tile: its initial on a small panel, its name, and "from your note" on the suggestion; the chosen
 *  one in the accent. A radio in a group to TalkBack. */
@Composable
private fun CategoryTile(name: String, chosen: Boolean, why: Boolean, dark: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = ThemeArt.panelShape(Appearance.theme, AddFlowLook.TILE_RADIUS)
    Column(
        modifier
            .heightIn(min = AddFlowLook.TILE_MIN_HEIGHT.dp)
            .clip(shape)
            .background(if (chosen) Tok.accentSoft(dark) else Tok.surface(dark), shape)
            .border(1.dp, if (chosen) Tok.accent(dark) else Tok.hairline(dark), shape)
            // D-267 fix wave: a button with its selected state to TalkBack, as VoiceOver reads iOS's tile ("Selected" on the
            // chosen one, nothing on the rest; Compose's `selected` would read "checked"); its words are the name and
            // "from your note" (the initial is drawing, not words).
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { if (chosen) stateDescription = AddFlowCopy.SELECTED }
            .padding(horizontal = AddFlowLook.TILE_PAD_H.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
    ) {
        Box(
            Modifier
                .size(AddFlowLook.TILE_GLYPH.dp)
                .background(if (chosen) Tok.accent(dark) else Tok.surfaceRaised(dark), ThemeArt.panelShape(Appearance.theme, 11)),
            contentAlignment = Alignment.Center,
        ) {
            Text(GroupTone.initial(name), style = Type.name(dark, AddFlowLook.SECTION_SIZE.toInt()).copy(color = if (chosen) Tok.onAccent(dark) else Tok.textDim(dark)), modifier = Modifier.clearAndSetSemantics {})
        }
        Text(
            name.withRunes(),
            style = Type.body(dark).copy(fontSize = AddFlowLook.TILE_SIZE.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (why) Text(AddFlowCopy.FROM_YOUR_NOTE, style = Type.body(dark).copy(fontSize = AddFlowLook.WHY_SIZE.sp, color = Tok.accent(dark), textAlign = TextAlign.Center), maxLines = 2)
    }
}

/** D-267: a segmented control (When?, the split): the chosen segment on the raised fill, which slides ([SlidingPill]);
 *  each a tab to TalkBack. */
@Composable
private fun Segments(options: List<String>, chosen: Int, dark: Boolean, onPick: (Int) -> Unit) {
    val shape = ThemeArt.controlShape(Appearance.theme)
    val places = remember { PillPlaces() }
    Box(
        Modifier
            .fillMaxWidth()
            .background(Tok.surface(dark), shape)
            .border(1.dp, Tok.hairline(dark), shape)
            .padding(3.dp)
            .pillTrack(places),
    ) {
        if (chosen >= 0) SlidingPill(places, chosen, shape, Tok.surfaceRaised(dark))
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            options.forEachIndexed { i, label ->
                Box(
                    Modifier
                        .weight(1f)
                        .pillPlace(places, i)
                        .clip(shape)
                        .selectable(selected = i == chosen, role = Role.Tab, onClick = { onPick(i) })
                        .heightIn(min = 40.dp)
                        .padding(horizontal = 6.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        style = Type.body(dark).copy(
                            fontSize = AddFlowLook.SEGMENT_SIZE.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (i == chosen) Tok.text(dark) else Tok.textDim(dark),
                        ),
                        maxLines = 1,
                        // The largest text sizes shrink a word to its segment rather than cut it (SpendingSwitch's rule).
                        autoSize = TextAutoSize.StepBased(
                            minFontSize = (AddFlowLook.SEGMENT_SIZE * AddFlowLook.SEGMENT_MIN_SCALE).sp,
                            maxFontSize = AddFlowLook.SEGMENT_SIZE.sp,
                            stepSize = 0.2.sp,
                        ),
                    )
                }
            }
        }
    }
}

/** D-267: the Ledger: the chosen one as a row (Change opens the list), or the list of Just me and the groups (decision
 *  193's rows), then New group: a name now (and yours, the first time), people later. An edit shows it plainly. */
@Composable
private fun LedgerSection(
    view: LedgerView,
    dark: Boolean,
    onOpen: (Boolean) -> Unit,
    onPick: (LedgerChoice) -> Unit,
    onNewGroupOpen: (Boolean) -> Unit,
    onNewGroupName: (String) -> Unit,
    onYourName: (String) -> Unit,
    onCreate: () -> Unit,
) {
    val canChange = view.changeable || view.creatable
    Column(verticalArrangement = Arrangement.spacedBy(AddFlowLook.SECTION_GAP.dp)) {
        SectionHead(
            AddFlowCopy.LEDGER, dark,
            link = if (canChange) (if (view.open) AddFlowCopy.DONE else AddFlowCopy.CHANGE) else null,
            onLink = if (canChange) ({ onOpen(!view.open) }) else null,
        )
        val chosenOption = view.options.firstOrNull { it.choice == view.chosen } ?: view.options.first()
        if (!view.open) {
            ListCardColumn(dark) {
                LedgerRowView(chosenOption, view, dark, trailingWord = if (canChange) AddFlowCopy.CHANGE else null, chosen = false) {
                    if (canChange) onOpen(true)
                }
            }
            return@Column
        }
        ListCardColumn(dark, Modifier.selectableGroup(), moves = true) {
            view.options.forEachIndexed { i, option ->
                if (i > 0) ListCardHairline(dark)
                LedgerRowView(option, view, dark, trailingWord = null, chosen = option.choice == view.chosen) { onPick(option.choice) }
            }
            if (view.creatable) {
                ListCardHairline(dark)
                if (!view.newGroupOpen) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) { onNewGroupOpen(true) }
                            .heightIn(min = 52.dp)
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ThemeArt.m("rowGap").dp),
                    ) {
                        Box(
                            Modifier.size(ThemeArt.m("ledgerTile").dp).background(Tok.surfaceRaised(dark), ThemeArt.panelShape(Appearance.theme, 12)),
                            contentAlignment = Alignment.Center,
                        ) { Icon(TabIcons.Plus, contentDescription = null, tint = Tok.accent(dark), modifier = Modifier.size(20.dp)) }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(AddFlowCopy.NEW_GROUP, style = Type.name(dark, TypeScale.ledgerName.toInt()))
                            Text(AddFlowCopy.NEW_GROUP_DETAIL, style = Type.bodyDim(dark).copy(fontSize = TypeScale.detail.sp))
                        }
                    }
                } else {
                    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        InlineField(view.newGroupName, onNewGroupName, AddFlowCopy.GROUP_NAME_PLACEHOLDER, dark)
                        if (view.asksYourName) InlineField(view.yourName, onYourName, AddFlowCopy.YOUR_NAME_PLACEHOLDER, dark)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SecondaryAction(
                                AddFlowCopy.CREATE_AND_USE, dark,
                                enabled = view.newGroupName.isNotBlank() && (!view.asksYourName || view.yourName.isNotBlank()) && !view.creating,
                                modifier = Modifier.weight(1f),
                                onClick = onCreate,
                            )
                            Text(
                                AddFlowCopy.CANCEL,
                                style = Type.body(dark).copy(color = Tok.accent(dark)),
                                modifier = Modifier
                                    .clickable(role = Role.Button) { onNewGroupOpen(false) }
                                    .heightIn(min = BarDecisions.TOUCH_TARGET.dp)
                                    .padding(horizontal = 12.dp)
                                    .wrapContentHeight(Alignment.CenterVertically),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** D-267: one ledger row: its tile (the group's picture, or yours for Just me), its name and decision 193's meta, then
 *  "Change" on the closed row or a check on the chosen one. */
@Composable
private fun LedgerRowView(option: LedgerOption, view: LedgerView, dark: Boolean, trailingWord: String?, chosen: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (trailingWord == null) Modifier.selectable(selected = chosen, role = Role.RadioButton, onClick = onClick) else Modifier.clickable(role = Role.Button, onClick = onClick))
            .heightIn(min = 52.dp)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ThemeArt.m("rowGap").dp),
    ) {
        val group = option.group
        if (group != null) GroupTile(group, dark, ThemeArt.m("ledgerTile").toInt()) else SpendingTile(view.myName, view.myAvatar, dark)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(option.title.withRunes(), style = Type.name(dark, TypeScale.ledgerName.toInt()), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(Separator.annotated(option.parts), style = Type.bodyDim(dark).copy(fontSize = TypeScale.detail.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (trailingWord != null) Text(trailingWord, style = Type.body(dark).copy(fontSize = TypeScale.detail.sp, color = Tok.textDim(dark)))
        if (chosen) Icon(TabIcons.Check, contentDescription = null, tint = Tok.accent(dark), modifier = Modifier.size(20.dp))
    }
}

/** D-267: a field inside a card (New group's name and yours): the raised fill, the accent edge while focused. */
@Composable
private fun InlineField(value: String, onChange: (String) -> Unit, placeholder: String, dark: Boolean) {
    val shape = ThemeArt.controlShape(Appearance.theme)
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = Type.body(dark),
        cursorBrush = SolidColor(Tok.accent(dark)),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = placeholder },
        decorationBox = { field ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(Tok.surfaceRaised(dark), shape)
                    .border(1.dp, Tok.hairline(dark), shape)
                    .padding(horizontal = 12.dp, vertical = 11.dp),
            ) {
                if (value.isEmpty()) Text(placeholder, style = Type.body(dark).copy(color = Tok.textFaint(dark)))
                field()
            }
        },
    )
}

/** D-267: page 3, the split alone: the card, Paid by (its chips open under it), Equal / Exact / Shares / More, Who's in
 *  (each person's picture, tap to leave out; Exact, Shares and More's kinds take each one's entry), then the result
 *  line, core's. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SplitPage(
    scroll: ScrollState,
    card: @Composable () -> Unit,
    members: List<Pair<String, String>>,
    selfId: String,
    myAvatar: Avatar,
    payer: String,
    payerOpen: Boolean,
    onPayerOpen: (Boolean) -> Unit,
    onPayer: (String) -> Unit,
    draft: SplitDraft,
    onDraft: (SplitDraft) -> Unit,
    onMore: () -> Unit,
    participants: Set<String>,
    onToggle: (String) -> Unit,
    shares: Map<String, String>,
    currency: String,
    result: AddResult?,
    error: String?,
    dark: Boolean,
) {
    fun nameOf(id: String) = members.firstOrNull { it.first == id }?.second ?: ""
    fun spokenName(id: String) = if (id == selfId) AddFlowCopy.YOU else nameOf(id)
    FlowPage(scroll, AddStep.SPLIT, 3, dark) {
        card()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ListCardColumn(dark) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) { onPayerOpen(!payerOpen) }
                        .heightIn(min = 52.dp)
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(AddFlowCopy.PAID_BY, style = Type.bodyDim(dark).copy(fontSize = TypeScale.detail.sp))
                    PersonAvatar(nameOf(payer), dark, size = AddFlowLook.AVATAR_SMALL, preview = if (payer == selfId) myAvatar else Avatar.None)
                    Text(spokenName(payer), style = Type.name(dark), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(if (payerOpen) AddFlowCopy.DONE else AddFlowCopy.CHANGE, style = Type.body(dark).copy(fontSize = TypeScale.detail.sp, color = Tok.textDim(dark)))
                }
            }
            if (payerOpen) {
                FlowRow(
                    Modifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    members.forEach { (id, name) ->
                        val chosen = id == payer
                        val pill = ThemeArt.pillShape(Appearance.theme)
                        Row(
                            Modifier
                                .clip(pill)
                                .background(if (chosen) Tok.accentSoft(dark) else Tok.surface(dark), pill)
                                .border(1.dp, if (chosen) Tok.accent(dark) else Tok.hairline(dark), pill)
                                .selectable(selected = chosen, role = Role.RadioButton) { onPayer(id) }
                                .padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PersonAvatar(name, dark, size = AddFlowLook.AVATAR_SMALL, preview = if (id == selfId) myAvatar else Avatar.None)
                            Text(if (id == selfId) AddFlowCopy.YOU else AddFlow.firstName(name), style = Type.body(dark).copy(fontSize = TypeScale.detail.sp, fontWeight = FontWeight.Medium))
                        }
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Segments(SplitChip.entries.map { it.label }, SplitChip.entries.indexOf(AddFlow.chip(draft)), dark) { i ->
                val chip = SplitChip.entries[i]
                AddFlow.pick(chip, draft, participants)?.let(onDraft) ?: onMore()
            }
            AddFlow.moreLabel(draft)?.let { Text(it, style = Type.name(dark, AddFlowLook.SECTION_SIZE.toInt())) }
            AddSheetCopy.hint(draft)?.let { Text(Type.kicker(it), style = Type.microLabel(dark)) }
        }
        Column(verticalArrangement = Arrangement.spacedBy(AddFlowLook.SECTION_GAP.dp)) {
            SectionHead(AddFlowCopy.WHOS_IN, dark, aside = AddFlowCopy.TAP_TO_LEAVE_OUT)
            ListCardColumn(dark, moves = true) {
                members.forEachIndexed { i, (id, name) ->
                    if (i > 0) ListCardHairline(dark)
                    val on = id in participants
                    PersonRow(
                        name = spokenName(id),
                        avatarName = name,
                        avatar = if (id == selfId) myAvatar else Avatar.None,
                        status = AddFlow.status(id, payer, participants),
                        on = on,
                        dark = dark,
                        onToggle = { onToggle(id) },
                    ) {
                        when {
                            !on -> Text(AddFlowCopy.OUT, style = Type.body(dark).copy(fontSize = TypeScale.footnote.sp, color = Tok.textFaint(dark)))
                            draft is SplitDraft.Exact -> ShareField(draft.amounts[id] ?: "", { onDraft(draft.copy(amounts = draft.amounts + (id to it))) }, AmountEntry.digits(0, currency) ?: "0", "Amount for ${spokenName(id)}", decimal = true, dark = dark)
                            draft is SplitDraft.Shares -> ShareField(draft.weights[id] ?: "", { onDraft(draft.copy(weights = draft.weights + (id to it))) }, "0", "Shares for ${spokenName(id)}", decimal = false, dark = dark)
                            draft is SplitDraft.Percentage -> ShareField(draft.percents[id] ?: "", { onDraft(draft.copy(percents = draft.percents + (id to it))) }, "0", "Percent for ${spokenName(id)}", decimal = false, dark = dark)
                            draft is SplitDraft.Adjustment -> ShareField(draft.deltas[id] ?: "", { onDraft(draft.copy(deltas = draft.deltas + (id to it))) }, AmountEntry.digits(0, currency) ?: "0", "Adjustment for ${spokenName(id)}", decimal = true, dark = dark)
                            else -> Text(shares[id] ?: "", style = Type.numeric(TypeScale.statValue, FontWeight.SemiBold, dark))
                        }
                    }
                }
            }
        }
        // Itemised's lines, and the tax and tip, under the people (the old form's cards).
        SplitKindExtras(draft, members.map { (id, name) -> id to spokenName(id).ifEmpty { name } }, dark, onDraft, hint = false)
        result?.let { ResultLine(it, dark) }
        error?.takeIf { it != result?.label }?.let { ErrorLine(it, dark) }
    }
}

/** D-267: one person in Who's in: the picture (a check on it while in), the name and Paid / In / Left out, then their
 *  share or entry. A tap leaves them out or brings them back ([AddFlow.toggle]); a switch to TalkBack. */
@Composable
private fun PersonRow(
    name: String,
    avatarName: String,
    avatar: Avatar,
    status: String,
    on: Boolean,
    dark: Boolean,
    onToggle: () -> Unit,
    trailing: @Composable () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = on, role = Role.Switch, onValueChange = { onToggle() })
            .heightIn(min = 60.dp)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.alpha(if (on) 1f else OUT_ALPHA)) {
            PersonAvatar(avatarName, dark, size = AddFlowLook.AVATAR, preview = avatar)
            if (on) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .offset(2.dp, 2.dp)
                        .size(18.dp)
                        .background(Tok.surface(dark), CircleShape)
                        .padding(2.dp)
                        .background(Tok.accent(dark), CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Icon(TabIcons.Check, contentDescription = null, tint = Tok.onAccent(dark), modifier = Modifier.size(10.dp)) }
            }
        }
        Column(Modifier.weight(1f).alpha(if (on) 1f else OUT_ALPHA)) {
            Text(name, style = Type.name(dark), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(status, style = Type.bodyDim(dark).copy(fontSize = TypeScale.footnote.sp))
        }
        trailing()
    }
}

/** D-267: a person left out draws at the prototype's .38. */
private const val OUT_ALPHA = 0.38f

/** D-267: a person's entry in Who's in (Exact's amount, a weight, a percentage, an adjustment): the raised fill, the
 *  number at the share size, ending at the right; core reads it at Add. */
@Composable
private fun ShareField(value: String, onChange: (String) -> Unit, placeholder: String, spoken: String, decimal: Boolean, dark: Boolean) {
    val shape = ThemeArt.controlShape(Appearance.theme)
    val numeric = Type.numeric(TypeScale.shareInput, dark = dark).copy(textAlign = TextAlign.End, fontWeight = FontWeight.SemiBold)
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = numeric,
        cursorBrush = SolidColor(Tok.accent(dark)),
        keyboardOptions = KeyboardOptions(keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number),
        modifier = Modifier.width(AddFlowLook.EXACT_FIELD_WIDTH.dp).semantics { contentDescription = spoken },
        decorationBox = { field ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(Tok.surfaceRaised(dark), shape)
                    .border(1.dp, Tok.hairline(dark), shape)
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                if (value.isEmpty()) Text(placeholder, style = numeric.copy(color = Tok.textFaint(dark)))
                field()
            }
        },
    )
}

/** D-267: the result line: what the expense does for you, or how far the split is off (amber), on the raised panel. */
@Composable
private fun ResultLine(result: AddResult, dark: Boolean) {
    val colour = when (result.tone) {
        AddResult.Tone.GET -> Tok.owing(dark)
        AddResult.Tone.OWE -> Tok.owed(dark)
        AddResult.Tone.WARN -> Tok.watch(dark)
        AddResult.Tone.PLAIN -> Tok.text(dark)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .background(Tok.surfaceRaised(dark), ThemeArt.panelShape(Appearance.theme, 14))
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            result.label,
            style = Type.body(dark).copy(fontSize = AddFlowLook.RESULT_SIZE.sp, color = if (result.amount == null && result.tone == AddResult.Tone.WARN) colour else Tok.text(dark)),
            modifier = Modifier.weight(1f),
        )
        result.amount?.let { Text(it, style = Type.numeric(AddFlowLook.RESULT_SIZE, FontWeight.Bold, dark).copy(color = colour)) }
    }
}

/** D-267 (decision 360): the finish: the app's done check drawing itself (still under Reduce Motion and Less motion,
 *  D-239: a moment), "Added", one line (core's amount, the category, how it was split), the note and the ledger, then
 *  Go to Balance (primary) and Add another. Laid out as the app's other done screens (signed in, erased). */
@Composable
private fun AddFinish(parts: List<String>, sub: String, dark: Boolean, onBalance: () -> Unit, onAnother: () -> Unit) {
    // Centred in the room, as the prototype's finish; it scrolls when the largest text sizes outgrow the screen.
    BoxWithConstraints(Modifier.fillMaxSize().auroraBackground(dark)) {
        val room = maxHeight
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = room)
                .padding(start = 24.dp, end = 24.dp, top = 40.dp, bottom = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
        ) {
            DoneCheck(DonePresentation.SCREEN, dark)
            Text(AddFlowCopy.ADDED, style = Type.display(dark).copy(fontSize = AddFlowLook.FINISH_TITLE.sp), textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() })
            Text(
                Separator.annotated(parts),
                style = Type.bodyWeight(dark, 600).copy(fontSize = AddFlowLook.FINISH_LINE.sp, fontFeatureSettings = "tnum"),
                textAlign = TextAlign.Center,
            )
            Text(sub.withRunes(), style = Type.bodyDim(dark).copy(fontSize = AddFlowLook.FINISH_SUB.sp), textAlign = TextAlign.Center)
            Spacer(Modifier.height(26.dp))
            PrimaryAction(AddFlowCopy.GO_TO_BALANCE, dark, onClick = onBalance)
            SecondaryAction(AddFlowCopy.ADD_ANOTHER, dark, onClick = onAnother)
        }
    }
}

/** D-267: Pick a day: a month of days in the app's own type (both phones draw the same page), today and the days before
 *  it offered, never a later one ([AddFlow.dayOffered]); the months before through the chevrons. */
@Composable
private fun DayPickerPage(selected: LocalDate?, today: LocalDate, dark: Boolean, onPick: (LocalDate) -> Unit, onClose: () -> Unit) {
    var month by remember { mutableStateOf(YearMonth.from(selected ?: today)) }
    val locale = java.util.Locale.getDefault()
    PushedWindow(AddFlowCopy.PICK_A_DAY, dark, onClose) {
        Column(Modifier.fillMaxWidth().glassCard(dark), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(BarDecisions.TOUCH_TARGET.dp).clickable(role = Role.Button, onClickLabel = DayPicker.PREVIOUS) { month = month.minusMonths(1) },
                    contentAlignment = Alignment.Center,
                ) { Icon(TabIcons.ChevronLeft, contentDescription = DayPicker.PREVIOUS, tint = Tok.accent(dark), modifier = Modifier.size(20.dp)) }
                Text(DayPicker.title(month, locale), style = Type.name(dark), textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
                val later = month.isBefore(YearMonth.from(today))
                Box(
                    Modifier.size(BarDecisions.TOUCH_TARGET.dp).alpha(if (later) 1f else 0.3f)
                        .clickable(enabled = later, role = Role.Button, onClickLabel = DayPicker.NEXT) { month = month.plusMonths(1) },
                    contentAlignment = Alignment.Center,
                ) { Icon(TabIcons.ChevronRight, contentDescription = DayPicker.NEXT, tint = Tok.accent(dark), modifier = Modifier.size(20.dp)) }
            }
            Row(Modifier.fillMaxWidth().clearAndSetSemantics {}) {
                DayPicker.weekdays(locale).forEach {
                    Text(it, style = Type.bodyDim(dark).copy(fontSize = TypeScale.footnote.sp), textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
                }
            }
            DayPicker.weeks(month, locale).forEach { week ->
                Row(Modifier.fillMaxWidth()) {
                    week.forEach { day ->
                        Box(Modifier.weight(1f).heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
                            if (day != null) {
                                val offered = AddFlow.dayOffered(day, today)
                                val chosen = day == selected
                                Box(
                                    Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(if (chosen) Tok.accent(dark) else androidx.compose.ui.graphics.Color.Transparent, CircleShape)
                                        .clickable(enabled = offered, role = Role.Button, onClickLabel = AddFlow.dayLine(day, locale)) {
                                            onPick(day)
                                            onClose()
                                        }
                                        .semantics { contentDescription = AddFlow.dayLine(day, locale) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        day.dayOfMonth.toString(),
                                        style = Type.body(dark).copy(
                                            color = when {
                                                chosen -> Tok.onAccent(dark)
                                                !offered -> Tok.textFaint(dark)
                                                day == today -> Tok.accent(dark)
                                                else -> Tok.text(dark)
                                            },
                                            fontWeight = if (day == today || chosen) FontWeight.SemiBold else FontWeight.Normal,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** D-267: Pick a day's month, pure: its title, the weekday letters from the locale's first day, and its weeks (null
 *  outside the month). */
internal object DayPicker {
    const val PREVIOUS = "Previous month"
    const val NEXT = "Next month"

    fun title(month: YearMonth, locale: java.util.Locale): String = DateTimeFormatter.ofPattern("MMMM yyyy", locale).format(month)

    fun firstDay(locale: java.util.Locale): DayOfWeek = WeekFields.of(locale).firstDayOfWeek

    fun weekdays(locale: java.util.Locale): List<String> =
        (0 until 7).map { firstDay(locale).plus(it.toLong()).getDisplayName(java.time.format.TextStyle.NARROW, locale) }

    fun weeks(month: YearMonth, locale: java.util.Locale): List<List<LocalDate?>> {
        val first = month.atDay(1)
        val lead = (first.dayOfWeek.value - firstDay(locale).value + 7) % 7
        val cells = List(lead) { null } + (1..month.lengthOfMonth()).map { month.atDay(it) }
        return cells.chunked(7).map { it + List(7 - it.size) { null } }
    }
}

@Composable
private fun rememberCategoryTree(): CategoryTree =
    androidx.compose.runtime.remember { ffiCategoryTreeDefault() }

/** What follows the people for a kind: its hint (A6, A8: [AddSheetCopy.hint], one table with iOS's; D-267: drawn under
 *  the split control instead, so [hint] is false there), and Itemised's lines, each a list card of its amount and a
 *  switch row per person, then "Add line" and the Tax and Tip card. D-225 T7 (Design 11). */
@Composable
private fun SplitKindExtras(
    draft: SplitDraft,
    members: List<Pair<String, String>>,
    dark: Boolean,
    onDraft: (SplitDraft) -> Unit,
    hint: Boolean = true,
) {
    val numeric = Type.numeric(TypeScale.shareInput, dark = dark)
    val decimal = KeyboardOptions(keyboardType = KeyboardType.Decimal)
    if (hint) AddSheetCopy.hint(draft)?.let { Text(Type.kicker(it), style = Type.microLabel(dark)) }
    when (draft) {
        is SplitDraft.Itemised -> {
            fun line(index: Int, change: (SplitDraft.LineDraft) -> SplitDraft.LineDraft) =
                onDraft(draft.copy(lines = draft.lines.mapIndexed { i, l -> if (i == index) change(l) else l }))
            draft.lines.forEachIndexed { index, line ->
                ListCard(dark) {
                    row {
                        FieldRow(line.amount, { text -> line(index) { it.copy(amount = text) } }, "Line amount",
                            dark, style = numeric, keyboard = decimal)
                    }
                    members.forEach { (id, name) ->
                        row {
                            ListRow(
                                "Line for $name", dark,
                                trailing = RowTrailing.Toggle(id in line.who) { on ->
                                    line(index) { it.copy(who = if (on) it.who + id else it.who - id) }
                                },
                            )
                        }
                    }
                }
            }
            SecondaryAction("Add line", dark) { onDraft(draft.copy(lines = draft.lines + SplitDraft.LineDraft())) }
            ListCard(dark) {
                row { FieldRow(draft.tax, { onDraft(draft.copy(tax = it)) }, "Tax", dark, style = numeric, keyboard = decimal) }
                row { FieldRow(draft.tip, { onDraft(draft.copy(tip = it)) }, "Tip", dark, style = numeric, keyboard = decimal) }
            }
        }
        is SplitDraft.Exact, SplitDraft.Equal, is SplitDraft.Percentage, is SplitDraft.Shares, is SplitDraft.Adjustment,
        SplitDraft.PayerOnly -> Unit
    }
}
