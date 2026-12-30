import Shared
import SwiftUI
import UIKit

/*
 * Build 23 (Owner, 2026-12-24: the forgot-PIN and restore pages "still is an Android layout"): the restore and the
 * recovery-words reset in Apple's own structure, from the Apple design skill (HIG):
 * - toolbars.md › Navigation: a real navigation bar with the standard Back (chevron) or Cancel; the one key action on the
 *   trailing side (toolbars.md › Actions); short titles, the longer line in the page.
 * - lists-and-tables.md › Style: choices as an inset grouped list, headers in sentence case, no shouting capitals.
 * - virtual-keyboards.md › Custom input views: the words still come only from the app's own keys (rule 2 on iPhone: no
 *   system keyboard, so nothing learns or offers the words), drawn like the iPhone's keyboard, with the offered words
 *   in a suggestion bar on top, where people look for them. Keys keep no press look and no key pop-up, so nobody
 *   behind the owner reads a word off the screen as it is typed.
 * The flows, their steps and every check stay in Kotlin; only the drawing changed.
 */

/// The left side of a recovery page's bar.
enum RecoveryLead {
    case cancel(() -> Void)
    case back(() -> Void)
    case hidden
}

/// The page's one main action, on the bar's trailing side.
struct RecoveryAction {
    let title: String
    var enabled = true
    var busy = false
    let action: () -> Void
}

/// A restore or reset page: a navigation bar with Back or Cancel, a short title, and at most one action.
struct RecoveryPage<Content: View>: View {
    let title: String
    var large = false
    let lead: RecoveryLead
    var action: RecoveryAction? = nil
    private let content: Content

    init(title: String, large: Bool = false, lead: RecoveryLead, action: RecoveryAction? = nil, @ViewBuilder content: () -> Content) {
        self.title = title
        self.large = large
        self.lead = lead
        self.action = action
        self.content = content()
    }

    var body: some View {
        NavigationStack {
            content
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(Color(.systemGroupedBackground).ignoresSafeArea())
                .navigationTitle(title)
                .navigationBarTitleDisplayMode(large ? .large : .inline)
                .navigationBarBackButtonHidden(true)
                .toolbar {
                    switch lead {
                    case .cancel(let onCancel):
                        ToolbarItem(placement: .cancellationAction) {
                            Button(FirstRunWordsKt.CANCEL, action: onCancel)
                        }
                    case .back(let onBack):
                        ToolbarItem(placement: .topBarLeading) {
                            Button(action: onBack) {
                                Label(FirstRunWordsKt.BACK, systemImage: "chevron.backward")
                            }
                            .accessibilityLabel(FirstRunWordsKt.BACK)
                        }
                    case .hidden:
                        ToolbarItem(placement: .topBarLeading) { EmptyView() }
                    }
                    if let action {
                        ToolbarItem(placement: .confirmationAction) {
                            if action.busy {
                                ProgressView().accessibilityLabel(FirstRunWordsKt.CHECKING)
                            } else {
                                Button(iphoneCase(action.title), action: action.action)
                                    .fontWeight(.semibold)
                                    .disabled(!action.enabled)
                            }
                        }
                    }
                }
        }
    }
}

/// The top of a list page: a symbol in a tinted tile, a title and a line, left-aligned like Settings' own intro rows.
struct RecoveryIntro: View {
    let symbol: String
    let title: String
    let text: String
    var error: String? = nil

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Image(systemName: symbol)
                .font(.system(size: 26, weight: .semibold))
                .foregroundStyle(.white)
                .frame(width: 52, height: 52)
                .background(Palette.ember.gradient, in: .rect(cornerRadius: 12))
                .accessibilityHidden(true)
            Text(title).font(.title2.bold()).accessibilityAddTraits(.isHeader)
            Text(text).font(.subheadline).foregroundStyle(.secondary)
            if let error { NoticeLine(text: error) }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .listRowBackground(Color.clear)
        .listRowInsets(EdgeInsets(top: 4, leading: 4, bottom: 8, trailing: 4))
    }
}

