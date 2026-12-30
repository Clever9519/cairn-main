import Shared
import SwiftUI
import UIKit

/*
 * Screen 12, Memories, on `IosMemories` as Android's `ui/MemoriesScreens.kt`: a row of cards above the albums, and a
 * player on black that shows each highlight for 4 seconds. A tap on the right goes on and on the left back, a held
 * finger pauses, Pause and Close stand at the top, a swipe down closes. With Reduce Motion the pictures change only on a
 * tap. A lock closes the player in Kotlin and takes this screen away.
 */

/// The cards, newest first, scrolling sideways.
struct MemoriesRow: View {
    let tab: IosPhotosTab
    let watch: KotlinWatch
    let onOpen: (String) -> Void
    @ScaledMetric(relativeTo: .headline) private var scaledWidth: CGFloat = 116
    private var width: CGFloat { min(max(scaledWidth, 116), 168) }

    var body: some View {
        let _ = watch.tick
        ScrollView(.horizontal, showsIndicators: false) {
            LazyHStack(alignment: .top, spacing: 10) {
                ForEach(tab.memories.cards, id: \.key) { card in
                    Button {
                        onOpen(card.key)
                    } label: {
                        MemoryCard(tab: tab, card: card)
                            .frame(width: width, height: width * 1.31)
                    }
                    .buttonStyle(.plain)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(card.label)
                    .accessibilityAddTraits(.isButton)
                }
            }
            .padding(.horizontal, 16)
        }
        .padding(.top, 4)
        .padding(.bottom, 10)
    }
}

/// White words over any picture, and over the empty card in light.
private struct MemoryCard: View {
    let tab: IosPhotosTab
    let card: IosMemoryCard

    var body: some View {
        ThumbView(key: card.key) { key, done in tab.memories.cover(key: key, onReady: done) }
            .overlay(alignment: .bottomLeading) {
                VStack(alignment: .leading, spacing: 0) {
                    if !card.onThisDay.isEmpty {
                        Text(card.onThisDay).font(.footnote).lineLimit(2)
                    }
                    Text(card.year).font(.headline).monospacedDigit().lineLimit(1)
                }
                .minimumScaleFactor(0.6)
                .foregroundStyle(.white)
                .padding(10)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(LinearGradient(colors: [.clear, .black.opacity(0.7)], startPoint: .top, endPoint: .bottom))
            }
            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
            .privacySensitive()
    }
}

struct MemoryPlayerScreen: View {
    let box: SessionBox<IosMemoryPlayer>
    let gallery: IosGallery
    let tab: IosPhotosTab

    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver
    @Environment(\.scenePhase) private var scenePhase
    @State private var pressedAt = Date()
    /// A finger is on the picture. The system sets it back itself, also when it takes the touch away.
    @GestureState private var holding = false
    @State private var video: ViewerTarget?

    private var player: IosMemoryPlayer { box.session }

    var body: some View {
        let _ = box.watch.tick
        let count = Int(player.count)
        let key: String? = player.currentKey
        // A picture's time starts once it is there.
        let ready: Bool = key.map { player.viewer.pageKind(key: $0) != 0 } ?? false
        let running: Bool = ready && !holding && video == nil && !reduceMotion && !voiceOver && scenePhase == .active
        GeometryReader { space in
            ZStack {
                Color.black.ignoresSafeArea()
                if let key {
                    // One element for VoiceOver: which highlight of which memory, and what can be done with it.
                    // Watched: this closure is kept, and Pause would keep its old name.
                    Watched(box.watch) {
                        Color.clear
                            .accessibilityElement()
                            .accessibilityLabel(player.spoken)
                            .accessibilityAction(named: "Next") { next() }
                            .accessibilityAction(named: "Back one") { player.back() }
                            .privacySensitive()
                    }
                    MemoryPicture(viewer: player.viewer, watch: box.watch, key: key, onOpenVideo: { openVideo() })
                        .id(key)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .contentShape(Rectangle())
            .gesture(touch(width: space.size.width))
        }
        .overlay(alignment: .top) { top(count: count) }
        .preferredColorScheme(.dark)
        .statusBarHidden()
        .task(id: running) {
            player.keepAwake(on: running && !player.paused)
            guard running else { return }
            var last = Date()
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(50))
                if Task.isCancelled { return }
                let now = Date()
                let ms = Int32(now.timeIntervalSince(last) * 1000)
                last = now
                if player.run(ms: ms) {
                    dismiss()
                    return
                }
            }
        }
        .onChange(of: holding) { _, down in if down { pressedAt = Date() } }
        .onChange(of: player.paused) { _, paused in player.keepAwake(on: running && !paused) }
        // Every highlight has gone (deleted, or a timer ran out).
        .onChange(of: count, initial: true) { _, now in if now == 0 { dismiss() } }
        .fullScreenCover(item: $video) { target in
            ViewerScreen(box: target.box, gallery: gallery, startKey: target.key, over: .grid(tab, inAlbum: false), fromMemory: true)
        }
    }

