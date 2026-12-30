import Shared
import SwiftUI

/*
 * P33.12: the note editor, on `IosNoteEditor`: a title and words, or a checklist whose done items go under "Done", and
 * what the note keeps with it. It saves when it closes and when the app leaves (then the vault locks). Any keyboard may
 * type here, with no autocorrection, no suggestions and no Writing Tools (iPhone rule 2).
 */
struct NoteEditorScreen: View {
    let gallery: IosGallery
    let box: SessionBox<IosNoteEditor>
    let onClosed: () -> Void
    @Environment(\.noteBeside) private var beside
    /// Items just ticked or cleared stay where they are for a moment, so the tick is seen: their state before it.
    @State private var held: [String: Bool] = [:]
    @State private var askTicks = false
    @State private var moving = false
    @State private var fromVault = false
    @State private var recorder: SessionBox<IosRecorder>?
    @State private var viewing: ViewerTarget?
    /// A recording kept with the note, playing in a small sheet (build 15: it could not be played).
    @State private var sound: NoteSound?
    /// A PDF, scan or text file kept with the note, opened in the Files reader (build 15: it could not be opened).
    @State private var reader: SessionBox<IosFilesTab>?
    @FocusState private var focus: String?
    /// The page's scroll, moved only to show why the note could not be saved.
    @State private var scrolled = ScrollPosition(idType: Never.self)

    private var note: IosNoteEditor { box.session }

