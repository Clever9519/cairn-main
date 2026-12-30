import Shared
import SwiftUI

/*
 * The one search page over photos, notes, files and audio (Owner's screen 2), for Apple's search tab. Its session
 * (`IosSearchTab`) is the tabs' view's to keep and close, as theirs are, so nothing is lost on a change of tab; a lock
 * drops everything in Kotlin. What is tapped opens where it
 * stands: a photo in the Photos tab's own viewer, a note in its editor, a file in the reader, a recording in a sheet with
 * its words, or in its row by its circle. A person or a category opens as its album in Photos, as from the People page, and
 * leaving it comes back here.
 */
struct SearchPage: View {
    let gallery: IosGallery
    let box: SessionBox<IosSearchTab>
    let parts: SearchParts
    // None of them is this page's to close.
    private var results: SessionBox<IosSearch>? { parts.results }
    private var found: SessionBox<IosFound>? { parts.found }
    private var files: SessionBox<IosFilesTab>? { parts.files }
    private var notes: SessionBox<IosNotesTab>? { parts.notes }
    private var audio: SessionBox<IosAudioTab>? { parts.audio }
    private var photos: SessionBox<IosPhotosTab>? { parts.photos }
    private var fix: SessionBox<IosCorrections>? { parts.fix }
    @State private var addToAlbum: AlbumTarget?
    @State private var naming: NameTarget?
    @State private var showDates = false
    @Namespace private var zoom
    @State private var text = ""
    /// The start this page has taken up, of a search opened from an album (`IosSearchTab.starts`).
    @State private var started: Int32 = 0
    @FocusState private var typing: Bool
    @State private var viewing: ViewerTarget?
    @State private var editor: SessionBox<IosNoteEditor>?
    /// The note the editor page draws: kept while the page slides out after [editor] is gone (as the Notes tab).
    @State private var shown: SessionBox<IosNoteEditor>?
    @State private var share: [String]?
    @State private var delete: [String]?
    @State private var pickDate: String?
    @State private var details: KeyTarget?
    @State private var prompt: NamePrompt?
    @State private var journal = false
    /// The entry tapped in the Journal, opened once its sheet has left.
    @State private var entry: String?
    /// How many photos stand across now, for what is chosen.
    @State private var columns: Int32 = 4
    @State private var recording: KeyTarget?
    /// The recording that plays in its row.
    @State private var sound = SearchSound()
    /// A recording's words, from its hold.
    @State private var shownText: SessionBox<IosShownText>?
    @State private var move: MoveTarget?

    var body: some View {
        let _ = box.watch.tick
        let selecting: Bool = results?.session.selecting ?? false
        let _ = results?.watch.tick
        let _ = files?.watch.tick
        let _ = notes?.watch.tick
        let _ = audio?.watch.tick
        let _ = found?.watch.tick
        let _ = photos?.watch.tick
        asking(opening(page(selecting)))
    }

    // In three parts, so the compiler gets through each.

    /// The results with their bars, and the note that opens over them.
    private func page(_ selecting: Bool) -> some View {
        let title: String = selecting ? W.selected(count: Int32(chosen.count)) : (results?.session.placeName ?? W.SEARCH)
        return NavigationStack {
            Group {
                if let results {
                    SearchResultsView(gallery: gallery, box: results, audio: audio?.session, sound: sound, taps: taps, zoom: zoom, onColumns: { columns = $0 })
                } else {
                    Color.clear
                }
            }
            // Inside the stack, so it never lies over the choosing bar.
            .overlay(alignment: .bottom) { undoBars }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(selecting ? .inline : .automatic)
            .toolbar(selecting ? .hidden : .automatic, for: .tabBar)
            .toolbar { bar }
            // Vault > Smart Search, offered while a feature is on, as the tabs' fields did.
            .searchSuggestions { SmartShortcut(gallery: gallery, typed: text) }
            // As the tabs' fields: "Smart search" and how far reading is while a smart feature is on. The page reads the
            // results' watch above, so it is drawn again as reading goes on.
            // The field stands with the tab bar, which goes while choosing: it is at the top then, so the words can still change.
            .searchable(text: $text, placement: selecting ? .navigationBarDrawer(displayMode: .always) : .automatic, prompt: gallery.searchPrompt(plain: results?.session.hint ?? W.SEARCH))
            .searchFocused($typing)
            .autocorrectionDisabled()
            .textInputAutocapitalization(.never)
            .writingToolsBehavior(.disabled)
            .onChange(of: text) { _, words in results?.session.type(text: words) }
            .navigationDestination(isPresented: Binding(get: { editor != nil }, set: { if !$0 { closeEditor() } })) {
                // The page keeps its note while it slides out.
                if let shown { NoteEditorScreen(gallery: gallery, box: shown) { closeEditor() } }
            }
        }
    }

