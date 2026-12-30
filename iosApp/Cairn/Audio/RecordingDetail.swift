import Shared
import SwiftUI

/*
 * One recording opened: its name and date, the player, the words under it (screen 20) and its note. Beside the list on a
 * wide screen (Owner's screen 7, iPhone Duo open) and in the sheet over Search.
 */
struct RecordingDetail: View {
    let gallery: IosGallery
    let tab: IosAudioTab
    let player: SoundPlayer
    let onNote: () -> Void
    let onShowText: () -> Void
    var onLeave: (() -> Void)? = nil

    var body: some View {
        let row: IosRecordingRow? = tab.recording(key: player.key)
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                if let row {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(row.name).font(.title2.weight(.semibold)).accessibilityAddTraits(.isHeader)
                        Text(row.dateText).font(.footnote).foregroundStyle(Palette.muted)
                    }
                }
                PlayerView(player: player, tab: tab)
                if tab.showsText {
                    SpokenWords(gallery: gallery, tab: tab, player: player, most: 420, onLeave: onLeave)
                }
                if let row {
                    Button(action: onNote) {
                        Text(row.note.isEmpty ? W.ADD_A_NOTE : row.note).frame(minHeight: 44).contentShape(.rect)
                    }
                        .buttonStyle(.borderless)
                        .font(.subheadline)
                        .multilineTextAlignment(.leading)
                }
                if tab.showsText {
                    Button(action: onShowText) {
                        Label(S.SHOW_TEXT, systemImage: "text.quote").frame(minHeight: 44).contentShape(.rect)
                    }
                        .buttonStyle(.borderless)
                        .font(.subheadline)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(20)
        }
        .privacySensitive()
        // Another recording starts from its own top.
        .id(player.key)
    }
}
