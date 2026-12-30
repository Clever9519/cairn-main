import Shared
import SwiftUI
import UIKit

/*
 * P33.10b: Edit (board "edit"), crop and turn, drawn in SwiftUI over the shared `PhotoEditModel` (Owner's pick,
 * 2026-12-22). Full screen and dark: Cancel, "Edit" and Save on top; the photo with its crop frame (corner brackets to
 * resize, inside to move, thirds lines, the outside dimmed); one glass bar below (P33.24): Rotate, the shape (Free,
 * Square, 4:3, 16:9), Cover and Reset. Cover (screen 17) hides parts of the photo: a drag draws a box, Solid (chosen
 * first) or Pixelated, and Undo Box takes the last one away. Save asks "Save as
 * a Copy" (the original stays) or "Replace Original" (asked again: the original moves to Recently Deleted for 30 days).
 * The new photo is a fresh JPEG with no location or camera details. Cancel with changes asks to discard them.
 */
@MainActor
@Observable
final class EditorBox {
    let editor: IosEditor
    let watch: KotlinWatch

    init(_ editor: IosEditor) {
        self.editor = editor
        watch = KotlinWatch { editor.watched() }
    }

    func close() {
        watch.close()
        editor.close()
    }
}

struct EditTarget: Identifiable {
    let key: String
    let box: EditorBox
    let image: UIImage
    var id: String { "edit-" + key }
}

struct EditScreen: View {
    let target: EditTarget
    /// The new photo's key once a save stored it.
    let onSaved: (String) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var askSave = false
    @State private var askReplace = false
    @State private var askDiscard = false

    var body: some View {
        let _ = target.box.watch.tick
        let editor = target.box.editor
        VStack(spacing: 0) {
            topBar(editor)
            GeometryReader { space in
                CropArea(editor: editor, watch: target.box.watch, image: target.image, space: space.size)
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 12)
            if editor.covering {
                coverBar(editor)
            } else {
                bottomBar(editor)
            }
        }
        .background(Color.black.ignoresSafeArea())
        .environment(\.colorScheme, .dark)
        .statusBarHidden(true)
        .overlay {
            if editor.busy {
                ProgressView().controlSize(.large).tint(.white)
            }
        }
        .onChange(of: editor.savedKey) { _, key in
            guard let key else { return }
            onSaved(key)
            dismiss()
        }
        .onDisappear { target.box.close() }
        .confirmationDialog(W.SAVE_THE_EDIT, isPresented: $askSave, titleVisibility: .visible) {
            Button(W.SAVE_AS_COPY) { editor.save(replace: false) }
            Button(W.REPLACE_ORIGINAL, role: .destructive) {
                // Asked again once this question has gone, so the second one is not dropped while the first closes.
                Task {
                    try? await Task.sleep(for: .milliseconds(350))
                    askReplace = true
                }
            }
            Button(W.KEEP_EDITING, role: .cancel) {}
        } message: {
            Text(W.SAVED_AS_NEW)
        }
        .alert(W.REPLACE_TITLE, isPresented: $askReplace) {
            Button(W.REPLACE, role: .destructive) { editor.save(replace: true) }
            Button(W.CANCEL, role: .cancel) {}
        } message: {
            Text(editor.replaceLine)
        }
        .alert(W.DISCARD_CHANGES, isPresented: $askDiscard) {
            Button(W.DISCARD, role: .destructive) { dismiss() }
            Button(W.KEEP_EDITING, role: .cancel) {}
        } message: {
            Text(W.STAYS_AS_IT_WAS)
        }
        .alert(
            editor.error ?? "",
            isPresented: Binding(get: { editor.error != nil }, set: { if !$0 { editor.dismissError() } })
        ) {
            Button(W.OK) {
                if editor.savedAnyway { editor.acknowledge() } else { editor.dismissError() }
            }
        }
    }

    private func topBar(_ editor: IosEditor) -> some View {
        HStack {
            Button(W.CANCEL) {
                if editor.unsaved { askDiscard = true } else { dismiss() }
            }
            .disabled(editor.busy)
            Spacer()
            Text(W.EDIT).font(.headline)
            Spacer()
            Button(W.SAVE) { askSave = true }
                .buttonStyle(.glassProminent)
                .tint(Palette.emberFill)
                .disabled(editor.busy || !editor.unsaved)
        }
        .foregroundStyle(.white)
        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
        .padding(.horizontal, 16)
        .padding(.top, 10)
    }

