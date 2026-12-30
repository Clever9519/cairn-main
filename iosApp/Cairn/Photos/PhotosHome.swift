import Shared
import SwiftUI
import UIKit

/*
 * P33.10: the Photos tab in SwiftUI, on the shared `GalleryModel` (through `IosPhotosTab`), as the approved board
 * (docs/design/ios/board-1-*.jpg). P33.12: Audio, Files and Notes too. Apple's own tab bar holds the four tabs and Search; which
 * tab is up is the shared navigation's, and Search is this view's own. Its fifth place, Vault, is a sheet over them since 2026-12-29 (`VaultSheet`), opened
 * by the three lines at the top left (`MenuButton`). The lock cover is its own
 * window above everything (IosStartup.attach), so a lock needs nothing from here: the navigation leaves Home, this view
 * goes, and its models close.
 */

/// The words of these screens (shared `GalleryWords`, D13 title case on buttons).
nonisolated(unsafe) let W = GalleryWords.shared

/// One open Photos session and its watch, for as long as the tab is on screen.
@MainActor
@Observable
final class PhotosBox {
    let tab: IosPhotosTab
    let watch: KotlinWatch
    /// Corrections over the grid and an open album, the tab's own: closed here, so that a lock ends the watch also while a
    /// photo or a sheet is up over the screens.
    let fix: SessionBox<IosCorrections>?

    init(_ tab: IosPhotosTab) {
        self.tab = tab
        watch = KotlinWatch { tab.watched() }
        if let made = tab.openCorrections() {
            fix = SessionBox(made, read: { made.watched() }, close: {})
        } else {
            fix = nil
        }
    }

    func close() {
        watch.close()
        fix?.close()
        tab.close()
    }
}

/// Search's place in the tab bar; the shared navigation counts to 4 (Vault).
private let searchTab = 5

/// The search button of an open album: the one search page, held to that album.
struct SearchAlbum {
    let open: @MainActor () -> Void

    init(_ open: @escaping @MainActor () -> Void) {
        self.open = open
    }
}

extension EnvironmentValues {
    @Entry var searchAlbum: SearchAlbum? = nil
}

struct PhotosHome: View {
    let gallery: IosGallery
    let watch: KotlinWatch
    @State private var box: PhotosBox?
    @State private var audio: SessionBox<IosAudioTab>?
    @State private var files: SessionBox<IosFilesTab>?
    @State private var notes: SessionBox<IosNotesTab>?
    @State private var vault: SessionBox<IosVaultTab>?
    /// The Search tab's session, kept while another tab is up.
    @State private var search: SessionBox<IosSearchTab>?
    /// Its parts' watches, made and closed with it.
    @State private var searchParts: SearchParts?
    /// The tab under the Vault sheet, and the one it returns to.
    @State private var lastTab = 0
    /// The tab the three lines were tapped on: closing the sheet returns there, also after a page of it was on Photos.
    @State private var menuTab: Int?
    /// The sheet's open pages. Kept while one of them shows a person or a category on Photos, so Back finds it again.
    @State private var vaultPath: [VaultPage] = []
    /// Search is up, over the tab the shared navigation is on. It ends when something it opened goes on to a tab.
    @State private var searching = false
    /// The Vault sheet is being put away, so the tab that comes back is no answer to Search.
    @State private var closingVault = false
    @Environment(\.horizontalSizeClass) private var widthClass

    /// The Vault page is up: the shared navigation's fifth tab, drawn as a sheet.
    private var vaultUp: Bool { gallery.tabIndex == 4 }

    private var shownTab: Int { vaultUp ? (menuTab ?? lastTab) : Int(gallery.tabIndex) }

    var body: some View {
        let _ = watch.tick
        let _ = search?.watch.tick
        following(tabs)
    }

    // In two parts, so the compiler gets through each.

