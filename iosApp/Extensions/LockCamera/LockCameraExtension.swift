import ExtensionKit
import LockedCameraCapture
import Shared
import SwiftUI

/*
 * Build 23, PARKED until the Apple Developer account: the iOS 18 Lock Screen camera control. Not in the build yet:
 * project.yml does not list this folder (docs/ios/EXTENSIONS.md has the target, the control and the open question).
 *
 * Apple runs this while the iPhone is locked and lets it write only into its session folder. Each photo is sealed to the
 * vault's inbox key before it touches the disk, so the session folder holds nothing readable; the app moves the sealed
 * items into the vault's inbox when it next opens (LockedCameraCaptureManager.sessionContentURLs), and the next unlock
 * folds them in, as on Android's locked camera.
 *
 * Open question for tomorrow (REVIEW_TOMORROW.md): while the phone is locked the extension cannot read the App Group
 * folder, so the inbox key has to reach it another way: a Keychain item in a shared access group, readable after first
 * unlock (the key is public, so that is safe). This needs a device to confirm.
 */
@main
struct CairnLockCamera: LockedCameraCaptureExtension {
    var body: some LockedCameraCaptureExtensionScene {
        LockedCameraCaptureUIScene { session in
            LockCameraView(session: session)
        }
    }
}

struct LockCameraView: View {
    let session: LockedCameraCaptureSession

    var body: some View {
        // The capture UI reuses the app's camera engine once the target links the Shared framework; until a device
        // confirms the key question above, this view only says where the photos go.
        VStack(spacing: 12) {
            Image(systemName: "lock.shield.fill").font(.system(size: 44)).accessibilityHidden(true)
            Text("Photos you take here go straight into Cairn, locked.").multilineTextAlignment(.center)
        }
        .foregroundStyle(.white)
        .padding(24)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(.black)
    }
}
