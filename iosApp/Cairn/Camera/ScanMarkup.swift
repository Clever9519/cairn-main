import Shared
import SwiftUI
import UIKit

/*
 * P33.11: Mark Up: black boxes over what to hide, and a signature drawn with the finger. A drag makes a box; a tap picks
 * a mark; the picked one moves with a drag and is resized by its corners. `IosScan` keeps the marks and gives every
 * finished change to the shared model at once, so what a box covers is never in what is saved. The signature is for this
 * scan only, in memory only.
 */
struct MarkupPage: View {
    let box: CameraBox
    @State private var watch: KotlinWatch?
    @State private var pad = false

    var body: some View {
        let _ = box.scanWatch.tick
        let _ = watch?.tick
        let scan = box.camera.scan
        VStack(spacing: 10) {
            GeometryReader { space in
                Watched(box.scanWatch) {
                    if let picture = scan.result {
                        MarkArea(scan: scan, watch: watch, picture: picture, space: space.size)
                    } else {
                        ProgressView().controlSize(.large).frame(width: space.size.width, height: space.size.height)
                    }
                }
            }
            .padding(.horizontal, 12)
            Text(scan.markHint ?? " ").font(.footnote).foregroundStyle(Palette.muted).multilineTextAlignment(.center).padding(.horizontal, 20)
            HStack(alignment: .top, spacing: 4) {
                ScanTool(name: "Black Out", symbol: "rectangle.fill", on: scan.blackOut) { scan.chooseBlackOut() }
                ScanTool(name: "Sign", symbol: "signature", on: false) { if !scan.placeSignature() { pad = true } }
                    .contextMenu { if scan.hasSignature { Button("Sign Again", systemImage: "signature") { pad = true } } }
                    .disabled(scan.result == nil)
                ScanTool(name: "Undo", symbol: "arrow.uturn.backward", on: false) { scan.undoMark() }.disabled(!scan.canUndo).opacity(scan.canUndo ? 1 : 0.5)
                ScanTool(name: "Delete", symbol: "trash", on: false) { scan.deleteMark() }.disabled(scan.markPicked < 0).opacity(scan.markPicked >= 0 ? 1 : 0.5)
            }
            .padding(.horizontal, 12)
        }
        .padding(.bottom, 8)
        .navigationTitle(iphoneCase(scan.markupPageTitle))
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) { Button(W.DONE) { scan.back() }.fontWeight(.semibold) }
        }
        .onAppear {
            scan.beginMarkup()
            if watch == nil { watch = KotlinWatch { scan.watchedMarks() } }
        }
        .onDisappear {
            watch?.close()
            watch = nil
            scan.endMarkup()
        }
        .sheet(isPresented: $pad, onDismiss: { scan.clearPad() }) { SignaturePad(scan: scan) }
    }
}

/// The page with its marks, and the finger on them.
private struct MarkArea: View {
    let scan: IosScan
    let watch: KotlinWatch?
    let picture: UIImage
    let space: CGSize

    private enum Hand { case idle, waiting, resize(Int), move, make, nothing }
    @State private var hand = Hand.idle
    @GestureState private var touching = false

