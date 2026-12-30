import Shared
import SwiftUI
import UIKit

/*
 * P33.11: the live preview and what is drawn on it: the guide lines, the level, the timer's count, the focus ring with
 * its brightness line, and in Doc Scan the outline of the page the camera sees. Touches, as Android's: a tap focuses, a
 * hold locks focus and brightness, a pinch zooms, a drag up or down sets the brightness while the ring shows, and a
 * swipe sideways changes the mode. The preview view fills this box exactly, so shares of it are shares of the picture.
 */
struct CameraFinder: View {
    let box: CameraBox
    let size: CGSize
    @Binding var toast: String?

    @State private var mark: FocusMark?
    @State private var markTurn = 0
    @State private var touch = CameraTouch()
    @State private var pinched: CGFloat = 1
    @GestureState private var touching = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let _ = box.watch.tick
        let camera = box.camera
        ZStack {
            Color.black
            if let preview = camera.preview {
                PreviewHolder(preview: preview)
            }
            if camera.previewing && camera.kept < 1 { CutSides(kept: kept(camera)) }
            if camera.previewing && !camera.gridLines.isEmpty {
                GridLines(stops: camera.gridLines.map { $0.doubleValue }).frame(width: kept(camera).width, height: kept(camera).height)
            }
            // Build 22: Doc Scan's frame fades in with the picture, not after it.
            ZStack {
                if camera.scanning && camera.previewing {
                    ScanOverlay(box: box, size: size, toast: $toast).transition(.opacity)
                }
            }
            .animation(reduceMotion ? nil : .easeOut(duration: 0.25), value: camera.scanning && camera.previewing)
            LevelMark(box: box)
            if let mark { FocusRing(box: box, mark: mark, size: size) }
            if camera.countdown > 0 {
                Text("\(camera.countdown)").font(.system(size: 120, weight: .light)).foregroundStyle(.white)
                    .contentTransition(.numericText(countsDown: true))
                    .animation(.snappy, value: camera.countdown)
                    .accessibilityLabel("Photo in \(camera.countdown) seconds")
            }
        }
        .contentShape(.rect)
        .gesture(oneFinger(camera))
        .simultaneousGesture(pinch(camera))
        .onChange(of: touching) { _, now in
            // The system took the touch away (a call, the lock): nothing more comes of it.
            if !now { endTouch(camera, at: nil) }
        }
        .onChange(of: camera.focusLocked) { _, _ in fadeMarkLater(camera) }
        .onChange(of: camera.preview) { _, _ in mark = nil }
    }

    /// The part of the picture a photo keeps: all of it, or in 16:9 the middle of its shorter side.
    private func kept(_ camera: IosCamera) -> CGSize {
        let share: CGFloat = CGFloat(camera.kept)
        return size.width > size.height
            ? CGSize(width: size.width, height: size.height * share)
            : CGSize(width: size.width * share, height: size.height)
    }

    // MARK: - Touches

    private func oneFinger(_ camera: IosCamera) -> some Gesture {
        DragGesture(minimumDistance: 0)
            .updating($touching) { _, state, _ in state = true }
            .onChanged { value in
                if touch.kind == .none { beginTouch(camera, at: value.startLocation) }
                guard touch.kind == .waiting || touch.kind == .exposure else { return }
                let move = value.translation
                if touch.kind == .waiting, hypot(move.width, move.height) > 10 {
                    touch.hold?.cancel()
                    let bright = mark != nil && camera.canExpose && abs(move.height) > abs(move.width)
                    touch.kind = bright ? .exposure : .swipe
                    touch.exposure = camera.exposure
                    touch.from = move.height
                }
                if touch.kind == .exposure {
                    let before = camera.exposure
                    camera.dragExposure(start: touch.exposure, dy: Double(move.height - touch.from), length: 300)
                    // One tick as it reaches or passes the camera's own brightness.
                    let after = camera.exposure
                    if before != after, after == 0 || (before < 0) != (after < 0) { UISelectionFeedbackGenerator().selectionChanged() }
                }
            }
            .onEnded { value in endTouch(camera, at: value) }
    }

    private func pinch(_ camera: IosCamera) -> some Gesture {
        MagnifyGesture()
            .onChanged { value in
                touch.hold?.cancel()
                if touch.kind != .exposure { touch.kind = .pinch }
                guard touch.kind == .pinch, pinched > 0 else { return }
                camera.zoomBy(factor: Double(value.magnification / pinched))
                pinched = value.magnification
            }
            .onEnded { _ in
                pinched = 1
                // A finger still down does nothing more until it lifts.
                if touch.kind == .pinch { touch.kind = touching ? .held : .none }
            }
    }

    private func beginTouch(_ camera: IosCamera, at point: CGPoint) {
        touch = CameraTouch()
        touch.kind = .waiting
        touch.hold = Task {
            try? await Task.sleep(for: .milliseconds(500))
            guard !Task.isCancelled, touch.kind == .waiting else { return }
            touch.kind = .held
            if camera.lockFocusAt(x: share(point.x, size.width), y: share(point.y, size.height)) {
                UIImpactFeedbackGenerator(style: .light).impactOccurred()
                show(camera, at: point)
            }
        }
    }

    private func endTouch(_ camera: IosCamera, at value: DragGesture.Value?) {
        let was = touch.kind
        touch.hold?.cancel()
        touch = CameraTouch()
        switch was {
        case .waiting:
            guard let value else { return }
            let point = value.startLocation
            if camera.focusAt(x: share(point.x, size.width), y: share(point.y, size.height)) { show(camera, at: point) }
        case .swipe:
            guard let move = value?.translation, abs(move.width) > 48, abs(move.width) > 2 * abs(move.height) else { return }
            camera.stepModeBy(step: move.width < 0 ? 1 : -1)
        case .exposure:
            fadeMarkLater(camera)
        case .none, .held, .pinch:
            break
        }
    }

    private func share(_ value: CGFloat, _ whole: CGFloat) -> Double {
        whole > 0 ? Double(min(max(value / whole, 0), 1)) : 0.5
    }

    private func show(_ camera: IosCamera, at point: CGPoint) {
        mark = FocusMark(point: point, turn: markTurn)
        fadeMarkLater(camera)
    }

    /// The ring goes after three seconds without a touch, unless focus is locked.
    private func fadeMarkLater(_ camera: IosCamera) {
        markTurn += 1
        let turn = markTurn
        Task {
            try? await Task.sleep(for: .seconds(3))
            guard turn == markTurn, !camera.focusLocked, touch.kind != .exposure else { return }
            withAnimation(.easeOut(duration: 0.2)) { mark = nil }
        }
    }
}

