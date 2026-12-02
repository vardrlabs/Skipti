package com.vardrlabs.skipti

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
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
     *  largest strength at which every word on unblurred glass keeps its floor over a star at its peak
     *  (sky_floors.py --scrim: 0.54; at 1.0 textDim reads 3.863 and owed 3.585 there). Where the glass blurs (20 dp),
     *  a star keeps about 1% of its alpha under it and every floor holds at 1.0 (textDim 6.294). */
    const val NO_BLUR_STAR_STRENGTH = 0.54

    fun starStrength(glassBlurs: Boolean): Double = if (glassBlurs) STAR_STRENGTH else NO_BLUR_STAR_STRENGTH

    /** Decision 388: the scrim under Balance's page-ground words (the title, the greeting and the hero, the section
     *  labels, the empty state): Tok.bg at [SCRIM_ALPHA_DARK] over the night sky, the least alpha at which text keeps 7:1
     *  AND textDim 4.5:1 over the sky's brightest pixel under it, each star at the prototype's strength at its peak over
     *  the brightest stacked-curtain pixel at its place, 8-bit (sky_floors.py --scrim: 0.80 gives textDim 4.610 and
     *  text 10.278; 0.79 fails textDim, 4.471; text alone would need 0.70). None at dawn ([SCRIM_ALPHA_LIGHT]: no stars,
     *  and the curtains keep every floor). Its core reaches [SCRIM_PAD] dp past the words' bounds, then fades to nothing
     *  over [SCRIM_FEATHER] dp in [SCRIM_RINGS] nested rounded rectangles (alpha by smoothstep), corners [SCRIM_CORNER] dp
     *  plus the ring's reach. */
    const val SCRIM_ALPHA_DARK = 0.80
    const val SCRIM_ALPHA_LIGHT = 0.0
    const val SCRIM_PAD = 8
    const val SCRIM_FEATHER = 24
    const val SCRIM_RINGS = 12
    const val SCRIM_CORNER = 12

    /** The scrim's alpha for this theme and mode: Balance's sky only (Aurora). */
    fun scrimAlpha(theme: AppTheme, dark: Boolean): Double = if (!shows(theme)) 0.0 else if (dark) SCRIM_ALPHA_DARK else SCRIM_ALPHA_LIGHT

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
     *  radius (the platform turns a radius r into sigma 0.57735 r + 0.5, as [ShadowBlur] inverts). iOS's twin passes
     *  the scaled sigma itself. */
    fun blurRadiusPx(sigma: Double, scalePx: Float): Float =
        ((sigma.toFloat() * scalePx - 0.5f) / 0.57735f).coerceAtLeast(0f)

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

/** Decision 388: the soft, borderless scrim under Balance's page-ground words, part of their layout (it moves with
 *  them): Tok.bg at [BalanceSky.scrimAlpha], its core [BalanceSky.SCRIM_PAD] dp past the node's bounds, fading over
 *  [BalanceSky.SCRIM_FEATHER] dp in [BalanceSky.scrimRings]. Nothing where the alpha is 0 (Norse, Vardr Labs, dawn).
 *  The twin of iOS's `skyScrim`. */
