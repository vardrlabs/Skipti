import CoreGraphics
import CoreText
import Foundation
import Observation
import SwiftUI

/// D-214 (E2 motion, ADR-0041 "Theme art", the founder, 2026-10-15): every animation is a pure function of time and
/// a fixed seed; the renderers (ArtCanvas, HeroArt) only draw what these return. Values from .drafts/d214/motion.py,
/// which ports the Look Book's formulas. Android's twin is ThemeMotion.kt; ThemeMotionTest there reads this file.
enum MotionClock {
    /// The art never draws faster than this.
    static let fps: Double = 30

    /// The spec's still mode: no ticking under Reduce Motion or Low Power, or when the art is not on an active screen.
    static func shouldTick(reduceMotion: Bool, lowPower: Bool, active: Bool) -> Bool {
        !reduceMotion && !lowPower && active
    }

    /// D-239 (decision 137, the founder's): a moment (a done check, the settle celebration and its burst, a switch's
    /// travel, a row opening) is not art: power saving never stills it, only Reduce Motion or Less motion does. The art
    /// alone keeps `shouldTick`'s Low Power rule: iOS 26 and later's Adaptive Power reported Low Power on the founder's
    /// iPhone 17 with the switch off, and every moment in the app froze.
    static func momentTicks(reduceMotion: Bool, active: Bool) -> Bool {
        shouldTick(reduceMotion: reduceMotion, lowPower: false, active: active)
    }

    /// D-239 review (I1): the art rule, for a view that draws a moment and then art (the done check's Norse ring keeps
    /// turning after the check lands; that endless turn is decoration, so power saving pauses it). The art's one read
    /// of power saving outside the canvas and the runes.
    @MainActor static func artTicks(reduceMotion: Bool, active: Bool) -> Bool {
        shouldTick(reduceMotion: reduceMotion, lowPower: PowerState.shared.lowPower, active: active)
    }
}

/// D-231 (decisions 68 to 70): Less motion, the app's own Reduce Motion. Stored with the other appearance preferences
/// (ADR-0036: UserDefaults, never the vault). Android's twin is `MotionSetting` in ThemeMotion.kt; ThemeMotionTest there
/// reads this enum's key and bound.
enum MotionSetting {
    static let storageKey = "appearance.lessMotion"
    /// 3 GiB: a phone with less memory starts with Less motion on.
    static let lowRamBytes: UInt64 = 3 * 1024 * 1024 * 1024

    /// The stored value once the person has set it; until then, whether the phone is low on memory.
    static func parse(stored: Bool?, lowRam: Bool) -> Bool { stored ?? lowRam }

    /// A low-memory phone: the platform says so, or it has under 3 GiB. iOS has no such flag, so it passes false.
    static func lowRam(totalBytes: UInt64, lowRamFlag: Bool) -> Bool { lowRamFlag || totalBytes < lowRamBytes }

    /// The one combine: the phone's own setting or the switch. The switch only adds stillness.
    static func reduced(system: Bool, lessMotion: Bool) -> Bool { system || lessMotion }

    /// This phone's low-memory default, read once per launch and never stored.
    static let lowRamAtLaunch = MotionSetting.lowRam(totalBytes: ProcessInfo.processInfo.physicalMemory, lowRamFlag: false)
}

/// D-231 (decision 69): the Less motion row's words, verbatim on both phones (Android's ThemeMotionTest compares).
enum MotionCopy {
    static let title = "Less motion"
    static let summary = "Still art, fewer animations"
}

/// The strengths the founder chose (2026-10-15): each multiplies every Look Book opacity of its layer (motion.py 1b).
enum Strength {
    static let metrics: [String: Double] = [
        "auroraDarkPageCurtains": 0.26, "auroraDarkPageStars": 0.16, "auroraLightPageCurtains": 1.0,
        "auroraHeroCurtains": 1.0, "auroraHeroStars": 1.0, "norsePageRunes": 0.79, "norseHero": 1.0,
        "vardrLightHeroSigns": 0.60, "vardrDarkHeroSigns": 0.54,
        // D-226 (.drafts/d226/art.py section 48): Norse's page glows at the Look Book's own strength.
        "norsePageGlow": 1.0,
        // D-243 (.drafts/d214/motion.py section 6): the hero runes' rest, the page's rest share of its flare (0.142 / 0.19)
        // times the hero's flare (0.20), over the rune peak 0.18.
        "norseHeroRunes": 0.83,
        // D-268 fix wave (decision 393, .drafts/052/u5/sky_floors.py --393): Balance's night curtains, matched to the
        // approved prototype's top band (p95 luminance 0.1056 against its 0.1036 at 402 x 874; 0.70 gives 0.1032).
        "auroraBalanceCurtains": 0.71,
    ]

    static func of(_ key: String) -> Double { metrics[key]! }
}

/// Aurora's three curtains, swaying on 13, 17 and 11 s cycles (the Look Book's `sway`).
enum Curtains {
    struct Stop { let r: Double; let g: Double; let b: Double; let alpha: Double; let at: Double }
    struct Spec {
        let left: Double
        let height: Double
        let period: Double
        let delay: Double
        let lightOpacity: Double
        let nightOpacity: Double
        let stops: [Stop]
    }
    struct Pose: Equatable { let x: Double; let y: Double; let width: Double; let height: Double; let skewDegrees: Double; let sx: Double; let sy: Double }

    static let width = 0.70
    static let top = -0.12
    private static let pinkGreenCyan: [Stop] = [
        Stop(r: 214, g: 92, b: 170, alpha: 0, at: 0), Stop(r: 214, g: 92, b: 170, alpha: 0.42, at: 0.12),
        Stop(r: 69, g: 230, b: 176, alpha: 0.85, at: 0.34), Stop(r: 31, g: 182, b: 201, alpha: 0.35, at: 0.64),
        Stop(r: 31, g: 182, b: 201, alpha: 0, at: 1),
    ]
    static let specs: [Spec] = [
        Spec(left: -0.10, height: 0.70, period: 13, delay: 0, lightOpacity: 0.35, nightOpacity: 0.80, stops: pinkGreenCyan),
        Spec(left: 0.30, height: 0.58, period: 17, delay: -6, lightOpacity: 0.35, nightOpacity: 0.62, stops: pinkGreenCyan),
        Spec(left: 0.55, height: 0.48, period: 11, delay: -3, lightOpacity: 0.35, nightOpacity: 0.50, stops: [
            Stop(r: 69, g: 230, b: 176, alpha: 0, at: 0), Stop(r: 69, g: 230, b: 176, alpha: 0.70, at: 0.30),
            Stop(r: 31, g: 182, b: 201, alpha: 0.30, at: 0.70), Stop(r: 31, g: 182, b: 201, alpha: 0, at: 1),
        ]),
    ]
    /// (dx, dy, skew, sx, sy) at 0, 0.5 and 1 of a swing.
    static let keys: [[Double]] = [[-0.12, 0, -16, 1, 1], [0.06, 0.02, 6, 1.05, 1.15], [0.14, -0.02, -8, 0.95, 1]]
    /// The still frame's time.
    static let still: Double = 0

    /// D-268 fix wave (decision 393, I3): the curtains' blur as a Gaussian standard deviation, points: the Look Book's
    /// CSS (`.drafts/d214/curtains-demo.html`: `blur(9px)` night, `blur(14px)` dawn; CSS blur is a standard deviation).
    /// Each shell turns it into its own API's radius (`ArtBlur`; Android's `ArtBlur.radiusPx`), so both phones draw the
    /// same blur (before, iOS's radius 9 / 14 drew sigma 8.46 / 13.2 pt and Android's 5.39 / 8.27 dp at 2.625).
    static let blurNight: Double = 9
    static let blurDawn: Double = 14

    /// The streaks, the Look Book's 11 pt pattern: the whole curtain at `streakBase`, then the bars (offset, width in pt)
    /// at `streakBar` more. A blur wider than the pattern leaves its mean, 0.60 (the Look Book's 2 x 1 + 4 x 0.35 +
    /// 1 x 1 + 4 x 0.55 over 11); the floor tests measure the curtains at that mean.
    static let streakPitch: Double = 11
    static let streakBars: [(x: Double, width: Double)] = [(0, 2), (6, 1)]
    static let streakBase = 0.45
    static let streakBar = 0.55
    static var streakMean: Double { streakBase + streakBar * streakBars.reduce(0) { $0 + $1.width } / streakPitch }

    /// The arched hem, the Look Book's `border-radius: 0 0 50% 50% / 0 0 30% 30%`: below `hemTop` of its height a
    /// curtain narrows in two quarter ellipses of radii (half its width, 0.30 of its height).
    static let hemTop = 0.70
    /// Four thirds of (root 2 - 1): a cubic's control length for a quarter ellipse.
    static let kappa = 0.5522847498

    /// Whether a point of a curtain's own unit square (fx across, fy down) lies inside its arched outline.
    static func insideHem(_ fx: Double, _ fy: Double) -> Bool {
        guard fx >= 0, fx <= 1, fy >= 0, fy <= 1 else { return false }
        if fy <= hemTop { return true }
        let dx = (fx - 0.5) / 0.5, dy = (fy - hemTop) / (1 - hemTop)
        return dx * dx + dy * dy <= 1
    }

    /// The hem's two cubics in a w x h curtain, (c1, c2, end) each: from (w, hemTop h) round to the bottom centre,
    /// then up to (0, hemTop h). The outline is (0, 0), (w, 0), (w, hemTop h), these two, closed.
    static func hemCurves(_ w: Double, _ h: Double) -> [[Double]] {
        let top = hemTop * h, ry = (1 - hemTop) * h, rx = w / 2
        return [[w, top + kappa * ry, rx + kappa * rx, h, rx, h], [rx - kappa * rx, h, 0, top + kappa * ry, 0, top]]
    }

    static func pose(_ i: Int, _ t: Double) -> Pose {
        let s = specs[i]
        let u = (t - s.delay) / s.period
        let n = u.rounded(.down)
        let f = u - n
        let p = Int(n).isMultiple(of: 2) ? f : 1 - f
        let (a, b, seg) = p < 0.5 ? (keys[0], keys[1], p / 0.5) : (keys[1], keys[2], (p - 0.5) / 0.5)
        let e = (1 - cos(Double.pi * seg)) / 2
        let v = zip(a, b).map { $0 + ($1 - $0) * e }
        return Pose(x: s.left + v[0] * width, y: top + v[1] * s.height, width: width, height: s.height,
                    skewDegrees: v[2], sx: v[3], sy: v[4])
    }
}

/// The night sky's stars (still), the Look Book's eight.
enum Stars {
    static let all: [(x: Double, y: Double, radius: Double, alpha: Double)] = [
        (0.12, 0.18, 1, 0.9), (0.33, 0.09, 1, 0.7), (0.61, 0.14, 1.2, 0.9), (0.82, 0.26, 1, 0.6),
        (0.47, 0.31, 1, 0.5), (0.90, 0.08, 1, 0.8), (0.24, 0.44, 1, 0.4), (0.70, 0.40, 1, 0.5),
    ]
}

/// Norse's runes rising behind every page (the Look Book's `runefall`).
enum RuneDrift {
    struct Pose: Equatable { let glyph: String; let silver: Bool; let x: Double; let y: Double; let size: Double; let rotationDegrees: Double; let opacity: Double }

    static let count = 16
    static let peak = 0.18

    /// D-243 stage 3 (the founder, 2026-10-20: "Give each rune its own lane"): rune i rises in lane `lanes[i]` of sixteen,
    /// evenly spread from 2% to 94% of the width (lane k's centre at 2 + 92 k / 15 percent; x is the glyph's centre), so no
    /// two runes' ink ever meets and the floors hold on every frame (.drafts/d214/motion.py 1e). D-214's lanes,
    /// (i * 37) % 92 + 2 percent, crowded the sixteen into five clusters. The permutation keeps neighbours apart in colour
    /// and size (.drafts/d243/lanes/choose.py); glyphs, sizes, colours, speeds and flares are unchanged. Android's twin is
    /// `RuneDrift.LANES`; its ThemeMotionTest reads this table.
    static let lanes = [1, 8, 14, 5, 11, 2, 7, 15, 6, 10, 0, 9, 13, 4, 12, 3]

