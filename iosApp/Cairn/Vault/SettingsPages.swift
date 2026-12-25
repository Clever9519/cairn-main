import Shared
import SwiftUI

/*
 * P33.13: the Vault tab's plain pages: Unlock and Lock, Decoy and Duress, and About Security. A
 * switch is saved as it is tapped; one that could not be saved goes back and says so (`VaultScreen`'s alert).
 */

struct LockPage: View {
    let gallery: IosGallery
    let box: SessionBox<IosVaultTab>
    @State private var askErase = false

    private var tab: IosVaultTab { box.session }

    /// Build 24 (Owner: the options were scattered): Apple's Settings rule (apple-design-skill, lists-and-tables.md):
    /// what explains a row sits on that row, as its second line. Footers only for what covers a whole group. Every word
    /// the page said before is still said, under the row it is about.
    var body: some View {
        let _ = box.watch.tick
        List {
            Section {
                NavigationLink(value: VaultPage.changeSecret) {
                    TwoLines(title: V.changeRow(pattern: tab.pattern), line: V.changeNote(pattern: tab.pattern))
                }
                if tab.faceIdShown {
                    Toggle(isOn: Binding(get: { tab.faceIdOn }, set: { tab.changeFaceId(on: $0) })) {
                        TwoLines(title: tab.faceIdName, line: V.FACE_ID_DETAIL)
                    }
                    .disabled(tab.faceIdBusy)
                    if let problem = tab.faceIdProblem { Text(problem).font(.subheadline).foregroundStyle(Palette.rose) }
                    if let note = tab.faceIdNote { Text(note).font(.subheadline).foregroundStyle(Palette.muted) }
                }
                if tab.pattern {
                    Toggle(isOn: Binding(get: { tab.showsTrail }, set: { tab.changeShowsTrail(on: $0) })) {
                        TwoLines(title: V.TRAIL, line: V.TRAIL_DETAIL)
                    }
                } else {
                    Toggle(isOn: Binding(get: { tab.shuffles }, set: { tab.changeShuffles(on: $0) })) {
                        TwoLines(title: V.SHUFFLE, line: V.SHUFFLE_DETAIL)
                    }
                }
            } header: {
                Text(V.UNLOCKING)
            }
            Section {
                Picker(selection: Binding(get: { Int(tab.idleMinutes) }, set: { tab.changeIdleMinutes(minutes: Int32($0)) })) {
                    ForEach(tab.idleChoices.map { Int($0.intValue) }, id: \.self) { minutes in
                        Text(V.minutes(n: Int32(minutes))).tag(minutes)
                    }
                } label: {
                    TwoLines(title: V.LOCK_AFTER, line: V.LOCK_AFTER_NOTE)
                }
                Toggle(isOn: Binding(get: { tab.shakeLocks }, set: { tab.changeShakeLocks(on: $0) })) {
                    TwoLines(title: V.SHAKE, line: V.SHAKE_DETAIL)
                }
            } header: {
                Text(V.LOCKING)
            } footer: {
                // A tip that is about the whole phone, not one row here: it stays a footer.
                Label(V.LOCKDOWN_TIP, systemImage: "lock.trianglebadge.exclamationmark")
            }
            Section(V.GUESSES) {
                // Off at once; on only after its warning.
                Toggle(isOn: Binding(get: { tab.erases }, set: { if $0 { askErase = true } else { tab.changeErases(on: false) } })) {
                    TwoLines(title: V.ERASE, line: V.ERASE_DETAIL)
                }
            }
        }
        .tint(Palette.switchOn)
        .modifier(VaultPageBars(title: V.LOCK, gallery: gallery))
        .alert(V.ERASE_TITLE, isPresented: $askErase) {
            Button(V.TURN_ON, role: .destructive) { tab.changeErases(on: true) }
            Button(V.CANCEL, role: .cancel) {}
        } message: {
            Text(V.ERASE_BODY)
        }
    }
}

/// The decoy and the duress PIN: each row says only what this vault knows of its own.
struct PrivacyPage: View {
    let gallery: IosGallery
    let box: SessionBox<IosVaultTab>

    private var tab: IosVaultTab { box.session }

    var body: some View {
        let _ = box.watch.tick
        List {
            Section {
                row(V.DECOY_ROW, line: tab.decoyDetail, page: decoyPage)
                row(V.duressRow(kind: tab.kind), line: tab.duressDetail, page: duressPage)
            }
        }
        .modifier(VaultPageBars(title: V.PRIVACY, gallery: gallery))
    }

    private var decoyPage: VaultPage? {
        switch tab.decoyOpens {
        case "setup": .decoySetup
        case "manage": .decoy
        case "find": .decoyFind
        default: nil
        }
    }

    private var duressPage: VaultPage? {
        switch tab.duressOpens {
        case "setup": .duressSetup
        case "manage": .duress
        default: nil
        }
    }