fun Modifier.skyScrim(dark: Boolean): Modifier {
    val alpha = BalanceSky.scrimAlpha(Appearance.theme, dark)
    if (alpha <= 0.0) return this
    val colour = Tok.bg(dark)
    val rings = BalanceSky.scrimRings(alpha)
    return drawBehind {
        val pad = BalanceSky.SCRIM_PAD.dp.toPx()
        val feather = BalanceSky.SCRIM_FEATHER.dp.toPx()
        val corner = BalanceSky.SCRIM_CORNER.dp.toPx()
        val last = rings.size - 1
        for ((k, a) in rings.withIndex()) {
            val out = feather * (last - k) / last
            val grow = pad + out
            drawRoundRect(
                colour, topLeft = Offset(-grow, -grow), size = androidx.compose.ui.geometry.Size(size.width + 2 * grow, size.height + 2 * grow),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(corner + out), alpha = a.toFloat(),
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

/** D-268: Balance's star field drawn over the curtains (night only): each star a disc of its radius in dp at its
 *  place (fractions of the sky), [BalanceScene.STAR_COLOUR] at [BalanceSky.starAlpha]; a flaring star's two bars
 *  ([BalanceScene.FLARE_LENGTH] x radius by [BalanceScene.FLARE_THICKNESS] dp) over it. [still]: the base frame. */
class BalanceStars(private val t: Double, private val still: Boolean, private val strength: Double = BalanceSky.STAR_STRENGTH) {
    fun DrawScope.draw() {
        val c = BalanceScene.STAR_COLOUR
        val colour = Color(c.r, c.g, c.b)
        val thick = BalanceScene.FLARE_THICKNESS.toFloat().dp.toPx()
        for (s in BalanceScene.STARS) {
            val a = BalanceSky.starAlpha(s, t, still, strength).toFloat()
            if (a <= 0f) continue
            val x = size.width * s.x.toFloat()
            val y = size.height * s.y.toFloat()
            val r = s.radius.toFloat().dp.toPx()
            drawCircle(colour, radius = r, center = Offset(x, y), alpha = a.coerceAtMost(1f))
            val f = BalanceSky.flareAlpha(s, t, still, strength).toFloat()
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
    val fit = BalanceSky.fit(size.width, size.height)
    val brushes = cache.brushes(night)
    clipRect {
        for ((li, layer) in BalanceScene.LAYERS.withIndex()) {
            val alpha = (if (night) layer.night else layer.dawn).toFloat()
            if (alpha <= 0f) continue
            val body: DrawScope.() -> Unit = {
                withTransform({ translate(fit.x, fit.y); scale(fit.scale, fit.scale, Offset.Zero) }) {
                    drawLayerShapes(li, layer, t, night, cache, brushes)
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
                            val r = BalanceSky.blurRadiusPx(layer.blur, fit.scale)
                            gl.renderEffect = if (Build.VERSION.SDK_INT >= 31 && r > 0f) BlurEffect(r, r, TileMode.Decal) else null
                            gl.topLeft = IntOffset(-margin, -margin)
                            gl.record(this, layoutDirection, IntSize(size.width.roundToInt() + 2 * margin, size.height.roundToInt() + 2 * margin)) {
                                translate(margin.toFloat(), margin.toFloat()) { body() }
                            }
                            drawLayer(gl)
                        } else {
                            body()
                        }
                        if (faded) {
                            val y0 = fit.y + layer.fadeFrom.toFloat() * fit.scale
                            val y1 = fit.y + layer.fadeTo.toFloat() * fit.scale
                            drawRect(
                                Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black, startY = y0, endY = y1),
                                blendMode = BlendMode.DstIn,
                            )
                        }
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
    li: Int, layer: BalanceScene.Layer, t: Double, night: Boolean, cache: BalanceSceneCache,
    brushes: List<List<Pair<Brush?, Brush?>>>,
) {
    if (layer.passes.isEmpty()) {
        for (si in layer.shapes.indices) drawShape(layer.shapes[si], cache.paths[li][si], brushes[li][si], null, t, night)
        return
    }
    for (pass in layer.passes) {
        val a = (if (night) pass.night else pass.dawn).toFloat()
        if (a <= 0f) continue
        val tint = BalanceSceneCache.colour(if (night) pass.nightTint else pass.dawnTint)
        composite(a, cache.passPaint) {
            translate(pass.dx.toFloat(), pass.dy.toFloat()) {
                for (si in layer.shapes.indices) drawShape(layer.shapes[si], cache.paths[li][si], brushes[li][si], tint, t, night)
            }
        }
    }
}

private fun DrawScope.drawShape(
    shape: BalanceScene.Shape, path: Path, brush: Pair<Brush?, Brush?>, tint: Color?, t: Double, night: Boolean,
) {
    var alpha = (if (night) shape.night else shape.dawn).toFloat()
    var line: List<Double>? = null
    val values = shape.anims.map { BalanceScene.ANIMS[it] to BalanceScene.value(BalanceScene.ANIMS[it], t) }
    for ((anim, v) in values) {
        if (anim.kind == BalanceScene.AnimKind.OPACITY) alpha *= v[0].toFloat()
        if (anim.kind == BalanceScene.AnimKind.LINE) line = v
    }
    if (alpha <= 0f) return
    val fill = brush.first ?: if (shape.fill == BalanceScene.Paint.Tint && tint != null) SolidColor(tint) else null
    val stroke = brush.second ?: if (shape.stroke == BalanceScene.Paint.Tint && tint != null) SolidColor(tint) else null
    val cap = if (shape.cap == BalanceScene.Cap.ROUND) StrokeCap.Round else StrokeCap.Butt
    withTransform({
        for ((anim, v) in values) {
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
            if (stroke != null && shape.width > 0) {
                drawPath(path, stroke, alpha = alpha, style = Stroke(shape.width.toFloat(), miter = 4f, cap = cap, join = StrokeJoin.Miter))
            }
        }
    }
}
