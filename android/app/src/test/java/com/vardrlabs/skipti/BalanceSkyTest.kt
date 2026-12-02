package com.vardrlabs.skipti

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.skipti_core.CurrencyAmountOut
import uniffi.skipti_core.CurrencySpendingOut
import uniffi.skipti_core.GroupInsightOut
import uniffi.skipti_core.GroupNetOut
import uniffi.skipti_core.GroupWire
import uniffi.skipti_core.MemberWire
import uniffi.skipti_core.NamedGroupWire
import uniffi.skipti_core.OverviewInsightsOut
import uniffi.skipti_core.OverviewOut
import uniffi.skipti_core.ffiOverviewInsights
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * D-268 (decisions 364, 372 to 376): Balance's sky, its growing hero and its scene, the twin of iOS's BalanceSkyTests.
 * iOS's OverviewScreen.swift holds the twin tables (`BalanceSky`, `BalanceHeroCopy`, `BalanceHero`): read here and
 * compared value for value. The floors over the new sky are a port of .drafts/052/u5/sky_floors.py, its printout pinned
 * (sky_floors.out), never read back from the code under test.
 */
class BalanceSkyTest {
    private val swift = java.io.File("../../ios/Skipti/App/OverviewScreen.swift").readText()
    private fun kt(name: String) = java.io.File("src/main/java/com/vardrlabs/skipti/$name").readText()

    /** The body of a Swift `enum Name {` at a line start, to its closing brace at a line start. */
    private fun swiftEnum(name: String): String {
        val opens = Regex("(?m)^enum $name \\{$").findAll(swift).toList()
        assertEquals("OverviewScreen.swift has one enum $name", 1, opens.size)
        val start = opens.single().range.last
        return swift.substring(start, swift.indexOf("\n}\n", start))
    }

    private fun swiftStrings(body: String): Map<String, String> =
        Regex("""(?m)^    static let (\w+) = "([^"]*)"$""").findAll(body).associate { it.groupValues[1] to it.groupValues[2] }

    private fun swiftNumbers(body: String): Map<String, Double> =
        Regex("""(?m)^    static let (\w+): (?:CGFloat|Double) = (-?[0-9.]+)$""").findAll(body).associate { it.groupValues[1] to it.groupValues[2].toDouble() }

    // ---- the twin tables ----

    @Test
    fun the_hero_words_match_ios() {
        val ios = swiftStrings(swiftEnum("BalanceHeroCopy"))
        val android = mapOf(
            "owed" to BalanceHeroCopy.OWED, "owe" to BalanceHeroCopy.OWE, "mixed" to BalanceHeroCopy.MIXED,
            "owedWord" to BalanceHeroCopy.OWED_WORD, "oweWord" to BalanceHeroCopy.OWE_WORD,
            "owesYouMost" to BalanceHeroCopy.OWES_YOU_MOST, "youOweMost" to BalanceHeroCopy.YOU_OWE_MOST,
            "spent" to BalanceHeroCopy.SPENT, "aGroup" to BalanceHeroCopy.A_GROUP, "openGroup" to BalanceHeroCopy.OPEN_GROUP,
            "openSpending" to BalanceHeroCopy.OPEN_SPENDING, "settleHint" to BalanceHeroCopy.SETTLE_HINT,
        )
        assertEquals("every word, both shells", ios, android)
        // The prototype's own words (decision 364), verbatim.
        assertEquals("You're owed, across all your groups", BalanceHeroCopy.OWED)
        assertEquals("You owe, across all your groups", BalanceHeroCopy.OWE)
        assertEquals("Across all your groups", BalanceHeroCopy.MIXED)
        assertEquals("Owes you the most", BalanceHeroCopy.OWES_YOU_MOST)
        assertEquals("You owe the most", BalanceHeroCopy.YOU_OWE_MOST)
        assertEquals("Spent this month", BalanceHeroCopy.SPENT)
        for (w in android.values) assertFalse("no em or en dash: $w", '\u2014' in w || '\u2013' in w)
    }

    @Test
    fun the_hero_measures_and_the_sky_match_ios() {
        val ios = swiftNumbers(swiftEnum("BalanceHero"))
        val android = mapOf(
            "gap" to BalanceHero.GAP, "rowsAbove" to BalanceHero.ROWS_ABOVE, "chipsAbove" to BalanceHero.CHIPS_ABOVE,
            "rowGap" to BalanceHero.ROW_GAP, "rowPadX" to BalanceHero.ROW_PAD_X, "rowPadY" to BalanceHero.ROW_PAD_Y,
            "rowSpacing" to BalanceHero.ROW_SPACING, "rowRadius" to BalanceHero.ROW_RADIUS, "tile" to BalanceHero.TILE,
            "tileRadius" to BalanceHero.TILE_RADIUS, "glyph" to BalanceHero.GLYPH, "chipGap" to BalanceHero.CHIP_GAP,
            "chipPadX" to BalanceHero.CHIP_PAD_X, "chipPadY" to BalanceHero.CHIP_PAD_Y, "chipTarget" to BalanceHero.CHIP_TARGET,
            "twoGap" to BalanceHero.TWO_GAP,
        ).mapValues { it.value.toDouble() } + ("amountTracking" to BalanceHero.AMOUNT_TRACKING.toDouble())
        assertEquals(ios.keys, android.keys)
        for ((k, v) in android) assertEquals(k, ios.getValue(k), v, 1e-6)
        val hero = swiftEnum("BalanceHero")
        assertTrue("static func chipFilm(dark: Bool) -> Double { dark ? 0.12 : 0.06 }" in hero)
        assertTrue("static func chipEdge(dark: Bool) -> Double { dark ? 0.14 : 0.08 }" in hero)
        assertEquals(0.12f, BalanceHero.chipFilm(true), 0f)
        assertEquals(0.06f, BalanceHero.chipFilm(false), 0f)
        assertEquals(0.14f, BalanceHero.chipEdge(true), 0f)
        assertEquals(0.08f, BalanceHero.chipEdge(false), 0f)
        val sky = swiftNumbers(swiftEnum("BalanceSky"))
        // Decision 388: the stars at the prototype's strength and the scrim's values, both shells (decision 393's values:
        // the per-run scrim, the chips' lighter one, the zone's pad and feather; amended on purpose).
        assertEquals(
            mapOf(
                "starStrength" to BalanceSky.STAR_STRENGTH, "noBlurStarStrength" to BalanceSky.NO_BLUR_STAR_STRENGTH,
                "scrimAlphaDark" to BalanceSky.SCRIM_ALPHA_DARK, "scrimAlphaChip" to BalanceSky.SCRIM_ALPHA_CHIP,
                "scrimAlphaLight" to BalanceSky.SCRIM_ALPHA_LIGHT,
                "scrimPad" to BalanceSky.SCRIM_PAD.toDouble(), "scrimFeather" to BalanceSky.SCRIM_FEATHER.toDouble(),
                "scrimRings" to BalanceSky.SCRIM_RINGS.toDouble(), "scrimCorner" to BalanceSky.SCRIM_CORNER.toDouble(),
                "side" to BalanceSky.SIDE.toDouble(),
            ),
            sky,
        )
    }

