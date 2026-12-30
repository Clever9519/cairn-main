import Shared
import SwiftUI

/*
 * What the tabs offer on an item, offered on a result of Search: the hold menu of a photo, a note, a file or a recording,
 * the filter menu (the tabs' Show and Sort, and an album or folder to hold the search to), and the bar while choosing.
 * Every action goes through `IosFound`.
 */

/// What a menu asks the page to do: the questions, sheets and prompts are the page's.
struct SearchAsks {
    let share: ([String]) -> Void
    let delete: ([String]) -> Void
    let pickDate: (String) -> Void
    let details: (String) -> Void
    let rename: (String) -> Void
    let elsewhere: (String) -> Void
    let move: (String) -> Void
    let addToAlbum: (String) -> Void
    let showText: (String) -> Void
}

extension GridSteps {
    /// One step smaller or larger, where the grid has no layers to move.
    func zoom(by steps: Int) {
        let next: Int = min(max(0, step + steps), Int(GridZoom.companion.LAST))
        guard next != step else { return }
        step = next
        keep()
    }
}

/// The Files tab's own tool sheet, over Search.
struct SearchFileTools: ViewModifier {
    let files: SessionBox<IosFilesTab>?

    func body(content: Content) -> some View {
        let _ = files?.watch.tick
        content.sheet(isPresented: Binding(get: { (files?.session.toolSheet ?? 0) != 0 }, set: { if !$0 { files?.session.closeTool() } })) {
            if let files { ScanToolSheet(tab: files.session, watch: files.watch) }
        }
    }
}

struct SearchHoldMenu: View {
    let search: IosSearch
    let found: IosFound
    /// "photo", "note", "file" or "audio".
    let kind: String
    let key: String
    let favourite: Bool
    let asks: SearchAsks
    let files: IosFilesTab?
    /// Recordings are being written down, so their words can be shown.
    let showsText: Bool

    var body: some View {
        if kind == "note" {
            AutoDeleteMenu(actions: found.actions, key: key) { asks.pickDate(key) }
        } else {
            Button(W.SHARE, systemImage: "square.and.arrow.up") { asks.share([key]) }
            Button(favourite ? W.UNFAVOURITE : W.FAVOURITE, systemImage: favourite ? "heart.slash" : "heart") {
                found.setFavourite(keys: [key], on: !favourite)
            }
            if kind == "photo" {
                Button(W.ADD_TO_ALBUM, systemImage: "rectangle.stack.badge.plus") { asks.addToAlbum(key) }
            }
            if kind != "photo" {
                Button(T.RENAME, systemImage: "pencil") { asks.rename(key) }
                Button(T.DETAILS, systemImage: "info.circle") { asks.details(key) }
            }
            if kind == "audio", showsText {
                Button(S.SHOW_TEXT, systemImage: "text.quote") { asks.showText(key) }
            }
            if kind == "file", let files {
                if files.offersCombine(key: key) {
                    Button(T.COMBINE, systemImage: "doc.on.doc") { files.openCombine(key: key) }
                }
                if files.offersSplit(key: key) {
                    Button(T.SPLIT, systemImage: "scissors") { files.openSplit(key: key) }
                }
            }
            if kind == "file" {
                Button(T.OPEN_ELSEWHERE, systemImage: "arrow.up.forward.app") { asks.elsewhere(key) }
            }
            Button(W.SAVE_TO_DEVICE, systemImage: "square.and.arrow.down") { found.actions.saveToDevice(key: key) }
            AutoDeleteMenu(actions: found.actions, key: key) { asks.pickDate(key) }
            if kind == "file" {
                Button(T.MOVE_TO_FOLDER, systemImage: "folder") { asks.move(key) }
            }
        }
        held
        Button(W.DELETE, systemImage: "trash", role: .destructive) { asks.delete([key]) }
    }

