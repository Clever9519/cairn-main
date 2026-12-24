import Shared
import SwiftUI

/*
 * P33.9: the 12 recovery words. Setup shows them (`WordsPage`); restore and the reset type them on the app's own
 * letter keypad (`WordEntry`), never through a keyboard (CLAUDE.md, rule 2 on iPhone).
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

/// Typing the 12 words (restore and the reset): the slots, up to four offered words, and the app's letter keypad.
struct WordEntry: View {
    let words: TwelveWordModel
    /// The flow's watch, read in `body` so each letter redraws the slots (see `NewSecretPage.watch`).
    let watch: KotlinWatch
    let busy: Bool

    var body: some View {
        let _ = watch.tick
        let current = Int(words.current)
        // Build 15 (iPhone 12): the page needed a scroll to reach the keypad. The slots now sit in three columns of four,
        // so the twelve words, the typed letters, the offered words and every key fit on one screen.
        VStack(spacing: 8) {
            HStack(alignment: .top, spacing: 6) {
                slots(0..<4)
                slots(4..<8)
                slots(8..<12)
            }
            typing(current: current)
            suggestions
            keypad
        }
        .disabled(busy)
    }

    /// Build 17 (iPhone 12): the last word typed did not show in its box until another box was tapped, and Delete never
    /// worked: the boxes, the offered words and Delete are drawn in loops SwiftUI did not run again. Each is `Watched` now.
    private func slots(_ places: Range<Int>) -> some View {
        VStack(spacing: 5) {
            ForEach(places, id: \.self) { i in
                Watched(watch) { slot(i) }
            }
        }
    }

    private func slot(_ i: Int) -> some View {
        let selected = i == Int(words.current)
        return Button { words.select(i: Int32(i)) } label: {
            HStack(spacing: 4) {
                Text("\(i + 1)").font(.caption2.monospacedDigit()).foregroundStyle(Palette.muted).frame(width: 16, alignment: .trailing)
                slotText(i, selected: selected)
                Spacer(minLength: 0)
            }
            .frame(maxWidth: .infinity, minHeight: 32)
            .padding(.horizontal, 6)
            .background(Color(.secondarySystemBackground), in: .rect(cornerRadius: 9))
            .overlay(RoundedRectangle(cornerRadius: 9).strokeBorder(selected ? Palette.ember : Color.clear, lineWidth: 2))
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Word \(i + 1)")
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    @ViewBuilder private func slotText(_ i: Int, selected: Bool) -> some View {
        // Read here, where it is drawn: the typed letters in the current slot, else the word taken, else nothing.
        if selected && !words.typed.isEmpty {
            Text(words.typed + "▏").font(.footnote.weight(.semibold)).foregroundStyle(Palette.ember).privacySensitive()
                .lineLimit(1).minimumScaleFactor(0.7)
        } else if let word = words.wordAt(i: Int32(i)) {
            Text(word).font(.footnote.weight(.medium)).privacySensitive().lineLimit(1).minimumScaleFactor(0.7)
        }
    }

    /// The letters being typed, large, right above the offered words (iPhone 12, build 12: the letters did not show in
    /// the small slot, only the offered words did). A plain line, read where it is drawn, never kept.
    private func typing(current: Int) -> some View {
        HStack(spacing: 8) {
            Text("Word \(current + 1)").font(.footnote.weight(.medium)).foregroundStyle(Palette.muted)
            if !words.typed.isEmpty {
                Text(words.typed + "▏").font(.title3.weight(.semibold)).foregroundStyle(Palette.ember).privacySensitive()
            } else if let word = words.wordAt(i: Int32(current)) {
                // The box chosen has its word already (the twelfth, once it is in): the word, not a question for it.
                Text(word).font(.title3.weight(.medium)).privacySensitive()
            } else {
                Text(FirstRunWordsKt.TYPE_THE_WORD).font(.title3).foregroundStyle(Palette.muted)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 12)
        .frame(minHeight: 44)
        .background(Color(.secondarySystemBackground), in: .rect(cornerRadius: 10))
        .overlay(RoundedRectangle(cornerRadius: 10).strokeBorder(Palette.ember, lineWidth: 2))
        .accessibilityElement(children: .combine)
    }

    /// The words the letters can start, the whole word first and filled. Each is read where it is drawn, and a tap
    /// sends back only its place, so no word is kept in a button's action.
    private var suggestions: some View {
        let count = Int(words.suggestionCount())
        return HStack(spacing: 6) {
            ForEach(0..<count, id: \.self) { i in
                Watched(watch) { suggestion(i) }
            }
        }
        .frame(minHeight: 44)
    }

    private func suggestion(_ i: Int) -> some View {
        Button { words.takeSuggestion(i: Int32(i)) } label: {
            Text(words.suggestionAt(i: Int32(i)) ?? "").font(.subheadline).privacySensitive()
                .lineLimit(1).minimumScaleFactor(0.6)
                .frame(maxWidth: .infinity)
        }
        .buttonStyle(.bordered)
        .buttonBorderShape(.capsule)
        .tint(words.isExact(i: Int32(i)) ? Palette.ember : nil)
    }

    /// Every key works and none is greyed (Owner, build 13: a normal keyboard). Every key in a row shares its width,
    /// Delete included. Delete once had a higher layout priority, which on the
    /// iPhone 12 took the third row's width and left z to m unreadable, so no word with those letters could be typed.
    private var keypad: some View {
        VStack(spacing: 6) {
            ForEach(["qwertyuiop", "asdfghjkl", "zxcvbnm"], id: \.self) { row in
                HStack(spacing: 4) {
                    ForEach(Array(row), id: \.self) { letter in
                        let code = UInt16(letter.asciiValue ?? 0)
                        Button { words.letter(c: code) } label: {
                            Text(String(letter)).font(.title3)
                                .frame(maxWidth: .infinity, minHeight: 42)
                                .background(Color(.tertiarySystemFill), in: .rect(cornerRadius: 7))
                                .contentShape(.rect)
                        }
                        .buttonStyle(StillButtonStyle())
                    }
                    if row == "zxcvbnm" {
                        Watched(watch) { deleteKey }
                    }
                }
            }
        }
        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
    }

    /// The last letter; with none typed, the word in the box; in an empty box, back to the box before.
    private var deleteKey: some View {
        Button { words.delete() } label: {
            Image(systemName: "delete.left").font(.title3)
                .frame(maxWidth: .infinity, minHeight: 42)
                .background(Color(.tertiarySystemFill), in: .rect(cornerRadius: 7))
                .contentShape(.rect)
        }
        .buttonStyle(StillButtonStyle())
        .accessibilityLabel("Delete")
        .disabled(!words.canDelete)
    }
}
