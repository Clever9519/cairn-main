import Shared
import SwiftUI

/*
 * P33.9: the unlock screen, as the approved board (docs/design/ios/board-1-*.jpg), on the shared `UnlockScreenModel`
 * (Android's `Pad` in ui/UnlockScreens.kt): the cat, which covers its eyes while digits are in; one status line; round
 * keys with no press look; Face ID from its button only (P33.6); "Use Pattern" and "Forgot PIN?". Every guess goes to
 * Kotlin's `UnlockFlow`, which counts it. A new session (and flow) each time the screen appears.
 */
@MainActor
@Observable
final class UnlockScreenModelBox {
    let session: UnlockSession
    let watch: KotlinWatch

    init(_ sessions: FirstRunSessions) {
        let s = sessions.openUnlock()
        session = s
        watch = KotlinWatch { s.watched() }
    }

    func close() {
        watch.close()
        session.close()
    }
}

struct UnlockView: View {
    let firstRun: IosFirstRun
    @State private var box: UnlockScreenModelBox?

    var body: some View {
        Group {
            if let box {
                UnlockSteps(model: box.session.model, watch: box.watch, firstRun: firstRun)
            } else {
                Color.clear
            }
        }
        .onAppear { if box == nil { box = UnlockScreenModelBox(firstRun.sessions) } }
        .onDisappear {
            box?.close()
            box = nil
        }
    }
}

private struct UnlockSteps: View {
    let model: UnlockScreenModel
    let watch: KotlinWatch
    let firstRun: IosFirstRun

    var body: some View {
        let _ = watch.tick
        let step = model.flow.step
        if step == UnlockStep.keyGone {
            problem(FirstRunWordsKt.KEY_GONE_TITLE, FirstRunWordsKt.KEY_GONE_BODY, reason: RepairReason.keyGone, symbol: "key")
        } else if step == UnlockStep.damaged {
            problem(FirstRunWordsKt.DAMAGED_TITLE, FirstRunWordsKt.DAMAGED_BODY, reason: RepairReason.damaged, symbol: "exclamationmark.triangle")
        } else if step == UnlockStep.rollback {
            problem(FirstRunWordsKt.ROLLBACK_TITLE, FirstRunWordsKt.ROLLBACK_BODY, reason: RepairReason.rollback, symbol: "exclamationmark.triangle")
        } else {
            UnlockPad(model: model, watch: watch, firstRun: firstRun)
        }
    }

    private func problem(_ title: String, _ text: String, reason: RepairReason, symbol: String) -> some View {
        MessagePage(
            symbol: symbol, alarm: true, title: iphoneCase(title), text: text,
            main: (iphoneCase(FirstRunWordsKt.USE_RECOVERY_WORDS), { firstRun.nav.repair(reason: reason) }),
            second: (FirstRunWordsKt.BACK, { model.flow.backToPad() })
        )
    }
}

private struct UnlockPad: View {
    let model: UnlockScreenModel
    let watch: KotlinWatch
    let firstRun: IosFirstRun

    @Environment(\.verticalSizeClass) private var height
    @Environment(\.dynamicTypeSize) private var textSize
    /// A short screen (iPhone SE size) gets smaller keys and cat, so Face ID stays in view.
    @State private var short = false

    private var key: CGFloat { short ? 64 : 78 }

    var body: some View {
        let _ = watch.tick
        GeometryReader { space in
            ScrollView {
                Watched(watch) {
                    if height == .compact {
                        HStack(spacing: 48) { VStack(spacing: 16) { mark; others }; pad }
                    } else {
                        VStack(spacing: 0) {
                            Spacer(minLength: 12)
                            mark
                            Spacer(minLength: short ? 12 : 20)
                            pad
                            Spacer(minLength: short ? 10 : 18)
                            others
                        }
                    }
                }
                .padding(.vertical, short ? 4 : 12)
                .frame(maxWidth: .infinity, minHeight: space.size.height)
            }
            .scrollBounceBehavior(.basedOnSize)
        }
        .onGeometryChange(for: Bool.self) { $0.size.height < 700 } action: { short = $0 }
        // A wrong guess: the dots or the trail turn rose, and a shuffled pad moves its keys. Keyed on the count too, so a
        // second wrong guess seen in one change is not missed.
        .onChange(of: model.flow.wrong) { _, wrong in if wrong { model.wrongSeen() } }
        .onChange(of: model.flow.failedAttempts) { _, _ in if model.flow.wrong { model.wrongSeen() } }
    }

