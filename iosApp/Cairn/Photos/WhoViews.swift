import Shared
import SwiftUI
import UIKit

/*
 * Screen 14, "Who Is This?" (Android's corrections, through `IosWho`): the photo with a ring round each face and the
 * faces in a row below; a tap on either opens the name sheet. With one face the sheet opens at once, with none it
 * asks who the photo goes to. Android's question before someone hidden is shown again, and Undo after a change.
 * The names typed live in `WhoBox`, so a fold or a turn keeps them; everything goes with the viewer and at a lock.
 */

@MainActor
@Observable
final class WhoBox {
    let who: IosWho
    let watch: KotlinWatch
    /// Typed in the name sheet and not saved yet.
    var typed = ""

    init(_ who: IosWho) {
        self.who = who
        watch = KotlinWatch { who.watched() }
    }

    func close() {
        watch.close()
        who.close()
        typed = ""
    }
}

/// A face's round picture, asked of Kotlin while shown and erased when it goes; the person symbol until it comes.
struct WhoFace: View {
    let box: WhoBox
    let person: IosWhoPerson
    let side: CGFloat
    @State private var loader = ThumbLoader()

    var body: some View {
        Circle()
            .fill(Color(.tertiarySystemFill))
            .overlay {
                if let image = loader.image {
                    Image(uiImage: image).resizable().scaledToFill()
                } else {
                    Image(systemName: "person.fill").font(.system(size: side * 0.45)).foregroundStyle(Palette.muted)
                }
            }
            .frame(width: side, height: side)
            .clipShape(Circle())
            .privacySensitive()
            .accessibilityHidden(true)
            .onAppear { load(person.key) }
            .onChange(of: person.key) { _, now in load(now) }
            .onDisappear { loader.stop() }
    }

    private func load(_ key: String) {
        let who = box.who
        loader.load(key) { done in who.picture(key: key, onReady: done) }
    }
}

/// A row to tap: the face, then the name.
struct WhoRow: View {
    let box: WhoBox
    let person: IosWhoPerson
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 12) {
                WhoFace(box: box, person: person, side: 44)
                Text(person.name).foregroundStyle(Color.primary).privacySensitive()
                Spacer(minLength: 0)
            }
        }
    }
}

/// The name sheet: which person or category, or "This Isn't Nina".
struct WhoSheet: View {
    @Bindable var box: WhoBox
    /// "See Photos" closes what is over the Photos tab.
    let onSeePhotos: () -> Void