    // ---- the hero's decisions ----

    private fun total(code: String, minor: Long) = CurrencyAmountOut(code, minor)

    @Test
    fun the_hero_states() {
        assertEquals(BalanceHero.State.SETTLED, BalanceHero.state(emptyList()))
        assertEquals(BalanceHero.State.OWED, BalanceHero.state(listOf(total("USD", 38850), total("EUR", 100))))
        assertEquals(BalanceHero.State.OWE, BalanceHero.state(listOf(total("USD", -6420))))
        // The prototype's mixed state: $388.50 owed to you, €310.40 owed by you.
        val mixed = listOf(total("USD", 38850), total("EUR", -31040))
        assertEquals(BalanceHero.State.MIXED, BalanceHero.state(mixed))
        assertEquals(BalanceHeroCopy.OWED, BalanceHero.kicker(BalanceHero.State.OWED))
        assertEquals(BalanceHeroCopy.OWE, BalanceHero.kicker(BalanceHero.State.OWE))
        assertEquals(BalanceHeroCopy.MIXED, BalanceHero.kicker(BalanceHero.State.MIXED))
        assertNull("settled has no kicker", BalanceHero.kicker(BalanceHero.State.SETTLED))
        assertEquals(mixed, BalanceHero.amounts(mixed))
        assertEquals(emptyList<CurrencyAmountOut>(), BalanceHero.others(mixed))
        // Three totals, core's order (largest first): the first of each sign is shown, in core's order; the rest a chip.
        val three = listOf(total("EUR", -50000), total("USD", 30000), total("GBP", -100))
        assertEquals(listOf(three[0], three[1]), BalanceHero.amounts(three))
        assertEquals(listOf(three[2]), BalanceHero.others(three))
        // Owed with two currencies: the first is big, the second a chip (today's "You get back ...").
        val two = listOf(total("USD", 38850), total("EUR", 100))
        assertEquals(listOf(two[0]), BalanceHero.amounts(two))
        assertEquals(listOf(two[1]), BalanceHero.others(two))
        assertTrue(BalanceHero.settles(BalanceHero.State.MIXED))
        assertFalse("nothing to settle", BalanceHero.settles(BalanceHero.State.SETTLED))
    }

    private fun named(id: String, name: String) =
        NamedGroupWire(GroupWire(id, name, "USD", listOf("a" + id.drop(1))), "a" + id.drop(1), listOf(MemberWire("a" + id.drop(1), "Me")))

    @Test
    fun the_rows_are_cores_and_the_cards() {
        // The prototype's mixed state, through the real core (decisions 372, 380): Brooklyn apartment owes you $412.00,
        // you owe €310.40 in Lisbon trip.
        val brooklyn = "b".repeat(32)
        val lisbon = "c".repeat(32)
        val overview = OverviewOut(
            listOf(total("USD", 41200), total("EUR", -31040)),
            listOf(GroupNetOut(brooklyn, listOf(total("USD", 41200)), false), GroupNetOut(lisbon, listOf(total("EUR", -31040)), false)),
            emptyList(),
        )
        val insights = ffiOverviewInsights(overview, listOf(named(brooklyn, "Brooklyn apartment"), named(lisbon, "Lisbon trip")))
        val spent = CurrencySpendingOut("USD", 124075, emptyList())
        val state = BalanceHero.state(overview.totals)
        val rows = BalanceHero.rows(state, insights, spent, SpendingCopy.ALL, spendingOnHome = true)
        assertEquals(listOf("owed", "owe", "spent"), rows.map { it.kind.key })
        assertEquals(
            listOf(
                BalanceHero.Row(BalanceHero.Kind.OWED_MOST, "Owes you the most", "Brooklyn apartment", 41200, "USD", brooklyn),
                BalanceHero.Row(BalanceHero.Kind.OWE_MOST, "You owe the most", "Lisbon trip", -31040, "EUR", lisbon),
                BalanceHero.Row(BalanceHero.Kind.SPENT, "Spent this month", "All my spending", 124075, "USD", null),
            ),
            rows,
        )
        assertEquals("the size, never a sign the shell adds", 31040L, BalanceHero.shownMinor(rows[1]))
        // Negatives: settled shows no row (one calm line); no spending this month, or the card off Home, no spent row.
        assertEquals(emptyList<BalanceHero.Row>(), BalanceHero.rows(BalanceHero.State.SETTLED, insights, spent, SpendingCopy.ALL, true))
        assertEquals(listOf("owed", "owe"), BalanceHero.rows(state, insights, CurrencySpendingOut("USD", 0, emptyList()), SpendingCopy.ALL, true).map { it.kind.key })
        assertEquals(listOf("owed", "owe"), BalanceHero.rows(state, insights, spent, SpendingCopy.ALL, spendingOnHome = false).map { it.kind.key })
        assertEquals(listOf("owed", "owe"), BalanceHero.rows(state, insights, null, SpendingCopy.ALL, true).map { it.kind.key })
        // The view's own words name the spent row (decision 373).
        assertEquals("Just me", BalanceHero.rows(state, null, spent, SpendingCopy.JUST_ME, true).single().value)
        // A group core could not name: never its id.
        val unnamed = OverviewInsightsOut(GroupInsightOut(brooklyn, null, "USD", 100), null)
        val row = BalanceHero.rows(BalanceHero.State.OWED, unnamed, null, SpendingCopy.ALL, true).single()
        assertEquals("A group", row.value)
        assertFalse(brooklyn in row.value)
    }

    // ---- the sky ----