    /// The tab bar, its search tab and the Vault sheet over them.
    private var tabs: some View {
        TabView(selection: Binding(get: { searching ? searchTab : shownTab }, set: { choose($0) })) {
            Tab(W.PHOTOS, systemImage: "photo.on.rectangle", value: 0) {
                if let box { PhotosStack(gallery: gallery, tab: box.tab, watch: box.watch, fix: box.fix) } else { Color.clear }
            }
            Tab(T.AUDIO, systemImage: "waveform", value: 1) {
                if let audio { AudioScreen(gallery: gallery, box: audio) } else { Color.clear }
            }
            Tab(T.FILES, systemImage: "folder", value: 2) {
                if let files { FilesHome(gallery: gallery, box: files) } else { Color.clear }
            }
            Tab(T.NOTES, systemImage: "note.text", value: 3) {
                if let notes { NotesScreen(gallery: gallery, box: notes) } else { Color.clear }
            }
            Tab(value: searchTab, role: .search) {
                searchContent
            }
        }
        .sheet(isPresented: Binding(get: { vaultUp }, set: { if !$0 { closeVault() } })) {
            Group {
                if let vault {
                    VaultScreen(
                        gallery: gallery, box: vault, asksForLockPage: gallery.asksForLockPage,
                        asksForBackupPage: gallery.asksForBackupPage, asksForWordsPage: gallery.asksForWordsPage,
                        asksForSmartPage: gallery.asksForSmartPage, roomy: widthClass == .regular, path: $vaultPath, onClose: { closeVault() }
                    )
                } else {
                    Color.clear
                }
            }
            .modifier(VaultSheet())
            .modifier(HomeAlerts(gallery: gallery, watch: watch, active: vaultUp))
        }
        .environment(\.openVault, OpenVault {
            menuTab = lastTab
            vaultPath = []
            gallery.openTab(index: 4)
        })
        .environment(\.searchAlbum, SearchAlbum { searchInAlbum() })
    }

    /// What it follows from elsewhere, what is let go and what is said.
    private func following(_ content: some View) -> some View {
        content
        .onChange(of: gallery.tabIndex, initial: true) { _, now in
            if now < 4 {
                lastTab = Int(now)
                if !closingVault { searching = false }
                closingVault = false
            }
            show(Int(now))
        }
        // P33.11: the camera, or a photo opened from it, has gone: what it took or deleted shows at once.
        .onChange(of: gallery.cameraKey) { _, _ in show(Int(gallery.tabIndex)) }
        .onChange(of: gallery.cameraPhotoKey) { _, _ in show(Int(gallery.tabIndex)) }
        .onChange(of: watch.tick) { _, _ in importIfAsked() }
        // A person's or a category's album opened from Search has been left: Search comes back up as it was.
        .onChange(of: search?.session.returns ?? 0) { old, now in
            if now > old { searching = true }
        }
        // An album opens in Photos from Search: Search steps aside. The tab under it may be Photos already, so no change of
        // tab says it.
        .onChange(of: search?.session.leaves ?? 0) { old, now in
            if now > old { searching = false }
        }
        .onDisappear {
            box?.close()
            audio?.close()
            files?.close()
            notes?.close()
            vault?.close()
            searchParts?.close()
            search?.close()
            searchParts = nil
            search = nil
            box = nil
            audio = nil
            files = nil
            notes = nil
            vault = nil
            SmartDoor.forget()
        }
        // Said by the page on top: the tabs, or the Vault sheet over them.
        .modifier(HomeAlerts(gallery: gallery, watch: watch, active: !vaultUp))
        .alert(
            "A photo was not added",
            isPresented: Binding(get: { gallery.importTrouble != nil }, set: { if !$0 { gallery.dismissImportTrouble() } })
        ) {
            Button(W.OK) { gallery.dismissImportTrouble() }
        } message: {
            Text("Test build. Please send this: \(gallery.importTrouble ?? "")")
        }
    }

    /// Back to the tab under the sheet. Nothing if a page of it has gone on to another tab itself.
    private func closeVault() {
        guard vaultUp else { return }
        let back: Int = menuTab ?? lastTab
        closingVault = true
        menuTab = nil
        vaultPath = []
        gallery.openTab(index: Int32(back))
    }