    /// What a tap opens over the page.
    private func opening(_ content: some View) -> some View {
        content
        .fullScreenCover(item: $viewing, onDismiss: {
            results?.session.refresh()
            SmartDoor.closed(gallery)
        }) { target in
            if let photos {
                ViewerScreen(box: target.box, gallery: gallery, startKey: target.key, over: .grid(photos.session, inAlbum: false))
                    .navigationTransition(.zoom(sourceID: target.key, in: zoom))
            }
        }
        .fullScreenCover(isPresented: Binding(get: { files?.session.readerKey != nil }, set: { if !$0 { files?.session.closeReader() } }), onDismiss: { results?.session.refresh() }) {
            if let files { ReaderScreen(gallery: gallery, tab: files.session, watch: files.watch) }
        }
        .sheet(item: $recording, onDismiss: {
            results?.session.refresh()
            SmartDoor.closed(gallery)
        }) { target in
            if let audio { SearchRecording(gallery: gallery, box: audio, key: target.key) }
        }
        // Read again, or other columns: what is not drawn any more does not play on.
        .onChange(of: results?.watch.tick ?? 0) { _, _ in stopUndrawn() }
        .onChange(of: columns) { _, _ in stopUndrawn() }
    }

    /// The questions, the sheets and what is said.
    private func asking(_ content: some View) -> some View {
        let generation: Int64 = results?.session.generation ?? 0
        return content
        .modifier(SearchFileQuestions(files: files))
        .modifier(SearchPhotoQuestions(
            found: found, active: viewing == nil, share: $share, delete: $delete, pickDate: $pickDate,
            onDeleted: { results?.session.select(on: false) },
            // Chosen under other words or another filter: said before they are deleted or shared.
            first: { results?.session.notOnPage(keys: $0, columns: columns) }
        ))
        // Something was deleted, brought back or changed from here: the results are read again. Not on the steps of a share.
        .onChange(of: generation) { _, _ in results?.session.refresh() }
        // A person or a category can also go without a change to the vault: choosing ends then too.
        .onChange(of: results?.session.placeKey) { _, _ in results?.session.refresh() }
        .modifier(SearchSheets(
            notes: notes, found: found, files: files, journal: $journal, entry: $entry, details: $details, prompt: $prompt,
            move: $move, shownText: $shownText, openEntry: { openNote($0) }, moved: { results?.session.select(on: false) }
        ))
        // Add to Album is the Photos tab's sheet, with People and Categories, over the chosen ones.
        .sheet(item: $addToAlbum, onDismiss: {
            results?.session.refresh()
            SmartDoor.closed(gallery)
        }) { target in
            if let photos {
                AddToAlbumSheet(tab: photos.session, watch: photos.watch, gallery: gallery, fix: fix, itemKey: target.itemKey, onNew: {
                    addToAlbum = nil
                    naming = NameTarget(kind: .new, withSelection: target.itemKey.isEmpty, itemKey: target.itemKey)
                }, onDone: {
                    addToAlbum = nil
                    if target.itemKey.isEmpty { results?.session.select(on: false) }
                })
            }
        }
        .sheet(isPresented: $showDates) {
            if let results { FilterDatesSheet(dates: results.session.dates).watching(results.watch) }
        }
        .modifier(SearchAlbumNames(photos: photos, naming: $naming, made: { results?.session.select(on: false) }))
        .modifier(SearchPhotoProblem(photos: photos, active: viewing == nil && addToAlbum == nil && naming == nil))
        .overlay {
            if let fix {
                Color.clear.allowsHitTesting(false).modifier(SmartCorrectionMessages(box: fix, paused: viewing != nil || addToAlbum != nil, bottom: 72))
            }
        }
        .onChange(of: box.session.starts) { _, _ in startOver() }
        .onAppear { open() }
        .onDisappear {
            sound.close()
            closeEditor(now: true)
        }
    }