    var body: some View {
        let _ = box.watch.tick
        let _ = reader?.watch.tick
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                if let problem = note.problem {
                    Text(problem).font(.subheadline).foregroundStyle(Palette.rose)
                }
                if note.loading {
                    HStack(spacing: 10) {
                        ProgressView()
                        Text(T.OPENING)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.top, 40)
                } else if !note.damaged {
                    words
                    AddingCard(adding: note.photos, watch: box.watch)
                    AddingCard(adding: note.files, watch: box.watch)
                    attachments
                }
            }
            .padding(20)
        }
        .scrollPosition($scrolled)
        // A save that failed keeps the page (also beside the list, where the tapped row then does nothing): said, and shown.
        .onChange(of: note.problem) { _, problem in
            guard let problem else { return }
            withAnimation { scrolled.scrollTo(edge: .top) }
            AccessibilityNotification.Announcement(problem).post()
        }
        .scrollDismissesKeyboard(.interactively)
        .autocorrectionDisabled()
        .writingToolsBehavior(.disabled)
        .privacySensitive()
        .navigationTitle(note.isJournal ? note.dayText : "")
        .navigationSubtitle(note.status)
        .navigationBarTitleDisplayMode(.inline)
        // Back saves first, so the system's own Back (and its swipe) is not used.
        .navigationBarBackButtonHidden()
        // Build 25 (Owner, build 24 recording: the tab bar came back about 0.4 s after the slide home ended, and New Note
        // jumped up over it). A pushed page that hides the tab bar gets it back only once the slide has finished, whatever
        // the page does as it leaves. So the note page keeps the tab bar, as Apple's guidance asks (the bar stays while
        // people move within a section; the keyboard covers it while typing). PDF, Recorder and photos never had the fault
        // because they open over the tabs and hide nothing.
        .toolbar { barItems }
        .modifier(OriginalsQuestion(adding: note.files, watch: box.watch))
        .onChange(of: note.photos.running) { was, now in if was && !now { note.photos.ended() } }
        .onChange(of: gallery.cameraShown) { was, now in
            // The camera, or its scanner, has closed: what it saved belongs to this note. Build 24: the note's own watch
            // now ticks when the camera opens and closes, so this page sees the change (it never did before).
            if was && !now { note.attachNew() }
        }
        .onChange(of: note.focusKey) { _, key in
            guard let key else { return }
            focus = key
            note.focusTaken()
        }
        .onAppear {
            // Build 22 (Owner: Notes may stutter): the keyboard rose during the page's slide, and both stuttered. It comes
            // up as the slide ends.
            guard note.isNew, note.title.isEmpty, note.body.isEmpty, !note.isChecklist else { return }
            Task {
                try? await Task.sleep(for: .milliseconds(350))
                if focus == nil { focus = "body" }
            }
        }
        .onDisappear {
            closeSound()
            closeReader()
        }
        .sheet(item: Binding(get: { sound }, set: { if $0 == nil { closeSound() } })) { open in
            VStack(alignment: .leading, spacing: 14) {
                Text(open.name).font(.headline).lineLimit(2).privacySensitive()
                PlayerView(player: open.player, tab: open.box.session)
            }
            .padding(24)
            .presentationDetents([.height(260)])
        }
        .fullScreenCover(isPresented: Binding(get: { reader?.session.readerKey != nil }, set: { if !$0 { closeReader() } })) {
            if let reader {
                ReaderScreen(gallery: gallery, tab: reader.session, watch: reader.watch)
            }
        }
        .onChange(of: reader?.session.readerKey) { was, now in
            // The reader's own Close: its files session goes with it.
            if was != nil && now == nil { closeReader() }
        }
        .background {
            if let reader {
                Color.clear.modifier(ElsewhereFlow(tab: reader.session, watch: reader.watch, active: true))
            }
        }
        .confirmationDialog(note.ticksTitle, isPresented: $askTicks, titleVisibility: .visible) {
            Button(T.TURN_INTO_NOTE) { note.turnInto(checklist: false) }
            Button(W.CANCEL, role: .cancel) {}
        } message: {
            Text(note.ticksLine)
        }
        .sheet(isPresented: $moving) { MoveDaySheet(note: note) }
        .sheet(isPresented: $fromVault) { FromVaultSheet(note: note, watch: box.watch) }
        .fullScreenCover(item: $recorder, onDismiss: { note.attachNew() }) { RecorderScreen(box: $0) }
        .fullScreenCover(item: $viewing) { target in
            ViewerScreen(box: target.box, gallery: gallery, startKey: target.key, over: .note)
        }
    }

    // MARK: Words

    @ViewBuilder
    private var words: some View {
        TextField(
            note.isJournal ? T.TITLE_OPTIONAL : T.TITLE,
            text: Binding(get: { note.title }, set: { note.changeTitle(text: $0) }), axis: .vertical
        )
        .font(.title2.weight(.semibold))
        .focused($focus, equals: "title")
        if note.isChecklist {
            checklist
        } else {
            TextField(T.NOTE, text: Binding(get: { note.body }, set: { note.changeBody(text: $0) }), axis: .vertical)
                .lineLimit(8...)
                .focused($focus, equals: "body")
        }
    }

    private func shownDone(_ row: IosChecklistRow) -> Bool { held[row.key] ?? row.done }

    @ViewBuilder
    private var checklist: some View {
        let rows = note.rows
        let done = rows.filter { shownDone($0) }
        VStack(alignment: .leading, spacing: 2) {
            ForEach(rows.filter { !shownDone($0) }, id: \.key) { row in item(row) }
            Button(T.ADD_ITEM, systemImage: "plus") { note.addRow() }
                .frame(minHeight: 44)
                .foregroundStyle(Palette.muted)
                .buttonStyle(.plain)
            if !done.isEmpty {
                Text(note.doneTitle(count: Int32(done.count)))
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Palette.muted)
                    .padding(.top, 12)
                    .accessibilityAddTraits(.isHeader)
                ForEach(done, id: \.key) { row in item(row) }
            }
        }
    }

    private func item(_ row: IosChecklistRow) -> some View {
        // Build 15 (Owner: the words sat under the circle): top-aligned, the first line centred on the 44-point circle.
        HStack(alignment: .top, spacing: 8) {
            Button { tick(row) } label: {
                Image(systemName: row.done ? "checkmark.circle.fill" : "circle")
                    .font(.title3)
                    .foregroundStyle(row.done ? Palette.ember : Palette.muted)
                    .frame(width: 36, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(row.text.isEmpty ? T.ITEM : row.text)
            .accessibilityAddTraits(row.done ? .isSelected : [])
            TextField(T.ITEM, text: Binding(get: { row.text }, set: { note.changeRow(key: row.key, text: $0) }), axis: .vertical)
                .strikethrough(row.done)
                .foregroundStyle(row.done ? Palette.muted : Color.primary)
                .focused($focus, equals: row.key)
                .padding(.vertical, 11)
            Button(T.REMOVE_ITEM, systemImage: "xmark") { note.removeRow(key: row.key) }
                .labelStyle(.iconOnly)
                .font(.footnote)
                .foregroundStyle(Palette.muted)
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
                .buttonStyle(.plain)
        }
    }

    private func tick(_ row: IosChecklistRow) {
        let key = row.key
        if held[key] == nil { held[key] = row.done }
        note.tick(key: key, done: !row.done)
        Task {
            try? await Task.sleep(for: .milliseconds(480))
            withAnimation(.snappy) { held[key] = nil }
        }
    }

    // MARK: Attachments

    @ViewBuilder
    private var attachments: some View {
        let kept = note.attachments
        if !kept.isEmpty {
            VStack(spacing: 8) {
                ForEach(kept, id: \.key) { item in
                    HStack(spacing: 12) {
                        Button { open(item) } label: {
                            HStack(spacing: 12) {
                                AttachmentIcon(note: note, item: item)
                                AttachmentWords(item: item)
                                Spacer(minLength: 0)
                            }
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        Button("Take \(item.name) off this note", systemImage: "xmark") { note.detach(key: item.key) }
                            .labelStyle(.iconOnly)
                            .foregroundStyle(Palette.muted)
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                            .buttonStyle(.plain)
                    }
                }
            }
            Text(note.attachLine).font(.footnote).foregroundStyle(Palette.muted)
        }
    }

    /// A photo or video opens the viewer, a recording plays, a scan or file opens in the reader.
    private func open(_ item: IosAttachment) {
        focus = nil
        switch item.kind {
        case 0, 1:
            guard let viewer = note.openViewer(key: item.key) else { return }
            viewing = ViewerTarget(key: item.key, box: ViewerBox(viewer))
        case 2:
            closeSound()
            guard let tab = gallery.openAudio() else { return }
            guard let row = tab.recording(key: item.key), let made = tab.sound(key: item.key) else {
                tab.close()
                return
            }
            let box = SessionBox(tab, read: { tab.watched() }, close: { tab.close() })
            sound = NoteSound(name: item.name, box: box, player: SoundPlayer(key: item.key, sound: made, durationMs: row.durationMs))
        default:
            closeReader()
            guard let tab = gallery.openFiles() else { return }
            reader = SessionBox(tab, read: { tab.watched() }, close: { tab.close() })
            tab.open(key: item.key)
        }
    }

    private func closeSound() {
        guard let open = sound else { return }
        sound = nil
        open.player.close()
        open.box.close()
    }

    private func closeReader() {
        guard let open = reader else { return }
        reader = nil
        if open.session.readerKey != nil { open.session.closeReader() }
        open.close()
    }

    private func attach(_ source: Int) {
        focus = nil
        switch source {
        case 0: note.attachFromCamera(scan: false)
        case 1: note.attachFromPhotos()
        case 2:
            if let made = note.openRecorder() { recorder = SessionBox(made, read: { made.watched() }, close: { made.close() }) }
        case 3: note.attachFromCamera(scan: true)
        case 4: note.attachFromFiles()
        default: fromVault = true
        }
    }

    // MARK: The bar

    @ToolbarContentBuilder
    private var barItems: some ToolbarContent {
        if !beside {
            ToolbarItem(placement: .topBarLeading) {
                Button(T.SAVE_AND_CLOSE, systemImage: "chevron.backward") {
                    focus = nil
                    note.saveAndClose { onClosed() }
                }
                .labelStyle(.iconOnly)
                .disabled(note.saving)
            }
        }
        ToolbarItemGroup(placement: .topBarTrailing) {
            Menu {
                Section(note.attachLine) {
                    ForEach(Array(note.sources.enumerated()), id: \.offset) { i, label in
                        Button(iphoneCase(label), systemImage: Self.sourceSymbols[min(i, Self.sourceSymbols.count - 1)]) { attach(i) }
                    }
                }
            } label: {
                Label(T.ATTACH, systemImage: "paperclip")
            }
            .disabled(!note.canAttach)
            Menu {
                if note.isJournal {
                    Button(T.MOVE_TO_DAY, systemImage: "calendar") { moving = true }
                } else if note.canChangeKind {
                    if note.isChecklist {
                        Button(T.TURN_INTO_NOTE, systemImage: "note.text") {
                            if note.asksAboutTicks { askTicks = true } else { note.turnInto(checklist: false) }
                        }
                    } else {
                        Button(T.TURN_INTO_CHECKLIST, systemImage: "checklist") { note.turnInto(checklist: true) }
                    }
                }
                Button(W.DELETE, systemImage: "trash", role: .destructive) {
                    focus = nil
                    note.delete { onClosed() }
                }
            } label: {
                Label(W.MORE, systemImage: "ellipsis")
            }
            .disabled(note.loading || note.saving)
        }
        if !beside { ToolbarItem(placement: .topBarTrailing) { LockButton(gallery: gallery) } }
    }

    private static let sourceSymbols = ["camera", "photo.on.rectangle", "mic", "doc.viewfinder", "folder", "lock.shield"]
}

extension EnvironmentValues {
    /// The note stands beside the list (iPhone Duo open): there is nothing to go back to, and the list has the Lock.
    @Entry var noteBeside: Bool = false
}

private struct AttachmentWords: View {
    let item: IosAttachment

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(item.name).font(.subheadline.weight(.medium)).lineLimit(2)
            Text(item.detail).font(.footnote).foregroundStyle(Palette.muted)
        }
        .accessibilityElement(children: .combine)
    }
}

