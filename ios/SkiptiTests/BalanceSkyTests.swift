import XCTest
import SwiftUI
@testable import Skipti

/// D-268 (decisions 364, 372 to 376, 388): Balance's sky, its growing hero and its scene on iOS, the twin of Android's
/// BalanceSkyTest. Android's test reads this shell's twin tables (OverviewScreen.swift) and compares them value for value;
/// here the decisions, the drawing's conversions and the floors are pinned on iOS's own code. Goldens are worked by hand
/// from the prototype's formulas and sky_floors.py's printout (`.drafts/052/u5/sky_floors_388.out`), never read back from
/// the code under test.
@MainActor
final class BalanceSkyTests: XCTestCase {
    private func appSource(_ file: String) throws -> String {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("Skipti/App/\(file)")
        return try String(contentsOf: url, encoding: .utf8)
    }

    private func count(_ text: String, _ needle: String) -> Int { text.components(separatedBy: needle).count - 1 }

    /// The text of a Swift declaration from `start` to its first closing brace at the start of a line at `indent`.
    private func body(_ text: String, from start: String, indent: String = "    ") throws -> String {
        let at = try XCTUnwrap(text.range(of: start), "missing: \(start)")
        let rest = text[at.lowerBound...]
        let end = rest.range(of: "\n\(indent)}\n")?.upperBound ?? rest.endIndex
        return String(rest[..<end])
    }

    // ---- D-268, D-272: the hero's words and decisions ----

    /// D-272 (decision 411, amended on purpose): the approved artboard's words verbatim, no dash on the public surface.
    func testTheHeroWords() {
        XCTAssertEqual(BalanceHeroCopy.owed, "You're owed")
        XCTAssertEqual(BalanceHeroCopy.owe, "You owe")
        XCTAssertEqual(BalanceHeroCopy.owesYouMost, "Owes you most")
        XCTAssertEqual(BalanceHeroCopy.youOweMost, "You owe most")
        XCTAssertEqual(BalanceHeroCopy.aGroup, "A group")
        XCTAssertEqual(BalanceHeroCopy.acrossLine(3), "across 3 groups")
        XCTAssertEqual(BalanceHeroCopy.acrossLine(1), "across 1 group")
        XCTAssertEqual(BalanceHeroCopy.spentLine("$525.50"), "you spent $525.50 this month")
        XCTAssertEqual(BalanceHeroCopy.seeAllLine(3), "See all 3 groups")
        XCTAssertEqual(BalanceHeroCopy.seeAllLine(1), "See your group", "one group is not \"all\"")
        for w in [BalanceHeroCopy.owed, BalanceHeroCopy.owe, BalanceHeroCopy.owesYouMost, BalanceHeroCopy.youOweMost,
                  BalanceHeroCopy.across, BalanceHeroCopy.spentBefore, BalanceHeroCopy.spentAfter, BalanceHeroCopy.seeAll,
                  BalanceHeroCopy.seeOne, BalanceHeroCopy.aGroup, BalanceHeroCopy.openGroup, BalanceHeroCopy.openGroups,
                  BalanceHeroCopy.settleHint] {
            XCTAssertFalse(w.contains("\u{2014}") || w.contains("\u{2013}"), w)
        }
        // The artboard's distances (Android's twin test pins the same sums).
        XCTAssertEqual(14 + BalanceHero.heroAbove, 44, "the top row to the kicker")
        XCTAssertEqual(BalanceHero.heroBelow + 14 + 4, 34, "the actions to Your ledgers")
    }

    private func total(_ code: String, _ minor: Int64) -> CurrencyAmountOut { CurrencyAmountOut(currencyCode: code, amountMinor: minor) }

    /// D-268, D-272: the four states, the one short kicker, the big amounts, the others' line and the context line, as
    /// Android's `the_hero_states`.
    func testTheHeroStates() {
        XCTAssertEqual(BalanceHero.state([]), .settled)
        XCTAssertEqual(BalanceHero.state([total("USD", 38850), total("EUR", 100)]), .owed)
        XCTAssertEqual(BalanceHero.state([total("USD", -6420)]), .owe)
        // The prototype's mixed state: $388.50 owed to you, EUR 310.40 owed by you.
        let mixed = [total("USD", 38850), total("EUR", -31040)]
        XCTAssertEqual(BalanceHero.state(mixed), .mixed)
        XCTAssertEqual(BalanceHero.kicker(.owed), "You're owed")
        XCTAssertEqual(BalanceHero.kicker(.owe), "You owe")
        XCTAssertNil(BalanceHero.kicker(.mixed), "mixed has no kicker (each amount carries its word)")
        XCTAssertNil(BalanceHero.kicker(.settled), "settled has no kicker")
        XCTAssertEqual(BalanceHero.amounts(mixed), mixed)
        XCTAssertEqual(BalanceHero.others(mixed), [])
        // Three totals in core's order: the first of each sign is shown, in core's order; the rest on the quiet line.
        let three = [total("EUR", -50000), total("USD", 30000), total("GBP", -100)]
        XCTAssertEqual(BalanceHero.amounts(three), [three[0], three[1]])
        XCTAssertEqual(BalanceHero.others(three), [three[2]])
        let two = [total("USD", 38850), total("EUR", 100)]
        XCTAssertEqual(BalanceHero.amounts(two), [two[0]])
        XCTAssertEqual(BalanceHero.others(two), [two[1]])
        XCTAssertTrue(BalanceHero.settles(.mixed))
        XCTAssertFalse(BalanceHero.settles(.settled), "nothing to settle")
        XCTAssertEqual(BalanceHero.context(groups: 3, spent: "$525.50"), ["across 3 groups", "you spent $525.50 this month"])
        XCTAssertEqual(BalanceHero.context(groups: 2, spent: nil), ["across 2 groups"], "spending off Home or nothing this month")
        let spent = CurrencySpendingOut(currencyCode: "USD", totalMinor: 52550, categories: [])
        XCTAssertTrue(BalanceHero.spentShows(spent, spendingOnHome: true))
        XCTAssertFalse(BalanceHero.spentShows(spent, spendingOnHome: false), "off Home")
        XCTAssertFalse(BalanceHero.spentShows(CurrencySpendingOut(currencyCode: "USD", totalMinor: 0, categories: []), spendingOnHome: true))
        XCTAssertFalse(BalanceHero.spentShows(nil, spendingOnHome: true), "not read")
        // The fix wave (review Important 1, the look at AX5): iOS only, past Android's largest text (200%, about AX large)
        // the facts stack in one column and Settle up sits above its link.
        XCTAssertFalse(BalanceHero.stacks(.large))
        XCTAssertFalse(BalanceHero.stacks(.accessibilityLarge), "about 194%: Android's 200% keeps the columns")
        XCTAssertTrue(BalanceHero.stacks(.accessibilityExtraLarge))
        XCTAssertTrue(BalanceHero.stacks(.accessibilityExtraExtraExtraLarge))
    }

    private func named(_ id: String, _ name: String) -> NamedGroupWire {
        let me = "a" + id.dropFirst()
        return NamedGroupWire(group: GroupWire(id: id, name: name, settlementCurrency: "USD", members: [me]), selfId: me,
                              members: [MemberWire(id: me, name: "Me")])
    }