/// One choice in a list: symbol, title, a quiet line, and the chevron that says it goes on.
struct RecoveryRow: View {
    var symbol: String? = nil
    let title: String
    var detail: String? = nil
    var value: String? = nil
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 14) {
                if let symbol {
                    Image(systemName: symbol)
                        .font(.body.weight(.medium))
                        .foregroundStyle(Palette.ember)
                        .frame(width: 28)
                        .accessibilityHidden(true)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).foregroundStyle(.primary)
                    if let detail { Text(detail).font(.footnote).foregroundStyle(.secondary) }
                }
                Spacer(minLength: 8)
                if let value { Text(value).font(.subheadline).foregroundStyle(.secondary) }
                Image(systemName: "chevron.right")
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(.tertiary)
                    .accessibilityHidden(true)
            }
            .frame(minHeight: 44)
            .contentShape(.rect)
        }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
    }
}

/// Build 23: typing the twelve words (restore and the reset), in Apple's shape: the twelve places as a grid on the
/// grouped background, the word being typed large under them, and the app's keyboard docked at the bottom.
struct RecoveryWordsPage: View {
    let navTitle: String
    let heading: String
    var note: String? = nil
    let error: String?
    let text: String
    let words: TwelveWordModel
    let watch: KotlinWatch
    let busy: Bool
    /// Asked on a timer, since a wait counts down: the words again after a refused new PIN.
    var notice: (() -> String?)? = nil
    let lead: RecoveryLead
    let onContinue: () -> Void

    var body: some View {
        let _ = watch.tick
        RecoveryPage(
            title: navTitle, lead: lead,
            action: RecoveryAction(title: FirstRunWordsKt.CONTINUE, enabled: words.complete, busy: busy, action: onContinue)
        ) {
            VStack(spacing: 0) {
                ScrollView {
                    VStack(alignment: .leading, spacing: 12) {
                        Text(heading).font(.title3.bold()).accessibilityAddTraits(.isHeader)
                        if let note { Text(note).font(.footnote).foregroundStyle(.secondary) }
                        if let error { NoticeLine(text: error) } else { Text(text).font(.footnote).foregroundStyle(.secondary) }
                        if let notice, notice() != nil {
                            TimelineView(.periodic(from: .now, by: 0.5)) { _ in
                                if let line = notice() { NoticeLine(text: line) }
                            }
                        }
                        WordGrid(words: words, watch: watch)
                        CurrentWord(words: words, watch: watch)
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 12)
                    .frame(maxWidth: 560)
                    .frame(maxWidth: .infinity)
                }
                .scrollBounceBehavior(.basedOnSize)
                WordKeyboard(words: words, watch: watch)
                    .disabled(busy)
            }
        }
        // The typed words leave with the page, as Android's: a wrong phrase keeps them for fixing, any other step not.
        .onDisappear { words.clear() }
    }
}

/// The twelve places, numbered, in two columns, 1 to 6 down the left and 7 to 12 down the right, as every page that
/// shows the words lays them out (build 24, Owner: the entry ran across the rows). The one being typed is tinted; a tap
/// picks another. Typing still goes 1 to 12 (the model moves on by number), and VoiceOver reads one column, then the next.
private struct WordGrid: View {
    let words: TwelveWordModel
    let watch: KotlinWatch

    var body: some View {
        let _ = watch.tick
        HStack(alignment: .top, spacing: 8) {
            column(0..<6)
            column(6..<12)
        }
    }

    private func column(_ places: Range<Int>) -> some View {
        VStack(spacing: 6) {
            ForEach(places, id: \.self) { i in
                // Each place is `Watched`: SwiftUI did not run the loop again for a new letter (build 17).
                Watched(watch) { cell(i) }
            }
        }
        .frame(maxWidth: .infinity)
    }

