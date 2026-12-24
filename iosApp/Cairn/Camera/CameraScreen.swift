import AVKit
import Shared
import SwiftUI
import UIKit

/*
 * P33.11: the camera (board 3 "camera", "camera-recording", "camera-settings", "small-camera"). Close, flash and
 * settings on glass at the top; the preview with the zoom buttons on it; Video, Photo and Doc Scan; the last shot, the
 * shutter and the lens switch. While recording: the time in rose, mute, pause and a photo. In Doc Scan: Auto, the flash
 * and ID Card at the top, the pages taken and Done beside the shutter. Always dark. The volume buttons and Camera
 * Control take the photo too. Nothing here goes to Photos: every shot is sealed into the vault by the shared code.
 */
struct CameraScreen: View {
    let box: CameraBox

    @State private var settings = false
    /// The black blink as a photo is taken: set at once, then faded out (build 15 had too short a blink to see).
    @State private var blink: Double = 0
    @State private var toast: String?
    @State private var proof = false
    @State private var proofDone = false
    @State private var firstCorner: String??

    var body: some View {
        let _ = box.watch.tick
        let camera = box.camera
        // `Watched`: SwiftUI kept what this measured part first drew, so every button stayed as it was while the camera
        // was opening until something else changed, such as a tap on Auto (Owner, build 17).
        GeometryReader { space in
            Watched(box.watch) {
                if space.size.width > space.size.height {
                    sideways(camera, space.size)
                } else {
                    upright(camera, space.size)
                }
            }
        }
        .background((camera.selfLighting ? Color(Palette.rgb(0xFFF4E0)) : Color.black).ignoresSafeArea())
        // The front camera's flash: the whole screen white while the photo is taken.
        .overlay { if camera.screenFlash { Color.white.ignoresSafeArea() } }
        .tint(.white)
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .onCameraCaptureEvent(isEnabled: camera.shutterEnabled && !camera.scan.reviewing && !camera.scan.pickerOpen) { event in
            if event.phase == .ended { press(camera) }
        }
        .onChange(of: camera.shots) { old, new in
            guard new > old else { return }
            // Build 15 (Owner: "the photo doesn't click when I click"): a blink that can be seen and a light tap in the
            // hand, as each photo is taken, whatever the Ring/Silent switch does to the sound.
            blink = 0.85
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
            Task {
                try? await Task.sleep(for: .milliseconds(70))
                withAnimation(.easeOut(duration: 0.25)) { blink = 0 }
            }
        }
        .onChange(of: camera.shotsFailed) { old, new in
            if new > old, camera.scanning { toast = camera.scan.shotFailedToast }
        }
        .onChange(of: camera.recording) { _, _ in settings = false }
        .onChange(of: camera.scanning) { _, _ in settings = false }
        // Here, not at the "+": turning the phone makes the row below anew, and the list would close with it.
        .sheet(isPresented: vaultList) { VaultPhotosSheet(box: box) }
        .onAppear { if firstCorner == nil { firstCorner = .some(camera.cornerKey) } }
        .onChange(of: camera.cornerKey) { _, key in sayWhereItWent(camera, key) }
    }

    /// Doc Scan's "From the Vault" list; a swipe down closes it as Cancel does.
    private var vaultList: Binding<Bool> {
        let scan = box.camera.scan
        return Binding(get: { scan.choosingFromVault }, set: { open in
            if !open && scan.choosingFromVault { scan.closeVaultList() }
        })
    }

    // MARK: - Layouts