    /// D-272 (amended on purpose: decision 372's rows are the facts now): the facts through the real core (decisions 372,
    /// 380), and their negatives.
    func testTheFactsAreCores() {
        let brooklyn = String(repeating: "b", count: 32)
        let lisbon = String(repeating: "c", count: 32)
        let overview = OverviewOut(
            totals: [total("USD", 41200), total("EUR", -31040)],
            groups: [GroupNetOut(groupId: brooklyn, nets: [total("USD", 41200)], overflowed: false),
                     GroupNetOut(groupId: lisbon, nets: [total("EUR", -31040)], overflowed: false)],
            people: [])
        let insights = ffiOverviewInsights(overview: overview, named: [named(brooklyn, "Brooklyn apartment"), named(lisbon, "Lisbon trip")])
        let state = BalanceHero.state(overview.totals)
        let facts = BalanceHero.facts(state, insights: insights)
        XCTAssertEqual(facts, [
            BalanceHero.Fact(kind: .owedMost, title: "Owes you most", value: "Brooklyn apartment", minor: 41200, currency: "USD", groupId: brooklyn),
            BalanceHero.Fact(kind: .oweMost, title: "You owe most", value: "Lisbon trip", minor: -31040, currency: "EUR", groupId: lisbon),
        ])
        XCTAssertEqual(BalanceHero.shownMinor(facts[1]), 31040, "the size, never a sign the shell adds")
        XCTAssertEqual(BalanceHero.facts(.settled, insights: insights), [], "settled: none")
        XCTAssertEqual(BalanceHero.facts(state, insights: OverviewInsightsOut(owedMost: nil, oweMost: insights.oweMost)).map(\.kind.key), ["owe"])
        XCTAssertEqual(BalanceHero.facts(state, insights: nil), [])
        let unnamed = OverviewInsightsOut(owedMost: GroupInsightOut(groupId: brooklyn, groupName: nil, currencyCode: "USD", netMinor: 100), oweMost: nil)
        let fact = BalanceHero.facts(.owed, insights: unnamed)
        XCTAssertEqual(fact.map(\.value), ["A group"])
        XCTAssertFalse(fact[0].value.contains(brooklyn))
    }

    // ---- D-268: the sky ----

    /// Balance's own sky in Aurora alone (decision 375), at its root; the scrim on Aurora's night alone (decision 388).
    func testBalanceDrawsItsOwnSkyInAuroraAlone() throws {
        XCTAssertTrue(BalanceSky.shows(.aurora))
        XCTAssertFalse(BalanceSky.shows(.norse))
        XCTAssertFalse(BalanceSky.shows(.vardr))
        // D-272 (amended on purpose: decision 393's scrim gave way to the soft fade): the fade on Aurora's night alone; the
        // words are zones exactly where the field draws.
        XCTAssertEqual(BalanceSky.veilTop(.aurora, dark: true), 0.56)
        XCTAssertEqual(BalanceSky.veilTop(.aurora, dark: false), 0)
        XCTAssertEqual(BalanceSky.veilTop(.norse, dark: true), 0)
        XCTAssertEqual(BalanceSky.veilTop(.vardr, dark: true), 0)
        XCTAssertTrue(BalanceSky.zones(.aurora, dark: true))
        XCTAssertFalse(BalanceSky.zones(.aurora, dark: false))
        XCTAssertFalse(BalanceSky.zones(.norse, dark: true))
        XCTAssertEqual(BalanceSky.starStrength, 1.0, "iOS's material always blurs: the prototype's strength")
        // Decision 393 (I1): Balance's night curtains at their own strength, every other page and every dawn the page's.
        XCTAssertEqual(PageSky.balance.curtainKey(dark: true), "auroraBalanceCurtains")
        XCTAssertEqual(PageSky.page.curtainKey(dark: true), "auroraDarkPageCurtains")
        XCTAssertEqual(PageSky.balance.curtainKey(dark: false), "auroraLightPageCurtains")
        XCTAssertEqual(PageSky.page.curtainKey(dark: false), "auroraLightPageCurtains")
        // Balance's root draws it (the list and the empty state), nothing else does: a pushed page draws its own ground.
        // Decision 393 (amended on purpose): with its words' zones (WordZonesKey) read from the content.
        let overview = try appSource("OverviewScreen.swift")
        XCTAssertEqual(count(overview, ".backgroundPreferenceValue(WordZonesKey.self) { zones in PageArt(sky: .balance, zones: zones) }"), 2)
        XCTAssertEqual(count(overview, ".auroraBackground(sky: .balance)"), 0)
        let all = try FileManager.default.contentsOfDirectory(atPath: URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .deletingLastPathComponent().appendingPathComponent("Skipti/App").path)
        for f in all where f.hasSuffix(".swift") && f != "OverviewScreen.swift" && f != "DesignTokens.swift" {
            XCTAssertFalse(try appSource(f).contains("sky: .balance"), "\(f) draws Balance's sky")
        }
        // The sky keeps the page's curtains and trades the eight still stars for the field.
        let page = try body(try appSource("ThemeMotion.swift"), from: "struct PageArt: View {", indent: "")
        XCTAssertTrue(page.contains("starStrength: dark && !balance ? Strength.of(\"auroraDarkPageStars\") : 0)"))
        XCTAssertTrue(page.contains("curtainStrength: Strength.of(sky.curtainKey(dark: dark)),"))
        XCTAssertTrue(page.contains("BalanceStars.draw(&ctx, size, t, still: still, strength: BalanceSky.starStrength, zones: local)"))
        // D-272: the fade, last, over the curtains and the field.
        XCTAssertTrue(page.contains("BalanceVeil.draw(&ctx, size, top: BalanceSky.veilTop(theme, dark: dark))"))
        XCTAssertTrue(page.contains("let local = balance && dark ? zones.map { $0.offsetBy(dx: -origin.x, dy: -origin.y) } : []"))
        XCTAssertTrue(page.contains("ArtCanvas(still: Curtains.still) { ctx, size, t, still in"))
    }

