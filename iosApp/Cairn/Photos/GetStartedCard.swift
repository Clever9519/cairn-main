import Shared
import SwiftUI

/*
 * P33.22, P33.24: Get Started, first on the Photos tab (approved picture docs/design/ios/p33-24/b-get-started.jpg), on
 * `IosGuide` (iosMain). The card shows the next step only; its top line opens a sheet with all of them. Swift only draws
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
    /// The step last shown: it stays while the last bar fills.
    @State private var held: Int32?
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

    private var steps: some View {
        let rows: [IosGuideRow] = guide.rows
        let next: IosGuideRow? = guide.next
        let last: IosGuideRow? = rows.first(where: { $0.id == held }) ?? rows.last
        let step: IosGuideRow? = next ?? last
        return VStack(spacing: 0) {
            header
            bars
            if let step {
                words(step)
                goButton(step)
            }
        }
        .padding(.bottom, 14)
        .onChange(of: next?.id, initial: true) { _, id in
            if let id { held = id }
        }
    }

    private var header: some View {
        let spoken: String = "\(guide.title), \(guide.countText)"
        return Button {
            guide.openSheet()
        } label: {
            HStack(spacing: 6) {
                Text(guide.title)
                Spacer(minLength: 8)
                Text(guide.countText).monospacedDigit()
                Image(systemName: "chevron.forward").font(.footnote.weight(.semibold))
            }
            .font(.footnote)
            .foregroundStyle(Palette.muted)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(spoken))
        .accessibilityHint(Text(guide.hint))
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

    /// The next step's symbol and words: the new one slides in, or only fades with Reduce Motion.
    private func words(_ step: IosGuideRow) -> some View {
        let large: Bool = textSize.isAccessibilitySize
        // Room for the same number of lines whatever the step says, so the card keeps its height.
        let lines: Int = large ? 12 : (textSize > .xLarge ? 3 : 2)
        let slide: AnyTransition = reduceMotion ? .opacity : .push(from: .trailing)
        return ZStack {
            HStack(alignment: .top, spacing: 12) {
                if !large {
                    Image(systemName: step.symbol)
                        .font(.title3)
                        .foregroundStyle(Palette.ember)
                        .frame(width: 46, height: 46)
                        .background(Palette.ember.opacity(0.14), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                        .accessibilityHidden(true)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(step.title)
                        .font(.headline)
                        .fixedSize(horizontal: false, vertical: true)
                    Text(step.line)
                        .font(.footnote)
                        .foregroundStyle(Palette.muted)
                        .lineLimit(lines, reservesSpace: !large)
                }
                .multilineTextAlignment(.leading)
                Spacer(minLength: 0)
            }
            .accessibilityElement(children: .combine)
            .id(step.id)
            .transition(slide)
        }
        .padding(.vertical, 12)
        .clipped()
        .animation(.easeInOut(duration: 0.25), value: step.id)
    }

    /// Unseen, but still in its place, while the last bar fills.
    private func goButton(_ step: IosGuideRow) -> some View {
        let shown: Bool = step.button != nil
        let name: String = step.button ?? " "
        return Button {
            guide.go(id: step.id)
        } label: {
            Text(name).font(.headline).frame(maxWidth: .infinity, minHeight: 44)
        }
        .buttonStyle(.bordered)
        .buttonBorderShape(.capsule)
        .tint(Palette.ember)
        .accessibilityLabel(Text(step.buttonLabel))
        .opacity(shown ? 1 : 0)
        .disabled(!shown)
        .accessibilityHidden(!shown)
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
