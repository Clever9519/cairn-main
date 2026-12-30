import SwiftUI

/// The camera's layout only. The picture is drawn: the simulator has no camera, and nothing here records.
/// `-screen camerarec` shows a video being recorded, `-screen camerasettings` the settings panel (P33.8).
struct CameraScreen: View {
    @Environment(AppModel.self) private var model
    @State private var mode = Start.screen == "camerarec" ? "Video" : "Photo"
    @State private var zoom = "1"
    @State private var flash = false
    @State private var blink = false
    @State private var recording = Start.screen == "camerarec"
    @State private var settings = Start.screen == "camerasettings"
    @State private var grid = "Off"
    @State private var level = true
    @State private var timer = "Off"
    @State private var ratio = "4:3"
    @State private var quality = "1080p"
    @State private var sounds = false

    var body: some View {
        GeometryReader { space in
            let small = space.size.height < 700
            let finder = min(space.size.width * 4 / 3, space.size.height - (small ? 214 : 230))
            VStack(spacing: 0) {
                top.padding(.horizontal, 16).padding(.vertical, small ? 4 : 8)
                ZStack(alignment: .bottom) {
                    Color.black
                    Image(uiImage: MadeUp.image(3, large: true)).resizable().scaledToFill()
                        .frame(width: space.size.width, height: finder)
                        .clipped()
                        .overlay { if blink { Color.black } }
                        .overlay { if grid == "Thirds" { thirds } }
                        .overlay(alignment: .bottom) { if !recording { zooms.padding(.bottom, 14) } }
                        .accessibilityLabel("Viewfinder")
                }
                .frame(height: finder)
                .overlay(alignment: .top) { if settings { panel.padding(.horizontal, 12).padding(.top, 8) } }
                Spacer(minLength: 8)
                if recording { Color.clear.frame(height: 44) } else { modes }
                Spacer(minLength: 8)
                shutterRow.padding(.horizontal, 28)
                Spacer(minLength: small ? 6 : 16)
            }
        }
        .background(Color.black.ignoresSafeArea())
        .environment(\.colorScheme, .dark)
        .statusBarHidden(false)
        .tint(.white)
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
    }

    private var top: some View {
        GlassEffectContainer {
            HStack(spacing: 12) {
                if recording {
                    Spacer()
                    // Like Apple's: the time in rose, nothing else to press while it records.
                    HStack(spacing: 6) {
                        Circle().fill(Palette.rose).frame(width: 8, height: 8)
                        Text("00:12").font(.body.weight(.semibold).monospacedDigit())
                    }
                    .padding(.horizontal, 12).frame(height: 30)
                    .background(Palette.rose.opacity(0.28), in: .capsule)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel("Recording, 12 seconds")
                    Spacer()
                } else {
                    RoundGlassButton(name: "Close", symbol: "xmark") { model.cameraShown = false }
                    Spacer()
                    RoundGlassButton(name: flash ? "Flash On" : "Flash Off", symbol: flash ? "bolt.fill" : "bolt.slash.fill") { flash.toggle() }
                    RoundGlassButton(name: "Camera Settings", symbol: "slider.horizontal.3") { settings.toggle() }
                }
            }
        }
        .frame(height: 44)
    }

    /// The settings panel: glass over the viewfinder, the camera's floating layer (plan §4.1). The same choices as
    /// Android's CameraChoices, in Apple's words.
    private var panel: some View {
        VStack(spacing: 0) {
            choice("Grid", "grid", $grid, ["Off", "Thirds", "Quarters", "Golden"])
            Divider()
            choice("Self-Timer", "timer", $timer, ["Off", "3 s", "5 s", "8 s", "10 s"])
            Divider()
            choice("Aspect Ratio", "aspectratio", $ratio, ["4:3", "16:9"])
            Divider()
            choice("Video Quality", "video", $quality, ["720p", "1080p", "4K"])
            Divider()
            Toggle(isOn: $level) { Label("Level", systemImage: "level") }.frame(minHeight: 44)
            Divider()
            Toggle(isOn: $sounds) { Label("Camera Sounds", systemImage: "speaker.wave.2") }.frame(minHeight: 44)
        }
        .tint(Palette.switchOn)
        .padding(.horizontal, 16).padding(.vertical, 4)
        .glassEffect(in: .rect(cornerRadius: 26))
        .frame(maxWidth: 420)
    }

