import SwiftUI
import UIKit

@main
struct CairnApp: App {
    @State private var model = AppModel()

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(model)
                .tint(Palette.ember)
                .overlay { if Start.showFold { FoldLine() } }
                .onAppear { LockCover.shared.prepare(); Task { await open() } }
                .onReceive(NotificationCenter.default.publisher(for: UIScene.willDeactivateNotification)) { _ in LockCover.shared.show() }
                .onReceive(NotificationCenter.default.publisher(for: UIScene.didEnterBackgroundNotification)) { _ in model.lock() }
                .onReceive(NotificationCenter.default.publisher(for: UIScene.didActivateNotification)) { _ in LockCover.shared.hide() }
        }
    }

    private func wait(_ seconds: Double) async { try? await Task.sleep(for: .seconds(seconds)) }

    /// Opens the screen the start arguments ask for, or plays one of the filmed scenes.
    private func open() async {
        Access.printSettings()
        defer { if Start.dumpAccessibility { Task { await wait(3); Access.dump(Start.screen) } } }
        let photo = model.photos[3]
        switch Start.screen {
        case "typing": model.digits = 4
        case "wrong": model.wrong = true
        case "photos": model.unlocked = true
        case "select": model.unlocked = true; model.selecting = true; model.selected = [1, 4, 5]
        case "viewer": model.unlocked = true; await wait(0.5); model.path = [photo]
        case "info": model.unlocked = true; await wait(0.5); model.path = [photo]; await wait(1.5); model.infoShown = true
        case "lockdemo": // Photo, sheet and keyboard on screen, then a lock.
            model.unlocked = true; await wait(3); model.path = [photo]; await wait(2); model.infoShown = true
            await wait(4); model.lock(); await wait(2); LockCover.shared.hide()
        case "lockzoom": // A lock while the photo is still growing out of its tile.
            model.unlocked = true; await wait(3); model.path = [photo]
            await wait(0.18); model.lock(); await wait(2); LockCover.shared.hide()
        case "files": model.unlocked = true; model.tab = .files
        case "vault": model.unlocked = true; model.tab = .vault
        case "backup": model.unlocked = true; model.tab = .vault; await wait(0.5); model.vaultPath = [.backup]
        case "pro": model.unlocked = true; model.tab = .vault; await wait(0.5); model.proShown = true
        case "camera", "camerarec", "camerasettings": model.unlocked = true; await wait(0.5); model.cameraShown = true
        case "lockcamera": // A lock with the camera open.
            model.unlocked = true; await wait(3); model.cameraShown = true
            await wait(3); model.lock(); await wait(2); LockCover.shared.hide()
        case "lockpro": // A lock while a sheet is still sliding up.
            model.unlocked = true; model.tab = .vault; await wait(3); model.proShown = true
            await wait(0.18); model.lock(); await wait(2); LockCover.shared.hide()
        default: break
        }
    }
}

struct RootView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        @Bindable var model = model
        if model.unlocked {
            TabView(selection: $model.tab) {
                Tab("Photos", systemImage: "photo.on.rectangle.angled", value: AppTab.photos) { PhotosScreen() }
                Tab("Audio", systemImage: "waveform", value: AppTab.audio) { Later(name: "Audio") }
                Tab("Files", systemImage: "folder.fill", value: AppTab.files) { FilesScreen() }
                Tab("Notes", systemImage: "note.text", value: AppTab.notes) { Later(name: "Notes") }
                Tab("Vault", systemImage: "lock.shield.fill", value: AppTab.vault) { VaultScreen() }
            }
            .tabBarMinimizeBehavior(.onScrollDown)
            .fullScreenCover(isPresented: $model.cameraShown) { CameraScreen() }
            .sheet(isPresented: $model.proShown) { ProSheet() }
        } else {
            UnlockView()
        }
    }
}

/// A tab this prototype does not draw yet.
private struct Later: View {
    let name: String
    var body: some View {
        NavigationStack {
            ContentUnavailableView {
                Cat(pose: .asleep).frame(width: 180, height: 126)
                Text(name)
            } description: { Text("Not in this prototype.") }
            .navigationTitle(name)
        }
    }
}

/// Where iPhone Duo's inner display folds, for the boards only: a thin dashed line down the window's middle.
private struct FoldLine: View {
    var body: some View {
        GeometryReader { space in
            if space.size.width > space.size.height || space.size.width > 600 {
                Path { p in
                    p.move(to: CGPoint(x: space.size.width / 2, y: 0))
                    p.addLine(to: CGPoint(x: space.size.width / 2, y: space.size.height))
                }
                .stroke(.red.opacity(0.7), style: StrokeStyle(lineWidth: 1, dash: [6, 6]))
            }
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}