    private func bottomBar(_ editor: IosEditor) -> some View {
        HStack(spacing: 2) {
            Button { editor.rotateRight() } label: {
                BarLabel(name: W.ROTATE, symbol: "rotate.right", color: Color.white)
            }
            .buttonStyle(.plain)
            shapeMenu(editor)
            Button { editor.toggleCovering() } label: {
                BarLabel(name: editor.coverTool, symbol: "rectangle.fill", color: Color.white)
            }
            .buttonStyle(.plain)
            resetButton(editor)
        }
        .modifier(GlassBar())
        .dynamicTypeSize(...DynamicTypeSize.xxLarge)
        .disabled(editor.busy)
        .padding(.horizontal, 20)
        .padding(.bottom, 16)
    }

    /// While covering: what a box is, the last one taken away, and back to the crop.
    private func coverBar(_ editor: IosEditor) -> some View {
        VStack(spacing: 10) {
            // Scrolls at the largest text, so the photo keeps its room.
            ViewThatFits(in: .vertical) {
                coverHelp(editor)
                ScrollView { coverHelp(editor) }
            }
            .frame(maxHeight: 90)
            HStack(spacing: 2) {
                boxKind(editor.coverSolid, symbol: "rectangle.fill", chosen: !editor.coarse) { editor.selectCoarse(on: false) }
                boxKind(editor.coverPixelated, symbol: "square.grid.3x3.fill", chosen: editor.coarse) { editor.selectCoarse(on: true) }
                Button { editor.undoCover() } label: {
                    BarLabel(name: editor.coverUndo, symbol: "arrow.uturn.backward", color: editor.canUndoCover ? Color.white : Color.white.opacity(0.35))
                }
                .buttonStyle(.plain)
                .disabled(!editor.canUndoCover)
                Button { editor.toggleCovering() } label: {
                    BarLabel(name: W.DONE, symbol: "checkmark", color: Palette.emberFill)
                }
                .buttonStyle(.plain)
            }
            .modifier(GlassBar())
            .dynamicTypeSize(...DynamicTypeSize.xxLarge)
        }
        .disabled(editor.busy)
        .padding(.horizontal, 20)
        .padding(.bottom, 16)
    }

    private func coverHelp(_ editor: IosEditor) -> some View {
        Text(editor.coverHelp)
            .font(.footnote)
            .foregroundStyle(.white.opacity(0.8))
            .multilineTextAlignment(.center)
            .fixedSize(horizontal: false, vertical: true)
    }

    private func boxKind(_ name: String, symbol: String, chosen: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            BarLabel(name: name, symbol: symbol, color: chosen ? Palette.emberFill : Color.white)
                .background(Color.white.opacity(chosen ? 0.16 : 0), in: Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(chosen ? .isSelected : [])
    }

    private func shapeMenu(_ editor: IosEditor) -> some View {
        let shapes: [String] = [W.ASPECT_FREE, W.ASPECT_SQUARE, W.ASPECT_FOUR_THREE, W.ASPECT_SIXTEEN_NINE]
        let chosen = Int(editor.aspectIndex)
        let name: String = chosen >= 0 && chosen < shapes.count ? shapes[chosen] : W.ASPECT_FREE
        return Menu {
            Picker("Shape", selection: Binding(get: { chosen }, set: { editor.selectAspect(index: Int32($0)) })) {
                ForEach(Array(shapes.enumerated()), id: \.offset) { i, shape in Text(shape).tag(i) }
            }
            .pickerStyle(.inline)
        } label: {
            BarLabel(name: name, symbol: "crop", color: Palette.emberFill)
                .background(Color.white.opacity(0.16), in: Capsule())
        }
        .tint(.white)
        .accessibilityLabel("Shape")
        .accessibilityValue(name)
    }

    private func resetButton(_ editor: IosEditor) -> some View {
        let changed: Bool = editor.changed
        return Button { editor.reset() } label: {
            BarLabel(name: W.RESET, symbol: "arrow.uturn.backward", color: changed ? Color.white : Color.white.opacity(0.35))
        }
        .buttonStyle(.plain)
        .disabled(!changed)
    }
}

/// The photo, turned as chosen and fitted to the space, with the crop frame over it.
private struct CropArea: View {
    let editor: IosEditor
    let watch: KotlinWatch
    let image: UIImage
    let space: CGSize

