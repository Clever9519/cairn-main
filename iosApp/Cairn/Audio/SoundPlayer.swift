import AVFAudio
import Shared
import SwiftUI
import UIKit

/*
 * P33.12: plays one recording from memory (`IosSound`): the sound is never a decrypted file, and it is let go when the
 * player closes or the vault locks.
 */
@MainActor
@Observable
final class SoundPlayer {
    static let speeds: [(rate: Float, label: String)] = [(1, "1×"), (1.5, "1.5×"), (2, "2×"), (0.75, "0.75×")]

    let key: String
    private(set) var playing = false
    private(set) var failed = false
    private(set) var ready = false
    /// 0 to 1.
    private(set) var place = 0.0
    private(set) var speed = 0
    /// Its length in seconds, as recorded; an imported sound with no known length gets the player's.
    private(set) var seconds: Double

    @ObservationIgnored private let sound: IosSound
    @ObservationIgnored private var watch: KotlinWatch?
    @ObservationIgnored private var player: AVAudioPlayer?
    @ObservationIgnored private var following: Task<Void, Never>?
    @ObservationIgnored private var wantsPlay = true
    @ObservationIgnored private var closed = false

    init(key: String, sound: IosSound, durationMs: Int64) {
        self.key = key
        self.sound = sound
        seconds = Double(durationMs) / 1000
        watch = KotlinWatch { sound.watched() }
    }

    var tick: Int { watch?.tick ?? 0 }

    /// The bytes came, or the vault locked: called whenever the Kotlin side changes.
    func update() {
        guard !closed else { return }
        switch sound.state {
        case 1:
            guard player == nil, !failed else { return }
            guard let data = sound.data, let made = try? AVAudioPlayer(data: data, fileTypeHint: sound.typeHint) else {
                failed = true
                return
            }
            made.enableRate = true
            guard made.prepareToPlay() else {
                failed = true
                return
            }
            player = made
            ready = true
            if seconds <= 0 { seconds = made.duration }
            if wantsPlay { play() }
        case 2: failed = true
        case 3: close()
        default: break
        }
    }

    func toggle() { playing ? pause() : play() }

    func play() {
        guard let player, !closed else { return }
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .default)
        try? AVAudioSession.sharedInstance().setActive(true)
        player.rate = Self.speeds[speed].rate
        guard player.play() else {
            failed = true
            return
        }
        playing = true
        sound.playing(on: true)
        following?.cancel()
        following = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(80))
                guard let self, self.follow() else { return }
            }
        }
    }

    /// Where it is now; false once it has stopped by itself (its end, or a phone call).
    private func follow() -> Bool {
        guard let player, playing else { return false }
        readPlace(player)
        if player.isPlaying { return true }
        rest()
        return false
    }

    private func readPlace(_ player: AVAudioPlayer) {
        place = player.duration > 0 ? min(1, max(0, player.currentTime / player.duration)) : 0
    }

    func pause() {
        wantsPlay = false
        guard playing else { return }
        player?.pause()
        if let player { readPlace(player) }
        rest()
    }

    private func rest() {
        playing = false
        following?.cancel()
        following = nil
        sound.playing(on: false)
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    func seek(to fraction: Double) {
        guard let player else { return }
        player.currentTime = min(1, max(0, fraction)) * player.duration
        readPlace(player)
    }

    func skip(_ by: Double) {
        guard seconds > 0 else { return }
        seek(to: place + by / seconds)
    }

    func nextSpeed() {
        speed = (speed + 1) % Self.speeds.count
        player?.rate = Self.speeds[speed].rate
    }

    func close() {
        guard !closed else { return }
        closed = true
        if playing { rest() }
        player?.stop()
        player = nil
        ready = false
        watch?.close()
        watch = nil
        sound.close()
    }

    static func clock(_ seconds: Double) -> String {
        let s = Int(max(0, seconds).rounded())
        let tail = String(format: "%02d", s % 60)
        guard s >= 3600 else { return "\(s / 60):\(tail)" }
        let minutes = String(format: "%02d", s % 3600 / 60)
        return "\(s / 3600):\(minutes):\(tail)"
    }
}

