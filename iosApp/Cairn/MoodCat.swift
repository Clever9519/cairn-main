import Combine
import Shared
import SwiftUI
import UIKit

/*
 * P33.22: the eight approved moods (docs/design/mascot-draft/moods-v3.html). The shapes and the movement are Android's
 * own (CatMoods.kt, through `IosCats`): nothing is drawn a second time here. It is not in Design/, whose files are also
 * compiled without the Kotlin framework (the board app).
 *
 * Decoration only: VoiceOver skips it. It stands still with Reduce Motion, off screen, asleep, and while the app is not
 * active; while it moves it is drawn about 30 times a second, from paths made once.
 */
struct MoodCat: View {
    let mood: CatMood
    /// False while the page it is on is not the one shown.
    private let active: Bool

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var onScreen = false
    @State private var appActive = true
    /// Time moved so far, and when the current stretch began: kept, so that Saved jumps only once.
    @State private var moved: TimeInterval = 0
    @State private var since: Date?

    /// Written out, since the private state above would make the free one private to this file.
    init(mood: CatMood, active: Bool = true) {
        self.mood = mood
        self.active = active
    }

    var body: some View {
        let pieces = CatPieces.of(mood)
        let moving = IosCats.shared.moves(mood: mood, reduceMotion: reduceMotion, onScreen: onScreen && active && appActive)
        TimelineView(.animation(minimumInterval: 1.0 / 30.0, paused: !moving)) { timeline in
            CatCanvas(pieces: pieces, frame: frame(at: timeline.date, moving: moving))
        }
        .aspectRatio(1, contentMode: .fit)
        .onAppear {
            onScreen = true
            appActive = UIApplication.shared.applicationState != .background
        }
        .onDisappear { onScreen = false }
        .onScrollVisibilityChange(threshold: 0.01) { onScreen = $0 }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.didBecomeActiveNotification)) { _ in appActive = true }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.willResignActiveNotification)) { _ in appActive = false }
        .onChange(of: moving, initial: true) { _, now in
            if now {
                since = Date()
            } else if let start = since {
                moved += Date().timeIntervalSince(start)
                since = nil
            }
        }
        .accessibilityHidden(true)
    }

    private func frame(at date: Date, moving: Bool) -> IosCatFrame {
        guard moving else { return IosCats.shared.still() }
        var time = moved
        if let start = since { time += max(0, date.timeIntervalSince(start)) }
        return IosCats.shared.frame(mood: mood, ms: Int64(time * 1000))
    }
}

/// One shape ready to draw.
private struct CatPiece {
    let path: Path
    let steps: [CatStepValue]
    let fill: GraphicsContext.Shading?
    let line: GraphicsContext.Shading?
    let style: StrokeStyle
}

/// `CatFlatMove`, as a value of Swift's own: the drawing asks for it many times in every frame.
private enum CatMove {
    case shift, turn, grow, tail, eyes, paw, jump, shadow, look

    init(_ move: CatFlatMove) {
        if move == CatFlatMove.shift {
            self = .shift
        } else if move == CatFlatMove.turn {
            self = .turn
        } else if move == CatFlatMove.grow {
            self = .grow
        } else if move == CatFlatMove.tail {
            self = .tail
        } else if move == CatFlatMove.eyes {
            self = .eyes
        } else if move == CatFlatMove.paw {
            self = .paw
        } else if move == CatFlatMove.jump {
            self = .jump
        } else if move == CatFlatMove.shadow {
            self = .shadow
        } else {
            self = .look
        }
    }
}

private struct CatStepValue {
    let move: CatMove
    let x: CGFloat
    let y: CGFloat
    let value: CGFloat
}

/// The moving parts of one frame.
private struct CatMotion {
    let blink: CGFloat
    let tail: Double
    let paw: Double
    let jump: CGFloat
    let shadow: CGFloat
    let lookTurn: Double
    let lookShift: CGFloat

    init(_ f: IosCatFrame) {
        blink = CGFloat(f.blink)
        tail = Double(f.tail)
        paw = Double(f.paw)
        jump = CGFloat(f.jump)
        shadow = CGFloat(f.shadow)
        lookTurn = Double(f.lookTurn)
        lookShift = CGFloat(f.lookShift)
    }
}

private struct CatCanvas: View {
    let pieces: [CatPiece]
    let frame: IosCatFrame

    var body: some View {
        let shown = pieces
        let motion = CatMotion(frame)
        Canvas { context, size in CatPainter.draw(shown, motion: motion, in: context, size: size) }
    }
}

