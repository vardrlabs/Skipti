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

    // ---- D-268: the hero's words and decisions ----

    /// The prototype's words (decision 364) verbatim, no dash on the public surface.
    func testTheHeroWords() {
        XCTAssertEqual(BalanceHeroCopy.owed, "You're owed, across all your groups")
        XCTAssertEqual(BalanceHeroCopy.owe, "You owe, across all your groups")
        XCTAssertEqual(BalanceHeroCopy.mixed, OverviewCopy.across)
        XCTAssertEqual(BalanceHeroCopy.owesYouMost, "Owes you the most")
        XCTAssertEqual(BalanceHeroCopy.youOweMost, "You owe the most")
        XCTAssertEqual(BalanceHeroCopy.spent, "Spent this month")
        XCTAssertEqual(BalanceHeroCopy.aGroup, "A group")
        for w in [BalanceHeroCopy.owed, BalanceHeroCopy.owe, BalanceHeroCopy.mixed, BalanceHeroCopy.owedWord, BalanceHeroCopy.oweWord,
                  BalanceHeroCopy.owesYouMost, BalanceHeroCopy.youOweMost, BalanceHeroCopy.spent, BalanceHeroCopy.aGroup,
                  BalanceHeroCopy.openGroup, BalanceHeroCopy.openSpending, BalanceHeroCopy.settleHint] {
            XCTAssertFalse(w.contains("\u{2014}") || w.contains("\u{2013}"), w)
        }
        XCTAssertEqual(BalanceHero.chipTarget, 48, "decision 389: the twin target")
    }

    private func total(_ code: String, _ minor: Int64) -> CurrencyAmountOut { CurrencyAmountOut(currencyCode: code, amountMinor: minor) }

    /// D-268: the four states, the kicker, the big amounts and the chips, as Android's `the_hero_states`.
    func testTheHeroStates() {
        XCTAssertEqual(BalanceHero.state([]), .settled)
        XCTAssertEqual(BalanceHero.state([total("USD", 38850), total("EUR", 100)]), .owed)
        XCTAssertEqual(BalanceHero.state([total("USD", -6420)]), .owe)
        // The prototype's mixed state: $388.50 owed to you, EUR 310.40 owed by you.
        let mixed = [total("USD", 38850), total("EUR", -31040)]
        XCTAssertEqual(BalanceHero.state(mixed), .mixed)
        XCTAssertEqual(BalanceHero.kicker(.owed), BalanceHeroCopy.owed)
        XCTAssertEqual(BalanceHero.kicker(.owe), BalanceHeroCopy.owe)
        XCTAssertEqual(BalanceHero.kicker(.mixed), BalanceHeroCopy.mixed)
        XCTAssertNil(BalanceHero.kicker(.settled), "settled has no kicker")
        XCTAssertEqual(BalanceHero.amounts(mixed), mixed)
        XCTAssertEqual(BalanceHero.others(mixed), [])
        // Three totals in core's order: the first of each sign is shown, in core's order; the rest a chip.
        let three = [total("EUR", -50000), total("USD", 30000), total("GBP", -100)]
        XCTAssertEqual(BalanceHero.amounts(three), [three[0], three[1]])
        XCTAssertEqual(BalanceHero.others(three), [three[2]])
        let two = [total("USD", 38850), total("EUR", 100)]
        XCTAssertEqual(BalanceHero.amounts(two), [two[0]])
        XCTAssertEqual(BalanceHero.others(two), [two[1]])
        XCTAssertTrue(BalanceHero.settles(.mixed))
        XCTAssertFalse(BalanceHero.settles(.settled), "nothing to settle")
        // iOS only: the chips take back the stack gap an absent rows column would have had on Android.
        XCTAssertEqual(BalanceHero.chipsTop(state: .owed, rowsEmpty: true), 12)
        XCTAssertEqual(BalanceHero.chipsTop(state: .owed, rowsEmpty: false), 8)
        XCTAssertEqual(BalanceHero.chipsTop(state: .settled, rowsEmpty: true), 8)
        // iOS only: past Android's largest text (200%) a row puts its amount under its words.
        XCTAssertFalse(BalanceHero.stacksAmount(.large))
        XCTAssertFalse(BalanceHero.stacksAmount(.accessibilityLarge), "about 194%: Android's 200% keeps the line")
        XCTAssertTrue(BalanceHero.stacksAmount(.accessibilityExtraLarge))
        XCTAssertTrue(BalanceHero.stacksAmount(.accessibilityExtraExtraExtraLarge))
    }

    private func named(_ id: String, _ name: String) -> NamedGroupWire {
        let me = "a" + id.dropFirst()
        return NamedGroupWire(group: GroupWire(id: id, name: name, settlementCurrency: "USD", members: [me]), selfId: me,
                              members: [MemberWire(id: me, name: "Me")])
    }

    /// D-268: the rows through the real core (decisions 372, 380) and the Spending card's read (373), and their negatives.
    func testTheRowsAreCoresAndTheCards() {
        let brooklyn = String(repeating: "b", count: 32)
        let lisbon = String(repeating: "c", count: 32)
        let overview = OverviewOut(
            totals: [total("USD", 41200), total("EUR", -31040)],
            groups: [GroupNetOut(groupId: brooklyn, nets: [total("USD", 41200)], overflowed: false),
                     GroupNetOut(groupId: lisbon, nets: [total("EUR", -31040)], overflowed: false)],
            people: [])
        let insights = ffiOverviewInsights(overview: overview, named: [named(brooklyn, "Brooklyn apartment"), named(lisbon, "Lisbon trip")])
        let spent = CurrencySpendingOut(currencyCode: "USD", totalMinor: 124075, categories: [])
        let state = BalanceHero.state(overview.totals)
        let rows = BalanceHero.rows(state, insights: insights, spent: spent, viewLabel: SpendingCopy.all, spendingOnHome: true)
        XCTAssertEqual(rows.map(\.kind.key), ["owed", "owe", "spent"])
        XCTAssertEqual(rows, [
            BalanceHero.Row(kind: .owedMost, title: "Owes you the most", value: "Brooklyn apartment", minor: 41200, currency: "USD", groupId: brooklyn),
            BalanceHero.Row(kind: .oweMost, title: "You owe the most", value: "Lisbon trip", minor: -31040, currency: "EUR", groupId: lisbon),
            BalanceHero.Row(kind: .spent, title: "Spent this month", value: "All my spending", minor: 124075, currency: "USD", groupId: nil),
        ])
        XCTAssertEqual(BalanceHero.shownMinor(rows[1]), 31040, "the size, never a sign the shell adds")
        // Negatives: settled shows no row; no spending this month, the card off Home or no read: no spent row.
        XCTAssertEqual(BalanceHero.rows(.settled, insights: insights, spent: spent, viewLabel: SpendingCopy.all, spendingOnHome: true), [])
        XCTAssertEqual(BalanceHero.rows(state, insights: insights, spent: CurrencySpendingOut(currencyCode: "USD", totalMinor: 0, categories: []),
                                        viewLabel: SpendingCopy.all, spendingOnHome: true).map(\.kind.key), ["owed", "owe"])
        XCTAssertEqual(BalanceHero.rows(state, insights: insights, spent: spent, viewLabel: SpendingCopy.all, spendingOnHome: false).map(\.kind.key),
                       ["owed", "owe"])
        XCTAssertEqual(BalanceHero.rows(state, insights: insights, spent: nil, viewLabel: SpendingCopy.all, spendingOnHome: true).map(\.kind.key),
                       ["owed", "owe"])
        XCTAssertEqual(BalanceHero.rows(state, insights: nil, spent: spent, viewLabel: SpendingCopy.justMe, spendingOnHome: true).map(\.value),
                       ["Just me"])
        // A group core could not name: never its id.
        let unnamed = OverviewInsightsOut(owedMost: GroupInsightOut(groupId: brooklyn, groupName: nil, currencyCode: "USD", netMinor: 100), oweMost: nil)
        let row = BalanceHero.rows(.owed, insights: unnamed, spent: nil, viewLabel: SpendingCopy.all, spendingOnHome: true)
        XCTAssertEqual(row.map(\.value), ["A group"])
        XCTAssertFalse(row[0].value.contains(brooklyn))
    }

    // ---- D-268: the sky ----

    /// Balance's own sky in Aurora alone (decision 375), at its root; the scrim on Aurora's night alone (decision 388).
    func testBalanceDrawsItsOwnSkyInAuroraAlone() throws {
        XCTAssertTrue(BalanceSky.shows(.aurora))
        XCTAssertFalse(BalanceSky.shows(.norse))
        XCTAssertFalse(BalanceSky.shows(.vardr))
        XCTAssertEqual(BalanceSky.scrimAlpha(.aurora, dark: true), 0.80)
        XCTAssertEqual(BalanceSky.scrimAlpha(.aurora, dark: false), 0)
        XCTAssertEqual(BalanceSky.scrimAlpha(.norse, dark: true), 0)
        XCTAssertEqual(BalanceSky.scrimAlpha(.vardr, dark: true), 0)
        XCTAssertEqual(BalanceSky.starStrength, 1.0, "iOS's material always blurs: the prototype's strength")
        // Balance's root draws it (the list and the empty state), nothing else does: a pushed page draws its own ground.
        let overview = try appSource("OverviewScreen.swift")
        XCTAssertEqual(count(overview, ".auroraBackground(sky: .balance)"), 2)
        let all = try FileManager.default.contentsOfDirectory(atPath: URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .deletingLastPathComponent().appendingPathComponent("Skipti/App").path)
        for f in all where f.hasSuffix(".swift") && f != "OverviewScreen.swift" && f != "DesignTokens.swift" {
            XCTAssertFalse(try appSource(f).contains("sky: .balance"), "\(f) draws Balance's sky")
        }
        // The sky keeps the page's curtains and trades the eight still stars for the field.
        let page = try body(try appSource("ThemeMotion.swift"), from: "struct PageArt: View {", indent: "")
        XCTAssertTrue(page.contains("starStrength: dark && !balance ? Strength.of(\"auroraDarkPageStars\") : 0)"))
        XCTAssertTrue(page.contains("curtainStrength: Strength.of(dark ? \"auroraDarkPageCurtains\" : \"auroraLightPageCurtains\"),"))
        XCTAssertTrue(page.contains("if balance && dark { BalanceStars.draw(&ctx, size, t, still: still, strength: BalanceSky.starStrength) }"))
        XCTAssertTrue(page.contains("ArtCanvas(still: Curtains.still) { ctx, size, t, still in"))
    }

    /// The field's twinkle, its still (every star at its base) and its flares, by hand (Android's twin test's numbers).
    func testTheStarsTwinkleAndStillAtTheirBase() throws {
        let s = BalanceScene.stars[0] // (0.000055, 0.920765, r 0.826008, phase 1.32226, frequency 1.152308, base 0.6729)
        let fade = 1 - (0.920765 - 0.55) * 1.4
        XCTAssertEqual(BalanceSky.starAlpha(s, 123.4, still: true), 0.6729 * fade, accuracy: 1e-9)
        XCTAssertEqual(BalanceSky.starAlpha(s, 123.4, still: true, strength: 0.54), 0.6729 * fade * 0.54, accuracy: 1e-9)
        let t = 2.5
        let tw = 0.6729 * (0.55 + 0.45 * sin(t * 1.152308 * 2 + 1.32226))
        XCTAssertEqual(BalanceSky.starAlpha(s, t, still: false), tw * fade, accuracy: 1e-9)
        XCTAssertEqual(BalanceSky.starAlpha(s, 0, still: true), BalanceSky.starAlpha(s, 99, still: true))
        XCTAssertNotEqual(BalanceSky.starAlpha(s, 0, still: false), BalanceSky.starAlpha(s, 1, still: false))
        let gone = BalanceScene.Star(x: 0.5, y: 1.4, radius: 1, phase: 0, frequency: 1, base: 1)
        XCTAssertEqual(BalanceSky.starAlpha(gone, 0, still: true), 0, "never a negative alpha")
        let big = BalanceScene.Star(x: 0.5, y: 0.2, radius: 1.6, phase: 0, frequency: 1, base: 0.95)
        XCTAssertEqual(BalanceSky.flareAlpha(big, 0, still: true), (0.95 - 0.75) * 1.4, accuracy: 1e-9)
        XCTAssertEqual(BalanceSky.flareAlpha(big, 0, still: true, strength: 0.54), (0.95 - 0.75) * 1.4 * 0.54, accuracy: 1e-9)
        XCTAssertEqual(BalanceSky.flareAlpha(BalanceScene.Star(x: 0.5, y: 0.2, radius: 1.4, phase: 0, frequency: 1, base: 0.95), 0, still: true), 0)
        XCTAssertEqual(BalanceSky.flareAlpha(BalanceScene.Star(x: 0.5, y: 0.2, radius: 1.6, phase: 0, frequency: 1, base: 0.7), 0, still: true), 0)
        // The field passes the still flag the art's clock decides (ArtCanvas hands `!tick` to its draw).
        let stars = try body(try appSource("BalanceSky.swift"), from: "enum BalanceStars {", indent: "")
        XCTAssertTrue(stars.contains("let a = BalanceSky.starAlpha(s, t, still: still, strength: strength)"))
        XCTAssertTrue(stars.contains("let f = BalanceSky.flareAlpha(s, t, still: still, strength: strength)"))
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
    /// and the scene asks for sigma / 0.94 (`BalanceSky.swiftUIBlurGain`). Android's relation (sigma = 0.57735 r + 0.5)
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
            XCTAssertEqual(sigma / Double(r), Double(BalanceSky.swiftUIBlurGain), accuracy: 0.02, "radius \(r): sigma \(sigma)")
            XCTAssertGreaterThan(sigma, 0.57735 * Double(r) + 0.5 + 1, "not Android's radius (r \(r))")
        }
        // A canvas filled past its left edge, blurred: its first column reads about half (nothing outside is read).
        let edge = try render(CGSize(width: 120, height: 40)) { ctx, _ in
            var l = ctx
            l.addFilter(.blur(radius: 10))
            l.drawLayer { inner in inner.fill(Path(CGRect(x: -200, y: -200, width: 600, height: 440)), with: .color(.white)) }
        }
        XCTAssertGreaterThan(edge.pixel(0, 20).a, 0.9, "the layer's blur reads what is drawn past the canvas edge (ImageRenderer)")
        XCTAssertEqual(BalanceSky.blurRadius(11, scale: 1), 11 / BalanceSky.swiftUIBlurGain, accuracy: 1e-9)
    }

    /// A short page still ends on the scene: the content fills the viewport and the scene sits at its foot, running
    /// edge to edge and under the tab bar to the scroller's end (Android's `EndAnchored` and `fillRemainingHeight`).
    func testAShortPageStillEndsOnTheScene() throws {
        let o = try appSource("OverviewScreen.swift")
        XCTAssertTrue(o.contains("let scene = BalanceSky.shows(AppearanceState.shared.theme) && loaded"))
        XCTAssertTrue(o.contains("Spacer(minLength: 14)\n                        BalanceSceneView(width: viewport.size.width)"))
        XCTAssertTrue(o.contains(".padding(.horizontal, -BalanceSky.side)"))
        XCTAssertTrue(o.contains(".padding(.bottom, -(16 + ShellBar.reserved))"))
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

    /// The dark page's stacked curtains at (x, y) at second ti, 8-bit (sky_floors.py's curtain_at, the 402 x 874 walk).
    private func curtainAt(_ x: Double, _ y: Double, _ ti: Int) -> RGB {
        let w = 402.0, h = 874.0
        let k = Strength.of("auroraDarkPageCurtains")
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

    /// Decision 388 (sky_floors_388.out): every word left on Balance's night sky sits on the scrim, Tokens.bg at 0.80
    /// over the brightest sky pixel under it: text 10.278, textDim 4.610; 0.79 fails textDim (4.471); text alone needs
    /// 0.70; no scrim fails; the chips' words on their film on the scrim 7.324. The same numbers as Android's twin.
    func testEveryWordOnBalancesSkyKeepsItsFloor() {
        let set = ThemeSet.auroraDark
        let text = q8(token("text", set)), dim = q8(token("textDim", set)), bg = token("bg", set)
        let sky = skyPixels(BalanceSky.starStrength)
        func scrim(_ a: Double) -> [RGB] { sky.map { q8(over(bg, a, $0)) } }
        func worst(_ ink: RGB, _ a: Double) -> Double { scrim(a).map { ratio(ink, $0) }.min()! }
        let a = BalanceSky.scrimAlpha(.aurora, dark: true)
        XCTAssertGreaterThanOrEqual(worst(text, a), 7)
        XCTAssertGreaterThanOrEqual(worst(dim, a), 4.5)
        XCTAssertEqual(worst(text, a), 10.278, accuracy: 0.002)
        XCTAssertEqual(worst(dim, a), 4.610, accuracy: 0.002)
        XCTAssertLessThan(worst(dim, a - 0.01), 4.5, "0.79 fails textDim")
        XCTAssertEqual(worst(dim, a - 0.01), 4.471, accuracy: 0.002)
        XCTAssertTrue(worst(text, 0.70) >= 7 && worst(text, 0.69) < 7, "text alone holds at 0.70")
        XCTAssertLessThan(worst(text, 0), 7, "no scrim: text fails over the stars")
        let chip = scrim(a).map { ratio(text, q8(over(token("text", set), BalanceHero.chipFilm(dark: true), $0))) }.min()!
        XCTAssertEqual(chip, 7.324, accuracy: 0.002, "chip words on their film on the scrim")
    }

    /// Decision 388: the rings make exactly the scrim's alpha at the core, rising by smoothstep; the scrim sits under the
    /// title, the greeting and hero block, the section labels and the empty state, and draws nothing at 0.
    func testTheScrimIsSoftAndExactlyItsAlpha() throws {
        let rings = BalanceSky.scrimRings(0.80)
        XCTAssertEqual(rings.count, 12)
        var cum = 0.0
        var reached: [Double] = []
        for a in rings { cum = 1 - (1 - cum) * (1 - a); reached.append(cum) }
        XCTAssertEqual(cum, 0.80, accuracy: 1e-12, "the core")
        for (k, c) in reached.enumerated() {
            let u = Double(k + 1) / 12
            XCTAssertEqual(c, 0.80 * u * u * (3 - 2 * u), accuracy: 1e-12, "ring \(k)")
        }
        XCTAssertTrue(zip(reached, reached.dropFirst()).allSatisfy { $0 < $1 }, "rising outward to inward")
        XCTAssertEqual(rings[0], 0.015741, accuracy: 1e-6, "sky_floors_388.out's outermost ring")
        XCTAssertEqual(BalanceSky.scrimRings(0.80, rings: 0), [])
        let scrim = try body(try appSource("BalanceSky.swift"), from: "struct SkyScrim: ViewModifier {", indent: "")
        XCTAssertTrue(scrim.contains("if alpha > 0 {"), "nothing at 0")
        XCTAssertTrue(scrim.contains("let colour = Tokens.bg"), "the night ground")
        XCTAssertTrue(scrim.contains("let grow = BalanceSky.scrimPad + out"), "the core past the bounds, the feather beyond")
        let o = try appSource("OverviewScreen.swift")
        XCTAssertTrue(o.contains(".background(alignment: .topLeading) { LargeTitleScrim() }"), "the title")
        XCTAssertTrue(o.contains("                        }\n                        .skyScrim()\n"), "the greeting and the hero, one block")
        XCTAssertTrue(o.contains("Text(verbatim: text).sectionLabel().foregroundStyle(Tokens.text).skyScrim().padding(.top, 4)"), "the labels")
        XCTAssertTrue(o.contains("                action()\n            }\n            .skyScrim()"), "the empty state")
        // The title's box: UIKit's large-title words, one line tall.
        let size = LargeTitleScrim.size(theme: .aurora, category: .large)
        let font = TitleStyle.font(large: true, theme: .aurora, category: .large)
        XCTAssertEqual(size.height, ceil(font.lineHeight))
        XCTAssertGreaterThan(size.width, font.pointSize * 3, "the word Balance, not a letter")
        XCTAssertGreaterThan(LargeTitleScrim.size(theme: .aurora, category: .accessibilityExtraExtraExtraLarge).height, size.height)
    }

    /// An insight row's words on its surface in every theme, and the tile's glyph on its soft ground at 3:1.
    func testAnInsightRowsWordsKeepTheirFloorsInEveryTheme() {
        for set in ThemeSet.allCases {
            let grounds = set == .norse ? [hexRGB("#1A1710"), hexRGB("#0F1015")] : [token("surface", set)]
            for g in grounds {
                for (name, floor) in [("text", 7.0), ("textDim", 4.5), ("owing", 4.5), ("owed", 4.5)] {
                    let r = ratio(q8(token(name, set)), q8(g))
                    XCTAssertGreaterThanOrEqual(r, floor, "\(set) \(name) on the row")
                }
            }
            for (ink, soft) in [("owing", "owingSoft"), ("owed", "owedSoft"), ("accent", "accentSoft")] {
                XCTAssertGreaterThanOrEqual(ratio(q8(token(ink, set)), q8(token(soft, set))), 3, "\(set) \(ink) glyph on \(soft)")
            }
        }
        XCTAssertEqual(ThemeArt.hex["norseCardTop"], "#1A1710")
        XCTAssertEqual(ThemeArt.hex["norseCardBottom"], "#0F1015")
    }

    /// The row is its own frosted surface, a button that opens its group or Your spending; the tile takes the panel
    /// shape; keyed by kind; Settle up a real styled button with the chip's face and a 48 pt target (decision 376).
    func testTheRowsAreSurfacesKeyedByKind() throws {
        let o = try appSource("OverviewScreen.swift")
        let row = try body(o, from: "    private func insightRow(_ row: BalanceHero.Row) -> some View {")
        XCTAssertTrue(row.contains(".glassCard(radius: BalanceHero.rowRadius, padding: 0)"))
        XCTAssertTrue(row.contains(".background(ground, in: ThemeArt.panelShape(theme, radius: BalanceHero.tileRadius))"))
        XCTAssertTrue(row.contains(".arrowUp") && row.contains(".arrowDown") && row.contains(".calendar"))
        XCTAssertTrue(row.contains("if let id = row.groupId { openedGroup = OpenedGroup(id: id) } else { openSpending = true }"))
        XCTAssertTrue(row.contains(".accessibilityHint(Text(verbatim: row.groupId != nil ? BalanceHeroCopy.openGroup : BalanceHeroCopy.openSpending))"))
        let hero = try body(o, from: "    private func growingHero(_ o: OverviewOut) -> some View {")
        XCTAssertTrue(hero.contains("ForEach(rows, id: \\.kind.key) { insightRow($0) }"))
        XCTAssertTrue(hero.contains(".buttonStyle(HeroChipButtonStyle(onSky: onSky))"))
        XCTAssertTrue(hero.contains(".accessibilityHint(Text(verbatim: BalanceHeroCopy.settleHint))"))
        XCTAssertTrue(hero.contains("if BalanceHero.settles(state) {"))
        XCTAssertTrue(hero.contains(".modifier(HeroGround(onSky: onSky))"))
        XCTAssertFalse(hero.contains("WhoOwes"), "no who-owes line: the rows instead")
        XCTAssertTrue(o.contains(".frame(minHeight: BalanceHero.chipTarget)"))
        XCTAssertTrue(o.contains("order: order, insights: ffiOverviewInsights(overview: home.overview, named: home.named)))"))
        XCTAssertEqual(count(o, "private func hero(_ o: OverviewOut)"), 0, "the old hero is gone")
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