    /// All that is chosen, also under other words or another filter: the title counts it and the bar acts on it.
    private var chosen: [String] { results?.session.chosenKeys(columns: columns) ?? [] }

    @ToolbarContentBuilder private var bar: some ToolbarContent {
        let search: IosSearch? = results?.session
        let active: Bool = search?.active ?? false
        let selecting: Bool = search?.selecting ?? false
        if selecting {
            ToolbarItem(placement: .topBarLeading) {
                if chosen.isEmpty {
                    Button(W.SELECT_ALL) { results?.session.selectAll(columns: columns) }
                } else {
                    // Choosing goes on, with nothing chosen.
                    Button(W.SELECT_NONE) { results?.session.select(on: true) }
                }
            }
            if active, let results {
                // What is chosen stays while the filter changes, as it does while the words do.
                ToolbarItem(placement: .topBarTrailing) { SearchFilterMenu(box: results, columns: columns) { showDates = true } }
            }
            ToolbarItem(placement: .topBarTrailing) {
                Button(W.DONE) { results?.session.select(on: false) }
                    .buttonStyle(.glassProminent)
                    .tint(Palette.emberFill)
            }
            ToolbarItemGroup(placement: .bottomBar) { choosingBar }
        } else {
            if let search, search.allKey != nil {
                // The way back from See All.
                ToolbarItem(placement: .topBarLeading) {
                    Button("Results", systemImage: "chevron.backward") { _ = search.leaveAll() }
                        .labelStyle(.titleAndIcon)
                }
            }
            if active, let results {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    SearchFilterMenu(box: results, columns: columns) { showDates = true }
                    Button(W.SELECT, systemImage: "checkmark.circle") {
                        sound.close()
                        results.session.select(on: true)
                    }
                }
            }
            ToolbarItem(placement: .topBarTrailing) { LockButton(gallery: gallery) }
        }
    }

    @ViewBuilder private var choosingBar: some View {
        if let search = results?.session, let actions = found?.session {
            let keys: [String] = chosen
            let shareable: Bool = search.canShare(keys: keys)
            let all: Bool = actions.allFavourite(keys: keys)
            let held: IphoneSearchPlace? = search.places.first(where: { $0.key == search.placeKey })
            Button { share = keys } label: { Label(W.SHARE, systemImage: "square.and.arrow.up") }
                .disabled(!shareable)
            Spacer()
            Button { actions.setFavourite(keys: keys, on: !all) } label: {
                Label(all ? W.UNFAVOURITE : W.FAVOURITE, systemImage: all ? "heart.slash" : "heart")
            }
            .disabled(!shareable)
            Spacer()
            if search.allPictures(keys: keys) {
                Button { addAlbum(keys: keys, one: "") } label: { Label(W.ADD_TO_ALBUM, systemImage: "rectangle.stack.badge.plus") }
                Spacer()
                if let held, held.smart {
                    // Only those of theirs: others may be chosen from another search.
                    let keys: [String] = search.inPlace(keys: chosen)
                    if !keys.isEmpty, let line = fix?.session.takeOutTitle(keys: keys) {
                        // "Not in Dogs" or "This Isn't Nina", as in their album.
                        Menu {
                            Button(line, systemImage: "person.crop.circle.badge.minus") {
                                fix?.session.takeOut(keys: keys)
                                search.select(on: false)
                            }
                        } label: { Label(W.MORE, systemImage: "ellipsis.circle") }
                        Spacer()
                    }
                }
                if let held, !held.folder, !held.smart, !search.inPlace(keys: keys).isEmpty {
                    Button {
                        actions.removeFrom(placeKey: held.key, keys: keys)
                        search.select(on: false)
                    } label: { Label(W.REMOVE_FROM_ALBUM, systemImage: "rectangle.stack.badge.minus") }
                    Spacer()
                }
            }
            if search.allFiles(keys: keys) {
                Button { move = MoveTarget(keys: keys) } label: { Label(T.MOVE_TO_FOLDER, systemImage: "folder") }
                Spacer()
                if let held, held.folder, !search.inPlace(keys: keys).isEmpty {
                    Button {
                        actions.removeFrom(placeKey: held.key, keys: keys)
                        search.select(on: false)
                    } label: { Label(T.REMOVE_FROM_FOLDER, systemImage: "folder.badge.minus") }
                    Spacer()
                }
            }
            Button { delete = keys } label: { Label(W.DELETE, systemImage: "trash") }
                .disabled(keys.isEmpty)
        }
    }

    /// [one]: the one item a hold asked about; empty for what is chosen.
    private func addAlbum(keys: [String], one: String) {
        guard let photos, !keys.isEmpty else { return }
        photos.session.chooseListed(keys: keys)
        addToAlbum = AlbumTarget(itemKey: one)
    }

    private var asks: SearchAsks {
        SearchAsks(
            share: { keys in
                sound.pause()
                share = keys
            },
            delete: { delete = $0 },
            pickDate: { pickDate = $0 },
            details: { details = KeyTarget(key: $0) },
            rename: { key in
                guard let finder = found?.session else { return }
                // As the Audio and the Files tab ask.
                let recorded: Bool = finder.isRecording(key: key)
                prompt = NamePrompt(
                    title: T.RENAME, placeholder: recorded ? finder.name(key: key) : W.NAME, start: finder.givenName(key: key),
                    button: W.SAVE, line: recorded ? T.NAME_LINE : nil
                ) { name in
                    finder.saveName(key: key, text: name)
                    return nil
                }
            },
            elsewhere: { files?.session.askElsewhere(key: $0) },
            move: { move = MoveTarget(keys: [$0]) },
            addToAlbum: { addAlbum(keys: [$0], one: $0) },
            showText: { showText($0) }
        )
    }

    /// What was just moved to Recently Deleted from here, with its Undo.
    private var undoBars: some View {
        VStack(spacing: 10) {
            // A move to an album, or a delete from the viewer, can be undone here too.
            if viewing == nil, let tab = photos?.session, let undo = tab.undoText {
                UndoBar(text: undo, onUndo: { tab.undo() }, onTimeout: { tab.dismissUndo() })
            }
            ForEach([notes?.session.actions, files?.session.actions, audio?.session.actions, found?.session.actions].compactMap { $0 }, id: \.self) { actions in
                if let undo = actions.undoText {
                    UndoBar(text: undo, onUndo: { actions.undo() }, onTimeout: { actions.dismissUndo() })
                }
            }
        }
        .padding(.bottom, 12)
        // One Undo bar at a time, as on Photos: a new one takes the place of a correction's.
        .onChange(of: undoTexts) { was, now in if now.contains(where: { !was.contains($0) }) { fix?.session.otherUndoShown() } }
    }

    private var undoTexts: [String] {
        [photos?.session.undoText, notes?.session.actions.undoText, files?.session.actions.undoText,
         audio?.session.actions.undoText, found?.session.actions.undoText].compactMap { $0 }
    }

    private var taps: SearchTaps {
        SearchTaps(
            // The tabs' view puts Search aside once the album is asked for.
            smart: { key in box.session.showAlbum(key: key) },
            colour: { text = $0 },
            photo: { key, keys in
                guard viewing == nil, let viewer = photos?.session.openViewerOver(key: key, keys: keys, album: results?.session.placeKey) else { return }
                sound.close()
                viewing = ViewerTarget(key: key, box: ViewerBox(viewer))
            },
            row: { row in
                switch row.kind {
                case "note": openNote(row.key)
                case "file": openFile(row.key)
                default: openRecording(row.key)
                }
            },
            play: { key in if let tab = audio?.session { sound.toggle(key, on: tab) } },
            note: { details = KeyTarget(key: $0) },
            showText: { showText($0) },
            hold: { kind, key, favourite in
                // Both are made with the page; neither outlives a lock.
                guard let search = results?.session, let actions = found?.session else { return nil }
                return SearchHoldMenu(search: search, found: actions, kind: kind, key: key, favourite: favourite, asks: asks, files: files?.session, showsText: audio?.session.showsText ?? false)
            },
            swipeDelete: { delete = [$0] },
            journal: {
                guard let calendar = notes?.session, let search = results?.session else { return }
                calendar.setSearch(text: text)
                // As the results: only entries with attachments, and the order of the notes found.
                calendar.setJournalShow(index: search.journalWithAttachments ? 1 : 0)
                calendar.setJournalSort(index: search.noteSortIndex == 1 ? 1 : 0)
                journal = true
            }
        )
    }

    /// The page came on screen: the results are read again.
    private func open() {
        let session = box.session
        startOver()
        if text.isEmpty {
            text = session.search.query
        } else {
            session.search.type(text: text)
        }
        // Another tab may have added or deleted something, or an album opened from here may have dropped what was found.
        session.search.resume()
        session.photos.refresh()
        session.files.refresh()
        session.audio.refresh()
        session.notes.refresh()
    }

    /// An album's search button brought the page up: nothing of an earlier search stays, and the field is ready to type in.
    private func startOver() {
        let now: Int32 = box.session.starts
        guard now != started else { return }
        started = now
        text = ""
        Task {
            // Once the tab has come up.
            try? await Task.sleep(for: .milliseconds(350))
            typing = true
        }
    }

    private func openNote(_ key: String) {
        guard editor == nil, let made = notes?.session.openNote(key: key) else { return }
        sound.close()
        let opened = SessionBox(made, read: { made.watched() }, close: { made.close() })
        editor = opened
        shown = opened
    }

    /// As the Notes tab's: the page slides out with its note, and the note closes once it has gone. [now]: the whole tab
    /// went (a lock, another tab): close at once, so no note text stays.
    private func closeEditor(now: Bool = false) {
        let closing = editor ?? shown
        editor = nil
        guard let closing else { return }
        func finish() {
            if shown === closing { shown = nil }
            closing.close()
            results?.session.refresh()
        }
        if now { return finish() }
        Task {
            try? await Task.sleep(for: .milliseconds(450))
            finish()
        }
    }

    private func openFile(_ key: String) {
        sound.close()
        files?.session.open(key: key)
    }

    /// The recording's page has a player of its own.
    private func openRecording(_ key: String) {
        sound.close()
        if audio != nil { recording = KeyTarget(key: key) }
    }

    /// Nothing plays without its row: it was deleted, or other words or a filter took it away.
    private func stopUndrawn() {
        guard let key = sound.player?.key, let search = results?.session, !search.draws(key: key, columns: columns) else { return }
        sound.close()
    }

    private func showText(_ key: String) {
        guard shownText == nil, let made = audio?.session.openTranscript(key: key) else { return }
        sound.pause()
        shownText = SessionBox(made, read: { made.watched() }, close: { made.close() })
    }
}

