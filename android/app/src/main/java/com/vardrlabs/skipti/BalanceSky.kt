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
     *  page-ground words sit on [skyScrim] instead (D-268's first version held the stars to 0.19 for the words: commit
     *  1642305d). */
    const val STAR_STRENGTH = 1.0

    /** Where a glass card cannot blur the art behind it (below API 31: the film alone), the stars draw at this: the
     *  largest strength at which every word on unblurred glass keeps its floor over a star at its peak. Decision 393
     *  re-derived it over Balance's brighter curtains (sky_floors.py --393: 0.47; 0.48 fails owed, 4.450; decision 388
     *  had 0.54 over the page curtains). Where the glass blurs (20 dp), a star keeps about 1% of its alpha under it and
     *  every floor holds at 1.0 (textDim 5.403 over the curtains at `auroraBalanceCurtains`). */
    const val NO_BLUR_STAR_STRENGTH = 0.47

    fun starStrength(glassBlurs: Boolean): Double = if (glassBlurs) STAR_STRENGTH else NO_BLUR_STAR_STRENGTH

    /** Decision 393 (I2, the twin review's L2; decision 388's block scrim read as a dark plate): every word run left on
     *  Balance's night sky (the title, the date and the greeting, the kicker, each amount with its word, the settled
     *  line and its detail, each section label, the empty state's words) is a ZONE: the stars are shaded out of its
     *  core (its bounds + [SCRIM_PAD] dp, the mask falling to nothing over [SCRIM_FEATHER] dp, [starShade]), and the run
     *  sits on its own small scrim only as strong as the CURTAINS there need: Tok.bg at [SCRIM_ALPHA_DARK], the least
     *  alpha at which text keeps 7:1 AND textDim 4.5:1 over the brightest stacked-curtain pixel at
     *  `auroraBalanceCurtains` plus the most a star can still reach into the bounds through the mask (a flare's tip,
     *  0.0057), 8-bit (sky_floors.py --393: 0.50 gives text 10.081 and textDim 4.521; 0.49 fails textDim, 4.465). The
     *  chips' words (on their film of text) need only [SCRIM_ALPHA_CHIP] (0.14: 4.5:1; 0.13 fails); the glass rows
     *  blur their own ground and get none. None at dawn ([SCRIM_ALPHA_LIGHT]: no stars, and the curtains keep every
     *  floor). The scrim fades over the same [SCRIM_FEATHER] in [SCRIM_RINGS] nested rounded rectangles (alpha by
     *  smoothstep), corners [SCRIM_CORNER] dp plus the ring's reach. */
    const val SCRIM_ALPHA_DARK = 0.50
    const val SCRIM_ALPHA_CHIP = 0.14
    const val SCRIM_ALPHA_LIGHT = 0.0
    const val SCRIM_PAD = 4
    const val SCRIM_FEATHER = 16
    const val SCRIM_RINGS = 8
    const val SCRIM_CORNER = 8

    /** The scrim's alpha for this theme and mode: Balance's sky only (Aurora); a chip's words need less ([chip]). */
    fun scrimAlpha(theme: AppTheme, dark: Boolean, chip: Boolean = false): Double = when {
        !shows(theme) -> 0.0
        !dark -> SCRIM_ALPHA_LIGHT
        chip -> SCRIM_ALPHA_CHIP
        else -> SCRIM_ALPHA_DARK
    }

    /** Each ring's own alpha, outermost first, so that drawn one over another (source-over) the alpha inside ring k
     *  is [alpha] x smoothstep((k + 1) / rings): the core is exactly [alpha]. */
    fun scrimRings(alpha: Double, rings: Int = SCRIM_RINGS): List<Double> {
        var before = 0.0
        return (0 until rings).map { k ->
            val u = (k + 1).toDouble() / rings
            val c = alpha * u * u * (3 - 2 * u)
            (1 - (1 - c) / (1 - before)).also { before = c }
        }
    }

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

