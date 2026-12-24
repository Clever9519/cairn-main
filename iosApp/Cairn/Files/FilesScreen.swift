import Shared
import SwiftUI

/*
 * P33.12: the Files tab (board "files"), on `IosFilesTab`: folders on top, then the files outside them; a folder is the
 * same screen pushed over it. Doc Scan (Ember) and "+" bottom right, the undo bar above them. Select brings a bottom
 * toolbar. After files are added from the Files app, the question about the originals.
 */
struct FilesHome: View {
    let gallery: IosGallery
    let box: SessionBox<IosFilesTab>
    @State private var share: [String]?
    @State private var delete: [String]?
    @State private var pickDate: String?
    @State private var details: KeyTarget?
    @State private var prompt: NamePrompt?
    @State private var move: MoveTarget?
    /// Goes up when a change to the selection is done: selecting ends.
    @State private var changes = 0
    /// Recently Deleted, from the menu (build 15).
    @State private var showDeleted = false

    private var tab: IosFilesTab { box.session }

    var body: some View {
        let _ = box.watch.tick
        let reading = tab.readerKey != nil
        NavigationStack {
            screen(inFolder: false)
                .navigationDestination(isPresented: Binding(get: { tab.inFolder }, set: { if !$0 { tab.closeFolder() } })) {
                    screen(inFolder: true)
                }
                .navigationDestination(isPresented: $showDeleted) {
                    DeletedScreen(gallery: gallery, open: { tab.openDeleted() }, onGone: { tab.refresh() })
                }
        }
        .modifier(ItemFlows(
            actions: tab.actions, watch: box.watch, active: !reading, share: $share, delete: $delete, pickDate: $pickDate,
            onDeleted: { changed() }
        ))
        .modifier(OriginalsQuestion(adding: tab.adding, watch: box.watch))
        .modifier(NamePromptAlert(prompt: $prompt))
        .modifier(ElsewhereFlow(tab: tab, watch: box.watch, active: !reading))
        .sheet(item: $details) { target in
            FileDetails(tab: tab, key: target.key)
        }
        .sheet(item: $move) { target in
            FolderPicker(tab: tab, watch: box.watch, keys: target.keys, onMoved: { changed() })
        }
        .sheet(isPresented: Binding(get: { tab.toolSheet != 0 }, set: { if !$0 { tab.closeTool() } })) {
            ScanToolSheet(tab: tab, watch: box.watch)
        }
        .fullScreenCover(isPresented: Binding(get: { tab.readerKey != nil }, set: { if !$0 { tab.closeReader() } })) {
            ReaderScreen(gallery: gallery, tab: tab, watch: box.watch)
        }
        .onChange(of: tab.showWaiting, initial: true) { _, waiting in
            if waiting { tab.takeShow() }
        }
    }

    private func changed() {
        tab.clearSelection()
        changes += 1
    }

    private func screen(inFolder: Bool) -> some View {
        FilesScreen(
            gallery: gallery, tab: tab, watch: box.watch, inFolder: inFolder, changes: changes, onChanged: { changed() },
            onDeleted: {
                // From inside a folder, back to the top first: Recently Deleted opens over the list.
                if tab.inFolder { tab.closeFolder() }
                showDeleted = true
            },
            share: $share, delete: $delete, pickDate: $pickDate, details: $details, prompt: $prompt, move: $move
        )
    }
}

/// The files to put into a folder.
struct MoveTarget: Identifiable {
    let keys: [String]
    var id: String { keys.joined() }
}

