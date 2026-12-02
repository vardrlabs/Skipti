package com.vardrlabs.skipti

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import uniffi.skipti_core.CurrencyAmountOut
import uniffi.skipti_core.CurrencySpendingOut
import uniffi.skipti_core.OverviewInsightsOut
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * D-268 (decisions 364, 372 to 376): the Balance tab's sky, its growing hero's decisions and its end-of-page scene.
 * The twin of iOS's `BalanceSky` and `BalanceHero` (OverviewScreen.swift); BalanceSkyTest reads that file and compares
 * every value and word. Values from .drafts/052/u5/sky_floors.py (the star strength) and the approved prototype
 * (.drafts/052/balance/balance-v1.html, version 13: sizes, copy, the chip's film), never by hand.
 */
object BalanceSky {
    /** Decision 388: the star field draws at the PROTOTYPE's strength (each star twinkle x fade x this), and Balance's
     *  page-ground words are star zones instead ([starZone]; D-268's first version held the stars to 0.19 for the words:
     *  commit 1642305d). */
    const val STAR_STRENGTH = 1.0

    /** Where a glass card cannot blur the art behind it (below API 31: the film alone), the stars draw at this: the
     *  largest strength at which every word on unblurred glass keeps its floor over a star at its peak. Decision 393
     *  re-derived it over Balance's brighter curtains (sky_floors.py --393: 0.47; 0.48 fails owed, 4.450; decision 388
     *  had 0.54 over the page curtains). Where the glass blurs (20 dp), a star keeps about 1% of its alpha under it and
     *  every floor holds at 1.0 (textDim 5.403 over the curtains at `auroraBalanceCurtains`). */
    const val NO_BLUR_STAR_STRENGTH = 0.47

    fun starStrength(glassBlurs: Boolean): Double = if (glassBlurs) STAR_STRENGTH else NO_BLUR_STAR_STRENGTH

    /** D-272 (decision 411, direction A "Calm"): ONE soft fade from the top of Balance's night sky replaces decision
     *  393's per-run scrims (each word on its own dark patch). Tok.bg is drawn over the curtains and the stars, the sky's
     *  last layer and fixed to the screen like the sky, its alpha falling linearly from [VEIL_TOP] at the sky's top to
     *  [VEIL_TOP] x [VEIL_SHAPE_MID] / [VEIL_SHAPE_TOP] at [VEIL_MID] of the fade, and to 0 at [VEIL_SHAPE_END] /
     *  [VEIL_SHAPE_SCREEN] of the sky's height: the approved artboard's `.veil` (0.62 at the top, 0.40 at 55%, 0 at 560
     *  of its 844), its shape kept. The top alpha is derived (.drafts/052/u5/sky_floors.py --272): the least at which
     *  EVERY row of the sky holds text 7:1, textDim 4.5:1 and groundAccent 4.5:1 (the link) over its brightest
     *  stacked-curtain pixel at `auroraBalanceCurtains`, with the most a star can still reach into a word's bounds through
     *  the star mask, 8-bit: 0.56 (textDim 4.531 at 92 pt; 0.55 fails, 4.471). Every row, because the page scrolls over
     *  the fixed fade and any word (a section label) can sit at any height. None at dawn ([VEIL_LIGHT]: the dawn page
     *  keeps every floor bare, no stars). */
    const val VEIL_TOP = 0.56
    const val VEIL_LIGHT = 0.0
    const val VEIL_MID = 0.55
    const val VEIL_SHAPE_TOP = 0.62
    const val VEIL_SHAPE_MID = 0.40
    const val VEIL_SHAPE_END = 560.0
    const val VEIL_SHAPE_SCREEN = 844.0

    /** The fade's top alpha for this theme and mode: Balance's night sky only (Aurora dark). */
    fun veilTop(theme: AppTheme, dark: Boolean): Double = when {
        !shows(theme) -> 0.0
        !dark -> VEIL_LIGHT
        else -> VEIL_TOP
    }

    /** The fade's stops, top first: (fraction of the sky's height, alpha). Both phones draw exactly these, linear between
     *  (a gradient of one colour, so premultiplied or not makes no difference). */
    fun veilStops(top: Double): List<Pair<Double, Double>> {
        val end = VEIL_SHAPE_END / VEIL_SHAPE_SCREEN
        return listOf(0.0 to top, VEIL_MID * end to top * VEIL_SHAPE_MID / VEIL_SHAPE_TOP, end to 0.0)
    }

    /** The fade's alpha at fraction [f] of the sky's height (the stops, linear between; 0 below the last). */
    fun veilAlpha(top: Double, f: Double): Double {
        val stops = veilStops(top)
        if (f <= stops.first().first) return stops.first().second
        for ((a, b) in stops.zipWithNext()) {
            if (f <= b.first) return a.second + (b.second - a.second) * (f - a.first) / (b.first - a.first)
        }
        return 0.0
    }

    /** Decision 393's star mask, kept by D-272: the fade alone cannot hold a star (text keeps 7:1 over an unmasked
     *  star's core only under a fade of 0.70, sky_floors.py --272), so every word run on the night sky is still a ZONE
     *  ([starZone]): the stars are shaded out of its core (its bounds + [ZONE_PAD] dp), the mask falling to nothing over
     *  [ZONE_FEATHER] dp ([starShade]). No scrim of its own any more. */
    const val ZONE_PAD = 4
    const val ZONE_FEATHER = 16

    /** Whether word runs report zones: where the star field draws (Balance's night sky). */
    fun zones(theme: AppTheme, dark: Boolean): Boolean = shows(theme) && dark

    /** Decision 393 (I2): the star mask. A star at ([x], [y]) keeps this share of its alpha: 1 minus the strongest mask
     *  of the words' [zones] (all in one frame, px). A zone's core is its bounds plus [pad], where the mask is 1 (no
     *  star); outside it the mask falls to 0 by smoothstep over [feather] of distance from the core. The twin of iOS's
     *  `BalanceSky.starShade`. */
    fun starShade(x: Float, y: Float, zones: List<Rect>, pad: Float, feather: Float): Double {
        var m = 0.0
        for (z in zones) {
            val dx = max(max(z.left - pad - x, x - z.right - pad), 0f)
            val dy = max(max(z.top - pad - y, y - z.bottom - pad), 0f)
            val d = kotlin.math.hypot(dx, dy)
            val mz = if (d <= 0f) 1.0 else 1.0 - smoothstep(d / feather.toDouble())
            if (mz > m) m = mz
            if (m >= 1.0) break
        }
        return 1.0 - m
    }

    /** 3u^2 - 2u^3 on u clamped to [0, 1]. */
    fun smoothstep(u: Double): Double {
        val c = u.coerceIn(0.0, 1.0)
        return c * c * (3 - 2 * c)
    }

    /** The scene's side reach: the content column's two 16 dp sides, which the scene cancels to run edge to edge (the
     *  prototype's `calc(100% + 40px)` cancels its 20 px page padding). */
    const val SIDE = 16

    /** Balance's own sky and scene are Aurora's alone; Norse and Vardr Labs keep their page art (decision 375). */
    fun shows(theme: AppTheme): Boolean = Ground.of(theme) == Ground.CURTAINS

    /** The sky a tab page draws: Balance's own at the tab's root (no group page or Your spending over it). */
    fun sky(balanceRoot: Boolean): PageSky = if (balanceRoot) PageSky.BALANCE else PageSky.PAGE

    /** A star's alpha at engine time [t]: max(0, twinkle x fade) x [strength]; the still frame is every star at its
     *  base (the prototype's still), never the formula at any one time. */
    fun starAlpha(s: BalanceScene.Star, t: Double, still: Boolean, strength: Double = STAR_STRENGTH): Double {
        val tw = if (still) BalanceScene.stillTwinkle(s) else BalanceScene.twinkle(s, t)
        return max(0.0, tw * BalanceScene.fade(s)) * strength
    }

    /** The star's cross flare alpha (each bar), at the same strength. */
    fun flareAlpha(s: BalanceScene.Star, t: Double, still: Boolean, strength: Double = STAR_STRENGTH): Double {
        val tw = if (still) BalanceScene.stillTwinkle(s) else BalanceScene.twinkle(s, t)
        return BalanceScene.flare(s, tw) * strength
    }

    /** The scene's box height, px, for a box [widthPx] wide: [BalanceScene.HEIGHT] dp, and taller on a screen wider
     *  than the viewBox's 392 dp, in proportion, so the drawing is never cropped at its top (a crop there cuts the
     *  aurora's fade-in mid-ramp and leaves a seam against the sky: seen on the 411 dp look); a narrower screen keeps
     *  330 and crops the sides (`slice`). */
    fun sceneHeightPx(widthPx: Float, density: Float): Int {
        val heightPx = BalanceScene.HEIGHT.toFloat() * density
        return (heightPx * max(1f, widthPx / (BalanceScene.WIDTH.toFloat() * density))).roundToInt()
    }

    /** The scene's viewBox to its box, `xMidYMax slice` (cover, anchored at the bottom centre): the scale in px per
     *  viewBox unit and the origin's offset. */
    data class Fit(val scale: Float, val x: Float, val y: Float)

    fun fit(widthPx: Float, heightPx: Float): Fit {
        val s = max(widthPx / BalanceScene.WIDTH.toFloat(), heightPx / BalanceScene.HEIGHT.toFloat())
        return Fit(s, (widthPx - BalanceScene.WIDTH.toFloat() * s) / 2f, heightPx - BalanceScene.HEIGHT.toFloat() * s)
    }

    /** A layer's blur: the table's Gaussian standard deviation in viewBox units, scaled to px, then Android's blur
     *  radius through the shared conversion ([ArtBlur], decision 393). iOS's twin passes the scaled sigma over
     *  `ArtBlur.gain`. */
    fun blurRadiusPx(sigma: Double, scalePx: Float): Float = ArtBlur.radiusPx(sigma.toFloat() * scalePx)

    /** Decision 393 (M2): [BalanceScene.value] written into [out] (its stride long) instead of a new list, so the scene
     *  evaluates each anim once a frame into buffers built once. The same arithmetic as the one evaluator (BalanceSkyTest
     *  compares the two for every anim over the scene's period). */
    fun animInto(anim: BalanceScene.Anim, t: Double, out: DoubleArray) {
        val n = BalanceScene.stride(anim.kind)
        val raw = (t - anim.begin).rem(anim.period)
        val u = (if (raw < 0) raw + anim.period else raw) / anim.period
        var k = 0
        while (k < anim.keyTimes.size - 2 && u >= anim.keyTimes[k + 1]) k += 1
        val span = anim.keyTimes[k + 1] - anim.keyTimes[k]
        val f = if (span <= 0) 0.0 else kotlin.math.min(1.0, max(0.0, (u - anim.keyTimes[k]) / span))
        for (i in 0 until n) {
            val a = anim.values[k * n + i]
            val b = anim.values[(k + 1) * n + i]
            out[i] = a + (b - a) * f
        }
    }

    /** How far a blurred layer's offscreen reaches past the scene's box, px: three of its sigmas, so the blur reads
     *  what the viewBox draws outside the box (SVG's filter region does). */
    fun blurMarginPx(sigma: Double, scalePx: Float): Int = ceil(3 * sigma * scalePx).toInt()
}

/** D-268, D-272 (decision 411, direction A "Calm"): the hero's words, one place; the twin of iOS's `BalanceHeroCopy`.
 *  The kicker is one short line now that the context line says "across N groups" (decision 411's artboard). */
object BalanceHeroCopy {
    /** The kicker over the big number, and the word under each of the mixed state's two amounts (colour is never the
     *  only carrier; SPEC 11.2). */
    const val OWED = "You're owed"
    const val OWE = "You owe"
    /** The two facts' titles (decision 372's group rows, the artboard's words). */
    const val OWES_YOU_MOST = "Owes you most"
    const val YOU_OWE_MOST = "You owe most"
    /** The context line's two parts: "across 3 groups" and "you spent $525.50 this month" (decision 373's read). */
    const val ACROSS = "across"
    const val SPENT_BEFORE = "you spent"
    const val SPENT_AFTER = "this month"
    /** The text link beside Settle up: "See all 3 groups"; with one group, "See your group". */
    const val SEE_ALL = "See all"
    const val SEE_ONE = "See your group"
    /** A fact's group that core could not name (GroupInsightOut.groupName null): never its id. */
    const val A_GROUP = "A group"
    const val OPEN_GROUP = "Opens the group"
    const val OPEN_GROUPS = "Opens Groups"
    const val SETTLE_HINT = "Opens Settle up"

    fun acrossLine(groups: Int) = "$ACROSS ${OverviewCopy.groups(groups)}"
    fun spentLine(formatted: String) = "$SPENT_BEFORE $formatted $SPENT_AFTER"
    fun seeAllLine(groups: Int) = if (groups == 1) SEE_ONE else "$SEE_ALL ${OverviewCopy.groups(groups)}"
}

/** D-268, D-272: the hero's decisions, pure (the shells draw them). The twin of iOS's `BalanceHero`. */
object BalanceHero {
    enum class State { OWED, OWE, MIXED, SETTLED }

    /** Owed when every total is yours to get back, owe when every one is yours to pay, mixed when both, settled when
     *  core has no total (decision 381: a zero total is not one). */
    fun state(totals: List<CurrencyAmountOut>): State = when {
        totals.isEmpty() -> State.SETTLED
        totals.all { it.amountMinor > 0 } -> State.OWED
        totals.all { it.amountMinor < 0 } -> State.OWE
        else -> State.MIXED
    }

    /** D-272: one short kicker over the one big number. The mixed state has none (each of its two amounts carries its
     *  own word, so a kicker would only repeat them) and the settled state none (its line says it). */
    fun kicker(state: State): String? = when (state) {
        State.OWED -> BalanceHeroCopy.OWED
        State.OWE -> BalanceHeroCopy.OWE
        State.MIXED, State.SETTLED -> null
    }

    /** The big amounts, in core's order: owed and owe draw core's first total; mixed the first total you get back and
     *  the first you owe (the prototype's two); settled none. */
    fun amounts(totals: List<CurrencyAmountOut>): List<CurrencyAmountOut> = when (state(totals)) {
        State.OWED, State.OWE -> listOf(totals.first())
        State.MIXED -> listOfNotNull(totals.firstOrNull { it.amountMinor > 0 }, totals.firstOrNull { it.amountMinor < 0 })
            .sortedBy { totals.indexOf(it) }
        State.SETTLED -> emptyList()
    }

    /** Every other total (currencies are never converted, so none is ever hidden), in core's order. D-272: drawn as one
     *  quiet line under the big number (today's "You get back ..." / "You owe ..." words), where D-268 drew chips. */
    fun others(totals: List<CurrencyAmountOut>): List<CurrencyAmountOut> {
        val shown = amounts(totals)
        return totals.filter { t -> shown.none { it === t } }
    }

    enum class Kind(val key: String) { OWED_MOST("owed"), OWE_MOST("owe") }

    /** D-272: one fact (decision 372's group row, amended by 380): its kind, its title, the group, the amount (core's
     *  minor units, signed as core gave them), its currency and the group it opens. */
    data class Fact(val kind: Kind, val title: String, val value: String, val minor: Long, val currency: String, val groupId: String)

    /** The facts that have something to say, owes-you first: core's (decisions 372, 380); a missing one leaves one fact
     *  or none; none when settled. D-272: "Spent this month" is no longer a row (it is folded into the context line). */
    fun facts(state: State, insights: OverviewInsightsOut?): List<Fact> {
        if (state == State.SETTLED) return emptyList()
        val out = mutableListOf<Fact>()
        insights?.owedMost?.let {
            out += Fact(Kind.OWED_MOST, BalanceHeroCopy.OWES_YOU_MOST, it.groupName ?: BalanceHeroCopy.A_GROUP, it.netMinor, it.currencyCode, it.groupId)
        }
        insights?.oweMost?.let {
            out += Fact(Kind.OWE_MOST, BalanceHeroCopy.YOU_OWE_MOST, it.groupName ?: BalanceHeroCopy.A_GROUP, it.netMinor, it.currencyCode, it.groupId)
        }
        return out
    }

    /** D-272: this month's spend is in the context line while the Spending card is on Home and the month has something
     *  (decision 373's read: the card's own view, its first currency). */
    fun spentShows(spent: CurrencySpendingOut?, spendingOnHome: Boolean): Boolean =
        spendingOnHome && spent != null && spent.totalMinor != 0L

    /** D-272: the context line's parts, joined by the theme's meta separator: the group count, then this month's spend
     *  ([spentFormatted]: core's money string, null when [spentShows] is false). */
    fun context(groups: Int, spentFormatted: String?): List<String> =
        listOfNotNull(BalanceHeroCopy.acrossLine(groups), spentFormatted?.let { BalanceHeroCopy.spentLine(it) })

    /** The amount a fact draws: core's string of its size (the direction is the title's, the dot's and the colour's; no
     *  sign is added in the shell). */
    fun shownMinor(fact: Fact): Long = abs(fact.minor)

    /** Settle up shows while there is something to settle (as the old hero button did). */
    fun settles(state: State): Boolean = state != State.SETTLED

    /** D-272: the hero's measures, dp (the approved artboard's CSS px): the extra above the kicker on top of the page
     *  stack's 14 (the artboard's 44 from the top row), the gap under the kicker, the amount to the context line (its 4 +
     *  6), the facts' top, gap, padding, corner and line gap, the dot and its gap, the actions' top and gap, the room
     *  under the hero (with the stack's 14 and the label's 4, the artboard's 34 to "Your ledgers"), the mixed amounts'
     *  gap. [HEADLINE_END]: the date and greeting stop short of the bar's account glyph: its centre's 41 from the edge,
     *  half its 48 target and the bar's 8 title gap, less the page's 16 side. */
    const val HERO_ABOVE = 30
    const val GAP = 4
    const val CONTEXT_ABOVE = 10
    const val FACTS_ABOVE = 26
    const val FACT_GAP = 10
    const val FACT_PAD = 14
    const val FACT_RADIUS = 18
    const val FACT_LINE_GAP = 4
    const val DOT = 6
    const val DOT_GAP = 6
    const val ACTIONS_ABOVE = 16
    const val ACTION_GAP = 16
    const val HERO_BELOW = 16
    const val TWO_GAP = 18
    const val HEADLINE_END = 57
    /** The big amount's tracking, em (the artboard's -1.8 px at 58, about -0.03 em). */
    const val AMOUNT_TRACKING = -0.03f
}

/** D-272 (decision 393's zone, its scrim gone): one word run on Balance's night sky reports its zone ([LocalWordZones]:
 *  the field shades the stars out of it), so no star ever lies under a word; the soft fade from the top of the sky
 *  ([BalanceSky.veilStops]) keeps the curtains under every word to its floor. Put it on the run itself (a Text or a tight
 *  stack of them). Nothing where the field does not draw (Norse, Vardr Labs, dawn). The twin of iOS's `starZone()`. */
fun Modifier.starZone(dark: Boolean): Modifier = composed {
    if (!BalanceSky.zones(Appearance.theme, dark)) return@composed Modifier
    val zones = LocalWordZones.current ?: return@composed Modifier
    val key = remember { Any() }
    DisposableEffect(zones) { onDispose { zones.rects.remove(key) } }
    Modifier.onGloballyPositioned { c ->
        val r = Rect(c.positionInWindow(), c.size.toSize())
        if (zones.rects[key] != r) zones.rects[key] = r
    }
}

/** D-268: a column whose children stack [spacing] apart from the top and whose LAST child (the scene) sits at the
 *  bottom of a column taller than its content, so the scene ends the page even when the page is short. */
class EndAnchored(private val gapDp: Dp) : Arrangement.Vertical {
    override val spacing: Dp get() = gapDp

    override fun Density.arrange(totalSize: Int, sizes: IntArray, outPositions: IntArray) {
        val gap = gapDp.roundToPx()
        var y = 0
        for (i in sizes.indices) {
            outPositions[i] = y
            y += sizes[i] + gap
        }
        if (sizes.isNotEmpty()) {
            val last = sizes.size - 1
            outPositions[last] = max(outPositions[last], totalSize - sizes[last])
        }
    }
}

/** Decision 393 (I2): where Balance's words sit, so the star field shades its stars down there (and only there): each
 *  word run that wears [starZone] reports its bounds in window px, keyed by the run; the sky's draw reads them (a state
 *  read, so a scroll redraws the field even when the art is still). Provided once for the window, beside the art
 *  holder. The twin of iOS's `WordZonesKey` preference. */
class WordZones {
    internal val rects = mutableStateMapOf<Any, Rect>()

    /** The zones moved into a frame whose origin sits at ([ox], [oy]) in the window. */
    fun local(ox: Float, oy: Float): List<Rect> = rects.values.map { it.translate(-ox, -oy) }
}

val LocalWordZones = staticCompositionLocalOf<WordZones?> { null }

/** D-268: Balance's star field drawn over the curtains (night only): each star a disc of its radius in dp at its
 *  place (fractions of the sky), [BalanceScene.STAR_COLOUR] at [BalanceSky.starAlpha]; a flaring star's two bars
 *  ([BalanceScene.FLARE_LENGTH] x radius by [BalanceScene.FLARE_THICKNESS] dp) over it. [still]: the base frame.
 *  Decision 393: each star times [BalanceSky.starShade] at its centre, against the words' [zones] (px, this frame). */
class BalanceStars(
    private val t: Double,
    private val still: Boolean,
    private val strength: Double = BalanceSky.STAR_STRENGTH,
    private val zones: List<Rect> = emptyList(),
) {
    fun DrawScope.draw() {
        val c = BalanceScene.STAR_COLOUR
        val colour = Color(c.r, c.g, c.b)
        val thick = BalanceScene.FLARE_THICKNESS.toFloat().dp.toPx()
        val pad = BalanceSky.ZONE_PAD.dp.toPx()
        val feather = BalanceSky.ZONE_FEATHER.dp.toPx()
        for (s in BalanceScene.STARS) {
            val x = size.width * s.x.toFloat()
            val y = size.height * s.y.toFloat()
            val shade = if (zones.isEmpty()) 1.0 else BalanceSky.starShade(x, y, zones, pad, feather)
            if (shade <= 0.0) continue
            val a = (BalanceSky.starAlpha(s, t, still, strength) * shade).toFloat()
            if (a <= 0f) continue
            val r = s.radius.toFloat().dp.toPx()
            drawCircle(colour, radius = r, center = Offset(x, y), alpha = a.coerceAtMost(1f))
            val f = (BalanceSky.flareAlpha(s, t, still, strength) * shade).toFloat()
            if (f > 0f) {
                val half = r * BalanceScene.FLARE_LENGTH.toFloat() / 2f
                drawRect(colour, topLeft = Offset(x - half, y - thick / 2f), size = androidx.compose.ui.geometry.Size(half * 2f, thick), alpha = f.coerceAtMost(1f))
                drawRect(colour, topLeft = Offset(x - thick / 2f, y - half), size = androidx.compose.ui.geometry.Size(thick, half * 2f), alpha = f.coerceAtMost(1f))
            }
        }
    }
}

/** D-272 (decision 411): the soft fade from the top of Balance's night sky: Tok.bg at [BalanceSky.veilStops] of [top],
 *  top to bottom of the sky (the art's bled area: the whole window, the frame the curtains are posed in). Its brush is
 *  built once per height, never per frame. The twin of iOS's `BalanceVeil`. */
class BalanceVeil(private val top: Double, private val colour: Color) {
    private var height = -1f
    private var brush: Brush = SolidColor(Color.Transparent)

    fun brush(heightPx: Float): Brush {
        if (heightPx != height) {
            height = heightPx
            val stops = BalanceSky.veilStops(top).map { (f, a) -> f.toFloat() to colour.copy(alpha = a.toFloat()) }
            brush = Brush.verticalGradient(*stops.toTypedArray(), startY = 0f, endY = heightPx)
        }
        return brush
    }
}

/** D-268: what the scene draws with that does not change per frame, built once: every shape's path in viewBox units
 *  (Compose's PathParser, the absolute M L C Q Z the table holds) and, per mode, its fill and stroke brushes; the
 *  paints the composited layers use. */
class BalanceSceneCache {
    val paths: List<List<Path>> = BalanceScene.LAYERS.map { l -> l.shapes.map { PathParser().parsePathString(it.d).toPath() } }
    private val brushes = HashMap<Boolean, List<List<Pair<Brush?, Brush?>>>>()
    internal val paint = Paint()
    /** A pass's own paint: a pass composites inside its layer's, so the two never share one. */
    internal val passPaint = Paint()

    fun brushes(night: Boolean): List<List<Pair<Brush?, Brush?>>> = brushes.getOrPut(night) {
        BalanceScene.LAYERS.map { l -> l.shapes.map { brush(it.fill, night) to brush(it.stroke, night) } }
    }

    /** Decision 393 (M2): each pass's tint as a brush, per mode, built once (was a SolidColor per shape a frame). */
    private val tints = HashMap<Boolean, List<List<Brush>>>()

    fun tints(night: Boolean): List<List<Brush>> = tints.getOrPut(night) {
        BalanceScene.LAYERS.map { l -> l.passes.map { SolidColor(colour(if (night) it.nightTint else it.dawnTint)) } }
    }

    /** Decision 393 (M2): every anim's value at the frame's time, one buffer each (its stride), filled in place once a
     *  frame by [evaluate] (was a new list per shape per anim a frame: 188 shapes at 30 fps). */
    internal val anims: Array<DoubleArray> = Array(BalanceScene.ANIMS.size) { DoubleArray(BalanceScene.stride(BalanceScene.ANIMS[it].kind)) }

    fun evaluate(t: Double) {
        for (i in BalanceScene.ANIMS.indices) BalanceSky.animInto(BalanceScene.ANIMS[i], t, anims[i])
    }

    /** Decision 393 (M2): each shape's stroke style (width, cap, miter 4), built once. */
    internal val strokes: List<List<Stroke?>> = BalanceScene.LAYERS.map { l ->
        l.shapes.map {
            if (it.width > 0) Stroke(it.width.toFloat(), miter = 4f, cap = if (it.cap == BalanceScene.Cap.ROUND) StrokeCap.Round else StrokeCap.Butt, join = StrokeJoin.Miter) else null
        }
    }

    /** Decision 393 (M2): what depends on the box's size, built again only when it changes: the fit, each faded layer's
     *  ramp brush and each blurred layer's blur (API 31+). */
    private var sizedFor = androidx.compose.ui.geometry.Size.Unspecified
    internal var fit = BalanceSky.Fit(1f, 0f, 0f)
    internal var fades: List<Brush?> = emptyList()
    internal var blurs: List<androidx.compose.ui.graphics.RenderEffect?> = emptyList()

    fun sized(size: androidx.compose.ui.geometry.Size) {
        if (size == sizedFor) return
        sizedFor = size
        val f = BalanceSky.fit(size.width, size.height)
        fit = f
        fades = BalanceScene.LAYERS.map { l ->
            if (l.fadeTo > l.fadeFrom) {
                Brush.verticalGradient(
                    0f to Color.Transparent, 1f to Color.Black,
                    startY = f.y + l.fadeFrom.toFloat() * f.scale, endY = f.y + l.fadeTo.toFloat() * f.scale,
                )
            } else {
                null
            }
        }
        blurs = BalanceScene.LAYERS.map { l ->
            val r = BalanceSky.blurRadiusPx(l.blur, f.scale)
            if (l.blur > 0 && Build.VERSION.SDK_INT >= 31 && r > 0f) BlurEffect(r, r, TileMode.Decal) else null
        }
    }

    companion object {
        fun colour(c: BalanceScene.Colour) = Color(c.r, c.g, c.b, c.a)

        /** A paint as a brush in viewBox units; [BalanceScene.Paint.None] and [BalanceScene.Paint.Tint] are null (the
         *  tint is the pass's colour, drawn as a solid colour). */
        fun brush(p: BalanceScene.Paint, night: Boolean): Brush? = when (p) {
            BalanceScene.Paint.None, BalanceScene.Paint.Tint -> null
            is BalanceScene.Paint.Solid -> SolidColor(colour(if (night) p.night else p.dawn))
            is BalanceScene.Paint.Linear -> Brush.verticalGradient(
                colorStops = p.stops.map { it.at.toFloat() to colour(if (night) it.night else it.dawn) }.toTypedArray(),
                startY = p.y0.toFloat(), endY = p.y1.toFloat(),
            )
            is BalanceScene.Paint.Radial -> Brush.radialGradient(
                colorStops = p.stops.map { it.at.toFloat() to colour(if (night) it.night else it.dawn) }.toTypedArray(),
                center = Offset(p.cx.toFloat(), p.cy.toFloat()), radius = p.r.toFloat(),
            )
        }
    }
}

/** D-268 (decisions 364, 374): the end-of-page scene, Aurora only, the scroller's last child: the screen's full width
 *  (it cancels the column's sides), [BalanceScene.HEIGHT] dp tall, its last [overlap] (the column's bottom padding:
 *  the tab bar's height and the gap under the content) running under the tab bar. Decorative: no semantics. Drawn
 *  from the shared tables at the art's time on the shared 30 fps grid ([artCanvas]); still at [BalanceScene.STILL]
 *  (the sparkler glowing, sparks mid-flight) under Reduce Motion, Less motion and power saving. */
@Composable
fun BalanceSceneView(dark: Boolean, overlap: Dp) {
    val cache = remember { BalanceSceneCache() }
    // One offscreen per blurred layer (the aurora, the mist, the far range), in the table's order.
    val blurred = remember { BalanceScene.LAYERS.indices.filter { BalanceScene.LAYERS[it].blur > 0 } }
    val l0 = rememberGraphicsLayer()
    val l1 = rememberGraphicsLayer()
    val l2 = rememberGraphicsLayer()
    val offscreens = remember(l0, l1, l2) { listOf(l0, l1, l2) }
    check(blurred.size <= offscreens.size) { "the scene has more blurred layers than offscreens" }
    Box(
        Modifier
            .layout { m, c ->
                val side = BalanceSky.SIDE.dp.roundToPx()
                val w = c.maxWidth + 2 * side
                val h = BalanceSky.sceneHeightPx(w.toFloat(), density)
                val p = m.measure(Constraints.fixed(w, h))
                layout(c.maxWidth, (h - overlap.roundToPx()).coerceAtLeast(0)) { p.place(-side, 0) }
            }
            .clearAndSetSemantics {}
            .artCanvas(BalanceScene.STILL) { t -> drawScene(t, dark, cache, blurred, offscreens) },
    )
}

/** The whole scene at [t], back to front, by the table's contract (BalanceScene.swift's header): each layer's shapes
 *  (once, or once per pass, the pass's offset outermost and its tint for `.tint` paints, each pass one composited
 *  layer at its opacity), each shape's anims outermost first; then the layer blurred (API 31+; below it unblurred, as
 *  today's art), at its opacity, faded in from fadeFrom to fadeTo, nothing below cut. Clipped to the box (SVG's
 *  viewport). Fill then stroke at the shape's opacity each (the three filled-and-stroked shapes under 1 lie inside a
 *  one-colour silhouette; Task 2's contract). Strokes miter at 4 (SVG's limit). */
internal fun DrawScope.drawScene(t: Double, night: Boolean, cache: BalanceSceneCache, blurred: List<Int>, offscreens: List<GraphicsLayer>) {
    cache.sized(size)
    val fit = cache.fit
    val brushes = cache.brushes(night)
    cache.evaluate(t)
    clipRect {
        for ((li, layer) in BalanceScene.LAYERS.withIndex()) {
            val alpha = (if (night) layer.night else layer.dawn).toFloat()
            if (alpha <= 0f) continue
            val body: DrawScope.() -> Unit = {
                withTransform({ translate(fit.x, fit.y); scale(fit.scale, fit.scale, Offset.Zero) }) {
                    drawLayerShapes(li, layer, night, cache, brushes)
                }
            }
            val slot = blurred.indexOf(li)
            val faded = layer.fadeTo > layer.fadeFrom
            val cut = layer.cut < BalanceScene.HEIGHT
            val cutPx = fit.y + layer.cut.toFloat() * fit.scale
            clipRect(bottom = if (cut) cutPx else size.height) {
                if (slot < 0 && alpha >= 1f && !faded) {
                    body()
                } else {
                    composite(alpha, cache.paint) {
                        if (slot >= 0) {
                            val gl = offscreens[slot]
                            val margin = BalanceSky.blurMarginPx(layer.blur, fit.scale)
                            gl.renderEffect = cache.blurs[li]
                            gl.topLeft = IntOffset(-margin, -margin)
                            gl.record(this, layoutDirection, IntSize(size.width.roundToInt() + 2 * margin, size.height.roundToInt() + 2 * margin)) {
                                translate(margin.toFloat(), margin.toFloat()) { body() }
                            }
                            drawLayer(gl)
                        } else {
                            body()
                        }
                        val ramp = cache.fades[li]
                        if (faded && ramp != null) drawRect(ramp, blendMode = BlendMode.DstIn)
                    }
                }
            }
        }
    }
}

/** Draws [block] composited as one layer at [alpha] (a layer's or a pass's opacity applies to the whole, never shape by
 *  shape: spruce 3's 0.9 shows no seams where its tiers overlap). */
private inline fun DrawScope.composite(alpha: Float, paint: Paint, block: DrawScope.() -> Unit) {
    paint.alpha = alpha
    drawIntoCanvas { it.saveLayer(Rect(Offset.Zero, size), paint) }
    block()
    drawIntoCanvas { it.restore() }
}

private fun DrawScope.drawLayerShapes(
    li: Int, layer: BalanceScene.Layer, night: Boolean, cache: BalanceSceneCache,
    brushes: List<List<Pair<Brush?, Brush?>>>,
) {
    if (layer.passes.isEmpty()) {
        for (si in layer.shapes.indices) drawShape(layer.shapes[si], cache.paths[li][si], brushes[li][si], null, cache.strokes[li][si], cache.anims, night)
        return
    }
    val tints = cache.tints(night)[li]
    for ((pi, pass) in layer.passes.withIndex()) {
        val a = (if (night) pass.night else pass.dawn).toFloat()
        if (a <= 0f) continue
        composite(a, cache.passPaint) {
            translate(pass.dx.toFloat(), pass.dy.toFloat()) {
                for (si in layer.shapes.indices) drawShape(layer.shapes[si], cache.paths[li][si], brushes[li][si], tints[pi], cache.strokes[li][si], cache.anims, night)
            }
        }
    }
}

private fun DrawScope.drawShape(
    shape: BalanceScene.Shape, path: Path, brush: Pair<Brush?, Brush?>, tint: Brush?, style: Stroke?, values: Array<DoubleArray>,
    night: Boolean,
) {
    // Decision 393 (M2): the anims' values were evaluated once this frame (the cache's buffers); nothing is allocated
    // here but the transform's lambda.
    var alpha = (if (night) shape.night else shape.dawn).toFloat()
    var line: DoubleArray? = null
    for (ai in shape.anims) {
        val kind = BalanceScene.ANIMS[ai].kind
        if (kind == BalanceScene.AnimKind.OPACITY) alpha *= values[ai][0].toFloat()
        if (kind == BalanceScene.AnimKind.LINE) line = values[ai]
    }
    if (alpha <= 0f) return
    val fill = brush.first ?: if (shape.fill == BalanceScene.Paint.Tint) tint else null
    val stroke = brush.second ?: if (shape.stroke == BalanceScene.Paint.Tint) tint else null
    val cap = if (shape.cap == BalanceScene.Cap.ROUND) StrokeCap.Round else StrokeCap.Butt
    withTransform({
        for (ai in shape.anims) {
            val anim = BalanceScene.ANIMS[ai]
            val v = values[ai]
            when (anim.kind) {
                BalanceScene.AnimKind.TRANSLATE -> translate(v[0].toFloat(), v[1].toFloat())
                BalanceScene.AnimKind.ROTATE -> rotate(v[0].toFloat(), Offset(anim.pivotX.toFloat(), anim.pivotY.toFloat()))
                BalanceScene.AnimKind.SCALE -> scale(v[0].toFloat(), v[0].toFloat(), Offset(anim.pivotX.toFloat(), anim.pivotY.toFloat()))
                BalanceScene.AnimKind.OPACITY, BalanceScene.AnimKind.LINE -> Unit
            }
        }
    }) {
        val l = line
        if (l != null) {
            if (stroke != null) {
                drawLine(stroke, Offset(l[0].toFloat(), l[1].toFloat()), Offset(l[2].toFloat(), l[3].toFloat()), shape.width.toFloat(), cap, alpha = alpha)
            }
        } else {
            if (fill != null) drawPath(path, fill, alpha = alpha)
            if (stroke != null && style != null) drawPath(path, stroke, alpha = alpha, style = style)
        }
    }
}