    private func cell(_ i: Int) -> some View {
        let selected = i == Int(words.current)
        return Button { words.select(i: Int32(i)) } label: {
            HStack(spacing: 5) {
                Text("\(i + 1)").font(.caption.monospacedDigit()).foregroundStyle(.secondary).frame(minWidth: 16, alignment: .trailing)
                cellText(i, selected: selected)
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 8)
            .frame(maxWidth: .infinity, minHeight: 36)
            .background(
                selected ? AnyShapeStyle(Palette.ember.opacity(0.14)) : AnyShapeStyle(Color(.secondarySystemGroupedBackground)),
                in: .rect(cornerRadius: 10)
            )
            .overlay(RoundedRectangle(cornerRadius: 10).strokeBorder(selected ? Palette.ember : Color.clear, lineWidth: 1.5))
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(words.wordAt(i: Int32(i)) == nil ? "Word \(i + 1), empty" : "Word \(i + 1), filled")
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    @ViewBuilder private func cellText(_ i: Int, selected: Bool) -> some View {
        // Read here, where it is drawn: the typed letters in the place being typed, else the word taken, else nothing.
        if selected && !words.typed.isEmpty {
            Text(words.typed).font(.subheadline.weight(.semibold)).foregroundStyle(Palette.ember).privacySensitive()
                .lineLimit(1).minimumScaleFactor(0.7)
        } else if let word = words.wordAt(i: Int32(i)) {
            Text(word).font(.subheadline).privacySensitive().lineLimit(1).minimumScaleFactor(0.7)
        }
    }
}

/// "Word 3": the letters typed so far, large, with a caret; the word itself when the place is filled.
private struct CurrentWord: View {
    let words: TwelveWordModel
    let watch: KotlinWatch

    var body: some View {
        let _ = watch.tick
        let current = Int(words.current)
        VStack(spacing: 2) {
            Text("Word \(current + 1) of 12").font(.footnote.weight(.medium)).foregroundStyle(.secondary)
            Group {
                if !words.typed.isEmpty {
                    Text(words.typed + "▏").foregroundStyle(.primary)
                } else if let word = words.wordAt(i: Int32(current)) {
                    Text(word).foregroundStyle(.primary)
                } else {
                    Text(FirstRunWordsKt.TYPE_THE_WORD).foregroundStyle(.tertiary)
                }
            }
            .font(.title2.weight(.semibold))
            .privacySensitive()
            .lineLimit(1)
            .minimumScaleFactor(0.6)
        }
        .frame(maxWidth: .infinity)
        .padding(.top, 6)
        .accessibilityElement(children: .combine)
    }
}

/// The app's keyboard, in the shape of the iPhone's: a suggestion bar, then q to p, a to l (set in by half a key) and
/// z to m with Delete on the right. Every key in a row shares one width (build 13: Delete once took z to m's room).
private struct WordKeyboard: View {
    let words: TwelveWordModel
    let watch: KotlinWatch

    private let gap: CGFloat = 6
    private let rowGap: CGFloat = 11
    private let keyHeight: CGFloat = 44

    var body: some View {
        let _ = watch.tick
        VStack(spacing: 0) {
            Watched(watch) { suggestionBar }
            GeometryReader { geo in
                let side: CGFloat = 4
                let key = (geo.size.width - side * 2 - gap * 9) / 10
                VStack(spacing: rowGap) {
                    row("qwertyuiop", key: key)
                    row("asdfghjkl", key: key)
                    HStack(spacing: gap) {
                        Color.clear.frame(width: key * 1.3 + gap * 0.5, height: keyHeight)
                        ForEach(Array("zxcvbnm"), id: \.self) { letterKey($0, width: key) }
                        Watched(watch) { deleteKey(width: key * 1.3 + gap * 0.5) }
                    }
                }
                .frame(maxWidth: .infinity)
                .padding(.horizontal, side)
            }
            .frame(height: keyHeight * 3 + rowGap * 2)
            .padding(.top, 8)
            .padding(.bottom, 6)
        }
        .frame(maxWidth: 700)
        .frame(maxWidth: .infinity)
        .background(KeyColors.tray.ignoresSafeArea(edges: .bottom))
        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
    }

    private func row(_ letters: String, key: CGFloat) -> some View {
        HStack(spacing: gap) {
            ForEach(Array(letters), id: \.self) { letterKey($0, width: key) }
        }
    }

    private func letterKey(_ letter: Character, width: CGFloat) -> some View {
        let code = UInt16(letter.asciiValue ?? 0)
        return Button { words.letter(c: code) } label: {
            Text(String(letter))
                .font(.system(size: 23))
                .foregroundStyle(.primary)
                .frame(width: max(width, 1), height: keyHeight)
                .background(KeyColors.key, in: .rect(cornerRadius: 8.5))
                .shadow(color: KeyColors.shadow, radius: 0, x: 0, y: 1)
                .contentShape(.rect)
        }
        .buttonStyle(StillButtonStyle())
        .accessibilityLabel(String(letter))
    }

    /// The last letter; with none typed, the word in the place; in an empty place, back to the place before.
    private func deleteKey(width: CGFloat) -> some View {
        Button { words.delete() } label: {
            Image(systemName: "delete.backward")
                .font(.system(size: 20))
                .foregroundStyle(.primary)
                .frame(width: max(width, 1), height: keyHeight)
                .background(KeyColors.special, in: .rect(cornerRadius: 8.5))
                .shadow(color: KeyColors.shadow, radius: 0, x: 0, y: 1)
                .contentShape(.rect)
        }
        .buttonStyle(StillButtonStyle())
        .accessibilityLabel("Delete")
        .disabled(!words.canDelete)
    }

    /// The words the letters can start, as the iPhone's suggestion bar: up to four, split by thin lines, the whole
    /// word first and bold. Each is read where it is drawn; a tap sends back only its place.
    private var suggestionBar: some View {
        let count = Int(words.suggestionCount())
        return HStack(spacing: 0) {
            if count == 0 {
                Text(" ").frame(maxWidth: .infinity)
            }
            ForEach(0..<count, id: \.self) { i in
                if i > 0 {
                    Rectangle().fill(KeyColors.divider).frame(width: 1, height: 22)
                }
                Watched(watch) { suggestion(i) }
            }
        }
        .frame(height: 44)
        .padding(.horizontal, 4)
    }

    private func suggestion(_ i: Int) -> some View {
        let exact = words.isExact(i: Int32(i))
        return Button { words.takeSuggestion(i: Int32(i)) } label: {
            Text(words.suggestionAt(i: Int32(i)) ?? "")
                .font(.system(size: 17, weight: exact ? .semibold : .regular))
                .foregroundStyle(.primary)
                .privacySensitive()
                .lineLimit(1)
                .minimumScaleFactor(0.6)
                .frame(maxWidth: .infinity, minHeight: 44)
                .contentShape(.rect)
        }
        .buttonStyle(StillButtonStyle())
    }
}

/// The iPhone keyboard's own colours, light and dark (measured from iOS: tray, letter keys, Delete, the key's edge).
private enum KeyColors {
    static let tray = Color(uiColor: UIColor { $0.userInterfaceStyle == .dark ? UIColor(white: 0.17, alpha: 1) : UIColor(red: 0.82, green: 0.84, blue: 0.87, alpha: 1) })
    static let key = Color(uiColor: UIColor { $0.userInterfaceStyle == .dark ? UIColor(white: 0.42, alpha: 1) : .white })
    static let special = Color(uiColor: UIColor { $0.userInterfaceStyle == .dark ? UIColor(white: 0.27, alpha: 1) : UIColor(red: 0.67, green: 0.70, blue: 0.74, alpha: 1) })
    static let shadow = Color(uiColor: UIColor { $0.userInterfaceStyle == .dark ? UIColor(white: 0, alpha: 0.5) : UIColor(red: 0.53, green: 0.54, blue: 0.56, alpha: 1) })
    static let divider = Color(uiColor: UIColor { $0.userInterfaceStyle == .dark ? UIColor(white: 0.35, alpha: 1) : UIColor(white: 0.62, alpha: 1) })
}