    var body: some View {
        let _ = watch?.tick
        let size = fitted()
        let marks = scan.marks
        let picked = Int(scan.markPicked)
        ZStack(alignment: .topLeading) {
            Image(uiImage: picture).resizable().frame(width: size.width, height: size.height)
                .privacySensitive().accessibilityLabel("The page")
            Canvas { context, area in
                for mark in marks { draw(mark, in: context, area) }
                if marks.indices.contains(picked) {
                    let frame = rect(marks[picked], area)
                    context.stroke(Path(roundedRect: frame.insetBy(dx: -2, dy: -2), cornerRadius: 3), with: .color(Palette.emberFill), lineWidth: 2)
                    for corner in cornersOf(frame) {
                        let dot = Path(ellipseIn: CGRect(x: corner.x - 7, y: corner.y - 7, width: 14, height: 14))
                        context.fill(dot, with: .color(.white))
                        context.stroke(dot, with: .color(Palette.emberFill), lineWidth: 2)
                    }
                }
            }
            .frame(width: size.width, height: size.height)
            .allowsHitTesting(false).accessibilityHidden(true)
            // VoiceOver: each mark is a button that picks it; Delete is below.
            ForEach(Array(marks.enumerated()), id: \.offset) { i, mark in
                let frame = rect(mark, size)
                Color.clear.frame(width: max(frame.width, 1), height: max(frame.height, 1)).position(x: frame.midX, y: frame.midY)
                    .allowsHitTesting(false)
                    .accessibilityElement()
                    .accessibilityLabel(mark.isSignature ? "Signature" : "Black box")
                    .accessibilityAddTraits(i == picked ? [.isButton, .isSelected] : .isButton)
                    .accessibilityAction { scan.pickMark(index: Int32(i)) }
            }
        }
        .frame(width: size.width, height: size.height)
        .contentShape(.rect)
        .gesture(
            DragGesture(minimumDistance: 0)
                .updating($touching) { _, state, _ in state = true }
                .onChanged { value in moved(value, size, marks, picked) }
                .onEnded { value in
                    switch hand {
                    case .waiting:
                        let hit = marks.lastIndex { rect($0, size).insetBy(dx: -8, dy: -8).contains(value.startLocation) }
                        scan.pickMark(index: Int32(hit ?? -1))
                    case .resize, .move, .make:
                        scan.finishMark()
                    case .idle, .nothing:
                        break
                    }
                    hand = .idle
                }
        )
        // The system took the touch away: the mark goes back. After a finished drag there is nothing left to undo.
        .onChange(of: touching) { _, now in
            if !now {
                scan.cancelMark()
                hand = .idle
            }
        }
        .frame(width: space.width, height: space.height)
    }

    private func moved(_ value: DragGesture.Value, _ size: CGSize, _ marks: [IosMark], _ picked: Int) {
        guard size.width > 0, size.height > 0 else { return }
        if case .idle = hand { hand = .waiting }
        let start = value.startLocation, now = value.location
        if case .waiting = hand {
            guard hypot(value.translation.width, value.translation.height) > 8 else { return }
            if marks.indices.contains(picked), let corner = cornersOf(rect(marks[picked], size)).firstIndex(where: { hypot($0.x - start.x, $0.y - start.y) <= 28 }) {
                hand = scan.beginMark(index: Int32(picked), x: 0, y: 0) ? .resize(corner) : .nothing
            } else if let hit = marks.lastIndex(where: { rect($0, size).contains(start) }) {
                hand = scan.beginMark(index: Int32(hit), x: 0, y: 0) ? .move : .nothing
            } else {
                hand = scan.beginMark(index: -1, x: share(start.x, size.width), y: share(start.y, size.height)) ? .make : .nothing
            }
        }
        switch hand {
        case let .resize(corner): scan.resizeMark(corner: Int32(corner), x: share(now.x, size.width), y: share(now.y, size.height))
        case .move: scan.moveMark(dx: Double(value.translation.width / size.width), dy: Double(value.translation.height / size.height))
        case .make: scan.stretchMark(x: share(now.x, size.width), y: share(now.y, size.height))
        case .idle, .waiting, .nothing: break
        }
    }

    private func share(_ value: CGFloat, _ whole: CGFloat) -> Double { Double(min(max(value / whole, 0), 1)) }

    private func fitted() -> CGSize {
        let from = picture.size
        guard from.width > 0, from.height > 0 else { return .zero }
        let scale = min(max(space.width, 1) / from.width, max(space.height, 1) / from.height)
        return CGSize(width: from.width * scale, height: from.height * scale)
    }

    private func rect(_ mark: IosMark, _ size: CGSize) -> CGRect {
        let left = CGFloat(mark.left) * size.width, right = CGFloat(mark.right) * size.width
        let top = CGFloat(mark.top) * size.height, bottom = CGFloat(mark.bottom) * size.height
        return CGRect(x: left, y: top, width: right - left, height: bottom - top)
    }

    /// Top left, then clockwise: the shared model's order.
    private func cornersOf(_ frame: CGRect) -> [CGPoint] {
        [CGPoint(x: frame.minX, y: frame.minY), CGPoint(x: frame.maxX, y: frame.minY), CGPoint(x: frame.maxX, y: frame.maxY), CGPoint(x: frame.minX, y: frame.maxY)]
    }