private struct FilesScreen: View {
    let gallery: IosGallery
    let tab: IosFilesTab
    let watch: KotlinWatch
    let inFolder: Bool
    let changes: Int
    let onChanged: () -> Void
    let onDeleted: () -> Void
    @Binding var share: [String]?
    @Binding var delete: [String]?
    @Binding var pickDate: String?
    @Binding var details: KeyTarget?
    @Binding var prompt: NamePrompt?
    @Binding var move: MoveTarget?
    @State private var searchText = ""
    @State private var searching = false
    @State private var selecting = false
    @State private var askDeleteFolder = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let _ = watch.tick
        let filtered: String? = selecting ? nil : filesFilterWords(tab)
        List {
            if let filtered { filterLine(filtered) }
            AddingCard(adding: tab.adding, watch: watch).listRowSeparator(.hidden)
            if !inFolder && !selecting && tab.showFolders {
                Section(T.FOLDERS) {
                    ForEach(tab.folders, id: \.key) { folder in
                        Button { tab.openFolder(key: folder.key) } label: { FolderRow(folder: folder) }
                    }
                }
            }
            if tab.rows.isEmpty {
                empty.listRowSeparator(.hidden)
            } else {
                Section(tab.showFolders && !inFolder ? T.FILES : "") {
                    ForEach(tab.rows, id: \.key) { row in file(row) }
                }
            }
            Color.clear.frame(height: 90).listRowSeparator(.hidden).accessibilityHidden(true)
        }
        .listStyle(.plain)
        // So the line under the title is only as tall as its words.
        .environment(\.defaultMinListRowHeight, 1)
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.25), value: filtered)
        .scrollDismissesKeyboard(.immediately)
        .navigationTitle(selecting ? W.selected(count: tab.selectedCount) : (inFolder ? tab.folderName : T.FILES))
        .navigationBarTitleDisplayMode(selecting ? .inline : .large)
        .navigationBarBackButtonHidden(selecting)
        .searchable(text: $searchText, isPresented: $searching, placement: .navigationBarDrawer(displayMode: .automatic), prompt: W.SEARCH)
        .autocorrectionDisabled()
        .textInputAutocapitalization(.never)
        .writingToolsBehavior(.disabled)
        .onChange(of: searchText) { _, text in tab.setSearch(text: text) }
        .onDisappear { if !searchText.isEmpty { searchText = "" } }
        .toolbar { barItems }
        .toolbar(selecting ? .hidden : .automatic, for: .tabBar)
        .overlay(alignment: .bottomTrailing) {
            if !selecting {
                VStack(alignment: .trailing, spacing: 10) {
                    if let undo = tab.actions.undoText {
                        UndoBar(text: undo, onUndo: { tab.actions.undo() }, onTimeout: { tab.actions.dismissUndo() })
                    }
                    FloatingPair(
                        side: T.ADD_FILES, sideSymbol: "plus", main: T.DOC_SCAN, mainSymbol: "doc.viewfinder",
                        onSide: { tab.addFiles() }, onMain: { tab.scan(example: "") }
                    )
                }
            }
        }
        .confirmationDialog(T.DELETE_FOLDER, isPresented: $askDeleteFolder, titleVisibility: .visible) {
            Button(T.DELETE_FOLDER, role: .destructive) { tab.deleteFolder() }
            Button(W.CANCEL, role: .cancel) {}
        } message: {
            Text(T.DELETE_FOLDER_LINE)
        }
        .onChange(of: changes) { _, _ in selecting = false }
    }

    private func filterLine(_ words: String) -> some View {
        Text(words)
            .font(.subheadline)
            .foregroundStyle(Palette.muted)
            .listRowSeparator(.hidden)
            .listRowInsets(EdgeInsets(top: 0, leading: 20, bottom: 4, trailing: 20))
            .transition(.opacity)
    }

    @ViewBuilder
    private var empty: some View {
        if let help = tab.starterHelp, inFolder {
            VStack(spacing: 12) {
                EmptyCat(mood: CatMood.hello)
                Text(help.heading).font(.title3.weight(.semibold)).multilineTextAlignment(.center)
                Text(help.body).font(.subheadline).foregroundStyle(Palette.muted).multilineTextAlignment(.center)
                ForEach(help.examples, id: \.self) { example in
                    Button(example, systemImage: "doc.viewfinder") { tab.scan(example: example) }
                        .buttonStyle(.bordered).buttonBorderShape(.capsule).frame(minHeight: 44)
                }
            }
            .padding(.vertical, 30)
            .frame(maxWidth: .infinity)
        } else if !searchText.isEmpty {
            EmptyMessage(title: W.NOTHING_MATCHES, mood: CatMood.nothingFound, button: W.CLEAR_SEARCH, action: { searchText = "" })
        } else if tab.favouritesOnly {
            EmptyMessage(
                title: W.NO_FAVOURITES, line: W.NO_FAVOURITES_LINE, mood: CatMood.nothingFound,
                button: W.SHOW_EVERYTHING, action: { tab.setFavouritesOnly(on: false) }
            )
        } else if tab.chipIndex != 0 {
            EmptyMessage(title: T.NO_KIND_HERE, mood: CatMood.nothingFound, button: W.SHOW_EVERYTHING, action: { tab.selectChip(index: 0) })
        } else if inFolder {
            EmptyMessage(title: "Nothing in this folder yet", line: "Add files or scan a document.", mood: CatMood.hello)
        } else if tab.total > 0 {
            EmptyMessage(title: T.ALL_IN_FOLDERS, mood: CatMood.hello)
        } else {
            EmptyMessage(title: "No files yet", line: "Add documents from your phone with +.", mood: CatMood.hello)
        }
    }

    private func file(_ row: IosFileRow) -> some View {
        let selected = selecting && tab.isSelected(key: row.key)
        return Button {
            if selecting { tab.toggle(key: row.key) } else { tab.open(key: row.key) }
        } label: {
            face(row, selected: selected)
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(spoken(row))
        .accessibilityAddTraits(selected ? [.isButton, .isSelected] : .isButton)
        .contextMenu {
            if !selecting {
                FileMenu(tab: tab, row: row, share: $share, delete: $delete, pickDate: $pickDate, details: $details, prompt: $prompt)
                Button(T.MOVE_TO_FOLDER, systemImage: "folder") { move = MoveTarget(keys: [row.key]) }
                if inFolder {
                    Button(T.REMOVE_FROM_FOLDER, systemImage: "folder.badge.minus") { tab.removeFromFolder(keys: [row.key]) }
                }
            }
        }
        .swipeActions(edge: .trailing) {
            if !selecting { Button(W.DELETE, systemImage: "trash") { delete = [row.key] }.tint(.red) }
        }
    }

    private func face(_ row: IosFileRow, selected: Bool) -> some View {
        HStack(spacing: 12) {
            if selecting {
                Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                    .font(.title3)
                    .foregroundStyle(selected ? Palette.ember : Palette.muted)
            }
            KindTile(letters: row.tile, kind: row.kind)
            VStack(alignment: .leading, spacing: 2) {
                Text(row.name).font(.body.weight(.medium)).lineLimit(2)
                HStack(spacing: 6) {
                    Text(row.line).lineLimit(1)
                    if row.favourite { Image(systemName: "heart.fill").foregroundStyle(Palette.ember) }
                    if row.hasTimer { Image(systemName: "timer") }
                }
                .font(.footnote).foregroundStyle(Palette.muted)
            }
            Spacer(minLength: 0)
            if tab.openingKey == row.key { ProgressView() }
        }
        .contentShape(Rectangle())
    }

    // Step by step: a long `+` chain with choices in it is what the compiler gave up on in build 14.
    private func spoken(_ row: IosFileRow) -> String {
        var words = "\(row.name), \(row.line)"
        if row.favourite { words += ", favourite" }
        if row.hasTimer { words += ", auto-delete set" }
        return words
    }

    @ToolbarContentBuilder
    private var barItems: some ToolbarContent {
        if selecting {
            ToolbarItem(placement: .topBarLeading) {
                Button(tab.selectedCount > 0 ? W.SELECT_NONE : W.SELECT_ALL) {
                    if tab.selectedCount > 0 { tab.clearSelection() } else { tab.selectAll() }
                }
            }
            ToolbarItem(placement: .topBarTrailing) {
                Button(W.DONE) {
                    selecting = false
                    tab.clearSelection()
                }
                .buttonStyle(.glassProminent)
                .tint(Palette.emberFill)
            }
            ToolbarItemGroup(placement: .bottomBar) {
                Button { share = tab.selectedKeys } label: { Label(W.SHARE, systemImage: "square.and.arrow.up") }
                    .disabled(tab.selectedCount == 0)
                Spacer()
                Button { tab.setFavourite(keys: tab.selectedKeys, on: !tab.selectionAllFavourite) } label: {
                    Label(tab.selectionAllFavourite ? W.UNFAVOURITE : W.FAVOURITE, systemImage: tab.selectionAllFavourite ? "heart.slash" : "heart")
                }
                .disabled(tab.selectedCount == 0)
                Spacer()
                Menu {
                    Button(T.MOVE_TO_FOLDER, systemImage: "folder") { move = MoveTarget(keys: tab.selectedKeys) }
                    if inFolder {
                        Button(T.REMOVE_FROM_FOLDER, systemImage: "folder.badge.minus") {
                            tab.removeFromFolder(keys: tab.selectedKeys)
                            onChanged()
                        }
                    }
                } label: {
                    Label(T.MOVE_TO_FOLDER, systemImage: "folder")
                }
                .disabled(tab.selectedCount == 0)
                Spacer()
                Button { delete = tab.selectedKeys } label: { Label(W.DELETE, systemImage: "trash") }
                    .disabled(tab.selectedCount == 0)
            }
        } else {
            ToolbarItemGroup(placement: .topBarTrailing) {
                Button { searching = true } label: { Label(W.SEARCH, systemImage: "magnifyingglass") }
                FilterMenu(tab: tab, watch: watch)
                Menu { moreMenu } label: { Label(W.MORE, systemImage: "ellipsis") }
            }
            ToolbarItem(placement: .topBarTrailing) { LockButton(gallery: gallery) }
        }
    }

    @ViewBuilder
    private var moreMenu: some View {
        Button(W.SELECT, systemImage: "checkmark.circle") { selecting = true }.disabled(tab.rows.isEmpty)
        Picker(selection: Binding(get: { Int(tab.sortIndex) }, set: { tab.setSort(index: Int32($0)) })) {
            Text(T.SORT_NEWEST).tag(0)
            Text(T.SORT_OLDEST).tag(1)
            Text(T.SORT_NAME).tag(2)
            Text(T.SORT_LARGEST).tag(3)
        } label: {
            Label(W.SORT, systemImage: "arrow.up.arrow.down")
        }
        .pickerStyle(.menu)
        if inFolder {
            Button(T.RENAME_FOLDER, systemImage: "pencil") {
                prompt = NamePrompt(title: T.RENAME_FOLDER, placeholder: T.FOLDER_NAME, start: tab.folderName, button: W.SAVE) { tab.renameFolder(name: $0) }
            }
            Button(T.DELETE_FOLDER, systemImage: "trash", role: .destructive) { askDeleteFolder = true }
        } else {
            Button(T.NEW_FOLDER, systemImage: "folder.badge.plus") { newFolder("") }
            Menu("Suggested Folders") {
                ForEach(tab.folderIdeas, id: \.self) { idea in Button(idea) { newFolder(idea) } }
            }
        }
        Divider()
        Button("\(W.RECENTLY_DELETED) (\(tab.deletedCount))", systemImage: "trash") { onDeleted() }
    }

    private func newFolder(_ name: String) {
        prompt = NamePrompt(title: T.NEW_FOLDER, placeholder: T.FOLDER_NAME, start: name, button: W.CREATE) { tab.createFolder(name: $0, keys: []) }
    }
}

