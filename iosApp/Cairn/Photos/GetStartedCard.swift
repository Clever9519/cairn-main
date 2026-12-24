import Shared
import SwiftUI

/*
 * P33.22: Get Started, first on the Photos tab (approved picture docs/design/ios/p33-22/a3-get-started.png), on
 * `IosGuide` (iosMain). Swift only draws the values and passes on the touches: when it opens, folds, says "You're all
 * set" and goes is decided in Kotlin, with no timer here. It is the same in every vault.
 */
struct GetStartedCard: View {
    let guide: IosGuide
    let watch: KotlinWatch
    /// The viewer or a sheet lies over the grid: the card is not seen.
    let covered: Bool

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let _ = watch.tick
        // It stands in the grid's kept content, so it follows Kotlin itself (see `Watched`).
        Watched(watch) {
            if guide.visible { card }
        }
        .onChange(of: covered) { _, now in
            if now { guide.left() } else { guide.appeared() }
        }
    }

    private var card: some View {
        let open = guide.open
        let allSet = guide.allSet
        let rows = guide.rows
        let shown = rows.map { $0.lineShown ? "1" : "0" }.joined()
        let shape = "\(open) \(allSet) \(shown)"
        return VStack(spacing: 0) {
            if allSet {
                finished
            } else {
                header(open: open)
                if open {
                    ForEach(rows, id: \.id) { row in
                        Divider()
                        GuideRow(
                            title: row.title, line: row.line, lineShown: row.lineShown, button: row.button,
                            buttonLabel: row.buttonLabel, done: row.done, state: row.stateText,
                            onRead: { guide.tapRow(id: row.id) }, onGo: { guide.go(id: row.id) }
                        )
                    }
                }
            }
        }
        .padding(.horizontal, 14)
        .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .padding(.horizontal, 16)
        .padding(.top, 4)
        .padding(.bottom, 10)
        .animation(reduceMotion ? nil : .snappy, value: shape)
        .onAppear { if !covered { guide.appeared() } }
        .onDisappear { guide.left() }
    }

    private func header(open: Bool) -> some View {
        let done = Int(guide.done)
        let total = Int(guide.total)
        let part: CGFloat = total > 0 ? CGFloat(done) / CGFloat(total) : 0
        return Button {
            guide.toggle()
        } label: {
            HStack(spacing: 10) {
                GuideRing(part: part)
                Text(guide.title).font(.subheadline.weight(.semibold)).foregroundStyle(Color.primary)
                Spacer(minLength: 8)
                Text(guide.countText).font(.footnote).foregroundStyle(Palette.muted).monospacedDigit()
                Image(systemName: open ? "chevron.up" : "chevron.down")
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(Color.primary)
                    .accessibilityHidden(true)
            }
            .frame(minHeight: 52)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityValue(Text(guide.stateText))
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

/// How many of the tasks are done, as a small ring.
private struct GuideRing: View {
    let part: CGFloat

    var body: some View {
        ZStack {
            Circle().stroke(Color(.tertiarySystemFill), lineWidth: 3)
            Circle()
                .trim(from: 0, to: part)
                .stroke(Palette.ember, style: StrokeStyle(lineWidth: 3, lineCap: .round))
                .rotationEffect(.degrees(-90))
        }
        .frame(width: 20, height: 20)
        .accessibilityHidden(true)
    }
}

/// One task. The row and its button are two targets, and two elements for VoiceOver.
private struct GuideRow: View {
    let title: String
    let line: String
    let lineShown: Bool
    let button: String?
    let buttonLabel: String
    let done: Bool
    /// "Done" or "Not done", for VoiceOver.
    let state: String
    let onRead: () -> Void
    let onGo: () -> Void

    @Environment(\.dynamicTypeSize) private var textSize

    var body: some View {
        // At accessibility text sizes the button goes under the task.
        let layout = textSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 0))
            : AnyLayout(HStackLayout(spacing: 8))
        layout {
            Button(action: onRead) { task }
                .buttonStyle(.plain)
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
        .padding(.vertical, 3)
    }

    private var task: some View {
        HStack(spacing: 12) {
            Image(systemName: done ? "checkmark.circle.fill" : "circle")
                .font(.title3)
                .foregroundStyle(done ? Palette.green : Palette.muted)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.subheadline).foregroundStyle(done ? Palette.muted : Color.primary)
                if lineShown {
                    Text(line).font(.footnote).foregroundStyle(Palette.muted)
                }
            }
            .multilineTextAlignment(.leading)
            Spacer(minLength: 0)
        }
        .frame(minHeight: 44)
        .contentShape(Rectangle())
    }
}
