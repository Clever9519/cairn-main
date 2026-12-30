import Shared
import SwiftUI

/*
 * Smart features on iPhone (2026-12-25; spec docs/ios/SMART_SCREENS.md): the Categories album, on `IosCategories`, as
 * Android's `CategoriesPage`: each category with how many photos it holds (a tap shows them in Photos), People above
 * them, then a category of one's own, suggestions to add with a tap, and the starting set back. A category's name is
 * typed with no autocorrection and no Writing Tools (iPhone rule 2).
 */
struct CategoriesPage: View {
    let gallery: IosGallery
    let box: SessionBox<IosVaultTab>

    var body: some View {
        SmartSession(open: { box.session.openCategories() }, read: { $0.watched() }, close: { $0.close() }) { categories in
            CategoriesList(box: categories)
        }
        .modifier(VaultPageBars(title: S.CATEGORIES, gallery: gallery))
    }
}

private struct CategoriesList: View {
    let box: SessionBox<IosCategories>
    @State private var name = ""

    private var model: IosCategories { box.session }

    var body: some View {
        let _ = box.watch.tick
        let rows: [IosCategoryRow] = model.rows
        let suggestions: [String] = model.suggestions
        List {
            Section {
                Text(S.CATEGORIES_INTRO).font(.subheadline).foregroundStyle(Palette.muted)
                if !model.photoSearchOn {
                    Text(S.NEEDS_PHOTO_SEARCH).font(.subheadline)
                    MainButton(title: S.TURN_ON_PHOTO_SEARCH) { model.turnOnPhotoSearch() }
                        .listRowSeparator(.hidden)
                }
            }
            if model.peopleOffered {
                Section {
                    NavigationLink(value: VaultPage.people) {
                        TwoLines(title: S.PEOPLE, line: S.PEOPLE_HOW).frame(minHeight: 44)
                    }
                }
            }
            Section {
                ForEach(rows, id: \.name) { row in
                    categoryRow(row)
                }
            }
            Section {
                HStack(spacing: 10) {
                    TextField(S.ADD_HINT, text: $name)
                        .privacySensitive()
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                        .writingToolsBehavior(.disabled)
                        .submitLabel(.done)
                        .onSubmit { add() }
                        .onChange(of: name) { _, now in
                            let cut = String(now.replacingOccurrences(of: "\n", with: " ").prefix(Int(model.maxName)))
                            if cut != now { name = cut }
                        }
                        .disabled(model.full)
                    Button { add() } label: {
                        Text(S.ADD).frame(minHeight: 30).contentShape(.rect)
                    }
                        .buttonStyle(.bordered)
                        .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty || model.full)
                }
                if model.full {
                    Text(S.FULL).font(.footnote).foregroundStyle(Palette.muted)
                }
            } header: {
                Text(S.ADD_TITLE)
            }
            if !suggestions.isEmpty {
                Section {
                    ForEach(suggestions, id: \.self) { suggestion in
                        Button {
                            model.add(name: suggestion)
                        } label: {
                            Label(suggestion, systemImage: "plus.circle")
                        }
                        .disabled(model.full)
                        .frame(minHeight: 44)
                    }
                } header: {
                    Text(S.SUGGESTIONS)
                }
            }
            Section {
                Button(S.RESET) { model.reset() }.frame(minHeight: 44)
            }
        }
        .listStyle(.insetGrouped)
        .scrollDismissesKeyboard(.immediately)
        .onDisappear { name = "" }
        // "Dogs removed" or "Starting set is back" with its Undo, in room of its own under the list.
        .safeAreaInset(edge: .bottom, alignment: .trailing, spacing: 0) {
            if let undo = model.undoText {
                UndoBar(text: undo, onUndo: { model.undo() }, onTimeout: { model.dismissUndo() })
                    .padding(.vertical, 8)
                    .privacySensitive()
            }
        }
        .alert(S.CATEGORIES_NOT_SAVED, isPresented: Binding(get: { model.notSaved }, set: { if !$0 { model.dismissNotSaved() } })) {
            Button(W.OK) { model.dismissNotSaved() }
        }
        .alert(S.PHOTO_SEARCH_NOT_CHANGED, isPresented: Binding(get: { model.turnOnFailed }, set: { if !$0 { model.dismissNotSaved() } })) {
            Button(W.OK) { model.dismissNotSaved() }
        }
        // Photo search's model is not on this phone yet: its size and that it is one time, before it turns on (Owner 2026-12-25).
        .alert(model.asking?.title ?? "", isPresented: Binding(get: { model.asking != nil }, set: { if !$0 { model.answer(yes: false) } })) {
            Button(model.asking?.yesTitle ?? S.ASK_YES) { model.answer(yes: true) }
            Button(model.asking?.noTitle ?? S.ASK_NO, role: .cancel) { model.answer(yes: false) }
        } message: {
            Text(model.asking?.text ?? "")
        }
    }

    @ViewBuilder
    private func categoryRow(_ row: IosCategoryRow) -> some View {
        let label = HStack(spacing: 12) {
            Image(systemName: "photo.stack").foregroundStyle(Palette.muted).frame(width: 26).accessibilityHidden(true)
            TwoLines(title: row.name, line: row.detail)
            Spacer(minLength: 0)
        }
        .frame(minHeight: 44)
        Group {
            if row.opens {
                Button { model.open(name: row.name) } label: { label.contentShape(Rectangle()) }
                    .buttonStyle(.plain)
                    .accessibilityHint(S.SHOW_PHOTOS)
            } else {
                label.accessibilityElement(children: .combine)
            }
        }
        .swipeActions(edge: .trailing) {
            Button(S.REMOVE, role: .destructive) { model.remove(name: row.name) }
        }
        .contextMenu {
            Button(S.REMOVE, systemImage: "minus.circle", role: .destructive) { model.remove(name: row.name) }
        }
        .accessibilityAction(named: S.REMOVE) { model.remove(name: row.name) }
    }

    private func add() {
        let typed = name.trimmingCharacters(in: .whitespaces)
        guard !typed.isEmpty, !model.full else { return }
        model.add(name: typed)
        name = ""
    }
}
