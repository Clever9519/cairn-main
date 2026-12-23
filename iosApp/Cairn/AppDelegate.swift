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
}
