import Shared
import SwiftUI

/*
 * A recording found, played in its row as on the Audio tab: its circle opens and closes the tab's own player under it,
 * with the words and the note. The rest of the row opens the recording's page (`SearchRecording`).
 */

/// The one recording open in Search. The page closes it wherever the Audio tab closes its own.
@MainActor
@Observable
final class SearchSound {
    private(set) var player: SoundPlayer?

    /// Opens and plays [key] in place of what was open; a second time closes it.
    func toggle(_ key: String, on tab: IosAudioTab) {
        let same: Bool = player?.key == key
        close()
        guard !same, let row = tab.recording(key: key), let sound = tab.sound(key: key) else { return }
        player = SoundPlayer(key: key, sound: sound, durationMs: row.durationMs)
    }

    func pause() { player?.pause() }

    func close() {
        player?.close()
        player = nil
    }
}

struct SearchSoundRow: View {
    let gallery: IosGallery
    let tab: IosAudioTab
    /// The results' own: this row is drawn again as they are.
    let watch: KotlinWatch
    let sound: SearchSound
    let row: IphoneSearchRow
    let taps: SearchTaps

    var body: some View {
        let _ = watch.tick
        let open: SoundPlayer? = sound.player?.key == row.key ? sound.player : nil
        VStack(alignment: .leading, spacing: 10) {
            // The hold is on this line only: a hold on a spoken line under the player copies that line.
            line(open: open != nil).contextMenu { taps.hold(row.kind, row.key, row.favourite) }
            if let open { under(open) }
        }
    }

    private func line(open: Bool) -> some View {
        let word: String = open ? T.CLOSE : T.PLAY
        return HStack(spacing: 4) {
            Button { taps.play(row.key) } label: {
                Image(systemName: open ? "chevron.down.circle.fill" : "play.circle.fill")
                    .font(.title2)
                    .foregroundStyle(open ? Palette.muted : Palette.ember)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(.rect)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("\(word), \(row.title)")
            Button { taps.row(row) } label: {
                SearchRowWords(row: row).frame(minHeight: 44).contentShape(.rect)
            }
            .buttonStyle(.plain)
        }
        // The circle stands under the other rows' symbols, and the names in one line with theirs.
        .padding(.leading, -10)
    }

    /// What the Audio tab has under an open recording.
    @ViewBuilder private func under(_ player: SoundPlayer) -> some View {
        let note: String = tab.recording(key: row.key)?.note ?? ""
        PlayerView(player: player, tab: tab)
        Button { taps.note(row.key) } label: {
            Text(note.isEmpty ? W.ADD_A_NOTE : note).frame(minHeight: 44).contentShape(.rect)
        }
        .buttonStyle(.borderless)
        .font(.subheadline)
        .multilineTextAlignment(.leading)
        .lineLimit(4)
        if tab.showsText {
            SpokenWords(gallery: gallery, tab: tab, player: player)
            Button { taps.showText(row.key) } label: {
                Label(S.SHOW_TEXT, systemImage: "text.quote").frame(minHeight: 44).contentShape(.rect)
            }
            .buttonStyle(.borderless)
            .font(.subheadline)
        }
    }
}

/// What a found note, file or recording is called, and its marks.
struct SearchRowWords: View {
    let row: IphoneSearchRow

    var body: some View {
        HStack(spacing: 14) {
            TwoLines(title: row.title, line: row.line)
            Spacer(minLength: 0)
            if row.favourite { Image(systemName: "heart.fill").font(.footnote).foregroundStyle(Palette.ember).accessibilityLabel("favourite") }
            if row.hasTimer { Image(systemName: "timer").font(.footnote).foregroundStyle(Palette.muted).accessibilityLabel("auto-delete set") }
        }
    }
}