    @State private var grabbed: Int32?
    @State private var last: CGSize = .zero
    /// The box under the finger while the Cover tool draws one. A drag the system cancels leaves none: a dashed box
    /// that stayed would look like a cover.
    @GestureState private var drawing: CGRect? = nil
    /// The turn the picture has come to rest at; while it differs from the model's, the quarter turn is still to play.
    @State private var settled: Int?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let _ = watch.tick
        let turn = Int(editor.rotation)
        let shown = fit(CGSize(width: editor.shownWidth, height: editor.shownHeight), in: space)
        let crop = CGRect(
            x: editor.cropLeft * shown.width, y: editor.cropTop * shown.height,
            width: (editor.cropRight - editor.cropLeft) * shown.width,
            height: (editor.cropBottom - editor.cropTop) * shown.height
        )
        // The first frame after a turn is drawn as the old one, then it moves to the new: nothing jumps.
        let behind: Int = quarter(from: turn, to: settled ?? turn)
        let angle: Double = reduceMotion ? 0 : Double(behind)
        let zoom: CGFloat = reduceMotion || behind % 180 == 0 ? 1 : turnZoom(shown)
        ZStack(alignment: .topLeading) {
            Image(uiImage: image)
                .resizable()
                .frame(width: turn % 180 == 0 ? shown.width : shown.height, height: turn % 180 == 0 ? shown.height : shown.width)
                .rotationEffect(.degrees(Double(turn)))
                .frame(width: shown.width, height: shown.height)
                .privacySensitive()
                .accessibilityLabel("Photo")
            // The boxes, as they will cover the photo.
            ForEach(Array(editor.boxes.enumerated()), id: \.offset) { _, box in
                cover(box, shown)
            }
            // The outside of the frame is dimmed.
            Path { path in
                path.addRect(CGRect(origin: .zero, size: shown))
                path.addRect(crop)
            }
            .fill(Color.black.opacity(0.55), style: FillStyle(eoFill: true))
            .allowsHitTesting(false)
            CropThirds(crop: crop)
                .stroke(Color.white.opacity(grabbed == nil ? 0.35 : 0.75), lineWidth: 1)
                .animation(.easeOut(duration: 0.2), value: grabbed == nil)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
                .opacity(editor.covering ? 0 : 1)
            Rectangle()
                .strokeBorder(.white, lineWidth: 1)
                .frame(width: crop.width, height: crop.height)
                .offset(x: crop.minX, y: crop.minY)
                .allowsHitTesting(false)
                .accessibilityLabel(editor.covering ? "Draw a box to cover" : "Crop frame")
                .accessibilityActions {
                    // A box cannot be drawn with VoiceOver: one in the middle of what is kept, a third of it each way.
                    if editor.covering, shown.width > 0, shown.height > 0 {
                        Button("Add a Box in the Middle") {
                            editor.addCover(
                                u1: (crop.minX + crop.width / 3) / shown.width, v1: (crop.minY + crop.height / 3) / shown.height,
                                u2: (crop.maxX - crop.width / 3) / shown.width, v2: (crop.maxY - crop.height / 3) / shown.height
                            )
                        }
                    }
                }
            CropBrackets(crop: crop)
                .stroke(Color.white, lineWidth: 3)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
                .opacity(editor.covering ? 0 : 1)
            if editor.covering, let drawing {
                Rectangle()
                    .strokeBorder(Palette.emberFill, style: StrokeStyle(lineWidth: 2, dash: [6, 4]))
                    .frame(width: drawing.width, height: drawing.height)
                    .offset(x: drawing.minX, y: drawing.minY)
                    .allowsHitTesting(false)
            }
        }
        .frame(width: shown.width, height: shown.height)
        .contentShape(Rectangle())
        .gesture(
            DragGesture(minimumDistance: 0)
                .updating($drawing) { value, box, _ in
                    guard editor.covering else { box = nil; return }
                    let start = value.startLocation, now = value.location
                    box = CGRect(x: min(start.x, now.x), y: min(start.y, now.y), width: abs(now.x - start.x), height: abs(now.y - start.y))
                }
                .onChanged { value in
                    if editor.covering { return }
                    if grabbed == nil {
                        grabbed = handle(at: value.startLocation, crop)
                        last = .zero
                    }
                    guard let grabbed, shown.width > 0, shown.height > 0 else { return }
                    let dx = value.translation.width - last.width, dy = value.translation.height - last.height
                    last = value.translation
                    editor.drag(handle: grabbed, du: dx / shown.width, dv: dy / shown.height)
                }
                .onEnded { value in
                    if editor.covering, shown.width > 0, shown.height > 0 {
                        editor.addCover(
                            u1: value.startLocation.x / shown.width, v1: value.startLocation.y / shown.height,
                            u2: value.location.x / shown.width, v2: value.location.y / shown.height
                        )
                    }
                    grabbed = nil
                    last = .zero
                }
        )
        .rotationEffect(.degrees(angle))
        .scaleEffect(zoom)
        .opacity(reduceMotion && behind != 0 ? 0 : 1)
        .frame(width: space.width, height: space.height)
        .onAppear { settled = turn }
        .onChange(of: turn) { _, now in
            withAnimation(.easeInOut(duration: 0.3)) { settled = now }
        }
    }

