import Shared
import SwiftUI

/*
 * P33.12: the Audio tab, on `IosAudioTab`: recordings by month, played in place; Record (Ember) and Add Sound Files
 * bottom right, the undo bar above them. Empty: the cat, and Record.
 */
struct AudioScreen: View {
    let gallery: IosGallery
    let box: SessionBox<IosAudioTab>
    @State private var searchText = ""
    @State private var searching = false
    @State private var player: SoundPlayer?
    @State private var recorder: SessionBox<IosRecorder>?
    @State private var share: [String]?
    @State private var delete: [String]?
    @State private var pickDate: String?
    @State private var details: KeyTarget?
    @State private var prompt: NamePrompt?
    /// Recently Deleted, from the menu (build 15).
    @State private var showDeleted = false
    /// Select, from the menu (build 16): taps pick recordings for Share, Favourite or Delete.
    @State private var selecting = false
    /// Show Text (2026-12-25): what was said in a recording, to read and copy, while its sheet is up.
    @State private var shownText: SessionBox<IosShownText>?
    @Environment(\.dynamicTypeSize) private var textSize
    @Environment(\.horizontalSizeClass) private var widthClass
    @State private var room: CGFloat = 0

    /// Room for two phone widths (iPhone Duo open): the open recording stands beside the list (Owner's screen 7).
    private var wide: Bool { widthClass == .regular && room >= 700 }

    private var tab: IosAudioTab { box.session }

    var body: some View {
        let _ = box.watch.tick
        HStack(spacing: 0) {
        NavigationStack {
            List {
                AddingCard(adding: tab.adding, watch: box.watch).listRowSeparator(.hidden)
                if tab.count == 0 {
                    // No button: Record floats below.
                    EmptyMessage(title: T.NO_RECORDINGS, line: T.NO_RECORDINGS_LINE, mood: CatMood.hello).listRowSeparator(.hidden)
                } else if tab.months.isEmpty {
                    nothing.listRowSeparator(.hidden)
                }
                ForEach(tab.months, id: \.title) { month in
                    Section(month.title) {
                        ForEach(month.rows, id: \.key) { row in recording(row) }
                    }
                }
                Color.clear.frame(height: 90).listRowSeparator(.hidden).accessibilityHidden(true)
            }
            .listStyle(.plain)
            .scrollDismissesKeyboard(.immediately)
            .navigationTitle(selecting ? W.selected(count: Int32(tab.selectedCount)) : T.AUDIO)
            .navigationBarTitleDisplayMode(selecting ? .inline : .large)
            .toolbar(selecting ? .hidden : .automatic, for: .tabBar)
            .searchable(text: $searchText, isPresented: $searching, placement: .navigationBarDrawer(displayMode: .automatic), prompt: gallery.searchPrompt(plain: W.SEARCH))
            .searchSuggestions { SmartShortcut(gallery: gallery, typed: searchText) }
            .autocorrectionDisabled()
            .textInputAutocapitalization(.never)
            .writingToolsBehavior(.disabled)
            .onChange(of: searchText) { _, text in tab.setSearch(text: text) }
            .navigationDestination(isPresented: $showDeleted) {
                DeletedScreen(gallery: gallery, open: { tab.openDeleted() }, onGone: { tab.refresh() })
            }
            .toolbar { barItems }
            .overlay(alignment: .bottomTrailing) {
                if !selecting {
                    VStack(alignment: .trailing, spacing: 10) {
                        if let undo = tab.actions.undoText {
                            UndoBar(text: undo, onUndo: { tab.actions.undo() }, onTimeout: { tab.actions.dismissUndo() })
                        }
                        FloatingPair(
                            side: T.ADD_SOUNDS, sideSymbol: "plus", main: T.RECORD, mainSymbol: "mic.fill",
                            onSide: { tab.addSounds() }, onMain: { record() }
                        )
                    }
                }
            }
            .modifier(FloatsOverScroll())
        }
        // Even columns; the same list whether the recording stands beside it or not, so its place is kept at a fold.
        .frame(maxWidth: .infinity)
        if wide {
            Divider()
            beside.frame(maxWidth: .infinity)
        }
        }
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { room = $0 }
        .modifier(ItemFlows(
            actions: tab.actions, watch: box.watch, active: recorder == nil, share: $share, delete: $delete, pickDate: $pickDate,
            onDeleted: { endSelecting() }
        ))
        .modifier(OriginalsQuestion(adding: tab.adding, watch: box.watch))
        .modifier(NamePromptAlert(prompt: $prompt))
        .alert(tab.problem ?? "", isPresented: Binding(get: { tab.problem != nil }, set: { if !$0 { tab.dismissProblem() } })) {
            Button(W.OK) { tab.dismissProblem() }
        }
        .sheet(item: $details) { target in
            if let row = tab.recording(key: target.key) {
                DetailsSheet(
                    title: row.name, facts: tab.facts(key: target.key), timer: tab.actions.timerText(key: target.key),
                    open: { tab.openDetails(key: target.key) }
                )
            }
        }
        .fullScreenCover(item: $recorder, onDismiss: { tab.refresh() }) { RecorderScreen(box: $0) }
        .sheet(item: $shownText) { ShownTextScreen(box: $0) }
        .onAppear { if tab.takeRecordRequest() { record() } }
        .onChange(of: box.watch.tick) { _, _ in
            if tab.takeRecordRequest() { record() }
            // The open one was deleted.
            if let open = player, tab.recording(key: open.key) == nil { closePlayer() }
        }
        .onDisappear { closePlayer() }
    }