/// What the list is narrowed to, in words ("PDFs only"), or nil. The kind and Favourites can both be on.
@MainActor
private func filesFilterWords(_ tab: IosFilesTab) -> String? {
    let chosen = Int(tab.chipIndex)
    let labels: [String] = tab.chipLabels
    let kind: String? = chosen > 0 && chosen < labels.count ? labels[chosen] : nil
    let favourites: Bool = tab.favouritesOnly
    if let kind { return favourites ? "\(kind), favourites only" : "\(kind) only" }
    return favourites ? "Favourites only" : nil
}

/// The filter button at the top (P33.24): the kinds with a tick, then Favourites Only. Orange while one is on. It reads
/// Kotlin itself, since a toolbar does not follow its page.
private struct FilterMenu: View {
    let tab: IosFilesTab
    let watch: KotlinWatch

    var body: some View {
        let _ = watch.tick
        let chosen = Int(tab.chipIndex)
        let labels: [String] = tab.chipLabels
        let favourites: Bool = tab.favouritesOnly
        let words: String? = filesFilterWords(tab)
        if tab.total > 0 || words != nil {
            Menu {
                Picker("Kind", selection: Binding(get: { chosen }, set: { tab.selectChip(index: Int32($0)) })) {
                    ForEach(Array(labels.enumerated()), id: \.offset) { i, label in Text(label).tag(i) }
                }
                .pickerStyle(.inline)
                Divider()
                Toggle("Favourites Only", isOn: Binding(get: { favourites }, set: { tab.setFavouritesOnly(on: $0) }))
            } label: {
                Image(systemName: "slider.horizontal.3")
                    .foregroundStyle(words == nil ? Color.primary : Palette.ember)
            }
            .accessibilityLabel("Filter")
            .accessibilityValue(words ?? "Off")
        }
    }
}