    /// One box: black for Solid, a blur standing for coarse pixels.
    private func cover(_ box: IosCoverBox, _ shown: CGSize) -> some View {
        let width: CGFloat = (box.right - box.left) * shown.width
        let height: CGFloat = (box.bottom - box.top) * shown.height
        let fill: AnyShapeStyle = box.coarse ? AnyShapeStyle(.ultraThickMaterial) : AnyShapeStyle(Color.black)
        return Rectangle()
            .fill(fill)
            .overlay { Rectangle().strokeBorder(Color.white.opacity(0.5), lineWidth: 1) }
            .frame(width: width, height: height)
            .offset(x: box.left * shown.width, y: box.top * shown.height)
            .allowsHitTesting(false)
            .accessibilityLabel(box.coarse ? "Pixelated box" : "Solid box")
    }

    /// The short way from one quarter turn to another, in degrees: -90, 0, 90 or 180.
    private func quarter(from: Int, to: Int) -> Int {
        let way = ((to - from) % 360 + 360) % 360
        return way == 270 ? -90 : way
    }

    /// How large the turned picture was before a quarter turn, against how large it is now.
    private func turnZoom(_ shown: CGSize) -> CGFloat {
        let before = fit(CGSize(width: editor.shownHeight, height: editor.shownWidth), in: space)
        return shown.height > 0 ? before.width / shown.height : 1
    }

    /// The largest size of [size]'s shape that fits [space].
    private func fit(_ size: CGSize, in space: CGSize) -> CGSize {
        guard size.width > 0, size.height > 0, space.width > 0, space.height > 0 else { return .zero }
        let scale = min(space.width / size.width, space.height / size.height)
        return CGSize(width: size.width * scale, height: size.height * scale)
    }

    /// 0 top left, 1 top right, 2 bottom left, 3 bottom right (the shared model's order).
    private func cornerPoint(_ corner: Int, _ crop: CGRect) -> CGPoint {
        switch corner {
        case 0: return CGPoint(x: crop.minX, y: crop.minY)
        case 1: return CGPoint(x: crop.maxX, y: crop.minY)
        case 2: return CGPoint(x: crop.minX, y: crop.maxY)
        default: return CGPoint(x: crop.maxX, y: crop.maxY)
        }
    }

    /// The corner within reach of [point] (0 to 3), else 4 inside the frame (move it), else nothing.
    private func handle(at point: CGPoint, _ crop: CGRect) -> Int32? {
        // 32 pt round each corner: a 64 pt touch area.
        let reach: CGFloat = 32
        var best: (Int, CGFloat)?
        for corner in 0..<4 {
            let c = cornerPoint(corner, crop)
            let distance = hypot(c.x - point.x, c.y - point.y)
            if distance <= reach, distance < (best?.1 ?? .infinity) { best = (corner, distance) }
        }
        if let best { return Int32(best.0) }
        return crop.contains(point) ? 4 : nil
    }
}

/// Two lines each way that cut the frame in thirds.
private struct CropThirds: Shape {
    let crop: CGRect

    func path(in rect: CGRect) -> Path {
        var path = Path()
        for third in 1...2 {
            let part = CGFloat(third) / 3
            let x: CGFloat = crop.minX + crop.width * part
            let y: CGFloat = crop.minY + crop.height * part
            path.move(to: CGPoint(x: x, y: crop.minY))
            path.addLine(to: CGPoint(x: x, y: crop.maxY))
            path.move(to: CGPoint(x: crop.minX, y: y))
            path.addLine(to: CGPoint(x: crop.maxX, y: y))
        }
        return path
    }
}

/// The white L at each corner of the frame, just outside its thin border.
private struct CropBrackets: Shape {
    let crop: CGRect

    func path(in rect: CGRect) -> Path {
        let out = crop.insetBy(dx: -1.5, dy: -1.5)
        let long: CGFloat = min(22, min(out.width, out.height) / 2)
        var path = Path()
        corner(&path, CGPoint(x: out.minX, y: out.minY), long, long)
        corner(&path, CGPoint(x: out.maxX, y: out.minY), -long, long)
        corner(&path, CGPoint(x: out.minX, y: out.maxY), long, -long)
        corner(&path, CGPoint(x: out.maxX, y: out.maxY), -long, -long)
        return path
    }

    private func corner(_ path: inout Path, _ at: CGPoint, _ dx: CGFloat, _ dy: CGFloat) {
        path.move(to: CGPoint(x: at.x + dx, y: at.y))
        path.addLine(to: at)
        path.addLine(to: CGPoint(x: at.x, y: at.y + dy))
    }
}
