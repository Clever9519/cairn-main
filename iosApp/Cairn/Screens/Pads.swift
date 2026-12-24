import Shared
import SwiftUI

/*
 * P33.9: the PIN pad and the pattern pad, drawn in SwiftUI on the shared `PinPadModel` and `PatternPadModel`
 * (shared/src/commonMain/.../firstrun/Pads.kt). Each key or dot goes to Kotlin at once; nothing here holds a digit or a
 * dot (Phase 33 plan §3.4). The keys have no look of their own while pressed (StillButtonStyle, plan §4.5), and the
 * layout is the approved unlock board's: round keys, Delete bottom left, OK bottom right.
 */

/// How many digits are in, as dots; never which. VoiceOver reads only the count.
struct PinDots: View {
    let count: Int
    let error: Bool
    var least = 6

    var body: some View {
        HStack(spacing: 16) {
            ForEach(0..<max(least, count), id: \.self) { i in
                Circle().strokeBorder(error ? Palette.rose : Color.primary, lineWidth: 1.5)
                    .background(Circle().fill(i < count ? AnyShapeStyle(error ? Palette.rose : Color.primary) : AnyShapeStyle(.clear)))
                    .frame(width: 13, height: 13)
            }
        }
        .frame(minHeight: 13)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(count == 1 ? String("1 digit entered") : String("\(count) digits entered")))
    }
}

/// P33.22: the circles while a new PIN is chosen: one for each digit, at least six, and a plus while more fit. One row
/// that shrinks to the width, also with sixteen on a narrow phone. VoiceOver reads only the count.
struct NewPinDots: View {
    let count: Int
    let circles: Int
    let plus: Bool
    let error: Bool
    @State private var width: CGFloat = 0

    var body: some View {
        let marks = circles + (plus ? 1 : 0)
        let full: CGFloat = CGFloat(marks) * 13 + CGFloat(max(0, marks - 1)) * 16
        let scale: CGFloat = width > 0 ? min(1, width / full) : 1
        Color.clear
            .frame(maxWidth: .infinity)
            .frame(height: 16)
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
            .overlay { row(dot: 13 * scale, gap: 16 * scale) }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text(count == 1 ? String("1 digit entered") : String("\(count) digits entered")))
    }

    private func row(dot: CGFloat, gap: CGFloat) -> some View {
        let ink: Color = error ? Palette.rose : Color.primary
        return HStack(spacing: gap) {
            ForEach(0..<circles, id: \.self) { i in
                Circle().strokeBorder(ink, lineWidth: 1.5)
                    .background(Circle().fill(i < count ? ink : Color.clear))
                    .frame(width: dot, height: dot)
            }
            if plus {
                Image(systemName: "plus")
                    .resizable()
                    .fontWeight(.semibold)
                    .foregroundStyle(error ? Palette.rose : Palette.muted)
                    .frame(width: dot, height: dot)
            }
        }
        .fixedSize()
    }
}

/// The ten digit keys, Delete and OK. `pad.order` says which digit sits in each place (shuffled when that is on).
struct PinPadView: View {
    let pad: PinPadModel
    /// The page's watch: read here so the keys follow Kotlin themselves (Delete, a shuffle), even when nothing the parent
    /// passes changes (build 10 on the iPhone 12: SwiftUI kept the old keys, as their inputs compared equal).
    let watch: KotlinWatch
    let okEnabled: Bool
    let enabled: Bool
    let key: CGFloat
    let onPress: (Int32) -> Void
    let onDelete: () -> Void
    let onOK: () -> Void

    var body: some View {
        let _ = watch.tick
        let order = pad.order.map { Int($0.intValue) }
        let typed = Int(pad.length)
        Grid(horizontalSpacing: key > 70 ? 24 : 20, verticalSpacing: key > 70 ? 14 : 9) {
            ForEach(0..<3, id: \.self) { row in
                GridRow {
                    ForEach(0..<3, id: \.self) { column in
                        let place = row * 3 + column
                        digit(order.count > place ? order[place] : place + 1, place: place)
                    }
                }
            }
            GridRow {
                Button(action: onDelete) {
                    Image(systemName: "delete.left").font(.title2).frame(width: key, height: key).contentShape(.circle)
                }
                .buttonStyle(StillButtonStyle())
                .accessibilityLabel("Delete")
                .opacity(typed > 0 && enabled ? 1 : 0.3)
                .disabled(typed == 0 || !enabled)
                digit(order.count > 9 ? order[9] : 0, place: 9)
                Button(action: onOK) {
                    Image(systemName: "checkmark").font(.title2.bold())
                        .foregroundStyle(okEnabled && enabled ? AnyShapeStyle(Palette.onEmber) : AnyShapeStyle(.tertiary))
                        .frame(width: key, height: key)
                        .background(okEnabled && enabled ? AnyShapeStyle(Palette.emberFill) : AnyShapeStyle(.clear), in: .circle)
                        .contentShape(.circle)
                }
                .buttonStyle(StillButtonStyle())
                .accessibilityLabel("OK")
                .disabled(!okEnabled || !enabled)
            }
        }
        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
    }

