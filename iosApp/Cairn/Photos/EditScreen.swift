import Shared
import SwiftUI
import UIKit

/*
 * P33.10b: Edit (board "edit"), crop and turn, drawn in SwiftUI over the shared `PhotoEditModel` (Owner's pick,
 * 2026-12-22). Full screen and dark: Cancel, "Edit" and Save on top; the photo with its crop frame (corners to resize,
 * inside to move, the outside dimmed); Rotate, the shapes (Free, Square, 4:3, 16:9) and Reset below. Save asks "Save as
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
            bottomBar(editor)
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
            Text(W.REPLACE_LINE)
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
        .padding(.horizontal, 16)
        .padding(.top, 10)
    }

    private func bottomBar(_ editor: IosEditor) -> some View {
        VStack(spacing: 14) {
            Picker(W.EDIT, selection: Binding(get: { Int(editor.aspectIndex) }, set: { editor.selectAspect(index: Int32($0)) })) {
                Text(W.ASPECT_FREE).tag(0)
                Text(W.ASPECT_SQUARE).tag(1)
                Text(W.ASPECT_FOUR_THREE).tag(2)
                Text(W.ASPECT_SIXTEEN_NINE).tag(3)
            }
            .pickerStyle(.segmented)
            .disabled(editor.busy)
            HStack {
                Button(W.ROTATE, systemImage: "rotate.right") { editor.rotateRight() }
                    .buttonStyle(.glass)
                Spacer()
                Button(W.RESET) { editor.reset() }
                    .buttonStyle(.glass)
                    .disabled(!editor.changed)
            }
            .disabled(editor.busy)
        }
        .padding(.horizontal, 20)
        .padding(.bottom, 16)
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

    var body: some View {
        let _ = watch.tick
        let turn = Int(editor.rotation)
        let shown = fit(CGSize(width: editor.shownWidth, height: editor.shownHeight), in: space)
        let crop = CGRect(
            x: editor.cropLeft * shown.width, y: editor.cropTop * shown.height,
            width: (editor.cropRight - editor.cropLeft) * shown.width,
            height: (editor.cropBottom - editor.cropTop) * shown.height
        )
        ZStack(alignment: .topLeading) {
            Image(uiImage: image)
                .resizable()
                .frame(width: turn % 180 == 0 ? shown.width : shown.height, height: turn % 180 == 0 ? shown.height : shown.width)
                .rotationEffect(.degrees(Double(turn)))
                .frame(width: shown.width, height: shown.height)
                .privacySensitive()
                .accessibilityLabel("Photo")
            // The outside of the frame is dimmed.
            Path { path in
                path.addRect(CGRect(origin: .zero, size: shown))
                path.addRect(crop)
            }
            .fill(Color.black.opacity(0.55), style: FillStyle(eoFill: true))
            .allowsHitTesting(false)
            Rectangle()
                .strokeBorder(.white, lineWidth: 1.5)
                .frame(width: crop.width, height: crop.height)
                .offset(x: crop.minX, y: crop.minY)
                .allowsHitTesting(false)
                .accessibilityLabel("Crop frame")
            ForEach(0..<4, id: \.self) { corner in
                let point = cornerPoint(corner, crop)
                RoundedRectangle(cornerRadius: 2)
                    .fill(.white)
                    .frame(width: 22, height: 22)
                    .offset(x: point.x - 11, y: point.y - 11)
                    .allowsHitTesting(false)
            }
        }
        .frame(width: shown.width, height: shown.height)
        .contentShape(Rectangle())
        .gesture(
            DragGesture(minimumDistance: 0)
                .onChanged { value in
                    if grabbed == nil {
                        grabbed = handle(at: value.startLocation, crop)
                        last = .zero
                    }
                    guard let grabbed, shown.width > 0, shown.height > 0 else { return }
                    let dx = value.translation.width - last.width, dy = value.translation.height - last.height
                    last = value.translation
                    editor.drag(handle: grabbed, du: dx / shown.width, dv: dy / shown.height)
                }
                .onEnded { _ in
                    grabbed = nil
                    last = .zero
                }
        )
        .frame(width: space.width, height: space.height)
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
