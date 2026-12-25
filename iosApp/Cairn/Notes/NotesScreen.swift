import Shared
import SwiftUI

/*
 * P33.12: the Notes tab, on `IosNotesTab`: notes and checklists as two columns of cards, and the journal: a month
 * calendar that folds, then its entries, newest day first. The editor is pushed over the list, so the vault's camera can
 * open over it for an attachment.
 */
struct NotesScreen: View {
    let gallery: IosGallery
    let box: SessionBox<IosNotesTab>
    @State private var searchText = ""
    @State private var searching = false
    @State private var editor: SessionBox<IosNoteEditor>?
    /// The note is still being read after half a second: its page opens anyway, with "Opening".
    @State private var openAnyway = false
    /// Recently Deleted, from the menu (build 15).
    @State private var showDeleted = false
    /// Select, from the menu (build 16): taps pick notes to delete together.
    @State private var selecting = false
    @State private var calendarOpen = false
    @State private var share: [String]?
    @State private var delete: [String]?
    @State private var pickDate: String?
    /// The note the editor page draws: kept while the page slides out after [editor] is gone (build 22).
    @State private var shown: SessionBox<IosNoteEditor>?
    @Environment(\.dynamicTypeSize) private var textSize
    @Environment(\.horizontalSizeClass) private var widthClass

    private var tab: IosNotesTab { box.session }

    var body: some View {
        let _ = box.watch.tick
        // Build 15 (Owner: opening a note stuttered halfway): the note is read first and the page slides in once it
        // has its words, so nothing is swapped in the middle of the slide. A slow read still opens after half a second.
        let _ = editor?.watch.tick
        let loaded = editor.map { !$0.session.loading } ?? false
        NavigationStack {
            ScrollViewReader { scroll in
                ScrollView {
                    Watched(box.watch) { page(scroll) }
                        .padding(.horizontal, 16)
                        .padding(.top, 6)
                }
            }
            .scrollDismissesKeyboard(.immediately)
            .navigationTitle(selecting ? W.selected(count: Int32(tab.selectedCount)) : (tab.journalOn ? T.JOURNAL : T.NOTES))
            .navigationBarTitleDisplayMode(selecting ? .inline : .large)
            .toolbar(selecting ? .hidden : .automatic, for: .tabBar)
            .searchable(text: $searchText, isPresented: $searching, placement: .navigationBarDrawer(displayMode: .automatic), prompt: W.SEARCH)
            .autocorrectionDisabled()
            .textInputAutocapitalization(.never)
            .writingToolsBehavior(.disabled)
            .onChange(of: searchText) { _, text in tab.setSearch(text: text) }
            .toolbar { barItems }
            .overlay(alignment: .bottomTrailing) { if !selecting { buttons } }
            .onChange(of: tab.journalOn) { _, _ in endSelecting() }
            .navigationDestination(isPresented: $showDeleted) {
                DeletedScreen(gallery: gallery, open: { tab.openDeleted() }, onGone: { tab.refresh() })
            }
            .navigationDestination(isPresented: Binding(get: { editor != nil && (loaded || openAnyway) }, set: { if !$0 { closeEditor() } })) {
                // Build 22 (Owner: Notes and Journal may stutter): the page keeps its note while it slides out.
                if let shown {
                    NoteEditorScreen(gallery: gallery, box: shown, hidesTabs: editor != nil) { closeEditor() }
                }
            }
        }
        .modifier(ItemFlows(
            actions: tab.actions, watch: box.watch, active: editor == nil, share: $share, delete: $delete, pickDate: $pickDate,
            onDeleted: { endSelecting() }
        ))
        .onAppear { if tab.takeNoteRequest() { start(0) } }
        .onChange(of: box.watch.tick) { _, _ in if tab.takeNoteRequest() { start(0) } }
        .onDisappear { closeEditor(now: true) }
    }