/// A file's menu, in the list and in the reader.
struct FileMenu: View {
    let tab: IosFilesTab
    let row: IosFileRow
    @Binding var share: [String]?
    @Binding var delete: [String]?
    @Binding var pickDate: String?
    @Binding var details: KeyTarget?
    @Binding var prompt: NamePrompt?
    var inReader = false

    var body: some View {
        Button(W.SHARE, systemImage: "square.and.arrow.up") { share = [row.key] }
        Button(row.favourite ? W.UNFAVOURITE : W.FAVOURITE, systemImage: row.favourite ? "heart.slash" : "heart") {
            tab.setFavourite(keys: [row.key], on: !row.favourite)
        }
        Button(T.RENAME, systemImage: "pencil") {
            prompt = NamePrompt(title: T.RENAME, placeholder: W.NAME, start: tab.name(key: row.key), button: W.SAVE) { name in
                tab.rename(key: row.key, name: name)
                return nil
            }
        }
        Button(T.DETAILS, systemImage: "info.circle") { details = KeyTarget(key: row.key) }
        if !inReader, tab.offersCombine(key: row.key) {
            Button(T.COMBINE, systemImage: "doc.on.doc") { tab.openCombine(key: row.key) }
        }
        if !inReader, tab.offersSplit(key: row.key) {
            Button(T.SPLIT, systemImage: "scissors") { tab.openSplit(key: row.key) }
        }
        Button(T.OPEN_ELSEWHERE, systemImage: "arrow.up.forward.app") { tab.askElsewhere(key: row.key) }
        Button(W.SAVE_TO_DEVICE, systemImage: "square.and.arrow.down") { tab.actions.saveToDevice(key: row.key) }
        AutoDeleteMenu(actions: tab.actions, key: row.key) { pickDate = row.key }
        Button(W.DELETE, systemImage: "trash", role: .destructive) { delete = [row.key] }
    }
}

