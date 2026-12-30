import Shared
import SwiftUI
import UIKit

/*
 * P33.9: the app's root in Debug builds. Today's Compose screens stay underneath for everything after unlock (until
 * P33.10 to P33.16 replace them); above them, the first-run screens are SwiftUI: welcome and setup, unlock, restore,
 * "Everything's back." and the recovery-words reset. Both layers follow the one shared navigation (`AppNav`, held by
 * the Kotlin host), so a lock or an unlock changes the screen in both at once. The Compose layer draws nothing for the
 * SwiftUI screens (`VaultApp`'s `drawnElsewhere`), so no flow is ever made twice.
 *
 * The lock cover is its own window above this one (IosStartup.attach), so nothing here has to hide itself at a lock.
 */
@MainActor
@Observable
final class AppModel {
    let firstRun: IosFirstRun
    /// P33.10: the Photos tab, drawn in SwiftUI too (iosApp/Cairn/Photos).
    let gallery: IosGallery
    let watch: KotlinWatch

    init(firstRun: IosFirstRun, gallery: IosGallery) {
        self.firstRun = firstRun
        self.gallery = gallery
        watch = KotlinWatch {
            _ = firstRun.watched()
            return gallery.watched()
        }
    }
}

struct AppRoot: View {
    let compose: UIViewController
    let app: AppModel

    @Environment(\.horizontalSizeClass) private var widthClass
    @Environment(\.verticalSizeClass) private var heightClass

    /// Which layer and screen is up; a change of it is drawn at once.
    private var screenKey: String {
        let proof: Bool = app.gallery.proof != nil
        return "\(app.firstRun.screen.name)-\(app.firstRun.swiftUIShown)-\(app.gallery.photosShown)-\(proof)-\(app.gallery.cameraKey)-\(app.gallery.cameraPhotoKey ?? "")"
    }

    /// SwiftUI draws the whole screen: the Compose layer under it is hidden, so the phone does not draw it too.
    private var composeCovered: Bool {
        app.firstRun.swiftUIShown || app.gallery.photosShown || app.gallery.cameraKey != 0 || app.gallery.cameraPhotoKey != nil
    }

    var body: some View {
        let _ = app.watch.tick
        ZStack {
            ComposeLayer(controller: compose, hidden: composeCovered).ignoresSafeArea()
            if app.firstRun.swiftUIShown {
                FirstRunScreens(app: app)
                    .background(Palette.page.ignoresSafeArea())
            } else {
                // P33.22: once, after the first shot of a new vault, instead of the tabs. A lock ends it with them.
                if let proof = app.gallery.proof {
                    ProofPage(proof: proof, gallery: app.gallery, watch: app.watch)
                        .background(Palette.page.ignoresSafeArea())
                        .accessibilityHidden(app.gallery.cameraKey != 0)
                } else if app.gallery.photosShown {
                    PhotosHome(gallery: app.gallery, watch: app.watch)
                        .background(Palette.page.ignoresSafeArea())
                        .accessibilityHidden(app.gallery.cameraKey != 0 || app.gallery.cameraPhotoKey != nil)
                }
                // P33.11: the camera over whichever tab opened it, Compose's too; then the photo opened from its corner.
                if app.gallery.cameraKey != 0 {
                    CameraLayer(gallery: app.gallery).id(app.gallery.cameraKey)
                }
                if let key = app.gallery.cameraPhotoKey {
                    CameraPhotoLayer(gallery: app.gallery, key: key).id(key)
                }
            }
        }
        // A screen change never animates (DESIGN principle 4: leave instantly). Only a screen change: the Photos
        // viewer's own paging and zoom keep their motion (build 12 found every animation under here turned off).
        // `disablesAnimations` too: at a lock the Vault sheet and what is over it are gone at once, and don't slide away.
        .transaction(value: screenKey) {
            $0.animation = nil
            $0.disablesAnimations = true
        }
        .onChange(of: app.gallery.cameraKey != 0) { _, up in Turning.askAgain(cameraUp: up) }
        .onChange(of: widthClass) { _, _ in Turning.askAgain(cameraUp: app.gallery.cameraKey != 0) }
        .onChange(of: heightClass) { _, _ in Turning.askAgain(cameraUp: app.gallery.cameraKey != 0) }
    }
}

/// The Compose screens' controller, kept for the whole run under the SwiftUI layer.
/// Build 15 (Owner: the phone heats up): while a SwiftUI screen covers it all, the Compose view is hidden, so it is
/// not drawn under the SwiftUI one each frame. Its screens and models stay as they are.
private struct ComposeLayer: UIViewControllerRepresentable {
    let controller: UIViewController
    let hidden: Bool
    func makeUIViewController(context: Context) -> UIViewController { controller }
    func updateUIViewController(_ controller: UIViewController, context: Context) {
        if controller.view.isHidden != hidden { controller.view.isHidden = hidden }
    }
}

/// The first-run screen the navigation asks for. Each one opens its flow when it appears and closes it when it goes.
struct FirstRunScreens: View {
    let app: AppModel

    var body: some View {
        let _ = app.watch.tick
        let firstRun = app.firstRun
        let screen = firstRun.screen
        Group {
            if screen == AppScreen.setup {
                SetupView(firstRun: firstRun)
            } else if screen == AppScreen.unlock {
                UnlockView(firstRun: firstRun)
            } else if screen == AppScreen.restore {
                RestoreView(firstRun: firstRun)
            } else if screen == AppScreen.restored {
                RestoredView(firstRun: firstRun, watch: app.watch)
            } else if screen == AppScreen.repair {
                RepairView(firstRun: firstRun)
            }
        }
    }
}

/// Apple's title case for a button or a short title from the shared words (D13), in one place.
func iphoneCase(_ words: String) -> String { FirstRunWordsKt.iphoneCase(words: words) }
