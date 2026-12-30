import Shared
import SwiftUI

/*
 * Screen 19 (2026-12-29): Vault > Smart Search > Downloads, on `IosDownloads`, as Android's `SmartDownloadsPage`: how
 * much is here and how much room is left, or how far a download is; each model with its size and one button (Download,
 * Stop or Remove); then all of them. In the Vault tab's own style, an inset grouped list. What a decoy may see is
 * Kotlin's to say. Every word is in `IphoneSmartWords`.
 */
struct SmartDownloadsPage: View {
    let gallery: IosGallery
    let box: SessionBox<IosVaultTab>

    var body: some View {
        SmartSession(open: { box.session.openSmart()?.openDownloads() }, read: { $0.watched() }, close: { $0.close() }) { downloads in
            DownloadsList(box: downloads)
        }
        .modifier(VaultPageBars(title: S.DOWNLOADS, gallery: gallery))
    }
}

private struct DownloadsList: View {
    let box: SessionBox<IosDownloads>

    private var downloads: IosDownloads { box.session }

    var body: some View {
        let _ = box.watch.tick
        let here: [IosDownloadRow] = downloads.here
        let notHere: [IosDownloadRow] = downloads.notHere
        List {
            Section {
                Text(S.DOWNLOADS_INTRO).font(.subheadline).foregroundStyle(Palette.muted)
                VStack(alignment: .leading, spacing: 8) {
                    TwoLines(title: downloads.summaryTitle, line: downloads.summaryLine)
                    if downloads.summaryFraction >= 0 {
                        ProgressView(value: Double(downloads.summaryFraction)).tint(Palette.ember)
                    }
                }
                .frame(minHeight: 44)
                .accessibilityElement(children: .combine)
                if let freed = downloads.freed {
                    Label(freed, systemImage: "checkmark.circle").font(.subheadline.weight(.semibold))
                }
            }
            if !here.isEmpty {
                Section(S.DOWNLOADS_HERE) { rows(here) }
            }
            if !notHere.isEmpty {
                Section(S.DOWNLOADS_NOT_HERE) { rows(notHere) }
            }
            Section {
                if downloads.removeAllOffered {
                    Button(S.DOWNLOADS_REMOVE_ALL, role: .destructive) { downloads.askRemoveAll() }.frame(minHeight: 44)
                }
            } footer: {
                Text(S.DOWNLOADS_COLOURS)
            }
        }
        .listStyle(.insetGrouped)
        .onChange(of: downloads.freed) { _, freed in
            if let freed { AccessibilityNotification.Announcement(freed).post() }
        }
        .alert(downloads.problem ?? "", isPresented: Binding(get: { downloads.problem != nil }, set: { if !$0 { downloads.dismissProblem() } })) {
            Button(W.OK) { downloads.dismissProblem() }
        }
        // Its size, and that it is one time, before anything is fetched (Owner 2026-12-25).
        .alert(downloads.asking?.title ?? "", isPresented: Binding(get: { downloads.asking != nil }, set: { if !$0 { downloads.dismissAsk() } })) {
            Button(downloads.asking?.yesTitle ?? S.ASK_YES) { downloads.answer(yes: true) }
            Button(downloads.asking?.noTitle ?? S.ASK_NO, role: .cancel) { downloads.answer(yes: false) }
        } message: {
            Text(downloads.asking?.text ?? "")
        }
        .alert(downloads.removeAsking?.title ?? "", isPresented: Binding(get: { downloads.removeAsking != nil }, set: { if !$0 { downloads.dismissAsk() } })) {
            Button(downloads.removeAsking?.yesTitle ?? S.REMOVE_YES, role: .destructive) { downloads.answerRemove(yes: true) }
            Button(downloads.removeAsking?.noTitle ?? S.REMOVE_CANCEL, role: .cancel) { downloads.answerRemove(yes: false) }
        } message: {
            Text(downloads.removeAsking?.text ?? "")
        }
    }

    private func rows(_ list: [IosDownloadRow]) -> some View {
        ForEach(list, id: \.key) { row in
            SmartActionRow(symbol: row.symbol, title: row.title, line: row.line, fraction: row.fraction, button: row.actionTitle, enabled: row.enabled) {
                downloads.act(key: row.key)
            }
        }
    }
}

/// A symbol, a name with its line, a bar while something is on its way, and one button: beside them, or under them at
/// accessibility text sizes. Also on Delete What Was Found.
struct SmartActionRow: View {
    let symbol: String
    let title: String
    let line: String
    /// 0 to 1; below 0 for no bar.
    var fraction: Float = -1
    let button: String
    var role: ButtonRole? = nil
    var enabled: Bool = true
    let action: () -> Void

    @Environment(\.dynamicTypeSize) private var textSize

    var body: some View {
        let layout = textSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
            : AnyLayout(HStackLayout(alignment: .center, spacing: 12))
        layout {
            HStack(alignment: .firstTextBaseline, spacing: 12) {
                Image(systemName: symbol).foregroundStyle(Palette.muted).frame(width: 26).accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 6) {
                    TwoLines(title: title, line: line)
                    if fraction >= 0 {
                        ProgressView(value: Double(fraction)).tint(Palette.ember).accessibilityHidden(true)
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityElement(children: .combine)
            Button(role: role, action: action) {
                Text(button).font(.subheadline.weight(.semibold)).fixedSize()
                    .frame(minHeight: 30).contentShape(.rect)
            }
            .buttonStyle(.bordered)
            .buttonBorderShape(.capsule)
            .tint(role == .destructive ? Color.red : Palette.ember)
            .disabled(!enabled)
            .accessibilityLabel("\(button), \(title)")
        }
        .padding(.vertical, 2)
    }
}
