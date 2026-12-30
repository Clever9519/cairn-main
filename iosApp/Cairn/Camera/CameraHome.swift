import Shared
import SwiftUI
import UIKit

/*
 * P33.11: the camera and the scanner in SwiftUI (board 3), over everything while the vault's camera is open, whichever
 * tab opened it. The shared code (`VaultApp`'s camera layer, `CameraModel`, `ScanModel`) decides what the camera does and
 * how it ends; these views draw it through `IosCamera` and `IosScan` and pass on touches. A lock or leaving the app
 * ends the camera in the shared code, which takes this layer away. The lock cover is its own window above it.
 */

/// The open camera and its watches: the slow one for the screen, the fast ones only for the small views that need them.
@MainActor
@Observable
final class CameraBox {
    let camera: IosCamera
    let watch: KotlinWatch
    let live: KotlinWatch
    let scanWatch: KotlinWatch
    let scanLive: KotlinWatch

    init(_ camera: IosCamera) {
        self.camera = camera
        let scan = camera.scan
        watch = KotlinWatch { camera.watched() }
        live = KotlinWatch { camera.watchedLive() }
        scanWatch = KotlinWatch { scan.watched() }
        scanLive = KotlinWatch { scan.watchedLive() }
    }

    func close() {
        watch.close()
        live.close()
        scanWatch.close()
        scanLive.close()
        camera.close()
    }
}

/// The root's camera layer: opens the camera as it appears, and lets go of it as it goes.
struct CameraLayer: View {
    let gallery: IosGallery
    @State private var box: CameraBox?
    /// Build 22 (Owner: "camera launch animation to be fixed as well. also doc scan"): the camera grows in from the
    /// screen that opened it, as Apple's does, while its lens opens; with Reduce Motion it only fades. Leaving stays instant.
    @State private var shown = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let box {
                CameraRoot(box: box)
            }
        }
        .scaleEffect(shown || reduceMotion ? 1 : 0.92)
        .opacity(shown ? 1 : 0)
        .onAppear {
            // The lens starts first: it opens while the screen grows in.
            if box == nil, let camera = gallery.openCamera() {
                box = CameraBox(camera)
                camera.start()
            }
            withAnimation(reduceMotion ? .easeOut(duration: 0.2) : .smooth(duration: 0.32)) { shown = true }
        }
        .onDisappear {
            box?.close()
            box = nil
        }
    }
}

/// The camera, the scanner's pages over it, and the question before pages are thrown away.
private struct CameraRoot: View {
    let box: CameraBox

    var body: some View {
        let _ = box.watch.tick
        let camera = box.camera
        ZStack {
            CameraScreen(box: box)
                .environment(\.colorScheme, .dark)
                .accessibilityHidden(camera.scan.reviewing)
            if camera.scan.reviewing {
                ScanFlow(box: box)
                    .background(Palette.page.ignoresSafeArea())
            }
        }
        // Behind the scanner's pages the camera rests; it warmed the phone while a page was edited (Owner, build 19).
        .onChange(of: camera.scan.reviewing, initial: true) { _, over in camera.cover(on: over) }
        // The camera and the scan editor (with Mark Up) are dark, status bar included; Save and after follow the phone.
        .preferredColorScheme(camera.scan.reviewing && camera.scan.step >= 4 ? nil : .dark)
        // Both buttons answer it, so the alert itself never does (the shared code waits for one of the two).
        .alert(camera.discardTitle, isPresented: Binding(get: { camera.discardAsked }, set: { _ in })) {
            Button(W.DISCARD, role: .destructive) { camera.discard() }
            Button("Keep Scanning", role: .cancel) { camera.keep() }
        } message: {
            Text(camera.discardText)
        }
    }
}

/// The photo opened from the camera's corner: the Photos viewer over black. Closing it goes back to the camera.
struct CameraPhotoLayer: View {
    let gallery: IosGallery
    let key: String
    @State private var box: PhotosBox?
    @State private var viewing: CameraPhotoTarget?
    @State private var opened = false

    var body: some View {
        let ready = box?.watch.tick ?? -1
        Color.black.ignoresSafeArea()
            .fullScreenCover(item: $viewing, onDismiss: {
                gallery.closeCameraPhoto()
                SmartDoor.closed(gallery)
            }) { target in
                ViewerScreen(box: target.box, gallery: gallery, startKey: target.key, over: .grid(target.tab, inAlbum: false))
            }
            .onAppear {
                guard box == nil else { return }
                guard let tab = gallery.openPhotos() else { return gallery.closeCameraPhoto() }
                box = PhotosBox(tab)
                open()
                // The list is read off the main thread, so the photo is there a moment later; if it never is, back.
                Task {
                    try? await Task.sleep(for: .seconds(4))
                    if !opened { gallery.closeCameraPhoto() }
                }
            }
            .onChange(of: ready) { _, _ in open() }
            .onDisappear {
                box?.close()
                box = nil
            }
    }

    private func open() {
        guard !opened, let tab = box?.tab, let viewer = tab.openViewer(key: key, index: 0) else { return }
        opened = true
        viewing = CameraPhotoTarget(key: key, tab: tab, box: ViewerBox(viewer))
    }
}

private struct CameraPhotoTarget: Identifiable {
    let key: String
    let tab: IosPhotosTab
    let box: ViewerBox
    var id: String { "camera-" + key }
}