    /// A tap in the tab bar.
    private func choose(_ tab: Int) {
        searching = tab == searchTab
        menuTab = nil
        if !searching { gallery.openTab(index: Int32(tab)) }
    }

    /// Tab [index] is up: its models are made the first time and kept while this view is, so an import goes on behind
    /// another tab; after that its lists are read again, since another tab may have added or deleted something.
    private func show(_ index: Int) {
        switch index {
        case 0:
            if let box { box.tab.refresh() } else if let tab = gallery.openPhotos() { box = PhotosBox(tab) }
            importIfAsked()
        case 1:
            if let audio {
                audio.session.refresh()
            } else if let tab = gallery.openAudio() {
                audio = SessionBox(tab, read: { tab.watched() }, close: { tab.close() })
            }
        case 2:
            if let files {
                files.session.refresh()
            } else if let tab = gallery.openFiles() {
                files = SessionBox(tab, read: { tab.watched() }, close: { tab.close() })
            }
        case 3:
            if let notes {
                notes.session.refresh()
            } else if let tab = gallery.openNotes() {
                notes = SessionBox(tab, read: { tab.watched() }, close: { tab.close() })
            }
        case 4:
            if let vault {
                vault.session.refresh()
            } else if let tab = gallery.openVaultTab() {
                vault = SessionBox(tab, read: { tab.watched() }, close: { tab.close() })
            }
        default: break
        }
    }

    /// The Search tab's page (`Tab(role: .search)`), its session made the first time and kept like the other tabs'.
    private var searchContent: some View {
        Group {
            if let search, let searchParts {
                SearchPage(gallery: gallery, box: search, parts: searchParts)
            } else {
                Color.clear
            }
        }
        .onAppear { _ = openSearch() }
    }

    private func openSearch() -> SessionBox<IosSearchTab>? {
        if let search { return search }
        guard let made = IosSearchTab.companion.open(gallery: gallery) else { return nil }
        let opened = SessionBox(made, read: { made.watched() }, close: { made.close() })
        search = opened
        searchParts = SearchParts(made)
        return opened
    }

    /// From the open album's search button: Search comes up from the start, held to that album, person or category.
    private func searchInAlbum() {
        guard let box, let search = openSearch() else { return }
        search.session.holdTo(photos: box.tab)
        choose(searchTab)
    }

    private func importIfAsked() {
        guard gallery.tabIndex == 0, let box, gallery.takeImportRequest() else { return }
        box.tab.importPhotos()
    }
}

/// What the app says once over whatever is up. An alert under a sheet would wait for the sheet to go, so both have these.
private struct HomeAlerts: ViewModifier {
    let gallery: IosGallery
    let watch: KotlinWatch
    let active: Bool

    func body(content: Content) -> some View {
        // Its own reading: nothing it holds looks different when a note comes in.
        let _ = watch.tick
        content
            // What a lock or the first camera left to say, once (Android's notice over the tabs).
            .alert(
                gallery.notice ?? "",
                isPresented: Binding(get: { active && gallery.notice != nil }, set: { if !$0, active { gallery.dismissNotice() } })
            ) {
                Button(W.OK) { gallery.dismissNotice() }
            }
            // Rule 4 on iPhone: after a screenshot of vault content, the note says once where the picture went.
            .alert(
                gallery.screenshotNote ?? "",
                isPresented: Binding(get: { active && gallery.screenshotNote != nil }, set: { if !$0, active { gallery.dismissScreenshotNote() } })
            ) {
                Button(W.OK) { gallery.dismissScreenshotNote() }
            }
            // P15.3: once, after a lockdown and the next PIN unlock. Either button answers it; nothing else does.
            .alert(V.FACE_ID_BACK_TITLE, isPresented: Binding(get: { active && gallery.faceIdBackDue }, set: { _ in })) {
                Button(V.FACE_ID_BACK_YES) { gallery.turnFaceIdBackOn() }
                Button(V.FACE_ID_BACK_NO, role: .cancel) { gallery.declineFaceIdBack() }
            } message: {
                Text(V.FACE_ID_BACK_BODY)
            }
    }
}

