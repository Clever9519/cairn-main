import Shared
import SwiftUI
import UIKit

/*
 * P33.10b: Slideshow (from the viewer's "…"), as Android's: the photos from the one on screen on, one every 3 seconds
 * with a fade (none with Reduce Motion), videos skipped; a tap stops it, as does the last photo. The viewer pages along underneath, so its model
 * decrypts the next photo as it does for a swipe, and the slideshow ends on the photo it showed last. The screen stays
 * on and the idle lock waits while it runs; leaving the app locks the vault as always.
 */
struct SlideshowScreen: View {
    let box: ViewerBox
    let gallery: IosGallery
    @Binding var selection: String

    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var hold: IosCancel?

    var body: some View {
        let _ = box.watch.tick
        let viewer = box.viewer
        ZStack {
            Color.black.ignoresSafeArea()
            SlidePicture(viewer: viewer, watch: box.watch, key: selection)
                .id(selection)
                .transition(.opacity)
        }
        .environment(\.colorScheme, .dark)
        .statusBarHidden(true)
        .persistentSystemOverlays(.hidden)
        .contentShape(Rectangle())
        .onTapGesture { dismiss() }
        .accessibilityAction(named: W.STOP) { dismiss() }
        .onAppear {
            hold = gallery.holdAwake()
            if viewer.isVideo(key: selection) { advance() }
        }
        .onDisappear {
            hold?.cancel()
            hold = nil
        }
        .task {
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(3))
                if Task.isCancelled { break }
                advance()
            }
        }
    }

    /// The next photo after the one shown, with a fade; the end stops.
    private func advance() {
        let viewer = box.viewer
        let photos = Set(viewer.photoKeys)
        let keys = viewer.keys
        let at = keys.firstIndex(of: selection) ?? -1
        guard let next = keys.dropFirst(at + 1).first(where: { photos.contains($0) }) else {
            dismiss()
            return
        }
        // Reduce Motion: no fade.
        withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.8)) { selection = next }
    }
}

/// One slide: the photo when decoded, its thumbnail meanwhile.
private struct SlidePicture: View {
    let viewer: IosViewer
    let watch: KotlinWatch
    let key: String

    var body: some View {
        let _ = watch.tick
        Group {
            if viewer.pageKind(key: key) == 1, let photo = viewer.photo(key: key) {
                Image(uiImage: photo).resizable().scaledToFit()
            } else {
                ThumbView(key: key) { k, done in viewer.thumbnail(key: k, onReady: done) }
                    .aspectRatio(1, contentMode: .fit)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityLabel("Photo")
    }
}
