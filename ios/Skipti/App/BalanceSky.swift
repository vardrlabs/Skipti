import SwiftUI

// D-268 (decisions 364, 374, 375, 388): the Balance tab's sky, its words' scrim and its end-of-page scene, drawn. The
// twin of Android's BalanceSky.kt. The values are the twin tables at the end of OverviewScreen.swift (`BalanceSky`,
// `BalanceHero`), which Android's BalanceSkyTest reads, and the generated `BalanceScene` (BalanceScene.swift): nothing
// here is a number of its own. No clock, no settings read and no animation of its own: the sky and the scene draw on
// `ArtCanvas` (ThemeMotion.swift), which alone reads Reduce Motion, Less motion and power saving and hands the draw its
// time and whether it is the still frame.

extension BalanceSky {
    /// Balance's own sky and scene are Aurora's alone; Norse and Vardr Labs keep their page art (decision 375).
    static func shows(_ theme: AppTheme) -> Bool { Ground.of(theme) == .curtains }

    /// The scrim's alpha for this theme and mode: Balance's sky only (Aurora); none at dawn (decision 388).
    static func scrimAlpha(_ theme: AppTheme, dark: Bool) -> Double {
        !shows(theme) ? 0 : (dark ? scrimAlphaDark : scrimAlphaLight)
    }

    /// Each ring's own alpha, outermost first, so that drawn one over another (source-over) the alpha inside ring k is
    /// `alpha` x smoothstep((k + 1) / rings): the core is exactly `alpha`. Android's `scrimRings`.
    static func scrimRings(_ alpha: Double, rings: Int = Int(scrimRings)) -> [Double] {
        var before = 0.0
        return (0..<rings).map { k in
            let u = Double(k + 1) / Double(rings)
            let c = alpha * u * u * (3 - 2 * u)
            defer { before = c }
            return 1 - (1 - c) / (1 - before)
        }
    }

    /// A star's alpha at engine time `t`: max(0, twinkle x fade) x `strength`; the still frame is every star at its base
    /// (the prototype's still), never the formula at any one time.
    static func starAlpha(_ s: BalanceScene.Star, _ t: Double, still: Bool, strength: Double = starStrength) -> Double {
        let tw = still ? BalanceScene.stillTwinkle(s) : BalanceScene.twinkle(s, at: t)
        return max(0, tw * BalanceScene.fade(s)) * strength
    }

    /// The star's cross flare alpha (each bar), at the same strength.
    static func flareAlpha(_ s: BalanceScene.Star, _ t: Double, still: Bool, strength: Double = starStrength) -> Double {
        let tw = still ? BalanceScene.stillTwinkle(s) : BalanceScene.twinkle(s, at: t)
        return BalanceScene.flare(s, twinkle: tw) * strength
    }

    /// The scene's box height for a box `width` points wide: `BalanceScene.height`, and taller on a screen wider than
    /// the viewBox's 392, in proportion, so the drawing is never cropped at its top (a crop there cuts the aurora's
    /// fade-in mid-ramp and leaves a seam against the sky); a narrower screen keeps 330 and crops the sides (`slice`).
    static func sceneHeight(width: CGFloat) -> CGFloat {
        CGFloat(BalanceScene.height) * max(1, width / CGFloat(BalanceScene.width))
    }

    /// The scene's viewBox to its box, `xMidYMax slice` (cover, anchored at the bottom centre): the scale in points per
    /// viewBox unit and the origin's offset.
    struct Fit: Equatable { let scale: CGFloat; let x: CGFloat; let y: CGFloat }

    static func fit(width: CGFloat, height: CGFloat) -> Fit {
        let s = max(width / CGFloat(BalanceScene.width), height / CGFloat(BalanceScene.height))
        return Fit(scale: s, x: (width - CGFloat(BalanceScene.width) * s) / 2, y: height - CGFloat(BalanceScene.height) * s)
    }

    /// What SwiftUI's `.blur(radius: r)` draws: a Gaussian whose standard deviation is this share of r (measured on iOS
    /// 27, BalanceSkyTests' `testSwiftUIsBlurRadiusIsAGaussianSigma`: 0.943 at r 10, 0.946 at 16, 0.931 at 24, 0.942 at
    /// 6). The radius is a sigma, drawn about 6% narrow; it is not Android's radius (sigma = 0.57735 r + 0.5).
    static let swiftUIBlurGain: CGFloat = 0.94