    private func digit(_ d: Int, place: Int) -> some View {
        Button { onPress(Int32(place)) } label: {
            Text(String(d)).font(.system(size: key > 70 ? 34 : 28))
                .frame(width: key, height: key)
                .background(Color(.secondarySystemFill), in: .circle)
                .contentShape(.circle)
        }
        .buttonStyle(StillButtonStyle())
        .disabled(!enabled)
        .opacity(enabled ? 1 : 0.4)
        .accessibilityLabel(String(d))
    }
}

/// The 3 × 3 pattern pad. The dot under the finger is found with the shared `PatternGrid` geometry, so it is the same
/// as Android's; a dot passed straight over is picked up by Kotlin (`PatternGrid.touch`).
struct PatternPadView: View {
    let pad: PatternPadModel
    /// The page's watch, read here for the same reason as `PinPadView.watch`.
    let watch: KotlinWatch
    let showTrail: Bool
    let enabled: Bool
    let onBegin: () -> Void
    let onTouch: (Int32) -> Void
    let onEnd: () -> Void
    /// A drawing that was cut short (a system alert, leaving the app) got no `onEnded`: the next touch wipes it first.
    let onCancel: () -> Void

    /// Where the finger is, only to draw the line to it and to find the dots passed over.
    @State private var finger: CGPoint?
    @State private var last: CGPoint?
    /// Where the drag being followed began: a new one, after a drag that was cut short, wipes the old first.
    @State private var started: CGPoint?

    var body: some View {
        let _ = watch.tick
        let length = Int(pad.length)
        let error = pad.showError
        let touching = pad.touching
        // Read here, not only inside the drawing: SwiftUI draws again for a state it has seen this view read.
        let at = finger
        GeometryReader { space in
            let side = min(space.size.width, space.size.height)
            let cell = side / 3
            let center = { (dot: Int) -> CGPoint in
                CGPoint(x: (CGFloat(dot % 3) + 0.5) * cell, y: (CGFloat(dot / 3) + 0.5) * cell)
            }
            // The dots are read only to draw the trail, and not at all when the trail is off (P33.9, approved spec).
            let trail = showTrail ? (0..<length).map { Int(pad.dotAt(position: Int32($0))) } : []
            // Plain values only go into the drawing (its closure may run apart from this view).
            let dots = (0..<9).map(center)
            let path = trail.map(center)
            let tip = touching ? at : nil
            let trailOn = showTrail
            let ink: Color = error ? Palette.rose : Palette.ember
            Canvas { context, _ in
                if trailOn, let first = path.first {
                    var line = Path()
                    line.move(to: first)
                    for point in path.dropFirst() { line.addLine(to: point) }
                    if let tip { line.addLine(to: tip) }
                    context.stroke(line, with: .color(ink.opacity(0.6)), style: StrokeStyle(lineWidth: 6, lineCap: .round, lineJoin: .round))
                }
                for dot in 0..<9 {
                    let on = trailOn && trail.contains(dot)
                    let c = dots[dot]
                    let r: CGFloat = on ? 11 : 7
                    context.fill(Path(ellipseIn: CGRect(x: c.x - r, y: c.y - r, width: r * 2, height: r * 2)),
                                 with: .color(on ? ink : Color.primary.opacity(0.55)))
                }
            }
            .frame(width: side, height: side)
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { value in
                        guard enabled else { return }
                        if finger == nil || started != value.startLocation {
                            // A drag cut short (an alert, leaving the app) never ended: wipe it, then begin.
                            if finger != nil { onCancel() }
                            started = value.startLocation
                            onBegin()
                            last = value.location
                        }
                        finger = value.location
                        hits(from: last ?? value.location, to: value.location, side: side)
                        last = value.location
                    }
                    .onEnded { _ in
                        guard finger != nil else { return }
                        finger = nil
                        last = nil
                        started = nil
                        onEnd()
                    }
            )
        }
        .aspectRatio(1, contentMode: .fit)
        .opacity(enabled ? 1 : 0.4)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Pattern pad")
        .accessibilityValue(Text(length == 1 ? String("1 dot") : String("\(length) dots")))
    }

    /// Every dot on the straight way from `from` to `to`, a tenth of a cell at a time, as Android's pad does.
    private func hits(from: CGPoint, to: CGPoint, side: CGFloat) {
        guard side > 1 else { return }
        let dx = to.x - from.x, dy = to.y - from.y
        let step = side / 3 * 0.1
        let steps = max(1, Int((dx * dx + dy * dy).squareRoot() / step))
        for i in 0...steps {
            let t = CGFloat(i) / CGFloat(steps)
            let dot = PatternGrid.shared.hit(x: Float(from.x + dx * t), y: Float(from.y + dy * t), side: Float(side))
            if dot >= 0 { onTouch(dot) }
        }
    }
}