    var body: some View {
        let _ = box.watch.tick
        let who = box.who
        NavigationStack {
            Form {
                if let face = who.sheetFace {
                    Section { heading(who, face) }
                }
                if who.sheet == IosWhoSheet.category { categories(who) }
                if who.sheet == IosWhoSheet.person || who.sheet == IosWhoSheet.who { people(who) }
                if who.sheet == IosWhoSheet.someone { someone(who) }
            }
            .autocorrectionDisabled()
            .writingToolsBehavior(.disabled)
            .privacySensitive()
            .navigationTitle(who.sheetTitle)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(W.CANCEL) { who.dismissSheet() }
                }
            }
        }
        .presentationDetents([.medium, .large])
        // A typed name is not lost by a swipe down; Cancel is the way out.
        .interactiveDismissDisabled(!box.typed.isEmpty)
    }

    private func heading(_ who: IosWho, _ face: IosWhoPerson) -> some View {
        HStack(spacing: 14) {
            WhoFace(box: box, person: face, side: 64)
            VStack(alignment: .leading, spacing: 2) {
                if who.sheet == IosWhoSheet.someone { Text(face.name).font(.headline) }
                if let line = who.sheetDetail ?? who.sheetNow {
                    Text(line).font(.subheadline).foregroundStyle(.secondary)
                }
            }
        }
        .accessibilityElement(children: .combine)
    }

    @ViewBuilder
    private func categories(_ who: IosWho) -> some View {
        Section {
            ForEach(who.sheetCategories, id: \.self) { name in
                Button(name) { who.chooseCategory(name: name) }
            }
        }
        Section {
            TextField(who.categoryNewLabel, text: $box.typed)
                .submitLabel(.done)
                .onSubmit { addCategory(who) }
                .onChange(of: box.typed) { _, now in cut(now, Int(who.maxCategoryName)) }
            Button(who.addPersonName) { addCategory(who) }
                .disabled(blank)
        } footer: {
            Text(who.categoryHelp)
        }
    }

    @ViewBuilder
    private func people(_ who: IosWho) -> some View {
        Section {
            ForEach(who.sheetPeople, id: \.key) { person in
                WhoRow(box: box, person: person) { who.choosePerson(key: person.key) }
            }
        }
        Section {
            TextField(who.nameNewLabel, text: $box.typed)
                .textInputAutocapitalization(.words)
                .submitLabel(.done)
                .onSubmit { saveName(who) }
                .onChange(of: box.typed) { _, now in cut(now, Int(who.maxName)) }
            Button(W.SAVE) { saveName(who) }
                .disabled(blank)
        } footer: {
            Text(who.nameHelp)
        }
        if let notSure = who.notSureName {
            Section {
                Button(notSure) { who.notSure() }
            }
        }
    }

    @ViewBuilder
    private func someone(_ who: IosWho) -> some View {
        Section {
            Button(who.seePhotosName, systemImage: "photo.on.rectangle") {
                who.seePhotos()
                onSeePhotos()
            }
            if let isnt = who.isntName {
                Button(isnt, systemImage: "person.crop.circle.badge.xmark") { who.notSomeone() }
            }
        }
    }

    private var blank: Bool { box.typed.trimmingCharacters(in: .whitespaces).isEmpty }

    private func cut(_ now: String, _ limit: Int) {
        let cut = String(now.replacingOccurrences(of: "\n", with: " ").prefix(limit))
        if cut != now { box.typed = cut }
    }

    private func saveName(_ who: IosWho) {
        guard !blank else { return }
        who.typeName(name: box.typed)
    }

    private func addCategory(_ who: IosWho) {
        guard !blank else { return }
        who.chooseCategory(name: box.typed)
    }
}

/// What "Who Is This?" puts over the screen that carries it: the name sheet, the marked faces and the hidden question.
/// `active` is false where another screen carries them.
struct WhoSheets: ViewModifier {
    let box: WhoBox
    let active: Bool
    /// Asked as a sheet of this copy closes, against the window as it is then: false when it closes because this copy
    /// is going (the screen folded or unfolded), so the question stays and the other copy shows it.
    let mayDismiss: () -> Bool
    /// The photo to mark the faces on.
    let photo: () -> UIImage?
    let onSeePhotos: () -> Void

    @State private var faces = false
    @State private var question = false

    func body(content: Content) -> some View {
        let _ = box.watch.tick
        let who = box.who
        let wantsFaces = active && !who.marked.isEmpty
        let wantsQuestion = active && who.hiddenTitle != nil
        content
            .sheet(isPresented: Binding(
                get: { active && who.sheet != IosWhoSheet.closed && who.marked.isEmpty },
                set: { if !$0 && active && mayDismiss() && who.marked.isEmpty { who.dismissSheet() } }
            )) {
                WhoSheet(box: box, onSeePhotos: onSeePhotos)
            }
            .fullScreenCover(isPresented: $faces) {
                WhoFaces(box: box, mayDismiss: mayDismiss, image: photo(), onSeePhotos: onSeePhotos)
            }
            .alert(who.hiddenTitle ?? "", isPresented: $question) {
                Button(who.hiddenYes) { who.agree() }
                Button(who.hiddenCancel, role: .cancel) { who.cancelHidden() }
            } message: {
                Text(who.hiddenText)
            }
            .onChange(of: who.sheet) { _, now in
                if now == IosWhoSheet.closed { box.typed = "" }
            }
            // After the sheet that asked has gone, so this is not dropped while that one closes.
            .task(id: wantsFaces) {
                if wantsFaces { try? await Task.sleep(for: .milliseconds(400)) }
                if !Task.isCancelled { faces = wantsFaces }
            }
            .task(id: wantsQuestion) {
                if wantsQuestion { try? await Task.sleep(for: .milliseconds(400)) }
                if !Task.isCancelled { question = wantsQuestion }
            }
    }
}

