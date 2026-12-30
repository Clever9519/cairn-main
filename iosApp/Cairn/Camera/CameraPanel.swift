import Shared
import SwiftUI

/*
 * P33.11: the camera's settings (board 3 "camera-settings"): glass over the preview, each row with its name and its value.
 * The choices are Android's, in Apple's words, and are kept in the vault (`CameraSettingsStore`). Photo and Video each show
 * their own, split as Android's quick settings are (Owner, build 19); Doc Scan has none, as there. It scrolls when the
 * phone is short or the text is large. Outside a List a menu picker shows only its value, so the name is drawn beside it.
 */
struct CameraPanel: View {
    let box: CameraBox
    let room: CGFloat

    @State private var tall: CGFloat = 320

    var body: some View {
        let _ = box.watch.tick
        let camera = box.camera
        ScrollView {
            VStack(spacing: 0) {
                if camera.video { video(camera) } else { photo(camera) }
                // What works in both.
                row("Camera Sounds", "speaker.wave.2", camera.soundsOn) { camera.chooseSounds(on: $0) }
                choice("Focus Hold", "scope", camera.focusTimeoutLabels, Int(camera.focusTimeoutIndex)) { camera.chooseFocusTimeout(index: Int32($0)) }
            }
            .padding(.horizontal, 16).padding(.vertical, 4)
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { tall = $0 }
        }
        .scrollBounceBehavior(.basedOnSize)
        .frame(height: min(tall, max(room, 120)))
        .tint(Palette.switchOn)
        .foregroundStyle(.white)
        .glassEffect(in: .rect(cornerRadius: 26))
        .frame(maxWidth: 420)
    }

    @ViewBuilder
    private func photo(_ camera: IosCamera) -> some View {
        choice("Grid", "grid", ["Off", "3×3", "4×4", "Golden"], Int(camera.gridIndex)) { camera.chooseGrid(index: Int32($0)) }
        choice("Self-Timer", "timer", camera.timerLabels, Int(camera.timerIndex)) { camera.chooseTimer(index: Int32($0)) }
        choice("Aspect Ratio", "aspectratio", ["4:3", "16:9"], Int(camera.ratioIndex)) { camera.chooseRatio(index: Int32($0)) }
        row("Level", "level", camera.levelOn) { camera.chooseLevel(on: $0) }
        row("Mirror Front Photos", "arrow.left.and.right.righttriangle.left.righttriangle.right", camera.mirrorPhotos) { camera.chooseMirrorPhotos(on: $0) }
        row("Front Light", "sun.max", camera.selfLight) { camera.chooseSelfLight(on: $0) }
    }

    @ViewBuilder
    private func video(_ camera: IosCamera) -> some View {
        quality(camera)
        row("Record Sound", "mic", camera.sound) { _ in camera.toggleSound() }
        if camera.fps60Offered { row("60 fps", "speedometer", camera.fps60) { _ in camera.toggleFps60() } }
        if camera.steadyOffered { row("Stabilization", "video.badge.waveform", camera.steady) { _ in camera.toggleSteady() } }
        row("Mirror Front Videos", "arrow.left.and.right.righttriangle.left.righttriangle.right", camera.mirrorVideos) { camera.chooseMirrorVideos(on: $0) }
    }

    private func quality(_ camera: IosCamera) -> some View {
        let places = camera.qualityPlaces.map { $0.intValue }
        return line("Video Quality", "video") {
            Picker("Video Quality", selection: Binding(get: { Int(camera.qualityIndex) }, set: { camera.chooseQuality(place: Int32($0)) })) {
                ForEach(places, id: \.self) { Text(camera.qualityLabel(place: Int32($0))).tag($0) }
            }
            .pickerStyle(.menu).labelsHidden().tint(.white)
        }
    }

    private func choice(_ name: String, _ symbol: String, _ options: [String], _ chosen: Int, _ choose: @escaping (Int) -> Void) -> some View {
        line(name, symbol) {
            Picker(name, selection: Binding(get: { chosen }, set: { choose($0) })) {
                ForEach(Array(options.enumerated()), id: \.offset) { i, words in Text(words).tag(i) }
            }
            .pickerStyle(.menu).labelsHidden().tint(.white)
        }
    }

    private func line(_ name: String, _ symbol: String, @ViewBuilder _ value: () -> some View) -> some View {
        VStack(spacing: 0) {
            LabeledContent { value() } label: { Label(name, systemImage: symbol) }.frame(minHeight: 44)
            Divider()
        }
    }

    private func row(_ name: String, _ symbol: String, _ on: Bool, _ change: @escaping (Bool) -> Void) -> some View {
        VStack(spacing: 0) {
            Toggle(isOn: Binding(get: { on }, set: { change($0) })) { Label(name, systemImage: symbol) }.frame(minHeight: 44)
            Divider()
        }
    }
}