    private func top(count: Int) -> some View {
        VStack(spacing: 8) {
            HStack(spacing: 4) {
                ForEach(0..<count, id: \.self) { n in
                    GeometryReader { mark in
                        // A closure of its own: it must hear the player's progress itself.
                        Watched(box.watch) {
                            Capsule().fill(.white.opacity(0.35))
                                .overlay(alignment: .leading) {
                                    Capsule().fill(.white).frame(width: mark.size.width * CGFloat(player.mark(n: Int32(n))))
                                }
                        }
                    }
                    .frame(height: 3)
                }
            }
            .accessibilityHidden(true)
            HStack(spacing: 8) {
                Text(player.title)
                    .font(.headline)
                    .foregroundStyle(.white)
                    .shadow(color: .black.opacity(0.6), radius: 3)
                    .lineLimit(2)
                    .minimumScaleFactor(0.6)
                    .privacySensitive()
                Spacer(minLength: 8)
                // Nothing runs by itself with Reduce Motion or VoiceOver, so there is nothing to pause.
                if !reduceMotion && !voiceOver {
                    RoundGlassButton(name: player.paused ? "Play" : "Pause", symbol: player.paused ? "play.fill" : "pause.fill") {
                        player.paused.toggle()
                    }
                }
                RoundGlassButton(name: V.CLOSE, symbol: "xmark") { dismiss() }
            }
        }
        .padding(.horizontal, 16)
        .padding(.top, 8)
    }

    private func touch(width: CGFloat) -> some Gesture {
        DragGesture(minimumDistance: 0)
            .updating($holding) { _, down, _ in down = true }
            .onEnded { value in
                let held = Date().timeIntervalSince(pressedAt)
                let moved = value.translation
                if moved.height > 80 && moved.height > abs(moved.width) {
                    dismiss()
                } else if held < 0.35 && abs(moved.width) < 12 && abs(moved.height) < 12 {
                    // The left third goes back, the rest goes on.
                    if value.startLocation.x < width / 3 { player.back() } else { next() }
                }
            }
    }

    private func next() {
        if player.next() { dismiss() }
    }

    private func openVideo() {
        guard video == nil, let key = player.currentKey, let viewer = player.openVideo() else { return }
        video = ViewerTarget(key: key, box: ViewerBox(viewer))
    }
}

/// One highlight: the photo once decoded, its thumbnail meanwhile; a video is a still with "Open Video".
private struct MemoryPicture: View {
    let viewer: IosViewer
    let watch: KotlinWatch
    let key: String
    let onOpenVideo: () -> Void
    @State private var loader = ThumbLoader()

    var body: some View {
        let _ = watch.tick
        let kind = viewer.pageKind(key: key)
        ZStack {
            // The pictures say nothing themselves: the player says which highlight it is.
            if kind == 1, let photo = viewer.photo(key: key) {
                Image(uiImage: photo).resizable().scaledToFit()
                    .accessibilityHidden(true)
            } else if let image = loader.image {
                Image(uiImage: image).resizable().scaledToFit()
                    .accessibilityHidden(true)
            }
            if kind == 4 {
                Button(action: onOpenVideo) {
                    Label("Open Video", systemImage: "play.fill").frame(minHeight: 30).contentShape(.rect)
                }
                    .buttonStyle(.glass)
            }
        }
        .privacySensitive()
        .onAppear { loader.load(key) { done in viewer.thumbnail(key: key, onReady: done) } }
        .onDisappear { loader.stop() }
    }
}