    private static func base(_ i: Int, _ size: CGSize) -> (String, Bool, Double, Double) {
        (Runes.futhark[(i * 7) % 24], i % 3 == 0, Double(size.width) * (2 + 92 * Double(lanes[i]) / 15) / 100, Double(14 + (i * 5) % 14))
    }

    static func opacity(_ p: Double) -> Double {
        if p < 0.12 { return peak * p / 0.12 }
        if p < 0.85 { return peak + (0.10 - peak) * (p - 0.12) / 0.73 }
        return 0.10 * (1 - p) / 0.15
    }

    /// D-243: the rise both rune layers share (the page's and the hero's): at `t`, a rune that rises over `duration`
    /// seconds led by `lead` stands at `y` on a ground `height` tall, turned `rotationDegrees`, at the envelope `opacity`.
    static func rise(_ t: Double, duration: Double, lead: Double, height h: Double) -> (y: Double, rotationDegrees: Double, opacity: Double) {
        let u = (t + lead) / duration
        let p = u - u.rounded(.down)
        return (h + 30 - p * h * 680 / 640, 14 * p, opacity(p))
    }

    static func pose(_ i: Int, _ t: Double, in size: CGSize) -> Pose {
        let (glyph, silver, x, s) = base(i, size)
        let r = rise(t, duration: Double(16 + (i * 7) % 14), lead: Double((i * 11) % 26), height: Double(size.height))
        return Pose(glyph: glyph, silver: silver, x: x, y: r.y, size: s, rotationDegrees: r.rotationDegrees, opacity: r.opacity)
    }

    /// The still frame: the Look Book's reduced-motion layout.
    static func still(_ i: Int, in size: CGSize) -> Pose {
        let (glyph, silver, x, s) = base(i, size)
        return Pose(glyph: glyph, silver: silver, x: x, y: Double(size.height) * (1 - Double((i * 41) % 90) / 100),
                    size: s, rotationDegrees: 0, opacity: 0.10)
    }
}

/// D-243 (U24, the founder's approved Vibrant mock-up, 2026-10-20; .drafts/d214/motion.py sections 5 and 6): Norse's runes
/// glow as they rise and flare now and then. The flare is applied after the rise (RuneDrift's poses do not move): a rune's
/// core is its rise envelope (the pose's opacity over `RuneDrift.peak`) times its rest (`RuneDrift.peak` x its layer's
/// strength) lifted toward `top` by the flare. D-246 (decision 195, the founder 2026-10-20: "make the actual rune glow";
/// motion.py 5a): its glow is the glyph's own shape blurred (`GlyphGlow`, a Gaussian of sigma `blur` x its size) under
/// the crisp glyph, its alpha `pageGlow` or `heroGlow` at the top of a flare and in proportion below it (D-243's radial
/// disc halo is gone). The flare: 0 at rest, eased in and out (`ease`, each half its own segment, as
/// the mock-up's CSS keyframes) up from `rise` of its cycle to 1 at `top`, back to 0 at `fall`. Page rune i flares on a
/// `cycle(i)` s cycle led by `lead(i)` s; the hero's runes carry their own (`HeroRunes`). Still: the still pose's
/// opacity times the strength, no flare and no glow. Android's twin is `RuneGlow`; its ThemeMotionTest reads these.
enum RuneGlow {
    static let pageFlare = 0.19
    static let heroFlare = 0.20
    /// D-246: the glow's Gaussian sigma, a fraction of the rune's size (the ᚠ's and the ring's too).
    static let blur = 0.18
    /// D-246: the glow's alpha at the top of a flare: the lesser of the disc's light over the layer's mean ink and the
    /// floors' cap with the blurred mask's peak under the full core (page: 1c, 1e and 1f's 6 pt; hero: 1c'). D-246 fix
    /// wave (I1): 1e takes a neighbour's glow on the receiving rune's MEASURED ink (0.4569 x size, motion.py 5a), not
    /// D-243's 0.30 disc; at 0.145 that failed 36 frames on a 360 x 740 page (textDim 4.400), so 1e's cap is 0.120.
    static let pageGlow = 0.120
    static let heroGlow = 0.345
    /// D-246: how far a glow is seen from its rune's centre, x its size (its ink's reach plus the Gaussian's tail to one
    /// 8-bit step): the stacking rules' reach where D-243's disc radius (0.8) stood.
    static let pageReach = 0.7899
    static let heroReach = 0.8567
    static let rise = 0.62
    static let top = 0.76
    static let fall = 0.90
    static let ease: (Double, Double, Double, Double) = (0.42, 0.0, 0.58, 1.0)

    static func cycle(_ i: Int) -> Double { Double(7 + (i * 5) % 7) }
    static func lead(_ i: Int) -> Double { Double((i * 3) % 11) }

    /// The flare at `q`, a fraction of its cycle in 0..<1: 0 outside `rise`..<`fall`, 1 only at `top`.
    static func shape(_ q: Double, rise: Double = RuneGlow.rise, top: Double = RuneGlow.top, fall: Double = RuneGlow.fall) -> Double {
        if q < rise || q >= fall { return 0 }
        if q < top { return Bezier.y((q - rise) / (top - rise), ease) }
        return 1 - Bezier.y((q - top) / (fall - top), ease)
    }

    /// A flare on a `cycle` s cycle led by `lead` s, at `t`.
    static func flare(_ t: Double, cycle: Double, lead: Double) -> Double {
        let u = (t + lead) / cycle
        return shape(u - u.rounded(.down))
    }

    /// Page rune `i`'s flare at `t`.
    static func flare(_ i: Int, _ t: Double) -> Double { flare(t, cycle: cycle(i), lead: lead(i)) }

    /// The core's and the glow's alphas of a rune at its pose's `opacity`, its layer's `strength`, the layer's flare `top`,
    /// the `flare` (0...1) and the layer's glow at the top of a flare, `glowTop` (`pageGlow` or `heroGlow`). Still: no
    /// flare, no glow.
    static func alphas(opacity: Double, strength: Double, top: Double, flare: Double, glowTop: Double,
                       still: Bool) -> (core: Double, glow: Double) {
        let envelope = opacity / RuneDrift.peak
        let rest = RuneDrift.peak * strength
        let core = envelope * (rest + (top - rest) * (still ? 0 : flare))
        return (core, still ? 0 : glowTop * core / top)
    }
}

/// D-243: the Norse hero's own rising runes: build.py's seven (j = 3...9, the page's formulas) in the mock-up's order,
/// each in an even lane LEFT of the ᚠ (`x` is the glyph's centre, a fraction of the hero's width), rising as the page's
/// runes do (`RuneDrift.rise`) on the hero's height, flaring on their own `cycle` led by `flareLead`, clipped to the inner
/// frame's interior. Still: `stillY` of the height, upright, at the still opacity 0.10. Drawn like the page's runes at
/// `Strength.of("norseHeroRunes")` toward `RuneGlow.heroFlare`. Android's twin is `HeroRunes.SPECS`.
enum HeroRunes {
    struct Spec: Equatable {
        let glyph: String
        let silver: Bool
        let x: Double
        let size: Double
        let duration: Double
        let lead: Double
        let cycle: Double
        let flareLead: Double
        let stillY: Double
    }

    static let specs: [Spec] = [
        Spec(glyph: "\u{16C3}", silver: false, x: 0.050, size: 25, duration: 23, lead: 3, cycle: 11, flareLead: 4, stillY: 0.75),
        Spec(glyph: "\u{16DC}", silver: true, x: 0.135, size: 15, duration: 23, lead: 7, cycle: 8, flareLead: 9, stillY: 0.67),
        Spec(glyph: "\u{16BA}", silver: false, x: 0.220, size: 26, duration: 16, lead: 10, cycle: 12, flareLead: 2, stillY: 0.42),
        Spec(glyph: "\u{16D6}", silver: true, x: 0.305, size: 16, duration: 16, lead: 14, cycle: 9, flareLead: 7, stillY: 0.34),
        Spec(glyph: "\u{16B1}", silver: false, x: 0.390, size: 20, duration: 16, lead: 18, cycle: 13, flareLead: 1, stillY: 0.26),
        Spec(glyph: "\u{16CA}", silver: true, x: 0.475, size: 17, duration: 23, lead: 21, cycle: 10, flareLead: 5, stillY: 0.91),
        Spec(glyph: "\u{16A2}", silver: false, x: 0.560, size: 21, duration: 23, lead: 25, cycle: 7, flareLead: 10, stillY: 0.83),
    ]

    static var count: Int { specs.count }

    static func pose(_ i: Int, _ t: Double, in size: CGSize) -> RuneDrift.Pose {
        let s = specs[i]
        let r = RuneDrift.rise(t, duration: s.duration, lead: s.lead, height: Double(size.height))
        return RuneDrift.Pose(glyph: s.glyph, silver: s.silver, x: Double(size.width) * s.x, y: r.y, size: s.size,
                              rotationDegrees: r.rotationDegrees, opacity: r.opacity)
    }

    static func still(_ i: Int, in size: CGSize) -> RuneDrift.Pose {
        let s = specs[i]
        return RuneDrift.Pose(glyph: s.glyph, silver: s.silver, x: Double(size.width) * s.x, y: Double(size.height) * s.stillY,
                              size: s.size, rotationDegrees: 0, opacity: 0.10)
    }

    static func flare(_ i: Int, _ t: Double) -> Double { RuneGlow.flare(t, cycle: specs[i].cycle, lead: specs[i].flareLead) }
}

/// D-243: the Norse hero's ᚠ glows now and then: `rest` (today's 0.16) up to `peak` on a `cycle` s cycle (rising from
/// `rise` of it, top at `top`, rest again at `fall`, each half `RuneGlow.ease`). D-246: under it its own shape blurred
/// (`GlyphGlow`, sigma `RuneGlow.blur` x its size), `glyphGlow` at the top of the glow (motion.py 5a: the disc's light over its
/// ink, within 1c''s cap), seen no further than `glowLeft` x its size left of its box's centre. Still: `rest`, no glow,
/// today's ᚠ. The renderer multiplies both by `Strength.of("norseHero")`. Android's twin is `WatermarkGlow`.
enum WatermarkGlow {
    static let rest = 0.16
    static let peak = 0.208
    static let cycle: Double = 9
    static let rise = 0.55
    static let top = 0.70
    static let fall = 0.88
    static let glyphGlow = 0.305
    static let glowLeft = 0.6052

    static func glow(_ t: Double) -> Double {
        let u = t / cycle
        return RuneGlow.shape(u - u.rounded(.down), rise: rise, top: top, fall: fall)
    }

    static func alpha(_ t: Double, still: Bool) -> Double { still ? rest : rest + (peak - rest) * glow(t) }

    static func glyphGlowAlpha(_ t: Double, still: Bool) -> Double { still ? 0 : glyphGlow * glow(t) }
}

/// D-243: the Futhark ring round You's picture (D-221's RuneRing) turns clockwise, one turn per `period` seconds of
/// turning, from upright each time it starts; still (Reduce Motion, Less motion, power saving) it is upright. D-246: each
/// lit rune glows from its own shape (`GlyphGlow`, sigma `RuneGlow.blur` x the ring's rune size) in the ring colour at
/// `litGlow`, static (motion.py 5a: D-243's disc's light over the mean ink; nothing is written over the ring).
/// Android's twin is `RingTurn`.
enum RingTurn {
    static let period: Double = 90
    static let still: Double = 0
    static let litGlow = 0.995

    /// The ring's turn in degrees, clockwise, in 0..<360, after `seconds` of turning; a clock that is not finite is upright.
    static func degrees(_ seconds: Double) -> Double {
        guard seconds.isFinite else { return 0 }
        let u = seconds / period
        return 360 * (u - u.rounded(.down))
    }
}