    /// A layer's blur radius for SwiftUI: the table's Gaussian standard deviation in viewBox units, scaled to points,
    /// over SwiftUI's measured gain, so the drawn sigma is the table's. Android turns the same sigma into its own blur
    /// radius (`blurRadiusPx`).
    static func blurRadius(_ sigma: Double, scale: CGFloat) -> CGFloat { CGFloat(sigma) * scale / swiftUIBlurGain }

    /// How far the scene's canvas reaches past its box on every side: three of the largest blur's sigmas, so a blur
    /// reads what the viewBox draws outside the box (SVG's filter region does; Android's offscreen margin, `blurMarginPx`).
    static func blurMargin(scale: CGFloat) -> CGFloat {
        ceil(3 * CGFloat(BalanceScene.layers.map(\.blur).max() ?? 0) * scale)
    }
}

/// D-268: Balance's star field drawn over the curtains (night only): each star a disc of its radius in points at its
/// place (fractions of the sky), `BalanceScene.starColour` at `BalanceSky.starAlpha`; a flaring star's two bars
/// (`flareLength` x radius by `flareThickness` points) over it. `still`: the base frame. Android's `BalanceStars`.
enum BalanceStars {
    static func draw(_ ctx: inout GraphicsContext, _ size: CGSize, _ t: Double, still: Bool, strength: Double) {
        let c = BalanceScene.starColour
        let colour = Color(.sRGB, red: Double(c.r) / 255, green: Double(c.g) / 255, blue: Double(c.b) / 255, opacity: 1)
        let thick = CGFloat(BalanceScene.flareThickness)
        for s in BalanceScene.stars {
            let a = BalanceSky.starAlpha(s, t, still: still, strength: strength)
            guard a > 0 else { continue }
            let x = size.width * s.x, y = size.height * s.y, r = CGFloat(s.radius)
            ctx.fill(Path(ellipseIn: CGRect(x: x - r, y: y - r, width: r * 2, height: r * 2)), with: .color(colour.opacity(min(a, 1))))
            let f = BalanceSky.flareAlpha(s, t, still: still, strength: strength)
            if f > 0 {
                let half = r * CGFloat(BalanceScene.flareLength) / 2
                let bar = GraphicsContext.Shading.color(colour.opacity(min(f, 1)))
                ctx.fill(Path(CGRect(x: x - half, y: y - thick / 2, width: half * 2, height: thick)), with: bar)
                ctx.fill(Path(CGRect(x: x - thick / 2, y: y - half, width: thick, height: half * 2)), with: bar)
            }
        }
    }
}

/// Decision 388: the soft, borderless scrim under Balance's page-ground words, part of their layout (it moves with
/// them): `Tokens.bg` at `BalanceSky.scrimAlpha`, its core `scrimPad` past the view's bounds, fading over `scrimFeather`
/// in `scrimRings` nested rounded rectangles. Nothing where the alpha is 0 (Norse, Vardr Labs, dawn). Decorative.
/// Android's `Modifier.skyScrim`.
struct SkyScrim: ViewModifier {
    @Environment(\.colorScheme) private var scheme

    func body(content: Content) -> some View {
        let alpha = BalanceSky.scrimAlpha(AppearanceState.shared.theme, dark: scheme == .dark)
        content.background {
            if alpha > 0 {
                let rings = BalanceSky.scrimRings(alpha)
                let reach = BalanceSky.scrimPad + BalanceSky.scrimFeather
                let colour = Tokens.bg
                Canvas { ctx, size in
                    let last = CGFloat(rings.count - 1)
                    for (k, a) in rings.enumerated() {
                        let out = BalanceSky.scrimFeather * (last - CGFloat(k)) / last
                        let grow = BalanceSky.scrimPad + out
                        let rect = CGRect(x: reach - grow, y: reach - grow,
                                          width: size.width - 2 * reach + 2 * grow, height: size.height - 2 * reach + 2 * grow)
                        ctx.fill(Path(roundedRect: rect, cornerRadius: BalanceSky.scrimCorner + out, style: .circular),
                                 with: .color(colour.opacity(a)))
                    }
                }
                .padding(-reach)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
            }
        }
    }
}

extension View {
    /// Decision 388: Balance's sky scrim behind this view's words (Aurora dark only).
    func skyScrim() -> some View { modifier(SkyScrim()) }
}

