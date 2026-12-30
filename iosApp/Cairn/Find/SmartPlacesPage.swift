import Shared
import SwiftUI

/*
 * Screen 19 (2026-12-29): Vault > Smart Search > Where They Show, on `IosSmartPlaces`, as Android's: whether People and
 * Categories show in the albums row and before a search is typed. Each switch is saved as it is tapped; hiding deletes
 * nothing.
 */
struct SmartPlacesPage: View {
    let gallery: IosGallery
    let box: SessionBox<IosVaultTab>

    var body: some View {
        SmartSession(open: { box.session.openSmart()?.openPlaces() }, read: { $0.watched() }, close: { $0.close() }) { places in
            PlacesList(box: places)
        }
        .modifier(VaultPageBars(title: S.WHERE, gallery: gallery))
    }
}

private struct PlacesList: View {
    let box: SessionBox<IosSmartPlaces>

    private var places: IosSmartPlaces { box.session }

    var body: some View {
        let _ = box.watch.tick
        let groups: [IosPlaceGroup] = places.groups
        List {
            ForEach(groups, id: \.title) { group in
                Section {
                    ForEach(group.rows, id: \.key) { row in
                        Toggle(isOn: Binding(get: { row.on }, set: { places.change(key: row.key, on: $0) })) {
                            TwoLines(title: row.title, line: row.line)
                        }
                        .frame(minHeight: 44)
                    }
                } header: {
                    Text(group.title)
                } footer: {
                    if group.title == groups.last?.title { Text(S.WHERE_NOTE) }
                }
            }
        }
        .listStyle(.insetGrouped)
        .tint(Palette.switchOn)
        .alert(places.problem ?? "", isPresented: Binding(get: { places.problem != nil }, set: { if !$0 { places.dismissProblem() } })) {
            Button(W.OK) { places.dismissProblem() }
        }
    }
}
