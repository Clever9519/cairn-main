import Shared
import SwiftUI
import UIKit

/*
 * Smart features on iPhone (2026-12-25; spec docs/ios/SMART_SCREENS.md): the People page, on `IosPeople`, as Android's
 * `PeoplePage`: a circle for each person, their name below (or "Add a Name"), how many photos. A tap shows their photos
 * in Photos; touch and hold, or the name, names or hides them. Hidden people wait under one button at the end. Each face
 * picture is cut in memory by Kotlin and erased when its circle goes and at the lock. A name is typed in a sheet with no
 * autocorrection, no suggestions and no Writing Tools (iPhone rule 2); the typed text lives only while the sheet is up.
 * A name given can be undone, and one that would show someone hidden again is asked about first.
 */
struct PeoplePage: View {
    let gallery: IosGallery
    let box: SessionBox<IosVaultTab>

    var body: some View {
        SmartSession(open: { box.session.openPeople() }, read: { $0.watched() }, close: { $0.close() }) { people in
            PeopleGrid(box: people)
        }
        .modifier(VaultPageBars(title: S.PEOPLE, gallery: gallery))
    }
}

/// The person a name sheet is about: their key only. The sheet reads the name they have now from Kotlin as it appears, so
/// no Swift state holds it longer than the field does.
private struct Naming: Identifiable {
    let key: String
    var id: String { key }
}

private struct PeopleGrid: View {
    let box: SessionBox<IosPeople>
    @State private var naming: Naming?
    @State private var showHidden = false

    private var people: IosPeople { box.session }
    @Environment(\.horizontalSizeClass) private var widthClass
    /// Beside the Vault's rows it has half the screen.
    @Environment(\.vaultPageAlone) private var alone
    @Environment(\.dynamicTypeSize) private var textSize
    /// The tiles grow with the text, so a name is not cut to a few letters.
    @ScaledMetric(relativeTo: .subheadline) private var scaledTile: CGFloat = 104

    private var columns: [GridItem] {
        // Even on a regular width, so a gap lies on iPhone Duo's fold.
        if widthClass == .regular && !alone {
            let count: Int = textSize.isAccessibilitySize ? 2 : 4
            return Array(repeating: GridItem(.flexible(), spacing: 12, alignment: .top), count: count)
        }
        return [GridItem(.adaptive(minimum: min(max(scaledTile, 104), 200)), spacing: 12, alignment: .top)]
    }

    var body: some View {
        let _ = box.watch.tick
        let shown: [IosPersonTile] = people.people
        let hidden: [IosPersonTile] = people.hiddenPeople
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Text(S.PEOPLE_INTRO).font(.subheadline).foregroundStyle(Palette.muted)
                if !people.on {
                    NoticeLine(text: S.PEOPLE_OFF, alarm: false)
                    MainButton(title: S.PEOPLE_TURN_ON) { people.turnOn() }
                } else if people.loading {
                    HStack(spacing: 10) {
                        ProgressView()
                        Text(S.PEOPLE_WORKING).font(.subheadline).foregroundStyle(Palette.muted)
                    }
                } else {
                    if let empty = people.emptyLine {
                        Text(empty).font(.subheadline).foregroundStyle(Palette.muted)
                    }
                    if let reading = people.readingLine {
                        Text(reading).font(.footnote).foregroundStyle(Palette.muted)
                    }
                    grid(shown)
                    if !hidden.isEmpty {
                        Button(S.hidden(n: Int32(hidden.count))) { withAnimation(.snappy) { showHidden.toggle() } }
                            .frame(maxWidth: .infinity, minHeight: 44)
                        if showHidden { grid(hidden) }
                    }
                }
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 12)
            .frame(maxWidth: 640)
            .frame(maxWidth: .infinity)
        }
        .background(Palette.groupedPage)
        // "Renamed to Nina" with its Undo, in room of its own under the list.
        .safeAreaInset(edge: .bottom, alignment: .trailing, spacing: 0) {
            if let undo = people.undoText {
                UndoBar(text: undo, onUndo: { people.undo() }, onTimeout: { people.dismissUndo() }, paused: naming != nil)
                    .padding(.vertical, 8)
                    .privacySensitive()
            }
        }
        // Kotlin holds back a question or a failure until the sheet has left: iOS shows one thing at a time.
        .sheet(item: $naming, onDismiss: { people.nameSheet(up: false) }) { shown in
            NameSheet(key: shown.key, people: people, isNew: !people.isNamed(key: shown.key), limit: Int(people.maxName)) { name in
                people.name(key: shown.key, name: name)
            }
        }
        .alert(people.notSaved ?? "", isPresented: Binding(get: { people.notSaved != nil }, set: { if !$0 { people.dismissNotSaved() } })) {
            Button(W.OK) { people.dismissNotSaved() }
        }
        // The name is someone hidden's: nothing changes without a yes.
        .alert(people.hiddenAsk?.title ?? "", isPresented: Binding(get: { people.hiddenAsk != nil }, set: { if !$0 { people.dismissHidden() } })) {
            Button(people.hiddenAsk?.yesTitle ?? S.SAVE) { people.answerHidden(yes: true) }
            Button(people.hiddenAsk?.noTitle ?? S.CANCEL, role: .cancel) { people.answerHidden(yes: false) }
        } message: {
            Text(people.hiddenAsk?.text ?? "")
        }
        // Face grouping's models are not on this phone yet: their size and that it is one time, before it turns on (Owner 2026-12-25).
        .alert(people.asking?.title ?? "", isPresented: Binding(get: { people.asking != nil }, set: { if !$0 { people.answer(yes: false) } })) {
            Button(people.asking?.yesTitle ?? S.ASK_YES) { people.answer(yes: true) }
            Button(people.asking?.noTitle ?? S.ASK_NO, role: .cancel) { people.answer(yes: false) }
        } message: {
            Text(people.asking?.text ?? "")
        }
    }

    private func grid(_ tiles: [IosPersonTile]) -> some View {
        LazyVGrid(columns: columns, alignment: .center, spacing: 18) {
            ForEach(tiles, id: \.key) { tile in
                PersonTile(tile: tile, people: people, onName: {
                    people.startNaming(key: tile.key)
                    naming = Naming(key: tile.key)
                })
            }
        }
    }
}