/// No state: safe from any thread.
private enum CatPainter {
    static func draw(_ pieces: [CatPiece], motion: CatMotion, in context: GraphicsContext, size: CGSize) {
        let scale = min(size.width, size.height) / 100
        var base = context
        base.translateBy(x: (size.width - 100 * scale) / 2, y: (size.height - 100 * scale) / 2)
        base.scaleBy(x: scale, y: scale)
        for piece in pieces {
            var c = base
            for step in piece.steps { apply(step, motion: motion, to: &c) }
            if let fill = piece.fill { c.fill(piece.path, with: fill) }
            if let line = piece.line { c.stroke(piece.path, with: line, style: piece.style) }
        }
    }

    private static func apply(_ step: CatStepValue, motion: CatMotion, to c: inout GraphicsContext) {
        switch step.move {
        case .shift: c.translateBy(x: step.x, y: step.y)
        case .turn: turn(Double(step.value), step, &c)
        case .grow: c.scaleBy(x: step.value, y: step.value)
        case .tail: turn(motion.tail, step, &c)
        case .eyes: scale(x: 1, y: motion.blink, step, &c)
        case .paw: turn(motion.paw, step, &c)
        case .jump: c.translateBy(x: 0, y: motion.jump)
        case .shadow: scale(x: motion.shadow, y: 1, step, &c)
        case .look:
            c.translateBy(x: motion.lookShift, y: 0)
            turn(motion.lookTurn, step, &c)
        }
    }

    private static func turn(_ degrees: Double, _ step: CatStepValue, _ c: inout GraphicsContext) {
        c.translateBy(x: step.x, y: step.y)
        c.rotate(by: .degrees(degrees))
        c.translateBy(x: -step.x, y: -step.y)
    }

    private static func scale(x: CGFloat, y: CGFloat, _ step: CatStepValue, _ c: inout GraphicsContext) {
        c.translateBy(x: step.x, y: step.y)
        c.scaleBy(x: x, y: y)
        c.translateBy(x: -step.x, y: -step.y)
    }
}

/// Each mood's paths, made the first time it is shown.
@MainActor
private enum CatPieces {
    private static var made: [String: [CatPiece]] = [:]

    static func of(_ mood: CatMood) -> [CatPiece] {
        if let pieces = made[mood.name] { return pieces }
        let pieces = IosCats.shared.shapes(mood: mood).map { piece($0) }
        made[mood.name] = pieces
        return pieces
    }

    private static func piece(_ shape: CatFlatShape) -> CatPiece {
        let pen = shape.pen
        let style = StrokeStyle(
            lineWidth: CGFloat(pen?.width ?? 0),
            lineCap: pen?.roundCap == true ? .round : .butt,
            lineJoin: pen?.roundJoin == true ? .round : .miter,
            miterLimit: 4
        )
        let steps: [CatStepValue] = shape.steps.map { step in
            CatStepValue(move: CatMove(step.move), x: CGFloat(step.x), y: CGFloat(step.y), value: CGFloat(step.value))
        }
        return CatPiece(path: path(shape), steps: steps, fill: shape.fill.map { shading($0) }, line: pen.map { shading($0.paint) }, style: style)
    }

    private static func path(_ shape: CatFlatShape) -> Path {
        let box = CGRect(x: CGFloat(shape.x), y: CGFloat(shape.y), width: CGFloat(shape.width), height: CGFloat(shape.height))
        if shape.form == CatFlatForm.oval { return Path(ellipseIn: box) }
        if shape.form == CatFlatForm.roundBox {
            let corner = CGFloat(shape.corner)
            return Path(roundedRect: box, cornerSize: CGSize(width: corner, height: corner), style: .circular)
        }
        var p = Path()
        for command in shape.commands {
            let end = point(command.x, command.y)
            if command.op == CatFlatOp.move {
                p.move(to: end)
            } else if command.op == CatFlatOp.line {
                p.addLine(to: end)
            } else if command.op == CatFlatOp.quad {
                p.addQuadCurve(to: end, control: point(command.c1x, command.c1y))
            } else if command.op == CatFlatOp.cubic {
                p.addCurve(to: end, control1: point(command.c1x, command.c1y), control2: point(command.c2x, command.c2y))
            } else {
                p.closeSubpath()
            }
        }
        return p
    }

    private static func point(_ x: Float, _ y: Float) -> CGPoint { CGPoint(x: CGFloat(x), y: CGFloat(y)) }

    private static func shading(_ paint: CatFlatPaint) -> GraphicsContext.Shading {
        if paint.shade == CatFlatShade.disc {
            return .linearGradient(Palette.gradient, startPoint: point(paint.x0, paint.y0), endPoint: point(paint.x1, paint.y1))
        }
        if paint.shade == CatFlatShade.eye {
            return .radialGradient(Palette.eye, center: point(paint.x0, paint.y0), startRadius: 0, endRadius: CGFloat(paint.radius))
        }
        let color = Color(.sRGB, red: Double(paint.red), green: Double(paint.green), blue: Double(paint.blue), opacity: Double(paint.alpha))
        return .color(color)
    }
}