    /// The cat, the name, one status line, and the dots; then any notice.
    private var mark: some View {
        VStack(spacing: short ? 5 : 10) {
            // Largest text: the cat goes, so "Forgot PIN?" fits without a scroll (boards review, fix 5).
            if !textSize.isAccessibilitySize {
                Cat(pose: .face(covering: model.catCovers)).frame(width: short ? 68 : 104, height: short ? 68 : 104)
            }
            Text(firstRun.appName).font(.title.bold()).accessibilityAddTraits(.isHeader)
            TimelineView(.periodic(from: .now, by: 0.5)) { _ in
                let status = model.status()
                let remaining = model.remainingMs()
                VStack(spacing: 6) {
                    Text(remaining > 0 ? "\(status.line). \(FirstRunWordsKt.countdown(ms: remaining))" : status.line)
                        .foregroundStyle(status.alarm ? Palette.rose : Palette.muted)
                        .multilineTextAlignment(.center)
                        .accessibilityAddTraits(.updatesFrequently)
                    if remaining > 0 {
                        Text(FirstRunWordsKt.WAIT_TEXT).font(.footnote).foregroundStyle(Palette.muted).multilineTextAlignment(.center)
                    }
                    if let warning = status.warning {
                        Text(warning).font(.subheadline.weight(.semibold)).foregroundStyle(Palette.rose).multilineTextAlignment(.center)
                    }
                    // No dots during a wait, as Android's pad.
                    if remaining <= 0, let pin = model.pin {
                        PinDots(count: Int(pin.length), error: pin.showError, least: Int(PinRules.shared.MIN_DIGITS)).padding(.top, 8)
                    }
                }
            }
            if let notice = model.flow.fingerprintNotice { NoticeLine(text: notice) }
            if model.flow.counterWasDamaged { NoticeLine(text: FirstRunWordsKt.COUNTER_DAMAGED) }
        }
        .padding(.horizontal, 24)
    }

    /// The pad, read again twice a second so it comes back on when a wait ends (time alone changes no Kotlin state).
    private var pad: some View {
        TimelineView(.periodic(from: .now, by: 0.5)) { _ in
            padNow
        }
    }

    @ViewBuilder private var padNow: some View {
        let enabled = model.padEnabled()
        if let pin = model.pin {
            PinPadView(
                pad: pin, watch: watch, okEnabled: Int(pin.length) >= Int(PinRules.shared.MIN_DIGITS), enabled: enabled, key: key,
                onPress: { model.press(place: $0) }, onDelete: { model.delete() }, onOK: { model.ok() }
            )
        } else if let pattern = model.patternPadModel {
            PatternPadView(
                pad: pattern, watch: watch, showTrail: firstRun.sessions.showPatternTrail(), enabled: enabled,
                onBegin: { model.patternBegin() }, onTouch: { model.patternTouch(dot: $0) }, onEnd: { model.patternEnd() },
                onCancel: { model.patternCancel() }
            )
            .frame(maxWidth: 300)
            .padding(.horizontal, 24)
        }
    }

    private var others: some View {
        VStack(spacing: 4) {
            if model.checking {
                ProgressView().frame(minHeight: 44)
            }
            if model.flow.fingerprintOffered {
                Button { model.useFaceId() } label: {
                    Label(
                        IphoneFirstRunWords.shared.useFaceId(name: firstRun.biometricName),
                        systemImage: firstRun.touchId ? "touchid" : "faceid"
                    )
                    .padding(.horizontal, 8)
                }
                .buttonStyle(.bordered).controlSize(.large)
                .disabled(model.checking)
            }
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 24) { switchKind; forgot }
                VStack(spacing: 4) { switchKind; forgot }
            }
            .font(.subheadline)
            .padding(.horizontal, 24)
        }
    }

    private var switchKind: some View {
        Button(IphoneFirstRunWords.shared.useOther(pattern: model.pattern)) { model.switchKind() }
            .frame(minHeight: 44)
            .disabled(model.checking)
    }

    private var forgot: some View {
        Button(IphoneFirstRunWords.shared.forgot(pattern: model.pattern)) { firstRun.nav.repair(reason: RepairReason.forgot) }
            .frame(minHeight: 44)
    }
}
