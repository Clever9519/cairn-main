import AVFoundation
import AVKit
import Shared
import SwiftUI
import UIKit

/*
 * P33.10b: a video in the viewer (board "viewer", video page). Build 16: its own controls (play, scrub, time, mute).
 * The video plays **from memory, never from a decrypted file** (rule 6 on iPhone): the player is given a URL of the
 * app's own scheme, and `VideoLoader` answers each of its requests with bytes `IosVideo` decrypts chunk by chunk. No
 * player exists until the page is the one on screen; leaving the page, closing the viewer or a lock stops it and closes
 * the item. While it plays, the idle lock waits and the screen stays on. AirPlay is off. A type Apple's player cannot
 * play (MKV, WebM) says so, and Share opens it in another app.
 */

/// Answers the player's requests from `IosVideo`, on its own serial queue. Each answer is at most `chunkCap` bytes:
/// the player asks again from where it stopped, so it never holds the whole video at once.
final class VideoLoader: NSObject, AVAssetResourceLoaderDelegate, @unchecked Sendable {
    private let video: IosVideo
    let queue = DispatchQueue(label: "cairn.video.loader")
    private static let chunk: Int64 = 256 * 1024
    private static let chunkCap: Int64 = 4 * 1024 * 1024

    init(video: IosVideo) {
        self.video = video
    }

    func resourceLoader(
        _ resourceLoader: AVAssetResourceLoader,
        shouldWaitForLoadingOfRequestedResource loadingRequest: AVAssetResourceLoadingRequest
    ) -> Bool {
        let length = video.length()
        guard length >= 0 else {
            loadingRequest.finishLoading(with: NSError(domain: "Cairn", code: 1))
            return true
        }
        if let info = loadingRequest.contentInformationRequest {
            info.contentType = video.contentType
            info.contentLength = length
            info.isByteRangeAccessSupported = true
        }
        if let data = loadingRequest.dataRequest {
            var offset = data.currentOffset != 0 ? data.currentOffset : data.requestedOffset
            let wanted: Int64 = data.requestsAllDataToEndOfResource ? length : min(length, data.requestedOffset + Int64(data.requestedLength))
            let end = min(wanted, offset + VideoLoader.chunkCap)
            while offset < end {
                if loadingRequest.isCancelled { return true }
                let count = Int32(min(VideoLoader.chunk, end - offset))
                guard let bytes = video.read(offset: offset, count: count) else {
                    loadingRequest.finishLoading(with: NSError(domain: "Cairn", code: 2))
                    return true
                }
                let piece = bytes as Data
                if piece.isEmpty { break }
                data.respond(with: piece)
                offset += Int64(piece.count)
            }
        }
        loadingRequest.finishLoading()
        return true
    }

    func resourceLoader(_ resourceLoader: AVAssetResourceLoader, didCancel loadingRequest: AVAssetResourceLoadingRequest) {}
}

/// One video page's player, made when the page is on screen and closed when it goes.
@MainActor
@Observable
final class VideoBox {
    let video: IosVideo
    let player: AVPlayer?
    @ObservationIgnored private let loader: VideoLoader
    private(set) var failed = false
    /// Played at least once: until then the page shows its own large play button (Owner, build 13).
    private(set) var started = false
    /// Playing or about to (buffering); drives the page's controls and the viewer's bars.
    private(set) var isPlaying = false
    private(set) var position: Double = 0
    private(set) var duration: Double = 0
    private(set) var muted = false
    @ObservationIgnored private var playing = false

    init(video: IosVideo) {
        self.video = video
        let loader = VideoLoader(video: video)
        self.loader = loader
        if video.canPlay, let url = URL(string: video.url) {
            let asset = AVURLAsset(url: url)
            asset.resourceLoader.setDelegate(loader, queue: loader.queue)
            let player = AVPlayer(playerItem: AVPlayerItem(asset: asset))
            player.allowsExternalPlayback = false
            player.preventsDisplaySleepDuringVideoPlayback = true
            // Sound even with the Ring/Silent switch on silent, as a video app plays (build 13 had none: the app's
            // default audio follows that switch). The session starts only when the video plays.
            try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
            self.player = player
        } else {
            player = nil
        }
    }

