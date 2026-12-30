import Shared
import SwiftUI
import UIKit
import UIKit.UIGestureRecognizerSubclass

/*
 * P33.10b: Share, from the grid's selection or the viewer: Android's question first ("Share this photo?", sent exactly
 * as stored, the other app keeps its own copy), then the copies are made in the vault's private share folder with a
 * card that shows the progress and can stop it, then Apple's share sheet (Kotlin opens it, under rule 5's share-sheet
 * grace). The copies are deleted when the sheet ends, and at a lock. A share that left something out says why.
 */
struct ShareFlow: ViewModifier {
    let tab: IosPhotosTab
    let watch: KotlinWatch
    /// The items asked about; nil when no question is up.
    @Binding var keys: [String]?
    /// Only the screen on top shows the question and the card (the grid stays under the viewer).
    let active: Bool

    func body(content: Content) -> some View {
        let _ = watch.tick
        let asking = keys ?? []
        content
            .confirmationDialog(
                tab.shareTitle(keys: asking),
                isPresented: Binding(get: { active && keys != nil }, set: { if !$0 { keys = nil } }),
                titleVisibility: .visible
            ) {
                Button(W.SHARE) {
                    _ = tab.share(keys: asking)
                    keys = nil
                }
                Button(W.CANCEL, role: .cancel) { keys = nil }
            } message: {
                Text(W.SHARE_AS_STORED + "\n" + W.SHARE_KEEPS_COPY)
            }
            .overlay {
                if active && tab.sharing {
                    SharingCard(tab: tab, watch: watch)
                }
            }
            .alert(
                tab.shareSummaryTitle ?? "",
                isPresented: Binding(get: { active && tab.shareSummaryTitle != nil }, set: { if !$0 { tab.dismissShareSummary() } })
            ) {
                Button(W.OK) { tab.dismissShareSummary() }
            } message: {
                Text(tab.shareSummaryText)
            }
    }
}

/// "Preparing 2 of 5", a bar, and Stop, while the copies are made.
private struct SharingCard: View {
    let tab: IosPhotosTab
    let watch: KotlinWatch

    var body: some View {
        let _ = watch.tick
        ZStack {
            Color.black.opacity(0.35).ignoresSafeArea()
            VStack(alignment: .leading, spacing: 12) {
                Text(tab.shareProgressTitle).font(.headline)
                Text(W.COPYING).font(.subheadline).foregroundStyle(.secondary)
                ProgressView(value: tab.shareProgress).tint(Palette.ember)
                HStack {
                    Spacer()
                    Button(W.STOP) { tab.stopShare() }
                        .buttonStyle(.glass)
                }
            }
            .padding(20)
            .frame(maxWidth: 340)
            .glassEffect(.regular, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
            .padding(24)
        }
        .accessibilityElement(children: .contain)
    }
}

/// Auto-delete's "Pick a Date…": a calendar from tomorrow on; Set puts the timer on the day it begins.
struct PickDateSheet: View {
    let onSet: (Date) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var day = Calendar.current.date(byAdding: .day, value: 1, to: Calendar.current.startOfDay(for: .now)) ?? .now

    private var tomorrow: Date {
        Calendar.current.date(byAdding: .day, value: 1, to: Calendar.current.startOfDay(for: .now)) ?? .now
    }

    var body: some View {
        NavigationStack {
            // Scrolls: the calendar is taller than half a small iPhone, more so at the largest text.
            ScrollView {
                DatePicker(W.AUTO_DELETE_TITLE, selection: $day, in: tomorrow..., displayedComponents: .date)
                    .datePickerStyle(.graphical)
                    .padding(.horizontal)
            }
                .navigationTitle(W.AUTO_DELETE_TITLE)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button(W.CANCEL) { dismiss() }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button(W.SET) {
                            onSet(day)
                            dismiss()
                        }
                    }
                }
        }
        .presentationDetents([.medium, .large])
    }
}

/// The grid's tiles' places in its content, for drag to select. Not observed: a frame changing redraws nothing.
final class TileFrames {
    var frames: [String: CGRect] = [:]
    /// The slots drawn now: one that has gone keeps its last place, which another may stand on.
    var shown: Set<String> = []

    func keys(at point: CGPoint) -> [String] {
        frames.filter { shown.contains($0.key) && $0.value.contains(point) }.map(\.key)
    }
}

