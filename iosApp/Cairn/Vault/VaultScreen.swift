import Shared
import SwiftUI

/*
 * P33.13: the Vault page (a sheet over the tabs since 2026-12-29, `VaultSheet.swift`), on `IosVaultTab`, as the approved board (docs/design/ios/board-2-*.jpg): the status card with
 * its cat and one button (P33.22), then the rows. Each row pushes a page. The pages that take a PIN or show the words (`SecretPages`)
 * hide the bars and own their Back. The rows are the same in every vault: nothing says whether another one exists.
 */

/// The words of these screens (shared `VaultWords`).
nonisolated(unsafe) let V = VaultWords.shared

/// A page of the Vault tab.
enum VaultPage: Hashable {
    case backup, lock, privacy, storage, deleted, history, about, help
    case changeSecret, words, decoySetup, decoy, duressSetup, duress
    case smart, smartIntro, readNow, categories, people
    case smartDownloads, smartPlaces, smartFound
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
    /// A Smart Search shortcut asks for its page (2026-12-25).
    var asksForSmartPage: Bool = false
    /// The screen under the sheet has a regular width (iPhone Duo, open).
    let roomy: Bool
    /// The open pages; `PhotosHome` keeps them.
    @Binding var path: [VaultPage]
    let onClose: () -> Void
    /// The sheet's own width: two columns only when each is as wide as the narrowest iPhone.
    @State private var width: CGFloat = 0

    private var wide: Bool { roomy && width >= 2 * 320 }

    private var tab: IosVaultTab { box.session }

    /// Beside the rows a page can't hide the way out as it does alone: while it works, or a PIN or the words are on it, the
    /// rows and Close wait. Those pages have their own Back.
    private var held: Bool {
        guard wide, let last = path.last else { return false }
        let secret: [VaultPage] = [.changeSecret, .words, .decoySetup, .duressSetup]
        return tab.working || tab.backup.saving || secret.contains(last)
    }

    var body: some View {
        let _ = box.watch.tick
        VaultColumns(wide: wide) {
            home.environment(\.vaultRows, VaultRows(open: path.first, held: held, choose: { if !held { path = [$0] } }))
        } page: {
            NavigationStack(path: $path) {
                Group {
                    if wide { VaultNoPage() } else { home }
                }
                .navigationDestination(for: VaultPage.self) { page in
                    destination(page).environment(\.vaultPageAlone, wide && path.first == page)
                }
            }
        }
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
        // A swipe down closes the list, not a page someone is in the middle of.
        .interactiveDismissDisabled(!path.isEmpty)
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
        .onChange(of: asksForSmartPage, initial: true) { _, asks in
            guard asks else { return }
            path = [smartPage]
            gallery.groupOpened()
        }
        // A page that closed may have changed what a row says.
        .onChange(of: path) { old, new in if new.count < old.count { tab.refresh() } }
        .alert(V.NOT_SAVED_TITLE, isPresented: Binding(get: { tab.notSaved }, set: { if !$0 { tab.dismissNotSaved() } })) {
            Button(W.OK) { tab.dismissNotSaved() }
        } message: {
            Text(V.NOT_SAVED_BODY)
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
                VaultRow(title: S.TITLE, symbol: "sparkles", value: tab.smartValue, page: smartPage)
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
        .toolbar { ToolbarItem(placement: .topBarLeading) { Button(role: .close) { onClose() }.disabled(held) } }
        .toolbar { ToolbarItem(placement: .topBarTrailing) { LockButton(gallery: gallery) } }
    }

    /// The Backup page's ring in words, with the same cat.
    private var statusCard: some View {
        let card: IphoneBackupCard = tab.card
        return VStack(alignment: .leading, spacing: 14) {
            StatusWords(title: card.title, line: card.line, cat: card.cat)
            if let button = card.button {
                MainButton(title: button) { take(card.step) }.disabled(held)
            }
        }
        .padding(.vertical, 8)
    }

    private func take(_ step: IphoneBackupStep) {
        if step == IphoneBackupStep.backUp {
            tab.backup.runMain()
        } else if step == IphoneBackupStep.words {
            go(.words)
        } else if step == IphoneBackupStep.page {
            go(.backup)
        }
    }

    private func go(_ page: VaultPage) {
        if wide { path = [page] } else { path.append(page) }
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
        case .changeSecret: ChangeSecretPage(tab: tab, onDone: { pop(.changeSecret) })
        case .words: OwnWordsPage(tab: tab, onDone: { pop(.words) })
        case .decoySetup: DecoySetupPage(tab: tab, onDone: { pop(.decoySetup) })
        case .decoy: DecoyPage(gallery: gallery, box: box, onDone: { pop(.decoy) })
        case .duressSetup: DuressSetupPage(tab: tab, onDone: { pop(.duressSetup) })
        case .duress: DuressPage(gallery: gallery, box: box, onDone: { pop(.duress) })
        case .phones: PhonesPage(gallery: gallery, box: box)
        case .smart: SmartFeaturesPage(gallery: gallery, box: box)
        case .smartIntro: SmartIntroPage(gallery: gallery, box: box, onDone: { replace(.smartIntro, with: .smart) })
        case .readNow: ReadNowPage(box: box, onDone: { pop(.readNow) })
        case .categories: CategoriesPage(gallery: gallery, box: box)
        case .people: PeoplePage(gallery: gallery, box: box)
        case .smartDownloads: SmartDownloadsPage(gallery: gallery, box: box)
        case .smartPlaces: SmartPlacesPage(gallery: gallery, box: box)
        case .smartFound: SmartFoundPage(gallery: gallery, box: box)
        case .backupHelp: BackupHelpPage(gallery: gallery)
        }
    }

    /// Smart Search opens on its introduction while every feature is off (as Android).
    private var smartPage: VaultPage { tab.smartValue == V.ON ? .smart : .smartIntro }

    /// [done] is over: it goes, unless another page is open by now.
    private func replace(_ done: VaultPage, with page: VaultPage) {
        if path.last == done { path[path.count - 1] = page }
    }

    private func pop(_ done: VaultPage) {
        if path.last == done { path.removeLast() }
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

/// A row of the Vault page: a quiet symbol, the name, a value, and the system's chevron. Beside its page (`vaultRows`) it
/// is marked while that page is open.
struct VaultRow: View {
    let title: String
    let symbol: String
    let value: String?
    let page: VaultPage
    @Environment(\.vaultRows) private var rows

    var body: some View {
        if let rows {
            let open: Bool = rows.open == page
            Button { rows.choose(page) } label: { words.contentShape(.rect) }
                .buttonStyle(.plain)
                .disabled(rows.held)
                .listRowBackground(open ? Color(.systemFill) : nil)
                .accessibilityAddTraits(open ? .isSelected : [])
        } else {
            NavigationLink(value: page) { words }
        }
    }

    private var words: some View {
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
    /// The page works: no way back until it is done. Said here, since two calls of the same modifier may overrule each other.
    var holds: Bool = false
    @Environment(\.vaultPageAlone) private var alone

    func body(content: Content) -> some View {
        content
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .navigationBarBackButtonHidden(alone || holds)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { LockButton(gallery: gallery) } }
    }
}