    private func choice(_ name: String, _ symbol: String, _ value: Binding<String>, _ options: [String]) -> some View {
        // Outside a List a menu picker shows only its value (board build 1), so the name is drawn beside it.
        LabeledContent {
            Picker(name, selection: value) { ForEach(options, id: \.self) { Text($0) } }.pickerStyle(.menu).labelsHidden()
        } label: { Label(name, systemImage: symbol) }
        .frame(minHeight: 44)
    }

    private var thirds: some View {
        Canvas { c, size in
            var p = Path()
            for i in 1...2 {
                p.move(to: CGPoint(x: size.width * Double(i) / 3, y: 0)); p.addLine(to: CGPoint(x: size.width * Double(i) / 3, y: size.height))
                p.move(to: CGPoint(x: 0, y: size.height * Double(i) / 3)); p.addLine(to: CGPoint(x: size.width, y: size.height * Double(i) / 3))
            }
            c.stroke(p, with: .color(.white.opacity(0.45)), lineWidth: 0.7)
        }
        .allowsHitTesting(false).accessibilityHidden(true)
    }

    private var zooms: some View {
        HStack(spacing: 4) {
            ForEach([".5", "1", "2"], id: \.self) { z in
                Button { zoom = z } label: {
                    Text(z == zoom ? "\(z)×" : z).font(.footnote.weight(.semibold).monospacedDigit())
                        .foregroundStyle(.white)
                        .frame(width: 44, height: 44)
                        .background { if z == zoom { Circle().fill(.white.opacity(0.22)) } }
                        .contentShape(.circle)
                }
                .accessibilityLabel("Zoom \(z)").accessibilityAddTraits(z == zoom ? .isSelected : [])
            }
        }
        .dynamicTypeSize(...DynamicTypeSize.xLarge)
        .padding(.horizontal, 4)
        .background(.black.opacity(0.45), in: .capsule)
    }

    private var modes: some View {
        HStack(spacing: 4) {
            ForEach(["Video", "Photo", "Doc Scan"], id: \.self) { m in
                Button { mode = m } label: {
                    Text(m).font(.subheadline.weight(.semibold)).lineLimit(1).fixedSize()
                        .foregroundStyle(m == mode ? Palette.onEmber : .white)
                        .padding(.horizontal, 16).frame(minHeight: 44)
                        .background { if m == mode { Capsule().fill(Palette.emberFill).padding(.vertical, 5) } }
                        .contentShape(.capsule)
                }
                .accessibilityAddTraits(m == mode ? .isSelected : [])
            }
        }
    }

    private var shutterRow: some View {
        HStack {
            Button { model.cameraShown = false } label: {
                Image(uiImage: MadeUp.image(0)).resizable().scaledToFill().frame(width: 52, height: 52).clipShape(.rect(cornerRadius: 12))
            }
            .accessibilityLabel("Last photo")
            .opacity(recording ? 0 : 1).disabled(recording)
            Spacer()
            Button {
                if mode == "Video" { recording.toggle(); return }
                blink = true
                Task { try? await Task.sleep(for: .milliseconds(90)); blink = false }
            } label: {
                ZStack {
                    Circle().strokeBorder(.white, lineWidth: 4).frame(width: 76, height: 76)
                    if recording {
                        RoundedRectangle(cornerRadius: 7).fill(Palette.rose).frame(width: 30, height: 30)
                    } else {
                        Circle().fill(mode == "Video" ? Palette.rose : .white).frame(width: 62, height: 62)
                    }
                }
            }
            .accessibilityLabel(recording ? "Stop Recording" : mode == "Video" ? "Record" : mode == "Photo" ? "Take Photo" : "Scan Page")
            Spacer()
            RoundGlassButton(name: "Switch Camera", symbol: "arrow.triangle.2.circlepath") {}
                .frame(width: 52)
                .opacity(recording ? 0 : 1).disabled(recording)
        }
        .buttonStyle(.plain)
    }
}
