import Shared
import SwiftUI

/*
 * P33.12: what the Audio, Files and Notes tabs have in common, on `IosItemActions` and `IosFileAdding`: the share
 * question and its progress, Save to Device's note, Auto-delete, the delete question with its Undo, the import card, and
 * the question about the originals. Names and notes are typed with no autocorrection and no Writing Tools (iPhone rule 2).
 */

/// The words of these screens (shared `TabWords`).
nonisolated(unsafe) let T = TabWords.shared

/// One Kotlin session and its watch, for as long as its screen is up.
@MainActor
final class SessionBox<Session: AnyObject>: Identifiable {
    let session: Session
    let watch: KotlinWatch
    private let end: () -> Void
    nonisolated var id: ObjectIdentifier { ObjectIdentifier(self) }

    init(_ session: Session, read: @escaping () -> Any?, close: @escaping () -> Void) {
        self.session = session
        watch = KotlinWatch(read)
        end = close
    }

    private var closed = false

    /// Once only: a page that slides out closes its box after the slide, and a lock meanwhile closes it at once (build 22).
    func close() {
        guard !closed else { return }
        closed = true
        watch.close()
        end()
    }
}

/// The questions and notes for a tab's items. Only the screen on top is `active`, so nothing is asked twice.
struct ItemFlows: ViewModifier {
    let actions: IosItemActions
    let watch: KotlinWatch
    let active: Bool
    @Binding var share: [String]?
    @Binding var delete: [String]?
    @Binding var pickDate: String?
    var onDeleted: () -> Void = {}
    /// Search's line first in the questions, where some of what was chosen is not on its page.
    var first: ([String]) -> String? = { _ in nil }

    private func said(_ keys: [String]?, _ text: String) -> String {
        guard let keys, let line = first(keys) else { return text }
        return line + "\n" + text
    }

    func body(content: Content) -> some View {
        let _ = watch.tick
        // Taken now: a dialog may clear its own flag before its button's action runs.
        let toShare = share
        let toDelete = delete
        let dated = pickDate
        content
            .confirmationDialog(
                actions.shareTitle(count: Int32(share?.count ?? 1)),
                isPresented: Binding(get: { active && share != nil }, set: { if !$0 { share = nil } }),
                titleVisibility: .visible
            ) {
                Button(W.SHARE) {
                    if let keys = toShare { _ = actions.startShare(keys: keys) }
                    share = nil
                }
                Button(W.CANCEL, role: .cancel) { share = nil }
            } message: {
                Text(said(share, actions.shareLines))
            }
            .confirmationDialog(
                actions.deleteTitle(count: Int32(delete?.count ?? 1)),
                isPresented: Binding(get: { active && delete != nil }, set: { if !$0 { delete = nil } }),
                titleVisibility: .visible
            ) {
                Button(W.DELETE, role: .destructive) {
                    if let keys = toDelete { actions.delete(keys: keys) }
                    delete = nil
                    onDeleted()
                }
                Button(W.CANCEL, role: .cancel) { delete = nil }
            } message: {
                Text(said(delete, W.KEPT_30_DAYS))
            }
            .sheet(isPresented: Binding(get: { active && pickDate != nil }, set: { if !$0 { pickDate = nil } })) {
                PickDateSheet { day in
                    if let key = dated { _ = actions.setTimerDate(key: key, millis: Int64(day.timeIntervalSince1970 * 1000)) }
                }
            }
            .overlay {
                if active && actions.sharing {
                    ProgressCard(title: actions.shareProgressTitle, line: W.COPYING, progress: actions.shareProgress) { actions.stopShare() }
                }
            }
            .alert(
                actions.shareSummaryTitle ?? "",
                isPresented: Binding(get: { active && actions.shareSummaryTitle != nil }, set: { if !$0 { actions.dismissShareSummary() } })
            ) {
                Button(W.OK) { actions.dismissShareSummary() }
            } message: {
                Text(actions.shareSummaryText)
            }
            .alert(
                actions.noteText ?? "",
                isPresented: Binding(get: { active && actions.noteText != nil }, set: { if !$0 { actions.dismissNote() } })
            ) {
                Button(W.OK) { actions.dismissNote() }
            }
    }
}

