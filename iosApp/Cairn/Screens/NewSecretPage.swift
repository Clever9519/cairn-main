import Shared
import SwiftUI

/*
 * P33.9: choosing a new PIN or pattern and entering it again, for setup, restore and the recovery-words reset, on the
 * shared `NewSecretModel` (Android's `EnterSecret`). The title, the line under it and the hint under the dots come from
 * the shared words; the pad sends each key to Kotlin. The repeat goes on by itself at the first PIN's length.
 */
struct NewSecretPage: View {
    let model: NewSecretModel
    /// The flow's watch. Read in `body`, so the page is drawn again at every change in Kotlin (a key, a switch of kind):
    /// its other inputs stay equal from one change to the next, and SwiftUI then skips the page (build 10, iPhone 12).
    let watch: KotlinWatch
    /// Setup's page shows the small cat, which covers its eyes while anything is entered.
    var showCat = false
    /// Build 23: the restore and the reset draw their own navigation bar around this page, so it hides its own row.
    var showsTopBar = true
    let onBack: () -> Void

    @Environment(\.dynamicTypeSize) private var textSize
    @State private var short = false

    var body: some View {
        let _ = watch.tick
        let confirming = model.isConfirming
        let pin = model.pin
        let pattern = model.patternPadModel
        VStack(spacing: 0) {
            if showsTopBar { TopBar(back: "Back", onBack: onBack) }
            ScrollView {
                VStack(spacing: 10) {
                    if showCat && !textSize.isAccessibilitySize {
                        Cat(pose: .face(covering: model.catCovers))
                            .frame(width: 48, height: 48)
                    }
                    if let eyebrow = model.eyebrow {
                        Text(eyebrow).font(.footnote.weight(.semibold)).foregroundStyle(Palette.muted)
                    }
                    PageTitle(text: iphoneCase(model.title))
                    PageBody(text: model.body)
                    if let note = model.note { PageBody(text: note) }
                    if let note = model.screenReaderNote { NoticeLine(text: note) }
                    if let pin {
                        // P33.22: choosing shows six circles and a plus; the repeat keeps the plain dots.
                        if confirming {
                            PinDots(count: Int(pin.length), error: pin.showError).padding(.vertical, 6)
                        } else {
                            NewPinDots(
                                count: Int(pin.length), circles: Int(model.pinCircles), plus: model.pinPlus, error: pin.showError
                            )
                            .padding(.vertical, 6)
                        }
                        hint
                        PinPadView(
                            pad: pin, watch: watch, okEnabled: model.okEnabled, enabled: true, key: short ? 64 : 78,
                            onPress: { model.press(place: $0) }, onDelete: { model.delete() }, onOK: { model.ok() }
                        )
                    } else if let pattern {
                        hint
                        PatternPadView(
                            pad: pattern, watch: watch, showTrail: true, enabled: true,
                            onBegin: { model.patternBegin() }, onTouch: { model.patternTouch(dot: $0) }, onEnd: { model.patternEnd() },
                            onCancel: { model.patternCancel() }
                        )
                        .frame(maxWidth: 300)
                        .padding(.vertical, 8)
                    }
                    // Under the pad, so the keys do not move (P27.10); read on a timer, since a wait counts down.
                    TimelineView(.periodic(from: .now, by: 0.5)) { _ in
                        if let line = model.waitingLine() { NoticeLine(text: line) }
                    }
                    if model.warned {
                        MainButton(title: iphoneCase(FirstRunWordsKt.USE_ANYWAY)) { model.useAnyway() }
                    }
                    if confirming {
                        Button(iphoneCase(FirstRunWordsKt.START_OVER)) { model.startOver() }.frame(minHeight: 44)
                    } else if model.offersOtherKind {
                        Button(IphoneFirstRunWords.shared.useOtherInstead(pattern: model.pattern)) { model.switchKind() }
                            .frame(minHeight: 44)
                    }
                }
                .padding(.horizontal, 24)
                .padding(.bottom, 16)
                .frame(maxWidth: 560)
                .frame(maxWidth: .infinity)
            }
            .scrollBounceBehavior(.basedOnSize)
        }
        .onGeometryChange(for: Bool.self) { $0.size.height < 700 } action: { short = $0 }
    }

    /// The line by the dots: under a PIN's circles, over the pattern pad. The strength of a new PIN as it is typed, a warning, or a mismatch.
    @ViewBuilder private var hint: some View {
        if let hint = model.hint {
            VStack(spacing: 2) {
                Text(hint.line).font(.subheadline.weight(.semibold)).foregroundStyle(color(hint.tone))
                if let why = hint.why {
                    Text(why).font(.footnote).foregroundStyle(Palette.muted)
                }
            }
            .multilineTextAlignment(.center)
            .frame(minHeight: 44)
            .accessibilityElement(children: .combine)
        } else {
            Color.clear.frame(height: 44)
        }
    }

    private func color(_ tone: Tone) -> Color {
        if tone == Tone.error { return Palette.rose }
        if tone == Tone.warn { return Palette.amberText }
        if tone == Tone.ok { return Palette.green }
        return Palette.muted
    }
}
