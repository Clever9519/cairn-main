import Shared
import SwiftUI

/*
 * P33.9: the 12 recovery words. Setup shows them (`WordsPage`); restore and the reset type them on the app's own
 * letter keyboard (`RecoveryWordsPage` in RecoveryChrome.swift), never through the system keyboard (CLAUDE.md, rule 2 on iPhone).
 *
 * Approved by Owner 2026-12-21 (iPhone rule 2): each word passes from Kotlin to SwiftUI only to be drawn. It is read
 * one at a time where it is drawn, never kept in Swift state, never selectable or copyable, never logged, and hidden
 * under the lock cover. `privacySensitive` marks it too, so the system redacts it where it can.
 */

/// Setup's words page: hidden until "Show the Words", then two columns, 1 to 6 and 7 to 12.
struct WordsPage: View {
    @Bindable var model: SetupScreenModel

    var body: some View {
        let _ = model.watch.tick
        let session = model.session
        let flow = session.flow
        let shown = flow.wordsShown
        let secretName = flow.kind == UnlockKind.pin ? "PIN" : "pattern"
        ScrollPage(top: TopBar(back: "Back", onBack: { flow.back() }), cat: CatMood.careful) {
            PageTitle(text: iphoneCase(SpareKeyText.shared.TITLE))
            PageBody(text: IphoneFirstRunWords.shared.wordsBody(secretName: secretName))
            WordColumns(shown: shown, word: { session.wordAt(i: Int32($0)) })
            if flow.saveFailed { NoticeLine(text: RecoveryWordsText.shared.SAVE_FAILED) }
        } buttons: {
            ShowOrWroteDownButton(shown: shown, busy: session.savingFile, onShow: { flow.showWords() }, onWroteDown: { session.wroteDown() })
            // Build 15 (Owner: no way to save them to Files here): as on Android and on the Vault tab's words page.
            SecondButton(title: session.savingFile ? V.SAVING : V.SAVE_FILE) { model.askFile = true }
                .disabled(session.savingFile)
            Button(iphoneCase(SpareKeyText.shared.LATER)) { session.skip() }
                .frame(minHeight: 44)
                .disabled(session.savingFile)
        }
        .alert(V.SAVE_FILE_TITLE, isPresented: $model.askFile) {
            Button(V.CHOOSE_FOLDER) {
                // Once this question has left the screen: Apple's folder picker cannot open over it.
                Task {
                    try? await Task.sleep(for: .milliseconds(400))
                    session.saveAsFile()
                }
            }
            Button(V.CANCEL, role: .cancel) {}
        } message: {
            Text(V.SAVE_FILE_BODY)
        }
        .sheet(isPresented: $model.keepAskShown) {
            KeepSheet(file: flow.keepAsk == KeepAsk.file, secretName: secretName, keepDetail: SpareKeyText.shared.keepDetail(secretName: secretName), onRemove: { session.removeWords() }, onKeep: { session.keepWords() })
        }
        .alert(
            SpareKeyText.shared.SKIP_TITLE,
            isPresented: $model.skipAskShown
        ) {
            Button(iphoneCase(SpareKeyText.shared.SKIP_SHOW), role: .cancel) { session.skipCancelled() }
            Button(iphoneCase(SpareKeyText.shared.SKIP_CONFIRM), role: .destructive) { session.skipConfirmed() }
        } message: {
            Text(SpareKeyText.shared.skipBody(secretName: secretName))
        }
    }
}

/// The words pages' one main button (P33.22, as Android's `ShowOrWroteDown`): "Show the Words", then in the same place
/// "I Wrote Them Down". It takes no tap for the first 700 ms, nor for 700 ms after it changed, so a tap meant for the page
/// before, or the second of a double tap, answers nothing.
struct ShowOrWroteDownButton: View {
    let shown: Bool
    let busy: Bool
    let onShow: () -> Void
    let onWroteDown: () -> Void
    /// What the button says once it has said it long enough; nil until then.
    @State private var settled: Bool?