/// The photo with a ring round each face, over the faces in a row (beside them where the screen is wide). Pinch zooms.
private struct WhoFaces: View {
    let box: WhoBox
    let mayDismiss: () -> Bool
    let image: UIImage?
    let onSeePhotos: () -> Void

    @State private var zoom: CGFloat = 1

    var body: some View {
        let _ = box.watch.tick
        let who = box.who
        NavigationStack {
            GeometryReader { space in
                // SwiftUI keeps this closure and does not run it again for a change in Kotlin.
                Watched(box.watch) {
                    let wide = space.size.width > space.size.height
                    let layout = wide ? AnyLayout(HStackLayout(spacing: 0)) : AnyLayout(VStackLayout(spacing: 0))
                    layout {
                        photo(who)
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                        list(who, wide: wide)
                            .frame(maxWidth: wide ? space.size.width / 2 : .infinity)
                    }
                }
            }
            .background(Color.black.ignoresSafeArea())
            .navigationTitle(who.whoTitle)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Back", systemImage: "chevron.backward") { who.closeMarked() }
                }
            }
        }
        .environment(\.colorScheme, .dark)
        .sheet(isPresented: Binding(get: { who.sheet != IosWhoSheet.closed }, set: { if !$0 && mayDismiss() { who.dismissSheet() } })) {
            WhoSheet(box: box, onSeePhotos: onSeePhotos)
        }
    }

    private func photo(_ who: IosWho) -> some View {
        GeometryReader { space in
            Watched(box.watch) {
                if let image, image.size.width > 0, image.size.height > 0 {
                    let scale = min(space.size.width / image.size.width, space.size.height / image.size.height)
                    let shown = CGSize(width: image.size.width * scale, height: image.size.height * scale)
                    ZStack(alignment: .topLeading) {
                        Image(uiImage: image)
                            .resizable()
                            .privacySensitive()
                            .accessibilityLabel("Photo")
                        ForEach(who.marked, id: \.index) { face in
                            ring(who, face, shown)
                        }
                    }
                    .frame(width: shown.width, height: shown.height)
                    .modifier(Zoomed())
                    .frame(width: space.size.width, height: space.size.height)
                }
            }
        }
        .modifier(PinchZoom(zoom: $zoom))
    }

    private func ring(_ who: IosWho, _ face: IosWhoFace, _ shown: CGSize) -> some View {
        let width: CGFloat = CGFloat(face.width) * shown.width
        let height: CGFloat = CGFloat(face.height) * shown.height
        // Never smaller than a finger on screen.
        let side: CGFloat = max(max(width, height), 44 / zoom)
        let x: CGFloat = CGFloat(face.left) * shown.width + width / 2
        let y: CGFloat = CGFloat(face.top) * shown.height + height / 2
        return Button { who.pickFace(index: face.index) } label: {
            Circle()
                .strokeBorder(Palette.emberFill, lineWidth: 3 / zoom)
                .frame(width: side, height: side)
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .position(x: x, y: y)
        .accessibilityLabel(face.label + ", " + face.name)
    }

    private func list(_ who: IosWho, wide: Bool) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(who.tapFaceHelp)
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .padding(.horizontal, 16)
            ScrollView(wide ? Axis.Set.vertical : Axis.Set.horizontal) {
                let layout = wide
                    ? AnyLayout(VStackLayout(alignment: .leading, spacing: 12))
                    : AnyLayout(HStackLayout(alignment: .top, spacing: 16))
                layout {
                    ForEach(who.marked, id: \.index) { face in
                        tile(who, face)
                    }
                }
                .padding(.horizontal, 16)
            }
            .fixedSize(horizontal: false, vertical: !wide)
        }
        .padding(.vertical, 12)
    }

    private func tile(_ who: IosWho, _ face: IosWhoFace) -> some View {
        Button { who.pickFace(index: face.index) } label: {
            VStack(spacing: 4) {
                WhoFace(box: box, person: who.tile(face: face), side: 64)
                Text(face.label).font(.caption).foregroundStyle(.secondary)
                Text(face.name).font(.caption.weight(.semibold)).foregroundStyle(.white).privacySensitive()
            }
            .frame(minWidth: 72)
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
    }
}