/// D-246 (decision 195, the founder 2026-10-20: "make the actual rune glow"): a rune's glow is its own shape, blurred. The
/// glyph's coverage is drawn ONCE by Core Text into an 8-bit mask and blurred ONCE by a Gaussian of sigma `blur` x its
/// size (motion.py 5a's kernel, cut at 4 sigma), and kept as a template image the art tints gold, silver or the ring's
/// colour and draws UNDER the crisp glyph at the layer's glow alpha. One mask per glyph, size bucket (the size rounded to a
/// whole point) and blur, built the first time a canvas's symbols or the ring ask for it and never again in the process
/// (`builds` counts them); a frame only draws the cached image. The mask is the glyph's Text box (its advance by the
/// font's ascender to descender, as a Text is laid out) with 4 sigma on every side, the glyph centred in it, so drawn at
/// the glyph's centre and turned with it, the glow sits on the ink. No disc, no per-frame blur. Android's twin is
/// GlyphGlow in ThemeMotion.kt.
enum GlyphGlow {
    struct Key: Hashable {
        let glyph: String
        let size: Int
        let blur: Double
    }

    struct Mask {
        /// White, premultiplied, at `scale` pixels a point: a template image.
        let image: UIImage
        /// Its size in points (the Text box plus 4 sigma a side).
        let size: CGSize
        let scale: CGFloat
        /// The blurred coverage's largest value (motion.py's peak; the floors take it under the full core).
        let peak: Double
    }

    /// The mask is blurred at this many pixels a sigma (a blurred glyph is smooth: a few pixels a sigma draw it without a
    /// step), never finer than 3 pixels a point.
    static let pixelsPerSigma: CGFloat = 6

    private static let lock = NSLock()
    private static var cache: [Key: Mask] = [:]
    private static var built = 0

    /// How many masks this process has built (the tests' counter: a second ask for a key builds nothing).
    static var builds: Int {
        lock.lock()
        defer { lock.unlock() }
        return built
    }

    /// The cached mask of `glyph` at `size` (rounded to a whole point) blurred by `blur` x that size; built on the first ask.
    static func mask(_ glyph: String, size: CGFloat, blur: Double) -> Mask {
        let key = Key(glyph: glyph, size: Int(size.rounded()), blur: blur)
        lock.lock()
        defer { lock.unlock() }
        if let cached = cache[key] { return cached }
        let made = build(key)
        cache[key] = made
        built += 1
        return made
    }

    /// The glow as a view (a canvas symbol, or the ring's background): the cached mask as a template image at its size in
    /// points, tinted by the caller's foreground.
    static func view(_ glyph: String, size: CGFloat, blur: Double) -> some View {
        let m = mask(glyph, size: size, blur: blur)
        return Image(uiImage: m.image).renderingMode(.template).resizable().interpolation(.high)
            .frame(width: m.size.width, height: m.size.height)
    }

    private static func build(_ key: Key) -> Mask {
        let points = CGFloat(key.size)
        let font = TypeRole.runeUIFont(points, relativeTo: nil, category: .large)
        let sigma = CGFloat(key.blur) * points
        let scale = min(3, pixelsPerSigma / sigma)
        let pad = 4 * sigma
        let line = CTLineCreateWithAttributedString(NSAttributedString(string: key.glyph, attributes: [.font: font]))
        let advance = CGFloat(CTLineGetTypographicBounds(line, nil, nil, nil))
        let ascent = font.ascender, descent = -font.descender
        let width = Int(((advance + 2 * pad) * scale).rounded(.up))
        let height = Int(((ascent + descent + 2 * pad) * scale).rounded(.up))
        let box = CGSize(width: CGFloat(width) / scale, height: CGFloat(height) / scale)
        // The coverage: white on black in an 8-bit gray context, the glyph's Text box centred in the mask. The glyph is
        // filled as its outline (CTFontCreatePathForGlyph), not drawn as text: text drawing snaps the baseline to a whole
        // pixel, which at a few pixels a point moved the glow off the ink by up to half a point.
        var coverage = [UInt8](repeating: 0, count: width * height)
        coverage.withUnsafeMutableBytes { raw in
            guard let ctx = CGContext(data: raw.baseAddress, width: width, height: height, bitsPerComponent: 8,
                                      bytesPerRow: width, space: CGColorSpaceCreateDeviceGray(),
                                      bitmapInfo: CGImageAlphaInfo.none.rawValue) else { return }
            ctx.scaleBy(x: scale, y: scale)
            ctx.translateBy(x: (box.width - advance) / 2, y: (box.height - ascent - descent) / 2 + descent)
            ctx.setFillColor(gray: 1, alpha: 1)
            for run in (CTLineGetGlyphRuns(line) as? [CTRun]) ?? [] {
                let count = CTRunGetGlyphCount(run)
                var glyphs = [CGGlyph](repeating: 0, count: count)
                var origins = [CGPoint](repeating: .zero, count: count)
                CTRunGetGlyphs(run, CFRange(location: 0, length: count), &glyphs)
                CTRunGetPositions(run, CFRange(location: 0, length: count), &origins)
                let attributes = CTRunGetAttributes(run) as NSDictionary
                // swiftlint:disable:next force_cast
                let runFont = attributes[kCTFontAttributeName as String].map { $0 as! CTFont } ?? (font as CTFont)
                for (glyph, origin) in zip(glyphs, origins) {
                    var at = CGAffineTransform(translationX: origin.x, y: origin.y)
                    guard let outline = CTFontCreatePathForGlyph(runFont, glyph, &at) else { continue }
                    ctx.addPath(outline)
                    ctx.fillPath()
                }
            }
        }
        // The blur: a separable Gaussian of sigma `sigma x scale` pixels, cut at 4 sigma, zero outside the mask.
        let s = Double(sigma * scale)
        let r = Int((4 * s).rounded(.up))
        var kernel = (-r...r).map { exp(-Double($0 * $0) / (2 * s * s)) }
        let total = kernel.reduce(0, +)
        kernel = kernel.map { $0 / total }
        var across = [Double](repeating: 0, count: width * height)
        for y in 0..<height {
            for x in 0..<width {
                var v = 0.0
                for k in max(-r, -x)...min(r, width - 1 - x) { v += kernel[k + r] * Double(coverage[y * width + x + k]) }
                across[y * width + x] = v / 255
            }
        }
        var pixels = [UInt8](repeating: 0, count: width * height * 4)
        var peak = 0.0
        for y in 0..<height {
            for x in 0..<width {
                var v = 0.0
                for k in max(-r, -y)...min(r, height - 1 - y) { v += kernel[k + r] * across[(y + k) * width + x] }
                peak = max(peak, v)
                let byte = UInt8(max(0, min(255, (v * 255).rounded())))
                let i = 4 * (y * width + x)
                pixels[i] = byte
                pixels[i + 1] = byte
                pixels[i + 2] = byte
                pixels[i + 3] = byte
            }
        }
        let image = CGDataProvider(data: Data(pixels) as CFData).flatMap {
            CGImage(width: width, height: height, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: 4 * width,
                    space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.premultipliedLast.rawValue),
                    provider: $0, decode: nil, shouldInterpolate: true, intent: .defaultIntent)
        }
        return Mask(image: image.map { UIImage(cgImage: $0, scale: scale, orientation: .up) } ?? UIImage(), size: box,
                    scale: scale, peak: peak)
    }
}

/// D-226 (L34, .drafts/d226/art.py section 48): Norse's two page glows, the Look Book's radial gradients (LB 220): a
/// colour at `alpha` at the centre (`centreX`, `centreY`, fractions of the page) of an ellipse `radiusX` of the page's
/// width by `radiusY` of its height, clear at `clearAt` of the radius. Still (no motion); drawn over `Tokens.bg` and under
/// the runes, each alpha times `Strength.of("norsePageGlow")`. Android's twin is `NorseGlow.SPECS`; its ThemeMotionTest
/// reads this table.
enum NorseGlow {
    struct Spec: Equatable {
        let hex: String
        let alpha: Double
        let radiusX: Double
        let radiusY: Double
        let centreX: Double
        let centreY: Double
        let clearAt: Double
    }

    static let specs: [Spec] = [
        Spec(hex: ArtDraw.runeGoldHex, alpha: 0.09, radiusX: 0.90, radiusY: 0.60, centreX: 0.5, centreY: 0.0, clearAt: 0.70),
        Spec(hex: ThemeArt.hex["norseSilver"]!, alpha: 0.07, radiusX: 1.20, radiusY: 0.80, centreX: 0.5, centreY: 1.20, clearAt: 0.60),
    ]
}

/// Vardr Labs' currency signs drifting across the hero (the Look Book's seeded field).
enum CurrencyField {
    struct Floater: Equatable {
        let glyph: String
        let bx, by, ax, ay, sx, sy, ph: Double
        let size: Int
        let rot: Double
        let cyan: Bool
        let depth: Double
    }
    struct Pose: Equatable { let x: Double; let y: Double; let rotation: Double; let alpha: Double; let size: Double }

    static let signs = ["$", "\u{20B9}", "\u{20AC}", "\u{00A3}", "\u{00A5}", "\u{20A9}", "\u{20BD}", "\u{0E3F}", "\u{20BA}", "\u{20A6}", "\u{20B1}",
                        "\u{20AA}", "\u{20AB}", "\u{20B4}", "\u{5143}", "R$", "kr", "\u{00A2}", "\u{20B8}", "A$", "C$", "z\u{0142}"]
    /// The majors: (bx, by, size, cyan).
    static let majors: [String: (Double, Double, Int, Bool)] = [
        "\u{20B9}": (0.80, 0.32, 40, true), "$": (0.62, 0.68, 30, false), "\u{20AC}": (0.90, 0.72, 28, false),
        "\u{00A3}": (0.70, 0.18, 24, false), "\u{00A5}": (0.94, 0.40, 24, false),
    ]
    /// The still frame's time (the Look Book's reduced-motion frame).
    static let still: Double = 4

    /// The first `n` draws of Park-Miller from seed 7.
    static func draws(_ n: Int) -> [Double] {
        var seed: Int64 = 7
        return (0..<n).map { _ in
            seed = (seed * 16807) % 2_147_483_647
            return Double(seed - 1) / 2_147_483_646
        }
    }

    static let floaters: [Floater] = {
        let r = draws(signs.count * 10)
        return signs.enumerated().map { i, g in
            let d = Array(r[(i * 10)..<(i * 10 + 10)])
            var f = Floater(glyph: g, bx: 0.06 + d[0] * 0.9, by: 0.1 + d[1] * 0.8, ax: 0.02 + d[2] * 0.05, ay: 0.03 + d[3] * 0.07,
                            sx: 0.15 + d[4] * 0.25, sy: 0.12 + d[5] * 0.22, ph: d[6] * 6.283, size: 16 + Int((d[7] * 26).rounded()),
                            rot: (d[8] - 0.5) * 0.5, cyan: i % 5 == 0, depth: 0.35 + d[9] * 0.65)
            if let m = majors[g] {
                f = Floater(glyph: g, bx: m.0, by: m.1, ax: 0.025, ay: 0.05, sx: f.sx, sy: f.sy, ph: f.ph, size: m.2,
                            rot: f.rot, cyan: m.3 || f.cyan, depth: 1)
            }
            return f
        }
    }()

    static func pose(_ f: Floater, _ t: Double) -> Pose {
        let x = f.bx + f.ax * sin(t * f.sx + f.ph)
        let y = f.by + f.ay * cos(t * f.sy + f.ph * 1.3)
        let calm = min(1, max(0.28, (x - 0.2) / 0.45))
        return Pose(x: x, y: y, rotation: f.rot + 0.12 * sin(t * 0.3 + f.ph), alpha: (0.16 + 0.5 * f.depth) * calm,
                    size: (Double(f.size) * (0.7 + 0.5 * f.depth)).rounded())
    }
}