/// D-268 (decisions 364, 374): the end-of-page scene, Aurora only, the page's last child: the screen's full `width`
/// (the caller cancels the content's sides), `BalanceSky.sceneHeight` tall; the caller lets its last points run under
/// the tab bar. Decorative: hidden from VoiceOver and from touches (ArtCanvas). Drawn from the shared tables at the
/// art's time on the shared 30 fps grid; still at `BalanceScene.still` (the sparkler glowing, sparks mid-flight) under
/// Reduce Motion, Less motion and power saving. Android's `BalanceSceneView`.
struct BalanceSceneView: View {
    let width: CGFloat
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let height = BalanceSky.sceneHeight(width: width)
        let night = scheme == .dark
        // The canvas reaches `margin` past the box on every side so the blurred layers read what lies outside it; the
        // box clips the result (SVG's viewport).
        let margin = BalanceSky.blurMargin(scale: BalanceSky.fit(width: width, height: height).scale)
        ArtCanvas(still: BalanceScene.still) { ctx, size, t in
            ctx.translateBy(x: margin, y: margin)
            BalanceSceneDraw.draw(&ctx, CGSize(width: width, height: height), t, night: night, margin: margin)
        }
        .frame(width: width + 2 * margin, height: height + 2 * margin)
        .frame(width: width, height: height)
        .clipped()
    }
}

/// D-268: the scene at `t`, back to front, by the table's contract (BalanceScene.swift's header): each layer's shapes
/// (once, or once per pass, the pass's offset outermost and its tint for `.tint` paints, each pass one composited layer
/// at its opacity), each shape's anims outermost first; then the layer blurred, at its opacity, faded in from fadeFrom to
/// fadeTo, nothing below cut (each applied to the blurred layer, as SVG's mask does). Fill then stroke at the shape's
/// opacity each (the three filled-and-stroked shapes under 1 lie inside a one-colour silhouette). Strokes miter at 4
/// (SVG's limit; SwiftUI's default is 10). Android's `drawScene`.
enum BalanceSceneDraw {
    /// Every shape's path in viewBox units, parsed once (BalanceSceneTests proves every one parses).
    static let paths: [[Path]] = BalanceScene.layers.map { l in l.shapes.map { (try? SVGPath.parse($0.d)) ?? Path() } }

    static func colour(_ c: BalanceScene.Colour) -> Color {
        Color(.sRGB, red: Double(c.r) / 255, green: Double(c.g) / 255, blue: Double(c.b) / 255, opacity: Double(c.a) / 255)
    }

    /// A paint as a shading in viewBox units; `.none` is nil, and `.tint` is the pass's colour (nil outside a pass).
    static func shading(_ p: BalanceScene.Paint, night: Bool, tint: Color?) -> GraphicsContext.Shading? {
        switch p {
        case .none: return nil
        case .tint: return tint.map { .color($0) }
        case .solid(let n, let d): return .color(colour(night ? n : d))
        case .linear(let y0, let y1, let stops):
            return .linearGradient(Gradient(stops: stops.map { .init(color: colour(night ? $0.night : $0.dawn), location: $0.at) }),
                                   startPoint: CGPoint(x: 0, y: y0), endPoint: CGPoint(x: 0, y: y1))
        case .radial(let cx, let cy, let r, let stops):
            return .radialGradient(Gradient(stops: stops.map { .init(color: colour(night ? $0.night : $0.dawn), location: $0.at) }),
                                   center: CGPoint(x: cx, y: cy), startRadius: 0, endRadius: r)
        }
    }