/// What the finger on the preview is doing.
private struct CameraTouch {
    enum Kind { case none, waiting, held, swipe, exposure, pinch }
    var kind = Kind.none
    var hold: Task<Void, Never>?
    var exposure: Int32 = 0
    var from: CGFloat = 0
}

private struct FocusMark: Equatable {
    let point: CGPoint
    let turn: Int
}

/// Holds the engine's own preview view; a lens switch brings a new one.
private struct PreviewHolder: UIViewRepresentable {
    let preview: UIView

    func makeUIView(context: Context) -> UIView {
        let holder = UIView()
        holder.backgroundColor = .black
        holder.isUserInteractionEnabled = false
        return holder
    }

    func updateUIView(_ holder: UIView, context: Context) {
        guard preview.superview !== holder else { return }
        holder.subviews.forEach { $0.removeFromSuperview() }
        preview.frame = holder.bounds
        preview.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        holder.addSubview(preview)
    }
}

/// Dark over what a 16:9 photo leaves out; the picture itself keeps its place and its size.
private struct CutSides: View {
    let kept: CGSize

    var body: some View {
        Canvas { context, size in
            var outside = Path(CGRect(origin: .zero, size: size))
            outside.addRect(CGRect(x: (size.width - kept.width) / 2, y: (size.height - kept.height) / 2, width: kept.width, height: kept.height))
            context.fill(outside, with: .color(.black.opacity(0.65)), style: FillStyle(eoFill: true))
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

private struct GridLines: View {
    let stops: [Double]

    var body: some View {
        Canvas { context, size in
            var path = Path()
            for stop in stops {
                path.move(to: CGPoint(x: size.width * stop, y: 0))
                path.addLine(to: CGPoint(x: size.width * stop, y: size.height))
                path.move(to: CGPoint(x: 0, y: size.height * stop))
                path.addLine(to: CGPoint(x: size.width, y: size.height * stop))
            }
            context.stroke(path, with: .color(.white.opacity(0.45)), lineWidth: 0.7)
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

/// A ring with a line that stays with the horizon; Ember, with one tick, when the phone is straight.
private struct LevelMark: View {
    let box: CameraBox

    var body: some View {
        let _ = box.live.tick
        let camera = box.camera
        let straight = camera.levelDegrees == 0
        if camera.levelShown {
            VStack(spacing: 2) {
                ZStack {
                    Circle().strokeBorder(.white.opacity(0.6), lineWidth: 1).frame(width: 60, height: 60)
                    HStack {
                        Capsule().frame(width: 18, height: 1.5)
                        Spacer()
                        Capsule().frame(width: 18, height: 1.5)
                    }
                    .foregroundStyle(.white.opacity(0.6))
                    .frame(width: 120)
                    Capsule().fill(straight ? Palette.ember : .white.opacity(0.85))
                        .frame(width: 74, height: straight ? 3 : 2)
                        .rotationEffect(.degrees(straight ? 0 : camera.levelRoll))
                }
                .frame(width: 120, height: 64)
                Text("\(abs(Int(camera.levelDegrees)))°").font(.caption.monospacedDigit()).foregroundStyle(straight ? Palette.ember : .white.opacity(0.85))
            }
            .sensoryFeedback(.selection, trigger: straight) { _, now in now }
            .allowsHitTesting(false)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(straight ? "Level" : "Tilted \(abs(Int(camera.levelDegrees))) degrees")
        }
    }
}

/// The focus ring where the finger tapped, and beside it the brightness line with its knob.
private struct FocusRing: View {
    let box: CameraBox
    let mark: FocusMark
    let size: CGSize

    var body: some View {
        let _ = box.watch.tick
        let camera = box.camera
        let ring: CGFloat = 72, line: CGFloat = 120, gap: CGFloat = 56
        // Kept inside the picture; the line goes to the other side near the right edge.
        let edgeX: CGFloat = ring / 2 + 8, edgeY: CGFloat = line / 2 + 12
        let farX: CGFloat = max(edgeX, size.width - edgeX), farY: CGFloat = max(edgeY, size.height - edgeY)
        let x: CGFloat = min(max(mark.point.x, edgeX), farX)
        let y: CGFloat = min(max(mark.point.y, edgeY), farY)
        let fits: Bool = x + gap <= size.width - 24
        let lineX: CGFloat = fits ? x + gap : x - gap
        let knobY: CGFloat = (CGFloat(camera.exposureShare) - 0.5) * line
        ZStack {
            RoundedRectangle(cornerRadius: 18).strokeBorder(Palette.amber, lineWidth: 2)
                .frame(width: ring, height: ring)
                .position(x: x, y: y)
                .accessibilityHidden(true)
            if camera.canExpose {
                ZStack {
                    Capsule().fill(.white.opacity(0.6)).frame(width: 2, height: line)
                    Image(systemName: "sun.max.fill").font(.system(size: 17)).foregroundStyle(Palette.amber)
                        .offset(y: knobY)
                }
                .frame(width: 44, height: line + 20)
                .position(x: lineX, y: y)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("Brightness")
                .accessibilityValue(camera.exposureText)
                .accessibilityAdjustableAction { way in
                    switch way {
                    case .increment: camera.stepExposure(by: 1)
                    case .decrement: camera.stepExposure(by: -1)
                    @unknown default: break
                    }
                }
            }
        }
        .allowsHitTesting(false)
    }
}

/// Doc Scan over the preview: the live outline (or the corner marks, or the ID card's box), the pill, and the toast.
private struct ScanOverlay: View {
    let box: CameraBox
    let size: CGSize
    @Binding var toast: String?

    @State private var seen: Int32?
    @State private var added: Int32 = 0
    @State private var joining = false
    @State private var failedThen: Int32 = 0

    var body: some View {
        let _ = box.watch.tick
        let _ = box.scanLive.tick
        let scan = box.camera.scan
        let outline = scan.outline.map { CGPoint(x: $0.x * size.width, y: $0.y * size.height) }
        ZStack {
            if outline.count == 4 {
                PageOutline(points: outline)
            } else if scan.card > 0 {
                let width = size.width * 0.84
                RoundedRectangle(cornerRadius: 12).strokeBorder(.white.opacity(0.85), lineWidth: 3)
                    .frame(width: width, height: width / scan.cardRatio)
            } else {
                CornerMarks().padding(.horizontal, 12).padding(.top, 8).padding(.bottom, 68)
            }
            VStack {
                HStack(spacing: 8) {
                    Circle().fill(added > 0 || outline.count == 4 ? Palette.emberFill : .white.opacity(0.5)).frame(width: 8, height: 8)
                    Text(scan.hint(added: added, joining: joining)).font(.footnote.weight(.semibold)).foregroundStyle(.white).lineLimit(2)
                }
                .padding(.horizontal, 14).padding(.vertical, 8)
                .background(.black.opacity(0.7), in: .rect(cornerRadius: 20))
                .padding(.horizontal, 16).padding(.top, 18)
                .accessibilityElement(children: .combine)
                .accessibilityAddTraits(.updatesFrequently)
                Spacer()
                ToastLine(words: $toast).padding(.bottom, 74)
            }
        }
        .allowsHitTesting(false)
        .onAppear { if seen == nil { seen = scan.newestId } }
        .onChange(of: scan.newestId) { _, id in pageCame(scan, id) }
        .onChange(of: scan.card) { old, new in
            // The back was shot: both sides are being put on one page.
            if old == 2, new == 0, scan.arriving {
                joining = true
                failedThen = scan.failed
            }
        }
        .onChange(of: scan.arriving) { _, now in
            guard joining, !now else { return }
            joining = false
            toast = scan.cardJoinedToast(failed: scan.failed > failedThen)
        }
    }

    private func pageCame(_ scan: IosScan, _ id: Int32) {
        guard id > (seen ?? 0) else {
            seen = id
            return
        }
        seen = id
        added = scan.numberOf(id: id)
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        let shown = added
        Task {
            try? await Task.sleep(for: .milliseconds(1500))
            if added == shown { added = 0 }
        }
    }
}

/// The page the camera sees: an Ember line with a dot on each corner, the rest dimmed.
private struct PageOutline: View {
    let points: [CGPoint]

    var body: some View {
        Canvas { context, size in
            var page = Path()
            page.addLines(points)
            page.closeSubpath()
            var outside = Path(CGRect(origin: .zero, size: size))
            outside.addPath(page)
            context.fill(outside, with: .color(.black.opacity(0.5)), style: FillStyle(eoFill: true))
            context.stroke(page, with: .color(Palette.emberFill), style: StrokeStyle(lineWidth: 2, lineJoin: .round))
            for point in points {
                context.fill(Path(ellipseIn: CGRect(x: point.x - 3, y: point.y - 3, width: 6, height: 6)), with: .color(Palette.emberFill))
            }
        }
        .accessibilityHidden(true)
    }
}

/// Four corner marks: no page is seen yet.
private struct CornerMarks: View {
    var body: some View {
        Canvas { context, size in
            let arm: CGFloat = 34, round: CGFloat = 12
            let corners: [(CGFloat, CGFloat, CGFloat, CGFloat)] = [
                (0, 0, 1, 1), (size.width, 0, -1, 1), (0, size.height, 1, -1), (size.width, size.height, -1, -1),
            ]
            for (x, y, sx, sy) in corners {
                var path = Path()
                path.move(to: CGPoint(x: x, y: y + sy * arm))
                path.addLine(to: CGPoint(x: x, y: y + sy * round))
                path.addQuadCurve(to: CGPoint(x: x + sx * round, y: y), control: CGPoint(x: x, y: y))
                path.addLine(to: CGPoint(x: x + sx * arm, y: y))
                context.stroke(path, with: .color(.white.opacity(0.85)), style: StrokeStyle(lineWidth: 4, lineCap: .round))
            }
        }
        .padding(2)
        .accessibilityHidden(true)
    }
}

/// A short message that goes by itself after 2.4 seconds.
struct ToastLine: View {
    @Binding var words: String?

    var body: some View {
        Group {
            if let words {
                Text(words).modifier(CameraPill())
                    .task(id: words) {
                        try? await Task.sleep(for: .milliseconds(2400))
                        if !Task.isCancelled { self.words = nil }
                    }
            }
        }
        .onChange(of: words) { _, now in
            if let now { AccessibilityNotification.Announcement(now).post() }
        }
    }
}
