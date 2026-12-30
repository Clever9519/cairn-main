import Shared
import SwiftUI

/*
 * Smart features on iPhone (2026-12-25; spec docs/ios/SMART_SCREENS.md): Show Text for a PDF in the reader and for a
 * recording in the Audio tab, on `IosShownText`, as Android's `PdfTextScreen` and `TranscriptScreen`: the text page by
 * page (a PDF) or with its times (a recording); a tap on a line copies it, Copy All copies everything up to 128K
 * characters and says when it had to stop. Copying goes only through Kotlin (`IosShownText.clipLine`, `clipAll`, then
 * the host's `copyText`: this phone's pasteboard only, for two minutes). The text is never selectable here and never kept
 * in Swift: it is drawn from the Kotlin model, which lets go of it when this sheet goes or the vault locks.
 */
struct ShownTextScreen: View {
    let box: SessionBox<IosShownText>

    private var text: IosShownText { box.session }
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let _ = box.watch.tick
        let sections: [IosTextSection] = text.sections ?? []
        NavigationStack {
            List {
                if let notice = text.notice {
                    Section {
                        HStack(spacing: 10) {
                            Label(notice, systemImage: "doc.on.clipboard").font(.subheadline)
                            Spacer(minLength: 8)
                            Button(W.OK) { text.dismissNotice() }.buttonStyle(.borderless).frame(minHeight: 44)
                        }
                    }
                }
                if let quiet = text.quietLine {
                    Section {
                        HStack(spacing: 10) {
                            if text.loading { ProgressView() }
                            Text(quiet).font(.subheadline).foregroundStyle(Palette.muted)
                        }
                        .frame(minHeight: 44)
                    }
                } else {
                    Section {
                        Text(S.TAP_TO_COPY).font(.footnote).foregroundStyle(Palette.muted)
                    }
                    ForEach(sections, id: \.key) { section in
                        Section {
                            ForEach(section.lines, id: \.key) { line in
                                TextLineRow(line: line) { text.clipLine(key: line.key) }
                            }
                        } header: {
                            if let title = section.title { Text(title) }
                        }
                    }
                }
            }
            .listStyle(.insetGrouped)
            .privacySensitive()
            .navigationTitle(text.title)
            .navigationSubtitle(text.name)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(T.CLOSE, systemImage: "xmark") { dismiss() }
                }
                ToolbarItem(placement: .primaryAction) {
                    Button(S.COPY_ALL) { text.clipAll() }.disabled(!text.canCopyAll)
                }
            }
        }
        .onChange(of: text.notice) { _, said in
            if let said { AccessibilityNotification.Announcement(said).post() }
        }
        .onDisappear { box.close() }
    }
}

/// One line: a button that copies it, with its time in a recording. Drawn, never selectable.
private struct TextLineRow: View {
    let line: IosTextLine
    let onCopy: () -> Void
    @Environment(\.dynamicTypeSize) private var textSize

    var body: some View {
        Button(action: onCopy) {
            // At the accessibility text sizes a recording's time stands above the words.
            let layout = textSize.isAccessibilitySize
                ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2))
                : AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: 12))
            layout {
                if let time = line.time {
                    Text(time).font(.footnote).monospacedDigit().foregroundStyle(Palette.muted).frame(minWidth: 44, alignment: .leading)
                }
                Text(verbatim: line.text).font(.body).frame(maxWidth: .infinity, alignment: .leading)
            }
            .contentShape(Rectangle())
            .frame(minHeight: 44)
        }
        .buttonStyle(.plain)
        .accessibilityHint(S.COPY_LINE)
    }
}
