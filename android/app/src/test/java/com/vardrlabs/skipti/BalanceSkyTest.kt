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

    /** D-272 (decision 411, amended on purpose: D-268's words became the Calm hero's). */
    @Test
    fun the_hero_words_match_ios() {
        val ios = swiftStrings(swiftEnum("BalanceHeroCopy"))
        val android = mapOf(
            "owed" to BalanceHeroCopy.OWED, "owe" to BalanceHeroCopy.OWE,
            "owesYouMost" to BalanceHeroCopy.OWES_YOU_MOST, "youOweMost" to BalanceHeroCopy.YOU_OWE_MOST,
            "across" to BalanceHeroCopy.ACROSS, "spentBefore" to BalanceHeroCopy.SPENT_BEFORE, "spentAfter" to BalanceHeroCopy.SPENT_AFTER,
            "seeAll" to BalanceHeroCopy.SEE_ALL, "seeOne" to BalanceHeroCopy.SEE_ONE,
            "aGroup" to BalanceHeroCopy.A_GROUP, "openGroup" to BalanceHeroCopy.OPEN_GROUP,
            "openGroups" to BalanceHeroCopy.OPEN_GROUPS, "settleHint" to BalanceHeroCopy.SETTLE_HINT,
        )
        assertEquals("every word, both shells", ios, android)
        // The approved artboard's own words (decision 411), verbatim.
        assertEquals("You're owed", BalanceHeroCopy.OWED)
        assertEquals("Owes you most", BalanceHeroCopy.OWES_YOU_MOST)
        assertEquals("You owe most", BalanceHeroCopy.YOU_OWE_MOST)
        assertEquals("across 3 groups", BalanceHeroCopy.acrossLine(3))
        assertEquals("across 1 group", BalanceHeroCopy.acrossLine(1))
        assertEquals("you spent $525.50 this month", BalanceHeroCopy.spentLine("$525.50"))
        assertEquals("See all 3 groups", BalanceHeroCopy.seeAllLine(3))
        assertEquals("one group is not \"all\"", "See your group", BalanceHeroCopy.seeAllLine(1))
        // iOS composes them the same way.
        val copy = swiftEnum("BalanceHeroCopy")
        assertTrue("static func acrossLine(_ groups: Int) -> String { \"\\(across) \\(OverviewCopy.groups(groups))\" }" in copy)
        assertTrue("static func spentLine(_ formatted: String) -> String { \"\\(spentBefore) \\(formatted) \\(spentAfter)\" }" in copy)
        assertTrue("static func seeAllLine(_ groups: Int) -> String { groups == 1 ? seeOne : \"\\(seeAll) \\(OverviewCopy.groups(groups))\" }" in copy)
        for (w in android.values) assertFalse("no em or en dash: $w", '\u2014' in w || '\u2013' in w)
    }

    @Test
    fun the_hero_measures_and_the_sky_match_ios() {
        val ios = swiftNumbers(swiftEnum("BalanceHero"))
        val android = mapOf(
            "heroAbove" to BalanceHero.HERO_ABOVE, "gap" to BalanceHero.GAP, "contextAbove" to BalanceHero.CONTEXT_ABOVE,
            "factsAbove" to BalanceHero.FACTS_ABOVE, "factGap" to BalanceHero.FACT_GAP, "factPad" to BalanceHero.FACT_PAD,
            "factRadius" to BalanceHero.FACT_RADIUS, "factLineGap" to BalanceHero.FACT_LINE_GAP, "dot" to BalanceHero.DOT,
            "dotGap" to BalanceHero.DOT_GAP, "actionsAbove" to BalanceHero.ACTIONS_ABOVE, "actionGap" to BalanceHero.ACTION_GAP,
            "heroBelow" to BalanceHero.HERO_BELOW, "twoGap" to BalanceHero.TWO_GAP,
        ).mapValues { it.value.toDouble() } + ("amountTracking" to BalanceHero.AMOUNT_TRACKING.toDouble())
        assertEquals(ios.keys, android.keys)
        for ((k, v) in android) assertEquals(k, ios.getValue(k), v, 1e-6)
        // The artboard's distances: 44 from the top row to the kicker (the page stack's 14 + 30), the amount to the
        // context line 4 + 6, the actions to "Your ledgers" 34 (16 + the stack's 14 + the label's 4).
        assertEquals(44, BarDecisions.CONTENT_SPACING + BalanceHero.HERO_ABOVE)
        assertEquals(34, BalanceHero.HERO_BELOW + BarDecisions.CONTENT_SPACING + 4)
        val sky = swiftNumbers(swiftEnum("BalanceSky"))
        // Decision 388: the stars at the prototype's strength. D-272 (amended on purpose: decision 393's scrim values gave
        // way to the soft fade's): the fade's top, its dawn, its shape, and decision 393's zone, both shells.
        assertEquals(
            mapOf(
                "starStrength" to BalanceSky.STAR_STRENGTH, "noBlurStarStrength" to BalanceSky.NO_BLUR_STAR_STRENGTH,
                "veilTop" to BalanceSky.VEIL_TOP, "veilLight" to BalanceSky.VEIL_LIGHT, "veilMid" to BalanceSky.VEIL_MID,
                "veilShapeTop" to BalanceSky.VEIL_SHAPE_TOP, "veilShapeMid" to BalanceSky.VEIL_SHAPE_MID,
                "veilShapeEnd" to BalanceSky.VEIL_SHAPE_END, "veilShapeScreen" to BalanceSky.VEIL_SHAPE_SCREEN,
                "zonePad" to BalanceSky.ZONE_PAD.toDouble(), "zoneFeather" to BalanceSky.ZONE_FEATHER.toDouble(),
                "side" to BalanceSky.SIDE.toDouble(),
            ),
            sky,
        )
        // The artboard's shape (its `.veil`: 0.62, 0.40 at 55%, 0 at 560 of its 844).
        assertEquals(0.62, BalanceSky.VEIL_SHAPE_TOP, 0.0)
        assertEquals(0.40, BalanceSky.VEIL_SHAPE_MID, 0.0)
        assertEquals(0.55, BalanceSky.VEIL_MID, 0.0)
        assertEquals(560.0 / 844.0, BalanceSky.VEIL_SHAPE_END / BalanceSky.VEIL_SHAPE_SCREEN, 0.0)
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
        // D-272 (amended on purpose): one short kicker; the mixed state none (each amount carries its word), settled none.
        assertEquals("You're owed", BalanceHero.kicker(BalanceHero.State.OWED))
        assertEquals("You owe", BalanceHero.kicker(BalanceHero.State.OWE))
        assertNull("mixed has no kicker", BalanceHero.kicker(BalanceHero.State.MIXED))
        assertNull("settled has no kicker", BalanceHero.kicker(BalanceHero.State.SETTLED))
        assertEquals(mixed, BalanceHero.amounts(mixed))
        assertEquals(emptyList<CurrencyAmountOut>(), BalanceHero.others(mixed))
        // Three totals, core's order (largest first): the first of each sign is shown, in core's order; the rest on the
        // quiet line (D-272: was a chip).
        val three = listOf(total("EUR", -50000), total("USD", 30000), total("GBP", -100))
        assertEquals(listOf(three[0], three[1]), BalanceHero.amounts(three))
        assertEquals(listOf(three[2]), BalanceHero.others(three))
        // Owed with two currencies: the first is big, the second on the quiet line (today's "You get back ...").
        val two = listOf(total("USD", 38850), total("EUR", 100))
        assertEquals(listOf(two[0]), BalanceHero.amounts(two))
        assertEquals(listOf(two[1]), BalanceHero.others(two))
        assertTrue(BalanceHero.settles(BalanceHero.State.MIXED))
        assertFalse("nothing to settle", BalanceHero.settles(BalanceHero.State.SETTLED))
        // D-272: the context line: the group count, then this month's spend while it shows.
        assertEquals(listOf("across 3 groups", "you spent $525.50 this month"), BalanceHero.context(3, "$525.50"))
        assertEquals("spending off Home or nothing this month: the count alone", listOf("across 2 groups"), BalanceHero.context(2, null))
        val spent = CurrencySpendingOut("USD", 52550, emptyList())
        assertTrue(BalanceHero.spentShows(spent, spendingOnHome = true))
        assertFalse("off Home", BalanceHero.spentShows(spent, spendingOnHome = false))
        assertFalse("nothing this month", BalanceHero.spentShows(CurrencySpendingOut("USD", 0, emptyList()), true))
        assertFalse("not read", BalanceHero.spentShows(null, true))
    }

    private fun named(id: String, name: String) =
        NamedGroupWire(GroupWire(id, name, "USD", listOf("a" + id.drop(1))), "a" + id.drop(1), listOf(MemberWire("a" + id.drop(1), "Me")))

    /** D-272 (amended on purpose: decision 372's rows are the facts now, "Spent this month" folded into the context line). */
    @Test
    fun the_facts_are_cores() {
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
        val state = BalanceHero.state(overview.totals)
        val facts = BalanceHero.facts(state, insights)
        assertEquals(
            listOf(
                BalanceHero.Fact(BalanceHero.Kind.OWED_MOST, "Owes you most", "Brooklyn apartment", 41200, "USD", brooklyn),
                BalanceHero.Fact(BalanceHero.Kind.OWE_MOST, "You owe most", "Lisbon trip", -31040, "EUR", lisbon),
            ),
            facts,
        )
        assertEquals("the size, never a sign the shell adds", 31040L, BalanceHero.shownMinor(facts[1]))
        // Negatives: settled shows no fact; a missing row leaves one fact; none leaves none.
        assertEquals(emptyList<BalanceHero.Fact>(), BalanceHero.facts(BalanceHero.State.SETTLED, insights))
        assertEquals(listOf("owe"), BalanceHero.facts(state, OverviewInsightsOut(null, insights.oweMost)).map { it.kind.key })
        assertEquals(emptyList<BalanceHero.Fact>(), BalanceHero.facts(state, null))
        // A group core could not name: never its id.
        val unnamed = OverviewInsightsOut(GroupInsightOut(brooklyn, null, "USD", 100), null)
        val fact = BalanceHero.facts(BalanceHero.State.OWED, unnamed).single()
        assertEquals("A group", fact.value)
        assertFalse(brooklyn in fact.value)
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
        // D-272 (amended on purpose: decision 393's scrim gave way to the soft fade): the fade on Aurora's night sky alone
        // (none at dawn; Norse and Vardr Labs draw their own art); the words are zones exactly where the field draws.
        assertEquals(0.56, BalanceSky.veilTop(AppTheme.AURORA, dark = true), 0.0)
        assertEquals(0.0, BalanceSky.veilTop(AppTheme.AURORA, dark = false), 0.0)
        assertEquals(0.0, BalanceSky.veilTop(AppTheme.NORSE, dark = true), 0.0)
        assertEquals(0.0, BalanceSky.veilTop(AppTheme.VARDR, dark = true), 0.0)
        assertTrue(BalanceSky.zones(AppTheme.AURORA, dark = true))
        assertFalse(BalanceSky.zones(AppTheme.AURORA, dark = false))
        assertFalse(BalanceSky.zones(AppTheme.NORSE, dark = true))
        assertFalse(BalanceSky.zones(AppTheme.VARDR, dark = true))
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
        val pad = BalanceSky.ZONE_PAD.toDouble()
        val feather = BalanceSky.ZONE_FEATHER.toDouble()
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

    /** D-272 (sky_floors.py --272, .drafts/052/d272/sky_floors_272.out): every ROW of Balance's night sky, ROW_PT apart
     *  over the 874 pt sky: its brightest stacked-curtain pixel over x (10 pt apart) and the walk's 442 s at Balance's
     *  strength 0.71, then the most a star can still put inside a word's bounds through the mask, then the soft fade at
     *  that row (Tok.bg at BalanceSky.veilAlpha), 8-bit. */
    private val rowPt = 4.0
    private fun veiledRows(top: Double): List<Pair<Double, DoubleArray>> {
        val bg = rgb(Tok.bg.of(ThemeSet.AURORA_DARK))
        return brightRows.map { (y, px) -> y to q8(over(bg, BalanceSky.veilAlpha(top, y / 874.0), px)) }
    }

    private val brightRows by lazy {
        val star = BalanceScene.STAR_COLOUR.let { doubleArrayOf(it.r / 255.0, it.g / 255.0, it.b / 255.0) }
        val (core, flare) = starResidue()
        val rows = mutableListOf<Pair<Double, DoubleArray>>()
        var y = 0.0
        while (y <= 874.0) {
            var best = DoubleArray(3)
            var bestL = -1.0
            for (xi in 0..40) {
                val x = min(402.0, xi * 10.0)
                for (ti in 0 until 442) {
                    val px = curtainAt(x / 402.0, y / 874.0, ti)
                    val l = lum8(px)
                    if (l > bestL) { best = px; bestL = l }
                }
            }
            var c = over(star, min(1.0, core), best)
            repeat(2) { c = over(star, min(1.0, flare), c) }
            rows += y to q8(c)
            y += rowPt
        }
        rows.toList()
    }

    /** D-272 (decision 411; replaces decision 393's per-run scrim, amended on purpose): at Balance's strength 0.71 the
     *  curtains alone fail the words (text 4.731, textDim 2.122 at 84 pt, bare); the stars are shaded out of each word's
     *  zone (a flare's tip, 0.005732, is all that reaches the bounds); ONE soft fade from the top of the sky at
     *  BalanceSky.VEIL_TOP 0.56 (the artboard's shape) keeps every row: text 10.104, textDim 4.531, groundAccent 7.138
     *  (at 92 pt); 0.55 fails textDim (4.471). Below the fade the bare sky holds. Light: no fade, every row holds. */
    @Test
    fun every_word_on_balances_sky_keeps_its_floor() {
        val set = ThemeSet.AURORA_DARK
        val inks = listOf(Tok.text to 7.0, Tok.textDim to 4.5, Tok.groundAccent to 4.5).map { (t, f) -> Triple(t.name, q8(rgb(t.of(set))), f) }
        assertEquals("the prototype's strength", 1.0, BalanceSky.STAR_STRENGTH, 0.0)
        val (core, flare) = starResidue()
        assertEquals("no star's disc reaches a word's bounds", 0.0, core, 0.0)
        assertEquals("a flare's tip", 0.005732, flare, 1e-6)
        assertEquals(219, brightRows.size)
        fun worst(ink: DoubleArray, top: Double) = veiledRows(top).minOf { ratio(ink, it.second) }
        val top = BalanceSky.veilTop(AppTheme.AURORA, dark = true)
        for ((name, ink, floor) in inks) assertTrue("$name over the fade: ${worst(ink, top)}", worst(ink, top) >= floor)
        assertEquals(10.104, worst(inks[0].second, top), 0.002)
        assertEquals(4.531, worst(inks[1].second, top), 0.002)
        assertEquals(7.138, worst(inks[2].second, top), 0.002)
        // The negatives: one step lighter fails the faint words; no fade fails all three.
        assertEquals("0.55 fails textDim", 4.471, worst(inks[1].second, top - 0.01), 0.002)
        assertTrue(worst(inks[1].second, top - 0.01) < 4.5)
        assertEquals("no fade: text on the bare curtains", 4.731, worst(inks[0].second, 0.0), 0.002)
        assertEquals("no fade: textDim", 2.122, worst(inks[1].second, 0.0), 0.002)
        // Below the fade's end the bare sky keeps every floor (the fade reaches far enough).
        val end = BalanceSky.VEIL_SHAPE_END / BalanceSky.VEIL_SHAPE_SCREEN
        for ((name, ink, floor) in inks) {
            val below = brightRows.filter { it.first / 874.0 >= end }.minOf { ratio(ink, it.second) }
            assertTrue("$name below the fade: $below", below >= floor)
        }
        // The fade alone could not hold a star (text 7:1 over an unmasked star's core only at 0.70): the mask stays.
        val starPx = skyPixels(BalanceSky.STAR_STRENGTH, nightUnders)
        val bg = rgb(Tok.bg.of(set))
        assertTrue("0.56 over an unmasked star fails text", starPx.minOf { ratio(inks[0].second, q8(over(bg, top, it))) } < 7.0)
    }

    /** Decision 393: the star mask. Inside a zone's core (its bounds + the pad) no star; at the feather's end a star in
     *  full; between, smoothstep of the distance from the core; the strongest zone wins. */
    @Test
    fun the_stars_are_shaded_out_of_the_words_zones() {
        val z = androidx.compose.ui.geometry.Rect(100f, 100f, 200f, 140f)
        val pad = BalanceSky.ZONE_PAD.toFloat()
        val feather = BalanceSky.ZONE_FEATHER.toFloat()
        assertEquals(4, BalanceSky.ZONE_PAD)
        assertEquals(16, BalanceSky.ZONE_FEATHER)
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
        // D-272 (amended on purpose): the run is `starZone` now (decision 393's zone without its scrim).
        val scrim = kt("BalanceSky.kt").substringAfter("fun Modifier.starZone(dark: Boolean): Modifier = composed {").substringBefore("\n}\n")
        assertTrue("if (!BalanceSky.zones(Appearance.theme, dark)) return@composed Modifier" in scrim)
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

    /** D-272 (decision 411; replaces decision 393's scrim test, amended on purpose): ONE soft fade, the artboard's shape:
     *  the derived top, the shape's middle at 55% of the fade, nothing past 560 / 844 of the sky; drawn as the sky's last
     *  layer over the curtains and the stars, its brush built once per height; Balance's words are zones and no scrim
     *  is drawn anywhere. */
    @Test
    fun the_veil_is_one_soft_fade() {
        val stops = BalanceSky.veilStops(0.56)
        assertEquals(3, stops.size)
        assertEquals(0.0 to 0.56, stops[0])
        assertEquals(0.55 * 560 / 844, stops[1].first, 1e-12)
        assertEquals(0.56 * 0.40 / 0.62, stops[1].second, 1e-12)
        assertEquals(560.0 / 844, stops[2].first, 1e-12)
        assertEquals(0.0, stops[2].second, 0.0)
        assertEquals("the top", 0.56, BalanceSky.veilAlpha(0.56, 0.0), 0.0)
        assertEquals("half way to the middle", (0.56 + 0.56 * 0.40 / 0.62) / 2, BalanceSky.veilAlpha(0.56, stops[1].first / 2), 1e-12)
        assertEquals("the middle", 0.56 * 0.40 / 0.62, BalanceSky.veilAlpha(0.56, stops[1].first), 1e-12)
        assertEquals("the end", 0.0, BalanceSky.veilAlpha(0.56, 560.0 / 844), 1e-12)
        assertEquals("below", 0.0, BalanceSky.veilAlpha(0.56, 0.9), 0.0)
        assertTrue("falling all the way", (0..100).map { BalanceSky.veilAlpha(0.56, it / 100.0) }.zipWithNext().all { (a, b) -> b <= a })
        // The artboard's own values come back from its shape at its own top.
        assertEquals(0.40, BalanceSky.veilAlpha(0.62, 0.55 * 560 / 844), 1e-12)
        // Drawn last, over the curtains and the field, Balance's night alone; the brush once per height.
        val motion = kt("ThemeMotion.kt")
        val art = motion.substringAfter("private fun DrawScope.auroraArt(").substringBefore("\n}\n")
        assertTrue(art.trimEnd().endsWith("veil?.let { drawRect(it.brush(size.height)) }"))
        val ground = motion.substringAfter("private fun Modifier.curtainsGround(").substringBefore("\n}\n")
        assertTrue("val veilTop = if (balance) BalanceSky.veilTop(Appearance.theme, dark) else 0.0" in ground)
        assertTrue("val veilColour = Tok.bg(dark)" in ground)
        assertEquals("both draws pass it", 2, ground.split("auroraArt(t, dark, curtainStrength, starStrength, layer, cache, field, veil)").size - 1)
        val veil = kt("BalanceSky.kt").substringAfter("class BalanceVeil(").substringBefore("\n}\n")
        assertTrue("if (heightPx != height) {" in veil)
        assertTrue("Brush.verticalGradient(*stops.toTypedArray(), startY = 0f, endY = heightPx)" in veil)
        // No scrim anywhere: the runs are zones.
        for (f in listOf("OverviewTab.kt", "BalanceSky.kt", "Profile.kt", "SkiptiBar.kt")) {
            assertFalse("$f: no per-run scrim", "skyScrim" in kt(f))
        }
        val o = kt("OverviewTab.kt")
        assertTrue("the greeting's lines", "HomeGreeting(vaultPath, dark, run = Modifier.starZone(dark))" in o)
        assertTrue("Text(Type.kicker(date), style = Type.microLabel(dark).copy(fontSize = TypeScale.dateLine.sp), modifier = run)" in kt("Profile.kt"))
        assertTrue("Text(Greeting.line(now.hour, name), style = GreetingStyle.style(dark), modifier = run)" in kt("Profile.kt"))
        val hero = o.substringAfter("private fun GrowingHero(").substringBefore("\n}\n")
        assertTrue("val zone = Modifier.starZone(dark)" in hero)
        // The kicker, the big amount, each mixed amount with its word, the settled line, the others line, the context line.
        assertTrue("modifier = zone)" in hero)
        assertTrue("first.then(zone))" in hero)
        assertTrue("Column(Modifier.semantics(mergeDescendants = true) {}.then(zone)) {" in hero)
        assertTrue("the settled line", "modifier = first.then(zone))" in hero)
        assertEquals("the others line and the context line", 2, hero.split(".then(zone),").size - 1)
        assertTrue("the link", "SeeAllLink(BalanceHeroCopy.seeAllLine(groupCount), dark, zone, onSeeGroups)" in hero)
        assertEquals("the three section labels", 3, o.split("Modifier.padding(top = 4.dp).starZone(dark), color = Tok.text(dark))").size - 1)
        val empty = o.substringAfter("private fun EmptyHome(").substringBefore("\n}\n")
        assertEquals("the empty state's two runs", 2, empty.split("modifier = Modifier.starZone(dark))").size - 1)
        // iOS draws the same fade last in its sky.
        val iosMotion = java.io.File("../../ios/Skipti/App/ThemeMotion.swift").readText()
        assertTrue("BalanceVeil.draw(&ctx, size, top: BalanceSky.veilTop(theme, dark: dark))" in iosMotion)
    }

    /** D-272 (decision 411; replaces decision 393's title-fold test, amended on purpose: the large title and its scrim are
     *  gone): Balance's headline (the date and the greeting) starts just under the bar row, where iOS's inline bar starts
     *  its padded ScrollView (the founder moved it out of the bar's band: a swipe that started on it there did not scroll
     *  on iOS); the bar's inline title shows once the whole headline has scrolled under the bar (its bottom at or above
     *  the bar's lower edge), never for an empty or unmeasured headline. The twin of iOS's `BalanceHeadline`, read here. */
    @Test
    fun the_headline_replaces_the_large_title() {
        assertFalse("still below the bar", BarDecisions.headlineTitleShown(30, 48))
        assertFalse("one pixel left", BarDecisions.headlineTitleShown(1, 48))
        assertTrue("under the bar's lower edge", BarDecisions.headlineTitleShown(0, 48))
        assertTrue("past it", BarDecisions.headlineTitleShown(-200, 48))
        assertFalse("an empty headline never shows the bar's title", BarDecisions.headlineTitleShown(-10, 0))
        // D-272 (the founder's placement, amended on purpose): under the bar row, iOS's padded ScrollView start: the bar,
        // its 9.5 clearance and the page's 16; no longer at the bar's top (the band, HEADLINE_TOP_PAD 0).
        assertEquals(69.5f, BarDecisions.headlineTop(BarDecisions.TAB_ROOT_ROOMY_PADDING), 0f)
        assertEquals(BarDecisions.scrollTop(16f), BarDecisions.headlineTop(16), 0f)
        assertTrue("below the bar", BarDecisions.headlineTop(BarDecisions.TAB_ROOT_ROOMY_PADDING) > BarDecisions.BAR_HEIGHT)
        val bar = kt("SkiptiBar.kt")
        assertTrue("val topPad = if (headline != null) BarDecisions.headlineTop(iosPadding) else BarDecisions.CONTENT_TOP_PAD.toFloat()" in bar)
        assertTrue("headline != null -> BarDecisions.headlineTitleShown(bottom - barPx - scroll.value, headline())" in bar)
        assertFalse("HEADLINE_TOP_PAD" in bar)
        // The fix wave (review Minor 3): one height lambda for the page's life, so the bar's derived state is not rebuilt.
        assertTrue("val headlinePx = remember { { titleHeight } }" in bar)
        assertTrue("headline = if (headline != null) headlinePx else null)" in bar)
        assertTrue("if (ornament && headline == null) TitleOrnament(" in bar)
        assertTrue("val extraTop = if (headline != null) 0 else" in bar)
        assertFalse("the fold went with the title scrim", "LocalLargeTitleFold" in bar || "largeTitleFold" in bar || "titleBehind" in bar)
        val o = kt("OverviewTab.kt")
        val scaffold = o.substringAfter("    TabRootScaffold(\n        title = \"Balance\",").substringBefore("    ) {")
        assertTrue("ornament = false," in scaffold)
        assertTrue("headline = {" in scaffold)
        assertTrue("if (loaded || needsName) HomeGreeting(" in scaffold)
        // Below the bar row the lines need no room kept for the account glyph (alone on its row).
        assertTrue("Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { heading() }) {" in kt("Profile.kt"))
        // iOS's twin: inline, the principal title faded by the same decision, the content in its padded ScrollView.
        assertTrue("static func titleShown(bottomBelowBar: CGFloat, height: CGFloat) -> Bool { height > 0 && bottomBelowBar <= 0 }" in swift)
        assertTrue("static let barHeight: CGFloat = 44" in swift)
        assertEquals(44, BarDecisions.BAR_HEIGHT)
        assertTrue("return (window?.safeAreaInsets.top ?? 0) + barHeight" in swift)
        assertFalse("the band trick went", "topInset" in swift || "headlineEnd" in swift)
        assertTrue(".navigationTitle(\"Balance\")\n        // D-272" in swift)
        assertTrue(".navigationBarTitleDisplayMode(.inline)" in swift.substringAfter(".navigationTitle(\"Balance\")").take(400))
        assertTrue("ToolbarItem(placement: .principal) {\n                BalanceInlineTitle()\n                    .opacity(titleShown ? 1 : 0)" in swift)
        assertFalse("LargeTitleScrim" in swift)
    }

    /** D-272: a fact's words on its soft surface, every theme: the title in textDim, the group in text, the amount in owing
     *  or owed; the dot (owing, owed) a graphic at 3:1. Norse's surface is its card gradient (both stops); the others their
     *  surface. Aurora's glass over the sky is measured above (the fade only darkens what is under it). */
    @Test
    fun a_facts_words_keep_their_floors_in_every_theme() {
        for (set in ThemeSet.entries) {
            val grounds = if (set == ThemeSet.NORSE) listOf(ThemeArt.color("norseCardTop"), ThemeArt.color("norseCardBottom")).map(::rgb)
            else listOf(rgb(Tok.surface.of(set)))
            for (g in grounds) {
                for ((tok, floor) in listOf(Tok.text to 7.0, Tok.textDim to 4.5, Tok.owing to 4.5, Tok.owed to 4.5)) {
                    val r = ratio(q8(rgb(tok.of(set))), q8(g))
                    assertTrue("$set ${tok.name} on the fact: $r", r >= floor)
                }
                for (dot in listOf(Tok.owing, Tok.owed)) {
                    val r = ratio(q8(rgb(dot.of(set))), q8(g))
                    assertTrue("$set ${dot.name} dot: $r", r >= 3.0)
                }
            }
        }
    }

    /** D-272: each fact a soft surface (no rim, shadow, edge or frame marks: decision 411's "no borders"), a button that
     *  opens its group, the two in two columns appearing as one block (D-250's motion, iOS's `homeShape` key); Settle up
     *  one filled primary pill (decision 411 supersedes 376's chip); the link to the Groups tab; no hero card in any theme. */
    @Test
    fun the_facts_are_soft_surfaces_and_settle_up_a_pill() {
        val o = kt("OverviewTab.kt")
        val fact = o.substringAfter("private fun HeroFact(").substringBefore("\n}\n")
        assertTrue(".glassCard(dark, radius = BalanceHero.FACT_RADIUS, padding = 0, soft = true)" in fact)
        assertTrue("role = Role.Button" in fact)
        assertTrue("Box(Modifier.size(BalanceHero.DOT.dp).background(ink, CircleShape))" in fact)
        assertFalse("no icon tile", "TabIcons" in fact || "panelShape" in fact)
        val hero = o.substringAfter("private fun GrowingHero(").substringBefore("\n}\n")
        assertTrue("MovingRows(if (facts.isEmpty()) emptyList() else listOf(facts), key = { \"facts\" }) { shown, _ ->" in hero)
        assertTrue("for (f in shown) HeroFact(f, dark, Modifier.weight(1f).fillMaxHeight(), onOpen = { onOpenGroup(f.groupId) })" in hero)
        assertTrue("a lone fact keeps its column", "if (shown.size == 1) Spacer(Modifier.weight(1f))" in hero)
        assertTrue("OverviewCopy.SETTLE_UP, dark, compact = true, pill = true," in hero)
        assertFalse("no hero card", "heroArt" in hero)
        assertFalse("no chips", "HeroChip" in o)
        assertTrue("the shape", "shape = if (pill) ThemeArt.pillShape(Appearance.theme) else ThemeArt.controlShape(Appearance.theme)," in kt("GroupScreens.kt"))
        val link = o.substringAfter("private fun SeeAllLink(").substringBefore("\n}\n")
        assertTrue(".heightIn(min = 48.dp)" in link)
        assertTrue("color = Tok.groundAccent(dark)" in link)
        assertTrue("onSeeGroups = { selectedName = HomeTab.GROUPS.name }," in kt("AppRoot.kt"))
        // The soft surface drops every line and glow, in each theme.
        val glass = kt("Aurora.kt").substringAfter("fun Modifier.glassCard(").substringBefore("\n}\n")
        assertTrue("(if (soft) Modifier else Modifier.dropShadow(shape) {" in glass)
        assertTrue(".then(if (soft) Modifier else Modifier.border(1.dp, Color.White.copy(alpha = GlassLook.rim(dark)), shape))" in glass)
        assertTrue(".then(if (soft) Modifier else Modifier.norseEdgeGlow(Tok.accent(dark), ThemeArt.m(\"chamfer\")))" in glass)
        assertTrue(".then(if (soft) Modifier else Modifier.notchEdge(ThemeArt.color(\"norseEdge\"), ThemeArt.m(\"chamfer\")))" in glass)
        // The home read carries core's rows, from the overview it already made.
        assertTrue("ffiOverviewInsights(overview, named)" in o)
    }
}