    private func draw(_ mark: IosMark, in context: GraphicsContext, _ size: CGSize) {
        let frame = rect(mark, size)
        guard mark.isSignature else {
            context.fill(Path(frame), with: .color(.black))
            return
        }
        let width = max(1, scan.penShare * (mark.turned ? frame.width : frame.height))
        for stroke in mark.strokes {
            let points = stroke.map { CGPoint(x: $0.x * size.width, y: $0.y * size.height) }
            guard let first = points.first else { continue }
            var path = Path()
            path.move(to: first)
            if points.count == 1 { path.addLine(to: first) } else { path.addLines(points) }
            context.stroke(path, with: .color(Color(Palette.rgb(0x1B2440))), style: StrokeStyle(lineWidth: width, lineCap: .round, lineJoin: .round))
        }
    }
}

/// The strokes on the pad, for drawing them; overwritten when the pad closes.
@MainActor
@Observable
private final class PadInk {
    var strokes: [[CGPoint]] = []

    func wipe() {
        for i in strokes.indices { for j in strokes[i].indices { strokes[i][j] = .zero } }
        strokes = []
    }
}

private struct SignaturePad: View {
    let scan: IosScan
    @Environment(\.dismiss) private var dismiss
    @State private var ink = PadInk()
    @State private var drawing = false
    @GestureState private var touching = false

    var body: some View {
        NavigationStack {
            VStack(spacing: 14) {
                Text(scan.signLine).font(.footnote).foregroundStyle(Palette.muted).multilineTextAlignment(.center)
                Canvas { context, size in
                    var line = Path()
                    line.move(to: CGPoint(x: size.width * 0.08, y: size.height * 0.72))
                    line.addLine(to: CGPoint(x: size.width * 0.92, y: size.height * 0.72))
                    context.stroke(line, with: .color(.gray.opacity(0.5)), lineWidth: 1)
                    for stroke in ink.strokes {
                        guard let first = stroke.first else { continue }
                        var path = Path()
                        path.move(to: first)
                        if stroke.count == 1 { path.addLine(to: first) } else { path.addLines(stroke) }
                        context.stroke(path, with: .color(Color(Palette.rgb(0x1B2440))), style: StrokeStyle(lineWidth: 3, lineCap: .round, lineJoin: .round))
                    }
                }
                .background(.white)
                .aspectRatio(1.7, contentMode: .fit)
                .clipShape(.rect(cornerRadius: 16))
                .overlay { RoundedRectangle(cornerRadius: 16).strokeBorder(Color(.separator), lineWidth: 1) }
                .contentShape(.rect)
                .gesture(
                    DragGesture(minimumDistance: 0)
                        .updating($touching) { _, state, _ in state = true }
                        .onChanged { value in
                            if drawing {
                                scan.addToStroke(x: Double(value.location.x), y: Double(value.location.y))
                                if !ink.strokes.isEmpty { ink.strokes[ink.strokes.count - 1].append(value.location) }
                            } else {
                                drawing = true
                                scan.beginStroke(x: Double(value.location.x), y: Double(value.location.y))
                                ink.strokes.append([value.location])
                            }
                        }
                )
                .onChange(of: touching) { _, now in
                    if !now, drawing {
                        drawing = false
                        scan.endStroke()
                    }
                }
                .accessibilityLabel("Signature pad")
                .accessibilityAddTraits(.allowsDirectInteraction)
                Spacer(minLength: 0)
            }
            .padding(16)
            .navigationTitle(iphoneCase(scan.signTitle))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(W.CANCEL) { dismiss() } }
                ToolbarItem(placement: .primaryAction) {
                    Button("Clear") {
                        scan.clearPad()
                        ink.wipe()
                    }
                    .disabled(ink.strokes.isEmpty)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Use") {
                        scan.usePad(pen: 3)
                        dismiss()
                    }
                    .disabled(ink.strokes.isEmpty)
                }
            }
        }
        .presentationDetents([.medium, .large])
        // A pull down would draw or lose the signature: only the buttons close it.
        .interactiveDismissDisabled()
        .onDisappear { ink.wipe() }
    }
}
