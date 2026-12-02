import XCTest
import SwiftUI
@testable import Skipti

/// D-268 (decision 374): the Balance scene's tables and the quadratic command `SVGPath.parse` learned for them. Goldens are
/// worked by hand from the prototype's formulas (`.drafts/052/u5/scene_golden.py`, which never reads scene.py's output
/// path), never read back from the implementation; Android's twin, BalanceSceneTest.kt, pins the same numbers.
final class BalanceSceneTests: XCTestCase {
    private enum El: Equatable {
        case move(CGPoint), line(CGPoint), quad(CGPoint, CGPoint), curve(CGPoint, CGPoint, CGPoint), close
    }

    private func elements(_ d: String) throws -> [El] {
        var out: [El] = []
        try SVGPath.parse(d).forEach { e in
            switch e {
            case .move(let p): out.append(.move(p))
            case .line(let p): out.append(.line(p))
            case .quadCurve(let p, let c): out.append(.quad(p, c))
            case .curve(let p, let c1, let c2): out.append(.curve(p, c1, c2))
            case .closeSubpath: out.append(.close)
            }
        }
        return out
    }

    private func pt(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: x, y: y) }

    /// Q and q: one control point, absolute and relative, implicit repetition, and a segment after Z starting where the
    /// subpath began (points worked by hand: relative q adds the current point to both pairs).
    func testQuadraticCommandsParseToTheirOwnPoints() throws {
        XCTAssertEqual(try elements("M0 0 Q10 20 20 0"), [.move(pt(0, 0)), .quad(pt(20, 0), pt(10, 20))])
        XCTAssertEqual(try elements("M5 5 q5 10 10 0"), [.move(pt(5, 5)), .quad(pt(15, 5), pt(10, 15))])
        XCTAssertEqual(try elements("M0 0 Q1 2 3 4 5 6 7 8"), [.move(pt(0, 0)), .quad(pt(3, 4), pt(1, 2)), .quad(pt(7, 8), pt(5, 6))])
        XCTAssertEqual(try elements("M1 1 q1 1 2 2 1 1 2 2"), [.move(pt(1, 1)), .quad(pt(3, 3), pt(2, 2)), .quad(pt(5, 5), pt(4, 4))])
        XCTAssertEqual(try elements("M0 0 L4 0 Z Q1 1 2 2"),
                       [.move(pt(0, 0)), .line(pt(4, 0)), .close, .move(pt(0, 0)), .quad(pt(2, 2), pt(1, 1))])
        // The curve's own box: the peak of (0,0) (10,20) (20,0) is at t = 0.5, y = 2 x 0.5 x 0.5 x 20 = 10.
        let box = try SVGPath.parse("M0 0 Q10 20 20 0").cgPath.boundingBoxOfPath
        XCTAssertEqual(box.minX, 0, accuracy: 1e-9)
        XCTAssertEqual(box.maxX, 20, accuracy: 1e-9)
        XCTAssertEqual(box.minY, 0, accuracy: 1e-9)
        XCTAssertEqual(box.maxY, 10, accuracy: 1e-9)
    }

    /// The negatives: a short Q is a typed refusal, and S and T (which nothing draws) stay refused.
    func testShortQuadraticAndUnusedCommandsAreRefused() {
        XCTAssertThrowsError(try SVGPath.parse("M0 0 Q1 2 3"))
        XCTAssertThrowsError(try SVGPath.parse("M0 0 T1 1")) { XCTAssertEqual($0 as? SVGPath.ParseError, .unsupportedCommand("T")) }
        XCTAssertThrowsError(try SVGPath.parse("M0 0 S1 1 2 2")) { XCTAssertEqual($0 as? SVGPath.ParseError, .unsupportedCommand("S")) }
    }

    /// The older commands keep their meaning beside Q: a line, a cubic and an arc parse to the points they always did.
    func testLucideCommandsAreUnchanged() throws {
        XCTAssertEqual(try elements("M1 2 H5 V6 L7 8 C9 10 11 12 13 14 Z"),
                       [.move(pt(1, 2)), .line(pt(5, 2)), .line(pt(5, 6)), .line(pt(7, 8)),
                        .curve(pt(13, 14), pt(9, 10), pt(11, 12)), .close])
        let ring = try SVGPath.parse(LucideGlyph.circleCheck.pathData[0]).cgPath.boundingBoxOfPath
        XCTAssertEqual(ring.minX, 2, accuracy: 1e-6)
        XCTAssertEqual(ring.maxY, 22, accuracy: 1e-6)
    }

    /// Every path in the scene parses, uses absolute M L C Q Z only, and every point and control point lies inside the
    /// bounds the table states (x -40 to 440, y -40 to 330).
    func testEveryScenePathParsesInsideItsBounds() throws {
        XCTAssertEqual(BalanceScene.bounds, [-40, -40, 440, 330])
        let bounds = CGRect(x: -40, y: -40, width: 480, height: 370)
        var count = 0
        for layer in BalanceScene.layers {
            for shape in layer.shapes {
                count += 1
                XCTAssertTrue(shape.d.allSatisfy { !$0.isLetter || "MLCQZ".contains($0) }, "\(layer.name): \(shape.d)")
                let box = try SVGPath.parse(shape.d).cgPath.boundingBox
                XCTAssertTrue(bounds.insetBy(dx: -1e-9, dy: -1e-9).contains(box), "\(layer.name): \(box)")
                for i in shape.anims { XCTAssertTrue(BalanceScene.anims.indices.contains(i)) }
            }
        }
        XCTAssertEqual(count, 188)
        XCTAssertEqual(BalanceScene.layers.map(\.name), [
            "glow", "aurora", "far range", "mist", "near range", "fade", "spruce 1", "spruce 2", "spruce 3", "hill",
            "motes", "warm glow", "queen", "sparkler stick", "sparkler", "spitz",
        ])
        for anim in BalanceScene.anims {
            XCTAssertEqual(anim.values.count, anim.keyTimes.count * BalanceScene.stride(anim.kind))
            XCTAssertEqual(anim.keyTimes.first, 0)
            XCTAssertEqual(anim.keyTimes.last, 1)
            XCTAssertGreaterThan(anim.period, 0)
        }
    }

    private func layer(_ name: String) -> BalanceScene.Layer { BalanceScene.layers.first { $0.name == name }! }

    private func rotation(pivot x: Double, _ y: Double) -> BalanceScene.Anim? {
        BalanceScene.anims.first { $0.kind == .rotate && abs($0.pivotX - x) < 1e-9 && abs($0.pivotY - y) < 1e-9 }
    }

    /// Goldens by hand (scene_golden.py): spruce 1's trunk and first tier, the hill, the queen's placement, passes and
    /// strokes, the spitz's pivots and hop, the aurora's mask, colours.
    func testTheScenesGoldens() {
        XCTAssertEqual(layer("spruce 1").shapes[0].d, "M 336.6 219.36 L 339.4 219.36 L 339.4 236 L 336.6 236 Z")
        XCTAssertEqual(layer("spruce 1").shapes[1].d,
                       "M 306.8 228.72 Q 327.08 221.44 338 208.96 Q 348.92 221.44 369.2 228.72 Q 338 224.56 306.8 228.72 Z")
        XCTAssertEqual(layer("hill").shapes[0].d, "M 0 244 C 70 232 150 238 230 234 C 290 231 350 238 392 232 L 392 330 L 0 330 Z")
        XCTAssertEqual(layer("hill").shapes[0].fill, .solid(night: .init(r: 5, g: 11, b: 20, a: 255), dawn: .init(r: 62, g: 93, b: 87, a: 255)))
        let queen = layer("queen")
        XCTAssertTrue(queen.shapes[0].d.hasPrefix("M 300.5 119.5 C "))
        XCTAssertEqual(queen.passes.map { [$0.dx, $0.dy, $0.night, $0.dawn] }, [[1.35, -1.95, 0.4, 0], [-1.95, -0.9, 0.8, 0.8], [0, 0, 1, 1]])
        XCTAssertEqual(queen.passes[2].nightTint, .init(r: 2, g: 5, b: 10, a: 255))
        XCTAssertEqual(queen.passes[2].dawnTint, .init(r: 46, g: 74, b: 69, a: 255))
        XCTAssertEqual(Set(queen.shapes.map(\.width)).isSuperset(of: [1.5, 1.65, 5.7]), true)
        XCTAssertNotNil(rotation(pivot: 300.5, 121))   // the cloak
        XCTAssertNotNil(rotation(pivot: 302, 112))     // the hair wisps
        XCTAssertEqual(rotation(pivot: 177.6, 219.44)?.values, [-18, 20, -18])  // the tail
        XCTAssertEqual(rotation(pivot: 196, 212.54)?.values, [-4, 6, -4])       // the head
        XCTAssertEqual(rotation(pivot: 198.76, 200.58)?.values, [0, -12, 0, 0]) // the ear
        XCTAssertEqual(layer("spitz").passes.map { [$0.dx, $0.dy, $0.night] }, [[1.2, -1, 0.7], [0, 0, 1]])
        XCTAssertTrue(BalanceScene.anims.contains { $0.kind == .translate && $0.values == [0, 0, 0, 0, 0, -4.6, 0, 0, 0, 0] })
        let aurora = layer("aurora")
        XCTAssertEqual([aurora.blur, aurora.night, aurora.dawn, aurora.fadeFrom, aurora.fadeTo, aurora.cut], [11, 1, 0.55, 0, 66, 120.2])
        XCTAssertEqual(layer("sparkler stick").shapes[0].d, "M 264.8 89.2 L 259.4 65.5")
        XCTAssertEqual(BalanceScene.still, 1.2)
    }

    /// The evaluator, worked by hand: curtain 1 sways 20 over the first half of 13 s, so at 1.2 s it is 20 x 1.2 / 6.5;
    /// the spitz's hop is halfway down its fall at u = 0.76; the ear is halfway up at u = 0.06; mote 0's opacity peaks
    /// (0.85) when (t + 3.3) / 8.9 = 0.5; time before zero and a whole period later give the same values.
    func testTheEvaluatorByHand() {
        let sway = BalanceScene.anims[0]
        XCTAssertEqual(BalanceScene.value(sway, at: 1.2)[0], 20 * 1.2 / 6.5, accuracy: 1e-12)
        XCTAssertEqual(BalanceScene.value(sway, at: 1.2 + 13)[0], 20 * 1.2 / 6.5, accuracy: 1e-9)
        let hop = BalanceScene.anims.first { $0.kind == .translate && $0.period == 2.6 }!
        XCTAssertEqual(BalanceScene.value(hop, at: 2.6 * 0.76)[1], -2.3, accuracy: 1e-9)
        XCTAssertEqual(BalanceScene.value(hop, at: 2.6 * 0.5)[1], 0, accuracy: 1e-12)
        let ear = rotation(pivot: 198.76, 200.58)!
        XCTAssertEqual(BalanceScene.value(ear, at: 2.3 * 0.06)[0], -6, accuracy: 1e-9)
        XCTAssertEqual(BalanceScene.value(ear, at: 2.3 * 0.5)[0], 0, accuracy: 1e-12)
        let fade = BalanceScene.anims[6]
        XCTAssertEqual([fade.period, fade.begin], [8.9, -3.3])
        XCTAssertEqual(BalanceScene.value(fade, at: 1.15)[0], 0.85, accuracy: 1e-9)
        // t - begin = -1.7 before the first period: the positive remainder, 7.2 s in, is t = 3.9.
        XCTAssertEqual(BalanceScene.value(fade, at: -5)[0], BalanceScene.value(fade, at: 3.9)[0], accuracy: 1e-9)
        XCTAssertEqual(BalanceScene.value(fade, at: -5)[0], 0.85 * (1 - (7.2 / 8.9 - 0.5) / 0.5), accuracy: 1e-9)
        let glow = BalanceScene.anims.first { $0.kind == .scale && $0.period == 0.5 }!
        XCTAssertEqual(BalanceScene.value(glow, at: 1.2)[0], 1.125 + (0.8125 - 1.125) * 0.6, accuracy: 1e-9)
    }

    /// The star field: the prototype's 150 (seed 7), stars 0, 1 and 149 worked by modular exponentiation; the twinkle,
    /// fade and flare by hand.
    func testTheStars() {
        let s = BalanceScene.stars
        XCTAssertEqual(s.count, 150)
        XCTAssertEqual(BalanceScene.starSeed, 7)
        XCTAssertEqual(s[0], .init(x: 0.000055, y: 0.920765, radius: 0.826008, phase: 1.32226, frequency: 1.152308, base: 0.6729))
        XCTAssertEqual(s[1], .init(x: 0.329312, y: 0.752053, radius: 1.431597, phase: 3.4091, frequency: 1.102966, base: 0.74514))
        XCTAssertEqual(s[149], .init(x: 0.473405, y: 0.525466, radius: 1.118571, phase: 3.725568, frequency: 1.055703, base: 0.652592))
        XCTAssertEqual(BalanceScene.twinkle(s[0], at: 0), 0.6729 * (0.55 + 0.45 * sin(1.32226)), accuracy: 1e-12)
        XCTAssertEqual(BalanceScene.twinkle(s[0], at: 2), 0.6729 * (0.55 + 0.45 * sin(2 * 1.152308 * 2 + 1.32226)), accuracy: 1e-12)
        XCTAssertEqual(BalanceScene.twinkle(s[0], at: 2), 0.2657823227692987, accuracy: 1e-12)
        XCTAssertEqual(BalanceScene.stillTwinkle(s[0]), 0.6729)
        XCTAssertEqual(BalanceScene.fade(s[0]), 1 - (0.920765 - 0.55) * 1.4, accuracy: 1e-12)
        XCTAssertEqual(BalanceScene.flare(s[0], twinkle: 1), 0)               // too small to flare
        XCTAssertEqual(BalanceScene.flare(s[6], twinkle: s[6].base), (0.914496 - 0.75) * 1.4, accuracy: 1e-12)
        XCTAssertEqual(BalanceScene.flare(s[6], twinkle: 0.7), 0)             // too dim
        XCTAssertEqual(BalanceScene.starColour, .init(r: 234, g: 251, b: 244, a: 255))
    }
}