    /// Reads the player's state (polled by the page), hands the idle lock and the screen to Kotlin as it starts and
    /// stops, and notices a failure. A value is written only when it changed, so a paused video redraws nothing.
    func sync() {
        guard let player else { return }
        if player.currentItem?.status == .failed, !failed {
            failed = true
        }
        let status = player.timeControlStatus
        let now = status == .playing
        if now != playing {
            playing = now
            if now { started = true }
            video.playing(on: now)
        }
        let busy = status != .paused
        if busy != isPlaying { isPlaying = busy }
        let at = player.currentTime().seconds
        if at.isFinite, at != position { position = at }
        if let length = player.currentItem?.duration.seconds, length.isFinite, length > 0, length != duration {
            duration = length
        }
    }

    /// The large play button, and Play in the controls (from the start again once the video ended).
    func play() {
        guard let player else { return }
        try? AVAudioSession.sharedInstance().setActive(true)
        if duration > 0, position >= duration - 0.25 {
            player.seek(to: .zero)
            position = 0
        }
        started = true
        player.play()
        sync()
    }

    func togglePlay() {
        guard let player else { return }
        if player.timeControlStatus == .paused {
            play()
        } else {
            player.pause()
            sync()
        }
    }

    func seek(to seconds: Double) {
        guard let player else { return }
        position = seconds
        player.seek(to: CMTime(seconds: seconds, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
    }

    func toggleMute() {
        guard let player else { return }
        player.isMuted.toggle()
        muted = player.isMuted
    }

    func close() {
        player?.pause()
        player?.replaceCurrentItem(with: nil)
        video.close()
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }
}

/// The player's picture, filling the page and fitted whole (no crop), drawn by an AVPlayerLayer.
private struct PlayerSurface: UIViewRepresentable {
    let player: AVPlayer

    func makeUIView(context: Context) -> VideoLayerView {
        let view = VideoLayerView()
        view.backgroundColor = .black
        view.isUserInteractionEnabled = false
        view.playerLayer.videoGravity = .resizeAspect
        view.playerLayer.player = player
        return view
    }

    func updateUIView(_ view: VideoLayerView, context: Context) {
        if view.playerLayer.player !== player { view.playerLayer.player = player }
    }
}

private final class VideoLayerView: UIView {
    override class var layerClass: AnyClass { AVPlayerLayer.self }
    var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }
}

/*
 * Build 15 (Owner): Apple's controls covered the video, and the video was padded clear of the bars, so it was
 * small and cut. Now the video fills the screen, fitted whole. While it plays the viewer's bars fade out and the
 * page's own controls (play, position, time, sound) sit at the bottom; they fade after 3 seconds and a tap brings
 * them back. Paused, the viewer's bars come back and the controls sit just above them. A tap on a paused video
 * hides both, for a clean look.
 *
 * Build 17 (Owner): the play mark could not be tapped, so no video played. It was a plain button with glass as its
 * look, and such a button may take no touch. Now nothing depends on the mark: it is only a picture, and a tap anywhere
 * on a video that has not played yet plays it.
 */
struct VideoPage: View {
    let viewer: IosViewer
    let watch: KotlinWatch
    let key: String
    /// Only the page on screen gets a player; its neighbours show the first frame.
    let current: Bool
    /// Share for a video Apple's player cannot play; nil over Recently Deleted.
    let onShare: (() -> Void)?
    /// The viewer's top and bottom bars: hidden while this video plays.
    @Binding var barsHidden: Bool

    @State private var box: VideoBox?
    /// The page's controls on screen.
    @State private var shown = true
    /// A drag on the position bar, as a share of the length, until it ends.
    @State private var scrubbing: Double?
    /// Bumped to start a new 3 second wait before the controls fade.
    @State private var hideSoon = 0

