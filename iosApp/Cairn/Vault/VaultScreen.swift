import Shared
import SwiftUI

/*
 * P33.13: the Vault tab, on `IosVaultTab`, as the approved board (docs/design/ios/board-2-*.jpg): the status card with
 * its one button, then the rows. Each row pushes a page. The pages that take a PIN or show the words (`SecretPages`)
 * hide the bars and own their Back. The rows are the same in every vault: nothing says whether another one exists.
 */

/// The words of these screens (shared `VaultWords`).
nonisolated(unsafe) let V = VaultWords.shared

/// A page of the Vault tab.
enum VaultPage: Hashable {
    case backup, lock, privacy, storage, deleted, history, about
    case changeSecret, words, decoySetup, decoy, decoyFind, duressSetup, duress
}

struct VaultScreen: View {
    let gallery: IosGallery
    let box: SessionBox<IosVaultTab>
    /// "Turn On Face ID" after a restore asks for Unlock and Lock.
    let asksForLockPage: Bool
    /// The backup card on Photos asks for Backup and Recovery.
    let asksForBackupPage: Bool
    @State private var path: [VaultPage] = []

    private var tab: IosVaultTab { box.session }

    var body: some View {
        let _ = box.watch.tick
        NavigationStack(path: $path) {
            home.navigationDestination(for: VaultPage.self) { page in
                destination(page)
            }
        }
        .onChange(of: asksForLockPage, initial: true) { _, asks in
            guard asks else { return }
            path = [.lock]
            gallery.groupOpened()
        }
        .onChange(of: asksForBackupPage, initial: true) { _, asks in
            guard asks else { return }
            path = [.backup]
            gallery.groupOpened()
        }
        // A page that closed may have changed what a row says.
        .onChange(of: path) { old, new in if new.count < old.count { tab.refresh() } }
        .alert(V.NOT_SAVED_TITLE, isPresented: Binding(get: { tab.notSaved }, set: { if !$0 { tab.dismissNotSaved() } })) {
            Button(W.OK) { tab.dismissNotSaved() }
        } message: {
            Text(V.NOT_SAVED_BODY)
        }
        .alert(
            tab.decoyNotice ?? "",
            isPresented: Binding(get: { tab.decoyNotice != nil }, set: { if !$0 { tab.dismissDecoyNotice() } })
        ) {
            Button(W.OK) { tab.dismissDecoyNotice() }
        }
    }

    private var home: some View {
        List {
            Section { statusCard }
            Section {
                VaultRow(title: V.BACKUP, symbol: "externaldrive.fill.badge.checkmark", value: tab.backupValue, page: .backup)
                VaultRow(title: V.LOCK, symbol: "lock.fill", value: tab.lockValue, page: .lock)
                VaultRow(title: V.PRIVACY, symbol: "theatermasks.fill", value: nil, page: .privacy)
            }
            Section {
                VaultRow(title: V.STORAGE, symbol: "internaldrive.fill", value: tab.storageValue, page: .storage)
                VaultRow(title: V.DELETED, symbol: "trash.fill", value: tab.deletedValue, page: .deleted)
                VaultRow(title: V.HISTORY, symbol: "clock.fill", value: tab.historyValue, page: .history)
                VaultRow(title: V.ABOUT, symbol: "checkmark.shield.fill", value: nil, page: .about)
            }
        }
        .modifier(BackupFollower(backup: tab.backup, always: false))
        .navigationTitle(V.TITLE)
        .toolbar { ToolbarItem(placement: .topBarTrailing) { LockButton(gallery: gallery) } }
    }

    private var statusCard: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .top, spacing: 12) {
                Image(systemName: tab.statusSealed ? "checkmark.shield.fill" : tab.statusWarns ? "exclamationmark.shield.fill" : "shield.lefthalf.filled")
                    .font(.title2)
                    .foregroundStyle(tab.statusSealed ? Palette.green : tab.statusWarns ? Palette.amberText : Palette.muted)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 3) {
                    Text(tab.statusTitle).font(.headline)
                    Text(tab.statusLine).font(.subheadline).foregroundStyle(Palette.muted)
                }
            }
            .accessibilityElement(children: .combine)
            if let button = tab.statusButton {
                MainButton(title: button) {
                    if tab.statusBacksUp { tab.backup.backUpNow() } else { path.append(tab.statusSavesWords ? .words : .backup) }
                }
            }
        }
        .padding(.vertical, 8)
    }

    @ViewBuilder private func destination(_ page: VaultPage) -> some View {
        switch page {
        case .backup: BackupPage(gallery: gallery, box: box)
        case .lock: LockPage(gallery: gallery, box: box)
        case .privacy: PrivacyPage(gallery: gallery, box: box)
        case .storage: StoragePage(gallery: gallery, box: box)
        case .deleted: DeletedScreen(gallery: gallery, open: { tab.openDeleted() }, onGone: { tab.refresh() })
        case .history: HistoryPage(gallery: gallery, box: box)
        case .about: AboutPage(gallery: gallery, box: box)
        case .changeSecret: ChangeSecretPage(tab: tab, onDone: { pop() })
        case .words: OwnWordsPage(tab: tab, onDone: { pop() })
        case .decoySetup: DecoySetupPage(tab: tab, onDone: { pop() })
        case .decoy: DecoyPage(gallery: gallery, box: box, onDone: { pop() })
        case .decoyFind: DecoyFindPage(tab: tab, onDone: { pop() })
        case .duressSetup: DuressSetupPage(tab: tab, onDone: { pop() })
        case .duress: DuressPage(gallery: gallery, box: box, onDone: { pop() })
        }
    }

    private func pop() {
        if !path.isEmpty { path.removeLast() }
    }
}

/// A row of the Vault tab: a quiet symbol, the name, a value, and the system's chevron.
struct VaultRow: View {
    let title: String
    let symbol: String
    let value: String?
    let page: VaultPage

    var body: some View {
        NavigationLink(value: page) {
            LabeledContent {
                Text(value ?? "")
            } label: {
                Label {
                    Text(title)
                } icon: {
                    Image(systemName: symbol).foregroundStyle(Palette.muted)
                }
            }
        }
    }
}

/// A row's name and the line under it.
struct TwoLines: View {
    let title: String
    let line: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title)
            if let line, !line.isEmpty { Text(line).font(.subheadline).foregroundStyle(Palette.muted) }
        }
    }
}

/// A symbol, a title and its facts: one row of an explainer.
struct PointRow: View {
    let point: VaultPoint

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 14) {
            Image(systemName: point.symbol).foregroundStyle(Palette.muted).frame(width: 26).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(point.title).font(.subheadline.weight(.semibold))
                if let detail = point.detail { Text(detail).font(.subheadline).foregroundStyle(Palette.muted) }
            }
            Spacer(minLength: 0)
        }
        .accessibilityElement(children: .combine)
    }
}

/// The title in the bar and Lock alone at its right end: every plain page of this tab.
struct VaultPageBars: ViewModifier {
    let title: String
    let gallery: IosGallery

    func body(content: Content) -> some View {
        content
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { LockButton(gallery: gallery) } }
    }
}
