import Shared
import SwiftUI
import UIKit

/*
 * P33.12: the recorder. It starts at once; the sound is encrypted as it comes and is never a file. Close asks before it
 * throws anything away; leaving the app saves first, then the vault locks (iPhone rule 5). After 30 seconds without a
 * touch the page goes dark; a tap brings it back.
 * P33.24: a round stop button in the middle, as in Voice Memos, and a round glass pause beside it.
 */
struct RecorderScreen: View {
    let box: SessionBox<IosRecorder>
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @State private var askDiscard = false
    @State private var dark = false
    @State private var touches = 0
    @State private var closing = false

    private var recorder: IosRecorder { box.session }

    var body: some View {
        let _ = box.watch.tick
        let paused = recorder.status == 2
        NavigationStack {
            ScrollView {
                VStack(spacing: 20) {
                    Text(recorder.statusText ?? " ")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(paused ? Palette.muted : Palette.rose)
                    Text(recorder.timeText)
                        .font(.system(size: 64, weight: .semibold, design: .rounded)).monospacedDigit()
                        .minimumScaleFactor(0.5).lineLimit(1)
                        .accessibilityLabel("Length \(recorder.timeText)")
                    LiveBars(levels: recorder.levels.map(\.floatValue), paused: paused).frame(height: 90).accessibilityHidden(true)
                    if let problem = recorder.problem {
                        VStack(spacing: 10) {
                            Text(problem).font(.subheadline).foregroundStyle(Palette.rose).multilineTextAlignment(.center)
                            if recorder.needsPermission {
                                SecondButton(title: T.OPEN_SETTINGS) {
                                    if let settings = URL(string: UIApplication.openSettingsURLString) { openURL(settings) }
                                }
                            }
                        }
                    } else {
                        fields
                    }
                }
                .padding(20)
            }
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle(T.NEW_RECORDING)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(recorder.active ? W.DISCARD : T.CLOSE, systemImage: "xmark") {
                        if recorder.active { askDiscard = true } else { dismiss() }
                    }
                    .disabled(recorder.status == 3)
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button(recorder.favourite ? W.UNFAVOURITE : W.FAVOURITE, systemImage: recorder.favourite ? "heart.fill" : "heart") {
                        recorder.changeFavourite(on: !recorder.favourite)
                    }
                    .disabled(!recorder.active)
                }
            }
            .safeAreaInset(edge: .bottom) { controls(paused) }
        }
        .confirmationDialog(T.DISCARD_RECORDING, isPresented: $askDiscard, titleVisibility: .visible) {
            Button(W.DISCARD, role: .destructive) {
                closing = true
                recorder.discard()
            }
            Button(T.KEEP_RECORDING, role: .cancel) {}
        } message: {
            Text(T.DISCARD_RECORDING_LINE)
        }
        .overlay {
            if dark {
                Color.black.opacity(0.94).ignoresSafeArea()
                    .overlay { Text(recorder.timeText).font(.title2).monospacedDigit().foregroundStyle(.white.opacity(0.35)) }
                    .onTapGesture { touches += 1 }
                    .accessibilityAddTraits(.isButton)
                    .accessibilityLabel("Show the recorder")
            }
        }
        .simultaneousGesture(TapGesture().onEnded { touches += 1 })
        .task(id: touches) {
            dark = false
            try? await Task.sleep(for: .seconds(30))
            if !Task.isCancelled, recorder.active, !askDiscard { dark = true }
        }
        .interactiveDismissDisabled()
        .onAppear { recorder.start() }
        .onChange(of: recorder.savedCount) { _, _ in dismiss() }
        .onChange(of: recorder.status) { _, now in
            if now == 0 {
                dark = false
                // Discarded, with nothing to say.
                if closing, recorder.problem == nil { dismiss() }
            }
        }
        .onDisappear { box.close() }
    }

    private var fields: some View {
        VStack(spacing: 0) {
            TextField(T.AUTOMATIC_NAME, text: Binding(get: { recorder.name }, set: { recorder.changeName(text: $0) }))
                .padding(14)
                .accessibilityLabel(W.NAME)
            Divider().padding(.leading, 14)
            TextField(W.ADD_A_NOTE, text: Binding(get: { recorder.note }, set: { recorder.changeNote(text: $0) }), axis: .vertical)
                .lineLimit(1...5)
                .padding(14)
                .accessibilityLabel(T.NOTE)
        }
        .autocorrectionDisabled()
        .writingToolsBehavior(.disabled)
        .privacySensitive()
        .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .disabled(!recorder.active)
    }

    /// The buttons keep their place while the recording is sealed: they are only greyed.
    private func controls(_ paused: Bool) -> some View {
        let sealing: Bool = recorder.status == 3
        return VStack(spacing: 12) {
            if sealing {
                HStack(spacing: 8) {
                    ProgressView()
                    Text(T.SAVING)
                }
            }
            if sealing || recorder.active {
                roundButtons(paused)
                    .disabled(sealing)
            } else if recorder.problem != nil, !recorder.needsPermission {
                MainButton(title: T.RECORD) { recorder.start() }
            }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 12)
    }

    /// Stop in the middle; the empty room on the right keeps it there.
    private func roundButtons(_ paused: Bool) -> some View {
        HStack(spacing: 40) {
            PauseButton(paused: paused) { recorder.pause() }
            Button { recorder.stop() } label: { Text(T.STOP_AND_SAVE) }
                .buttonStyle(StopButtonStyle())
                .accessibilityLabel(T.STOP_AND_SAVE)
            Color.clear.frame(width: 56, height: 56).accessibilityHidden(true)
        }
    }
}