    private func page(_ scroll: ScrollViewProxy) -> some View {
        VStack(spacing: 14) {
            Picker("", selection: Binding(get: { tab.journalOn }, set: { tab.showJournal(on: $0) })) {
                Text(T.NOTES).tag(false)
                Text(T.JOURNAL).tag(true)
            }
            .pickerStyle(.segmented)
            .controlSize(.large)
            .labelsHidden()
            if tab.journalOn { journal(scroll) } else { notes }
            Color.clear.frame(height: 90).accessibilityHidden(true)
        }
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
                Spacer()
                Button { delete = tab.selectedKeys } label: { Label(W.DELETE, systemImage: "trash") }
                    .disabled(tab.selectedCount == 0)
            }
        } else {
            ToolbarItemGroup(placement: .topBarTrailing) {
                Button { searching = true } label: { Label(W.SEARCH, systemImage: "magnifyingglass") }
                Menu { moreMenu } label: { Label(W.MORE, systemImage: "ellipsis") }
            }
            ToolbarSpacer(.fixed, placement: .topBarTrailing)
            ToolbarItem(placement: .topBarTrailing) { LockButton(gallery: gallery) }
        }
    }

    /// Build 15 (Owner: the Notes tab had no menu): the order and what to show (notes only), and Recently Deleted.
    /// Build 16: Select, and the count beside Recently Deleted.
    /// Build 17 (Owner: the Journal's menu had only Recently Deleted): the Journal has Select, Sort and Show too. Its list
    /// stays in days, so it has no order by name, and no entry is a checklist.
    @ViewBuilder
    private var moreMenu: some View {
        if tab.journalOn {
            Button(W.SELECT, systemImage: "checkmark.circle") { selecting = true }
                .disabled(tab.days.isEmpty)
            Picker(selection: Binding(get: { Int(tab.journalSortIndex) }, set: { tab.setJournalSort(index: Int32($0)) })) {
                Text("Newest First").tag(0)
                Text("Oldest First").tag(1)
            } label: {
                Label(W.SORT, systemImage: "arrow.up.arrow.down")
            }
            .pickerStyle(.menu)
            Picker(selection: Binding(get: { Int(tab.journalShowIndex) }, set: { tab.setJournalShow(index: Int32($0)) })) {
                Text("All Entries").tag(0)
                Text("With Attachments").tag(1)
            } label: {
                Label(W.SHOW, systemImage: "line.3.horizontal.decrease")
            }
            .pickerStyle(.menu)
            Divider()
        } else {
            Button(W.SELECT, systemImage: "checkmark.circle") { selecting = true }
                .disabled(tab.cards.isEmpty)
            Picker(selection: Binding(get: { Int(tab.sortIndex) }, set: { tab.setSort(index: Int32($0)) })) {
                Text("Last Edited First").tag(0)
                Text("Oldest First").tag(1)
                Text("Name, A to Z").tag(2)
            } label: {
                Label(W.SORT, systemImage: "arrow.up.arrow.down")
            }
            .pickerStyle(.menu)
            Picker(selection: Binding(get: { Int(tab.showIndex) }, set: { tab.setShow(index: Int32($0)) })) {
                Text("All Notes").tag(0)
                Text("Checklists").tag(1)
                Text("With Attachments").tag(2)
            } label: {
                Label("Show", systemImage: "line.3.horizontal.decrease")
            }
            .pickerStyle(.menu)
            Divider()
        }
        Button("\(W.RECENTLY_DELETED) (\(tab.deletedCount))", systemImage: "trash") { showDeleted = true }
    }

    private var buttons: some View {
        VStack(alignment: .trailing, spacing: 10) {
            if let undo = tab.actions.undoText {
                UndoBar(text: undo, onUndo: { tab.actions.undo() }, onTimeout: { tab.actions.dismissUndo() }, paused: editor != nil)
            }
            if tab.journalOn {
                Button { start(2) } label: { MainGlassLabel(title: tab.journalButton, symbol: "square.and.pencil") }
                    .buttonStyle(.glassProminent).tint(Palette.emberFill)
                    .padding(.trailing, 16).padding(.bottom, 12)
            } else {
                FloatingPair(
                    side: T.NEW_CHECKLIST, sideSymbol: "checklist", main: T.NEW_NOTE, mainSymbol: "square.and.pencil",
                    onSide: { start(1) }, onMain: { start(0) }
                )
            }
        }
    }

    // MARK: Notes

    @ViewBuilder
    private var notes: some View {
        if tab.cards.isEmpty {
            if tab.total > 0 {
                EmptyMessage(title: W.NOTHING_MATCHES, mood: CatMood.nothingFound, button: W.CLEAR_SEARCH, action: {
                    searchText = ""
                    tab.setShow(index: 0)
                })
            } else {
                // No button: New Note floats below.
                EmptyMessage(title: T.NO_NOTES, line: T.NO_NOTES_LINE, mood: CatMood.hello)
            }
        } else {
            // Build 15 (Owner: notes looked too small): one wide card a row on the phone, two on a wide screen.
            let across = textSize.isAccessibilitySize ? 1 : (widthClass == .regular ? 2 : 1)
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 12, alignment: .top), count: across), spacing: 12) {
                ForEach(tab.cards, id: \.key) { card in noteCard(card) }
            }
        }
    }

    private func noteCard(_ card: IosNoteCard) -> some View {
        let picked = selecting && tab.isSelected(key: card.key)
        return Button {
            if selecting { tab.toggle(key: card.key) } else { open(card.key) }
        } label: {
            NoteCardView(card: card)
                .overlay(alignment: .topTrailing) {
                    if selecting {
                        Image(systemName: picked ? "checkmark.circle.fill" : "circle")
                            .font(.title2)
                            .foregroundStyle(picked ? Palette.ember : Palette.muted)
                            .padding(10)
                    }
                }
                .overlay {
                    if picked { RoundedRectangle(cornerRadius: 16, style: .continuous).strokeBorder(Palette.ember, lineWidth: 2) }
                }
        }
            .buttonStyle(.plain)
            .accessibilityAddTraits(picked ? .isSelected : [])
            .contextMenu {
                AutoDeleteMenu(actions: tab.actions, key: card.key) { pickDate = card.key }
                Button(W.DELETE, systemImage: "trash", role: .destructive) { delete = [card.key] }
            }
    }

    // MARK: Journal

    @ViewBuilder
    private func journal(_ scroll: ScrollViewProxy) -> some View {
        VStack(spacing: 8) {
            Button {
                withAnimation(.snappy) { calendarOpen.toggle() }
            } label: {
                HStack {
                    Text(tab.monthTitle).font(.headline)
                    Spacer()
                    Image(systemName: "chevron.down").rotationEffect(.degrees(calendarOpen ? 180 : 0))
                }
                .frame(minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityHint(calendarOpen ? "Hide the calendar" : "Show the calendar")
            if calendarOpen { calendar(scroll) }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 6)
        .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        let days = tab.days
        if days.isEmpty {
            if tab.journalShowIndex != 0 {
                EmptyMessage(title: W.NOTHING_MATCHES, mood: CatMood.nothingFound, button: W.SHOW_EVERYTHING, action: {
                    searchText = ""
                    tab.setJournalShow(index: 0)
                })
            } else {
                EmptyMessage(title: tab.journalEmptyTitle, line: tab.journalEmptyLine, mood: CatMood.hello)
            }
        }
        ForEach(days, id: \.day) { day in
            VStack(alignment: .leading, spacing: 8) {
                Text(day.heading)
                    .font(.headline)
                    .foregroundStyle(day.selected ? Palette.ember : Color.primary)
                    .accessibilityAddTraits(.isHeader)
                ForEach(day.entries, id: \.key) { card in noteCard(card) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .id(day.day)
        }
    }

    private func calendar(_ scroll: ScrollViewProxy) -> some View {
        VStack(spacing: 6) {
            HStack {
                Button("Previous Month", systemImage: "chevron.left") { tab.showMonth(by: -1) }.frame(width: 44, height: 44)
                Spacer()
                Button("Next Month", systemImage: "chevron.right") { tab.showMonth(by: 1) }.frame(width: 44, height: 44)
            }
            .labelStyle(.iconOnly)
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 0), count: 7), spacing: 2) {
                ForEach(tab.weekdays, id: \.self) { name in
                    Text(name).font(.caption2).foregroundStyle(Palette.muted).accessibilityHidden(true)
                }
                ForEach(tab.cells, id: \.id) { cell in
                    if cell.number == 0 {
                        Color.clear.frame(height: 44).accessibilityHidden(true)
                    } else {
                        Button {
                            tab.selectDay(day: cell.day)
                            if cell.hasEntries { withAnimation { scroll.scrollTo(cell.day, anchor: .top) } }
                        } label: {
                            DayCellView(cell: cell)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(cell.label)
                        .accessibilityAddTraits(cell.selected ? .isSelected : [])
                    }
                }
            }
            .dynamicTypeSize(...DynamicTypeSize.xxLarge)
        }
        .padding(.bottom, 8)
    }

    // MARK: The editor

    private func open(_ key: String) {
        guard editor == nil, let made = tab.openNote(key: key) else { return }
        show(made)
    }

    private func start(_ kind: Int32) {
        guard editor == nil, let made = tab.startNote(kind: kind) else { return }
        show(made)
    }

    private func show(_ made: IosNoteEditor) {
        searching = false
        openAnyway = false
        let opened = SessionBox(made, read: { made.watched() }, close: { made.close() })
        editor = opened
        shown = opened
        Task {
            try? await Task.sleep(for: .milliseconds(500))
            if editor === opened { openAnyway = true }
        }
    }

    /// Build 22 (Owner: Notes and Journal may stutter): the page went blank as it slid out, and the list was read again
    /// during the slide. Now the page slides out with its note, and the note closes and the list is read once it has gone.
    /// [now]: the whole tab went (a lock, another tab): close at once.
    private func closeEditor(now: Bool = false) {
        let closing = editor ?? shown
        editor = nil
        openAnyway = false
        guard let closing else { return }
        func finish() {
            if shown === closing { shown = nil }
            closing.close()
            tab.refresh()
        }
        if now { return finish() }
        Task {
            try? await Task.sleep(for: .milliseconds(450))
            finish()
        }
    }
}

/// The words of the one floating Ember button, when it stands alone.
private struct MainGlassLabel: View {
    let title: String
    let symbol: String

    var body: some View {
        Label(title, systemImage: symbol)
            .font(.headline)
            .foregroundStyle(Palette.onEmber)
            .padding(.horizontal, 6)
            .frame(minHeight: 40)
            .dynamicTypeSize(...DynamicTypeSize.xxLarge)
    }
}

private struct DayCellView: View {
    let cell: IosDayCell

    var body: some View {
        VStack(spacing: 2) {
            Text("\(cell.number)")
                .font(.callout.weight(cell.selected || cell.today ? .semibold : .regular)).monospacedDigit()
                .foregroundStyle(cell.selected ? Palette.onEmber : Color.primary)
                .frame(width: 34, height: 34)
                .background(cell.selected ? Palette.emberFill : Color.clear, in: Circle())
                .overlay { if cell.today && !cell.selected { Circle().strokeBorder(Palette.ember, lineWidth: 1.5) } }
            Circle().fill(cell.hasEntries ? Palette.ember : Color.clear).frame(width: 5, height: 5)
        }
        .frame(maxWidth: .infinity, minHeight: 44)
        .contentShape(Rectangle())
    }
}

private struct NoteCardView: View {
    let card: IosNoteCard

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if card.hasTimer {
                Label(W.AUTO_DELETE, systemImage: "timer").font(.caption2.weight(.medium)).foregroundStyle(Palette.muted)
            }
            if !card.title.isEmpty { Text(card.title).font(.title3.weight(.semibold)).lineLimit(2) }
            ForEach(Array(card.lines.enumerated()), id: \.offset) { _, line in
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    if line.tick > 0 {
                        Image(systemName: line.tick == 2 ? "checkmark.circle.fill" : "circle")
                            .font(.subheadline)
                            .foregroundStyle(line.tick == 2 ? Palette.ember : Palette.muted)
                            .accessibilityLabel(line.tick == 2 ? "Ticked" : "Not ticked")
                    }
                    Text(line.text)
                        .font(.body)
                        .strikethrough(line.tick == 2)
                        .foregroundStyle(line.tick == 2 ? Palette.muted : Color.primary)
                        .lineLimit(line.tick > 0 ? 1 : 4)
                }
            }
            if card.title.isEmpty && card.lines.isEmpty {
                Text(T.EMPTY_NOTE).font(.body).foregroundStyle(Palette.muted)
            }
            if !card.attachmentsText.isEmpty {
                Label(card.attachmentsText, systemImage: "paperclip").font(.subheadline).foregroundStyle(Palette.muted)
            }
        }
        .padding(16)
        .frame(minHeight: 84, alignment: .topLeading)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .contentShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
    }
}
