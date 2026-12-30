import Shared
import SwiftUI

/*
 * 2026-12-29: how the Vault page is reached and stands (screens 3 and 7 of docs/ios/SCREENS_TO_REVIEW.md). Looks only: the
 * page itself is `VaultScreen`, and `PhotosHome` decides when it is up.
 */

/// The three lines at the top left of each tab: the Vault page. It is named for what it opens.
struct MenuButton: View {
    let gallery: IosGallery
    @Environment(\.openVault) private var openVault

    var body: some View {
        Button { openVault?.open() } label: { Label(V.TITLE, systemImage: "line.3.horizontal") }
    }
}

/// The Vault page from its list, whatever page of it was open before (`PhotosHome`).
struct OpenVault {
    let open: @MainActor () -> Void

    init(_ open: @escaping @MainActor () -> Void) {
        self.open = open
    }
}

/// "Turn On" on a page that covers the tabs (the viewer, Add to Album, a recording over Search). A sheet asked for while
/// another still closes may never come up, so the page asks, closes, and whoever showed it opens Smart Search once it is gone.
@MainActor
enum SmartDoor {
    private static var asked = false

    static func ask() { asked = true }

    /// The page has gone: from its cover's or sheet's `onDismiss`.
    static func closed(_ gallery: IosGallery) {
        guard asked else { return }
        asked = false
        gallery.openSmartFeatures()
    }

    /// A lock came first: nothing is left for the next vault.
    static func forget() { asked = false }
}

/// A full-height sheet on a phone; as large as the system allows on iPhone Duo's open screen.
struct VaultSheet: ViewModifier {
    func body(content: Content) -> some View {
        content
            .presentationDetents([.large])
            .presentationSizing(.page)
            .presentationDragIndicator(.hidden)
    }
}

/// On a wide screen the rows stand beside the page they open: which one is open, and how to open another.
struct VaultRows {
    let open: VaultPage?
    /// The open page can't be left just now.
    let held: Bool
    let choose: @MainActor (VaultPage) -> Void
}

extension EnvironmentValues {
    @Entry var openVault: OpenVault? = nil
    /// Nil on a phone, and on every page: there a row is a link of its own stack.
    @Entry var vaultRows: VaultRows? = nil
    /// The page stands alone beside the rows: there is nothing to go back to.
    @Entry var vaultPageAlone: Bool = false
}

/// The rows on the left and the page on the right, half each, so that iPhone Duo's fold lies between them. With no room
/// for both, the page's stack alone. The stack keeps its place in the view when the phone folds, so an open page stays.
struct VaultColumns<Rows: View, Page: View>: View {
    let wide: Bool
    @ViewBuilder let rows: Rows
    @ViewBuilder let page: Page

    var body: some View {
        HStack(spacing: 0) {
            if wide {
                NavigationStack { rows }.frame(maxWidth: .infinity)
                Divider().ignoresSafeArea()
            }
            page.frame(maxWidth: .infinity)
        }
    }
}

/// Beside the rows while no page is open.
struct VaultNoPage: View {
    var body: some View {
        MoodCat(mood: CatMood.hello).frame(width: 140, height: 140)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(Color(.systemGroupedBackground))
            .accessibilityHidden(true)
    }
}
