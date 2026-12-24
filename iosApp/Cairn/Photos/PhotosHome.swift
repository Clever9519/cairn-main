import Shared
import SwiftUI
import UIKit

/*
 * P33.10: the Photos tab in SwiftUI, on the shared `GalleryModel` (through `IosPhotosTab`), as the approved board
 * (docs/design/ios/board-1-*.jpg). P33.12: Audio, Files and Notes too. Apple's own tab bar holds the five tabs; which one
 * is up is the shared navigation's. P33.13: the Vault tab too, so Compose draws no tab. The lock cover is its own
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

    init(_ tab: IosPhotosTab) {
        self.tab = tab
        watch = KotlinWatch { tab.watched() }
    }

    func close() {
        watch.close()
        tab.close()
    }
}

struct PhotosHome: View {
    let gallery: IosGallery
    let watch: KotlinWatch
    @State private var box: PhotosBox?
    @State private var audio: SessionBox<IosAudioTab>?
    @State private var files: SessionBox<IosFilesTab>?
    @State private var notes: SessionBox<IosNotesTab>?
    @State private var vault: SessionBox<IosVaultTab>?

    var body: some View {
        let _ = watch.tick
        TabView(selection: Binding(get: { Int(gallery.tabIndex) }, set: { gallery.openTab(index: Int32($0)) })) {
            Tab(W.PHOTOS, systemImage: "photo.on.rectangle", value: 0) {
                if let box { PhotosStack(gallery: gallery, tab: box.tab, watch: box.watch) } else { Color.clear }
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
            Tab(V.TITLE, systemImage: "lock.shield", value: 4) {
                if let vault {
                    VaultScreen(
                        gallery: gallery, box: vault, asksForLockPage: gallery.asksForLockPage,
                        asksForBackupPage: gallery.asksForBackupPage, asksForWordsPage: gallery.asksForWordsPage
                    )
                } else {
                    Color.clear
                }
            }
        }
        .onChange(of: gallery.tabIndex, initial: true) { _, now in show(Int(now)) }
        // P33.11: the camera, or a photo opened from it, has gone: what it took or deleted shows at once.
        .onChange(of: gallery.cameraKey) { _, _ in show(Int(gallery.tabIndex)) }
        .onChange(of: gallery.cameraPhotoKey) { _, _ in show(Int(gallery.tabIndex)) }
        .onChange(of: watch.tick) { _, _ in importIfAsked() }
        .onDisappear {
            box?.close()
            audio?.close()
            files?.close()
            notes?.close()
            vault?.close()
            box = nil
            audio = nil
            files = nil
            notes = nil
            vault = nil
        }
        // What a lock or the first camera left to say, once (Android's notice over the tabs).
        .alert(
            gallery.notice ?? "",
            isPresented: Binding(get: { gallery.notice != nil }, set: { if !$0 { gallery.dismissNotice() } })
        ) {
            Button(W.OK) { gallery.dismissNotice() }
        }
        // Rule 4 on iPhone: after a screenshot of vault content, the note says once where the picture went.
        .alert(
            gallery.screenshotNote ?? "",
            isPresented: Binding(get: { gallery.screenshotNote != nil }, set: { if !$0 { gallery.dismissScreenshotNote() } })
        ) {
            Button(W.OK) { gallery.dismissScreenshotNote() }
        }
        // P15.3: once, after a lockdown and the next PIN unlock. Either button answers it; nothing else does.
        .alert(V.FACE_ID_BACK_TITLE, isPresented: Binding(get: { gallery.faceIdBackDue }, set: { _ in })) {
            Button(V.FACE_ID_BACK_YES) { gallery.turnFaceIdBackOn() }
            Button(V.FACE_ID_BACK_NO, role: .cancel) { gallery.declineFaceIdBack() }
        } message: {
            Text(V.FACE_ID_BACK_BODY)
        }
        .alert(
            "A photo was not added",
            isPresented: Binding(get: { gallery.importTrouble != nil }, set: { if !$0 { gallery.dismissImportTrouble() } })
        ) {
            Button(W.OK) { gallery.dismissImportTrouble() }
        } message: {
            Text("Test build. Please send this: \(gallery.importTrouble ?? "")")
        }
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

    private func importIfAsked() {
        guard gallery.tabIndex == 0, let box, gallery.takeImportRequest() else { return }
        box.tab.importPhotos()
    }
}

/// The Photos tab's navigation: the grid, an album pushed over it, Recently Deleted, and the viewer over all of them.
private struct PhotosStack: View {
    let gallery: IosGallery
    let tab: IosPhotosTab
    let watch: KotlinWatch
    @State private var showDeleted = false

    var body: some View {
        let _ = watch.tick
        NavigationStack {
            PhotosScreen(gallery: gallery, tab: tab, watch: watch, inAlbum: false, onDeleted: { showDeleted = true })
                .navigationDestination(
                    isPresented: Binding(get: { tab.inAlbum }, set: { if !$0 { tab.closeAlbum() } })
                ) {
                    PhotosScreen(gallery: gallery, tab: tab, watch: watch, inAlbum: true, onDeleted: { showDeleted = true })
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
