import Shared
import SwiftUI

/*
 * Screen 6, Info: who and what is in the photo first (Android's Details: the people, "Add a name", "Add", the
 * categories with their crosses and "Add to Category"), then the note, the name and the facts. It opens from the
 * Info button and by a swipe up on the photo. What is typed lives in `InfoDraft`, outside the sheet, and is saved
 * when Info closes or the photo changes, and first of all when the vault locks (Kotlin's `TypedDetails`).
 */

/// The note and the name being typed, for the photo Info is open on.
@MainActor
@Observable
final class InfoDraft {
    var note = ""
    var name = ""
    @ObservationIgnored private var key: String?
    @ObservationIgnored private var held: TypedDetails?

    func open(_ tab: IosPhotosTab, _ now: String) {
        guard key != now else { return }
        close()
        key = now
        guard let details = tab.openDetails(key: now) else { return }
        note = details.note
        name = details.name
        details.onForgotten = { [weak self] in
            // Inside the lock: no text stays here either.
            self?.note = ""
            self?.name = ""
        }
        held = details
    }

    /// Something was typed: Kotlin has it at once, so a lock can save it.
    func typed() {
        held?.typed(note: note)
        held?.typedName(name: name)
    }

    /// What changed is saved.
    func close() {
        typed()
        held?.close()
        held = nil
        key = nil
        note = ""
        name = ""
    }
}

struct InfoView: View {
    let tab: IosPhotosTab
    let watch: KotlinWatch
    let key: String
    @Bindable var draft: InfoDraft
    let who: WhoBox?
    /// "Turn them on", where People and Categories are both off: the Vault's Smart Features page.
    let onTurnOn: () -> Void
    let onClose: () -> Void

    var body: some View {
        let _ = watch.tick
        NavigationStack {
            Form {
                if let who {
                    InfoWho(box: who, onTurnOn: onTurnOn, onClose: onClose)
                }
                Section {
                    TextField(W.ADD_A_NOTE, text: $draft.note, axis: .vertical)
                        .lineLimit(1...5)
                }
                Section {
                    TextField(W.NAME, text: $draft.name)
                }
                Section {
                    if let who { InfoKept(box: who) }
                    ForEach(Array(tab.facts(key: key).enumerated()), id: \.offset) { _, fact in
                        LabeledContent(fact.label, value: fact.value)
                    }
                }
                if let timer = tab.timerText(key: key) {
                    Section(W.AUTO_DELETE) {
                        Text(timer)
                    }
                }
            }
            .autocorrectionDisabled()
            .writingToolsBehavior(.disabled)
            .privacySensitive()
            .navigationTitle(W.INFO)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button(W.DONE) { onClose() }
                }
            }
        }
        .onAppear { draft.open(tab, key) }
        .onChange(of: draft.note) { _, _ in draft.typed() }
        .onChange(of: draft.name) { _, _ in draft.typed() }
    }
}

/// Android's "Kept": where the photo is, while this vault has a backup of its own that is on.
private struct InfoKept: View {
    let box: WhoBox

    var body: some View {
        let _ = box.watch.tick
        if let line = box.who.keptLine {
            LabeledContent("Kept", value: line)
        }
    }
}

/// People and Categories of the photo.
private struct InfoWho: View {
    let box: WhoBox
    let onTurnOn: () -> Void
    /// Several faces to name are marked on the photo itself, so Info makes way first.
    let onClose: () -> Void

    var body: some View {
        let _ = box.watch.tick
        let who = box.who
        if who.offersTurnOn {
            Section {
                Button(action: onTurnOn) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(who.offerTitle).foregroundStyle(Color.primary)
                        Text(who.offerDetail).font(.subheadline).foregroundStyle(.secondary)
                    }
                    .frame(minHeight: 44)
                }
            }
        }
        if who.showsPeople {
            Section(who.peopleTitle) {
                if who.loading {
                    ProgressView()
                }
                ForEach(who.people, id: \.key) { person in
                    WhoRow(box: box, person: person) { who.tapPerson(key: person.key) }
                }
                if let add = who.addName {
                    WhoRow(box: box, person: add) {
                        if who.tapAddName() { onClose() }
                    }
                }
                Button(who.addPersonName, systemImage: "plus") { who.addPerson() }
            }
        }
        if who.showsCategories {
            Section(who.categoriesTitle) {
                ForEach(who.categories, id: \.self) { name in
                    HStack {
                        Text(name)
                        Spacer()
                        Button {
                            who.takeOutOf(category: name)
                        } label: {
                            Image(systemName: "xmark.circle.fill")
                                .foregroundStyle(.secondary)
                                .frame(minWidth: 44, minHeight: 44)
                        }
                        .buttonStyle(.borderless)
                        .accessibilityLabel(who.takeOutName(category: name))
                    }
                }
                Button(who.addCategoryName, systemImage: "plus") { who.addCategory() }
            }
        }
    }
}