    /// While the search is held to an album or a folder: what that tab's menu offers inside one.
    @ViewBuilder private var held: some View {
        if let placeKey = search.placeKey, let place = search.places.first(where: { $0.key == placeKey }) {
            if place.folder && kind == "file" {
                Button(T.REMOVE_FROM_FOLDER, systemImage: "folder.badge.minus") { found.removeFrom(placeKey: placeKey, keys: [key]) }
            }
            if !place.folder && !place.smart && kind == "photo" {
                Button(W.USE_AS_COVER, systemImage: "photo") { found.useAsCover(placeKey: placeKey, key: key) }
                Button(W.REMOVE_FROM_ALBUM, systemImage: "rectangle.stack.badge.minus") { found.removeFrom(placeKey: placeKey, keys: [key]) }
            }
        }
    }
}

struct SearchFilterMenu: View {
    let box: SessionBox<IosSearch>
    /// How many photos stand across now.
    let columns: Int32
    /// "Dates…" asks the page for the sheet.
    let onDates: () -> Void

    var body: some View {
        let _ = box.watch.tick
        let search = box.session
        let kinds: [String] = search.kindLabels
        let sorts: [String] = search.sortLabels
        let places: [IphoneSearchPlace] = search.places
        let noteSorts: [String] = search.noteSortLabels
        let step: Int = GridSteps.shared.step
        let noGrid: Bool = search.usesList(columns: columns)
        Menu {
            // As the Photos tab's menu, for who cannot pinch.
            Button(W.ZOOM_IN, systemImage: "plus.magnifyingglass") { GridSteps.shared.zoom(by: -1) }
                .disabled(step == 0 || noGrid)
            Button(W.ZOOM_OUT, systemImage: "minus.magnifyingglass") { GridSteps.shared.zoom(by: 1) }
                .disabled(step == Int(GridZoom.companion.LAST) || noGrid)
            Picker(W.SHOW, selection: Binding(get: { Int(search.kindIndex) }, set: { search.chooseKind(index: Int32($0)) })) {
                ForEach(Array(kinds.enumerated()), id: \.offset) { i, label in Text(label).tag(i) }
            }
            .pickerStyle(.menu)
            Toggle("Favourites Only", isOn: Binding(get: { search.favouritesOnly }, set: { search.showFavouritesOnly(on: $0) }))
            Toggle("With a Note", isOn: Binding(get: { search.withNoteOnly }, set: { search.showWithNoteOnly(on: $0) }))
            Toggle(search.onTimerLabel, isOn: Binding(get: { search.onTimerOnly }, set: { search.showOnTimerOnly(on: $0) }))
            Button("\(search.dates.title)…", systemImage: "calendar", action: onDates)
            Picker(W.SORT, selection: Binding(get: { Int(search.sortIndex) }, set: { search.chooseSort(index: Int32($0)) })) {
                ForEach(Array(sorts.enumerated()), id: \.offset) { i, label in Text(label).tag(i) }
            }
            .pickerStyle(.menu)
            // The notes found have the Notes tab's own orders.
            Picker(T.NOTES, selection: Binding(get: { Int(search.noteSortIndex) }, set: { search.chooseNoteSort(index: Int32($0)) })) {
                ForEach(Array(noteSorts.enumerated()), id: \.offset) { i, label in Text(label).tag(i) }
            }
            .pickerStyle(.menu)
            placePicker(search.albumsWord, places.filter { !$0.folder })
            placePicker(T.FOLDERS, places.filter { $0.folder })
        } label: {
            Image(systemName: "slider.horizontal.3").foregroundStyle(search.narrowed ? Palette.ember : Color.primary)
        }
        .accessibilityLabel("Filter")
        .accessibilityValue(search.narrowed ? "On" : "Off")
    }

    /// Holds the search to one album or folder; "All Items" lets it go.
    @ViewBuilder private func placePicker(_ title: String, _ places: [IphoneSearchPlace]) -> some View {
        if !places.isEmpty {
            let search = box.session
            Picker(title, selection: Binding(get: { search.placeKey ?? "" }, set: { search.choosePlace(key: $0.isEmpty ? nil : $0) })) {
                Text(W.SHOW_ALL).tag("")
                ForEach(places, id: \.key) { place in Text(place.name).tag(place.key) }
            }
            .pickerStyle(.menu)
            .privacySensitive()
        }
    }
}
