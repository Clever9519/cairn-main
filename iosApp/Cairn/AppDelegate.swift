import Shared
import UIKit

/*
 * P33.0b: the app's start. The shared code starts here, once, before any scene: libsodium, the sweeps, the lock (covered
 * from the start), the Keychain and the two Swift key shims (IosStartup.launch, shared/src/iosMain/.../IosStartup.kt).
 * The scene and its windows are SceneDelegate's (Info.plist's scene manifest).
 */
@main
@MainActor
final class AppDelegate: UIResponder, UIApplicationDelegate {

    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]?
    ) -> Bool {
        IosStartup.shared.launch(enclave: EnclaveShimBridge(), aes: AesGcmShimBridge())
        return true
    }

    func application(_ application: UIApplication, supportedInterfaceOrientationsFor window: UIWindow?) -> UIInterfaceOrientationMask {
        Turning.allowed(in: window)
    }
}

/// Which way up the app may stand (screen 9, Owner 2026-12-29): upright on every iPhone; sideways only where the screen is
/// wide and tall at once, which is iPhone Duo's open one. The camera stays upright there too. Info.plist names all three,
/// since iOS allows none that is not in it.
@MainActor
enum Turning {
    private static var cameraUp = false

    static func allowed(in window: UIWindow?) -> UIInterfaceOrientationMask {
        guard !cameraUp, let traits = window?.windowScene?.traitCollection else { return .portrait }
        let roomy: Bool = traits.horizontalSizeClass == .regular && traits.verticalSizeClass == .regular
        return roomy ? .allButUpsideDown : .portrait
    }

    /// The camera opened or closed, or the screen changed (a fold): iOS asks again.
    static func askAgain(cameraUp up: Bool) {
        cameraUp = up
        for scene in UIApplication.shared.connectedScenes {
            for window in (scene as? UIWindowScene)?.windows ?? [] {
                window.rootViewController?.setNeedsUpdateOfSupportedInterfaceOrientations()
            }
        }
    }
}
