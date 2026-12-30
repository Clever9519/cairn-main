import Shared
import SwiftUI

/*
 * What was said, under a recording's player (Owner's screen 20), as Android ui/RecordingPage.kt, on
 * `IosTranscriptPage`: the lines with their times, the one being said marked and kept in view, a tap plays from there, a
 * hold copies it. Where there are no lines it says why. The words are drawn from Kotlin and never kept here.
 */
struct SpokenWords: View {
    let gallery: IosGallery
    let tab: IosAudioTab
    let player: SoundPlayer
    /// How tall the words may grow before they scroll.
    var most: CGFloat = 220
    /// Closes the sheet these words are in, for "Turn On": Smart Search opens once it is gone (`SmartDoor`).
    var onLeave: (() -> Void)? = nil
    @State private var words: SessionBox<IosTranscriptPage>?

    var body: some View {
        Group {
            if let words {
                SpokenList(gallery: gallery, box: words, player: player, most: most, onLeave: onLeave)
            } else {
                Color.clear.frame(height: 1)
            }
        }
        .onAppear { open() }
        .onDisappear { close() }
        .onChange(of: player.key) { _, _ in
            close()
            open()
        }
    }

    private func open() {
        guard words == nil, let made = tab.openTranscriptPage(key: player.key) else { return }
        words = SessionBox(made, read: { made.watched() }, close: { made.close() })
    }

    private func close() {
        words?.close()
        words = nil
    }
}

private struct SpokenList: View {
    let gallery: IosGallery
    let box: SessionBox<IosTranscriptPage>
    let player: SoundPlayer
    let most: CGFloat
    let onLeave: (() -> Void)?

    private var page: IosTranscriptPage { box.session }

    var body: some View {
        let _ = box.watch.tick
        let _ = player.tick
        let current = page.current(positionMs: Int64(player.place * player.seconds * 1000))
        VStack(alignment: .leading, spacing: 6) {
            if let card = page.card {
                VStack(alignment: .leading, spacing: 4) {
                    if let title = card.title { Text(title).font(.subheadline.weight(.semibold)) }
                    Text(card.text).font(.subheadline).foregroundStyle(Palette.muted)
                    if let action = card.action {
                        Button {
                            if let onLeave {
                                SmartDoor.ask()
                                onLeave()
                            } else {
                                gallery.openSmartFeatures()
                            }
                        } label: {
                            Text(action).frame(minHeight: 44).contentShape(.rect)
                        }
                        .buttonStyle(.borderless)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            } else {
                SpokenRows(box: box, player: player, most: most, current: current, tick: box.watch.tick)
            }
            if let notice = page.notice {
                Label(notice, systemImage: "doc.on.clipboard").font(.footnote).foregroundStyle(Palette.muted)
            }
        }
        .onChange(of: player.playing) { _, playing in
            if playing { page.played() }
        }
        .onChange(of: page.notice) { _, said in
            guard let said else { return }
            AccessibilityNotification.Announcement(said).post()
            Task {
                try? await Task.sleep(for: .seconds(4))
                page.dismissNotice()
            }
        }
        // Still being written down: look again, so it arrives here.
        .task {
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(5))
                if !Task.isCancelled, page.waiting { page.reload() }
            }
        }
    }
}

/// The lines themselves. Its inputs are all that can change it, so the player's clock does not remake them.
private struct SpokenRows: View {
    @Environment(\.dynamicTypeSize) private var textSize
    let box: SessionBox<IosTranscriptPage>
    let player: SoundPlayer
    let most: CGFloat
    let current: Int32
    let tick: Int
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @ScaledMetric private var grown: CGFloat = 1

    private var page: IosTranscriptPage { box.session }

    var body: some View {
        let lines = page.lines
        let tallest: CGFloat = most * min(grown, 1.6)
        let whole: CGFloat = CGFloat(lines.count) * 44 * min(grown, 2.5)
        ScrollViewReader { scroll in
            ScrollView {
                LazyVStack(spacing: 0) {
                    ForEach(lines, id: \.index) { line in
                        row(line, current: line.index == current).id(line.index)
                    }
                }
            }
            // Its own height while short, so a few lines leave no gap.
            .frame(height: min(tallest, whole))
            .onScrollPhaseChange { _, phase in
                if phase == .interacting { page.scrolledByHand() }
            }
            .onChange(of: current) { _, now in follow(scroll, now) }
            .onAppear { follow(scroll, current) }
        }
        .privacySensitive()
    }

    private func follow(_ scroll: ScrollViewProxy, _ current: Int32) {
        guard current >= 0, page.follows else { return }
        withAnimation(reduceMotion ? nil : .default) { scroll.scrollTo(current, anchor: .center) }
    }

    private func row(_ line: IphoneSpokenLine, current: Bool) -> some View {
        Button {
            let at = page.playFrom(index: line.index)
            guard at >= 0, player.seconds > 0 else { return }
            player.seek(to: Double(at) / 1000 / player.seconds)
            if !player.playing { player.play() }
        } label: {
            // At the accessibility text sizes the time stands above the words.
            let layout = textSize.isAccessibilitySize
                ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2))
                : AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: 10))
            layout {
                Text(line.time)
                    .font(.footnote.weight(current ? .bold : .regular))
                    .monospacedDigit()
                    .foregroundStyle(current ? Palette.ember : Palette.muted)
                    .frame(minWidth: 40, alignment: .leading)
                Text(verbatim: line.text)
                    .font(.subheadline.weight(current ? .semibold : .regular))
                    .foregroundStyle(current ? Color.primary : Palette.muted)
                    .multilineTextAlignment(.leading)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.horizontal, 8)
            .padding(.vertical, 8)
            .frame(minHeight: 44)
            .background(current ? Palette.ember.opacity(0.15) : Color.clear, in: .rect(cornerRadius: 10))
            .contentShape(.rect)
        }
        .buttonStyle(.borderless)
        .contextMenu {
            Button(page.copyWord, systemImage: "doc.on.doc") { page.takeLine(index: line.index) }
        }
        .accessibilityHint(page.playFromHere)
        .accessibilityValue(current ? page.beingSaid : "")
        .accessibilityAction(named: page.copyWord) { page.takeLine(index: line.index) }
    }
}