    var body: some View {
        let ready = settled == shown && !busy
        MainButton(title: shown ? IphoneFirstRunWords.shared.WROTE_DOWN : IphoneFirstRunWords.shared.SHOW_WORDS) {
            guard ready else { return }
            if shown { onWroteDown() } else { onShow() }
        }
        .disabled(!ready)
        .task(id: shown) {
            let wait = Int(IphoneFirstRunWords.shared.WORDS_WAIT_MS)
            try? await Task.sleep(for: .milliseconds(wait))
            if !Task.isCancelled { settled = shown }
        }
    }
}

/// The 12 words in two columns, 1 to 6 and 7 to 12 (setup, the Vault tab, a new decoy). Until "Show the Words" a grey bar
/// stands where each will be: nothing lies over them, and VoiceOver says only that they are hidden.
struct WordColumns: View {
    let shown: Bool
    /// The word in a place, asked for only where it is drawn.
    let word: (Int) -> String?

    var body: some View {
        if shown {
            columns
        } else {
            columns
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(IphoneFirstRunWords.shared.WORDS_HIDDEN)
        }
        Text(IphoneFirstRunWords.shared.KEEP_NOTE).font(.footnote).foregroundStyle(Palette.muted).multilineTextAlignment(.center)
    }

    private var columns: some View {
        HStack(alignment: .top, spacing: 12) {
            column(0..<6, shown: shown)
            column(6..<12, shown: shown)
        }
    }

    private func column(_ places: Range<Int>, shown: Bool) -> some View {
        VStack(spacing: 8) {
            ForEach(places, id: \.self) { i in
                HStack(spacing: 8) {
                    Text("\(i + 1)").font(.subheadline.monospacedDigit()).foregroundStyle(Palette.muted).frame(width: 24, alignment: .trailing)
                    // Read here, where it is drawn, and nowhere else.
                    Text(shown ? (word(i) ?? "") : " ")
                        .font(.body.weight(.medium))
                        .privacySensitive()
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .overlay(alignment: .leading) {
                            // One length for all twelve: a bar says nothing about its word.
                            if !shown { Capsule().fill(Color(.systemFill)).frame(width: 64, height: 10) }
                        }
                }
                .frame(minHeight: 36)
                .padding(.horizontal, 10)
                .background(Color(.secondarySystemBackground), in: .rect(cornerRadius: 10))
            }
        }
    }
}

/// "Keep a copy in the app?": remove the words from this phone, or keep them (Android's `KeepWordsSheet`).
struct KeepSheet: View {
    /// They were saved as a file, not written down.
    let file: Bool
    let secretName: String
    /// Where they are found again: a decoy's are in the decoy, not here.
    let keepDetail: String
    let onRemove: () -> Void
    let onKeep: () -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text(file ? SpareKeyText.shared.KEEP_TITLE_FILE : SpareKeyText.shared.KEEP_TITLE_PAPER)
                    .font(.title3.bold()).accessibilityAddTraits(.isHeader)
                Text(file ? SpareKeyText.shared.keepBodyFile(secretName: secretName) : SpareKeyText.shared.keepBodyPaper(secretName: secretName))
                    .foregroundStyle(Palette.muted)
                choice(iphoneCase(SpareKeyText.shared.REMOVE), detail: SpareKeyText.shared.REMOVE_DETAIL, warning: SpareKeyText.shared.CANT_UNDO) {
                    onRemove()
                }
                choice(iphoneCase(SpareKeyText.shared.KEEP), detail: keepDetail, warning: nil) {
                    onKeep()
                }
            }
            .padding(24)
        }
        .presentationDetents([.medium, .large])
    }

    private func choice(_ title: String, detail: String, warning: String?, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 4) {
                Text(title).font(.headline)
                Text(detail).font(.subheadline).foregroundStyle(Palette.muted)
                if let warning { Text(warning).font(.subheadline).foregroundStyle(Palette.rose) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(14)
            .background(Color(.secondarySystemBackground), in: .rect(cornerRadius: 14))
        }
        .buttonStyle(.plain)
    }
}