/// The round glass button left of stop.
private struct PauseButton: View {
    let paused: Bool
    let action: () -> Void
    @Environment(\.isEnabled) private var enabled

    var body: some View {
        Button(action: action) {
            Image(systemName: paused ? "mic.fill" : "pause.fill")
                .font(.system(size: 22, weight: .semibold))
                .contentTransition(.symbolEffect(.replace))
                .frame(width: 56, height: 56)
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .glassEffect(.regular.interactive(), in: Circle())
        .opacity(enabled ? 1 : 0.4)
        .animation(.default, value: paused)
        .accessibilityLabel(paused ? T.RESUME : T.PAUSE)
    }
}

/// A ring with a red square that shrinks a little under the finger. The words are only for VoiceOver.
private struct StopButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        StopFace(pressed: configuration.isPressed)
    }
}

private struct StopFace: View {
    let pressed: Bool
    @Environment(\.isEnabled) private var enabled

    var body: some View {
        ZStack {
            Circle().strokeBorder(Palette.muted, lineWidth: 4)
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(Palette.rose)
                .frame(width: 34, height: 34)
                .scaleEffect(pressed ? 0.85 : 1)
                .animation(.easeOut(duration: 0.2), value: pressed)
        }
        .frame(width: 80, height: 80)
        .contentShape(Circle())
        .opacity(enabled ? 1 : 0.4)
    }
}

/// The last seconds' loudness, newest on the right.
private struct LiveBars: View {
    let levels: [Float]
    let paused: Bool

    var body: some View {
        Canvas { context, size in
            let slots = 60
            let slot = size.width / CGFloat(slots)
            let shown = levels.suffix(slots)
            for (i, level) in shown.enumerated() {
                let tall = max(slot * 0.5, CGFloat(level) * size.height)
                let x = size.width - CGFloat(shown.count - i) * slot
                let box = CGRect(x: x, y: (size.height - tall) / 2, width: slot * 0.6, height: tall)
                let bar = Path(roundedRect: box, cornerRadius: slot * 0.3)
                context.fill(bar, with: .color(paused ? Palette.muted : Palette.ember))
            }
        }
    }
}