    /// The whole scene in a box of `size` at the context's origin; `margin` is how far the canvas reaches past the box
    /// (the masks below cover it too).
    static func draw(_ ctx: inout GraphicsContext, _ size: CGSize, _ t: Double, night: Bool, margin: CGFloat) {
        let fit = BalanceSky.fit(width: size.width, height: size.height)
        // A rectangle over the whole canvas, margins included, for the masks.
        let all = CGRect(x: -margin, y: -margin, width: size.width + 2 * margin, height: size.height + 2 * margin)
        for (li, layer) in BalanceScene.layers.enumerated() {
            let alpha = night ? layer.night : layer.dawn
            guard alpha > 0 else { continue }
            let faded = layer.fadeTo > layer.fadeFrom
            let cut = layer.cut < BalanceScene.height
            let body: (inout GraphicsContext) -> Void = { c in
                c.translateBy(x: fit.x, y: fit.y)
                c.scaleBy(x: fit.scale, y: fit.scale)
                shapes(&c, li, layer, t, night: night)
            }
            if layer.blur <= 0 && alpha >= 1 && !faded && !cut {
                var c = ctx
                body(&c)
                continue
            }
            // A layer's (and its blur's, fade's and cut's) composite as one, at the layer's opacity.
            var composite = ctx
            composite.opacity = alpha
            composite.drawLayer { l in
                if layer.blur > 0 {
                    var blurred = l
                    blurred.addFilter(.blur(radius: BalanceSky.blurRadius(layer.blur, scale: fit.scale)))
                    blurred.drawLayer { inner in
                        var c = inner
                        body(&c)
                    }
                } else {
                    var c = l
                    body(&c)
                }
                if faded {
                    // The fade-in ramp: alpha 0 at fadeFrom to 1 at fadeTo and below (destination-in).
                    var mask = l
                    mask.blendMode = .destinationIn
                    mask.fill(Path(all), with: .linearGradient(
                        Gradient(colors: [.black.opacity(0), .black]),
                        startPoint: CGPoint(x: 0, y: fit.y + CGFloat(layer.fadeFrom) * fit.scale),
                        endPoint: CGPoint(x: 0, y: fit.y + CGFloat(layer.fadeTo) * fit.scale)))
                }
                if cut {
                    // Nothing below the cut (destination-out), after the blur, as SVG's mask region clips the hems.
                    let y = fit.y + CGFloat(layer.cut) * fit.scale
                    var mask = l
                    mask.blendMode = .destinationOut
                    mask.fill(Path(CGRect(x: all.minX, y: y, width: all.width, height: max(0, all.maxY - y))), with: .color(.black))
                }
            }
        }
    }

    private static func shapes(_ c: inout GraphicsContext, _ li: Int, _ layer: BalanceScene.Layer, _ t: Double, night: Bool) {
        if layer.passes.isEmpty {
            for si in layer.shapes.indices { shape(&c, layer.shapes[si], paths[li][si], tint: nil, t, night: night) }
            return
        }
        for pass in layer.passes {
            let a = night ? pass.night : pass.dawn
            guard a > 0 else { continue }
            let tint = colour(night ? pass.nightTint : pass.dawnTint)
            var p = c
            p.opacity = a
            p.drawLayer { pl in
                var q = pl
                q.translateBy(x: pass.dx, y: pass.dy)
                for si in layer.shapes.indices { shape(&q, layer.shapes[si], paths[li][si], tint: tint, t, night: night) }
            }
        }
    }

    private static func shape(_ c: inout GraphicsContext, _ shape: BalanceScene.Shape, _ path: Path, tint: Color?, _ t: Double,
                              night: Bool) {
        var alpha = night ? shape.night : shape.dawn
        var line: [Double]?
        let values = shape.anims.map { (BalanceScene.anims[$0], BalanceScene.value(BalanceScene.anims[$0], at: t)) }
        for (anim, v) in values {
            if anim.kind == .opacity { alpha *= v[0] }
            if anim.kind == .line { line = v }
        }
        guard alpha > 0 else { return }
        let fill = shading(shape.fill, night: night, tint: tint)
        let stroke = shading(shape.stroke, night: night, tint: tint)
        var s = c
        s.opacity *= alpha
        for (anim, v) in values {
            switch anim.kind {
            case .translate:
                s.translateBy(x: v[0], y: v[1])
            case .rotate:
                s.translateBy(x: anim.pivotX, y: anim.pivotY)
                s.rotate(by: .degrees(v[0]))
                s.translateBy(x: -anim.pivotX, y: -anim.pivotY)
            case .scale:
                s.translateBy(x: anim.pivotX, y: anim.pivotY)
                s.scaleBy(x: v[0], y: v[0])
                s.translateBy(x: -anim.pivotX, y: -anim.pivotY)
            case .opacity, .line:
                break
            }
        }
        let cap: CGLineCap = shape.cap == .round ? .round : .butt
        if let l = line {
            if let stroke {
                var segment = Path()
                segment.move(to: CGPoint(x: l[0], y: l[1]))
                segment.addLine(to: CGPoint(x: l[2], y: l[3]))
                s.stroke(segment, with: stroke, style: StrokeStyle(lineWidth: shape.width, lineCap: cap))
            }
        } else {
            if let fill { s.fill(path, with: fill) }
            if let stroke, shape.width > 0 {
                s.stroke(path, with: stroke, style: StrokeStyle(lineWidth: shape.width, lineCap: cap, lineJoin: .miter, miterLimit: 4))
            }
        }
    }
}
