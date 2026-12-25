import Shared
import SwiftUI

/*
 * P33.22, P33.24: Get Started, first on the Photos tab (approved picture docs/design/ios/p33-24/b-get-started.jpg), on
 * `IosGuide` (iosMain). Build 24 (Owner: the card was too big): one compact row, the title, how many are done, the
 * progress bar and one button that opens the sheet with every step. Swift only draws
 * the values and passes on the touches: which step is next, when it says "You're all set" and goes is decided in Kotlin,
 * with no timer here. It is the same in every vault.
 */
struct GetStartedCard: View {
    let guide: IosGuide
    let watch: KotlinWatch
    /// The viewer or a sheet lies over the grid: the card is not seen. Its own sheet does not count.
    let covered: Bool

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var textSize
    /// A task's button in the sheet: it goes to its place once the sheet is gone.
    @State private var chosen: Int32?

    var body: some View {
        let _ = watch.tick
        // It stands in the grid's kept content, so it follows Kotlin itself (see `Watched`).
        Watched(watch) {
            if guide.visible {
                card
                    .sheet(isPresented: sheetShown, onDismiss: goChosen) {
                        GuideSheet(guide: guide, watch: watch) { id in
                            chosen = id
                            guide.closeSheet()
                        }
                    }
                    .transition(.opacity)
            }
        }
        .onChange(of: covered) { _, now in
            if now { guide.left() } else { guide.appeared() }
        }
    }

    private var sheetShown: Binding<Bool> {
        Binding(get: { guide.open }, set: { if !$0 { guide.closeSheet() } })
    }

    private func goChosen() {
        guard let id = chosen else { return }
        chosen = nil
        guide.go(id: id)
    }

    private var card: some View {
        let allSet: Bool = guide.allSet
        let shape = RoundedRectangle(cornerRadius: 14, style: .continuous)
        return VStack(spacing: 0) {
            if allSet {
                finished
            } else {
                steps
            }
        }
        .padding(.horizontal, 14)
        .background(Color(.secondarySystemBackground))
        .clipShape(shape)
        .padding(.horizontal, 16)
        .padding(.top, 4)
        .padding(.bottom, 10)
        .animation(reduceMotion ? nil : .snappy, value: allSet)
        .onAppear { if !covered { guide.appeared() } }
        .onDisappear { guide.left() }
    }

    /// Build 24: one row. The title and the count, the bars under them, and Continue on the right; a tap anywhere opens
    /// the sheet that lists every step (the step itself goes from there).
    private var steps: some View {
        let next: IosGuideRow? = guide.next
        let large: Bool = textSize.isAccessibilitySize
        return header(next: next, large: large)
            .padding(.vertical, 14)
    }

    private func header(next: IosGuideRow?, large: Bool) -> some View {
        let spoken: String = "\(guide.title), \(guide.countText)"
        let layout = large ? AnyLayout(VStackLayout(alignment: .leading, spacing: 12)) : AnyLayout(HStackLayout(spacing: 14))
        return Button {
            guide.openSheet()
        } label: {
            layout {
                VStack(alignment: .leading, spacing: 8) {
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        Text(guide.title).font(.headline).foregroundStyle(.primary)
                        Spacer(minLength: 4)
                        Text(guide.countText).font(.footnote).monospacedDigit().foregroundStyle(Palette.muted)
                    }
                    bars
                }
                Text(FirstRunWordsKt.CONTINUE)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Palette.ember)
                    .padding(.horizontal, 16)
                    .frame(minHeight: 36)
                    .background(Palette.ember.opacity(0.15), in: Capsule())
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(spoken))
        .accessibilityHint(Text(next?.title ?? guide.hint))
        .accessibilityAddTraits(.isButton)
    }

    /// One short bar a task.
    private var bars: some View {
        let done = Int(guide.done)
        let total = Int(guide.total)
        return HStack(spacing: 6) {
            ForEach(0..<total, id: \.self) { index in
                Capsule()
                    .fill(index < done ? Palette.ember : Color(.tertiarySystemFill))
                    .frame(height: 4)
            }
        }
        .animation(reduceMotion ? nil : .snappy, value: done)
        .accessibilityHidden(true)
    }

    private var finished: some View {
        HStack(spacing: 12) {
            MoodCat(mood: CatMood.saved).frame(width: 60, height: 60)
            VStack(alignment: .leading, spacing: 2) {
                Text(guide.allSetTitle).font(.headline)
                Text(guide.allSetLine).font(.subheadline).foregroundStyle(Palette.muted)
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, 12)
        .accessibilityElement(children: .combine)
    }
}

/// All the steps, in any order.
private struct GuideSheet: View {
    let guide: IosGuide
    let watch: KotlinWatch
    let onGo: (Int32) -> Void

    var body: some View {
        let _ = watch.tick
        NavigationStack {
            Watched(watch) {
                List {
                    ForEach(guide.rows, id: \.id) { row in
                        GuideRow(
                            title: row.title, line: row.line, button: row.button, buttonLabel: row.buttonLabel,
                            done: row.done, state: row.stateText, onGo: { onGo(row.id) }
                        )
                    }
                }
                .listStyle(.insetGrouped)
            }
            .navigationTitle(guide.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(V.CLOSE, systemImage: "xmark") { guide.closeSheet() }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }
}

/// One task in the sheet. The task and its button are two elements for VoiceOver.
private struct GuideRow: View {
    let title: String
    let line: String
    let button: String?
    let buttonLabel: String
    let done: Bool
    /// "Done" or "Not done", for VoiceOver.
    let state: String
    let onGo: () -> Void

    @Environment(\.dynamicTypeSize) private var textSize

    var body: some View {
        // At accessibility text sizes the button goes under the task.
        let layout = textSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 0))
            : AnyLayout(HStackLayout(spacing: 8))
        layout {
            task
                .accessibilityElement(children: .combine)
                .accessibilityValue(Text(state))
            if let button {
                Button(action: onGo) {
                    Text(button)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Palette.ember)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .accessibilityLabel(buttonLabel)
            }
        }
    }

    private var task: some View {
        HStack(spacing: 12) {
            Image(systemName: done ? "checkmark.circle.fill" : "circle")
                .font(.title3)
                .foregroundStyle(done ? Palette.green : Palette.muted)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).foregroundStyle(done ? Palette.muted : Color.primary)
                Text(line).font(.footnote).foregroundStyle(Palette.muted)
            }
            .multilineTextAlignment(.leading)
            Spacer(minLength: 0)
        }
        .frame(minHeight: 44)
    }
}
