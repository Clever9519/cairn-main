import SwiftUI

// P33.8 foundation: Cairn's cat, from the same shapes as Android's Cat.kt (plan §4.2: "the same art, redrawn as SwiftUI
// shapes"). Unlock, the lock cover, empty pages and welcome use it. Decoration only: VoiceOver skips it.

enum CatPose: Equatable, Sendable {
    /// The face on its Ember disc. `covering` is only whether something is being typed, never what or how much
    /// (DESIGN.md principle 4): the paws go up over the eyes.
    case face(covering: Bool)
    /// Curled up asleep: empty pages and tabs with nothing yet.
    case asleep
}

struct Cat: View {
    let pose: CatPose
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let covering = pose == .face(covering: true)
        CatArt(pose: pose, lift: covering ? 1 : 0)
            .animation(reduceMotion ? nil : .spring(duration: 0.3, bounce: 0.25), value: covering)
            .accessibilityHidden(true)
    }
}

private struct CatArt: View, Animatable {
    let pose: CatPose
    var lift: Double
    nonisolated var animatableData: Double {
        get { lift }
        set { lift = newValue }
    }

    var body: some View {
        let shownPose = pose, shownLift = lift
        Canvas { context, size in CatDrawing.draw(pose: shownPose, lift: shownLift, in: context, size: size) }
    }
}

/// The drawing itself, in a 100 × 100 box (asleep: 120 × 84), scaled to fit. No state: safe from any thread.
enum CatDrawing {
    static func draw(pose: CatPose, lift: Double, in context: GraphicsContext, size: CGSize) {
        let box = pose == .asleep ? CGSize(width: 120, height: 84) : CGSize(width: 100, height: 100)
        let s = min(size.width / box.width, size.height / box.height)
        var c = context
        c.translateBy(x: (size.width - box.width * s) / 2, y: (size.height - box.height * s) / 2)
        c.scaleBy(x: s, y: s)
        if pose == .asleep { asleep(c) } else { face(c, lift: lift) }
    }

    private static func oval(_ x: Double, _ y: Double, _ w: Double, _ h: Double) -> Path {
        Path(ellipseIn: CGRect(x: x, y: y, width: w, height: h))
    }

    private static func dot(_ x: Double, _ y: Double, _ r: Double) -> Path { oval(x - r, y - r, r * 2, r * 2) }

    private static func placed(_ c: GraphicsContext, to: CGPoint, scale: Double, from: CGPoint) -> GraphicsContext {
        var p = c
        p.translateBy(x: to.x - from.x * scale, y: to.y - from.y * scale)
        p.scaleBy(x: scale, y: scale)
        return p
    }

    private static func head(_ c: GraphicsContext) {
        for ear in [CatShapes.leftEar, CatShapes.rightEar] {
            c.fill(ear, with: .color(Palette.fur))
            c.stroke(ear, with: .color(Palette.fur), style: StrokeStyle(lineWidth: 3, lineJoin: .round))
        }
        c.fill(oval(22, 33, 56, 48), with: .color(Palette.fur))
    }

    private static func face(_ c: GraphicsContext, lift: Double) {
        c.fill(dot(50, 50, 48), with: .linearGradient(Palette.gradient, startPoint: CGPoint(x: 2, y: 2), endPoint: CGPoint(x: 98, y: 98)))
        let h = placed(c, to: CGPoint(x: 50, y: 51), scale: 0.86, from: CGPoint(x: 50, y: 48))
        head(h)
        let up = min(max(lift, 0), 1)
        var eyes = h
        eyes.opacity = 1 - up
        for x in [40.0, 60.0] {
            eyes.fill(dot(x, 57, 7.6), with: .radialGradient(Palette.eye, center: CGPoint(x: x - 1.5, y: 54.7), startRadius: 0, endRadius: 11.4))
            eyes.fill(dot(x, 57.8, 3.5), with: .color(Palette.fur))
            eyes.fill(dot(x - 2.4, 54.2, 1.7), with: .color(.white))
        }
        guard up > 0 else { return }
        for x in [40.0, 60.0] {
            let y = 48 + (1 - lift) * 14
            var paw = h
            paw.opacity = up
            paw.fill(oval(x - 11, y, 22, 18), with: .color(Palette.fur))
            paw.opacity = 0.6 * up
            paw.stroke(oval(x - 11, y, 22, 18), with: .color(Palette.rim), lineWidth: 1.5)
            for toe in [-3.6, 3.6] {
                var line = Path()
                line.move(to: CGPoint(x: x + toe, y: y + 1.4))
                line.addLine(to: CGPoint(x: x + toe, y: y + 6))
                paw.stroke(line, with: .color(Palette.rim), style: StrokeStyle(lineWidth: 1.3, lineCap: .round))
            }
        }
    }

    private static func asleep(_ c: GraphicsContext) {
        var ground = c
        ground.opacity = 0.4
        ground.fill(oval(12, 75.5, 100, 9), with: .color(Palette.emberFill))
        c.stroke(CatShapes.sleepingTail, with: .color(Palette.fur), style: StrokeStyle(lineWidth: 6, lineCap: .round))
        c.fill(oval(32, 51, 68, 30), with: .color(Palette.fur))
        // The warm rim keeps black fur visible on a black page.
        var rim = c
        rim.opacity = 0.5
        rim.stroke(oval(32, 51, 68, 30), with: .color(Palette.rim), lineWidth: 0.8)
        let h = placed(c, to: CGPoint(x: 38, y: 54), scale: 0.5, from: CGPoint(x: 50, y: 57))
        var edge = h
        edge.opacity = 0.35
        edge.stroke(oval(22, 33, 56, 48), with: .color(Palette.rim), lineWidth: 4)
        head(h)
        h.stroke(CatShapes.closedEyes, with: .color(Palette.amber), style: StrokeStyle(lineWidth: 2.6, lineCap: .round))
        c.stroke(CatShapes.zees, with: .color(.secondary), style: StrokeStyle(lineWidth: 1.3, lineCap: .round, lineJoin: .round))
    }
}

/// The shapes, as SVG path data from Cat.kt and docs/brand/cairn/cairn-icon.svg.
enum CatShapes {
    static var leftEar: Path { path("M 27 47 L 28 19 Q 29 15 33 18 L 47 33 Z") }
    static var rightEar: Path { path("M 73 47 L 72 19 Q 71 15 67 18 L 53 33 Z") }
    static var closedEyes: Path { path("M 33 58 Q 40 63 47 58 M 53 58 Q 60 63 67 58") }
    static var sleepingTail: Path { path("M 96 66 Q 110 72 98 80 Q 80 84 58 80") }
    static var zees: Path { path("M 86.5 28.5 L 91.5 28.5 L 86.5 34 L 91.5 34 M 94.5 19.5 L 98 19.5 L 94.5 23.5 L 98 23.5") }

    /// Absolute M, L, Q and Z only, separated by spaces: all these shapes need. Only fixed text above reaches it.
    static func path(_ data: String) -> Path {
        var p = Path()
        var parts = data.split(separator: " ").map(String.init)[...]
        func number() -> Double { Double(parts.removeFirst()) ?? 0 }
        func point() -> CGPoint { let x = number(); return CGPoint(x: x, y: number()) }
        while let command = parts.popFirst() {
            switch command {
            case "M": p.move(to: point())
            case "L": p.addLine(to: point())
            case "Q": let control = point(); p.addQuadCurve(to: point(), control: control)
            default: p.closeSubpath()
            }
        }
        return p
    }
}
