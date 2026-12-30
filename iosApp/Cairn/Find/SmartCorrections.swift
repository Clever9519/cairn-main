import Shared
import SwiftUI
import UIKit

/*
 * Screens 11 and 16 (2026-12-29): the parts of People and Categories that Photos uses, on `IosCorrections`:
 * - `SmartCorrectionMessages`: "Taken out of Nina" with today's Undo bar, what could not be done, and the question before
 *   someone hidden shows again;
 * - `SmartNameSheet`: Rename, or Add a Name, for the open person;
 * - `SmartAddSections`: People and Categories in the Add to Album sheet.
 * A name is typed with no autocorrection, no suggestions and no Writing Tools (iPhone rule 2), and goes with its field.
 */

/// Over the grid that corrections are made from. [paused]: a sheet or the viewer covers it, so Undo's seconds wait, and a
/// question waits until iOS can show it.
struct SmartCorrectionMessages: ViewModifier {
    let box: SessionBox<IosCorrections>
    var paused: Bool = false
    /// Room for what floats at the bottom of the grid.
    var bottom: CGFloat = 12

    private var fix: IosCorrections { box.session }

    func body(content: Content) -> some View {
        let _ = box.watch.tick
        let asks: Bool = fix.hiddenAsk != nil && !paused
        let failed: Bool = fix.noticeText != nil && !fix.noticeUndo && !paused
        content
            .overlay(alignment: .bottomTrailing) {
                if let text = fix.noticeText, fix.noticeUndo {
                    UndoBar(text: text, onUndo: { fix.undo() }, onTimeout: { fix.dismissNotice() }, paused: paused)
                        .padding(.bottom, bottom)
                        .privacySensitive()
                }
            }
            .alert(fix.hiddenAsk?.title ?? "", isPresented: Binding(get: { asks }, set: { if !$0 { fix.dismissHidden() } })) {
                Button(fix.hiddenAsk?.yesTitle ?? S.SAVE) { fix.answerHidden(yes: true) }
                Button(fix.hiddenAsk?.noTitle ?? S.CANCEL, role: .cancel) { fix.answerHidden(yes: false) }
            } message: {
                Text(fix.hiddenAsk?.text ?? "")
            }
            .alert(fix.noticeText ?? "", isPresented: Binding(get: { failed }, set: { if !$0 { fix.dismissNotice() } })) {
                Button(W.OK) { fix.dismissNotice() }
            }
    }
}

/// Rename, or Add a Name, for the open person.
struct SmartNameSheet: View {
    let fix: IosCorrections
    let onDone: () -> Void

    var body: some View {
        NavigationStack {
            SmartNameForm(title: fix.renameTitle ?? S.RENAME, hint: S.NAME_FIELD, help: S.NAME_HELP, limit: Int(fix.maxName), words: true, start: { fix.openName() }, onSave: { name in
                fix.rename(name: name)
                onDone()
            })
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(S.CANCEL, action: onDone) }
            }
        }
        .presentationDetents([.medium, .large])
    }
}

/// One name to type: Save at the top right, off while it is empty. The typed text goes with the page.
struct SmartNameForm: View {
    let title: String
    let hint: String
    let help: String
    let limit: Int
    /// A person's name starts with a capital; a category's need not.
    let words: Bool
    var start: () -> String? = { nil }
    let onSave: (String) -> Void
    @State private var name = ""
    /// What the field started with.
    @State private var started = ""
    @FocusState private var focused: Bool

    var body: some View {
        Form {
            Section {
                TextField(hint, text: $name)
                    .privacySensitive()
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(words ? .words : .never)
                    .writingToolsBehavior(.disabled)
                    .focused($focused)
                    .submitLabel(.done)
                    .onSubmit { save() }
                    .onChange(of: name) { _, now in
                        let cut = String(now.replacingOccurrences(of: "\n", with: " ").prefix(limit))
                        if cut != now { name = cut }
                    }
            } footer: {
                Text(help)
            }
        }
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                Button(S.SAVE) { save() }.disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
            }
        }
        .onAppear {
            if name.isEmpty {
                name = start() ?? ""
                started = name
            }
            focused = true
        }
        .onDisappear { name = "" }
        .onDisappear { started = "" }
        // A typed name is not lost by a swipe down; Cancel or Back is the way out.
        .interactiveDismissDisabled(name != started)
    }

    private func save() {
        let typed = name.trimmingCharacters(in: .whitespaces)
        guard !typed.isEmpty else { return }
        onSave(typed)
    }
}

/// People and Categories for the Add to Album sheet: sections of its list, inside its `NavigationStack`. Each that is on
/// here offers those there are, and a new one. Where both are off, the way to turn them on.
struct SmartAddSections: View {
    let gallery: IosGallery
    let box: SessionBox<IosCorrections>
    /// The chosen photos.
    let keys: [String]
    let onDone: () -> Void
    /// A section of a list appears again each time it scrolls back or a page over it goes: the people are read once per sheet.
    @State private var asked = false

    private var fix: IosCorrections { box.session }

    var body: some View {
        let _ = box.watch.tick
        Group {
            if fix.addsToPerson(keys: keys) { people }
            if fix.addsToCategory(keys: keys) { categories }
            if fix.offersTurnOn {
                Section {
                    Button {
                        SmartDoor.ask()
                        onDone()
                    } label: {
                        TwoLines(title: S.OFFER, line: S.OFFER_DETAIL).foregroundStyle(Color.primary).frame(minHeight: 44)
                    }
                }
            }
        }
        .onAppear {
            guard !asked else { return }
            asked = true
            fix.loadPeople()
        }
    }

    private var people: some View {
        let list: [IosPersonChoice]? = fix.people
        return Section(S.PEOPLE) {
            NavigationLink {
                SmartNameForm(title: S.NEW_NAME, hint: S.NAME_FIELD, help: S.NAME_HELP, limit: Int(fix.maxName), words: true, onSave: { name in
                    fix.addToNewPerson(name: name, keys: keys)
                    onDone()
                })
            } label: {
                Label(S.NEW_NAME, systemImage: "person.badge.plus").frame(minHeight: 44)
            }
            if let list {
                ForEach(list, id: \.key) { person in
                    Button {
                        fix.addToPerson(key: person.key, keys: keys)
                        onDone()
                    } label: {
                        HStack(spacing: 12) {
                            ThumbView(key: person.key) { key, done in fix.face(key: key, onReady: done) }
                                .frame(width: 44, height: 44)
                                .clipShape(Circle())
                                .accessibilityHidden(true)
                            Text(person.name).foregroundStyle(Color.primary)
                        }
                        .privacySensitive()
                    }
                }
            } else {
                ProgressView().frame(minHeight: 44)
            }
        }
    }

    private var categories: some View {
        let list: [String] = fix.categories
        return Section(S.CATEGORIES) {
            NavigationLink {
                SmartNameForm(title: S.NEW_CATEGORY, hint: S.ADD_HINT, help: S.CATEGORY_HELP, limit: Int(fix.maxCategoryName), words: false, onSave: { name in
                    fix.addToCategory(name: name, keys: keys)
                    onDone()
                })
            } label: {
                Label(S.NEW_CATEGORY, systemImage: "plus.circle").frame(minHeight: 44)
            }
            ForEach(list, id: \.self) { name in
                Button {
                    fix.addToCategory(name: name, keys: keys)
                    onDone()
                } label: {
                    Label(name, systemImage: "photo.stack").foregroundStyle(Color.primary)
                }
                .privacySensitive()
                .frame(minHeight: 44)
            }
        }
    }
}
