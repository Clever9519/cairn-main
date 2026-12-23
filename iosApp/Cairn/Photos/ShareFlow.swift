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
            DatePicker(W.AUTO_DELETE_TITLE, selection: $day, in: tomorrow..., displayedComponents: .date)
                .datePickerStyle(.graphical)
                .padding(.horizontal)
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

    func key(at point: CGPoint) -> String? {
        frames.first { $0.value.contains(point) }?.key
    }
}

/// Drag to select (board "select"): a sideways drag that starts on a tile selects, or clears, every tile from there to
/// the finger; an up or down drag still scrolls. The pan gives up as soon as a touch moves more up or down than
/// sideways, so the scroll view takes it (build 13: a delegate's check never ran, and the grid would not scroll).
struct SelectPan: UIGestureRecognizerRepresentable {
    let enabled: Bool
    let space: String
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
        onDrag(context.converter.location(in: .named(space)), recognizer.state)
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