/// The player under an open recording: the waveform to tap or drag, the times, speed, 15 seconds back and forward.
struct PlayerView: View {
    let player: SoundPlayer
    let tab: IosAudioTab

    var body: some View {
        let _ = player.tick
        VStack(spacing: 10) {
            if player.failed {
                Text(T.NOT_PLAYED).font(.subheadline).foregroundStyle(Palette.rose).frame(maxWidth: .infinity, alignment: .leading)
            } else {
                WaveformBar(key: player.key, place: player.place, tab: tab) { player.seek(to: $0) }
                    .frame(height: 56)
                    .accessibilityElement()
                    .accessibilityLabel("Position")
                    .accessibilityValue("\(SoundPlayer.clock(player.place * player.seconds)) of \(SoundPlayer.clock(player.seconds))")
                    .accessibilityAdjustableAction { direction in player.skip(direction == .increment ? 15 : -15) }
                HStack {
                    Text(SoundPlayer.clock(player.place * player.seconds))
                    Spacer()
                    Text(SoundPlayer.clock(player.seconds))
                }
                .font(.caption).monospacedDigit().foregroundStyle(Palette.muted)
                .accessibilityHidden(true)
                // The buttons close up where the row is narrower than they are wide apart (the smallest iPhone).
                ViewThatFits(in: .horizontal) {
                    buttons(spacing: 22)
                    buttons(spacing: 8)
                }
                .buttonStyle(.borderless)
                .tint(.primary)
                .disabled(!player.ready)
                .dynamicTypeSize(...DynamicTypeSize.xxLarge)
            }
        }
        .onAppear { player.update() }
        .onChange(of: player.tick) { _, _ in player.update() }
    }

    private func buttons(spacing: CGFloat) -> some View {
        HStack(spacing: spacing) {
            Button { player.nextSpeed() } label: {
                Text(SoundPlayer.speeds[player.speed].label).font(.subheadline.weight(.semibold)).monospacedDigit().frame(width: 52, height: 44)
            }
            .accessibilityLabel("Playback speed \(SoundPlayer.speeds[player.speed].label)")
            Button { player.skip(-15) } label: { Image(systemName: "gobackward.15").font(.title2).frame(width: 44, height: 44) }
                .accessibilityLabel("Back 15 seconds")
            Button { player.toggle() } label: {
                Image(systemName: player.playing ? "pause.fill" : "play.fill")
                    .font(.title2)
                    .foregroundStyle(Palette.onEmber)
                    .contentTransition(.symbolEffect(.replace))
                    .frame(width: 56, height: 56)
                    .background(Palette.emberFill, in: Circle())
            }
            .accessibilityLabel(player.playing ? T.PAUSE : T.PLAY)
            Button { player.skip(15) } label: { Image(systemName: "goforward.15").font(.title2).frame(width: 44, height: 44) }
                .accessibilityLabel("Forward 15 seconds")
            Color.clear.frame(width: 52, height: 1)
        }
    }
}

/// The recording's waveform (white bars on black, used as a mask), its played part in Ember. An imported sound has none:
/// an even line of bars then.
private struct WaveformBar: View {
    let key: String
    let place: Double
    let tab: IosAudioTab
    let onSeek: (Double) -> Void
    @State private var loader = ThumbLoader()

    var body: some View {
        GeometryReader { space in
            let width = space.size.width
            ZStack(alignment: .leading) {
                Rectangle().fill(Color(.tertiaryLabel))
                Rectangle().fill(Palette.ember).frame(width: max(0, width * place))
            }
            .mask {
                if let image = loader.image {
                    Image(uiImage: image).resizable().frame(width: width, height: space.size.height).luminanceToAlpha()
                } else {
                    HStack(spacing: 3) {
                        ForEach(0..<48, id: \.self) { _ in Capsule().frame(maxWidth: .infinity).frame(height: 14) }
                    }
                }
            }
            .contentShape(Rectangle())
            .highPriorityGesture(
                DragGesture(minimumDistance: 6).onChanged { value in if width > 0 { onSeek(value.location.x / width) } }
            )
            .onTapGesture { point in if width > 0 { onSeek(point.x / width) } }
        }
        .onAppear { loader.load(key) { done in tab.waveform(key: key, onReady: done) } }
        .onDisappear { loader.stop() }
    }
}
