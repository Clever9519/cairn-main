import Shared
import SwiftUI

/*
 * Screen 19 (2026-12-29): Vault > Smart Search > Delete What Was Found, on `IosSmartFound`. On Android the button is on
 * each feature's sheet; here the features that have something saved stand in one list, each with how much and Delete.
 * Nothing goes without the question. The photos and recordings stay.
 */
struct SmartFoundPage: View {
    let gallery: IosGallery
    let box: SessionBox<IosVaultTab>

    var body: some View {
        SmartSession(open: { box.session.openSmart()?.openFound() }, read: { $0.watched() }, close: { $0.close() }) { found in
            FoundList(box: found)
        }
        .modifier(VaultPageBars(title: S.DELETE_FOUND, gallery: gallery))
    }
}

private struct FoundList: View {
    let box: SessionBox<IosSmartFound>

    private var found: IosSmartFound { box.session }

    var body: some View {
        let _ = box.watch.tick
        let rows: [IosFoundRow] = found.rows
        List {
            Section {
                if found.nothing {
                    Text(S.NOTHING_FOUND).foregroundStyle(Palette.muted).frame(minHeight: 44)
                }
                ForEach(rows, id: \.key) { row in
                    SmartActionRow(symbol: row.symbol, title: row.title, line: row.line, button: S.DELETE_FOUND_YES, role: .destructive, enabled: !found.deleting) {
                        found.ask(key: row.key)
                    }
                }
            } footer: {
                Text(S.OFF_KEEPS)
            }
        }
        .listStyle(.insetGrouped)
        .onChange(of: found.reading) { found.refresh() }
        .alert(found.asking?.title ?? "", isPresented: Binding(get: { found.asking != nil }, set: { if !$0 { found.dismissAsk() } })) {
            Button(found.asking?.yesTitle ?? S.DELETE_FOUND_YES, role: .destructive) { found.answer(yes: true) }
            Button(found.asking?.noTitle ?? S.CANCEL, role: .cancel) { found.answer(yes: false) }
        } message: {
            Text(found.asking?.text ?? "")
        }
        .alert(found.problem ?? "", isPresented: Binding(get: { found.problem != nil }, set: { if !$0 { found.dismissProblem() } })) {
            Button(W.OK) { found.dismissProblem() }
        }
    }
}