/// A photo's or video's thumbnail, or the symbol of what it is.
private struct AttachmentIcon: View {
    let note: IosNoteEditor
    let item: IosAttachment

    var body: some View {
        Group {
            if item.kind <= 1 {
                ThumbView(key: item.key) { key, done in note.picture(key: key, onReady: done) }
                    .overlay { if item.kind == 1 { Image(systemName: "play.fill").foregroundStyle(.white).shadow(radius: 2) } }
            } else {
                Image(systemName: item.kind == 2 ? "waveform" : (item.kind == 3 ? "doc.viewfinder" : "doc"))
                    .font(.title3)
                    .foregroundStyle(Palette.ember)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .background(Color(.secondarySystemFill))
            }
        }
        .frame(width: 48, height: 48)
        .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
        .accessibilityHidden(true)
    }
}

/// "From the Vault": what is already kept, newest first, to link with the note.
private struct FromVaultSheet: View {
    let note: IosNoteEditor
    let watch: KotlinWatch
    @Environment(\.dismiss) private var dismiss
    @State private var kind = -1
    @State private var picked: [String] = []

    var body: some View {
        let _ = watch.tick
        let items = note.candidates(kind: Int32(kind))
        NavigationStack {
            List {
                Picker(W.SHOW, selection: $kind) {
                    Text(W.SHOW_ALL).tag(-1)
                    ForEach(Array(note.kindLabels.enumerated()), id: \.offset) { i, label in Text(label).tag(i) }
                }
                if items.isEmpty { Text(T.NOTHING_TO_ADD).foregroundStyle(Palette.muted) }
                ForEach(items, id: \.key) { item in
                    let on = picked.contains(item.key)
                    Button {
                        if on { picked.removeAll { $0 == item.key } } else { picked.append(item.key) }
                    } label: {
                        HStack(spacing: 12) {
                            AttachmentIcon(note: note, item: item)
                            AttachmentWords(item: item)
                            Spacer(minLength: 0)
                            Image(systemName: on ? "checkmark.circle.fill" : "circle").foregroundStyle(on ? Palette.ember : Palette.muted)
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(on ? .isSelected : [])
                }
            }
            .navigationTitle(T.FROM_THE_VAULT)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(W.CANCEL) { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(note.addLabel(count: Int32(picked.count))) {
                        note.attachFromVault(keys: picked)
                        dismiss()
                    }
                    .disabled(picked.isEmpty)
                }
            }
        }
        .presentationDetents([.medium, .large])
    }
}

/// Another day for a journal entry. The calendar runs in UTC, as the entry's day has no time zone.
private struct MoveDaySheet: View {
    let note: IosNoteEditor
    @Environment(\.dismiss) private var dismiss
    @State private var day = Date.now

    var body: some View {
        NavigationStack {
            DatePicker(T.MOVE_TO_DAY, selection: $day, displayedComponents: .date)
                .datePickerStyle(.graphical)
                .environment(\.timeZone, .gmt)
                .padding(.horizontal)
                .navigationTitle(T.MOVE_TO_DAY)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button(W.CANCEL) { dismiss() } }
                    ToolbarItem(placement: .confirmationAction) {
                        Button(W.DONE) {
                            note.moveToDate(millisUtc: Int64(day.timeIntervalSince1970 * 1000))
                            dismiss()
                        }
                    }
                }
        }
        .presentationDetents([.medium, .large])
        .onAppear { day = Date(timeIntervalSince1970: Double(note.dayMillis) / 1000) }
    }
}

/// A recording kept with a note, playing in its own sheet: the Audio tab's player on a session of its own.
private struct NoteSound: Identifiable {
    let name: String
    let box: SessionBox<IosAudioTab>
    let player: SoundPlayer
    var id: ObjectIdentifier { ObjectIdentifier(player) }
}