/// The hex bolt turns 30 degrees while pressed (Vardr Labs only), never under Reduce Motion.
enum AddButtonMotion {
    static let turnDegrees: Double = 30
    /// The turn's own spring (the Look Book's `.45s cubic-bezier(.3,1.4,.5,1)`): response 0.45 s, damping 0.55.
    /// Android's twin is `spring(dampingRatio = 0.55f, stiffness = 195f)`, stiffness = (2 pi / 0.45) squared.
    static let turnResponse = 0.45
    static let turnDamping = 0.55

    static func turn(art: AddButtonArt, pressed: Bool, reduceMotion: Bool) -> Double {
        art == .bolt && pressed && !reduceMotion ? turnDegrees : 0
    }
}

/// D-221 (E4, L45): the settled celebration's burst (the Look Book's `celebrate`), a pure function of the time since it
/// started; .drafts/d221/motion.py part 5 ports it. Distances are the Look Book's px over its 280 px screen, scaled to
/// the page's width. The renderer (D-221 Task 8) draws what `pose` returns; Android's ThemeMotionTest reads these values.
enum SettledBurst {
    /// From the origin (`originX`, `originY` of the page) in points, y down; scale and opacity of the particle.
    struct Pose: Equatable { let dx: Double; let dy: Double; let scale: Double; let opacity: Double }

    static let count = 26
    static let originX = 0.5
    static let originY = 0.46
    static let lbScreen = 280.0
    static let baseDistance = 70.0
    static let distanceStep = 18.0
    static let outward = 1.25
    static let drop = 20.0
    static let duration = 1.5
    static let durationStep = 0.12
    static let peakAt = 0.55
    static let startScale = 0.4
    static let endScale = 0.8
    /// The Look Book's own 6.283, not 2 pi.
    static let angleStep = 6.283
    /// CSS `cubic-bezier(.2,.7,.3,1)`.
    static let ease: (Double, Double, Double, Double) = (0.2, 0.7, 0.3, 1.0)
    static let auroraDot = 8.0
    static let auroraGlow = 10.0
    static let norseRune = 22.0
    static let vardrSquare = 4.0

    /// Particle `i` flies for this long (seconds). (Named apart from the `duration` constant, which Android's parity
    /// test reads.)
    static func particleDuration(_ i: Int) -> Double { duration + Double(i % 4) * durationStep }

    /// The CSS cubic-bezier `ease` at progress `u` (D-224: through the shared solver, `Bezier.y`).
    static func eased(_ u: Double) -> Double { Bezier.y(u, ease) }

    /// Particle `i` at `elapsed` seconds on a page `width` points wide; nil once it has finished. The keyframes sit at
    /// 0, `peakAt` and 1 of the eased progress: out to its distance growing to full size and opacity, then a quarter
    /// further, `drop` lower, shrinking to `endScale` and fading out.
    static func pose(_ i: Int, elapsed: Double, width: Double) -> Pose? {
        let d = particleDuration(i)
        guard elapsed < d else { return nil }
        let p = eased(max(0, elapsed / d))
        let angle = Double(i) / Double(count) * angleStep
        let distance = (baseDistance + Double(i % 5) * distanceStep) / lbScreen * width
        let fall = drop / lbScreen * width
        let r: Double, lower: Double, scale: Double, opacity: Double
        if p <= peakAt {
            let f = p / peakAt
            (r, lower, scale, opacity) = (distance * f, 0, startScale + (1 - startScale) * f, f)
        } else {
            let f = (p - peakAt) / (1 - peakAt)
            (r, lower, scale, opacity) = (distance * (1 + (outward - 1) * f), fall * f, 1 - (1 - endScale) * f, 1 - f)
        }
        return Pose(dx: cos(angle) * r, dy: sin(angle) * r + lower, scale: scale, opacity: opacity)
    }
}

/// D-221 (L45): the celebration's timeline (seconds; `dimTo` the page content's opacity; `messageRise` points;
/// `messageTop` the words' centre as a fraction of the page's height).
enum CelebrationTiming {
    static let total = 3.6
    static let dimTo = 0.22
    static let dimIn = 0.3
    static let messageIn = 0.4
    static let messageRise = 10.0
    static let messageTop = 0.42
}

// MARK: - D-224 (E3): the done moments

/// D-224: the CSS cubic-bezier, one solver for every eased motion (.drafts/d224/motion.py `bezier`): x(s) = u solved by
/// bisection (48 halvings), then y(s). `p` is (x1, y1, x2, y2); y may overshoot (the check's pop).
enum Bezier {
    static func y(_ u: Double, _ p: (Double, Double, Double, Double)) -> Double {
        if u <= 0 { return 0 }
        if u >= 1 { return 1 }
        func coord(_ s: Double, _ a: Double, _ b: Double) -> Double {
            3 * a * s * (1 - s) * (1 - s) + 3 * b * s * s * (1 - s) + s * s * s
        }
        var (lo, hi) = (0.0, 1.0)
        for _ in 0..<48 {
            let mid = (lo + hi) / 2
            if coord(mid, p.0, p.2) < u { lo = mid } else { hi = mid }
        }
        return coord((lo + hi) / 2, p.1, p.3)
    }

    /// The eased progress of a segment that starts at `start` and lasts `duration`, clamped to 0...1 before easing.
    static func segment(_ elapsed: Double, start: Double, duration: Double, _ p: (Double, Double, Double, Double)) -> Double {
        y(min(max((elapsed - start) / duration, 0), 1), p)
    }
}

/// D-224 (L49): the big done check's draw, a pure function of the time since the moment started (.drafts/d224/motion.py
/// part 6, the Look Book's `.check` and `.runecircle`). The circle's trim runs from 12 o'clock clockwise, the tick's from
/// its first point; the dashes are the Look Book's (302 and 60 over lengths a little shorter, so each closes early). The
/// pop eases each half with the same curve (CSS applies the timing to each keyframe segment), so it overshoots.
enum CheckMotion {
    static let circleDraw = 0.55
    static let circleEase: (Double, Double, Double, Double) = (0.6, 0.0, 0.2, 1.0)
    static let circleDash = 302.0
    static let tickAt = 0.45
    static let tickDraw = 0.35
    static let tickEase: (Double, Double, Double, Double) = (0.3, 0.0, 0.2, 1.0)
    static let tickDash = 60.0
    static let popAt = 0.7
    static let popDuration = 0.5
    static let popScale = 1.08
    static let popEase: (Double, Double, Double, Double) = (0.3, 1.6, 0.5, 1.0)
    /// Seconds per turn of Norse's rune ring, clockwise, linear.
    static let runeTurn = 14.0
    /// The still frame (Reduce Motion or Less motion): everything drawn, the pop over, the ring a whole turn round.
    static let stillElapsed = 14.0
    /// D-239 review (I1): the moment the pop is over. A check that lands and then pauses (power saving stills Norse's
    /// ring) holds this pose, so the ring stops where it is instead of jumping back upright.
    static var landedElapsed: Double { popAt + popDuration }

    /// The circle's length in the check's box (radius `doneCircleRadius`).
    static var circleLength: Double { 2 * Double.pi * (ThemeArt.metrics["doneCircleRadius"] ?? 0) }
    /// The tick's length through `DoneCheck.tick`.
    static var tickLength: Double {
        zip(DoneCheck.tick, DoneCheck.tick.dropFirst()).reduce(0) { sum, pair in
            sum + hypot(pair.1.0 - pair.0.0, pair.1.1 - pair.0.1)
        }
    }

    /// (circle trim 0...1, tick trim 0...1, scale, the rune ring's degrees clockwise) at `elapsed` seconds.
    static func pose(_ elapsed: Double) -> (circle: Double, tick: Double, scale: Double, degrees: Double) {
        let circle = min(1, circleDash * Bezier.segment(elapsed, start: 0, duration: circleDraw, circleEase) / circleLength)
        let tick = min(1, tickDash * Bezier.segment(elapsed, start: tickAt, duration: tickDraw, tickEase) / tickLength)
        let half = popDuration / 2
        let scale: Double
        if elapsed <= popAt || elapsed >= popAt + popDuration {
            scale = 1
        } else if elapsed < popAt + half {
            scale = 1 + (popScale - 1) * Bezier.segment(elapsed, start: popAt, duration: half, popEase)
        } else {
            scale = popScale + (1 - popScale) * Bezier.segment(elapsed, start: popAt + half, duration: half, popEase)
        }
        let turned = (360 * elapsed / runeTurn).truncatingRemainder(dividingBy: 360)
        return (circle, tick, scale, turned < 0 ? turned + 360 : turned)
    }
}

/// D-224 (L50): the small done toast's motion (.drafts/d224/motion.py part 6): in over `fadeIn` (opacity 0 to 1, rising
/// `rise` points, eased by `ease`), held, out over the last `fadeOut` (opacity, linear), gone at `total`. Still (Reduce
/// Motion or Less motion; D-239: never power saving): shown whole for `total`, then gone. A new moment replaces it at once (no queue).
enum ToastMotion {
    static let fadeIn = 0.2
    static let fadeOut = 0.25
    static let total = 3.0
    static let rise = 10.0
    static let ease: (Double, Double, Double, Double) = (0.2, 0.7, 0.3, 1.0)

    /// (opacity, dy in points below the rest place), or nil before it starts and once it has gone. D-247: `lasting`, a
    /// toast's whole time (a toast that offers an action stays `DoneCenter.actionSeconds`); the fades are the same.
    static func pose(elapsed: Double, still: Bool, total lasting: Double = total) -> (opacity: Double, dy: Double)? {
        let total = lasting
        guard elapsed >= 0, elapsed < total else { return nil }
        if still { return (1, 0) }
        if elapsed < fadeIn {
            let p = Bezier.y(elapsed / fadeIn, ease)
            return (p, rise * (1 - p))
        }
        if elapsed > total - fadeOut { return ((total - elapsed) / fadeOut, 0) }
        return (1, 0)
    }
}

/// D-224 (Design 3): when a done moment's success haptic plays, in seconds after it is posted. A small moment at once;
/// a big one when the check lands (the pop's start), or at once when still.
enum DoneHapticTiming {
    static func delay(big: Bool, still: Bool) -> Double {
        guard big else { return 0 }
        return still ? 0 : CheckMotion.popAt
    }
}

/// D-224 (Design 3): a success haptic within `window` seconds of the previous one is skipped (a settle that also
/// completes the group would otherwise buzz twice).
enum HapticGate {
    static let window = 1.0

    static func allows(lastSuccess: Double?, now: Double) -> Bool {
        guard let lastSuccess else { return true }
        return now - lastSuccess >= window
    }
}

/// D-224: a moment's elapsed time on the art's clock: the time since it started while ticking (and finite), else the
/// still frame's own time (`CheckMotion.stillElapsed` for the check; the toast handles its still mode itself).
enum MomentClock {
    static func elapsed(tick: Bool, now: Double, startedAt: Double, still: Double) -> Double {
        let elapsed = now - startedAt
        return tick && elapsed.isFinite ? elapsed : still
    }
}

// MARK: - Task 3: the renderer

/// Low Power Mode, observed (the spec's still mode).
@Observable @MainActor
final class PowerState {
    static let shared = PowerState()
    var lowPower: Bool = ProcessInfo.processInfo.isLowPowerModeEnabled
    @ObservationIgnored private var token: NSObjectProtocol?

    init() {
        token = NotificationCenter.default.addObserver(forName: .NSProcessInfoPowerStateDidChange, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.lowPower = ProcessInfo.processInfo.isLowPowerModeEnabled }
        }
    }
}

extension MotionSetting {
    /// D-231 (decision 71): the motion input outside a view (a done moment posted from code): the phone's flag read
    /// now, or the switch. The one imperative read of the phone's setting in the app (ThemeMotionTests' guard).
    @MainActor
    static func reducedNow() -> Bool {
        reduced(system: UIAccessibility.isReduceMotionEnabled, lessMotion: AppearanceState.shared.lessMotion)
    }
}

private struct MotionReducedKey: EnvironmentKey { static let defaultValue = false }