    @Test
    fun balance_draws_its_own_sky_in_aurora_alone() {
        assertTrue(BalanceSky.shows(AppTheme.AURORA))
        assertFalse(BalanceSky.shows(AppTheme.NORSE))
        assertFalse(BalanceSky.shows(AppTheme.VARDR))
        assertEquals(PageSky.BALANCE, BalanceSky.sky(true))
        assertEquals(PageSky.PAGE, BalanceSky.sky(false))
        assertTrue(TabPage(HomeTab.BALANCE, null, null).balanceRoot)
        assertFalse("a group page over Balance", TabPage(HomeTab.BALANCE, "g", null).balanceRoot)
        assertFalse("Your spending over Balance", TabPage(HomeTab.BALANCE, null, SpendingOpen.CARD).balanceRoot)
        assertFalse("another tab", TabPage(HomeTab.GROUPS, null, null).balanceRoot)
        // Decision 388: the scrim on Aurora's night sky alone (no stars at dawn; Norse and Vardr Labs draw their own art).
        // Decision 393 (amended on purpose): the per-run scrim 0.50, a chip's words 0.14, none elsewhere.
        assertEquals(0.50, BalanceSky.scrimAlpha(AppTheme.AURORA, dark = true), 0.0)
        assertEquals(0.14, BalanceSky.scrimAlpha(AppTheme.AURORA, dark = true, chip = true), 0.0)
        assertEquals(0.0, BalanceSky.scrimAlpha(AppTheme.AURORA, dark = false), 0.0)
        assertEquals(0.0, BalanceSky.scrimAlpha(AppTheme.AURORA, dark = false, chip = true), 0.0)
        assertEquals(0.0, BalanceSky.scrimAlpha(AppTheme.NORSE, dark = true), 0.0)
        assertEquals(0.0, BalanceSky.scrimAlpha(AppTheme.VARDR, dark = true, chip = true), 0.0)
        // The prototype's stars where the glass blurs the art, the measured strength where it cannot (below API 31).
        assertEquals(1.0, BalanceSky.starStrength(glassBlurs = true), 0.0)
        assertEquals(0.47, BalanceSky.starStrength(glassBlurs = false), 0.0)
        // Decision 393 (I1): Balance's night curtains at their own strength, every other page and every dawn the page's.
        assertEquals("auroraBalanceCurtains", PageSky.BALANCE.curtainKey(dark = true))
        assertEquals("auroraDarkPageCurtains", PageSky.PAGE.curtainKey(dark = true))
        assertEquals("auroraLightPageCurtains", PageSky.BALANCE.curtainKey(dark = false))
        assertEquals("auroraLightPageCurtains", PageSky.PAGE.curtainKey(dark = false))
        assertEquals(0.71, Strength.METRICS.getValue("auroraBalanceCurtains"), 0.0)
        // The shell picks the tab's sky, and a sliding page its own.
        val root = kt("AppRoot.kt")
        assertTrue("val shellSky = BalanceSky.sky(TabPage(selectedTab, openGroup, spendingOpen).balanceRoot)" in root)
        assertTrue(".pageArt(dark, shellSky)" in root)
        // Balance's sky trades the page's eight still stars for its field, over the same curtains.
        val motion = kt("ThemeMotion.kt")
        val ground = motion.substringAfter("private fun Modifier.curtainsGround(").substringBefore("\n}\n")
        assertTrue("val starStrength = if (dark && !balance) Strength.of(\"auroraDarkPageStars\") else 0f" in ground)
        assertTrue("val curtainStrength = Strength.of(sky.curtainKey(dark))" in ground)
        assertTrue(".artCanvas(Curtains.STILL, motion) { t ->" in ground)
        assertTrue("BalanceSky.starStrength(TabBarGround.blurs(Build.VERSION.SDK_INT))" in ground)
    }

    @Test
    fun the_stars_twinkle_and_still_at_their_base() {
        val s = BalanceScene.STARS[0] // (0.000055, 0.920765, r 0.826008, phase 1.32226, frequency 1.152308, base 0.6729)
        val fade = 1 - (0.920765 - 0.55) * 1.4
        // Decision 388: the prototype's strength (1) by default, the given one otherwise.
        assertEquals("still: base x fade", 0.6729 * fade, BalanceSky.starAlpha(s, 123.4, still = true), 1e-9)
        assertEquals("still at the no-blur strength", 0.6729 * fade * 0.47, BalanceSky.starAlpha(s, 123.4, true, 0.47), 1e-9)
        val t = 2.5
        val tw = 0.6729 * (0.55 + 0.45 * sin(t * 1.152308 * 2 + 1.32226))
        assertEquals("ticking: the twinkle", tw * fade, BalanceSky.starAlpha(s, t, still = false), 1e-9)
        // Still ignores the time; ticking does not.
        assertEquals(BalanceSky.starAlpha(s, 0.0, true), BalanceSky.starAlpha(s, 99.0, true), 0.0)
        assertTrue(BalanceSky.starAlpha(s, 0.0, false) != BalanceSky.starAlpha(s, 1.0, false))
        // A star low enough fades out entirely (never a negative alpha).
        val low = BalanceScene.Star(0.5, 0.99, 1.0, 0.0, 1.0, 1.0)
        assertTrue(BalanceSky.starAlpha(low, 0.0, true) >= 0.0)
        val gone = BalanceScene.Star(0.5, 1.4, 1.0, 0.0, 1.0, 1.0)
        assertEquals(0.0, BalanceSky.starAlpha(gone, 0.0, true), 0.0)
        // Flares: only a star wider than 1.5 and brighter than 0.75, at the same strength.
        val big = BalanceScene.Star(0.5, 0.2, 1.6, 0.0, 1.0, 0.95)
        assertEquals((0.95 - 0.75) * 1.4, BalanceSky.flareAlpha(big, 0.0, true), 1e-9)
        assertEquals((0.95 - 0.75) * 1.4 * 0.47, BalanceSky.flareAlpha(big, 0.0, true, 0.47), 1e-9)
        assertEquals(0.0, BalanceSky.flareAlpha(BalanceScene.Star(0.5, 0.2, 1.4, 0.0, 1.0, 0.95), 0.0, true), 0.0)
        assertEquals(0.0, BalanceSky.flareAlpha(BalanceScene.Star(0.5, 0.2, 1.6, 0.0, 1.0, 0.7), 0.0, true), 0.0)
        // The field draws over the curtains and passes the still flag the clock decides.
        val stars = kt("BalanceSky.kt").substringAfter("class BalanceStars(").substringBefore("\n}\n")
        // Decision 393: each star and its flare times the mask's shade at its centre.
        assertTrue("val a = (BalanceSky.starAlpha(s, t, still, strength) * shade).toFloat()" in stars)
        assertTrue("val f = (BalanceSky.flareAlpha(s, t, still, strength) * shade).toFloat()" in stars)
        assertTrue("val shade = if (zones.isEmpty()) 1.0 else BalanceSky.starShade(x, y, zones, pad, feather)" in stars)
    }

    // ---- the scene's placement and conversions ----