    /// The field's twinkle, its still (every star at its base) and its flares, by hand (Android's twin test's numbers).
    func testTheStarsTwinkleAndStillAtTheirBase() throws {
        let s = BalanceScene.stars[0] // (0.000055, 0.920765, r 0.826008, phase 1.32226, frequency 1.152308, base 0.6729)
        let fade = 1 - (0.920765 - 0.55) * 1.4
        XCTAssertEqual(BalanceSky.starAlpha(s, 123.4, still: true), 0.6729 * fade, accuracy: 1e-9)
        XCTAssertEqual(BalanceSky.starAlpha(s, 123.4, still: true, strength: 0.47), 0.6729 * fade * 0.47, accuracy: 1e-9)
        let t = 2.5
        let tw = 0.6729 * (0.55 + 0.45 * sin(t * 1.152308 * 2 + 1.32226))
        XCTAssertEqual(BalanceSky.starAlpha(s, t, still: false), tw * fade, accuracy: 1e-9)
        XCTAssertEqual(BalanceSky.starAlpha(s, 0, still: true), BalanceSky.starAlpha(s, 99, still: true))
        XCTAssertNotEqual(BalanceSky.starAlpha(s, 0, still: false), BalanceSky.starAlpha(s, 1, still: false))
        let gone = BalanceScene.Star(x: 0.5, y: 1.4, radius: 1, phase: 0, frequency: 1, base: 1)
        XCTAssertEqual(BalanceSky.starAlpha(gone, 0, still: true), 0, "never a negative alpha")
        let big = BalanceScene.Star(x: 0.5, y: 0.2, radius: 1.6, phase: 0, frequency: 1, base: 0.95)
        XCTAssertEqual(BalanceSky.flareAlpha(big, 0, still: true), (0.95 - 0.75) * 1.4, accuracy: 1e-9)
        XCTAssertEqual(BalanceSky.flareAlpha(big, 0, still: true, strength: 0.47), (0.95 - 0.75) * 1.4 * 0.47, accuracy: 1e-9)
        XCTAssertEqual(BalanceSky.flareAlpha(BalanceScene.Star(x: 0.5, y: 0.2, radius: 1.4, phase: 0, frequency: 1, base: 0.95), 0, still: true), 0)
        XCTAssertEqual(BalanceSky.flareAlpha(BalanceScene.Star(x: 0.5, y: 0.2, radius: 1.6, phase: 0, frequency: 1, base: 0.7), 0, still: true), 0)
        // The field passes the still flag the art's clock decides (ArtCanvas hands `!tick` to its draw).
        let stars = try body(try appSource("BalanceSky.swift"), from: "enum BalanceStars {", indent: "")
        // Decision 393: each star and its flare times the mask's shade at its centre.
        XCTAssertTrue(stars.contains("let a = BalanceSky.starAlpha(s, t, still: still, strength: strength) * shade"))
        XCTAssertTrue(stars.contains("let f = BalanceSky.flareAlpha(s, t, still: still, strength: strength) * shade"))
        XCTAssertTrue(stars.contains("let shade = zones.isEmpty ? 1 : BalanceSky.starShade(CGPoint(x: x, y: y), zones: zones)"))
        XCTAssertTrue(try appSource("ThemeMotion.swift").contains("still: still), !tick)"), "the canvas tells its draw the still")
    }

    /// The field draws its stars where the sky says, in its colour, and the still frame is the base (rendered).
    func testTheFieldDrawsItsStillFrame() throws {
        let size = CGSize(width: 392, height: 800)
        let still = try render(size) { ctx, size in BalanceStars.draw(&ctx, size, 5, still: true, strength: 1) }
        // Star 1 of the table: read its place and expected alpha, then the pixel at its centre.
        var brightest = (index: 0, alpha: 0.0)
        for (i, s) in BalanceScene.stars.enumerated() where s.radius > 1.2 {
            let a = BalanceSky.starAlpha(s, 0, still: true)
            if a > brightest.alpha { brightest = (i, a) }
        }
        let s = BalanceScene.stars[brightest.index]
        let px = still.pixel(Int(size.width * s.x), Int(size.height * s.y))
        XCTAssertGreaterThan(px.a, 0.5 * min(1, brightest.alpha), "the star is drawn at its place")
        XCTAssertEqual(px.g, 251 / 255, accuracy: 0.05, "in the star colour")
        let empty = try render(size) { ctx, size in BalanceStars.draw(&ctx, size, 5, still: true, strength: 0) }
        XCTAssertEqual(empty.pixel(Int(size.width * s.x), Int(size.height * s.y)).a, 0, "strength 0 draws nothing")
    }

    // ---- D-268: the scene's placement and conversions ----

    /// xMidYMax slice, the box that grows with a wider screen, the blur's sigma in points and its margin.
    func testTheSceneFitsAsThePrototypeAndBlursByItsSigma() throws {
        XCTAssertEqual(BalanceSky.fit(width: 392, height: 330), BalanceSky.Fit(scale: 1, x: 0, y: 0))
        // iPhone 17 (402 pt): the box grows to 338.4 and the viewBox's top shows.
        XCTAssertEqual(BalanceSky.sceneHeight(width: 402), 330 * 402 / 392, accuracy: 1e-9)
        let f = BalanceSky.fit(width: 402, height: BalanceSky.sceneHeight(width: 402))
        XCTAssertEqual(f.scale, 402 / 392, accuracy: 1e-9)
        XCTAssertEqual(f.x, 0, accuracy: 1e-9)
        XCTAssertEqual(f.y, 0, accuracy: 1e-9, "a wider screen's box shows the viewBox's top")
        // A narrower one (375 pt) keeps 330 and crops the sides, centred.
        XCTAssertEqual(BalanceSky.sceneHeight(width: 375), 330)
        let n = BalanceSky.fit(width: 375, height: 330)
        XCTAssertEqual(n.scale, 1, accuracy: 1e-9)
        XCTAssertEqual(n.x, (375 - 392) / 2, accuracy: 1e-9)
        // A box cut short at the top crops the top, never the bottom (xMidYMax).
        let short = BalanceSky.fit(width: 402, height: 300)
        XCTAssertLessThan(short.y, 0)
        XCTAssertEqual(short.y + 330 * short.scale, 300, accuracy: 1e-9)
        // The blur: the table's sigma in points, over SwiftUI's measured gain (its radius draws a sigma 0.94 of it,
        // measured below); the margin three of the largest sigmas (the aurora's 11).
        XCTAssertEqual(BalanceSky.blurRadius(11, scale: 402 / 392), 11 * 402 / 392 / 0.94, accuracy: 1e-9)
        XCTAssertEqual(BalanceSky.blurMargin(scale: 1), 33)
        XCTAssertEqual(BalanceSky.blurMargin(scale: 402 / 392), ceil(33 * 402 / 392))
    }

    /// The measurement behind `blurRadius` (Task 2's concern, decision 389's conversion): a hard edge blurred by
    /// `.blur(radius: r)` in a Canvas layer reaches Phi(1) = 0.8413 of its height one standard deviation past the edge.
    /// Measured on iOS 27 (the simulator): sigma = 0.943 r at r 10, 0.946 at 16, 0.931 at 24, 0.942 at 6 (1.47 at 1.5 and
    /// 2.95 at 3, where a pixel's width blurs the reading), so SwiftUI's radius is a Gaussian sigma drawn about 6% narrow,
    /// and every art blur asks for sigma / 0.94 (`ArtBlur.gain`, decision 393). Android's relation (sigma = 0.57735 r + 0.5)
    /// would read 6.27 at r 10: it is not SwiftUI's. A layer's blur also reads what is drawn past the canvas edge (the edge
    /// column of a canvas filled past its edges reads 1.0 through ImageRenderer); the scene's canvas still reaches its
    /// margin, since the screen's renderer is not proven to do the same.
    func testSwiftUIsBlurRadiusIsAGaussianSigma() throws {
        for r: CGFloat in [6, 10, 16, 24] {
            let img = try render(CGSize(width: 240, height: 40)) { ctx, _ in
                var l = ctx
                l.addFilter(.blur(radius: r))
                l.drawLayer { inner in inner.fill(Path(CGRect(x: 120, y: -200, width: 400, height: 440)), with: .color(.white)) }
            }
            let row = (0..<240).map { img.pixel($0, 20).a }
            // The first pixel centre at or past 0.8413, interpolated: its distance from the edge (x = 120) is sigma.
            let i = try XCTUnwrap(row.indices.first { $0 >= 120 && row[$0] >= 0.8413 })
            let x0 = Double(i - 1) + 0.5, x1 = Double(i) + 0.5
            let sigma = x0 + (0.8413 - row[i - 1]) / (row[i] - row[i - 1]) * (x1 - x0) - 120
            XCTAssertEqual(sigma / Double(r), Double(ArtBlur.gain), accuracy: 0.02, "radius \(r): sigma \(sigma)")
            XCTAssertGreaterThan(sigma, 0.57735 * Double(r) + 0.5 + 1, "not Android's radius (r \(r))")
        }
        // A canvas filled past its left edge, blurred: its first column reads about half (nothing outside is read).
        let edge = try render(CGSize(width: 120, height: 40)) { ctx, _ in
            var l = ctx
            l.addFilter(.blur(radius: 10))
            l.drawLayer { inner in inner.fill(Path(CGRect(x: -200, y: -200, width: 600, height: 440)), with: .color(.white)) }
        }
        XCTAssertGreaterThan(edge.pixel(0, 20).a, 0.9, "the layer's blur reads what is drawn past the canvas edge (ImageRenderer)")
        XCTAssertEqual(BalanceSky.blurRadius(11, scale: 1), 11 / ArtBlur.gain, accuracy: 1e-9)
        XCTAssertEqual(BalanceSky.blurRadius(11, scale: 2), ArtBlur.radius(sigma: 22), accuracy: 1e-9, "through the one conversion")
    }