extension EnvironmentValues {
    /// D-231 (decision 71): the app's one motion input, the phone's Reduce Motion or the person's Less motion, set at
    /// the root by `AppearanceApplier`. Every view that honours Reduce Motion reads this, never the phone's own value.
    var motionReduced: Bool {
        get { self[MotionReducedKey.self] }
        set { self[MotionReducedKey.self] = newValue }
    }
}

private struct ArtVisibleKey: EnvironmentKey { static let defaultValue = true }

extension EnvironmentValues {
    /// False for a tab kept alive but not shown (HomeShell's `tabPage`): its art does not tick.
    var artVisible: Bool {
        get { self[ArtVisibleKey.self] }
        set { self[ArtVisibleKey.self] = newValue }
    }
}

/// The art's timeline (P2, fix wave 3): every canvas in the window updates on ONE grid, the multiples of 1 / 30 s
/// counted from the reference date, so two arts on one screen (a page and its hero) redraw on the same frame and the
/// window renders 30 times a second. An `.animation(minimumInterval:)` schedule counts from the moment its own view
/// appeared, so two of them could fall on alternating frames (measured: BUILD-LOG D-214). Paused, it has no entries:
/// the canvas draws once and stays still. Android's twin is FrameGate's shared grid.
struct ArtSchedule: TimelineSchedule {
    let paused: Bool

    /// The grid's index of the first update at or after `date` (a whole number; the update is at index / fps).
    static func firstSlot(atOrAfter date: Date) -> Double {
        (date.timeIntervalSinceReferenceDate * MotionClock.fps).rounded(.up)
    }

    func entries(from startDate: Date, mode: TimelineScheduleMode) -> Entries {
        Entries(slot: Self.firstSlot(atOrAfter: startDate), paused: paused)
    }

    struct Entries: Sequence, IteratorProtocol {
        var slot: Double
        let paused: Bool

        mutating func next() -> Date? {
            guard !paused else { return nil }
            defer { slot += 1 }
            return Date(timeIntervalSinceReferenceDate: slot / MotionClock.fps)
        }
    }
}

/// One renderer for all moving art: a Canvas redrawn on the art's shared 30 fps grid (ArtSchedule), paused (drawing
/// the still frame) when shouldTick says so. Decorative: hidden from VoiceOver and from touches. `symbols` are views
/// the draw reuses by tag (P3, fix wave 3): SwiftUI renders each once and again only when it changes (its size, the
/// theme, the mode), so a frame draws them without laying out any text.
struct ArtCanvas<Symbols: View>: View {
    let still: Double
    /// D-239 (decision 137): a moment drawn on the art's canvas (the settle burst) ticks under power saving too.
    let moment: Bool
    let symbols: Symbols
    /// The draw at the engine time; its last argument says whether this is the still frame (D-268: Balance's star
    /// field, whose still is every star at its base, not the formula at any one time). Android's twin passes
    /// `!motion.tick` from the same MotionState its clock reads.
    let draw: (inout GraphicsContext, CGSize, Double, Bool) -> Void

    init(still: Double, moment: Bool = false, @ViewBuilder symbols: () -> Symbols,
         draw: @escaping (inout GraphicsContext, CGSize, Double) -> Void) {
        self.still = still
        self.moment = moment
        self.symbols = symbols()
        self.draw = { ctx, size, t, _ in draw(&ctx, size, t) }
    }

    /// D-268: a draw that also takes the still flag (true when the art does not tick: the designed still frame).
    init(still: Double, moment: Bool = false, @ViewBuilder symbols: () -> Symbols,
         drawStill: @escaping (inout GraphicsContext, CGSize, Double, Bool) -> Void) {
        self.still = still
        self.moment = moment
        self.symbols = symbols()
        self.draw = drawStill
    }

    @Environment(\.motionReduced) private var reduceMotion
    @Environment(\.scenePhase) private var phase
    @Environment(\.artVisible) private var visible
    @State private var onScreen = false

    /// The time the engine is handed: always finite (Curtains.pose traps on NaN or infinity). Paused draws the still
    /// frame; a clock that is not finite falls back to it too, and the still itself falls back to 0.
    static func seconds(tick: Bool, now: Double, still: Double) -> Double {
        let safeStill = still.isFinite ? still : 0
        return tick && now.isFinite ? now : safeStill
    }

    var body: some View {
        let active = phase == .active && visible && onScreen
        let tick = moment ? MotionClock.momentTicks(reduceMotion: reduceMotion, active: active)
            : MotionClock.shouldTick(reduceMotion: reduceMotion, lowPower: PowerState.shared.lowPower, active: active)
        TimelineView(ArtSchedule(paused: !tick)) { timeline in
            Canvas { ctx, size in
                draw(&ctx, size, Self.seconds(tick: tick, now: timeline.date.timeIntervalSinceReferenceDate, still: still), !tick)
            } symbols: {
                symbols
            }
        }
        .onAppear { onScreen = true }
        .onDisappear { onScreen = false }
        .accessibilityHidden(true)
        .allowsHitTesting(false)
    }
}

extension ArtCanvas where Symbols == EmptyView {
    init(still: Double, draw: @escaping (inout GraphicsContext, CGSize, Double) -> Void) {
        self.init(still: still, symbols: { EmptyView() }, draw: draw)
    }

    /// D-268: with the still flag (`drawStill`'s last argument).
    init(still: Double, drawStill: @escaping (inout GraphicsContext, CGSize, Double, Bool) -> Void) {
        self.init(still: still, symbols: { EmptyView() }, drawStill: drawStill)
    }
}

/// D-268 fix wave (decision 393, I3): the one conversion from an art blur's Gaussian standard deviation to SwiftUI's
/// blur radius. SwiftUI's blur filter of radius r draws a Gaussian of sigma 0.94 r (measured on iOS 27, BalanceSkyTests'
/// `testSwiftUIsBlurRadiusIsAGaussianSigma`: 0.943 at r 10, 0.946 at 16, 0.931 at 24, 0.942 at 6), so a sigma's radius is
/// sigma / 0.94. Every art blur goes through it (the curtains, Balance's scene). Android's twin: `ArtBlur.radiusPx`
/// (HWUI's sigma = 0.57735 r + 0.5 px, inverted).
enum ArtBlur {
    static let gain: CGFloat = 0.94

    static func radius(sigma: Double) -> CGFloat { CGFloat(sigma) / gain }
}

/// The drawing of each art layer, shared by the page grounds and the heroes.
enum ArtDraw {
    private static func color(_ s: Curtains.Stop) -> Color {
        Color(red: s.r / 255, green: s.g / 255, blue: s.b / 255).opacity(s.alpha)
    }

    /// The night sky or the dawn is the caller's; this draws the three curtains, then the stars (night) over them.
    static func curtains(_ ctx: inout GraphicsContext, _ size: CGSize, _ t: Double, night: Bool,
                         curtainStrength: Double, starStrength: Double) {
        // One blur for the three curtains (the twin of Android's one layer, one blur): they blend among themselves
        // inside the layer, and the layer lands on the ground source-over. Dithered, so the faint tails do not band.
        var outer = ctx
        // Decision 393 (I3): the Look Book's sigma through the one conversion (before: a radius of 9 / 14).
        outer.addFilter(.blur(radius: ArtBlur.radius(sigma: night ? Curtains.blurNight : Curtains.blurDawn), options: .dithersResult))
        outer.drawLayer { layer in
            for (i, spec) in Curtains.specs.enumerated() {
                let p = Curtains.pose(i, t)
                var c = layer
                c.blendMode = night ? .screen : .multiply
                c.opacity = (night ? spec.nightOpacity : spec.lightOpacity) * curtainStrength
                let w = size.width * p.width, h = size.height * p.height
                // The curtain's own transform: to its place, then the sway's scale and skew about its centre.
                c.translateBy(x: size.width * p.x + w / 2, y: size.height * p.y + h / 2)
                c.concatenate(CGAffineTransform(a: p.sx, b: 0, c: tan(p.skewDegrees * .pi / 180) * p.sx, d: p.sy, tx: 0, ty: 0))
                c.translateBy(x: -w / 2, y: -h / 2)
                let shading = GraphicsContext.Shading.linearGradient(
                    Gradient(stops: spec.stops.map { .init(color: color($0), location: $0.at) }),
                    startPoint: CGPoint(x: 0, y: 0), endPoint: CGPoint(x: 0, y: h))
                let shape = hem(w, h)
                // The streaks: the arched curtain at the pattern's base, then its bright bars, clipped to the arch too.
                var base = c
                base.opacity *= Curtains.streakBase
                base.fill(shape, with: shading)
                var bars = Path()
                var x: CGFloat = 0
                while x < w {
                    for bar in Curtains.streakBars { bars.addRect(CGRect(x: x + bar.x, y: 0, width: bar.width, height: h)) }
                    x += Curtains.streakPitch
                }
                var bright = c
                bright.opacity *= Curtains.streakBar
                bright.clip(to: bars)
                bright.fill(shape, with: shading)
            }
        }
        // D-226 (Q7 a, L33): the stars after the curtain layer, source-over on the unblurred context, so they shine
        // through the curtains as the Look Book's do (drawn first, the curtains' screen veiled them). Page and hero alike.
        if night && starStrength > 0 {
            for s in Stars.all {
                let r = CGFloat(s.radius)
                ctx.fill(Path(ellipseIn: CGRect(x: size.width * s.x - r, y: size.height * s.y - r, width: r * 2, height: r * 2)),
                         with: .color(.white.opacity(s.alpha * starStrength)))
            }
        }
    }

    /// A w x h curtain's arched outline (Curtains.hemCurves).
    static func hem(_ w: CGFloat, _ h: CGFloat) -> Path {
        var path = Path()
        path.move(to: .zero)
        path.addLine(to: CGPoint(x: w, y: 0))
        path.addLine(to: CGPoint(x: w, y: h * Curtains.hemTop))
        for k in Curtains.hemCurves(w, h) {
            path.addCurve(to: CGPoint(x: k[4], y: k[5]), control1: CGPoint(x: k[0], y: k[1]), control2: CGPoint(x: k[2], y: k[3]))
        }
        path.closeSubpath()
        return path
    }

    /// The rune colours: the Look Book's gold `#CDA750` and silver `#A9AEB6` (its `.runefall span` and `span.s`), made
    /// vibrant by D-242 (U24, the founder's "Vibrant"; .drafts/d214/motion.py GOLD, SILVER). The gold is the Norse accent.
    static let runeGoldHex = "#DFB043"
    static let runeSilverHex = "#B8C0CC"
    private static let runeGold = Color(UIColor(hex: runeGoldHex))
    private static let runeSilver = Color(UIColor(hex: runeSilverHex))

    /// Rune i as a symbol (tag i): its glyph at its size in its colour, none of which moves (P3: laid out once).
    static func runeSymbol(_ i: Int) -> some View {
        glyphSymbol(RuneDrift.still(i, in: .zero), tag: i)
    }

    /// D-243: a rune's glyph as a symbol (the page's and the hero's runes alike).
    private static func glyphSymbol(_ p: RuneDrift.Pose, tag: Int) -> some View {
        Text(verbatim: p.glyph).font(TypeRole.rune(p.size)).foregroundColor(p.silver ? runeSilver : runeGold).tag(tag)
    }

    /// D-243: symbol tags. Page runes are 0..<16 (D-214's), their glows (D-246; D-243's halos) `pageGlyphGlow + i`; the
    /// hero's runes `heroRune + i`, their glows `heroGlyphGlow + i`; the ᚠ `fehu`, its glow `fehuGlyphGlow`. Each ForEach
    /// of a canvas's symbols iterates its own tag range (its ids are the tags): two ForEach over the same ids trap in
    /// SwiftUI's CanvasSymbols (seen on launch).
    static let pageGlyphGlow = 100, heroRune = 200, heroGlyphGlow = 300, fehu = 400, fehuGlyphGlow = 401

