import Shared
import SwiftUI
import UIKit

/*
 * P33.0b: the one scene (iPhone only). IosStartup.attach puts the lock cover's window up before the content window is
 * made key and visible, so nothing of the app is ever shown uncovered; detach removes it when the scene goes.
 * The content (P33.6): in Debug builds, today's Compose screens (IosStartup.contentController), for testing on the
 * iPhone, with the SwiftUI first-run screens above them (P33.9, AppRoot), or the debug check page when started with
 * -autoCheck (Codemagic's simulator run); in Release, a plain empty screen, so the Compose screens can never ship. The window tells the shared code of every touch, for the idle lock.
 */
@MainActor
final class SceneDelegate: UIResponder, UIWindowSceneDelegate {

    var window: UIWindow?

    func scene(_ scene: UIScene, willConnectTo session: UISceneSession, options connectionOptions: UIScene.ConnectionOptions) {
        guard let windowScene = scene as? UIWindowScene else { return }
        IosStartup.shared.attach(scene: windowScene) // the cover first
        let window = TouchWindow(windowScene: windowScene)
        window.rootViewController = SceneDelegate.content()
        self.window = window
        window.makeKeyAndVisible()
    }

    func sceneDidDisconnect(_ scene: UIScene) {
        guard let windowScene = scene as? UIWindowScene else { return }
        IosStartup.shared.detach(scene: windowScene)
        window = nil
    }

    private static func content() -> UIViewController {
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-autoCheck") {
            return UIHostingController(rootView: DebugCheckView())
        }
        // P33.9: the first-run screens are SwiftUI, above today's Compose screens (Screens/AppRoot.swift).
        let compose = IosStartup.shared.contentController()
        // P33.10: so is the Photos tab (Photos/PhotosHome.swift).
        let app = AppModel(firstRun: IosStartup.shared.firstRun(), gallery: IosStartup.shared.gallery())
        // Build 21: the grid opens at the size it was left at.
        GridSteps.shared.start(with: app.gallery)
        return UIHostingController(rootView: AppRoot(compose: compose, app: app))
        #else
        return UIHostingController(rootView: Color("LaunchNight").ignoresSafeArea())
        #endif
    }
}

/// P33.6: the content window. Every touch, before the app handles it, restarts the idle lock's count, as Android's
/// dispatchTouchEvent does (IosStartup.userInteraction).
final class TouchWindow: UIWindow {
    override func sendEvent(_ event: UIEvent) {
        if event.type == .touches {
            IosStartup.shared.userInteraction()
        }
        super.sendEvent(event)
    }
}