/// The Photos tab's navigation: the grid, an album pushed over it, Recently Deleted, and the viewer over all of them.
private struct PhotosStack: View {
    let gallery: IosGallery
    let tab: IosPhotosTab
    let watch: KotlinWatch
    let fix: SessionBox<IosCorrections>?
    @State private var showDeleted = false

    var body: some View {
        let _ = watch.tick
        NavigationStack {
            PhotosScreen(gallery: gallery, tab: tab, watch: watch, fix: fix, inAlbum: false, onDeleted: { showDeleted = true })
                .navigationDestination(
                    isPresented: Binding(get: { tab.inAlbum }, set: { if !$0 { tab.closeAlbum() } })
                ) {
                    PhotosScreen(gallery: gallery, tab: tab, watch: watch, fix: fix, inAlbum: true, onDeleted: { showDeleted = true })
                }
                .navigationDestination(isPresented: $showDeleted) {
                    DeletedScreen(gallery: gallery, open: { tab.openDeleted() }, onGone: { tab.refresh() })
                }
        }
    }
}

/// A thumbnail for a tile or an album cover, loaded through Kotlin and let go when the view goes.
@MainActor
@Observable
final class ThumbLoader {
    var image: UIImage?
    @ObservationIgnored private var cancel: IosCancel?
    @ObservationIgnored private var loadedKey: String?

    func load(_ key: String, _ start: (@escaping (UIImage?) -> Void) -> IosCancel) {
        if loadedKey == key, cancel != nil { return }
        stop()
        loadedKey = key
        cancel = start { [weak self] picture in
            // Kotlin calls this on the main thread.
            MainActor.assumeIsolated { self?.image = picture }
        }
    }

    func stop() {
        cancel?.cancel()
        cancel = nil
        loadedKey = nil
        image = nil
    }
}

/// A square picture that fills its frame, or a quiet placeholder until it arrives.
struct ThumbView: View {
    let key: String
    let start: (String, @escaping (UIImage?) -> Void) -> IosCancel
    @State private var loader = ThumbLoader()

    var body: some View {
        Color(.secondarySystemFill)
            .overlay {
                if let image = loader.image {
                    Image(uiImage: image).resizable().scaledToFill()
                }
            }
            .clipped()
            .onAppear { loader.load(key) { done in start(key, done) } }
            .onChange(of: key) { _, now in loader.load(now) { done in start(now, done) } }
            .onDisappear { loader.stop() }
    }
}

/// P33.22: the cat on an empty page: 140 points, 100 on a short phone, none at accessibility text sizes.
struct EmptyCat: View {
    let mood: CatMood
    @Environment(\.dynamicTypeSize) private var textSize

    var body: some View {
        if !textSize.isAccessibilitySize {
            let side: CGFloat = shortScreen ? 100 : 140
            MoodCat(mood: mood).frame(width: side, height: side)
        }
    }

    private var shortScreen: Bool {
        let scenes = UIApplication.shared.connectedScenes
        let height = scenes.compactMap { ($0 as? UIWindowScene)?.screen.bounds.height }.first
        return (height ?? 800) < 700
    }
}

/// An empty page: the cat, a title, a line and at most one button.
struct EmptyMessage: View {
    let title: String
    var line: String? = nil
    let mood: CatMood
    var button: String? = nil
    var action: () -> Void = {}

    var body: some View {
        VStack(spacing: 12) {
            EmptyCat(mood: mood)
            Text(title).font(.title3.weight(.semibold)).multilineTextAlignment(.center)
            if let line {
                Text(line).font(.subheadline).foregroundStyle(Palette.muted).multilineTextAlignment(.center)
            }
            if let button {
                MainButton(title: button, action: action).frame(maxWidth: 320).padding(.top, 6)
            }
        }
        .padding(.horizontal, 32)
        .padding(.vertical, 40)
        .frame(maxWidth: .infinity)
    }
}