    /// D-246: a glyph's glow as a symbol: `GlyphGlow`'s cached blurred mask of the glyph at its size, tinted `colour`. The
    /// draw sets its alpha and its pose (the glyph's own, so the glow turns with it).
    static func glowSymbol(_ glyph: String, size: CGFloat, colour: Color, tag: Int) -> some View {
        GlyphGlow.view(glyph, size: size, blur: RuneGlow.blur).foregroundColor(colour).tag(tag)
    }

    /// D-246: page rune i's glow, in its colour.
    static func runeGlowSymbol(_ i: Int) -> some View {
        let p = RuneDrift.still(i, in: .zero)
        return glowSymbol(p.glyph, size: p.size, colour: p.silver ? runeSilver : runeGold, tag: pageGlyphGlow + i)
    }

    /// D-243: the hero's rune i as a symbol, and (D-246) its glow.
    static func heroRuneSymbol(_ i: Int) -> some View {
        glyphSymbol(HeroRunes.still(i, in: .zero), tag: heroRune + i)
    }

    static func heroGlowSymbol(_ i: Int) -> some View {
        let p = HeroRunes.still(i, in: .zero)
        return glowSymbol(p.glyph, size: p.size, colour: p.silver ? runeSilver : runeGold, tag: heroGlyphGlow + i)
    }

    /// D-243: the hero's ᚠ as a symbol (D-226's watermark, in the accent at full strength: the draw sets its alpha), and
    /// (D-246) its glow, the ᚠ's own shape blurred, centred on its box as the ᚠ is.
    static func fehuSymbol() -> some View {
        Text(verbatim: Runes.balance)
            .font(TypeRole.rune(ThemeArt.m("heroWatermark")))
            .foregroundColor(Tokens.accent)
            .tag(fehu)
    }

    static func fehuGlowSymbol() -> some View {
        glowSymbol(Runes.balance, size: ThemeArt.m("heroWatermark"), colour: Tokens.accent, tag: fehuGlyphGlow)
    }

    /// Each rune is drawn from its symbol (`runeSymbol`), centred on its pose. D-243: at `RuneGlow.alphas`' core over its
    /// glow (D-246; the flare toward `RuneGlow.pageFlare`); still: the still pose at 0.10 x the strength, no flare, no glow.
    static func runes(_ ctx: inout GraphicsContext, _ size: CGSize, _ t: Double, still: Bool, strength: Double) {
        for i in 0..<RuneDrift.count {
            let p = still ? RuneDrift.still(i, in: size) : RuneDrift.pose(i, t, in: size)
            let a = RuneGlow.alphas(opacity: p.opacity, strength: strength, top: RuneGlow.pageFlare,
                                    flare: still ? 0 : RuneGlow.flare(i, t), glowTop: RuneGlow.pageGlow, still: still)
            glowingRune(&ctx, p, core: a.core, glow: a.glow, glyph: i, glowTag: pageGlyphGlow + i)
        }
    }

    /// D-243: the Norse hero's own runes (`HeroRunes`), drawn as the page's are, at `norseHeroRunes` toward
    /// `RuneGlow.heroFlare`, clipped to the inner frame's interior (inset `heroFrameInset` + 1, the frame's 1 pt line).
    static func heroRunes(_ ctx: inout GraphicsContext, _ size: CGSize, _ t: Double, still: Bool) {
        let inset = ThemeArt.m("heroFrameInset") + 1
        var inner = ctx
        inner.clip(to: Path(CGRect(origin: .zero, size: size).insetBy(dx: inset, dy: inset)))
        let strength = Strength.of("norseHeroRunes")
        for i in 0..<HeroRunes.count {
            let p = still ? HeroRunes.still(i, in: size) : HeroRunes.pose(i, t, in: size)
            let a = RuneGlow.alphas(opacity: p.opacity, strength: strength, top: RuneGlow.heroFlare,
                                    flare: still ? 0 : HeroRunes.flare(i, t), glowTop: RuneGlow.heroGlow, still: still)
            glowingRune(&inner, p, core: a.core, glow: a.glow, glyph: heroRune + i, glowTag: heroGlyphGlow + i)
        }
    }

    /// D-243: a rune at its pose: (D-246) its glow, the glyph's cached blurred mask at the same centre and turn, at
    /// `glow`, then its glyph at `core`.
    private static func glowingRune(_ ctx: inout GraphicsContext, _ p: RuneDrift.Pose, core: Double, glow: Double,
                                    glyph: Int, glowTag: Int) {
        guard core > 0, let symbol = ctx.resolveSymbol(id: glyph) else { return }
        var layer = ctx
        layer.translateBy(x: p.x, y: p.y)
        layer.rotate(by: .degrees(p.rotationDegrees))
        if glow > 0, let blurred = ctx.resolveSymbol(id: glowTag) {
            var under = layer
            under.opacity = glow
            under.draw(blurred, at: .zero)
        }
        layer.opacity = core
        layer.draw(symbol, at: .zero)
    }

    /// D-243: the hero's ᚠ where D-226's Text stood (its box's trailing edge `heroWatermarkTrailing` in, its top at
    /// `heroWatermarkTop`), at `WatermarkGlow.alpha` x `norseHero`, over its glow (D-246) while it glows. Still: 0.16, no
    /// glow (today's ᚠ).
    static func watermark(_ ctx: inout GraphicsContext, _ size: CGSize, _ t: Double, still: Bool) {
        guard let glyph = ctx.resolveSymbol(id: fehu) else { return }
        let strength = Strength.of("norseHero")
        // The box's origin on the device-pixel grid, as D-226's pixel-snapped Text stood (fix wave M1).
        let scale = max(ctx.environment.displayScale, 1)
        let left = ((size.width - ThemeArt.m("heroWatermarkTrailing") - glyph.size.width) * scale).rounded() / scale
        let top = (ThemeArt.m("heroWatermarkTop") * scale).rounded() / scale
        let centre = CGPoint(x: left + glyph.size.width / 2, y: top + glyph.size.height / 2)
        let glow = WatermarkGlow.glyphGlowAlpha(t, still: still) * strength
        if glow > 0, let blurred = ctx.resolveSymbol(id: fehuGlyphGlow) {
            var under = ctx
            under.opacity = glow
            under.draw(blurred, at: centre)
        }
        var layer = ctx
        layer.opacity = WatermarkGlow.alpha(t, still: still) * strength
        layer.draw(glyph, at: centre)
    }

    /// Sign i of the currency field as a symbol (tag i) for a hero `width` wide: its glyph at its size (the size never
    /// moves: CurrencyField.pose's size depends on the floater alone) in its colour (P3: laid out once per width).
    static func signSymbol(_ i: Int, width: CGFloat) -> some View {
        let f = CurrencyField.floaters[i]
        let points = CurrencyField.pose(f, CurrencyField.still).size * width / 560
        let font = Font(TypeRole.uiFont(TypeRole.plexMedium, size: points, weight: nil, tabular: false))
        return Text(verbatim: f.glyph).font(font).foregroundColor(f.cyan ? Tokens.ring : Tokens.accent).tag(i)
    }

    /// Each sign is drawn from its symbol (`signSymbol`), centred on its pose.
    static func signs(_ ctx: inout GraphicsContext, _ size: CGSize, _ t: Double, strength: Double) {
        for (i, f) in CurrencyField.floaters.enumerated() {
            let p = CurrencyField.pose(f, t)
            guard let sign = ctx.resolveSymbol(id: i) else { continue }
            var layer = ctx
            layer.opacity = p.alpha * strength
            layer.translateBy(x: size.width * p.x, y: size.height * p.y)
            layer.rotate(by: .radians(p.rotation))
            layer.draw(sign, at: .zero)
        }
    }
}

/// D-268 (decision 375): which sky an Aurora page draws: every page's own (`.page`: the curtains and the eight still
/// stars), or Balance's (`.balance`: the same curtains and the 150 twinkling stars of `BalanceScene.stars`,
/// `BalanceStars`). Norse and Vardr Labs draw their own ground either way. The twin of Android's `PageSky`.
enum PageSky {
    case page, balance

    /// Decision 393 (I1): the curtains' strength key for this sky: Balance's night has its own (`auroraBalanceCurtains`,
    /// matched to the approved prototype's top band); every other page and every dawn keeps the page strength. The twin
    /// of Android's `PageSky.curtainKey`.
    func curtainKey(dark: Bool) -> String {
        if !dark { return "auroraLightPageCurtains" }
        return self == .balance ? "auroraBalanceCurtains" : "auroraDarkPageCurtains"
    }
}

/// The page ground per theme: Aurora's dawn (light) or night (dark) with the curtains, Norse's rising runes,
/// Vardr Labs' still dot grid (D-213). D-268: `sky` is Balance's own sky in Aurora (`PageSky`).
struct PageArt: View {
    var sky: PageSky = .page
    /// Decision 393 (I2): the words' zones on Balance's sky, in the global space (`WordZonesKey`): the field shades its
    /// stars out of them.
    var zones: [CGRect] = []
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let theme = AppearanceState.shared.theme
        let dark = scheme == .dark
        // D-268 (decision 375): Balance's sky keeps the page's curtains and trades the eight still stars for its own field.
        let balance = sky == .balance
        Group {
            switch Ground.of(theme) {
            case .curtains:
                ZStack {
                    if dark { NightSky() } else { Dawn() }
                    GeometryReader { geo in
                        // Decision 393: the zones in this canvas's own frame (it bleeds under the bars).
                        let origin = geo.frame(in: .global).origin
                        let local = balance && dark ? zones.map { $0.offsetBy(dx: -origin.x, dy: -origin.y) } : []
                        ArtCanvas(still: Curtains.still) { ctx, size, t, still in
                            // Decision 393: Balance's night curtains at their own strength, every other page's at the page's.
                            ArtDraw.curtains(&ctx, size, t, night: dark, curtainStrength: Strength.of(sky.curtainKey(dark: dark)),
                                             starStrength: dark && !balance ? Strength.of("auroraDarkPageStars") : 0)
                            // D-268: Balance's star field over the curtains (night only), at the prototype's strength
                            // (decision 388: iOS's glass always blurs the art behind it), shaded out of the words' zones.
                            if balance && dark {
                                BalanceStars.draw(&ctx, size, t, still: still, strength: BalanceSky.starStrength, zones: local)
                                // D-272 (decision 411): the one soft fade from the sky's top, over the curtains and stars.
                                BalanceVeil.draw(&ctx, size, top: BalanceSky.veilTop(theme, dark: dark))
                            }
                        }
                    }
                }
            case .runes:
                ZStack {
                    Tokens.bg
                    NorseGlowView()
                    RuneLayer()
                }
            case .grid:
                ZStack { Tokens.bg; VardrGrid() }
            }
        }
        .ignoresSafeArea()
    }
}

/// Norse's runes: the Look Book's reduced-motion layout when the motion inputs are off. D-243: the page's sixteen
/// (`place: .page`, the default) or the Norse hero's seven and its ᚠ (`place: .hero`), each glowing; one read of power
/// saving for both.
struct RuneLayer: View {
    enum Place { case page, hero }

    var place: Place = .page
    @Environment(\.motionReduced) private var reduceMotion

    /// Still exactly when Reduce Motion or Low Power is on; when only the screen is inactive nothing is seen.
    static func isStill(reduceMotion: Bool, lowPower: Bool) -> Bool { reduceMotion || lowPower }

    var body: some View {
        let still = Self.isStill(reduceMotion: reduceMotion, lowPower: PowerState.shared.lowPower)
        switch place {
        case .page:
            ArtCanvas(still: 0, symbols: {
                ForEach(0..<RuneDrift.count, id: \.self) { ArtDraw.runeSymbol($0) }
                ForEach(ArtDraw.pageGlyphGlow..<ArtDraw.pageGlyphGlow + RuneDrift.count, id: \.self) { ArtDraw.runeGlowSymbol($0 - ArtDraw.pageGlyphGlow) }
            }) { ctx, size, t in
                ArtDraw.runes(&ctx, size, t, still: still, strength: Strength.of("norsePageRunes"))
            }
        case .hero:
            ArtCanvas(still: 0, symbols: {
                ForEach(ArtDraw.heroRune..<ArtDraw.heroRune + HeroRunes.count, id: \.self) { ArtDraw.heroRuneSymbol($0 - ArtDraw.heroRune) }
                ForEach(ArtDraw.heroGlyphGlow..<ArtDraw.heroGlyphGlow + HeroRunes.count, id: \.self) { ArtDraw.heroGlowSymbol($0 - ArtDraw.heroGlyphGlow) }
                ArtDraw.fehuSymbol()
                ArtDraw.fehuGlowSymbol()
            }) { ctx, size, t in
                ArtDraw.heroRunes(&ctx, size, t, still: still)
                ArtDraw.watermark(&ctx, size, t, still: still)
            }
        }
    }
}

