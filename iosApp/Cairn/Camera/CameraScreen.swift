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
        .onCameraCaptureEvent(isEnabled: camera.shutterEnabled && !camera.scan.reviewing) { event in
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
        .onAppear { if firstCorner == nil { firstCorner = .some(camera.cornerKey) } }
        .onChange(of: camera.cornerKey) { _, key in sayWhereItWent(camera, key) }
    }

    // MARK: - Layouts

    private func upright(_ camera: IosCamera, _ size: CGSize) -> some View {
        let small = size.height < 700
        // What the bars and buttons need; the preview has the rest, in its own shape.
        let bars: CGFloat = small ? 214 : 230
        let scanRow: CGFloat = camera.scanning ? 32 : 0
        let controls: CGFloat = bars + scanRow
        let aspect: CGFloat = CGFloat(max(camera.aspect, 0.3))
        let height: CGFloat = max(120, min(size.width / aspect, size.height - controls))
        return VStack(spacing: 0) {
            top(camera).padding(.horizontal, 16).padding(.vertical, small ? 4 : 8)
            finder(camera, CGSize(width: min(size.width, height * aspect), height: height))
                .frame(maxWidth: .infinity)
            Spacer(minLength: 8)
            if camera.recording { Color.clear.frame(height: 44) } else { modes(camera) }
            Spacer(minLength: 8)
            shutterRow(camera).padding(.horizontal, 28)
            if camera.scanning {
                Text(camera.scan.captureNote)
                    .font(.footnote).foregroundStyle(.white.opacity(0.7))
                    .multilineTextAlignment(.center).lineLimit(2).minimumScaleFactor(0.8)
                    .padding(.horizontal, 20).padding(.top, 6)
            }
            Spacer(minLength: small ? 6 : 16)
        }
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

    private func finder(_ camera: IosCamera, _ size: CGSize) -> some View {
        CameraFinder(box: box, size: size, toast: $toast)
            .overlay { Color.black.opacity(blink).allowsHitTesting(false).accessibilityHidden(true) }
            .overlay { if let notice = camera.notice { noticeCard(camera, notice) } }
            .overlay(alignment: .top) { lines(camera).padding(.top, camera.scanning ? 72 : 12).padding(.horizontal, 16) }
            .overlay(alignment: .bottom) { if camera.zoomOffered && !camera.recording { zooms(camera).padding(.bottom, 14) } }
            .overlay {
                if settings {
                    // A tap outside the panel closes it and does nothing else.
                    Color.black.opacity(0.001).contentShape(.rect).onTapGesture { settings = false }
                        .accessibilityLabel("Close Camera Settings").accessibilityAddTraits(.isButton)
                }
            }
            .overlay(alignment: .top) {
                if settings {
                    CameraPanel(box: box, room: size.height - 16)
                        .padding(.horizontal, 12).padding(.top, 8)
                        .transition(.opacity)
                }
            }
            .frame(width: size.width, height: size.height)
            .clipped()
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
            if camera.firstCamera {
                Text("Vault ready. Take your first private photo.").modifier(CameraPill())
            }
            if camera.focusLocked {
                Label("Focus Locked", systemImage: "lock.fill").modifier(CameraPill())
            }
            if let line = camera.statusLine(proof: proof) {
                Text(line).modifier(CameraPill())
            }
        }
        .allowsHitTesting(false)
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
        return HStack(spacing: 4) {
            ForEach(Array(labels.enumerated()), id: \.offset) { i, label in
                Button { camera.chooseMode(index: Int32(i)) } label: {
                    Text(iphoneCase(label)).font(.subheadline.weight(.semibold)).lineLimit(1).fixedSize()
                        .foregroundStyle(i == chosen ? Palette.onEmber : .white)
                        .padding(.horizontal, 16).frame(minHeight: 44)
                        .background { if i == chosen { Capsule().fill(Palette.emberFill).padding(.vertical, 5) } }
                        .contentShape(.capsule)
                }
                .accessibilityAddTraits(i == chosen ? .isSelected : [])
            }
        }
        .buttonStyle(.plain)
        .dynamicTypeSize(...DynamicTypeSize.xxLarge)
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

/// The pages taken so far, stacked, with their count; a tap opens them.
private struct PageStack: View {
    let box: CameraBox

    var body: some View {
        let _ = box.watch.tick
        let scan = box.camera.scan
        let pages = scan.stack
        if pages.isEmpty {
            RoundedRectangle(cornerRadius: 8)
                .strokeBorder(.white.opacity(0.4), style: StrokeStyle(lineWidth: 1.5, dash: [4, 4]))
                .frame(width: 44, height: 56)
                .accessibilityHidden(true)
        } else {
            Button { scan.review() } label: {
                ZStack {
                    ForEach(Array(pages.enumerated()), id: \.element.id) { i, page in
                        Color(.secondarySystemFill)
                            .overlay { if let picture = page.picture { Image(uiImage: picture).resizable().scaledToFill() } }
                            .frame(width: 44, height: 56)
                            .clipShape(.rect(cornerRadius: 8))
                            .overlay { RoundedRectangle(cornerRadius: 8).strokeBorder(.white.opacity(0.8), lineWidth: 1) }
                            .rotationEffect(.degrees(Double(i - pages.count + 1) * 6))
                    }
                }
                .overlay(alignment: .topTrailing) {
                    Text("\(scan.pageTotal)").font(.caption.weight(.bold).monospacedDigit()).foregroundStyle(Palette.onEmber)
                        .frame(minWidth: 22, minHeight: 22)
                        .background(Palette.emberFill, in: .capsule)
                        .offset(x: 8, y: -8)
                        .dynamicTypeSize(...DynamicTypeSize.large)
                }
                .privacySensitive()
                .contentShape(.rect)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Pages Taken")
            .accessibilityValue("\(scan.pageTotal)")
        }
    }
}
