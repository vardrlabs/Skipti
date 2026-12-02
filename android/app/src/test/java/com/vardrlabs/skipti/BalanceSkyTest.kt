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
        assertEquals(OverviewCopy.ACROSS, BalanceHeroCopy.MIXED)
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
        // Decision 388: the stars at the prototype's strength and the scrim's values, both shells.
        assertEquals(
            mapOf(
                "starStrength" to BalanceSky.STAR_STRENGTH, "noBlurStarStrength" to BalanceSky.NO_BLUR_STAR_STRENGTH,
                "scrimAlphaDark" to BalanceSky.SCRIM_ALPHA_DARK, "scrimAlphaLight" to BalanceSky.SCRIM_ALPHA_LIGHT,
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
        assertEquals(0.80, BalanceSky.scrimAlpha(AppTheme.AURORA, dark = true), 0.0)
        assertEquals(0.0, BalanceSky.scrimAlpha(AppTheme.AURORA, dark = false), 0.0)
        assertEquals(0.0, BalanceSky.scrimAlpha(AppTheme.NORSE, dark = true), 0.0)
        assertEquals(0.0, BalanceSky.scrimAlpha(AppTheme.VARDR, dark = true), 0.0)
        // The prototype's stars where the glass blurs the art, the measured strength where it cannot (below API 31).
        assertEquals(1.0, BalanceSky.starStrength(glassBlurs = true), 0.0)
        assertEquals(0.54, BalanceSky.starStrength(glassBlurs = false), 0.0)
        // The shell picks the tab's sky, and a sliding page its own.
        val root = kt("AppRoot.kt")
        assertTrue("val shellSky = BalanceSky.sky(TabPage(selectedTab, openGroup, spendingOpen).balanceRoot)" in root)
        assertTrue(".pageArt(dark, shellSky)" in root)
        // Balance's sky trades the page's eight still stars for its field, over the same curtains.
        val motion = kt("ThemeMotion.kt")
        val ground = motion.substringAfter("private fun Modifier.curtainsGround(").substringBefore("\n}\n")
        assertTrue("val starStrength = if (dark && !balance) Strength.of(\"auroraDarkPageStars\") else 0f" in ground)
        assertTrue("val curtainStrength = Strength.of(if (dark) \"auroraDarkPageCurtains\" else \"auroraLightPageCurtains\")" in ground)
        assertTrue(".artCanvas(Curtains.STILL, motion) { t ->" in ground)
        assertTrue("BalanceSky.starStrength(TabBarGround.blurs(Build.VERSION.SDK_INT))" in ground)
    }

    @Test
    fun the_stars_twinkle_and_still_at_their_base() {
        val s = BalanceScene.STARS[0] // (0.000055, 0.920765, r 0.826008, phase 1.32226, frequency 1.152308, base 0.6729)
        val fade = 1 - (0.920765 - 0.55) * 1.4
        // Decision 388: the prototype's strength (1) by default, the given one otherwise.
        assertEquals("still: base x fade", 0.6729 * fade, BalanceSky.starAlpha(s, 123.4, still = true), 1e-9)
        assertEquals("still at the no-blur strength", 0.6729 * fade * 0.54, BalanceSky.starAlpha(s, 123.4, true, 0.54), 1e-9)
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
        assertEquals((0.95 - 0.75) * 1.4 * 0.54, BalanceSky.flareAlpha(big, 0.0, true, 0.54), 1e-9)
        assertEquals(0.0, BalanceSky.flareAlpha(BalanceScene.Star(0.5, 0.2, 1.4, 0.0, 1.0, 0.95), 0.0, true), 0.0)
        assertEquals(0.0, BalanceSky.flareAlpha(BalanceScene.Star(0.5, 0.2, 1.6, 0.0, 1.0, 0.7), 0.0, true), 0.0)
        // The field draws over the curtains and passes the still flag the clock decides.
        val stars = kt("BalanceSky.kt").substringAfter("class BalanceStars(").substringBefore("\n}\n")
        assertTrue("val a = BalanceSky.starAlpha(s, t, still, strength).toFloat()" in stars)
        assertTrue("val f = BalanceSky.flareAlpha(s, t, still, strength).toFloat()" in stars)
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
        assertTrue("if (scene) Modifier.fillRemainingHeight() else Modifier.fillMaxWidth()," in o)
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

    /** The dark page's stacked curtains at (x, y) at second ti, 8-bit (the walk's model, sky_floors.py's curtain_at). */
    private fun curtainAt(x: Double, y: Double, ti: Int): DoubleArray {
        val w = 402.0
        val h = 874.0
        val k = Strength.METRICS.getValue("auroraDarkPageCurtains")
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

    /** Decision 388 (sky_floors.py --scrim, sky_floors_388.out): with the stars at the prototype's strength every word left
     *  on Balance's night sky sits on the scrim, Tok.bg at 0.80 over the brightest sky pixel under it (each star at its
     *  peak over the brightest stacked-curtain pixel at its place): text 10.278, textDim 4.610 (the faint words keep
     *  their own colour); 0.79 fails textDim (4.471); text alone would need 0.70. The chips' words on their film on it. */
    @Test
    fun every_word_on_balances_sky_keeps_its_floor() {
        val set = ThemeSet.AURORA_DARK
        val text = q8(rgb(Tok.text.of(set)))
        val dim = q8(rgb(Tok.textDim.of(set)))
        val bg = rgb(Tok.bg.of(set))
        val sky = skyPixels(BalanceSky.STAR_STRENGTH, nightUnders)
        fun scrim(a: Double) = sky.map { q8(over(bg, a, it)) }
        fun worst(ink: DoubleArray, a: Double) = scrim(a).minOf { ratio(ink, it) }
        val a = BalanceSky.scrimAlpha(AppTheme.AURORA, dark = true)
        assertEquals("the prototype's strength", 1.0, BalanceSky.STAR_STRENGTH, 0.0)
        assertTrue("text on the scrim: ${worst(text, a)}", worst(text, a) >= 7.0)
        assertTrue("textDim on the scrim: ${worst(dim, a)}", worst(dim, a) >= 4.5)
        assertEquals(10.278, worst(text, a), 0.002)
        assertEquals(4.610, worst(dim, a), 0.002)
        // The negatives: one step lighter fails the faint words; and with no scrim the words fail on the field.
        assertTrue("0.79 fails textDim", worst(dim, a - 0.01) < 4.5)
        assertEquals(4.471, worst(dim, a - 0.01), 0.002)
        assertTrue("text alone holds at 0.70", worst(text, 0.70) >= 7.0 && worst(text, 0.69) < 7.0)
        assertTrue("no scrim: text fails over the stars", worst(text, 0.0) < 7.0)
        val chip = scrim(a).minOf { ratio(text, q8(over(rgb(Tok.text.of(set)), BalanceHero.chipFilm(true).toDouble(), it))) }
        assertEquals("chip words on their film on the scrim", 7.324, chip, 0.002)
    }

    /** Decision 388: the glass cards left on the bare sky. Where the glass blurs the art (API 31+, the 20 dp radius, sigma
     *  0.57735 x 20 + 0.5 = 12.05 dp) a star keeps 1 - exp(-r^2 / 2 sigma^2) of its alpha under the card and every word
     *  holds (textDim 6.294); with no blur (film 0.82) the prototype's stars fail textDim (3.863) and owed (3.585), so
     *  there the field draws at 0.54, the largest that holds (sky_floors_388.out). */
    @Test
    fun the_glass_on_the_sky_keeps_its_floors() {
        val set = ThemeSet.AURORA_DARK
        val surface = rgb(Tok.surface.of(set))
        val star = BalanceScene.STAR_COLOUR.let { doubleArrayOf(it.r / 255.0, it.g / 255.0, it.b / 255.0) }
        fun cards(film: Double, grounds: List<DoubleArray>) =
            grounds.map { q8(over(doubleArrayOf(1.0, 1.0, 1.0), GlassLook.LIFT_DARK.toDouble(), over(surface, film, it))) }
        fun worst(tok: Tok, cs: List<DoubleArray>) = cs.minOf { ratio(q8(rgb(tok.of(set))), it) }
        val sigma = 0.57735 * TabBarGround.BLUR_RADIUS + 0.5
        val blurred = BalanceScene.STARS.zip(nightUnders).map { (s, g) ->
            val keep = 1 - kotlin.math.exp(-(s.radius * s.radius) / (2 * sigma * sigma))
            q8(over(star, min(1.0, s.base * BalanceScene.fade(s) * BalanceSky.STAR_STRENGTH * keep), g))
        }
        val blur = cards(GlassLook.film(true).toDouble(), blurred)
        assertEquals(6.294, worst(Tok.textDim, blur), 0.002)
        for ((tok, floor) in listOf(Tok.text to 7.0, Tok.textDim to 4.5, Tok.owing to 4.5, Tok.owed to 4.5, Tok.accent to 4.5)) {
            assertTrue("${tok.name} on blurring glass", worst(tok, blur) >= floor)
        }
        val raw = cards(GlassLook.film(false).toDouble(), skyPixels(BalanceSky.STAR_STRENGTH, nightUnders))
        assertEquals("unblurred glass over the prototype's stars", 3.863, worst(Tok.textDim, raw), 0.002)
        val fallback = cards(GlassLook.film(false).toDouble(), skyPixels(BalanceSky.NO_BLUR_STAR_STRENGTH, nightUnders))
        for ((tok, floor) in listOf(Tok.text to 7.0, Tok.textDim to 4.5, Tok.owing to 4.5, Tok.owed to 4.5, Tok.accent to 4.5)) {
            assertTrue("${tok.name} on unblurred glass at the fallback strength", worst(tok, fallback) >= floor)
        }
        val beyond = cards(GlassLook.film(false).toDouble(), skyPixels(BalanceSky.NO_BLUR_STAR_STRENGTH + 0.01, nightUnders))
        assertTrue("one step over the fallback fails", listOf(Tok.textDim, Tok.owed).any { worst(it, beyond) < 4.5 })
    }

    /** Decision 388: the scrim's rings make exactly its alpha at the core, rising by smoothstep from its feather; it sits
     *  under the title, the greeting-and-hero block, the section labels and the empty state, and draws nothing where its
     *  alpha is 0. */
    @Test
    fun the_scrim_is_soft_and_exactly_its_alpha() {
        val rings = BalanceSky.scrimRings(0.80)
        assertEquals(12, rings.size)
        var cum = 0.0
        val reached = rings.map { a -> (1 - (1 - cum) * (1 - a)).also { cum = it } }
        assertEquals("the core", 0.80, cum, 1e-12)
        for ((k, c) in reached.withIndex()) {
            val u = (k + 1) / 12.0
            assertEquals("ring $k", 0.80 * u * u * (3 - 2 * u), c, 1e-12)
        }
        assertTrue("rising outward to inward", reached.zipWithNext().all { (a, b) -> b > a })
        assertEquals("sky_floors_388.out's outermost ring", 0.015741, rings.first(), 1e-6)
        assertEquals(emptyList<Double>(), BalanceSky.scrimRings(0.80, rings = 0))
        val sky = kt("BalanceSky.kt").substringAfter("fun Modifier.skyScrim(dark: Boolean): Modifier {").substringBefore("\n}\n")
        assertTrue("nothing at 0", "if (alpha <= 0.0) return this" in sky)
        assertTrue("the night ground", "val colour = Tok.bg(dark)" in sky)
        assertTrue("the core past the bounds, the feather beyond", "val grow = pad + out" in sky)
        val o = kt("OverviewTab.kt")
        assertTrue("the title", "titleBehind = Modifier.skyScrim(dark)," in o)
        assertTrue("the greeting and the hero", "Column(Modifier.fillMaxWidth().skyScrim(dark), verticalArrangement = Arrangement.spacedBy(BarDecisions.CONTENT_SPACING.dp)) {" in o)
        assertEquals("the three section labels", 3, o.split("Modifier.padding(top = 4.dp).skyScrim(dark), color = Tok.text(dark))").size - 1)
        assertTrue("the empty state", "Column(Modifier.skyScrim(dark), verticalArrangement = Arrangement.spacedBy(HomeEmpty.SPACING.dp)) {" in o)
        assertTrue("the scaffold draws it behind the title", "modifier = titleBehind\n                    .semantics { heading() }" in kt("SkiptiBar.kt"))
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