/** D-268: the hero's words (decision 364's prototype, version 13), one place; the twin of iOS's `BalanceHeroCopy`. */
object BalanceHeroCopy {
    const val OWED = "You're owed, across all your groups"
    const val OWE = "You owe, across all your groups"
    const val MIXED = "Across all your groups"
    /** Under each of the mixed state's two amounts (colour is never the only carrier; SPEC 11.2). */
    const val OWED_WORD = "You're owed"
    const val OWE_WORD = "You owe"
    const val OWES_YOU_MOST = "Owes you the most"
    const val YOU_OWE_MOST = "You owe the most"
    const val SPENT = "Spent this month"
    /** A row's group that core could not name (GroupInsightOut.groupName null): never its id. */
    const val A_GROUP = "A group"
    const val OPEN_GROUP = "Opens the group"
    const val OPEN_SPENDING = "Opens Your spending"
    const val SETTLE_HINT = "Opens Settle up"
}

/** D-268: the growing hero's decisions, pure (the shells draw them). The twin of iOS's `BalanceHero`. */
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

    fun kicker(state: State): String? = when (state) {
        State.OWED -> BalanceHeroCopy.OWED
        State.OWE -> BalanceHeroCopy.OWE
        State.MIXED -> BalanceHeroCopy.MIXED
        State.SETTLED -> null
    }

    /** The big amounts, in core's order: owed and owe draw core's first total; mixed the first total you get back and
     *  the first you owe (the prototype's two); settled none. */
    fun amounts(totals: List<CurrencyAmountOut>): List<CurrencyAmountOut> = when (state(totals)) {
        State.OWED, State.OWE -> listOf(totals.first())
        State.MIXED -> listOfNotNull(totals.firstOrNull { it.amountMinor > 0 }, totals.firstOrNull { it.amountMinor < 0 })
            .sortedBy { totals.indexOf(it) }
        State.SETTLED -> emptyList()
    }

    /** Every other total, a chip each (today's "You get back ..." / "You owe ..."), in core's order. */
    fun others(totals: List<CurrencyAmountOut>): List<CurrencyAmountOut> {
        val shown = amounts(totals)
        return totals.filter { t -> shown.none { it === t } }
    }

    enum class Kind(val key: String) { OWED_MOST("owed"), OWE_MOST("owe"), SPENT("spent") }

    /** One insight row: its kind (its motion key), its two lines, the amount (core's minor units, signed as core gave
     *  them) and its currency; [groupId] for a group's row (the tap opens it). */
    data class Row(val kind: Kind, val title: String, val value: String, val minor: Long, val currency: String, val groupId: String?)

    /** The rows that have something to say, in the prototype's order. None when settled (one calm line). The group rows
     *  are core's (decisions 372, 380); "Spent this month" is the Spending card's own read and view (decision 373),
     *  only while the card is on Home and this month has something. */
    fun rows(
        state: State,
        insights: OverviewInsightsOut?,
        spent: CurrencySpendingOut?,
        viewLabel: String,
        spendingOnHome: Boolean,
    ): List<Row> {
        if (state == State.SETTLED) return emptyList()
        val out = mutableListOf<Row>()
        insights?.owedMost?.let {
            out += Row(Kind.OWED_MOST, BalanceHeroCopy.OWES_YOU_MOST, it.groupName ?: BalanceHeroCopy.A_GROUP, it.netMinor, it.currencyCode, it.groupId)
        }
        insights?.oweMost?.let {
            out += Row(Kind.OWE_MOST, BalanceHeroCopy.YOU_OWE_MOST, it.groupName ?: BalanceHeroCopy.A_GROUP, it.netMinor, it.currencyCode, it.groupId)
        }
        if (spendingOnHome && spent != null && spent.totalMinor != 0L) {
            out += Row(Kind.SPENT, BalanceHeroCopy.SPENT, viewLabel, spent.totalMinor, spent.currencyCode, null)
        }
        return out
    }

    /** The amount a row draws: core's string of its size (the direction is the title's, the arrow's and the colour's;
     *  no sign is added in the shell). */
    fun shownMinor(row: Row): Long = abs(row.minor)

    /** Settle up shows while there is something to settle (as the old hero button did). */
    fun settles(state: State): Boolean = state != State.SETTLED

    /** The hero chip's film and edge on Balance's sky (Aurora), the prototype's: text at these alphas. */
    fun chipFilm(dark: Boolean): Float = if (dark) 0.12f else 0.06f
    fun chipEdge(dark: Boolean): Float = if (dark) 0.14f else 0.08f

    /** The hero's measures, dp (the prototype's CSS px): the gap between its pieces, the extra above the rows and above
     *  the chips, the rows' gap, a row's padding, its tile, corner and glyph, the chips' gap and padding, the touch
     *  target of Settle up, the mixed amounts' gap. */
    const val GAP = 4
    const val ROWS_ABOVE = 10
    const val CHIPS_ABOVE = 8
    const val ROW_GAP = 8
    const val ROW_PAD_X = 13
    const val ROW_PAD_Y = 11
    const val ROW_SPACING = 12
    const val ROW_RADIUS = 16
    const val TILE = 34
    const val TILE_RADIUS = 11
    const val GLYPH = 18
    const val CHIP_GAP = 8
    const val CHIP_PAD_X = 14
    const val CHIP_PAD_Y = 10
    const val CHIP_TARGET = 48
    const val TWO_GAP = 18
    /** The big amount's tracking, em (the prototype's -0.03em). */
    const val AMOUNT_TRACKING = -0.03f
}