/// One person: their face (a button that shows their photos), their name (a button that names them), how many photos.
private struct PersonTile: View {
    let tile: IosPersonTile
    let people: IosPeople
    let onName: () -> Void
    @Environment(\.dynamicTypeSize) private var textSize

    private var nameAction: String { tile.name == nil ? S.ADD_NAME : S.RENAME }
    private var hideAction: String { tile.hidden ? S.SHOW : S.HIDE }

    var body: some View {
        VStack(spacing: 6) {
            Button { people.open(key: tile.key) } label: {
                FaceCircle(key: tile.key, people: people).frame(width: 84, height: 84)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(tile.spoken)
            .accessibilityHint(S.SHOW_PHOTOS)
            .accessibilityAction(named: nameAction, onName)
            .accessibilityAction(named: hideAction) { people.hide(key: tile.key, hidden: !tile.hidden) }
            .contextMenu {
                Button(nameAction, systemImage: "pencil", action: onName)
                Button(hideAction, systemImage: tile.hidden ? "eye" : "eye.slash") { people.hide(key: tile.key, hidden: !tile.hidden) }
            }
            Button(action: onName) {
                Text(tile.name ?? S.ADD_NAME)
                    .font(.subheadline)
                    .foregroundStyle(tile.name == nil ? Palette.ember : Color.primary)
                    .multilineTextAlignment(.center)
                    .lineLimit(textSize.isAccessibilitySize ? nil : 2)
                    .frame(minHeight: 44)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(tile.name.map { "\(nameAction), \($0)" } ?? nameAction)
            .privacySensitive()
            Text(tile.photosText).font(.footnote).foregroundStyle(Palette.muted).accessibilityHidden(true)
        }
        .frame(maxWidth: .infinity)
    }
}

/// A person's face, asked of Kotlin while shown and let go of (erased) when it goes; the person symbol until it comes.
private struct FaceCircle: View {
    let key: String
    let people: IosPeople
    @State private var loader = ThumbLoader()

    var body: some View {
        Circle()
            .fill(Color(.tertiarySystemFill))
            .overlay {
                if let image = loader.image {
                    Image(uiImage: image).resizable().scaledToFill()
                } else {
                    Image(systemName: "person.fill").font(.system(size: 34)).foregroundStyle(Palette.muted)
                }
            }
            .clipShape(Circle())
            .contentShape(Circle())
            .privacySensitive()
            .onAppear { loader.load(key) { done in people.face(key: key, onReady: done) } }
            .onDisappear { loader.stop() }
    }
}

/// Names a person: at most `limit` characters, no autocorrection, no suggestions, no Writing Tools. Save is off while empty.
private struct NameSheet: View {
    let key: String
    let people: IosPeople
    let isNew: Bool
    let limit: Int
    let onSave: (String) -> Void
    @State private var name = ""
    @FocusState private var focused: Bool
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField(S.NAME_FIELD, text: $name)
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.words)
                        .writingToolsBehavior(.disabled)
                        .privacySensitive()
                        .focused($focused)
                        .submitLabel(.done)
                        .onSubmit { save() }
                        .onChange(of: name) { _, now in
                            let cut = String(now.replacingOccurrences(of: "\n", with: " ").prefix(limit))
                            if cut != now { name = cut }
                        }
                } footer: {
                    HStack(alignment: .firstTextBaseline) {
                        Text(S.NAME_HELP)
                        Spacer(minLength: 8)
                        Text("\(name.count)/\(limit)").monospacedDigit()
                    }
                }
            }
            .navigationTitle(isNew ? S.NAME_NEW : S.RENAME)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(S.CANCEL) { close() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(S.SAVE) { save() }.disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
        }
        .presentationDetents([.medium, .large])
        // A typed name is not lost by a swipe down; Cancel is the way out.
        .interactiveDismissDisabled(name != (people.nameOf(key: key) ?? ""))
        .onAppear {
            people.nameSheet(up: true)
            // It can appear again with something typed.
            if name.isEmpty { name = people.nameOf(key: key) ?? "" }
            focused = true
        }
        .onDisappear { name = "" }
    }

    private func save() {
        let typed = name.trimmingCharacters(in: .whitespaces)
        guard !typed.isEmpty else { return }
        onSave(typed)
        close()
    }

    private func close() {
        name = ""
        dismiss()
    }
}
