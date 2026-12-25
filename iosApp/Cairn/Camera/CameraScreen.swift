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
        // Build 20 (Owner: "if it takes a long time, just switch off the sideways for now"): the app stays upright, so
        // the camera has one layout. As in Apple's Camera, only the round buttons turn with the phone, and photos and
        // videos are still saved the way the phone was held (the engine's rotation coordinator reads the phone, not the
        // screen). A proper sideways layout is for a later update.
        GeometryReader { space in
            Watched(box.watch) {
                upright(camera, space.size)
            }
        }
        .onAppear { PhoneTurn.shared.start() }
        .onDisappear { PhoneTurn.shared.stop() }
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
        // The panel holds the settings of one mode.
        .onChange(of: camera.video) { _, _ in settings = false }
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

    /// The buttons and the picture stand at one place in every mode (Owner, builds 18 and 19): the bars are measured from
    /// the top and the bottom, and the picture between them is always 3:4, never behind the shutter. Video fills it, so a
    /// video holds a little more above and below than is shown; in 16:9 what a photo leaves out at the sides is dark.
    private func upright(_ camera: IosCamera, _ size: CGSize) -> some View {
        let small: Bool = size.height < 700
        let edge: CGFloat = small ? 4 : 8
        let bar: CGFloat = 44 + edge * 2
        let note: CGFloat = small ? 30 : 36
        let bottom: CGFloat = 44 + 8 + 80 + note
        let room: CGFloat = max(120, size.height - bar - bottom)
        let height: CGFloat = min(size.width * 4 / 3, room)
        return ZStack(alignment: .top) {
            finder(camera, CGSize(width: height * 3 / 4, height: height))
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

    // MARK: - The top bar

    private func top(_ camera: IosCamera) -> some View {
        GlassEffectContainer {
            ZStack {
                HStack(spacing: 12) {
                    if !camera.recording {
                        RoundGlassButton(name: "Close", symbol: "xmark") {
                            if camera.scan.retaking { camera.scan.cancelRetake() } else { camera.leave() }
                        }
                        .turnsWithPhone()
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
                        // Build 22: full brightness while the lens opens (no grey that then snaps on); touch waits.
                        .disabled(!camera.previewing && !camera.opening)
                        .allowsHitTesting(camera.previewing)
                        .turnsWithPhone()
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
        .turnsWithPhone()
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
            .overlay(alignment: .bottom) {
                // Build 22: the zoom buttons fade in with the picture rather than popping on before it.
                ZStack { if camera.zoomOffered && !camera.recording { zooms(camera).padding(.bottom, 14).transition(.opacity) } }
                    .animation(.easeOut(duration: 0.25), value: camera.zoomOffered && !camera.recording)
            }
            .overlay(alignment: .bottom) { pageUndo(camera).padding(.bottom, camera.zoomOffered ? 66 : 14) }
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

    /// Kept while a lens opens, so the bar does not blink; it takes no touch until there is a picture.
    private func modes(_ camera: IosCamera) -> some View {
        let labels: [String] = camera.modeLabels.map { iphoneCase($0) }
        let shown: Bool = camera.previewing || camera.opening
        return ModeBar(labels: labels, chosen: Int(camera.modeIndex)) { i in camera.chooseMode(index: Int32(i)) }
            .dynamicTypeSize(...DynamicTypeSize.xxLarge)
            .opacity(shown ? 1 : 0)
            .disabled(!camera.previewing || camera.taking)
            .accessibilityHidden(!shown)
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
                    corner(camera).turnsWithPhone()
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
                        .disabled(!camera.switchEnabled && !camera.opening)
                        .allowsHitTesting(camera.switchEnabled)
                        .turnsWithPhone()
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
        // Build 22 (Owner's recording: grey for half a second, then white): ready-looking while the lens opens.
        .opacity(camera.shutterEnabled || camera.opening ? 1 : 0.5)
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

/// Video, Photo and Doc Scan on one tight bar (Owner, build 22: "tighter bar, animation should be same as we have for
/// navigation bar in photos page"). The Photos tab bar is the system's own, so its highlight moves as the system's
/// segmented control does: this is that control, not a copy of its motion. Equal places, so Photo stays exactly over the
/// shutter (build 19); the modes not chosen are dimmer, and each change ticks. A note's camera has no Doc Scan: its place
/// stays empty and the bar ends before it.
private struct ModeBar: View {
    let labels: [String]
    let chosen: Int
    let choose: (Int) -> Void

    @ScaledMetric(relativeTo: .footnote) private var place: CGFloat = 78
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        HStack(spacing: 0) {
            ModeSegments(labels: labels, chosen: chosen, animate: !reduceMotion, choose: choose)
                .frame(width: place * CGFloat(labels.count))
            if labels.count == 2 { Color.clear.frame(width: place, height: 1) }
        }
        .frame(width: place * 3, height: 44)
        .sensoryFeedback(.selection, trigger: chosen)
    }
}

/// The system's segmented control, dark, with equal segments: its thumb is the same Liquid Glass lens as the tab bar's.
private struct ModeSegments: UIViewRepresentable {
    let labels: [String]
    let chosen: Int
    let animate: Bool
    let choose: (Int) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(choose: choose) }

    func makeUIView(context: Context) -> UISegmentedControl {
        let control = UISegmentedControl(items: labels)
        control.overrideUserInterfaceStyle = .dark
        control.apportionsSegmentWidthsByContent = false
        let font = UIFontMetrics(forTextStyle: .footnote).scaledFont(for: .systemFont(ofSize: 13, weight: .semibold), maximumPointSize: 19)
        control.setTitleTextAttributes([.font: font, .foregroundColor: UIColor.white.withAlphaComponent(0.7)], for: .normal)
        control.setTitleTextAttributes([.font: font, .foregroundColor: UIColor.white], for: .selected)
        control.selectedSegmentIndex = chosen
        control.addTarget(context.coordinator, action: #selector(Coordinator.changed(_:)), for: .valueChanged)
        control.setContentHuggingPriority(.defaultLow, for: .horizontal)
        return control
    }

    func updateUIView(_ control: UISegmentedControl, context: Context) {
        context.coordinator.choose = choose
        let now: [String] = (0..<control.numberOfSegments).map { control.titleForSegment(at: $0) ?? "" }
        if now != labels {
            control.removeAllSegments()
            for (i, label) in labels.enumerated() { control.insertSegment(withTitle: label, at: i, animated: false) }
        }
        // Not isEnabled: that greys the bar at every shot and every lens change.
        control.isUserInteractionEnabled = context.environment.isEnabled
        guard control.selectedSegmentIndex != chosen else { return }
        // A swipe on the picture moves the thumb as a tap does.
        if animate {
            UIView.animate(withDuration: 0.3, delay: 0, options: [.curveEaseInOut, .allowUserInteraction]) {
                control.selectedSegmentIndex = chosen
                control.layoutIfNeeded()
            }
        } else {
            control.selectedSegmentIndex = chosen
        }
    }

    @MainActor
    final class Coordinator: NSObject {
        var choose: (Int) -> Void
        init(choose: @escaping (Int) -> Void) { self.choose = choose }

        @objc func changed(_ control: UISegmentedControl) {
            choose(control.selectedSegmentIndex)
        }
    }
}

/// Which way the phone is held, for the camera's round buttons (Apple's Camera turns only those). Upside down and flat
/// keep the last way. Read from the phone's own sensor notices while the camera is open.
@MainActor
@Observable
final class PhoneTurn {
    static let shared = PhoneTurn()
    /// Degrees to turn a button by, so it reads upright to the person holding the phone.
    private(set) var angle: Double = 0
    @ObservationIgnored private var watcher: NSObjectProtocol?

    func start() {
        guard watcher == nil else { return }
        UIDevice.current.beginGeneratingDeviceOrientationNotifications()
        read()
        watcher = NotificationCenter.default.addObserver(
            forName: UIDevice.orientationDidChangeNotification, object: nil, queue: .main
        ) { _ in
            MainActor.assumeIsolated { PhoneTurn.shared.read() }
        }
    }

    func stop() {
        guard let watcher else { return }
        NotificationCenter.default.removeObserver(watcher)
        self.watcher = nil
        UIDevice.current.endGeneratingDeviceOrientationNotifications()
        angle = 0
    }

    private func read() {
        switch UIDevice.current.orientation {
        case .portrait: angle = 0
        case .landscapeLeft: angle = 90
        case .landscapeRight: angle = -90
        default: break
        }
    }
}

private struct TurnsWithPhone: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func body(content: Content) -> some View {
        content
            .rotationEffect(.degrees(PhoneTurn.shared.angle))
            .animation(reduceMotion ? nil : .snappy(duration: 0.3), value: PhoneTurn.shared.angle)
    }
}

extension View {
    /// Turns with the phone while the screen stays upright, as Apple's Camera does with its round buttons.
    func turnsWithPhone() -> some View { modifier(TurnsWithPhone()) }
}