struct FileDetails: View {
    let tab: IosFilesTab
    let key: String

    var body: some View {
        DetailsSheet(
            title: tab.name(key: key), facts: tab.facts(key: key), timer: tab.actions.timerText(key: key), start: tab.note(key: key),
            onNote: { tab.saveNote(key: key, text: $0) }
        )
    }
}

/// "Open in Another App": why the vault cannot show it (if so) and what the other app gets; then a problem, if any.
struct ElsewhereFlow: ViewModifier {
    let tab: IosFilesTab
    let watch: KotlinWatch
    let active: Bool

    func body(content: Content) -> some View {
        let _ = watch.tick
        content
            .alert(
                "Open in another app?",
                isPresented: Binding(get: { active && tab.elsewhereKey != nil }, set: { _ in })
            ) {
                Button(T.OPEN) { tab.openElsewhere() }
                Button(W.CANCEL, role: .cancel) { tab.dismissElsewhere() }
            } message: {
                Text(tab.elsewhereText)
            }
            .overlay {
                if active && tab.preparing { ProgressCard(title: W.PREPARING_ONE, line: W.COPYING, progress: nil, onStop: nil) }
            }
            .alert(
                tab.problem ?? "",
                isPresented: Binding(get: { active && tab.problem != nil }, set: { if !$0 { tab.dismissProblem() } })
            ) {
                Button(W.OK) { tab.dismissProblem() }
            }
    }
}

/// The few letters that say what a file is.
private struct KindTile: View {
    let letters: String
    let kind: Int32

    var body: some View {
        Text(letters)
            .font(.caption2.weight(.bold))
            .minimumScaleFactor(0.6)
            .lineLimit(1)
            .padding(.horizontal, 3)
            .frame(width: 44, height: 44)
            .foregroundStyle(kind == 1 ? Palette.ember : (kind == 0 ? Palette.rose : Palette.muted))
            .background(Color(.secondarySystemFill), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            .dynamicTypeSize(...DynamicTypeSize.xxLarge)
    }
}

struct FolderRow: View {
    let folder: IosFolderRow

    private var symbol: String {
        switch folder.starter {
        case 0: "person.text.rectangle"
        case 1: "cross.case"
        case 2: "indianrupeesign.circle"
        case 3: "graduationcap"
        default: "folder"
        }
    }

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: symbol)
                .font(.title3)
                .foregroundStyle(Palette.ember)
                .frame(width: 44, height: 44)
                .background(Color(.secondarySystemFill), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            VStack(alignment: .leading, spacing: 2) {
                Text(folder.name).font(.body.weight(.medium)).foregroundStyle(.primary).lineLimit(2)
                Text(folder.countText).font(.footnote).foregroundStyle(Palette.muted)
            }
            Spacer(minLength: 0)
            Image(systemName: "chevron.forward").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary).accessibilityHidden(true)
        }
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }
}