/// Drag to select (board "select"): a sideways drag that starts on a tile selects, or clears, every tile from there to
/// the finger; an up or down drag still scrolls. The pan gives up as soon as a touch moves more up or down than
/// sideways, so the scroll view takes it (build 13: a delegate's check never ran, and the grid would not scroll).
struct SelectPan: UIGestureRecognizerRepresentable {
    let enabled: Bool
    let space: String
    let scroller: GridScroller
    let onDrag: (CGPoint, UIGestureRecognizer.State) -> Void

    func makeUIGestureRecognizer(context: Context) -> SidewaysPan {
        let pan = SidewaysPan(target: nil, action: nil)
        pan.maximumNumberOfTouches = 1
        return pan
    }

    func updateUIGestureRecognizer(_ recognizer: SidewaysPan, context: Context) {
        recognizer.isEnabled = enabled
    }

    func handleUIGestureRecognizerAction(_ recognizer: SidewaysPan, context: Context) {
        scroller.follow(recognizer)
        onDrag(context.converter.location(in: .named(space)), recognizer.state)
    }
}

/// Scrolls the grid while a drag to select is held near its top or bottom edge. Build 17 (Owner): it scrolled up but
/// not down. SwiftUI's own scroll position and the offset it reports need not count from the same place, so this moves
/// the scroll view itself, where both are the same number.
@MainActor
final class GridScroller {
    private weak var grid: UIScrollView?
    /// Where the finger is, in the window.
    private var finger: CGPoint = .zero

    func follow(_ recognizer: UIGestureRecognizer) {
        finger = recognizer.location(in: nil)
        if recognizer.state == .began { grid = scrollView(under: recognizer.view) }
    }

    /// One small step while the finger is within 80 points of an edge, faster nearer it. Returns how far the grid moved.
    func step() -> CGFloat {
        guard let grid, grid.window != nil else { return 0 }
        let zone: CGFloat = 80
        let fastest: CGFloat = 14
        let inset: UIEdgeInsets = grid.adjustedContentInset
        let frame: CGRect = grid.convert(grid.bounds, to: nil)
        let top: CGFloat = frame.minY + inset.top
        let bottom: CGFloat = frame.maxY - inset.bottom
        var step: CGFloat = 0
        if finger.y < top + zone {
            step = -fastest * min(1, (top + zone - finger.y) / zone)
        } else if finger.y > bottom - zone {
            step = fastest * min(1, (finger.y - (bottom - zone)) / zone)
        }
        let lowest: CGFloat = -inset.top
        let highest: CGFloat = max(lowest, grid.contentSize.height - grid.bounds.height + inset.bottom)
        let offset: CGFloat = grid.contentOffset.y
        let target: CGFloat = min(max(offset + step, lowest), highest)
        guard step != 0, abs(target - offset) > 0.5 else { return 0 }
        grid.contentOffset = CGPoint(x: grid.contentOffset.x, y: target)
        return target - offset
    }

    /// The scroll view the gesture lies in; where the gesture belongs to a view around it, the one under the finger.
    private func scrollView(under view: UIView?) -> UIScrollView? {
        var above: UIView? = view
        while let now = above {
            if let found = now as? UIScrollView, scrolls(found) { return found }
            above = now.superview
        }
        guard let window = view?.window else { return nil }
        return search(window)
    }

    /// The last one drawn wins: it is on top.
    private func search(_ view: UIView) -> UIScrollView? {
        if view.isHidden || view.alpha < 0.01 { return nil }
        for child in view.subviews.reversed() {
            if let found = search(child) { return found }
        }
        guard let found = view as? UIScrollView, scrolls(found) else { return nil }
        return found.convert(found.bounds, to: nil).contains(finger) ? found : nil
    }

    private func scrolls(_ view: UIScrollView) -> Bool {
        let inset: UIEdgeInsets = view.adjustedContentInset
        return view.isScrollEnabled && view.contentSize.height + inset.top + inset.bottom > view.bounds.height + 1
    }
}

/// A pan that fails at once when the touch moves more up or down than sideways.
final class SidewaysPan: UIPanGestureRecognizer {
    private var start: CGPoint?

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) {
        super.touchesBegan(touches, with: event)
        if start == nil { start = touches.first?.location(in: view) }
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent) {
        if state == .possible, let start, let now = touches.first?.location(in: view) {
            let dx = abs(now.x - start.x), dy = abs(now.y - start.y)
            if dy > 6, dy >= dx {
                state = .failed
                return
            }
        }
        super.touchesMoved(touches, with: event)
    }

    override func reset() {
        super.reset()
        start = nil
    }
}

/// What one drag to select is doing: where it started, whether it selects or clears, and the selection before it.
struct SelectDrag {
    let startIndex: Int
    let selecting: Bool
    let before: Set<String>
    var lastIndex: Int
}