    /// Decision 393 (M2): the scene's per-frame work is built once: every anim evaluated once a frame into one buffer, the
    /// same numbers as the one evaluator for every anim over the scene's cycle; the shadings and tints cached per mode;
    /// the draw makes no Gradient, shading map or value array. Android's twin test.
    func testTheSceneBuildsNothingPerFrame() throws {
        let frame = BalanceSceneFrame()
        for step in -10...400 {
            let t = Double(step) * 0.0731
            frame.evaluate(t)
            for (i, anim) in BalanceScene.anims.enumerated() {
                let want = BalanceScene.value(anim, at: t)
                for k in want.indices { XCTAssertEqual(frame.value(i, k), want[k], "anim \(i) at \(t)") }
            }
        }
        XCTAssertEqual(BalanceSceneDraw.shadings[true]?.count, BalanceScene.layers.count)
        XCTAssertEqual(BalanceSceneDraw.tints[false]?.map(\.count), BalanceScene.layers.map(\.passes.count))
        let src = try appSource("BalanceSky.swift")
        let draw = try body(src, from: "    private static func shape(", indent: "    ") + (try body(src, from: "    private static func shapes(", indent: "    "))
        for alloc in ["Gradient(", "shading(", "BalanceScene.value(", ".map {"] {
            XCTAssertFalse(draw.contains(alloc), "no \(alloc) per frame")
        }
        XCTAssertTrue(src.contains("        frame.evaluate(t)"), "evaluated once a frame")
    }

    /// A short page still ends on the scene: the content fills the viewport and the scene sits at its foot, running
    /// edge to edge and under the tab bar to the scroller's end (Android's `EndAnchored` and `fillRemainingHeight`).
    func testAShortPageStillEndsOnTheScene() throws {
        let o = try appSource("OverviewScreen.swift")
        XCTAssertTrue(o.contains("let scene = BalanceSky.shows(AppearanceState.shared.theme) && loaded"))
        XCTAssertTrue(o.contains("Spacer(minLength: 14)\n                        BalanceSceneView(width: viewport.size.width)"))
        XCTAssertTrue(o.contains(".padding(.horizontal, -BalanceSky.side)"))
        XCTAssertTrue(o.contains(".padding(.bottom, -(16 + ShellBar.reserved))"))
        // D-272 (amended on purpose, then back with the founder's placement: the content starts under the bar again).
        XCTAssertTrue(o.contains(".frame(minHeight: scene ? viewport.size.height - 2 * 16 : nil, alignment: .top)\n                    .padding(16)"))
        // The scene sizes its box by the shared rule and clips to it (SVG's viewport), its canvas reaching the margin.
        let view = try body(try appSource("BalanceSky.swift"), from: "struct BalanceSceneView: View {", indent: "")
        XCTAssertTrue(view.contains("let height = BalanceSky.sceneHeight(width: width)"))
        XCTAssertTrue(view.contains(".frame(width: width + 2 * margin, height: height + 2 * margin)\n        .frame(width: width, height: height)\n        .clipped()"))
    }

    /// The scene and the field are art: drawn through ArtCanvas at the table's still, with no clock, no settings read and
    /// no animation of their own (ArtCanvas alone reads Reduce Motion, Less motion and power saving).
    func testTheSceneAndTheFieldAreArtOnTheSharedClock() throws {
        let b = try appSource("BalanceSky.swift")
        XCTAssertTrue(b.contains("ArtCanvas(still: BalanceScene.still) { ctx, size, t in"))
        XCTAssertEqual(BalanceScene.still, 1.2)
        for banned in ["PowerState", "lowPower", "motionReduced", "accessibilityReduceMotion", "isReduceMotionEnabled", "withAnimation",
                       "TimelineView", "Date()", "CACurrentMediaTime", ".animation(", "repeatForever", "Timer"] {
            XCTAssertFalse(b.contains(banned), "BalanceSky.swift uses \(banned)")
        }
    }

    /// The scene renders its tables: at the still, night, the bottom is the hill's solid ground, the top the aurora's
    /// fade (transparent at y 0), and dawn draws too.
    func testTheSceneRendersItsTables() throws {
        let size = CGSize(width: 392, height: 330)
        for night in [true, false] {
            let img = try render(size) { ctx, size in
                BalanceSceneDraw.draw(&ctx, size, BalanceScene.still, night: night, margin: 0)
            }
            XCTAssertEqual(img.pixel(196, 325).a, 1, accuracy: 0.01, "the hill at the foot (night \(night))")
            XCTAssertLessThan(img.pixel(196, 1).a, 0.2, "the aurora fades in from the top (night \(night))")
        }
        // Every path parses (BalanceSceneTests proves the parser; here the cache the drawing uses is complete).
        XCTAssertEqual(BalanceSceneDraw.paths.map(\.count), BalanceScene.layers.map(\.shapes.count))
        XCTAssertFalse(BalanceSceneDraw.paths.joined().contains { $0.isEmpty })
        // Strokes miter at SVG's 4, never SwiftUI's default 10.
        XCTAssertTrue(try appSource("BalanceSky.swift").contains("lineJoin: .miter, miterLimit: 4"))
    }

    // ---- D-268, decision 388: the floors over the new sky (sky_floors.py, ported) ----

    private typealias RGB = (r: Double, g: Double, b: Double)

    private func hexRGB(_ h: String) -> RGB {
        let c = UIColor(hex: h)
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        c.getRed(&r, green: &g, blue: &b, alpha: &a)
        return (Double(r), Double(g), Double(b))
    }