    @Test
    fun the_scene_fits_as_the_prototype_and_blurs_by_its_sigma() {
        // The prototype's own phone: one to one.
        assertEquals(BalanceSky.Fit(1f, 0f, 0f), BalanceSky.fit(392f, 330f))
        // A wider screen (412 dp at 2.625 px a dp): cover by the width, anchored at the bottom centre (xMidYMax slice).
        val w = 412f * 2.625f
        val h = 330f * 2.625f
        val f = BalanceSky.fit(w, h)
        assertEquals(w / 392f, f.scale, 1e-4f)
        assertEquals(0f, f.x, 1e-3f)
        assertEquals(h - 330f * f.scale, f.y, 1e-3f)
        assertTrue("the top is cropped, the bottom kept", f.y < 0f)
        // A narrower one: cover by the height, centred.
        val n = BalanceSky.fit(360f * 3f, 330f * 3f)
        assertEquals(3f, n.scale, 1e-4f)
        assertEquals((1080f - 392f * 3f) / 2f, n.x, 1e-3f)
        // Blur: the aurora's sigma 11 at 2.625 px a unit is 28.875 px; Android's radius r has sigma 0.57735 r + 0.5.
        val r = BalanceSky.blurRadiusPx(11.0, 2.625f)
        assertEquals((11 * 2.625 - 0.5) / 0.57735, r.toDouble(), 1e-3)
        assertEquals(11 * 2.625, 0.57735 * r + 0.5, 1e-3)
        assertEquals("never negative", 0f, BalanceSky.blurRadiusPx(0.1, 1f), 0f)
        assertEquals(ShadowBlur.radiusDp(11 * 2.625f, 1f), r, 1e-3f)
        // Decision 393 (I3): through the one conversion every art blur shares.
        assertEquals(ArtBlur.radiusPx(11 * 2.625f), r, 0f)
        assertTrue("fun blurRadiusPx(sigma: Double, scalePx: Float): Float = ArtBlur.radiusPx(sigma.toFloat() * scalePx)" in kt("BalanceSky.kt"))
        assertEquals("three sigmas of reach", 87, BalanceSky.blurMarginPx(11.0, 2.625f))
        // The box: 330 dp on the prototype's 392 dp, taller in proportion on a wider screen (never cropped at the top,
        // where a crop cut the aurora's fade-in and left a seam on the 411 dp look), 330 on a narrower one (sides cropped).
        assertEquals(330, BalanceSky.sceneHeightPx(392f, 1f))
        assertEquals(Math.round(330 * 2.625 * 411.0 / 392.0).toInt(), BalanceSky.sceneHeightPx(411f * 2.625f, 2.625f))
        assertEquals(Math.round(330 * 3.0).toInt(), BalanceSky.sceneHeightPx(360f * 3f, 3f))
        val wide = BalanceSky.fit(411f * 2.625f, BalanceSky.sceneHeightPx(411f * 2.625f, 2.625f).toFloat())
        assertEquals("a wider screen's box shows the viewBox's top", 0f, wide.y, 1.5f)
        assertTrue("BalanceSceneView sizes its box by it", "val h = BalanceSky.sceneHeightPx(w.toFloat(), density)" in kt("BalanceSky.kt"))
    }

    /** Decision 393 (M2): the scene's per-frame work is built once: every anim evaluated once a frame into its own
     *  buffer by [BalanceSky.animInto], the same numbers as the one evaluator ([BalanceScene.value]) for every anim over
     *  the scene's whole cycle; the tint brushes cached per mode; the draw allocates no list, brush or shading. */
    @Test
    fun the_scene_builds_nothing_per_frame() {
        for ((i, anim) in BalanceScene.ANIMS.withIndex()) {
            val out = DoubleArray(BalanceScene.stride(anim.kind))
            for (step in -10..400) {
                val t = step * 0.0731
                BalanceSky.animInto(anim, t, out)
                val want = BalanceScene.value(anim, t)
                for (k in out.indices) assertEquals("anim $i at $t", want[k], out[k], 0.0)
            }
        }
        // (The cache itself builds Android paths, which the JVM cannot; its wiring is read from the source.)
        val b = kt("BalanceSky.kt")
        assertTrue("for (i in BalanceScene.ANIMS.indices) BalanceSky.animInto(BalanceScene.ANIMS[i], t, anims[i])" in b)
        assertTrue("fun tints(night: Boolean): List<List<Brush>> = tints.getOrPut(night) {" in b)
        assertTrue("if (size == sizedFor) return" in b)
        val draw = b.substringAfter("private fun DrawScope.drawShape(").substringBefore("\n}\n") +
            b.substringAfter("private fun DrawScope.drawLayerShapes(").substringBefore("\n}\n") +
            b.substringAfter("internal fun DrawScope.drawScene(").substringBefore("\n}\n")
        for (alloc in listOf("SolidColor(", ".map {", "BalanceScene.value(", "listOf(", "Brush.", "Path()", "PathParser", "BlurEffect(", "Stroke(")) {
            assertFalse("no $alloc per frame", alloc in draw)
        }
        assertTrue("evaluated once a frame", "cache.evaluate(t)" in draw)
    }

    @Test
    fun a_short_page_still_ends_on_the_scene() {
        val density = Density(1f)
        val arrange = EndAnchored(androidx.compose.ui.unit.Dp(14f))
        val out = IntArray(3)
        with(arrange) { density.arrange(1000, intArrayOf(100, 200, 300), out) }
        assertEquals("stacked from the top, the last at the bottom", listOf(0, 114, 700), out.toList())
        val long = IntArray(3)
        with(arrange) { density.arrange(400, intArrayOf(100, 200, 300), long) }
        assertEquals("a long page: one after another", listOf(0, 114, 328), long.toList())
        val o = kt("OverviewTab.kt")
        assertTrue("verticalArrangement = EndAnchored(BarDecisions.CONTENT_SPACING.dp)," in o)
        // Decision 393 (M4, amended on purpose): the page column is never hidden for the unmeasured frame.
        assertTrue("if (scene) Modifier.fillRemainingHeight(hideUnmeasured = false) else Modifier.fillMaxWidth()," in o)
        assertTrue("return if (hideUnmeasured) filled.graphicsLayer { alpha = if (px >= 0) 1f else 0f } else filled" in kt("SkiptiBar.kt"))
        assertTrue("val scene = BalanceSky.shows(theme) && !needsName && loaded" in o)
        assertTrue("if (scene) BalanceSceneView(dark, overlap = BarDecisions.CONTENT_BOTTOM_PAD.dp + LocalShellBarInset.current)" in o)
        // The scene runs edge to edge and its last `overlap` under the tab bar.
        val view = kt("BalanceSky.kt").substringAfter("fun BalanceSceneView(").substringBefore("\n}\n")
        assertTrue("val w = c.maxWidth + 2 * side" in view)
        assertTrue("layout(c.maxWidth, (h - overlap.roundToPx()).coerceAtLeast(0)) { p.place(-side, 0) }" in view)
        assertTrue("decorative", ".clearAndSetSemantics {}" in view)
    }

    // ---- motion: the art's clock, its still, the one door ----

    @Test
    fun the_scene_and_the_field_are_art_on_the_shared_clock() {
        val b = kt("BalanceSky.kt")
        assertTrue("the scene through artCanvas at the table's still", ".artCanvas(BalanceScene.STILL) { t -> drawScene(t, dark, cache, blurred, offscreens) }" in b)
        assertEquals(1.2, BalanceScene.STILL, 0.0)
        // No read of the phone's settings outside ThemeMotion, no clock of its own, no Compose animation.
        for (banned in listOf(
            "Settings.Global", "PowerManager", "isPowerSaveMode", "ANIMATOR_DURATION_SCALE", "withFrameNanos", "withFrameMillis",
            "rememberInfiniteTransition", "animateFloatAsState", "Animatable(", "System.nanoTime", "System.currentTimeMillis",
            "rememberMotionState", "Appearance.lessMotion",
        )) assertFalse("BalanceSky.kt reads $banned", banned in b)
    }