/// A filter that is on or off.
struct Chip: View {
    let label: String
    let on: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(label)
                .font(.subheadline.weight(on ? .semibold : .regular))
                .foregroundStyle(on ? Palette.onEmber : Color.primary)
                .padding(.horizontal, 14)
                .frame(minHeight: 36)
                .background(on ? Palette.emberFill : Color(.secondarySystemFill), in: Capsule())
                .frame(minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(on ? .isSelected : [])
    }
}

/// The folder to put files in: "New Folder" first, then every folder.
private struct FolderPicker: View {
    let tab: IosFilesTab
    let watch: KotlinWatch
    let keys: [String]
    let onMoved: () -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var prompt: NamePrompt?

    var body: some View {
        let _ = watch.tick
        NavigationStack {
            List {
                Button(T.NEW_FOLDER, systemImage: "folder.badge.plus") {
                    prompt = NamePrompt(title: T.NEW_FOLDER, placeholder: T.FOLDER_NAME, start: "", button: W.CREATE) { name in
                        let problem = tab.createFolder(name: name, keys: keys)
                        if problem == nil {
                            onMoved()
                            dismiss()
                        }
                        return problem
                    }
                }
                ForEach(tab.folders, id: \.key) { folder in
                    Button {
                        tab.moveToFolder(folderKey: folder.key, keys: keys)
                        onMoved()
                        dismiss()
                    } label: {
                        FolderRow(folder: folder)
                    }
                    .buttonStyle(.plain)
                }
            }
            .navigationTitle(T.MOVE_TO_FOLDER)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button(W.CANCEL) { dismiss() } } }
            .modifier(NamePromptAlert(prompt: $prompt))
        }
        .presentationDetents([.medium, .large])
    }
}

/// Combine with another scan, or move pages to a new PDF.
private struct ScanToolSheet: View {
    let tab: IosFilesTab
    let watch: KotlinWatch
    @Environment(\.dynamicTypeSize) private var textSize

    var body: some View {
        let _ = watch.tick
        NavigationStack {
            Group {
                if let working = tab.toolWorking {
                    VStack(spacing: 14) {
                        ProgressView()
                        Text(working).font(.subheadline)
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                } else if tab.toolSheet == 1 {
                    combine
                } else {
                    split
                }
            }
            .navigationTitle(tab.toolSheet == 1 ? T.COMBINE : T.SPLIT)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button(W.CANCEL) { tab.closeTool() } } }
        }
        .presentationDetents([.medium, .large])
    }

    private var combine: some View {
        List {
            Section(footer: Text(tab.toolLine)) {
                if tab.combineRows.isEmpty { Text(tab.combineEmpty) }
                ForEach(tab.combineRows, id: \.index) { row in
                    Button { tab.combineWith(index: row.index) } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(row.name).foregroundStyle(row.enabled ? Color.primary : Color.secondary)
                            Text(row.detail).font(.footnote).foregroundStyle(Palette.muted)
                        }
                    }
                    .disabled(!row.enabled)
                }
            }
        }
    }

    private var split: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Text(tab.toolLine).font(.subheadline).foregroundStyle(Palette.muted)
                HStack {
                    Chip(label: T.SECOND_HALF, on: false) { tab.splitSecondHalf() }
                    if tab.splitAnyPicked { Chip(label: T.CLEAR, on: false) { tab.splitClear() } }
                }
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: textSize.isAccessibilitySize ? 2 : 4), spacing: 8) {
                    ForEach(0..<Int(tab.splitPages), id: \.self) { page in
                        Watched(watch) { splitPage(page) }
                    }
                }
            }
            .padding(20)
        }
        .safeAreaInset(edge: .bottom) {
            MainButton(title: tab.splitButton) { tab.splitMove() }.disabled(!tab.splitReady).padding(.horizontal, 20).padding(.vertical, 12)
        }
    }

    private func splitPage(_ page: Int) -> some View {
        let picked = tab.splitPicked(page: Int32(page))
        return Button { tab.splitToggle(page: Int32(page)) } label: {
            VStack(spacing: 4) {
                Text("\(page + 1)").font(.title3.weight(.semibold)).monospacedDigit()
                Image(systemName: picked ? "checkmark.circle.fill" : "circle").foregroundStyle(picked ? Palette.ember : Palette.muted)
            }
            .frame(maxWidth: .infinity, minHeight: 72)
            .background(Color(.secondarySystemFill), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        }
        .buttonStyle(.plain)
        .accessibilityLabel(picked ? "Page \(page + 1), will move" : "Page \(page + 1), stays")
    }
}
