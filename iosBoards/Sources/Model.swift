import SwiftUI
import UIKit

/// Start arguments, so a script can open any screen:
///   -screen unlock|typing|wrong|photos|select|viewer|info|lockdemo|lockzoom
///           files|vault|backup|pro|camera|camerarec|camerasettings|lockcamera|lockpro
///   -photos real|madeup  -ax yes  -fold yes   (P33.8, see Start below)
///   -add floating|toolbar      where Camera and Import go (decision D12)
///   -caps title|sentence       button capitals (decision D13)
enum Start {
    static func value(_ key: String, _ fallback: String) -> String {
        UserDefaults.standard.string(forKey: key) ?? fallback
    }
    static let screen = value("screen", "unlock")
    static let addInToolbar = value("add", "floating") == "toolbar"
    static let sentenceCase = value("caps", "title") == "sentence"
    /// P33.8: real photos (Android's onboarding pictures) on every other tile; `-photos madeup` for drawn ones only.
    static let realPhotos = value("photos", "real") == "real"
    /// P33.8: print what VoiceOver would read on this screen to stdout, a few seconds after it opens.
    static let dumpAccessibility = value("ax", "no") == "yes"
    /// P33.8: a thin line down the middle of the window, where iPhone Duo's inner display folds.
    static let showFold = value("fold", "no") == "yes"
}

/// A button's words in the capitals being tried (D13).
func label(_ title: String, _ sentence: String) -> String { Start.sentenceCase ? sentence : title }

struct Photo: Identifiable, Hashable {
    let id: Int
    let date: Date
    var favourite = false
    var isVideo: Bool { id % 11 == 4 }
    var day: String { date.formatted(.dateTime.day().month(.wide)) }
    var time: String { date.formatted(date: .omitted, time: .shortened) }
}

struct Month: Identifiable {
    let id: String
    let photos: [Photo]
}

enum AppTab: Hashable { case photos, audio, files, notes, vault }

@Observable @MainActor
final class AppModel {
    var unlocked = false
    var digits = 0
    var wrong = false
    var tab = AppTab.photos
    var path: [Photo] = []
    var selecting = false
    var selected: Set<Int> = []
    var columns = 3
    var infoShown = false
    var cameraShown = false
    var proShown = false
    var vaultPath: [VaultPage] = []
    var photos: [Photo]

    init() {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .current
        let first = calendar.date(from: DateComponents(year: 2026, month: 12, day: 12, hour: 18, minute: 24))!
        photos = (0..<60).map { i in
            Photo(id: i, date: first.addingTimeInterval(-Double(i) * 86_400 * 1.07 - Double(i % 5) * 4_100), favourite: i % 9 == 2)
        }
    }

    var months: [Month] {
        let groups = Dictionary(grouping: photos) { $0.date.formatted(.dateTime.month(.wide).year()) }
        return groups.map { Month(id: $0.key, photos: $0.value) }.sorted { $0.photos[0].date > $1.photos[0].date }
    }

    func toggleFavourite(_ photo: Photo) {
        guard let i = photos.firstIndex(where: { $0.id == photo.id }) else { return }
        photos[i].favourite.toggle()
    }

    /// The cover goes up first, in its own window. Only then is everything under it thrown away, with no animation.
    func lock() {
        LockCover.shared.show()
        UIView.performWithoutAnimation {
            for scene in UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }) {
                for window in scene.windows where window !== LockCover.shared.window {
                    window.endEditing(true)
                    window.rootViewController?.dismiss(animated: false)
                }
            }
        }
        var still = Transaction()
        still.disablesAnimations = true
        withTransaction(still) {
            infoShown = false
            cameraShown = false
            proShown = false
            vaultPath = []
            path = []
            selecting = false
            selected = []
            digits = 0
            unlocked = false
        }
    }
}

/// A window above everything else, sheets and the keyboard too. Solid: no blur, no glass (plan §4.5).
@MainActor
final class LockCover {
    static let shared = LockCover()
    private(set) var window: UIWindow?

    /// Made early, so that showing it is a single change.
    func prepare() {
        guard window == nil, let scene = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first else { return }
        let cover = UIWindow(windowScene: scene)
        cover.windowLevel = UIWindow.Level(rawValue: .greatestFiniteMagnitude)
        let host = UIHostingController(rootView: CoverView())
        host.view.backgroundColor = UIColor(Palette.page)
        cover.rootViewController = host
        cover.isHidden = true
        host.view.layoutIfNeeded()
        window = cover
    }

    func show() {
        prepare()
        UIView.performWithoutAnimation {
            window?.isHidden = false
            window?.layoutIfNeeded()
        }
        // To the screen now, not at the end of this turn: the system may be about to move or photograph the app.
        CATransaction.flush()
    }

    func hide() { window?.isHidden = true }
}

struct CoverView: View {
    var body: some View {
        ZStack {
            Palette.page.ignoresSafeArea()
            Cat(pose: .face(covering: true)).frame(width: 112, height: 112)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Cairn is locked")
    }
}
