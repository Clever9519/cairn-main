import Shared
import SwiftUI

/// A recording found: what the Audio tab offers for it, in a sheet over Search.
struct SearchRecording: View {
    let gallery: IosGallery
    let box: SessionBox<IosAudioTab>
    let key: String
    @State private var player: SoundPlayer?
    @State private var share: [String]?
    @State private var delete: [String]?
    @State private var pickDate: String?
    @State private var details: KeyTarget?
    @State private var prompt: NamePrompt?
    @State private var shownText: SessionBox<IosShownText>?
    @Environment(\.dismiss) private var dismiss

    private var tab: IosAudioTab { box.session }

    var body: some View {
        let _ = box.watch.tick
        let row: IosRecordingRow? = tab.recording(key: key)
        NavigationStack {
            Group {
                if let player {
                    RecordingDetail(
                        gallery: gallery, tab: tab, player: player,
                        onNote: { details = KeyTarget(key: key) }, onShowText: { showText() }, onLeave: { dismiss() }
                    )
                } else {
                    Color.clear
                }
            }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(T.CLOSE, systemImage: "xmark") { dismiss() }
                }
                if let row {
                    ToolbarItemGroup(placement: .topBarTrailing) {
                        Button(row.favourite ? W.UNFAVOURITE : W.FAVOURITE, systemImage: row.favourite ? "heart.fill" : "heart") {
                            tab.setFavourite(key: key, on: !row.favourite)
                        }
                        Menu { menu(row) } label: { Label(W.MORE, systemImage: "ellipsis") }
                    }
                }
            }
        }
        .modifier(ItemFlows(
            actions: tab.actions, watch: box.watch, active: true, share: $share, delete: $delete, pickDate: $pickDate,
            onDeleted: { dismiss() }
        ))
        .modifier(NamePromptAlert(prompt: $prompt))
        .alert(tab.problem ?? "", isPresented: Binding(get: { tab.problem != nil }, set: { if !$0 { tab.dismissProblem() } })) {
            Button(W.OK) { tab.dismissProblem() }
        }
        .sheet(item: $details) { target in
            if let row = tab.recording(key: target.key) {
                DetailsSheet(
                    title: row.name, facts: tab.facts(key: target.key), timer: tab.actions.timerText(key: target.key),
                    open: { tab.openDetails(key: target.key) }
                )
            }
        }
        .sheet(item: $shownText) { ShownTextScreen(box: $0) }
        .onAppear {
            if player == nil, let row = tab.recording(key: key), let sound = tab.sound(key: key) {
                player = SoundPlayer(key: key, sound: sound, durationMs: row.durationMs)
            }
        }
        .onDisappear {
            player?.close()
            player = nil
        }
    }

    @ViewBuilder private func menu(_ row: IosRecordingRow) -> some View {
        Button(W.SHARE, systemImage: "square.and.arrow.up") {
            player?.pause()
            share = [key]
        }
        Button(T.RENAME, systemImage: "pencil") {
            prompt = NamePrompt(title: T.RENAME, placeholder: row.name, start: tab.givenName(key: key), button: W.SAVE, line: T.NAME_LINE) { name in
                tab.rename(key: key, name: name)
                return nil
            }
        }
        Button(T.DETAILS, systemImage: "info.circle") { details = KeyTarget(key: key) }
        if tab.showsText {
            Button(S.SHOW_TEXT, systemImage: "text.quote") { showText() }
        }
        Button(W.SAVE_TO_DEVICE, systemImage: "square.and.arrow.down") { tab.actions.saveToDevice(key: key) }
        AutoDeleteMenu(actions: tab.actions, key: key) { pickDate = key }
        Button(W.DELETE, systemImage: "trash", role: .destructive) { delete = [key] }
    }

    private func showText() {
        guard shownText == nil, let made = tab.openTranscript(key: key) else { return }
        player?.pause()
        shownText = SessionBox(made, read: { made.watched() }, close: { made.close() })
    }
}
