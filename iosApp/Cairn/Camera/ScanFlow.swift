import Shared
import SwiftUI

/*
 * P33.11: the scanner's pages, over the camera: the one-window editor (P33.22, ScanEditor.swift), its marks
 * (ScanMarkup.swift), the save and "saved" (ScanSave.swift). `ScanModel` (shared) holds the pages and decides the steps;
 * everything is in memory and wiped by the shared code when the scan, the camera or the vault ends. P33.24: the editor is
 * the root (Mark Up, step 3, is in it), and Save, sealing and "saved" (steps 4 to 6) are one page pushed over it. The
 * editor is always dark, like the camera; the pushed page follows the phone's light or dark look.
 */
struct ScanFlow: View {
    let box: CameraBox
    @State private var toast: String?

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        let step: Int = Int(scan.step)
        NavigationStack(path: path(scan)) {
            EditorPage(box: box, toast: $toast)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    if step >= 2 {
                        ToolbarItem(placement: .topBarLeading) {
                            Button { scan.back() } label: { Label("Back", systemImage: "chevron.backward") }
                                .tint(Color.white)
                        }
                    }
                }
                .navigationDestination(for: ScanRoute.self) { _ in
                    SavePage(box: box).navigationBarTitleDisplayMode(.inline)
                }
        }
        .tint(Palette.ember)
        // In the editor the words stand over the page, above what is under it.
        .overlay(alignment: .bottom) { ToastLine(words: $toast).padding(.bottom, step == 2 ? 290 : 150).allowsHitTesting(false) }
        .alert(scan.errorTitle, isPresented: Binding(get: { scan.error != nil }, set: { if !$0 { scan.dismissError() } })) {
            Button(W.OK) { scan.dismissError() }
        } message: {
            Text(scan.error ?? "")
        }
        .alert(scan.largeTitle, isPresented: Binding(get: { scan.largeText != nil }, set: { _ in })) {
            Button("Save Anyway") { scan.confirmLarge() }
            Button("Not Now", role: .cancel) { scan.dismissLarge() }
        } message: {
            Text(scan.largeText ?? "")
        }
    }

    /// The pushed page follows the shared step. Only the system's back button or swipe empties it, and only from Save.
    private func path(_ scan: IosScan) -> Binding<[ScanRoute]> {
        Binding(
            get: { scan.step >= 4 ? [ScanRoute.save] : [] },
            set: { now in if now.isEmpty, scan.step == 4 { scan.back() } }
        )
    }
}

/// The one page over the editor: steps 4, 5 and 6.
private enum ScanRoute: Hashable { case save }