/** Decision 393 (388's scrim, per run): one word run on Balance's sky. The run reports its zone ([LocalWordZones]: the
 *  field shades the stars out of it) and sits on its own soft, borderless scrim, part of its layout (it moves with it):
 *  Tok.bg at [BalanceSky.scrimAlpha] (a chip's words: [chip]), its core [BalanceSky.SCRIM_PAD] dp past the node's
 *  bounds, fading over [BalanceSky.SCRIM_FEATHER] dp in [BalanceSky.scrimRings]. Put it on the run itself (a Text or a
 *  tight stack of them), never on a full-width block. Nothing where the alpha is 0 (Norse, Vardr Labs, dawn: no stars
 *  there either). The twin of iOS's `skyScrim`. */
fun Modifier.skyScrim(dark: Boolean, chip: Boolean = false): Modifier = composed {
    val alpha = BalanceSky.scrimAlpha(Appearance.theme, dark, chip)
    if (alpha <= 0.0) return@composed Modifier
    val colour = Tok.bg(dark)
    val rings = remember(alpha) { BalanceSky.scrimRings(alpha) }
    // Decision 393: the run reports its zone, so the field shades the stars under it. Behind a tab root's large title
    // (the verify review's Minor 1) the scrim fades as the title folds and its zone goes once the title is under the bar,
    // so nothing dark shows through the bar's glass.
    val zones = LocalWordZones.current
    val fold = LocalLargeTitleFold.current
    val key = remember { Any() }
    if (zones != null) DisposableEffect(zones) { onDispose { zones.rects.remove(key) } }
    val report = if (zones == null) Modifier else Modifier.onGloballyPositioned { c ->
        if (fold != null && fold() >= 1f) {
            zones.rects.remove(key)
        } else {
            val r = Rect(c.positionInWindow(), c.size.toSize())
            if (zones.rects[key] != r) zones.rects[key] = r
        }
    }
    report.drawBehind {
        val shown = if (fold == null) 1f else 1f - fold()
        if (shown <= 0f) return@drawBehind
        val pad = BalanceSky.SCRIM_PAD.dp.toPx()
        val feather = BalanceSky.SCRIM_FEATHER.dp.toPx()
        val corner = BalanceSky.SCRIM_CORNER.dp.toPx()
        val last = rings.size - 1
        for ((k, a) in rings.withIndex()) {
            val out = feather * (last - k) / last
            val grow = pad + out
            drawRoundRect(
                colour, topLeft = Offset(-grow, -grow), size = androidx.compose.ui.geometry.Size(size.width + 2 * grow, size.height + 2 * grow),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(corner + out), alpha = a.toFloat() * shown,
            )
        }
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
 *  word run that wears [skyScrim] reports its bounds in window px, keyed by the run; the sky's draw reads them (a state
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
        val pad = BalanceSky.SCRIM_PAD.dp.toPx()
        val feather = BalanceSky.SCRIM_FEATHER.dp.toPx()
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