    // ---- the floors over the new sky (sky_floors.py, ported) ----

    private fun rgb(c: Color) = doubleArrayOf(c.red.toDouble(), c.green.toDouble(), c.blue.toDouble())
    private fun hx(v: Long) = rgb(Color(v))
    private fun q8(c: DoubleArray) = DoubleArray(3) { Math.round(c[it] * 255) / 255.0 }
    private fun lum8(c: DoubleArray): Double {
        fun ch(x: Double): Double {
            val v = Math.round(x * 255) / 255.0
            return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * ch(c[0]) + 0.7152 * ch(c[1]) + 0.0722 * ch(c[2])
    }
    private fun ratio(a: DoubleArray, b: DoubleArray) = (max(lum8(a), lum8(b)) + 0.05) / (min(lum8(a), lum8(b)) + 0.05)
    private fun over(fg: DoubleArray, a: Double, g: DoubleArray) = DoubleArray(3) { g[it] + (fg[it] - g[it]) * a }

    private val nightStops = listOf(0.0 to hx(0xFF03070D), 0.55 to hx(0xFF071321), 1.0 to hx(0xFF0A1B26))
    private fun night(y: Double): DoubleArray {
        for ((a, b) in nightStops.zipWithNext()) if (y >= a.first && y <= b.first) return over(b.second, (y - a.first) / (b.first - a.first), a.second)
        return nightStops.last().second
    }

    /** Colour and alpha at f down a curtain, premultiplied (sky_floors.py's `stop`). */
    private fun stop(stops: List<CurtainStop>, f: Double): Pair<DoubleArray, Double> {
        for ((s0, s1) in stops.zipWithNext()) {
            if (f < s0.at || f > s1.at) continue
            val u = (f - s0.at) / (s1.at - s0.at)
            val a = s0.alpha + (s1.alpha - s0.alpha) * u
            if (a <= 0) return DoubleArray(3) to 0.0
            fun pm(x0: Int, x1: Int) = (x0 / 255.0 * s0.alpha + (x1 / 255.0 * s1.alpha - x0 / 255.0 * s0.alpha) * u) / a
            return doubleArrayOf(pm(s0.r, s1.r), pm(s0.g, s1.g), pm(s0.b, s1.b)) to a
        }
        return DoubleArray(3) to 0.0
    }

    /** Decision 393: Balance's night curtains' strength (sky_floors.py --393: 0.71, the prototype's top band). */
    private val kBalance = Strength.METRICS.getValue("auroraBalanceCurtains")

    /** The dark page's stacked curtains at (x, y) at second ti at strength [k], 8-bit (the walk's model, sky_floors.py's
     *  curtain_at). */
    private fun curtainAt(x: Double, y: Double, ti: Int, k: Double = kBalance): DoubleArray {
        val w = 402.0
        val h = 874.0
        var col = night(y)
        for (i in Curtains.SPECS.indices) {
            val p = Curtains.pose(i, ti.toDouble())
            val cw = p.width * w
            val ch = p.height * h
            val cx = p.x * w + cw / 2
            val cy = p.y * h + ch / 2
            val skew = kotlin.math.tan(p.skewDegrees * Math.PI / 180)
            val ly = (y * h - cy) / p.sy
            val lx = (x * w - cx - skew * p.sx * ly) / p.sx
            if (kotlin.math.abs(lx) > cw / 2 || kotlin.math.abs(ly) > ch / 2) continue
            val (colour, alpha) = stop(Curtains.SPECS[i].stops, (ly + ch / 2) / ch)
            if (alpha > 0) col = over(colour, alpha * Curtains.STREAK_MEAN * Curtains.SPECS[i].nightOpacity * k, col)
        }
        return q8(col)
    }

    /** Each star's brightest pixels at [strength]: its core at its peak twinkle (base) x fade over the brightest stacked
     *  curtain pixel at its place over the walk's 442 s, and a flaring star's centre with both bars over that. */
    private fun skyPixels(strength: Double, unders: List<DoubleArray>): List<DoubleArray> {
        val star = BalanceScene.STAR_COLOUR.let { doubleArrayOf(it.r / 255.0, it.g / 255.0, it.b / 255.0) }
        return BalanceScene.STARS.zip(unders).flatMap { (s, g) ->
            val core = s.base * BalanceScene.fade(s)
            val flare = BalanceScene.flare(s, s.base)
            var c = over(star, min(1.0, core * strength), g)
            val out = mutableListOf(q8(c))
            if (flare > 0) {
                repeat(2) { c = over(star, min(1.0, flare * strength), c) }
                out += q8(c)
            }
            out
        }
    }

    private val nightUnders by lazy { BalanceScene.STARS.map { s -> (0 until 442).map { curtainAt(s.x, s.y, it) }.maxBy { lum8(it) } } }

    /** Every stacked-curtain pixel of the walk at Balance's strength (442 s, the 21 x 27 grid: sky_floors.py's
     *  sky_pixels), distinct, brightest last. */
    private val walkPixels by lazy {
        val xs = (0 until 21).map { it * 0.05 }
        val ys = (0 until 27).map { 0.07 + it * 0.02 }
        val seen = HashMap<List<Double>, DoubleArray>()
        for (ti in 0 until 442) for (y in ys) for (x in xs) curtainAt(x, y, ti).let { seen.getOrPut(it.toList()) { it } }
        seen.values.sortedBy { lum8(it) }
    }

    /** Decision 393: the most a star can still add inside a word's bounds through the mask: it reaches the bounds only if
     *  its reach (its disc's radius, or a flaring star's bar half 3 r, plus half a pixel) passes the zone's pad, and then
     *  at most the shade at the reach's end. (core, flare) at strength 1 (sky_floors.py --393: 0, 0.005732). */
    private fun starResidue(): Pair<Double, Double> {
        val pad = BalanceSky.SCRIM_PAD.toDouble()
        val feather = BalanceSky.SCRIM_FEATHER.toDouble()
        fun shadeAt(d: Double) = BalanceSky.smoothstep(d / feather)
        var core = 0.0
        var flare = 0.0
        for (s in BalanceScene.STARS) {
            if (s.radius + 0.5 > pad) core = max(core, s.base * BalanceScene.fade(s) * shadeAt(s.radius + 0.5 - pad))
            if (s.radius > 1.5 && s.base > 0.75 && 3 * s.radius + 0.5 > pad) {
                flare = max(flare, (s.base - 0.75) * 1.4 * BalanceScene.fade(s) * shadeAt(3 * s.radius + 0.5 - pad))
            }
        }
        return core to flare
    }

    /** The sky inside a word's zone: the 40 brightest walk pixels, bare and with the most a star can still add there. */
    private val zoneSky by lazy {
        val star = BalanceScene.STAR_COLOUR.let { doubleArrayOf(it.r / 255.0, it.g / 255.0, it.b / 255.0) }
        val (core, flare) = starResidue()
        val top = walkPixels.takeLast(40)
        top.map { px ->
            var c = over(star, min(1.0, core), px)
            repeat(2) { c = over(star, min(1.0, flare), c) }
            q8(c)
        } + top
    }

    /** Decision 393 (sky_floors.py --393, fix/sky_floors_393_floors.out; replaces decision 388's block scrim at 0.80): at
     *  Balance's strength 0.71 the curtains alone fail the words (text 4.922, textDim 2.207 bare); the stars are shaded
     *  out of each word's zone (a flare's tip, 0.005732, is all that reaches the bounds), and the run's own scrim of
     *  Tok.bg at 0.50 keeps text 10.081 and textDim 4.521; 0.49 fails textDim (4.465); text alone would need 0.26. A
     *  chip's words on their film need 0.14 (4.532; 0.13 gives 4.479), and fail on the bare sky (3.839 masked, 1.014 over
     *  an unmasked star). */
    @Test
    fun every_word_on_balances_sky_keeps_its_floor() {
        val set = ThemeSet.AURORA_DARK
        val text = q8(rgb(Tok.text.of(set)))
        val dim = q8(rgb(Tok.textDim.of(set)))
        val bg = rgb(Tok.bg.of(set))
        assertEquals("the prototype's strength", 1.0, BalanceSky.STAR_STRENGTH, 0.0)
        val (core, flare) = starResidue()
        assertEquals("no star's disc reaches a word's bounds", 0.0, core, 0.0)
        assertEquals("a flare's tip", 0.005732, flare, 1e-6)
        fun scrim(a: Double) = zoneSky.map { q8(over(bg, a, it)) }
        fun worst(ink: DoubleArray, a: Double) = scrim(a).minOf { ratio(ink, it) }
        val a = BalanceSky.scrimAlpha(AppTheme.AURORA, dark = true)
        assertTrue("text on the scrim: ${worst(text, a)}", worst(text, a) >= 7.0)
        assertTrue("textDim on the scrim: ${worst(dim, a)}", worst(dim, a) >= 4.5)
        assertEquals(10.081, worst(text, a), 0.002)
        assertEquals(4.521, worst(dim, a), 0.002)
        // The negatives: one step lighter fails the faint words; the bare curtains fail both.
        assertTrue("0.49 fails textDim", worst(dim, a - 0.01) < 4.5)
        assertEquals(4.465, worst(dim, a - 0.01), 0.002)
        assertTrue("text alone holds at 0.26", worst(text, 0.26) >= 7.0 && worst(text, 0.25) < 7.0)
        assertEquals("no scrim: text on the bare curtains", 4.922, walkPixels.takeLast(40).minOf { ratio(text, it) }, 0.002)
        // The chips: text on a film of text, on their own lighter scrim.
        fun chip(grounds: List<DoubleArray>) = grounds.minOf { ratio(text, q8(over(rgb(Tok.text.of(set)), BalanceHero.chipFilm(true).toDouble(), it))) }
        val c = BalanceSky.scrimAlpha(AppTheme.AURORA, dark = true, chip = true)
        assertEquals("chip words on their scrim", 4.532, chip(scrim(c)), 0.002)
        assertTrue("0.13 fails the chips", chip(scrim(c - 0.01)) < 4.5)
        assertTrue("no scrim fails the chips", chip(scrim(0.0)) < 4.5)
        assertEquals("chip words over an unmasked star", 1.014, chip(skyPixels(BalanceSky.STAR_STRENGTH, nightUnders) + walkPixels.takeLast(8)), 0.002)
    }

    /** Decision 393: the star mask. Inside a zone's core (its bounds + the pad) no star; at the feather's end a star in
     *  full; between, smoothstep of the distance from the core; the strongest zone wins. */
    @Test
    fun the_stars_are_shaded_out_of_the_words_zones() {
        val z = androidx.compose.ui.geometry.Rect(100f, 100f, 200f, 140f)
        val pad = BalanceSky.SCRIM_PAD.toFloat()
        val feather = BalanceSky.SCRIM_FEATHER.toFloat()
        assertEquals(4, BalanceSky.SCRIM_PAD)
        assertEquals(16, BalanceSky.SCRIM_FEATHER)
        fun shade(x: Float, y: Float, zones: List<androidx.compose.ui.geometry.Rect> = listOf(z)) = BalanceSky.starShade(x, y, zones, pad, feather)
        assertEquals("inside", 0.0, shade(150f, 120f), 0.0)
        assertEquals("on the core's edge", 0.0, shade(204f, 120f), 0.0)
        assertEquals("half the feather out", 0.5, shade(212f, 120f), 1e-9)
        assertEquals("a quarter out", 0.15625, shade(208f, 120f), 1e-6)
        assertEquals("the feather's end", 1.0, shade(220f, 120f), 0.0)
        assertEquals("beyond", 1.0, shade(300f, 300f), 0.0)
        // The corner: the distance is Euclidean from the core's corner (a soft rounded zone).
        assertEquals(BalanceSky.smoothstep(10.0 / 16), shade(204f + 6f, 144f + 8f), 1e-6)
        assertEquals("no zone: the star in full", 1.0, shade(150f, 120f, emptyList()), 0.0)
        val far = androidx.compose.ui.geometry.Rect(0f, 0f, 10f, 10f)
        assertEquals("the strongest zone wins", 0.0, shade(150f, 120f, listOf(far, z)), 0.0)
        // The registry: provided once beside the art holder; a run reports its window bounds; the sky reads them.
        assertTrue("LocalWordZones provides remember { WordZones() }," in kt("AppRoot.kt"))
        val scrim = kt("BalanceSky.kt").substringAfter("fun Modifier.skyScrim(dark: Boolean, chip: Boolean = false): Modifier = composed {").substringBefore("\n}\n")
        assertTrue("val r = Rect(c.positionInWindow(), c.size.toSize())" in scrim)
        // (Sabotage S10's first run: a run that measured but never wrote its zone survived; the write is pinned too.)
        assertTrue("if (zones.rects[key] != r) zones.rects[key] = r" in scrim)
        assertTrue("onDispose { zones.rects.remove(key) }" in scrim)
        val ground = kt("ThemeMotion.kt").substringAfter("private fun Modifier.curtainsGround(").substringBefore("\n}\n")
        assertTrue("val zones = if (balance) LocalWordZones.current else null" in ground)
        assertTrue("zones?.local(origin[0] - b.left, origin[1] - b.top).orEmpty()," in ground)
        val zones = WordZones()
        zones.rects["a"] = androidx.compose.ui.geometry.Rect(10f, 20f, 30f, 40f)
        assertEquals(listOf(androidx.compose.ui.geometry.Rect(5f, 5f, 25f, 25f)), zones.local(5f, 15f))
    }

    /** Decision 388, re-derived by decision 393 over Balance's brighter curtains: the glass cards left on the bare sky.
     *  Where the glass blurs the art (API 31+, the 20 dp radius, sigma 0.57735 x 20 + 0.5 = 12.05 dp) a star keeps
     *  1 - exp(-r^2 / 2 sigma^2) of its alpha under the card and every word holds (textDim 5.403); with no blur (film
     *  0.82) the field draws at 0.47, the largest that holds (0.48 fails owed, 4.450). */
    @Test
    fun the_glass_on_the_sky_keeps_its_floors() {
        val set = ThemeSet.AURORA_DARK
        val surface = rgb(Tok.surface.of(set))
        val star = BalanceScene.STAR_COLOUR.let { doubleArrayOf(it.r / 255.0, it.g / 255.0, it.b / 255.0) }
        fun cards(film: Double, grounds: List<DoubleArray>) =
            grounds.map { q8(over(doubleArrayOf(1.0, 1.0, 1.0), GlassLook.LIFT_DARK.toDouble(), over(surface, film, it))) }
        fun worst(tok: Tok, cs: List<DoubleArray>) = cs.minOf { ratio(q8(rgb(tok.of(set))), it) }
        val sigma = 0.57735 * TabBarGround.BLUR_RADIUS + 0.5
        val bright = walkPixels.takeLast(8)
        val blurred = BalanceScene.STARS.zip(nightUnders).map { (s, g) ->
            val keep = 1 - kotlin.math.exp(-(s.radius * s.radius) / (2 * sigma * sigma))
            q8(over(star, min(1.0, s.base * BalanceScene.fade(s) * BalanceSky.STAR_STRENGTH * keep), g))
        } + bright
        val blur = cards(GlassLook.film(true).toDouble(), blurred)
        assertEquals(5.403, worst(Tok.textDim, blur), 0.002)
        for ((tok, floor) in listOf(Tok.text to 7.0, Tok.textDim to 4.5, Tok.owing to 4.5, Tok.owed to 4.5, Tok.accent to 4.5)) {
            assertTrue("${tok.name} on blurring glass", worst(tok, blur) >= floor)
        }
        val raw = cards(GlassLook.film(false).toDouble(), skyPixels(BalanceSky.STAR_STRENGTH, nightUnders) + bright)
        assertTrue("unblurred glass over the prototype's stars fails", worst(Tok.textDim, raw) < 4.5 || worst(Tok.owed, raw) < 4.5)
        val fallback = cards(GlassLook.film(false).toDouble(), skyPixels(BalanceSky.NO_BLUR_STAR_STRENGTH, nightUnders) + bright)
        for ((tok, floor) in listOf(Tok.text to 7.0, Tok.textDim to 4.5, Tok.owing to 4.5, Tok.owed to 4.5, Tok.accent to 4.5)) {
            assertTrue("${tok.name} on unblurred glass at the fallback strength", worst(tok, fallback) >= floor)
        }
        val beyond = cards(GlassLook.film(false).toDouble(), skyPixels(BalanceSky.NO_BLUR_STAR_STRENGTH + 0.01, nightUnders) + bright)
        assertEquals("one step over the fallback fails owed", 4.450, worst(Tok.owed, beyond), 0.002)
    }

    /** Decision 393: the scrim's rings make exactly its alpha at the core, rising by smoothstep from its feather; it sits
     *  on each word run (the title, the date and the greeting, the kicker, each amount, the settled line and detail, each
     *  chip at the chips' alpha, the section labels, the empty state's words), never on a full-width block, and draws
     *  nothing where its alpha is 0. */
    @Test
    fun the_scrim_is_soft_and_exactly_its_alpha() {
        val rings = BalanceSky.scrimRings(0.50)
        assertEquals(8, rings.size)
        var cum = 0.0
        val reached = rings.map { a -> (1 - (1 - cum) * (1 - a)).also { cum = it } }
        assertEquals("the core", 0.50, cum, 1e-12)
        for ((k, c) in reached.withIndex()) {
            val u = (k + 1) / 8.0
            assertEquals("ring $k", 0.50 * u * u * (3 - 2 * u), c, 1e-12)
        }
        assertTrue("rising outward to inward", reached.zipWithNext().all { (a, b) -> b > a })
        assertEquals("sky_floors_393_floors.out's outermost ring", 0.021484, rings.first(), 1e-6)
        assertEquals("the chips' outermost ring", 0.006016, BalanceSky.scrimRings(0.14).first(), 1e-6)
        assertEquals(emptyList<Double>(), BalanceSky.scrimRings(0.50, rings = 0))
        val sky = kt("BalanceSky.kt").substringAfter("fun Modifier.skyScrim(dark: Boolean, chip: Boolean = false): Modifier = composed {").substringBefore("\n}\n")
        assertTrue("nothing at 0", "if (alpha <= 0.0) return@composed Modifier" in sky)
        assertTrue("the night ground", "val colour = Tok.bg(dark)" in sky)
        assertTrue("the core past the bounds, the feather beyond", "val grow = pad + out" in sky)
        val o = kt("OverviewTab.kt")
        assertTrue("the title", "titleBehind = Modifier.skyScrim(dark)," in o)
        assertFalse("no block scrim (decision 388's plate)", "fillMaxWidth().skyScrim(dark)" in o)
        assertTrue("the greeting's lines", "HomeGreeting(vaultPath, dark, run = Modifier.skyScrim(dark))" in o)
        assertTrue("Text(Type.kicker(date), style = Type.microLabel(dark).copy(fontSize = TypeScale.dateLine.sp), modifier = run)" in kt("Profile.kt"))
        assertTrue("Text(Greeting.line(now.hour, name), style = GreetingStyle.style(dark), modifier = run)" in kt("Profile.kt"))
        val hero = o.substringAfter("private fun GrowingHero(").substringBefore("\n}\n")
        assertTrue("val run = if (onSky) Modifier.skyScrim(dark) else Modifier" in hero)
        // The kicker (`modifier = run)`), the big amount (`strong, run)`), each mixed amount (`.then(run))`), the settled
        // line and its detail (`modifier = run)` twice).
        assertEquals("five runs", 5, hero.split("run)").size - 1)
        assertFalse("no scrim on the rows' glass", "InsightRow(row, dark, onOpen = { row.groupId?.let(onOpenGroup) ?: onOpenSpending() }).skyScrim" in hero)
        val chip = o.substringAfter("private fun HeroChip(").substringBefore("\n}\n")
        assertTrue("each chip's words, the chips' alpha", ".skyScrim(dark, chip = true)" in chip)
        assertEquals("the three section labels", 3, o.split("Modifier.padding(top = 4.dp).skyScrim(dark), color = Tok.text(dark))").size - 1)
        val empty = o.substringAfter("private fun EmptyHome(").substringBefore("\n}\n")
        assertEquals("the empty state's two runs", 2, empty.split("modifier = Modifier.skyScrim(dark))").size - 1)
        // (Decision 393 fold fix, amended on purpose: the title now sits inside the fold's provider, one level deeper.)
        assertTrue("the scaffold draws it behind the title", "modifier = titleBehind\n                        .semantics { heading() }" in kt("SkiptiBar.kt"))
    }

    /** Decision 393 fix (the verify review's Minor 1): the large title's scrim follows the title's fold on both phones:
     *  the fold is the share of the title's box gone under the bar's lower edge (0 open, 1 folded, where the inline title
     *  takes over); the scrim draws at (1 - fold) and its zone goes once folded, so nothing dark shows through the bar's
     *  glass. The twin of iOS's `LargeTitleScrim.fold(under:height:)`, read here. */
    @Test
    fun the_title_scrim_follows_the_titles_fold() {
        assertEquals("still below the bar", 0f, BarDecisions.largeTitleFold(-12f, 40f), 0f)
        assertEquals("at the bar's edge", 0f, BarDecisions.largeTitleFold(0f, 40f), 0f)
        assertEquals("half under", 0.5f, BarDecisions.largeTitleFold(20f, 40f), 1e-6f)
        assertEquals("all under", 1f, BarDecisions.largeTitleFold(40f, 40f), 0f)
        assertEquals("past it", 1f, BarDecisions.largeTitleFold(90f, 40f), 0f)
        assertEquals("no box yet", 1f, BarDecisions.largeTitleFold(5f, 0f), 0f)
        // The scaffold hands the fold to what is behind its title, from the title's own box and the scroll.
        val bar = kt("SkiptiBar.kt")
        assertTrue("{ BarDecisions.largeTitleFold((barPx - (titleTop - scroll.value)).toFloat(), titleHeight.toFloat()) }" in bar)
        assertTrue("CompositionLocalProvider(LocalLargeTitleFold provides fold) {" in bar)
        assertTrue("titleTop = y + topPadPx" in bar && "titleHeight = it.size.height" in bar)
        // The scrim fades by it and drops its zone once folded.
        val scrim = kt("BalanceSky.kt").substringAfter("fun Modifier.skyScrim(dark: Boolean, chip: Boolean = false): Modifier = composed {").substringBefore("\n}\n")
        assertTrue("val fold = LocalLargeTitleFold.current" in scrim)
        assertTrue("if (fold != null && fold() >= 1f) {\n            zones.rects.remove(key)" in scrim)
        assertTrue("val shown = if (fold == null) 1f else 1f - fold()" in scrim)
        assertTrue("if (shown <= 0f) return@drawBehind" in scrim)
        assertTrue("alpha = a.toFloat() * shown," in scrim)
        // iOS's twin: the same fold, the same bar, each ring at its alpha times what is shown.
        assertTrue("static func fold(under: CGFloat, height: CGFloat) -> CGFloat { height <= 0 ? 1 : min(1, max(0, under / height)) }" in swift)
        assertTrue("static let barHeight: CGFloat = 44" in swift)
        assertEquals(44, BarDecisions.BAR_HEIGHT)
        assertTrue(".skyScrim(fade: 1 - folded)" in swift)
        assertTrue("folded = Self.fold(under: Self.barBottom - top, height: size.height)" in swift)
        val iosScrim = java.io.File("../../ios/Skipti/App/BalanceSky.swift").readText()
        assertTrue("with: .color(colour.opacity(a * shown)))" in iosScrim)
    }

    /** An insight row's words on its surface, every theme: the title in textDim, the group in text, the amount in owing,
     *  owed or text; the tile's glyph (owing, owed, accent) on its soft ground at 3:1 (a graphic). Norse's card is its
     *  gradient (both stops); the others their surface. Aurora's glass over the sky is measured above. */
    @Test
    fun an_insight_rows_words_keep_their_floors_in_every_theme() {
        for (set in ThemeSet.entries) {
            val grounds = if (set == ThemeSet.NORSE) listOf(ThemeArt.color("norseCardTop"), ThemeArt.color("norseCardBottom")).map(::rgb)
            else listOf(rgb(Tok.surface.of(set)))
            for (g in grounds) {
                for ((tok, floor) in listOf(Tok.text to 7.0, Tok.textDim to 4.5, Tok.owing to 4.5, Tok.owed to 4.5)) {
                    val r = ratio(q8(rgb(tok.of(set))), q8(g))
                    assertTrue("$set ${tok.name} on the row: $r", r >= floor)
                }
            }
            for ((ink, soft) in listOf(Tok.owing to Tok.owingSoft, Tok.owed to Tok.owedSoft, Tok.accent to Tok.accentSoft)) {
                val r = ratio(q8(rgb(ink.of(set))), q8(rgb(soft.of(set))))
                assertTrue("$set ${ink.name} glyph on ${soft.name}: $r", r >= 3.0)
            }
        }
    }

    /** The row is its own frosted surface, a button that opens its group or Your spending; the tile takes the panel shape
     *  (one decision); keyed by kind so D-250's row motion animates growth. */
    @Test
    fun the_rows_are_surfaces_keyed_by_kind() {
        val o = kt("OverviewTab.kt")
        val row = o.substringAfter("private fun InsightRow(").substringBefore("\n}\n")
        assertTrue(".glassCard(dark, radius = BalanceHero.ROW_RADIUS, padding = 0)" in row)
        assertTrue(".clip(ThemeArt.panelShape(theme, BalanceHero.TILE_RADIUS))" in row)
        assertTrue("TabIcons.ArrowUp" in row && "TabIcons.ArrowDown" in row && "TabIcons.Calendar" in row)
        assertTrue("role = Role.Button" in row)
        val hero = o.substringAfter("private fun GrowingHero(").substringBefore("\n}\n")
        assertTrue("MovingRows(rows, key = { it.kind.key }, spacing = BalanceHero.ROW_GAP.dp) { row, _ ->" in hero)
        assertTrue("InsightRow(row, dark, onOpen = { row.groupId?.let(onOpenGroup) ?: onOpenSpending() })" in hero)
        // Settle up: a real button with the chip's look and a 48 dp target (decision 376).
        val chip = o.substringAfter("private fun HeroChip(").substringBefore("\n}\n")
        assertTrue(".heightIn(min = BalanceHero.CHIP_TARGET.dp)" in chip)
        assertTrue("Modifier.clickable(role = Role.Button, onClickLabel = BalanceHeroCopy.SETTLE_HINT, onClick = onClick)" in chip)
        assertEquals(48, BalanceHero.CHIP_TARGET)
        // In the card themes the hero keeps its card and art (their own art, decision 364).
        assertTrue("Modifier.fillMaxWidth().heroArt(dark, ThemeArt.cardShape(theme)).padding(20.dp)" in hero)
        // The home read carries core's rows, from the overview it already made.
        assertTrue("ffiOverviewInsights(overview, named)" in o)
    }
}