    var body: some View {
        let _ = watch.tick
        ZStack {
            if current, let box, let player = box.player, !box.failed {
                PlayerSurface(player: player)
                    .accessibilityLabel("Video")
                if !box.started { PlayMark(large: true) }
                Color.clear
                    .contentShape(Rectangle())
                    .onTapGesture { tapped() }
                    .accessibilityElement()
                    .accessibilityLabel(box.started ? "Show Controls" : "Play")
                    .accessibilityAddTraits(.isButton)
                    .accessibilityAction { tapped() }
                    .accessibilityHidden(box.started && shown)
                if box.started && shown {
                    controls(box)
                        .transition(.opacity)
                }
            } else {
                ThumbView(key: key) { k, done in viewer.thumbnail(key: k, onReady: done) }
                    .aspectRatio(1, contentMode: .fit)
                    .accessibilityHidden(true)
                if !cantPlay {
                    // A video always shows a play mark until it plays, so a swipe tells it from a photo (build 13).
                    PlayMark(large: true)
                    if current {
                        Color.clear
                            .contentShape(Rectangle())
                            .onTapGesture { tapped() }
                            .accessibilityElement()
                            .accessibilityLabel("Play")
                            .accessibilityAddTraits(.isButton)
                            .accessibilityAction { tapped() }
                    }
                }
                if cantPlay, let box {
                    VStack(spacing: 12) {
                        Text(box.player == nil ? W.VIDEO_CANT_PLAY : W.VIDEO_FAILED)
                            .font(.subheadline.weight(.medium))
                            .multilineTextAlignment(.center)
                        if let onShare {
                            Button(W.SHARE, systemImage: "square.and.arrow.up", action: onShare)
                                .buttonStyle(.glass)
                        }
                    }
                    .foregroundStyle(.white)
                    .padding(16)
                    .background(.black.opacity(0.6), in: RoundedRectangle(cornerRadius: 18))
                    .padding(24)
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .onAppear { if current { open() } }
        .onChange(of: current) { _, now in if now { open() } else { shut() } }
        .onChange(of: box?.isPlaying ?? false) { _, now in playingChanged(now) }
        .onDisappear { shut() }
        .task(id: current) {
            guard current else { return }
            while !Task.isCancelled {
                box?.sync()
                try? await Task.sleep(for: .milliseconds(250))
            }
        }
        .task(id: hideSoon) {
            guard hideSoon > 0 else { return }
            try? await Task.sleep(for: .seconds(3))
            guard !Task.isCancelled, box?.isPlaying == true, scrubbing == nil else { return }
            withAnimation(.easeInOut(duration: 0.25)) { shown = false }
        }
    }

    /// One glass bar: play or pause, the time played, the position bar, the time left, and sound on or off.
    private func controls(_ box: VideoBox) -> some View {
        let length = box.duration
        let at: Double = scrubbing.map { $0 * length } ?? box.position
        let share: Double = length > 0 ? at / length : 0
        let left: Double = max(0, length - at)
        let room: CGFloat = barsHidden ? 10 : VideoPage.barRoom
        let bottom: CGFloat = VideoPage.homeInset + room
        return VStack {
            Spacer(minLength: 0)
            HStack(spacing: 10) {
                Button { box.togglePlay() } label: {
                    Image(systemName: box.isPlaying ? "pause.fill" : "play.fill")
                        .font(.title3)
                        .frame(width: 36, height: 36)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(box.isPlaying ? "Pause" : "Play")
                Text(VideoPage.clock(at))
                    .font(.caption.monospacedDigit())
                Scrubber(share: share, label: VideoPage.clock(at)) { value in
                    scrubbing = value
                } onEnd: { value in
                    box.seek(to: value * length)
                    scrubbing = nil
                    hideSoon += 1
                }
                Text("-" + VideoPage.clock(left))
                    .font(.caption.monospacedDigit())
                Button { box.toggleMute() } label: {
                    Image(systemName: box.muted ? "speaker.slash.fill" : "speaker.wave.2.fill")
                        .font(.body)
                        .frame(width: 36, height: 36)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(box.muted ? "Sound on" : "Sound off")
            }
            .foregroundStyle(.white)
            // The times stop growing where they would leave no position bar.
            .dynamicTypeSize(...DynamicTypeSize.xxLarge)
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            // The glass lies behind and takes no touch, so every touch reaches the buttons and the position bar.
            .background { Color.clear.glassEffect(.regular, in: Capsule()).allowsHitTesting(false) }
            .padding(.horizontal, 12)
            .padding(.bottom, bottom)
        }
    }

    /// Playing hides the viewer's bars; a pause (or the end) brings them and the controls back.
    private func playingChanged(_ now: Bool) {
        withAnimation(.easeInOut(duration: 0.25)) {
            shown = true
            barsHidden = now
        }
        if now { hideSoon += 1 }
    }

    /// The first tap plays the video. After that a tap shows or hides the controls; on a paused video the viewer's bars
    /// go with them.
    private func tapped() {
        if box == nil { open() }
        guard let box else { return }
        guard box.started else {
            box.play()
            return
        }
        withAnimation(.easeInOut(duration: 0.25)) {
            shown.toggle()
            if !box.isPlaying { barsHidden = !shown }
        }
        if shown { hideSoon += 1 }
    }

    /// The page on screen holds a video Apple's player cannot play, or one that failed.
    private var cantPlay: Bool {
        guard current, let box else { return false }
        return box.player == nil || box.failed
    }

    /// Room for the viewer's bottom bar (its buttons and padding) when it shows.
    static let barRoom: CGFloat = 72

    /// The home indicator's height: the pager draws under it, so the controls keep clear of it themselves.
    static var homeInset: CGFloat {
        let scene = UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .first { $0.activationState == .foregroundActive }
        return scene?.keyWindow?.safeAreaInsets.bottom ?? 0
    }

    static func clock(_ seconds: Double) -> String {
        let total = seconds.isFinite ? max(0, Int(seconds)) : 0
        let hours = total / 3600
        let minutes = (total % 3600) / 60
        let rest = total % 60
        if hours > 0 { return String(format: "%d:%02d:%02d", hours, minutes, rest) }
        return String(format: "%d:%02d", minutes, rest)
    }

    private func open() {
        guard box == nil, let video = viewer.video(key: key) else { return }
        shown = true
        box = VideoBox(video: video)
    }

    /// Leaving a video that had its player gives the viewer its bars back.
    private func shut() {
        guard let box else { return }
        box.close()
        self.box = nil
        scrubbing = nil
        if barsHidden { barsHidden = false }
    }
}

/// The position bar: drag anywhere on it to move through the video.
private struct Scrubber: View {
    let share: Double
    let label: String
    let onDrag: (Double) -> Void
    let onEnd: (Double) -> Void

    var body: some View {
        GeometryReader { space in
            let width: CGFloat = max(space.size.width, 1)
            let done: CGFloat = width * CGFloat(min(max(share, 0), 1))
            ZStack(alignment: .leading) {
                Capsule().fill(.white.opacity(0.3)).frame(height: 4)
                Capsule().fill(.white).frame(width: done, height: 4)
                Circle().fill(.white).frame(width: 14, height: 14).offset(x: done - 7)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { value in onDrag(Scrubber.part(value.location.x, of: width)) }
                    .onEnded { value in onEnd(Scrubber.part(value.location.x, of: width)) }
            )
        }
        .frame(height: 36)
        .accessibilityElement()
        .accessibilityLabel("Position")
        .accessibilityValue(label)
        .accessibilityAdjustableAction { direction in
            switch direction {
            case .increment: onEnd(min(1, share + 0.05))
            case .decrement: onEnd(max(0, share - 0.05))
            @unknown default: break
            }
        }
    }

    private static func part(_ x: CGFloat, of width: CGFloat) -> Double {
        min(max(Double(x / width), 0), 1)
    }
}

/// The round play mark on a video until it plays. Only a picture: the page around it takes the tap.
struct PlayMark: View {
    let large: Bool

    var body: some View {
        Image(systemName: "play.fill")
            .font(large ? .largeTitle : .title3)
            .foregroundStyle(.white)
            .frame(width: large ? 84 : 44, height: large ? 84 : 44)
            .glassEffect(.regular, in: Circle())
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }
}