    /// Every button stands at one place in every mode (Owner, build 18: "not aligned properly"): the bars are measured from
    /// the top and the bottom, and only the picture between them changes. A tall picture (Video, 16:9) keeps the full width
    /// and runs on behind the bottom buttons, as Apple's Camera does; it was made narrow, with black at both sides.
    private func upright(_ camera: IosCamera, _ size: CGSize) -> some View {
        let small: Bool = size.height < 700
        let edge: CGFloat = small ? 4 : 8
        let bar: CGFloat = 44 + edge * 2
        let note: CGFloat = small ? 30 : 36
        let bottom: CGFloat = 44 + 8 + 80 + note
        let aspect: CGFloat = CGFloat(max(camera.aspect, 0.3))
        let tall: Bool = aspect < 0.65 && !camera.scanning
        let room: CGFloat = max(120, size.height - bar - (tall ? 0 : bottom))
        let height: CGFloat = min(size.width / aspect, room)
        // How far the picture runs on behind the bottom buttons.
        let under: CGFloat = max(0, bar + height - (size.height - bottom))
        return ZStack(alignment: .top) {
            finder(camera, CGSize(width: min(size.width, height * aspect), height: height), under: under)
                .frame(maxWidth: .infinity)
                .padding(.top, bar)
            VStack(spacing: 0) {
                top(camera).padding(.horizontal, 16).padding(.vertical, edge)
                Spacer(minLength: 0)
                ZStack { if !camera.recording { modes(camera) } }.frame(height: 44)
                shutterRow(camera).padding(.horizontal, 16).padding(.top, 8)
                ZStack {
                    if camera.scanning {
                        Text(camera.scan.captureNote)
                            .font(.footnote).foregroundStyle(.white.opacity(0.7))
                            .multilineTextAlignment(.center).lineLimit(2).minimumScaleFactor(0.6)
                            .padding(.horizontal, 20)
                    }
                }
                .frame(height: note)
            }
        }
        .frame(width: size.width, height: size.height, alignment: .top)
    }

    /// The phone held sideways: the preview on the left, everything else in a column beside it.
    private func sideways(_ camera: IosCamera, _ size: CGSize) -> some View {
        let aspect: CGFloat = CGFloat(max(camera.aspect, 0.3))
        let width: CGFloat = max(120, min(size.height * aspect, size.width - 268))
        return HStack(spacing: 12) {
            finder(camera, CGSize(width: width, height: min(size.height, width / aspect)))
                .frame(maxHeight: .infinity)
            VStack(spacing: 10) {
                top(camera)
                Spacer(minLength: 0)
                if !camera.recording { modes(camera) }
                shutterRow(camera)
                Spacer(minLength: 0)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 8)
        }
    }

    // MARK: - The top bar

    private func top(_ camera: IosCamera) -> some View {
        GlassEffectContainer {
            ZStack {
                HStack(spacing: 12) {
                    if !camera.recording {
                        RoundGlassButton(name: "Close", symbol: "xmark") {
                            if camera.scan.retaking { camera.scan.cancelRetake() } else { camera.leave() }
                        }
                    }
                    Spacer(minLength: 0)
                    if camera.recording {
                        if camera.muteOffered {
                            RoundGlassButton(name: camera.muted ? "Unmute the Recording" : "Mute the Recording", symbol: camera.muted ? "mic.slash.fill" : "mic.fill") {
                                camera.toggleMute()
                            }
                        }
                        if camera.torchOffered { flash(camera) }
                    } else if camera.scanning {
                        auto(camera)
                        if camera.scanFlashOffered { flash(camera) }
                        RoundGlassButton(name: camera.scan.cardLabel, symbol: camera.scan.card > 0 ? "person.text.rectangle.fill" : "person.text.rectangle") {
                            if let words = camera.scan.toggleCard() { toast = words }
                        }
                        .tint(camera.scan.card > 0 ? Palette.ember : .white)
                    } else {
                        if camera.flashOffered || camera.torchOffered { flash(camera) }
                        RoundGlassButton(name: "Camera Settings", symbol: "slider.horizontal.3") {
                            withAnimation(.snappy(duration: 0.25)) { settings.toggle() }
                        }
                        .disabled(!camera.previewing)
                    }
                }
                if camera.recording {
                    RecordingTime(box: box)
                } else if camera.scanning {
                    Text(iphoneCase(camera.scan.captureTitle))
                        .font(.headline).foregroundStyle(.white).lineLimit(1).minimumScaleFactor(0.7)
                        .padding(.leading, 56).padding(.trailing, 170)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .dynamicTypeSize(...DynamicTypeSize.xLarge)
                        .accessibilityAddTraits(.isHeader)
                }
            }
        }
        .frame(height: 44)
    }