    @ViewBuilder private func row(_ title: String, line: String, page: VaultPage?) -> some View {
        if let page {
            NavigationLink(value: page) { TwoLines(title: title, line: line) }
        } else {
            TwoLines(title: title, line: line)
        }
    }
}

/// This vault's decoy: what it is for, and deleting it (asked first).
struct DecoyPage: View {
    let gallery: IosGallery
    let box: SessionBox<IosVaultTab>
    let onDone: () -> Void
    @State private var askDelete = false

    private var tab: IosVaultTab { box.session }

    var body: some View {
        let _ = box.watch.tick
        List {
            Section {
                TwoLines(title: V.DECOY_IS_ON, line: V.DECOY_IS_ON_DETAIL)
            } footer: {
                VStack(alignment: .leading, spacing: 8) {
                    Text(V.DECOY_LEAD)
                    if let note = tab.decoyFaceIdNote { Text(note) }
                }
            }
            Section {
                Button(role: .destructive) { askDelete = true } label: {
                    HStack {
                        Text(tab.working ? V.DECOY_DELETING : V.DECOY_DELETE)
                        Spacer()
                        if tab.working { ProgressView() }
                    }
                }
                .disabled(tab.working)
            } footer: {
                Text(V.decoyDeleteDetail(duressOn: tab.duressOn, kind: tab.kind))
            }
        }
        .navigationBarBackButtonHidden(tab.working)
        .modifier(VaultPageBars(title: V.DECOY_ROW, gallery: gallery))
        .alert(V.DECOY_DELETE_TITLE, isPresented: $askDelete) {
            Button(V.DELETE, role: .destructive) { tab.deleteDecoy { onDone() } }
            Button(V.CANCEL, role: .cancel) {}
        } message: {
            Text(V.decoyDeleteBody(duressOn: tab.duressOn, kind: tab.kind))
        }
        .alert(V.DECOY_DELETE_FAILED, isPresented: Binding(get: { tab.failed }, set: { if !$0 { tab.dismissFailed() } })) {
            Button(W.OK) { tab.dismissFailed() }
        }
    }
}

/// The duress PIN while it is on: what it does, Change, and Remove (asked first).
struct DuressPage: View {
    let gallery: IosGallery
    let box: SessionBox<IosVaultTab>
    let onDone: () -> Void
    @State private var askRemove = false

    private var tab: IosVaultTab { box.session }

    var body: some View {
        let _ = box.watch.tick
        List {
            Section {
                TwoLines(title: V.duressIsOn(kind: tab.kind), line: V.DURESS_IS_ON_DETAIL)
            } footer: {
                Text(V.DURESS_LEAD)
            }
            Section {
                NavigationLink(value: VaultPage.duressSetup) { Text(V.duressChange(kind: tab.kind)) }
                    .disabled(tab.working)
                Button(role: .destructive) { askRemove = true } label: {
                    HStack {
                        Text(tab.working ? V.duressRemoving(kind: tab.kind) : V.duressRemove(kind: tab.kind))
                        Spacer()
                        if tab.working { ProgressView() }
                    }
                }
                .disabled(tab.working)
            } footer: {
                Text(V.DURESS_REMOVE_DETAIL)
            }
        }
        .navigationBarBackButtonHidden(tab.working)
        .modifier(VaultPageBars(title: V.duressRow(kind: tab.kind), gallery: gallery))
        .alert(V.duressRemoveTitle(kind: tab.kind), isPresented: $askRemove) {
            Button(V.REMOVE, role: .destructive) { tab.removeDuress { onDone() } }
            Button(V.CANCEL, role: .cancel) {}
        } message: {
            Text(V.DURESS_REMOVE_BODY)
        }
        .alert(V.duressRemoveFailed(kind: tab.kind), isPresented: Binding(get: { tab.failed }, set: { if !$0 { tab.dismissFailed() } })) {
            Button(W.OK) { tab.dismissFailed() }
        }
    }
}

struct AboutPage: View {
    let gallery: IosGallery
    let box: SessionBox<IosVaultTab>

    var body: some View {
        let _ = box.watch.tick
        List {
            Section { TwoLines(title: V.OFFLINE, line: V.OFFLINE_DETAIL) }
            Section {
                ForEach(Array(box.session.aboutFacts.enumerated()), id: \.offset) { _, fact in
                    VStack(alignment: .leading, spacing: 2) {
                        LabeledContent(fact.title, value: fact.value ?? "")
                        if let detail = fact.detail { Text(detail).font(.subheadline).foregroundStyle(Palette.muted) }
                    }
                    .accessibilityElement(children: .combine)
                }
            }
        }
        .modifier(VaultPageBars(title: V.ABOUT, gallery: gallery))
    }
}