/// The one message after a change, with Undo where it can be taken back.
struct WhoNotice: View {
    let box: WhoBox
    var paused = false
    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver

    var body: some View {
        let _ = box.watch.tick
        let who = box.who
        if let text = who.notice {
            if who.canUndo {
                UndoBar(text: text, onUndo: { who.undo() }, onTimeout: { who.dismissNotice() }, paused: paused)
            } else {
                Text(text)
                    .font(.subheadline)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 10)
                    .glassEffect(.regular, in: Capsule())
                    .padding(.horizontal, 16)
                    .task(id: "\(text)-\(voiceOver)") {
                        guard !Task.isCancelled else { return }
                        AccessibilityNotification.Announcement(text).post()
                        guard !voiceOver else { return }
                        try? await Task.sleep(for: .seconds(4))
                        if !Task.isCancelled { who.dismissNotice() }
                    }
            }
        }
    }
}

/// Where the pinched picture stands, handed down to it.
private struct ZoomPlace: Equatable {
    var zoom: CGFloat = 1
    var offset: CGSize = .zero
}

private struct ZoomPlaceKey: EnvironmentKey {
    static let defaultValue = ZoomPlace()
}

extension EnvironmentValues {
    fileprivate var zoomPlace: ZoomPlace {
        get { self[ZoomPlaceKey.self] }
        set { self[ZoomPlaceKey.self] = newValue }
    }
}

/// Scales and moves what carries it as `PinchZoom` around it says.
struct Zoomed: ViewModifier {
    @Environment(\.zoomPlace) private var place

    func body(content: Content) -> some View {
        content.scaleEffect(place.zoom).offset(place.offset)
    }
}

/// Pinch to zoom, then drag to move, for a picture with marks on it (the faces, the lines of text).
struct PinchZoom: ViewModifier {
    @Binding var zoom: CGFloat
    @State private var lastZoom: CGFloat = 1
    @State private var offset: CGSize = .zero
    @State private var lastOffset: CGSize = .zero

    func body(content: Content) -> some View {
        content
            .environment(\.zoomPlace, ZoomPlace(zoom: zoom, offset: offset))
            .contentShape(Rectangle())
            .clipped()
            .gesture(
                MagnifyGesture()
                    .onChanged { value in zoom = min(max(lastZoom * value.magnification, 1), 5) }
                    .onEnded { _ in
                        lastZoom = zoom
                        if zoom <= 1.01 { offset = .zero; lastOffset = .zero }
                    }
            )
            .gesture(
                DragGesture(minimumDistance: 6)
                    .onChanged { value in
                        offset = CGSize(width: lastOffset.width + value.translation.width, height: lastOffset.height + value.translation.height)
                    }
                    .onEnded { _ in lastOffset = offset },
                including: zoom > 1 ? .all : .subviews
            )
            // Folded, unfolded or turned: the move was measured in the old size, so it starts again.
            .onGeometryChange(for: CGSize.self) { $0.size } action: { _ in
                offset = .zero
                lastOffset = .zero
            }
    }
}