/// D-243: a piece of art that turns (You's rune ring, `RingTurn`), on the art's clock: clockwise from upright each time
/// it starts ticking, upright while still (Reduce Motion, Less motion, power saving through `MotionClock.artTicks`, or
/// not on an active screen). Only the content turns (a rotation, no layout); decorative.
struct ArtTurn<Content: View>: View {
    let content: Content

    init(@ViewBuilder content: () -> Content) { self.content = content() }

    @Environment(\.motionReduced) private var reduceMotion
    @Environment(\.scenePhase) private var phase
    @Environment(\.artVisible) private var visible
    @State private var onScreen = false
    /// When this run of ticking began; nil while still.
    @State private var since: Double?

    var body: some View {
        let tick = MotionClock.artTicks(reduceMotion: reduceMotion, active: phase == .active && visible && onScreen)
        TimelineView(ArtSchedule(paused: !tick)) { timeline in
            let now = timeline.date.timeIntervalSinceReferenceDate
            content.rotationEffect(.degrees(RingTurn.degrees(
                MomentClock.elapsed(tick: tick, now: now, startedAt: since ?? now, still: RingTurn.still))))
        }
        .onChange(of: tick, initial: true) { _, ticking in since = ticking ? Date().timeIntervalSinceReferenceDate : nil }
        .onAppear { onScreen = true }
        .onDisappear { onScreen = false }
        .accessibilityHidden(true)
        .allowsHitTesting(false)
    }
}

/// D-226 (L34, .drafts/d226/art.py section 48): Norse's two page glows (`NorseGlow.specs`), still, over the page colour
/// and under the runes. Dawn's technique: the context scaled to the ellipse's radii, a UNIT radial gradient clear at the
/// table's stop, so the falloff is elliptical as the Look Book's `radial-gradient(<rx>% <ry>% at ...)`.
struct NorseGlowView: View {
    var body: some View {
        Canvas { ctx, size in
            let strength = Strength.of("norsePageGlow")
            for spec in NorseGlow.specs {
                let colour = Color(UIColor(hex: spec.hex))
                var g = ctx
                g.translateBy(x: size.width * spec.centreX, y: size.height * spec.centreY)
                g.scaleBy(x: size.width * spec.radiusX, y: size.height * spec.radiusY)
                g.fill(Path(CGRect(x: -spec.clearAt, y: -spec.clearAt, width: spec.clearAt * 2, height: spec.clearAt * 2)),
                       with: .radialGradient(Gradient(colors: [colour.opacity(spec.alpha * strength), colour.opacity(0)]),
                                             center: .zero, startRadius: 0, endRadius: spec.clearAt))
            }
        }
        .accessibilityHidden(true)
    }
}

struct NightSky: View {
    var body: some View {
        LinearGradient(stops: [.init(color: Color(UIColor(hex: "#03070D")), location: 0),
                               .init(color: Color(UIColor(hex: "#071321")), location: 0.55),
                               .init(color: Color(UIColor(hex: "#0A1B26")), location: 1)],
                       startPoint: .top, endPoint: .bottom)
    }
}

/// Aurora light's arctic dawn: a pale vertical wash with a glow rising from above the top edge. The glow is the Look
/// Book's `radial-gradient(ellipse 120% 60% at 50% -10%, #D2F0E5, transparent 70%)`, drawn in a Canvas by scaling the
/// context to the ellipse's radii (1.2 x width, 0.6 x height) and filling a UNIT radial gradient that reaches clear at
/// 0.70 of the radius, so the falloff is elliptical (a circular RadialGradient in a stretched frame would not be).
struct Dawn: View {
    var body: some View {
        Canvas { ctx, size in
            let wash = Gradient(stops: [.init(color: Color(UIColor(hex: "#E1F1EC")), location: 0),
                                        .init(color: Color(UIColor(hex: "#EEF5F3")), location: 0.55),
                                        .init(color: Color(UIColor(hex: "#EEF5F3")), location: 1)])
            ctx.fill(Path(CGRect(origin: .zero, size: size)),
                     with: .linearGradient(wash, startPoint: .zero, endPoint: CGPoint(x: 0, y: size.height)))
            let glow = Color(UIColor(hex: "#D2F0E5"))
            var g = ctx
            g.translateBy(x: size.width * 0.5, y: -size.height * 0.10)
            g.scaleBy(x: size.width * 1.20, y: size.height * 0.60)
            g.fill(Path(CGRect(x: -2, y: -2, width: 4, height: 4)),
                   with: .radialGradient(Gradient(colors: [glow, glow.opacity(0)]), center: .zero, startRadius: 0, endRadius: 0.70))
        }
        .accessibilityHidden(true)
    }
}

// MARK: - Task 5: the heroes

/// D-214: a hero's art per theme, drawn behind its content (the caller clips the art, not its content, to the hero's shape):
/// Aurora: the night sky with stars and curtains (always night, at the founder's full strength); Norse: the gradient,
/// its own rising runes and the glowing ᚠ watermark (D-243, `RuneLayer(place: .hero)`) and the inner frame; Vardr Labs:
/// the flat ground, the frame marks and the drifting currency signs.
struct HeroArt: View {
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let theme = AppearanceState.shared.theme
        let dark = scheme == .dark
        // Decoration as a whole: hidden from VoiceOver and from touches in every theme (the caller clips it).
        Group {
            switch theme {
            case .aurora:
                ZStack {
                    Tokens.heroGradient
                    ArtCanvas(still: Curtains.still) { ctx, size, t in
                        ArtDraw.curtains(&ctx, size, t, night: true, curtainStrength: Strength.of("auroraHeroCurtains"),
                                         starStrength: Strength.of("auroraHeroStars"))
                    }
                }
            case .norse:
                GeometryReader { geo in
                    // D-226 (L31, Q8 a): the Look Book's two stops at CSS 160 degrees for the hero's own size; the
                    // watermark and the inner frame at the art scale (art.py 46), from the table both phones read.
                    let ends = CssGradient.unitPoints(degrees: 160, width: geo.size.width, height: geo.size.height)
                    ZStack(alignment: .topTrailing) {
                        LinearGradient(colors: [Tokens.heroStart, Tokens.heroEnd], startPoint: ends.start, endPoint: ends.end)
                        // D-243: the hero's own rising runes and the glowing ᚠ (ArtDraw.heroRunes, ArtDraw.watermark: the
                        // ᚠ at heroWatermark, heroWatermarkTrailing in, its top at heroWatermarkTop, as D-226's Text).
                        RuneLayer(place: .hero)
                        Rectangle().strokeBorder(Tokens.accent.opacity(0.25 * Strength.of("norseHero")), lineWidth: 1)
                            .padding(ThemeArt.m("heroFrameInset"))
                        // D-226 fix wave (I1, decision 29): the edge on the notch's straight sides only, 1 pt inside and
                        // clipped, as a Norse card's and Android's `notchEdge`; the diagonals stay unlit.
                        NotchEdges(chamfer: ThemeArt.m("chamfer")).stroke(ThemeArt.norseEdge, lineWidth: 1).clipShape(ThemeArt.cardShape(.norse))
                    }
                    .frame(width: geo.size.width, height: geo.size.height)
                }
            case .vardr:
                ZStack {
                    Tokens.heroGradient
                    FrameMarks(inset: ThemeArt.m("frameInset"), length: ThemeArt.m("frameLength"))
                        .stroke(Tokens.textDim.opacity(Double(ThemeArt.m("frameAlpha"))), lineWidth: 1)
                    GeometryReader { geo in
                        let width = geo.size.width
                        ArtCanvas(still: CurrencyField.still, symbols: {
                            ForEach(CurrencyField.floaters.indices, id: \.self) { ArtDraw.signSymbol($0, width: width) }
                        }) { ctx, size, t in
                            ArtDraw.signs(&ctx, size, t, strength: Strength.of(dark ? "vardrDarkHeroSigns" : "vardrLightHeroSigns"))
                        }
                    }
                }
                .overlay(Rectangle().strokeBorder(Tokens.hairline, lineWidth: 1))
                .overlay { if !dark { Rectangle().strokeBorder(Tokens.accentSoft, lineWidth: 1).padding(1) } }
            }
        }
        .accessibilityHidden(true)
        .allowsHitTesting(false)
    }
}

// MARK: - D-221 Task 8: the settled burst

/// D-221 (L45): the settled celebration's particles (SettledBurst's poses), drawn by `CelebrationOverlay`'s ArtCanvas.
/// Android's twin is `ArtDraw.burst` in ThemeMotion.kt.
extension ArtDraw {
    /// Aurora's glow: `ring` at this alpha at the dot's centre, clear at its edge (Android's radial gradient).
    static let burstGlowAlpha = 0.55

    /// Norse's rune i of the Futhark as a symbol (tag i), at `norseRune` in `ring`: laid out once (P3), drawn by every
    /// particle that carries it.
    static func burstRuneSymbol(_ i: Int) -> some View {
        Text(verbatim: Runes.futhark[i]).font(TypeRole.rune(SettledBurst.norseRune)).foregroundColor(Tokens.ring).tag(i)
    }

    /// The symbols the burst draws: Norse's 24 runes; the dots and squares are paths.
    @ViewBuilder
    static func burstSymbols(_ theme: AppTheme) -> some View {
        if theme == .norse { ForEach(Runes.futhark.indices, id: \.self) { burstRuneSymbol($0) } }
    }

    /// The burst `elapsed` seconds after the play started: particle i from (originX, originY) of the page at its pose
    /// (offset, scale, opacity), in the theme's `ring`: Aurora a dot with a glow, Norse rune i % 24 of the Futhark,
    /// Vardr Labs a square. Nothing before the start (a paused canvas hands its still time, 0, so elapsed is far
    /// below 0), with a clock that is not finite, or once every particle has finished.
    static func burst(_ ctx: inout GraphicsContext, _ size: CGSize, _ elapsed: Double, theme: AppTheme) {
        guard elapsed.isFinite, elapsed >= 0 else { return }
        let origin = CGPoint(x: size.width * SettledBurst.originX, y: size.height * SettledBurst.originY)
        for i in 0..<SettledBurst.count {
            guard let p = SettledBurst.pose(i, elapsed: elapsed, width: Double(size.width)), p.opacity > 0 else { continue }
            let at = CGPoint(x: origin.x + p.dx, y: origin.y + p.dy)
            var layer = ctx
            layer.opacity = p.opacity
            switch theme {
            case .aurora: burstDot(&layer, at, p.scale)
            case .norse: burstRune(&layer, i, at, p.scale)
            case .vardr: burstSquare(&layer, at, p.scale)
            }
        }
    }

    /// Aurora's particle: a dot of `auroraDot` with a glow `auroraGlow` beyond it, both scaled with the particle.
    private static func burstDot(_ ctx: inout GraphicsContext, _ at: CGPoint, _ scale: Double) {
        let dot = SettledBurst.auroraDot / 2 * scale
        let glow = dot + SettledBurst.auroraGlow * scale
        ctx.fill(Path(ellipseIn: CGRect(x: at.x - glow, y: at.y - glow, width: glow * 2, height: glow * 2)),
                 with: .radialGradient(Gradient(colors: [Tokens.ring.opacity(burstGlowAlpha), Tokens.ring.opacity(0)]),
                                       center: at, startRadius: 0, endRadius: glow))
        ctx.fill(Path(ellipseIn: CGRect(x: at.x - dot, y: at.y - dot, width: dot * 2, height: dot * 2)), with: .color(Tokens.ring))
    }

