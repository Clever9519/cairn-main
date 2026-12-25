import Shared
import SwiftUI

/*
 * P33.13: the Vault tab, on `IosVaultTab`, as the approved board (docs/design/ios/board-2-*.jpg): the status card with
 * its cat and one button (P33.22), then the rows. Each row pushes a page. The pages that take a PIN or show the words (`SecretPages`)
 * hide the bars and own their Back. The rows are the same in every vault: nothing says whether another one exists.
 */

/// The words of these screens (shared `VaultWords`).
nonisolated(unsafe) let V = VaultWords.shared

/// A page of the Vault tab.
enum VaultPage: Hashable {
    case backup, lock, privacy, storage, deleted, history, about, help
    case changeSecret, words, decoySetup, decoy, decoyFind, duressSetup, duress
    case phones, backupHelp
}

struct VaultScreen: View {
    let gallery: IosGallery
    let box: SessionBox<IosVaultTab>
    /// "Turn On Face ID" after a restore asks for Unlock and Lock.
    let asksForLockPage: Bool
    /// The backup card on Photos asks for Backup and Recovery.
    let asksForBackupPage: Bool
    /// Get Started asks for the recovery words (P33.22).
    let asksForWordsPage: Bool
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
        .onChange(of: asksForWordsPage, initial: true) { _, asks in
            guard asks else { return }
            path = [.words]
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
                VaultRow(title: V.HELP, symbol: "envelope.fill", value: nil, page: .help)
            }
        }
        .modifier(BackupFollower(backup: tab.backup, always: false))
        .navigationTitle(V.TITLE)
        .toolbar { ToolbarItem(placement: .topBarTrailing) { LockButton(gallery: gallery) } }
    }

    /// The Backup page's ring in words, with the same cat.
    private var statusCard: some View {
        let card: IphoneBackupCard = tab.card
        return VStack(alignment: .leading, spacing: 14) {
            StatusWords(title: card.title, line: card.line, cat: card.cat)
            if let button = card.button {
                MainButton(title: button) { take(card.step) }
            }
        }
        .padding(.vertical, 8)
    }

    private func take(_ step: IphoneBackupStep) {
        if step == IphoneBackupStep.backUp {
            tab.backup.runMain()
        } else if step == IphoneBackupStep.words {
            path.append(.words)
        } else if step == IphoneBackupStep.page {
            path.append(.backup)
        }
    }

    @ViewBuilder private func destination(_ page: VaultPage) -> some View {
        switch page {
        case .backup: BackupPage(gallery: gallery, box: box, onWords: { path.append(.words) })
        case .lock: LockPage(gallery: gallery, box: box)
        case .privacy: PrivacyPage(gallery: gallery, box: box)
        case .storage: StoragePage(gallery: gallery, box: box)
        case .deleted: DeletedScreen(gallery: gallery, open: { tab.openDeleted() }, onGone: { tab.refresh() })
        case .history: HistoryPage(gallery: gallery, box: box)
        case .about: AboutPage(gallery: gallery, box: box)
        case .help: HelpPage(gallery: gallery, box: box)
        case .changeSecret: ChangeSecretPage(tab: tab, onDone: { pop() })
        case .words: OwnWordsPage(tab: tab, onDone: { pop() })
        case .decoySetup: DecoySetupPage(tab: tab, onDone: { pop() })
        case .decoy: DecoyPage(gallery: gallery, box: box, onDone: { pop() })
        case .decoyFind: DecoyFindPage(tab: tab, onDone: { pop() })
        case .duressSetup: DuressSetupPage(tab: tab, onDone: { pop() })
        case .duress: DuressPage(gallery: gallery, box: box, onDone: { pop() })
        case .phones: PhonesPage(gallery: gallery, box: box)
        case .backupHelp: BackupHelpPage(gallery: gallery)
        }
    }

    private func pop() {
        if !path.isEmpty { path.removeLast() }
    }
}

/// The cat beside the card's title and line; above them at accessibility text sizes.
private struct StatusWords: View {
    let title: String
    let line: String
    let cat: CatMood

    @Environment(\.dynamicTypeSize) private var textSize

    var body: some View {
        let layout = textSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 12))
            : AnyLayout(HStackLayout(alignment: .top, spacing: 14))
        layout {
            MoodCat(mood: cat).frame(width: 80, height: 80)
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.headline)
                if !line.isEmpty { Text(line).font(.subheadline).foregroundStyle(Palette.muted) }
            }
            .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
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