/// A title, a bar and Stop over the screen, while copies are made.
struct ProgressCard: View {
    let title: String
    let line: String
    /// Nil: how far it is cannot be told.
    let progress: Double?
    var onStop: (() -> Void)?

    var body: some View {
        ZStack {
            Color.black.opacity(0.35).ignoresSafeArea()
            VStack(alignment: .leading, spacing: 12) {
                Text(title).font(.headline)
                Text(line).font(.subheadline).foregroundStyle(.secondary)
                if let progress {
                    ProgressView(value: progress).tint(Palette.ember)
                } else {
                    ProgressView()
                }
                if let onStop {
                    HStack {
                        Spacer()
                        Button(W.STOP, action: onStop).buttonStyle(.glass)
                    }
                }
            }
            .padding(20)
            .frame(maxWidth: 340)
            .glassEffect(.regular, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
            .padding(24)
        }
        .accessibilityElement(children: .contain)
    }
}

/// An import's progress, then once its summary.
struct AddingCard: View {
    let adding: IosFileAdding
    let watch: KotlinWatch

    var body: some View {
        let _ = watch.tick
        if let line = adding.line {
            VStack(alignment: .leading, spacing: 8) {
                HStack(alignment: .firstTextBaseline) {
                    Text(line).font(.subheadline.weight(.medium))
                    Spacer()
                    if adding.running {
                        Button(W.STOP) { adding.stop() }.font(.subheadline)
                    } else {
                        Button(W.OK) { adding.dismiss() }.font(.subheadline.weight(.semibold))
                    }
                }
                .buttonStyle(.borderless)
                if adding.running { ProgressView(value: adding.progress).tint(Palette.ember) }
            }
            .padding(14)
            .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
    }
}

/// After an import from Files: "Delete the originals?" Nothing is deleted without the tap on Delete Originals; the other
/// two answers keep them all. Any that could not be deleted are named.
struct OriginalsQuestion: ViewModifier {
    let adding: IosFileAdding
    let watch: KotlinWatch

    func body(content: Content) -> some View {
        let _ = watch.tick
        content
            .onChange(of: adding.running) { was, now in
                if was && !now { adding.ended() }
            }
            .alert(
                T.DELETE_ORIGINALS,
                // Only its buttons close it, and each of them answers; so the order they and this flag come in cannot matter.
                isPresented: Binding(get: { adding.asksAboutOriginals }, set: { _ in })
            ) {
                Button(T.DELETE_ORIGINALS_BUTTON, role: .destructive) { adding.deleteOriginals() }
                Button(T.KEEP_ORIGINALS, role: .cancel) { adding.keepOriginals() }
                Button(T.NEVER_ASK) { adding.neverAskAboutOriginals() }
            } message: {
                Text(T.DELETE_ORIGINALS_LINE + "\n" + T.NEVER_ASK_LINE)
            }
            .alert(
                adding.notDeleted ?? "",
                isPresented: Binding(get: { adding.notDeleted != nil }, set: { if !$0 { adding.dismissNotDeleted() } })
            ) {
                Button(W.OK) { adding.dismissNotDeleted() }
            }
    }
}

/// Auto-delete's choices for one item, as a submenu; the timer set now is its subtitle.
struct AutoDeleteMenu: View {
    let actions: IosItemActions
    let key: String
    let onPickDate: () -> Void

    var body: some View {
        Menu {
            if let warning = actions.timerWarning(key: key) { Section(warning) { choices } } else { choices }
        } label: {
            Label {
                Text(W.AUTO_DELETE)
                if let line = actions.timerText(key: key) { Text(line) }
            } icon: {
                Image(systemName: "timer")
            }
        }
    }