    private func token(_ name: String, _ set: ThemeSet) -> RGB { hexRGB(Tokens.hex(Tokens.palette[name]!, set)) }
    private func q8(_ c: RGB) -> RGB { ((c.r * 255).rounded() / 255, (c.g * 255).rounded() / 255, (c.b * 255).rounded() / 255) }
    private func lum8(_ c: RGB) -> Double {
        func ch(_ x: Double) -> Double {
            let v = (x * 255).rounded() / 255
            return v <= 0.03928 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * ch(c.r) + 0.7152 * ch(c.g) + 0.0722 * ch(c.b)
    }
    private func ratio(_ a: RGB, _ b: RGB) -> Double { (max(lum8(a), lum8(b)) + 0.05) / (min(lum8(a), lum8(b)) + 0.05) }
    private func over(_ fg: RGB, _ a: Double, _ g: RGB) -> RGB { (g.r + (fg.r - g.r) * a, g.g + (fg.g - g.g) * a, g.b + (fg.b - g.b) * a) }

    private func night(_ y: Double) -> RGB {
        let stops: [(Double, RGB)] = [(0, hexRGB("#03070D")), (0.55, hexRGB("#071321")), (1, hexRGB("#0A1B26"))]
        for k in 0..<(stops.count - 1) where y >= stops[k].0 && y <= stops[k + 1].0 {
            return over(stops[k + 1].1, (y - stops[k].0) / (stops[k + 1].0 - stops[k].0), stops[k].1)
        }
        return stops.last!.1
    }

    /// Colour and alpha at f down a curtain, premultiplied (sky_floors.py's `stop`).
    private func stop(_ stops: [Curtains.Stop], _ f: Double) -> (RGB, Double) {
        for k in 0..<(stops.count - 1) {
            let s0 = stops[k], s1 = stops[k + 1]
            guard f >= s0.at && f <= s1.at else { continue }
            let u = (f - s0.at) / (s1.at - s0.at)
            let a = s0.alpha + (s1.alpha - s0.alpha) * u
            if a <= 0 { return ((0, 0, 0), 0) }
            func pm(_ x0: Double, _ x1: Double) -> Double { (x0 / 255 * s0.alpha + (x1 / 255 * s1.alpha - x0 / 255 * s0.alpha) * u) / a }
            return ((pm(s0.r, s1.r), pm(s0.g, s1.g), pm(s0.b, s1.b)), a)
        }
        return ((0, 0, 0), 0)
    }

    /// The dark page's stacked curtains at (x, y) at second ti, 8-bit (sky_floors.py's curtain_at, the 402 x 874 walk),
    /// at Balance's night strength (decision 393: `auroraBalanceCurtains`).
    private func curtainAt(_ x: Double, _ y: Double, _ ti: Int) -> RGB {
        let w = 402.0, h = 874.0
        let k = Strength.of("auroraBalanceCurtains")
        var col = night(y)
        for i in Curtains.specs.indices {
            let p = Curtains.pose(i, Double(ti))
            let cw = p.width * w, ch = p.height * h
            let cx = p.x * w + cw / 2, cy = p.y * h + ch / 2
            let skew = tan(p.skewDegrees * .pi / 180)
            let ly = (y * h - cy) / p.sy
            let lx = (x * w - cx - skew * p.sx * ly) / p.sx
            if abs(lx) > cw / 2 || abs(ly) > ch / 2 { continue }
            let (colour, alpha) = stop(Curtains.specs[i].stops, (ly + ch / 2) / ch)
            if alpha > 0 { col = over(colour, alpha * Curtains.streakMean * Curtains.specs[i].nightOpacity * k, col) }
        }
        return q8(col)
    }

    private lazy var nightUnders: [RGB] = BalanceScene.stars.map { s in
        (0..<442).map { curtainAt(s.x, s.y, $0) }.max { lum8($0) < lum8($1) }!
    }

    /// Each star's brightest pixels at `strength`: its core at its peak (base) x fade over the brightest stacked-curtain
    /// pixel at its place, and a flaring star's centre with both bars over that.
    private func skyPixels(_ strength: Double) -> [RGB] {
        let c = BalanceScene.starColour
        let star: RGB = (Double(c.r) / 255, Double(c.g) / 255, Double(c.b) / 255)
        var out: [RGB] = []
        for (s, g) in zip(BalanceScene.stars, nightUnders) {
            let core = s.base * BalanceScene.fade(s)
            let flare = BalanceScene.flare(s, twinkle: s.base)
            var px = over(star, min(1, core * strength), g)
            out.append(q8(px))
            if flare > 0 {
                for _ in 0..<2 { px = over(star, min(1, flare * strength), px) }
                out.append(q8(px))
            }
        }
        return out
    }

    /// Every stacked-curtain pixel of the walk at Balance's strength (442 s, the 21 x 27 grid: sky_floors.py's
    /// sky_pixels), distinct, brightest last.
    private lazy var walkPixels: [RGB] = {
        var seen: [String: RGB] = [:]
        for ti in 0..<442 {
            for yi in 0..<27 {
                for xi in 0..<21 {
                    let px = curtainAt(Double(xi) * 0.05, 0.07 + Double(yi) * 0.02, ti)
                    seen["\(Int((px.r * 255).rounded())),\(Int((px.g * 255).rounded())),\(Int((px.b * 255).rounded()))"] = px
                }
            }
        }
        return seen.values.sorted { lum8($0) < lum8($1) }
    }()

    /// Decision 393: the most a star can still add inside a word's bounds through the mask (core, flare) at strength 1:
    /// it reaches the bounds only if its reach (its radius, or a flaring star's bar half 3 r, plus half a pixel) passes
    /// the zone's pad, and then at most the shade at the reach's end (sky_floors.py --393: 0, 0.005732).
    private func starResidue() -> (Double, Double) {
        let pad = Double(BalanceSky.zonePad), feather = Double(BalanceSky.zoneFeather)
        var core = 0.0, flare = 0.0
        for s in BalanceScene.stars {
            if s.radius + 0.5 > pad { core = max(core, s.base * BalanceScene.fade(s) * BalanceSky.smoothstep((s.radius + 0.5 - pad) / feather)) }
            if s.radius > 1.5 && s.base > 0.75 && 3 * s.radius + 0.5 > pad {
                flare = max(flare, (s.base - 0.75) * 1.4 * BalanceScene.fade(s) * BalanceSky.smoothstep((3 * s.radius + 0.5 - pad) / feather))
            }
        }
        return (core, flare)
    }

    /// The sky inside a word's zone: the 40 brightest walk pixels, bare and with the most a star can still add there.
    private lazy var zoneSky: [RGB] = {
        let c = BalanceScene.starColour
        let star: RGB = (Double(c.r) / 255, Double(c.g) / 255, Double(c.b) / 255)
        let (core, flare) = starResidue()
        let top = Array(walkPixels.suffix(40))
        return top.map { px in
            var c = over(star, min(1, core), px)
            for _ in 0..<2 { c = over(star, min(1, flare), c) }
            return q8(c)
        } + top
    }()

    /// D-272 (sky_floors.py --272): every ROW of Balance's night sky, 4 pt apart over the 874 pt sky: its brightest
    /// stacked-curtain pixel over x (10 pt apart) and the walk's 442 s at Balance's strength, then the most a star can
    /// still put inside a word's bounds through the mask (Android's `brightRows`).
    private lazy var brightRows: [(Double, RGB)] = {
        let c = BalanceScene.starColour
        let star: RGB = (Double(c.r) / 255, Double(c.g) / 255, Double(c.b) / 255)
        let (core, flare) = starResidue()
        var rows: [(Double, RGB)] = []
        var y = 0.0
        while y <= 874 {
            var best: RGB = (0, 0, 0), bestL = -1.0
            for xi in 0...40 {
                let x = min(402, Double(xi) * 10)
                for ti in 0..<442 {
                    let px = curtainAt(x / 402, y / 874, ti)
                    let l = lum8(px)
                    if l > bestL { best = px; bestL = l }
                }
            }
            var px = over(star, min(1, core), best)
            for _ in 0..<2 { px = over(star, min(1, flare), px) }
            rows.append((y, q8(px)))
            y += 4
        }
        return rows
    }()

    /// D-272 (decision 411; replaces decision 393's per-run scrim, amended on purpose): at Balance's strength 0.71 the
    /// curtains alone fail the words (text 4.731, textDim 2.122 at 84 pt, bare); the stars are shaded out of each word's
    /// zone; ONE soft fade from the top of the sky at `veilTop` 0.56 keeps every row: text 10.104, textDim 4.531,
    /// groundAccent 7.138 (at 92 pt); 0.55 fails textDim (4.471). Below the fade the bare sky holds. The same numbers as
    /// Android's twin.
    func testEveryWordOnBalancesSkyKeepsItsFloor() {
        let set = ThemeSet.auroraDark
        let text = q8(token("text", set)), dim = q8(token("textDim", set)), accent = q8(token("groundAccent", set))
        let bg = token("bg", set)
        XCTAssertEqual(BalanceSky.starStrength, 1.0, "the prototype's strength")
        let (core, flare) = starResidue()
        XCTAssertEqual(core, 0, "no star's disc reaches a word's bounds")
        XCTAssertEqual(flare, 0.005732, accuracy: 1e-6, "a flare's tip")
        let rows = brightRows
        XCTAssertEqual(rows.count, 219)
        func veiled(_ top: Double) -> [(Double, RGB)] { rows.map { ($0.0, q8(over(bg, BalanceSky.veilAlpha(top, at: $0.0 / 874), $0.1))) } }
        func worst(_ ink: RGB, _ top: Double) -> Double { veiled(top).map { ratio(ink, $0.1) }.min()! }
        let top = BalanceSky.veilTop(.aurora, dark: true)
        XCTAssertGreaterThanOrEqual(worst(text, top), 7)
        XCTAssertGreaterThanOrEqual(worst(dim, top), 4.5)
        XCTAssertGreaterThanOrEqual(worst(accent, top), 4.5)
        XCTAssertEqual(worst(text, top), 10.104, accuracy: 0.002)
        XCTAssertEqual(worst(dim, top), 4.531, accuracy: 0.002)
        XCTAssertEqual(worst(accent, top), 7.138, accuracy: 0.002)
        XCTAssertEqual(worst(dim, top - 0.01), 4.471, accuracy: 0.002, "0.55 fails textDim")
        XCTAssertLessThan(worst(dim, top - 0.01), 4.5)
        XCTAssertEqual(worst(text, 0), 4.731, accuracy: 0.002, "no fade: text on the bare curtains")
        XCTAssertEqual(worst(dim, 0), 2.122, accuracy: 0.002, "no fade: textDim")
        let end = BalanceSky.veilShapeEnd / BalanceSky.veilShapeScreen
        for (name, ink) in [("text", text), ("textDim", dim), ("groundAccent", accent)] {
            let below = rows.filter { $0.0 / 874 >= end }.map { ratio(ink, $0.1) }.min()!
            XCTAssertGreaterThanOrEqual(below, name == "text" ? 7 : 4.5, "\(name) below the fade")
        }
        // The fade alone could not hold a star: the mask stays.
        XCTAssertLessThan(skyPixels(BalanceSky.starStrength).map { ratio(text, q8(over(bg, top, $0))) }.min()!, 7,
                          "0.56 over an unmasked star fails text")
    }

    /// Decision 393: the star mask. Inside a zone's core (its bounds + the pad) no star; at the feather's end a star in
    /// full; between, smoothstep of the distance from the core; the strongest zone wins. Android's twin test's numbers.
    func testTheStarsAreShadedOutOfTheWordsZones() throws {
        let z = CGRect(x: 100, y: 100, width: 100, height: 40)
        XCTAssertEqual(BalanceSky.zonePad, 4)
        XCTAssertEqual(BalanceSky.zoneFeather, 16)
        func shade(_ x: CGFloat, _ y: CGFloat, _ zones: [CGRect]? = nil) -> Double { BalanceSky.starShade(CGPoint(x: x, y: y), zones: zones ?? [z]) }
        XCTAssertEqual(shade(150, 120), 0, "inside")
        XCTAssertEqual(shade(204, 120), 0, "on the core's edge")
        XCTAssertEqual(shade(212, 120), 0.5, accuracy: 1e-9, "half the feather out")
        XCTAssertEqual(shade(208, 120), 0.15625, accuracy: 1e-6, "a quarter out")
        XCTAssertEqual(shade(220, 120), 1, "the feather's end")
        XCTAssertEqual(shade(300, 300), 1, "beyond")
        XCTAssertEqual(shade(210, 152), BalanceSky.smoothstep(10.0 / 16), accuracy: 1e-6, "the corner, Euclidean")
        XCTAssertEqual(shade(150, 120, []), 1, "no zone: the star in full")
        XCTAssertEqual(shade(150, 120, [CGRect(x: 0, y: 0, width: 10, height: 10), z]), 0, "the strongest zone wins")
        // The plumbing: a run reports its global frame; the page's sky reads the zones and moves them into its own frame.
        // D-272 (amended on purpose): the run is `StarZone` now (decision 393's zone without its scrim).
        let scrim = try body(try appSource("BalanceSky.swift"), from: "struct StarZone: ViewModifier {", indent: "")
        XCTAssertTrue(scrim.contains("let zoned = on && BalanceSky.zones(AppearanceState.shared.theme, dark: scheme == .dark)"))
        XCTAssertTrue(scrim.contains("Color.clear.preference(key: WordZonesKey.self, value: [g.frame(in: .global)])"))
        var zones: [CGRect] = [CGRect(x: 1, y: 2, width: 3, height: 4)]
        WordZonesKey.reduce(value: &zones) { [CGRect(x: 5, y: 6, width: 7, height: 8)] }
        XCTAssertEqual(zones.count, 2, "every run's zone, gathered")
        // The field drawn with a zone over a star leaves that star out (rendered).
        let size = CGSize(width: 392, height: 800)
        var brightest = (index: 0, alpha: 0.0)
        for (i, s) in BalanceScene.stars.enumerated() where s.radius > 1.2 {
            let a = BalanceSky.starAlpha(s, 0, still: true)
            if a > brightest.alpha { brightest = (i, a) }
        }
        let s = BalanceScene.stars[brightest.index]
        let at = CGPoint(x: size.width * s.x, y: size.height * s.y)
        let masked = try render(size) { ctx, size in
            BalanceStars.draw(&ctx, size, 5, still: true, strength: 1, zones: [CGRect(x: at.x - 10, y: at.y - 5, width: 20, height: 10)])
        }
        XCTAssertEqual(masked.pixel(Int(at.x), Int(at.y)).a, 0, "no star inside a word's zone")
        // Half the feather out of a zone the star draws at about half its alpha (sabotage I09's first run: a field that
        // skipped stars inside a core but drew the rest unshaded survived the check above).
        let bare = try render(size) { ctx, size in BalanceStars.draw(&ctx, size, 5, still: true, strength: 1) }
        let half = try render(size) { ctx, size in
            BalanceStars.draw(&ctx, size, 5, still: true, strength: 1, zones: [CGRect(x: at.x - 40, y: at.y - 5, width: 28, height: 10)])
        }
        let full = bare.pixel(Int(at.x), Int(at.y)).a, shaded = half.pixel(Int(at.x), Int(at.y)).a
        XCTAssertGreaterThan(full, 0.2, "the star is there unmasked")
        XCTAssertTrue(shaded > 0.25 * full && shaded < 0.75 * full, "half a feather out: about half (\(shaded) of \(full))")
    }

    /// D-272 (decision 411; replaces decision 393's scrim and title-fold tests, amended on purpose): ONE soft fade of the
    /// artboard's shape, drawn (rendered: the top at its alpha, the middle, nothing past its end); Balance's words are
    /// zones and no scrim is drawn anywhere; the large title and its scrim are gone.
    func testTheVeilIsOneSoftFade() throws {
        let stops = BalanceSky.veilStops(0.56)
        XCTAssertEqual(stops.count, 3)
        XCTAssertEqual(stops[0].0, 0); XCTAssertEqual(stops[0].1, 0.56)
        XCTAssertEqual(stops[1].0, 0.55 * 560 / 844, accuracy: 1e-12)
        XCTAssertEqual(stops[1].1, 0.56 * 0.40 / 0.62, accuracy: 1e-12)
        XCTAssertEqual(stops[2].0, 560.0 / 844, accuracy: 1e-12)
        XCTAssertEqual(stops[2].1, 0)
        XCTAssertEqual(BalanceSky.veilAlpha(0.56, at: 0), 0.56)
        XCTAssertEqual(BalanceSky.veilAlpha(0.56, at: stops[1].0 / 2), (0.56 + 0.56 * 0.40 / 0.62) / 2, accuracy: 1e-12)
        XCTAssertEqual(BalanceSky.veilAlpha(0.56, at: 0.9), 0)
        XCTAssertEqual(BalanceSky.veilAlpha(0.62, at: 0.55 * 560 / 844), 0.40, accuracy: 1e-12, "the artboard's own value")
        // Drawn: Tokens.bg's alpha down the canvas follows the stops (8-bit, a pixel's slack).
        let size = CGSize(width: 40, height: 844)
        let px = try render(size) { ctx, size in BalanceVeil.draw(&ctx, size, top: 0.56) }
        XCTAssertEqual(px.pixel(20, 0).a, 0.56, accuracy: 0.01, "the top")
        XCTAssertEqual(px.pixel(20, Int(0.55 * 560)).a, 0.56 * 0.40 / 0.62, accuracy: 0.01, "the middle")
        XCTAssertEqual(px.pixel(20, 600).a, 0, "past the end")
        let none = try render(size) { ctx, size in BalanceVeil.draw(&ctx, size, top: 0) }
        XCTAssertEqual(none.pixel(20, 0).a, 0, "dawn draws nothing")
        // The runs are zones; no scrim anywhere.
        for f in ["OverviewScreen.swift", "BalanceSky.swift", "Profile.swift"] {
            XCTAssertFalse(try appSource(f).contains("skyScrim"), "\(f): no per-run scrim")
        }
        let o = try appSource("OverviewScreen.swift")
        XCTAssertFalse(o.contains("LargeTitleScrim"), "the title's scrim went with the title")
        XCTAssertEqual(count(try appSource("Profile.swift"), ".starZone(on: skyRuns)"), 2, "the date and the greeting")
        XCTAssertTrue(o.contains("HomeGreeting(store: store, skyRuns: true)"))
        let hero = try body(o, from: "    private func growingHero(_ o: OverviewOut) -> some View {", indent: "    ")
        // The kicker, the amount, each mixed amount, the settled line, the others line, the context line, the link.
        XCTAssertEqual(count(hero, ".starZone()"), 7)
        XCTAssertTrue(o.contains("Text(verbatim: text).sectionLabel().foregroundStyle(Tokens.text).starZone().padding(.top, 4)"), "the labels")
        XCTAssertTrue(o.contains("Text(verbatim: title).font(TypeRole.name(TypeScale.emptyTitle)).foregroundStyle(Tokens.text).starZone()"))
        XCTAssertTrue(o.contains("Text(verbatim: detail).font(TypeRole.body()).foregroundStyle(Tokens.textDim).starZone()"))
    }

    /// D-272 (decision 411): no large title on Balance: the headline (the date and greeting) starts at the bar's top, and
    /// the bar's inline title shows once it has scrolled under the bar (its bottom at or above the bar's top edge), never
    /// for an empty headline. Android's `BarDecisions.headlineTitleShown` pins the same values and reads these lines.
    func testTheHeadlineReplacesTheLargeTitle() throws {
        // D-272 (the founder's placement, amended on purpose): the headline sits under the bar row, so its fold is against
        // the bar's lower edge (it was the bar's top while the headline lived in the band).
        XCTAssertFalse(BalanceHeadline.titleShown(bottomBelowBar: 30, height: 48), "still below the bar")
        XCTAssertFalse(BalanceHeadline.titleShown(bottomBelowBar: 1, height: 48))
        XCTAssertTrue(BalanceHeadline.titleShown(bottomBelowBar: 0, height: 48), "under the bar's lower edge")
        XCTAssertTrue(BalanceHeadline.titleShown(bottomBelowBar: -200, height: 48))
        XCTAssertFalse(BalanceHeadline.titleShown(bottomBelowBar: -10, height: 0), "an empty headline")
        XCTAssertEqual(BalanceHeadline.barHeight, 44)
        XCTAssertEqual(BalanceHeadline.title, "Balance")
        let o = try appSource("OverviewScreen.swift")
        XCTAssertTrue(o.contains(".navigationBarTitleDisplayMode(.inline)\n        .toolbar {\n            ToolbarItem(placement: .principal) {"))
        XCTAssertTrue(o.contains(".opacity(titleShown ? 1 : 0)"))
        let head = try body(o, from: "    private var headline: some View {")
        XCTAssertFalse(head.contains(".padding(.trailing"), "no room kept for the glyph: it is alone on the bar row")
        XCTAssertTrue(head.contains("Color.clear.onChange(of: g.frame(in: .global).maxY, initial: true) { _, bottom in"), "the bottom")
        XCTAssertTrue(head.contains("let shown = BalanceHeadline.titleShown(bottomBelowBar: bottom - BalanceHeadline.barBottom,"))
        XCTAssertEqual(count(o, "\n                        headline\n"), 1, "the list's first child")
        XCTAssertEqual(count(o, "\n            headline\n"), 1, "the empty state's first child")
        // The band trick went: the content starts in the padded ScrollView under the bar, as every inline page's does.
        XCTAssertFalse(o.contains("topInset"))
        XCTAssertFalse(o.contains("headlineEnd"))
        XCTAssertTrue(o.contains("                    .padding(16)\n                    .shellScrollTop() // D-205"))
        XCTAssertFalse(o.contains("TitleOrnament("), "no ornament without a title")
        // The inline title is UIKit's own, in TitleStyle's inline font.
        let title = try body(o, from: "private struct BalanceInlineTitle: View {", indent: "")
        XCTAssertTrue(title.contains("TitleStyle.font(large: false, theme: theme, category: AppearanceState.shared.contentSizeCategory)"))
        // The fix wave (review Minor 2): what UIKit's own inline title gave.
        XCTAssertTrue(title.contains(".accessibilityAddTraits(.isHeader)"))
        XCTAssertTrue(title.contains(".accessibilityShowsLargeContentViewer()"))
    }

    /// D-272: a fact's words on its soft surface in every theme, and its dot (a graphic) at 3:1.
    func testAFactsWordsKeepTheirFloorsInEveryTheme() {
        for set in ThemeSet.allCases {
            let grounds = set == .norse ? [hexRGB("#1A1710"), hexRGB("#0F1015")] : [token("surface", set)]
            for g in grounds {
                for (name, floor) in [("text", 7.0), ("textDim", 4.5), ("owing", 4.5), ("owed", 4.5)] {
                    let r = ratio(q8(token(name, set)), q8(g))
                    XCTAssertGreaterThanOrEqual(r, floor, "\(set) \(name) on the fact")
                }
                for dot in ["owing", "owed"] {
                    XCTAssertGreaterThanOrEqual(ratio(q8(token(dot, set)), q8(g)), 3, "\(set) \(dot) dot")
                }
            }
        }
        XCTAssertEqual(ThemeArt.hex["norseCardTop"], "#1A1710")
        XCTAssertEqual(ThemeArt.hex["norseCardBottom"], "#0F1015")
    }

    /// D-272: each fact a soft surface (no rim, shadow, edge or frame marks), a button that opens its group, two columns;
    /// Settle up one filled primary pill (decision 411 supersedes 376's chip); the link to the Groups tab; no hero card.
    func testTheFactsAreSoftSurfacesAndSettleUpAPill() throws {
        let o = try appSource("OverviewScreen.swift")
        let fact = try body(o, from: "    private func heroFact(_ fact: BalanceHero.Fact) -> some View {")
        XCTAssertTrue(fact.contains(".glassCard(radius: BalanceHero.factRadius, padding: 0, soft: true)"))
        XCTAssertTrue(fact.contains("openedGroup = OpenedGroup(id: fact.groupId)"))
        XCTAssertTrue(fact.contains("Circle().fill(ink).frame(width: BalanceHero.dot, height: BalanceHero.dot)"))
        XCTAssertFalse(fact.contains("LucideIcon") || fact.contains("panelShape"), "no icon tile")
        // The fix wave (review Important 2): the rows' three drawings went with them (NOTICE too).
        for gone in ["arrow-up", "arrow-down", "calendar"] { XCTAssertNil(LucideGlyph(rawValue: gone), gone) }
        let hero = try body(o, from: "    private func growingHero(_ o: OverviewOut) -> some View {")
        XCTAssertTrue(hero.contains("ForEach(facts, id: \\.kind.key) { heroFact($0) }"))
        XCTAssertTrue(hero.contains("let stacked = BalanceHero.stacks(AppearanceState.shared.contentSizeCategory)"))
        XCTAssertTrue(hero.contains("let factRow = stacked ? AnyLayout(VStackLayout(alignment: .leading, spacing: BalanceHero.factGap))"))
        XCTAssertTrue(hero.contains("let actionRow = stacked ? AnyLayout(VStackLayout(alignment: .leading, spacing: 0))"))
        XCTAssertTrue(hero.contains("factRow {") && hero.contains("actionRow {"))
        XCTAssertTrue(hero.contains("if facts.count == 1 && !stacked { Color.clear.frame(maxWidth: .infinity, maxHeight: 0) }"), "a lone fact keeps its column")
        XCTAssertTrue(hero.contains(".buttonStyle(PrimaryButtonStyle(compact: true, pill: true))"))
        XCTAssertTrue(hero.contains(".accessibilityHint(Text(verbatim: BalanceHeroCopy.settleHint))"))
        XCTAssertTrue(hero.contains("Button(action: onSeeGroups) {"))
        XCTAssertTrue(hero.contains(".foregroundStyle(Tokens.groundAccent)"))
        XCTAssertTrue(hero.contains(".frame(minHeight: 48)"))
        XCTAssertFalse(hero.contains("HeroGround"), "no hero card in any theme")
        XCTAssertFalse(o.contains("HeroChip"), "no chips")
        XCTAssertTrue(o.contains("(heroFacts.isEmpty ? [] : [\"facts\"])"), "the facts move as one block")
        XCTAssertTrue(try appSource("DesignTokens.swift").contains(".clipShape(pill ? ThemeArt.pillShape(AppearanceState.shared.theme) : ThemeArt.controlShape(AppearanceState.shared.theme))"))
        XCTAssertTrue(try appSource("HomeShell.swift").contains("onSeeGroups: { selectedRaw = HomeTab.groups.rawValue }"))
        // The soft surface drops every line and glow, in each theme.
        let tokens = try appSource("DesignTokens.swift")
        XCTAssertTrue(tokens.contains("                if soft {\n                    // D-272: the ground alone, no line or glow around it (`soft`).\n                    SoftCardGround(theme: theme, radius: r, tint: tint)"))
        let ground = try body(tokens, from: "struct SoftCardGround: View {", indent: "")
        for banned in ["strokeBorder", ".stroke(", ".shadow(", "NorseEdgeGlow", "NotchEdges", "FrameMarks"] {
            XCTAssertFalse(ground.contains(banned), "the soft ground draws no \(banned)")
        }
        XCTAssertTrue(ground.contains("shape.fill(.ultraThinMaterial)"), "Aurora's glass, still blurred")
        XCTAssertTrue(o.contains("order: order, insights: ffiOverviewInsights(overview: home.overview, named: home.named)))"))
    }

    // ---- rendering helpers ----

    private struct Pixels {
        let data: [UInt8]
        let width: Int
        /// Straight RGBA, 0...1, at pixel (x, y).
        func pixel(_ x: Int, _ y: Int) -> (r: Double, g: Double, b: Double, a: Double) {
            let i = (y * width + x) * 4
            let a = Double(data[i + 3]) / 255
            guard a > 0 else { return (0, 0, 0, 0) }
            return (Double(data[i]) / 255 / a, Double(data[i + 1]) / 255 / a, Double(data[i + 2]) / 255 / a, a)
        }
    }

    /// A Canvas drawn once at 1 pixel a point on a clear ground, read back as premultiplied RGBA8.
    private func render(_ size: CGSize, _ draw: @escaping (inout GraphicsContext, CGSize) -> Void) throws -> Pixels {
        let renderer = ImageRenderer(content: Canvas { ctx, s in draw(&ctx, s) }.frame(width: size.width, height: size.height))
        renderer.scale = 1
        let cg = try XCTUnwrap(renderer.cgImage)
        let w = cg.width, h = cg.height
        var data = [UInt8](repeating: 0, count: w * h * 4)
        let ctx = try XCTUnwrap(CGContext(data: &data, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4,
                                          space: CGColorSpace(name: CGColorSpace.sRGB)!,
                                          bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        ctx.draw(cg, in: CGRect(x: 0, y: 0, width: w, height: h))
        return Pixels(data: data, width: w)
    }
}