    private func flash(_ camera: IosCamera) -> some View {
        RoundGlassButton(name: iphoneCase(camera.flashLabel), symbol: flashSymbol(Int(camera.flashIndex))) {
            if let words = camera.nextFlash() { toast = words }
        }
        .tint(camera.flashIndex == 0 ? .white : Palette.amber)
    }

    private func flashSymbol(_ index: Int) -> String {
        switch index {
        case 1: return "bolt.badge.automatic.fill"
        case 2: return "bolt.fill"
        case 3: return "flashlight.on.fill"
        default: return box.camera.video ? "flashlight.off.fill" : "bolt.slash.fill"
        }
    }

    /// Doc Scan's Auto: filled Ember while the camera takes each page by itself.
    private func auto(_ camera: IosCamera) -> some View {
        Button {
            toast = camera.toggleAutoScan()
        } label: {
            Text("Auto").font(.subheadline.weight(.semibold)).lineLimit(1).fixedSize()
                .foregroundStyle(camera.autoScan ? Palette.onEmber : .white)
                .padding(.horizontal, 12).frame(height: 32)
                .background(camera.autoScan ? AnyShapeStyle(Palette.emberFill) : AnyShapeStyle(.white.opacity(0.14)), in: .capsule)
                .frame(minWidth: 44, minHeight: 44)
                .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .dynamicTypeSize(...DynamicTypeSize.xLarge)
        .accessibilityLabel("Auto Scan")
        .accessibilityValue(camera.autoScan ? "On" : "Off")
        .accessibilityAddTraits(.isToggle)
    }

    // MARK: - The preview and what lies on it

    private func finder(_ camera: IosCamera, _ size: CGSize, under: CGFloat = 0) -> some View {
        CameraFinder(box: box, size: size, toast: $toast)
            .overlay { Color.black.opacity(blink).allowsHitTesting(false).accessibilityHidden(true) }
            // Dark behind the buttons that lie on the picture, so they can be read on a bright one.
            .overlay(alignment: .bottom) {
                if under > 0 {
                    LinearGradient(colors: [.clear, .black.opacity(0.6)], startPoint: .top, endPoint: .bottom)
                        .frame(height: under + 40).allowsHitTesting(false).accessibilityHidden(true)
                }
            }
            .overlay { if let notice = camera.notice { noticeCard(camera, notice) } }
            .overlay(alignment: .top) { lines(camera).padding(.top, camera.scanning ? 72 : 12).padding(.horizontal, 16) }
            .overlay(alignment: .bottom) { if camera.zoomOffered && !camera.recording { zooms(camera).padding(.bottom, under + 14) } }
            .overlay(alignment: .bottom) { pageUndo(camera).padding(.bottom, under + (camera.zoomOffered ? 66 : 14)) }
            .overlay {
                if settings {
                    // A tap outside the panel closes it and does nothing else.
                    Color.black.opacity(0.001).contentShape(.rect).onTapGesture { settings = false }
                        .accessibilityLabel("Close Camera Settings").accessibilityAddTraits(.isButton)
                }
            }
            .overlay(alignment: .top) {
                if settings {
                    CameraPanel(box: box, room: size.height - under - 16)
                        .padding(.horizontal, 12).padding(.top, 8)
                        .transition(.opacity)
                }
            }
            .frame(width: size.width, height: size.height)
            .clipped()
    }

    /// Doc Scan's only page was deleted (P33.22): it can be taken back for a moment, over the picture and above the zoom
    /// buttons, so no button moves. Never under a picker.
    @ViewBuilder
    private func pageUndo(_ camera: IosCamera) -> some View {
        let scan = camera.scan
        if camera.scanning && !scan.pickerOpen, let words = scan.cameraUndoText {
            UndoBar(
                text: words,
                onUndo: { if let said = scan.undoChange() { AccessibilityNotification.Announcement(said).post() } },
                onTimeout: { scan.undoOver() }
            )
            .padding(.leading, 16)
            .environment(\.colorScheme, .dark)
            .dynamicTypeSize(...DynamicTypeSize.xxLarge)
        }
    }

    private func noticeCard(_ camera: IosCamera, _ words: String) -> some View {
        VStack(spacing: 14) {
            Text(words).font(.body).foregroundStyle(.white).multilineTextAlignment(.center)
            if camera.noticeActions {
                HStack(spacing: 10) {
                    if camera.denied {
                        Button("Settings") { camera.openSettings() }.buttonStyle(.glassProminent).tint(Palette.emberFill).foregroundStyle(Palette.onEmber)
                    }
                    Button("Try Again") { camera.retry() }.buttonStyle(.glass)
                }
            }
        }
        .padding(20)
        .background(.black.opacity(0.7), in: .rect(cornerRadius: 24))
        .padding(24)
    }

    /// What the camera has to say, over the picture, moving nothing.
    private func lines(_ camera: IosCamera) -> some View {
        VStack(spacing: 8) {
            if camera.firstCamera { firstShot(camera) }
            Group {
                if camera.focusLocked {
                    Label("Focus Locked", systemImage: "lock.fill").modifier(CameraPill())
                }
                if let line = camera.statusLine(proof: proof) {
                    Text(line).modifier(CameraPill())
                }
            }
            .allowsHitTesting(false)
        }
    }

    /// Right after setup, once (P33.22): what to do here, inside the picture, and Skip under the buttons at the top right,
    /// whose places are taken. Skip leaves as the X does; a touch anywhere else still goes to the picture.
    private func firstShot(_ camera: IosCamera) -> some View {
        VStack(spacing: 8) {
            HStack(spacing: 0) {
                Spacer(minLength: 0)
                Button { camera.leave() } label: {
                    Text(IphoneFirstRunWords.shared.SKIP).font(.body.weight(.medium)).foregroundStyle(.white)
                        .lineLimit(1).fixedSize()
                        .padding(.horizontal, 18).frame(minHeight: 44)
                        .background(.black.opacity(0.7), in: .capsule)
                        .contentShape(.capsule)
                }
                .buttonStyle(.plain)
            }
            VStack(spacing: 2) {
                Text(IphoneFirstRunWords.shared.CAMERA_TITLE).font(.subheadline.weight(.semibold))
                Text(IphoneFirstRunWords.shared.CAMERA_LINE).font(.footnote)
            }
            .foregroundStyle(.white)
            .multilineTextAlignment(.center)
            .padding(.horizontal, 14).padding(.vertical, 10)
            .frame(maxWidth: .infinity)
            .background(.black.opacity(0.7), in: .rect(cornerRadius: 18))
            .accessibilityElement(children: .combine)
            .allowsHitTesting(false)
        }
        .dynamicTypeSize(...DynamicTypeSize.xxLarge)
    }

    private func zooms(_ camera: IosCamera) -> some View {
        let labels = camera.zoomLabels
        let chosen = Int(camera.zoomIndex)
        return HStack(spacing: 4) {
            ForEach(Array(labels.enumerated()), id: \.offset) { i, label in
                Button { camera.chooseZoom(index: Int32(i)) } label: {
                    Text(label).font(.footnote.weight(.semibold).monospacedDigit()).lineLimit(1).minimumScaleFactor(0.7)
                        .foregroundStyle(.white)
                        .frame(width: 44, height: 44)
                        .background { if i == chosen { Circle().fill(.white.opacity(0.22)) } }
                        .contentShape(.circle)
                }
                .accessibilityLabel("Zoom \(label)")
                .accessibilityAddTraits(i == chosen ? .isSelected : [])
            }
        }
        .buttonStyle(.plain)
        .dynamicTypeSize(...DynamicTypeSize.xLarge)
        .padding(.horizontal, 4)
        .background(.black.opacity(0.45), in: .capsule)
    }

    // MARK: - The modes and the shutter row

    private func modes(_ camera: IosCamera) -> some View {
        let labels = camera.modeLabels
        let chosen = Int(camera.modeIndex)
        // Equal columns, so the middle one (Photo) stands exactly over the shutter.
        return HStack(spacing: 0) {
            ForEach(Array(labels.enumerated()), id: \.offset) { i, label in
                Button { camera.chooseMode(index: Int32(i)) } label: {
                    Text(iphoneCase(label)).font(.subheadline.weight(.semibold)).lineLimit(1).minimumScaleFactor(0.7)
                        .foregroundStyle(i == chosen ? Palette.onEmber : .white)
                        .padding(.horizontal, 14).frame(minHeight: 44)
                        .background { if i == chosen { Capsule().fill(Palette.emberFill).padding(.vertical, 5) } }
                        .frame(maxWidth: .infinity)
                        .contentShape(.rect)
                }
                .accessibilityAddTraits(i == chosen ? .isSelected : [])
            }
        }
        .buttonStyle(.plain)
        .dynamicTypeSize(...DynamicTypeSize.xxLarge)
        .frame(maxWidth: 330)
        .frame(height: 44)
        .opacity(camera.previewing ? 1 : 0)
        .disabled(!camera.previewing || camera.taking)
        .accessibilityHidden(!camera.previewing)
    }

    private func shutterRow(_ camera: IosCamera) -> some View {
        HStack {
            Group {
                if camera.recording {
                    RoundGlassButton(name: camera.paused ? "Resume Recording" : "Pause Recording", symbol: camera.paused ? "play.fill" : "pause.fill") {
                        camera.pauseOrResume()
                    }
                } else if camera.scanning {
                    PageStack(box: box)
                } else {
                    corner(camera)
                }
            }
            .frame(width: 76, alignment: .leading)
            Spacer(minLength: 0)
            shutter(camera)
            Spacer(minLength: 0)
            Group {
                if camera.recording {
                    if camera.snapshotOffered {
                        RoundGlassButton(name: "Take a Photo While Recording", symbol: "camera.fill") { camera.snapshot() }
                            .disabled(!camera.canSnapshot)
                    } else {
                        Color.clear.frame(width: 52, height: 52)
                    }
                } else if camera.scanning && camera.scan.hasPages {
                    Button { camera.scan.review() } label: {
                        Text(W.DONE).font(.headline).foregroundStyle(Palette.onEmber).lineLimit(1).fixedSize()
                    }
                    .buttonStyle(.glassProminent).tint(Palette.emberFill)
                    .dynamicTypeSize(...DynamicTypeSize.xLarge)
                } else if camera.switchOffered {
                    RoundGlassButton(name: "Switch Camera", symbol: "arrow.triangle.2.circlepath") { camera.switchLens() }
                        .disabled(!camera.switchEnabled)
                } else {
                    Color.clear.frame(width: 52, height: 52)
                }
            }
            .frame(width: 76, alignment: .trailing)
        }
        .frame(height: 80)
    }

    private func press(_ camera: IosCamera) {
        if camera.video { UIImpactFeedbackGenerator(style: .medium).impactOccurred() }
        camera.shutter()
    }

    private func shutter(_ camera: IosCamera) -> some View {
        Button { press(camera) } label: {
            ZStack {
                Circle().strokeBorder(.white, lineWidth: 4).frame(width: 76, height: 76)
                if camera.scanning { AutoRing(box: box) }
                if camera.recording {
                    RoundedRectangle(cornerRadius: 7).fill(Palette.rose).frame(width: 30, height: 30)
                } else if camera.countdown > 0 {
                    // The timer is running: a press stops it.
                    RoundedRectangle(cornerRadius: 7).fill(.white).frame(width: 30, height: 30)
                } else {
                    Circle().fill(camera.video ? Palette.rose : .white).frame(width: 62, height: 62)
                }
            }
            .contentShape(.circle)
        }
        .buttonStyle(.plain)
        .opacity(camera.shutterEnabled ? 1 : 0.5)
        .disabled(!camera.shutterEnabled)
        .accessibilityLabel(shutterName(camera))
    }

    private func shutterName(_ camera: IosCamera) -> String {
        if camera.recording { return "Stop Recording" }
        if camera.countdown > 0 { return "Stop the Timer" }
        if camera.video { return "Record" }
        return camera.scanning ? "Scan Page" : "Take Photo"
    }

    @ViewBuilder
    private func corner(_ camera: IosCamera) -> some View {
        if let key = camera.cornerKey {
            Button { camera.openCorner() } label: {
                ThumbView(key: key) { key, done in camera.loadCorner(key: key, onReady: done) }
                    .frame(width: 52, height: 52)
                    .clipShape(.rect(cornerRadius: 12))
                    .privacySensitive()
            }
            .buttonStyle(.plain)
            .accessibilityLabel(camera.cornerIsVideo ? "Last Video" : "Last Photo")
            .overlay(alignment: .topLeading) {
                if proof {
                    Text("Tap to open Photos").font(.footnote.weight(.semibold)).foregroundStyle(.white).fixedSize()
                        .padding(.horizontal, 10).padding(.vertical, 6)
                        .background(.black.opacity(0.7), in: .capsule)
                        .offset(y: -36)
                        .accessibilityHidden(true)
                }
            }
        } else {
            Color.clear.frame(width: 52, height: 52)
        }
    }

    /// After setup, the first capture says once where it went.
    private func sayWhereItWent(_ camera: IosCamera, _ key: String?) {
        guard camera.firstShotProof, !proofDone, let key, let first = firstCorner, first != key else { return }
        proofDone = true
        proof = true
        camera.proofShown()
        Task {
            try? await Task.sleep(for: .milliseconds(Int(camera.proofMs)))
            proof = false
        }
    }
}

/// A short line on a dark capsule over the picture.
struct CameraPill: ViewModifier {
    func body(content: Content) -> some View {
        content
            .font(.footnote.weight(.semibold)).foregroundStyle(.white).multilineTextAlignment(.center)
            .padding(.horizontal, 14).padding(.vertical, 8)
            .background(.black.opacity(0.7), in: .rect(cornerRadius: 18))
            .accessibilityAddTraits(.updatesFrequently)
    }
}

/// The recording's time in rose, grey and "Paused" while it is paused.
private struct RecordingTime: View {
    let box: CameraBox

    var body: some View {
        let _ = box.live.tick
        let camera = box.camera
        HStack(spacing: 6) {
            Circle().fill(camera.paused ? .white : Palette.rose).frame(width: 8, height: 8)
            Text(camera.paused ? "Paused · \(camera.timeText)" : camera.timeText).font(.body.weight(.semibold).monospacedDigit()).lineLimit(1)
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 12).frame(height: 30)
        .background(camera.paused ? AnyShapeStyle(.white.opacity(0.22)) : AnyShapeStyle(Palette.rose.opacity(0.28)), in: .capsule)
        .dynamicTypeSize(...DynamicTypeSize.xLarge)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(camera.paused ? "Recording paused" : "Recording")
        .accessibilityValue(camera.timeText)
    }
}

/// Auto Scan's ring: it fills round the shutter while the page is held still.
private struct AutoRing: View {
    let box: CameraBox

    var body: some View {
        let _ = box.scanLive.tick
        Circle()
            .trim(from: 0, to: box.camera.scan.autoProgress)
            .stroke(Palette.emberFill, style: StrokeStyle(lineWidth: 4, lineCap: .round))
            .rotationEffect(.degrees(-90))
            .frame(width: 72, height: 72)
            .accessibilityHidden(true)
    }
}