/// A file this iPhone cannot show is asked about here, as in the Files tab. Beside the page, not around it: the page is
/// the same view before and after the first file.
private struct SearchFileQuestions: ViewModifier {
    let files: SessionBox<IosFilesTab>?

    func body(content: Content) -> some View {
        let _ = files?.watch.tick
        content.overlay {
            if let files {
                Color.clear
                    .allowsHitTesting(false)
                    .modifier(ElsewhereFlow(tab: files.session, watch: files.watch, active: files.session.readerKey == nil))
            }
        }
    }
}

/// Share's and Delete's questions for the photos chosen on a person's page, beside the page as well.
private struct SearchPhotoQuestions: ViewModifier {
    let found: SessionBox<IosFound>?
    let active: Bool
    @Binding var share: [String]?
    @Binding var delete: [String]?
    @Binding var pickDate: String?
    let onDeleted: () -> Void
    let first: ([String]) -> String?

    func body(content: Content) -> some View {
        content.overlay {
            if let found {
                Color.clear
                    .allowsHitTesting(false)
                    .modifier(ItemFlows(
                        actions: found.session.actions, watch: found.watch, active: active,
                        share: $share, delete: $delete, pickDate: $pickDate, onDeleted: onDeleted, first: first
                    ))
            }
        }
    }
}