    /// Norse's particle: its rune's symbol, centred on its place and scaled about its centre.
    private static func burstRune(_ ctx: inout GraphicsContext, _ i: Int, _ at: CGPoint, _ scale: Double) {
        guard let glyph = ctx.resolveSymbol(id: i % Runes.futhark.count) else { return }
        ctx.translateBy(x: at.x, y: at.y)
        ctx.scaleBy(x: scale, y: scale)
        ctx.draw(glyph, at: .zero)
    }

    /// Vardr Labs' particle: a square of `vardrSquare`, scaled with the particle.
    private static func burstSquare(_ ctx: inout GraphicsContext, _ at: CGPoint, _ scale: Double) {
        let side = SettledBurst.vardrSquare * scale
        ctx.fill(Path(CGRect(x: at.x - side / 2, y: at.y - side / 2, width: side, height: side)), with: .color(Tokens.ring))
    }
}

// MARK: - D-250 (decision 194): the change motion

/// D-250 (decision 194, the fluidity sweep): how a UI CHANGE moves: a row in or out, a line appearing, an amount or a
/// count changing, a pill sliding, a button brightening, a meter or the ring filling, the theme changing. Every value
/// POINTS at one that already exists (the audit, `.drafts/d249/audit.md` section 0), so nothing is invented. Android's
/// twin is `ChangeMotion` in ThemeMotion.kt (its parity test reads this table). These are changes, not art: Reduce
/// Motion and Less motion (the door, `\.motionReduced`) cut them; power saving never stills them (D-239: only the art
/// reads it), as it never stills a moment.
enum ChangeMotion {
    /// Rows in and out, a pill sliding, a button brightening, a state swapping: the switch thumb's travel, easeInOut.
    static let change = Double(ThemeArt.m("switchTravel"))
    /// An amount or a count rolling, a line rising in: the toast's way in, on the toast's ease.
    static let number = ToastMotion.fadeIn
    static let numberEase = ToastMotion.ease
    /// How far a line rises as it appears (Reveal): the toast's rise, in points.
    static let rise = ToastMotion.rise
    /// A page: Android's pushed window (the one page number that exists). iOS's own pushes and sheets slide by
    /// themselves; the welcome's steps cross over in it.
    static let page = 0.25
    /// The settled meter and You's ring: the welcome's progress sweep, on its own ease (`WelcomeProgress.eased`).
    static let fill = WelcomeProgress.sweepSeconds
    /// A crossfade of the whole window (the person's theme or mode change): Android's bar fade, tween(150).
    static let fade = 0.15

    enum Kind: CaseIterable {
        case change, number, page, fill, fade
    }

    static func seconds(_ kind: Kind) -> Double {
        switch kind {
        case .change: change
        case .number: number
        case .page: page
        case .fill: fill
        case .fade: fade
        }
    }

    /// The animation of `kind`; nil (a cut) when motion is reduced. Never reads power saving.
    static func animation(_ kind: Kind, reduced: Bool) -> Animation? {
        guard !reduced else { return nil }
        switch kind {
        case .change, .page, .fade:
            return .easeInOut(duration: seconds(kind))
        case .number:
            return .timingCurve(numberEase.0, numberEase.1, numberEase.2, numberEase.3, duration: number)
        case .fill:
            return Animation(FillCurve(duration: fill))
        }
    }
}

/// D-250: the fill's curve, `WelcomeProgress.eased` over `duration`, so the settled meter and You's ring sweep exactly
/// as the welcome's progress line does (decision 192 ties them).
struct FillCurve: CustomAnimation {
    let duration: Double

    /// The share of the change done `time` seconds in (0 at the start, 1 from `duration` on).
    static func share(_ time: Double, duration: Double) -> Double { WelcomeProgress.eased(time / duration) }

    func animate<V: VectorArithmetic>(value: V, time: TimeInterval, context: inout AnimationContext<V>) -> V? {
        guard time < duration else { return nil }
        return value.scaled(by: Self.share(time, duration: duration))
    }
}

/// D-250: rows in and out (they fade, the rows below close the gap), a selection pill sliding, a button brightening, a
/// state swapping in place: everything inside that changes when `value` changes moves over `ChangeMotion.change`. Hang it
/// on the smallest stable container that holds the change (a card's stack, the form's stack), never on a ScrollView or
/// a page (CLAUDE.md 10.1). Rows need STABLE ids (never `\.offset`). Reduced: a cut.
struct RowsMotion<Value: Equatable>: ViewModifier {
    let value: Value
    @Environment(\.motionReduced) private var reduceMotion

    func body(content: Content) -> some View {
        content.animation(ChangeMotion.animation(.change, reduced: reduceMotion), value: value)
    }
}

/// D-250: a line appearing (an error, a confirmation, a caption): it rises `ChangeMotion.rise` and fades in over the
/// toast's way in (`ChangeMotion.number`, the toast's ease) and leaves at once (`AnyTransition.reveal`). `value` is what
/// says whether the line shows. Reduced: a cut.
struct Reveal<Value: Equatable>: ViewModifier {
    let value: Value
    @Environment(\.motionReduced) private var reduceMotion

    func body(content: Content) -> some View {
        content.animation(ChangeMotion.animation(.number, reduced: reduceMotion), value: value)
    }
}

extension AnyTransition {
    /// D-250: a card that is done (a settled payment) slides out to the trailing edge as it fades, so it does not sit
    /// under the cards closing the gap; it comes back (an Undo) by fading in. Inert by itself, as `reveal`.
    static var cardLeaves: AnyTransition {
        .asymmetric(insertion: .opacity, removal: .move(edge: .trailing).combined(with: .opacity))
    }

    /// D-250: a revealed line's way in (rising from `ChangeMotion.rise` below, fading in) and out (at once). Inert by
    /// itself: it moves only inside a `Reveal` (or `RowsMotion`) change, so the door decides.
    static var reveal: AnyTransition {
        .asymmetric(insertion: .opacity.combined(with: .offset(y: ChangeMotion.rise)), removal: .identity)
    }
}

/// D-250: an amount or a count that changes rolls, digit by digit (`numericText`), counting down when it falls, over
/// `ChangeMotion.number` on the toast's ease. `value` is core's integer behind the words (minor units, a count, basis
/// points): never a Double made from money (ADR-0002); the words themselves stay core's string. Reduced: a cut.
struct MoneyChange: ViewModifier {
    let value: Int64
    @Environment(\.motionReduced) private var reduceMotion
    /// The value shown before this change: read in the change's own update, so the roll knows its direction.
    @State private var last: Int64?
    /// D-250 fix wave (M11): the direction of the last change, kept for the passes after it (once `last` has caught up),
    /// so a fall keeps counting down until it lands.
    @State private var down = false

    /// Down when the new value is below the one shown (the first value counts up).
    static func countsDown(from last: Int64?, to value: Int64) -> Bool { value < (last ?? value) }

    /// D-250 fix wave (M11): the direction a body pass draws: from the value shown while the change is new, else the
    /// direction that change took (`down`), never "up" just because `last` already holds the new value.
    static func direction(last: Int64?, value: Int64, down: Bool) -> Bool {
        value != last ? countsDown(from: last, to: value) : down
    }

    func body(content: Content) -> some View {
        content
            .contentTransition(reduceMotion ? .identity : .numericText(countsDown: Self.direction(last: last, value: value, down: down)))
            .animation(ChangeMotion.animation(.number, reduced: reduceMotion), value: value)
            .onAppear { last = value }
            .onChange(of: value) { old, new in
                down = Self.countsDown(from: old, to: new)
                last = new
            }
    }
}

/// D-250: a meter or You's ring filling: from what was shown to what is now over `ChangeMotion.fill` on the welcome's
/// sweep (`FillCurve`). The drawing must be `Animatable` in its share (`SettledMeter`, `CompletionRing`, `RuneRing`), so
/// it is drawn at every share between. `value` nil means not read yet: the first value lands at once (no sweep from
/// empty on every visit). A moment's rule: reduced, a cut; power saving plays.
struct FillMotion: ViewModifier {
    let value: Double?
    @Environment(\.motionReduced) private var reduceMotion
    /// The value shown before this change (nil: none yet).
    @State private var seen: Double?

    /// It sweeps only from a value already shown, and only with motion.
    static func sweeps(reduced: Bool, seen: Double?) -> Bool { !reduced && seen != nil }

    func body(content: Content) -> some View {
        content
            .animation(ChangeMotion.animation(.fill, reduced: !Self.sweeps(reduced: reduceMotion, seen: seen)), value: value)
            .onAppear { seen = value }
            .onChange(of: value) { _, new in seen = new }
    }
}

extension View {
    /// D-250: see `RowsMotion`.
    func rowsMotion<Value: Equatable>(_ value: Value) -> some View { modifier(RowsMotion(value: value)) }
    /// D-250: see `Reveal`; the line itself takes `.transition(.reveal)`.
    func reveals<Value: Equatable>(_ value: Value) -> some View { modifier(Reveal(value: value)) }
    /// D-250: see `MoneyChange`.
    func moneyChange(_ value: Int64) -> some View { modifier(MoneyChange(value: value)) }
    /// D-250: see `FillMotion`.
    func fillMotion(_ value: Double?) -> some View { modifier(FillMotion(value: value)) }
}

/// D-250: the person's theme or mode change crossfades the whole window from a snapshot of the old look over
/// `ChangeMotion.fade`, instead of every colour and the art flipping in one frame. Only a change the person made (a
/// theme card, the mode control, the welcome's look): never at launch, never sync applying another phone's setting
/// (D-244). Outside a view, the door is `MotionSetting.reducedNow()`: reduced, a cut. Power saving never stills it.
/// The snapshot takes no touches and is gone when the fade ends.
@MainActor
enum ThemeCrossfade {
    /// Applies `change`, crossfading from the window as it looked before.
    static func change(_ change: () -> Void) {
        guard !MotionSetting.reducedNow(),
              let window = host(UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).flatMap(\.windows)),
              let snapshot = window.snapshotView(afterScreenUpdates: false)
        else {
            change()
            return
        }
        snapshot.isUserInteractionEnabled = false
        snapshot.frame = window.bounds
        window.addSubview(snapshot)
        change()
        UIView.animate(withDuration: ChangeMotion.fade, delay: 0, options: [.curveEaseInOut, .allowUserInteraction]) {
            snapshot.alpha = 0
        } completion: { _ in
            snapshot.removeFromSuperview()
        }
    }

    /// D-250 fix wave (M6): the window the picture is laid over: the app's own (the key one at the normal level), never
    /// the lock curtain's window, which sits above every presentation (`LockCurtainRules.level`) and may be key.
    static func host(_ windows: [UIWindow]) -> UIWindow? {
        windows.first { $0.isKeyWindow && hosts(level: $0.windowLevel) } ?? windows.first { !$0.isHidden && hosts(level: $0.windowLevel) }
    }

    /// Below the lock curtain's level: a picture of the ledger is never drawn over the lock.
    static func hosts(level: UIWindow.Level) -> Bool { level.rawValue < LockCurtainRules.level.rawValue }
}

/// D-250: rows that have no id of their own (Home's people: one per name and currency) keyed by what they show, each
/// repeat numbered, so every key is unique and a row keeps its key while the rows around it come and go.
enum MotionKeys {
    /// D-250 fix wave (M15): between a key and its repeat's number, a character no name holds (a person named "Sam#1"
    /// beside two "Sam"s made "Sam#1" twice). Android's `MotionKeys.SEPARATOR`.
    static let separator = "\u{1F}"

    static func unique(_ base: [String]) -> [String] {
        var seen: [String: Int] = [:]
        return base.map { key in
            let n = seen[key, default: 0]
            seen[key] = n + 1
            return n == 0 ? key : "\(key)\(separator)\(n)"
        }
    }
}