    @ViewBuilder
    private var beside: some View {
        if let player, !selecting, tab.recording(key: player.key) != nil {
            RecordingDetail(
                gallery: gallery, tab: tab, player: player,
                onNote: { details = KeyTarget(key: player.key) }, onShowText: { showText(player.key) }
            )
        } else {
            ContentUnavailableView("Choose a Recording", systemImage: "waveform")
        }
    }

    @ViewBuilder
    private var nothing: some View {
        if tab.favouritesOnly && searchText.isEmpty {
            EmptyMessage(
                title: W.NO_FAVOURITES, line: W.NO_FAVOURITES_LINE, mood: CatMood.nothingFound,
                button: W.SHOW_EVERYTHING, action: { tab.setFavouritesOnly(on: false) }
            )
        } else {
            EmptyMessage(title: W.NOTHING_MATCHES, mood: CatMood.nothingFound, button: W.CLEAR_SEARCH, action: { searchText = "" })
        }
    }

    private func recording(_ row: IosRecordingRow) -> some View {
        let open = !selecting && player?.key == row.key
        let picked = selecting && tab.isSelected(key: row.key)
        return VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 12) {
                Button {
                    if selecting { tab.toggle(key: row.key) } else { toggle(row) }
                } label: {
                    HStack(spacing: 10) {
                        if selecting {
                            Image(systemName: picked ? "checkmark.circle.fill" : "circle")
                                .font(.title2)
                                .foregroundStyle(picked ? Palette.ember : Palette.muted)
                        }
                        face(row, open: open)
                    }
                }
                .buttonStyle(.plain)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(spoken(row))
                .accessibilityHint(selecting ? "" : (open ? T.CLOSE : T.PLAY))
                .accessibilityAddTraits(picked ? .isSelected : [])
                Menu { menu(row) } label: { Image(systemName: "ellipsis").frame(width: 44, height: 44).contentShape(Rectangle()) }
                    .buttonStyle(.borderless)
                    .tint(.secondary)
                    .accessibilityLabel(W.MORE)
            }
            // On the row's name only: a hold on a spoken line under the player copies that line.
            .contextMenu { menu(row) }
            if open, !wide, let player {
                PlayerView(player: player, tab: tab)
                Button(row.note.isEmpty ? W.ADD_A_NOTE : row.note) { details = KeyTarget(key: row.key) }
                    .buttonStyle(.borderless)
                    .font(.subheadline)
                    .multilineTextAlignment(.leading)
                    .lineLimit(4)
                if tab.showsText {
                    // What was said, under the player (Owner's screen 20).
                    SpokenWords(gallery: gallery, tab: tab, player: player)
                    Button { showText(row.key) } label: {
                        Label(S.SHOW_TEXT, systemImage: "text.quote").frame(minHeight: 44).contentShape(.rect)
                    }
                        .buttonStyle(.borderless)
                        .font(.subheadline)
                }
            }
        }
        .padding(.vertical, 4)
        .listRowBackground(open && wide ? Palette.ember.opacity(0.14) : Color.clear)
        .swipeActions(edge: .trailing) {
            // Not the destructive role: the row must stay until the question is answered.
            Button(W.DELETE, systemImage: "trash") { delete = [row.key] }.tint(.red)
        }
    }

    // Its own function, and the words built step by step: in one expression the compiler gave up (build 14).
    private func face(_ row: IosRecordingRow, open: Bool) -> some View {
        let symbol: String = open ? "chevron.down.circle.fill" : "play.circle.fill"
        let colour: Color = open ? Palette.muted : Palette.ember
        let line: String = row.lengthText.isEmpty ? row.dateText : "\(row.dateText) · \(row.lengthText)"
        return HStack(spacing: 12) {
            Image(systemName: symbol)
                .font(.title2)
                .foregroundStyle(colour)
            VStack(alignment: .leading, spacing: 2) {
                // Whole at the accessibility text sizes: cut to a line, the date would not be read at all.
                Text(row.name).font(.body.weight(.medium)).lineLimit(textSize.isAccessibilitySize ? nil : 2)
                HStack(spacing: 6) {
                    Text(line).lineLimit(textSize.isAccessibilitySize ? nil : 1)
                    if row.favourite { Image(systemName: "heart.fill").foregroundStyle(Palette.ember) }
                    if row.hasTimer { Image(systemName: "timer") }
                }
                .font(.footnote).foregroundStyle(Palette.muted)
            }
            Spacer(minLength: 0)
        }
        .contentShape(Rectangle())
    }

    private func spoken(_ row: IosRecordingRow) -> String {
        var words = "\(row.name), \(row.dateText), \(row.lengthText)"
        if row.favourite { words += ", favourite" }
        if row.hasTimer { words += ", auto-delete set" }
        return words
    }

    @ViewBuilder
    private func menu(_ row: IosRecordingRow) -> some View {
        Button(W.SHARE, systemImage: "square.and.arrow.up") {
            player?.pause()
            share = [row.key]
        }
        Button(row.favourite ? W.UNFAVOURITE : W.FAVOURITE, systemImage: row.favourite ? "heart.slash" : "heart") {
            tab.setFavourite(key: row.key, on: !row.favourite)
        }
        Button(T.RENAME, systemImage: "pencil") {
            prompt = NamePrompt(title: T.RENAME, placeholder: row.name, start: tab.givenName(key: row.key), button: W.SAVE, line: T.NAME_LINE) { name in
                tab.rename(key: row.key, name: name)
                return nil
            }
        }
        Button(T.DETAILS, systemImage: "info.circle") { details = KeyTarget(key: row.key) }
        if tab.showsText {
            Button(S.SHOW_TEXT, systemImage: "text.quote") { showText(row.key) }
        }
        Button(W.SAVE_TO_DEVICE, systemImage: "square.and.arrow.down") { tab.actions.saveToDevice(key: row.key) }
        AutoDeleteMenu(actions: tab.actions, key: row.key) { pickDate = row.key }
        Button(W.DELETE, systemImage: "trash", role: .destructive) { delete = [row.key] }
    }

    private func showText(_ key: String) {
        guard shownText == nil, let made = tab.openTranscript(key: key) else { return }
        player?.pause()
        shownText = SessionBox(made, read: { made.watched() }, close: { made.close() })
    }

    private func endSelecting() {
        selecting = false
        tab.clearSelection()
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
                Button(W.DONE) { endSelecting() }
                    .buttonStyle(.glassProminent)
                    .tint(Palette.emberFill)
            }
            ToolbarItemGroup(placement: .bottomBar) {
                Button { share = tab.selectedKeys } label: { Label(W.SHARE, systemImage: "square.and.arrow.up") }
                    .disabled(tab.selectedCount == 0)
                Spacer()
                Button {
                    tab.setFavourite(keys: tab.selectedKeys, on: !tab.selectionAllFavourite)
                    endSelecting()
                } label: {
                    Label(tab.selectionAllFavourite ? W.UNFAVOURITE : W.FAVOURITE, systemImage: tab.selectionAllFavourite ? "heart.slash" : "heart")
                }
                .disabled(tab.selectedCount == 0)
                Spacer()
                Button { delete = tab.selectedKeys } label: { Label(W.DELETE, systemImage: "trash") }
                    .disabled(tab.selectedCount == 0)
            }
        } else {
            ToolbarItem(placement: .topBarLeading) { MenuButton(gallery: gallery) }
            ToolbarItemGroup(placement: .topBarTrailing) {
                Button { searching = true } label: { Label(W.SEARCH, systemImage: "magnifyingglass") }
                Menu {
                    // Build 15 (Owner: the menu had only Favourites): the order, what to show, and Recently Deleted.
                    Button(W.SELECT, systemImage: "checkmark.circle") {
                        closePlayer()
                        selecting = true
                    }
                    .disabled(tab.months.isEmpty)
                    Picker(selection: Binding(get: { Int(tab.sortIndex) }, set: { tab.setSort(index: Int32($0)) })) {
                        Text("Newest First").tag(0)
                        Text("Oldest First").tag(1)
                        Text("Longest First").tag(2)
                        Text("Name, A to Z").tag(3)
                    } label: {
                        Label(W.SORT, systemImage: "arrow.up.arrow.down")
                    }
                    .pickerStyle(.menu)
                    Toggle(isOn: Binding(get: { tab.favouritesOnly }, set: { tab.setFavouritesOnly(on: $0) })) {
                        Label(W.SHOW_FAVOURITES, systemImage: "heart")
                    }
                    Toggle(isOn: Binding(get: { tab.withNoteOnly }, set: { tab.setWithNoteOnly(on: $0) })) {
                        Label("With a Note", systemImage: "text.bubble")
                    }
                    Divider()
                    Button("\(W.RECENTLY_DELETED) (\(tab.deletedCount))", systemImage: "trash") { showDeleted = true }
                } label: {
                    Label(W.MORE, systemImage: "ellipsis")
                }
            }
            ToolbarItem(placement: .topBarTrailing) { LockButton(gallery: gallery) }
        }
    }

    private func toggle(_ row: IosRecordingRow) {
        let same = player?.key == row.key
        closePlayer()
        if !same, let sound = tab.sound(key: row.key) {
            player = SoundPlayer(key: row.key, sound: sound, durationMs: row.durationMs)
        }
    }

    private func closePlayer() {
        player?.close()
        player = nil
    }

    private func record() {
        guard recorder == nil else { return }
        closePlayer()
        if let made = tab.openRecorder() { recorder = SessionBox(made, read: { made.watched() }, close: { made.close() }) }
    }
}