/// The Photos tab's "New Album" alert, once its session is there. One shape with and without it.
private struct SearchAlbumNames: ViewModifier {
    let photos: SessionBox<IosPhotosTab>?
    @Binding var naming: NameTarget?
    let made: () -> Void

    func body(content: Content) -> some View {
        content.overlay {
            if let photos {
                Color.clear.allowsHitTesting(false).modifier(NameAlert(tab: photos.session, target: $naming, onMade: made))
            }
        }
    }
}

/// Why something asked of the Photos tab's parts did not work, as its grid says it. A moment later: the sheet, the alert
/// or the viewer it was asked in is still leaving, and nothing can be shown over that.
private struct SearchPhotoProblem: ViewModifier {
    let photos: SessionBox<IosPhotosTab>?
    let active: Bool
    @State private var said: String?

    func body(content: Content) -> some View {
        let _ = photos?.watch.tick
        let waiting: String? = active ? photos?.session.problem : nil
        content
            .task(id: waiting) {
                guard let waiting else { return }
                try? await Task.sleep(for: .milliseconds(500))
                if !Task.isCancelled { said = waiting }
            }
            .alert(said ?? "", isPresented: Binding(get: { said != nil }, set: { if !$0 { end() } })) {
                Button(W.OK) { end() }
            }
    }