    @ViewBuilder
    private var choices: some View {
        ForEach(Array(actions.timerChoices.enumerated()), id: \.offset) { i, choice in
            Button(choice) { actions.setTimer(key: key, index: Int32(i)) }
        }
        Button(W.PICK_A_DATE, action: onPickDate)
        if actions.hasTimer(key: key) {
            Button(W.REMOVE_TIMER, role: .destructive) { actions.removeTimer(key: key) }
        }
    }
}

/// A question with one line to type: a new name. `submit` gives back why it cannot be used, or nil.
struct NamePrompt: Identifiable {
    let id = UUID()
    let title: String
    let placeholder: String
    let start: String
    let button: String
    var line: String?
    let submit: (String) -> String?
    /// What has been typed, so a question asked again from elsewhere (the reader moved at a fold) has it still.
    let typed = TypedName()
}

final class TypedName {
    var text: String?
}

struct NamePromptAlert: ViewModifier {
    @Binding var prompt: NamePrompt?
    @State private var text = ""

    func body(content: Content) -> some View {
        content
            .alert(
                prompt?.title ?? "",
                isPresented: Binding(get: { prompt != nil }, set: { if !$0 { prompt = nil } }),
                presenting: prompt
            ) { shown in
                TextField(shown.placeholder, text: $text)
                    .autocorrectionDisabled()
                    .writingToolsBehavior(.disabled)
                Button(shown.button) {
                    let problem = shown.submit(text)
                    prompt = nil
                    guard let problem else { return }
                    let again = NamePrompt(
                        title: shown.title, placeholder: shown.placeholder, start: text, button: shown.button, line: problem, submit: shown.submit
                    )
                    // Shown again with the reason, after this alert has gone.
                    Task { @MainActor in
                        try? await Task.sleep(for: .milliseconds(350))
                        prompt = again
                    }
                }
                Button(W.CANCEL, role: .cancel) { prompt = nil }
            } message: { shown in
                if let line = shown.line { Text(line) }
            }
            .onChange(of: text) { _, now in prompt?.typed.text = now }
            .onChange(of: prompt?.id, initial: true) { _, now in
                if now != nil { text = prompt?.typed.text ?? prompt?.start ?? "" }
            }
    }
}

/// Details: the owner's note, then the facts, then the timer. The note is typed into Kotlin's `TypedDetails` too, so any
/// lock saves it first; what changed is otherwise saved when the sheet closes.
struct DetailsSheet: View {
    let title: String
    let facts: [IosFact]
    let timer: String?
    /// The tab's own; nil once the vault is locked or the item is gone.
    let open: () -> TypedDetails?
    /// The note as typed, held by whoever asked, so a sheet made anew (the reader moved at a fold) has it still.
    var typed: TypedName? = nil
    @Environment(\.dismiss) private var dismiss
    @State private var note = ""
    @State private var held: TypedDetails?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField(W.ADD_A_NOTE, text: $note, axis: .vertical).lineLimit(1...8)
                }
                Section {
                    LabeledContent(W.NAME, value: title)
                    ForEach(Array(facts.enumerated()), id: \.offset) { _, fact in
                        LabeledContent(fact.label, value: fact.value)
                    }
                }
                if let timer {
                    Section(W.AUTO_DELETE) { Text(timer) }
                }
            }
            .autocorrectionDisabled()
            .writingToolsBehavior(.disabled)
            .privacySensitive()
            .navigationTitle(T.DETAILS)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button(W.DONE) { dismiss() } }
            }
        }
        .presentationDetents([.medium, .large])
        .onAppear {
            guard held == nil, let details = open() else { return }
            let start = details.note
            note = typed?.text ?? start
            details.onForgotten = {
                // Inside the lock: no text stays here either.
                typed?.text = nil
                note = ""
            }
            held = details
        }
        .onChange(of: note) { _, now in
            guard let held else { return }
            typed?.text = now
            held.typed(note: now)
        }
        .onDisappear {
            held?.typed(note: note)
            held?.close()
            held = nil
        }
    }
}

/// Lock, alone top right; held down it offers lockdown, as on Photos.
struct LockButton: View {
    let gallery: IosGallery

    var body: some View {
        Menu {
            Button("Lockdown", systemImage: "lock.trianglebadge.exclamationmark") { gallery.lockdown() }
        } label: {
            Label(W.LOCK, systemImage: "lock.fill")
        } primaryAction: {
            gallery.lockNow()
        }
    }
}

/// The key of the item a sheet is about.
struct KeyTarget: Identifiable {
    let key: String
    /// What has been typed in the sheet about it.
    let typed = TypedName()
    var id: String { key }
}