    private func end() {
        said = nil
        photos?.session.dismissProblem()
    }
}

/// The page's sheets: the Journal's calendar, an item's details, a new name and the folder to move into. Apart from the
/// page, whose one expression the compiler would give up on.
private struct SearchSheets: ViewModifier {
    let notes: SessionBox<IosNotesTab>?
    let found: SessionBox<IosFound>?
    let files: SessionBox<IosFilesTab>?
    @Binding var journal: Bool
    /// The entry tapped in the Journal, opened once its sheet has left.
    @Binding var entry: String?
    @Binding var details: KeyTarget?
    @Binding var prompt: NamePrompt?
    @Binding var move: MoveTarget?
    @Binding var shownText: SessionBox<IosShownText>?
    let openEntry: (String) -> Void
    let moved: () -> Void

    func body(content: Content) -> some View {
        content
            .modifier(NamePromptAlert(prompt: $prompt))
            .modifier(SearchFileTools(files: files))
            .sheet(isPresented: $journal, onDismiss: {
                guard let key = entry else { return }
                entry = nil
                openEntry(key)
            }) {
                if let notes {
                    SearchJournal(box: notes) { key in
                        entry = key
                        journal = false
                    }
                }
            }
            .sheet(item: $details) { target in
                if let found { detailsSheet(found.session, target.key) }
            }
            .sheet(item: $shownText) { ShownTextScreen(box: $0) }
            // The Files tab's own picker, New Folder first.
            .sheet(item: $move) { target in
                if let files { FolderPicker(tab: files.session, watch: files.watch, keys: target.keys, onMoved: moved) }
            }
    }

    private func detailsSheet(_ finder: IosFound, _ key: String) -> some View {
        DetailsSheet(
            title: finder.name(key: key), facts: finder.facts(key: key), timer: finder.actions.timerText(key: key),
            open: { finder.openDetails(key: key) }
        )
    }
}
