import Shared
import SwiftUI
import UIKit

/*
 * P33.10: the viewer (boards "viewer" and "info"), on the shared `ViewerModel` (through `IosViewer`): the photo on
 * screen and one on each side are decrypted into memory and leased; the vault wipes them at a lock. It grows out of
 * its tile (the system's zoom transition), pages sideways, zooms with a pinch or a double tap, and a pull down closes
 * it, as Back does. Always dark. Top: Back, the date over a bar (iPhone Duo's outer display, boards fix 4), Lock.
 * Bottom glass toolbar: Share, Favourite, Info, Edit, Delete and "…" (Save to Device, Slideshow, Auto-delete) over the
 * grid; Restore and Delete Now over Recently Deleted. A video plays with Apple's controls, from memory (P33.10b,
 * `VideoPage`).
 *
 * Fix round after build 12 (iPhone 12): the opening flickered and a swipe worked one try in four or five. The model is
 * now made before the viewer opens, so its first frame already has the photo; the dark look is set on the viewer only
 * (a preferred colour scheme repainted the whole window under the zoom); and one drag on the pager decides, once per
 * touch, between paging and pulling down, where the page's own gestures used to fight the system pager.
 */
@MainActor
@Observable
final class ViewerBox {
    let viewer: IosViewer
    let watch: KotlinWatch

    init(_ viewer: IosViewer) {
        self.viewer = viewer
        watch = KotlinWatch { viewer.watched() }
    }

    func close() {
        watch.close()
        viewer.close()
    }
}

/// What the viewer is opened over: the grid (with its album), Recently Deleted, or a note's photos (P33.12: only looked at).
enum ViewerOver {
    case grid(IosPhotosTab, inAlbum: Bool)
    case deleted(IosDeleted)
    case note
}

struct ViewerScreen: View {
    let box: ViewerBox
    let gallery: IosGallery
    let over: ViewerOver
    /// Over a memory's video: the viewer as over the grid, without the corrections, as on Android.
    let fromMemory: Bool

    @Environment(\.dismiss) private var dismiss
    /// Regular: iPhone Duo's open screen, where Info stands beside the photo.
    @Environment(\.horizontalSizeClass) private var widthClass
    @State private var selection: String
    @State private var barsHidden = false
    /// A delete here offers its Undo here too (build 15: the grid's bar timed out under the viewer).
    @State private var undoShown = false
    @State private var showInfo = false
    /// The photo Delete was asked on: the one on screen may be another by the time it is answered (`ViewerAsk`).
    @State private var deleteKey: String?
    @State private var pull: CGFloat = 0
    @State private var dragX: CGFloat = 0
    @State private var axis: Axis?
    @State private var zoomed = false
    @State private var shareKeys: [String]?
    @State private var editing: EditTarget?
    @State private var jumpTo: String?
    @State private var slideshow = false
    /// The photo a date is picked for, kept as [deleteKey] is.
    @State private var dateFor: KeyTarget?
    /// "Who Is This?", over the grid only.
    @State private var who: WhoBox?
    /// The note and name typed in Info.
    @State private var draft = InfoDraft()
    /// The text of the photo, while its view is open.
    @State private var photoText: PhotoTextBox?
    /// Info's sheet is up or still closing: it carries "Who Is This?" until it has gone.
    @State private var infoHeld = false

    init(box: ViewerBox, gallery: IosGallery, startKey: String, over: ViewerOver, fromMemory: Bool = false) {
        self.fromMemory = fromMemory
        self.box = box
        self.gallery = gallery
        self.over = over
        _selection = State(initialValue: startKey)
    }

    var body: some View {
        let _ = box.watch.tick
        let viewer = box.viewer
        asking(viewer, following(viewer, viewer.keys))
    }

    // In three parts, so the compiler gets through each.

    /// The photo, with Info beside or over it, and what follows a change of the photo or of the list.
    private func following(_ viewer: IosViewer, _ keys: [String]) -> some View {
        // Two even halves when Info is beside the photo, so the fold lies between them. The photo's side is always
        // the first child, so its zoom and place stay as the screen folds.
        HStack(spacing: 0) {
            photoSide(viewer, keys)
            if wide, showInfo, case let .grid(tab, _) = over {
                InfoView(tab: tab, watch: box.watch, key: selection, draft: draft, who: who, onTurnOn: turnOnSmart) { showInfo = false }
                    .frame(maxWidth: .infinity)
            }
        }
        .background(Color.black.ignoresSafeArea())
        .environment(\.colorScheme, .dark)
        .accessibilityAction(.escape) { dismiss() }
        .statusBarHidden(barsHidden)
        .onAppear {
            if let i = keys.firstIndex(of: selection) { viewer.show(index: Int32(i)) }
            if who == nil, !fromMemory, case let .grid(tab, _) = over, let opened = tab.openWho() {
                opened.show(key: selection)
                who = WhoBox(opened)
            }
        }
        .onDisappear { closeExtras() }
        .onDisappear { box.close() }
        .onChange(of: selection) { _, key in
            if let i = viewer.keys.firstIndex(of: key) { viewer.show(index: Int32(i)) }
            who?.who.show(key: key)
            if showInfo, case let .grid(tab, _) = over { draft.open(tab, key) }
        }
        .onChange(of: who?.who.changes) { _, _ in who?.who.reload() }
        .onChange(of: keys) { old, new in
            // Before another photo takes its place: a question about one that has gone is taken back.
            deleteKey = ViewerAsk.shared.still(asked: deleteKey, keys: new)
            if ViewerAsk.shared.still(asked: dateFor?.key, keys: new) == nil { dateFor = nil }
            // An edit saved a new photo: show it once the list has it.
            if let target = jumpTo, new.contains(target) {
                jumpTo = nil
                selection = target
                return
            }
            // A delete or a restore took the item on screen: the next one, or close on the last.
            guard !new.contains(selection) else { return }
            if new.isEmpty {
                dismiss()
            } else {
                let was = old.firstIndex(of: selection) ?? 0
                selection = new[min(was, new.count - 1)]
            }
        }
        .sheet(isPresented: Binding(get: { showInfo && !wide }, set: { if !$0 && !wide { showInfo = false } }), onDismiss: { infoHeld = false }) {
            if case let .grid(tab, _) = over {
                InfoView(tab: tab, watch: box.watch, key: selection, draft: draft, who: who, onTurnOn: turnOnSmart) { showInfo = false }
                    .presentationDetents([.medium, .large])
                    .safeAreaInset(edge: .bottom) {
                        if let who { WhoNotice(box: who) }
                    }
                    .background {
                        if let who {
                            Color.clear.modifier(WhoSheets(
                                box: who, active: showInfo && !wide, mayDismiss: { showInfo && Self.windowIsCompact },
                                photo: { viewer.photo(key: selection) }, onSeePhotos: seePhotos
                            ))
                        }
                    }
            }
        }
        .onChange(of: showInfo && !wide) { _, sheet in
            if sheet { infoHeld = true }
        }
        .onChange(of: showInfo) { _, up in
            guard case let .grid(tab, _) = over else { return }
            if up { draft.open(tab, selection) } else { draft.close() }
            who?.who.detailsUp(up: up)
        }
    }

    /// What is asked or opened over it.
    private func asking(_ viewer: IosViewer, _ content: some View) -> some View {
        content
        .confirmationDialog(deleteTitle(viewer), isPresented: Binding(get: { deleteKey != nil }, set: { if !$0 { deleteKey = nil } }), titleVisibility: .visible, presenting: deleteKey) { key in
            switch over {
            case let .grid(tab, inAlbum):
                Button(W.DELETE, role: .destructive) {
                    tab.delete(key: key)
                    undoShown = true
                }
                // Over Search: while it is held to an album.
                if (inAlbum && tab.inOwnAlbum) || tab.inListedAlbum {
                    Button(W.REMOVE_FROM_ALBUM) { tab.removeFromAlbum(itemKey: key) }
                }
                // In a person or a category, as Android: out of it, not out of an album.
                if let who, let name = who.who.takeOutHereName {
                    Button(name) { who.who.takeOutHere(key: key) }
                }
            case let .deleted(deleted):
                Button(W.DELETE_NOW, role: .destructive) { deleted.deleteNow(key: key) }
            case .note:
                EmptyView()
            }
            Button(W.CANCEL, role: .cancel) {}
        } message: { _ in
            if case .deleted = over { Text(W.GONE_FOR_GOOD_ONE) } else { Text(W.KEPT_30_DAYS) }
        }
        .modifier(ViewerExtras(over: over, watch: box.watch, shareKeys: $shareKeys))
        .background {
            // Behind, so that nothing above is made anew when it comes.
            if let who {
                Color.clear.modifier(WhoSheets(
                    box: who, active: !infoHeld && !(showInfo && !wide), mayDismiss: { !showInfo || !Self.windowIsCompact },
                    photo: { viewer.photo(key: selection) }, onSeePhotos: seePhotos
                ))
            }
        }
        .fullScreenCover(item: $editing) { target in
            EditScreen(target: target) { key in
                if viewer.keys.contains(key) { selection = key } else { jumpTo = key }
            }
        }
        .fullScreenCover(item: $photoText) { open in
            PhotoTextView(box: open)
        }
        .fullScreenCover(isPresented: $slideshow) {
            SlideshowScreen(box: box, gallery: gallery, selection: $selection)
        }
        .sheet(item: $dateFor) { target in
            PickDateSheet { day in
                if case let .grid(tab, _) = over {
                    _ = tab.setTimerDate(keys: [target.key], millis: Int64(day.timeIntervalSince1970 * 1000))
                }
            }
        }
    }

    /// Edit opens on the photo as it is shown now; a video, or a photo not shown yet, has no editor.
    private func openEditor(_ tab: IosPhotosTab, _ viewer: IosViewer) {
        guard viewer.pageKind(key: selection) == 1, let photo = viewer.photo(key: selection),
              let editor = tab.openEditor(key: selection, width: Double(photo.size.width), height: Double(photo.size.height))
        else { return }
        editing = EditTarget(key: selection, box: EditorBox(editor), image: photo)
    }

    private var wide: Bool { widthClass == .regular }

    /// The window's width class as it is now, not as it was when a view was last drawn.
    private static var windowIsCompact: Bool {
        let scene = UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .first { $0.activationState == .foregroundActive }
        return scene?.keyWindow?.traitCollection.horizontalSizeClass != .regular
    }

    /// The photo with its bars over it.
    private func photoSide(_ viewer: IosViewer, _ keys: [String]) -> some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if !keys.isEmpty {
                pager(viewer, keys)
            }
        }
        .frame(maxWidth: .infinity)
        .overlay(alignment: .top) {
            if !barsHidden { topBar(viewer).transition(.opacity) }
        }
        .overlay(alignment: .bottom) {
            VStack(spacing: 10) {
                if undoShown, case let .grid(tab, _) = over, let undo = tab.undoText {
                    UndoBar(text: undo, onUndo: {
                        tab.undo()
                        undoShown = false
                    }, onTimeout: {
                        tab.dismissUndo()
                        undoShown = false
                    })
                    .environment(\.colorScheme, .dark)
                }
                if let who { WhoNotice(box: who, paused: showInfo && !wide) }
                textButton(viewer)
                if !barsHidden { bottomBar(viewer).transition(.opacity) }
            }
        }
    }

    /// What Info and "Who Is This?" hold, saved and let go of with the viewer.
    private func closeExtras() {
        draft.close()
        who?.close()
        who = nil
    }

    /// "Text", at the bottom right of a photo whose words are saved: not while zoomed or the bars are away.
    @ViewBuilder
    private func textButton(_ viewer: IosViewer) -> some View {
        if !barsHidden, !zoomed, case let .grid(tab, _) = over, viewer.pageKind(key: selection) == 1,
           tab.hasPhotoText(key: selection) {
            HStack {
                Spacer()
                Button {
                    guard let photo = viewer.photo(key: selection), let page = tab.openPhotoText(key: selection) else { return }
                    photoText = PhotoTextBox(page, image: photo)
                } label: {
                    Label("Text", systemImage: "text.viewfinder").frame(minHeight: 30).contentShape(.rect)
                }
                .buttonStyle(.glass)
                .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
            }
            .padding(.horizontal, 16)
        }
    }

    /// Info's way to turn People and Categories on: the viewer closes over the Vault's page.
    private func turnOnSmart() {
        draft.close()
        showInfo = false
        SmartDoor.ask()
        dismiss()
    }

    /// "See Photos" of a person: their album opens in Photos, so the viewer closes over it.
    private func seePhotos() {
        draft.close()
        showInfo = false
        dismiss()
    }

    /// Over the grid (Share, Edit and "…"), not Recently Deleted.
    private var overGrid: Bool {
        if case .grid = over { return true }
        return false
    }

    private func deleteTitle(_ viewer: IosViewer) -> String {
        if case .deleted = over { return W.deleteNow(count: 1) }
        return W.moveToDeleted(count: 1, video: viewer.isVideo(key: deleteKey ?? selection))
    }

    /// The page on screen and one on each side, laid side by side; one drag pages or pulls down.
    private func pager(_ viewer: IosViewer, _ keys: [String]) -> some View {
        let index = keys.firstIndex(of: selection) ?? 0
        let window = Array(keys[max(0, index - 1)...min(keys.count - 1, index + 1)])
        return GeometryReader { space in
            let width = space.size.width
            ZStack {
                ForEach(window, id: \.self) { key in
                    let place = (keys.firstIndex(of: key) ?? index) - index
                    Group {
                        if viewer.isVideo(key: key) {
                            VideoPage(
                                viewer: viewer, watch: box.watch, key: key, current: place == 0,
                                onShare: overGrid ? { shareKeys = [key] } : nil,
                                barsHidden: $barsHidden
                            )
                        } else {
                            PhotoPage(
                                viewer: viewer, watch: box.watch, key: key,
                                zoomed: place == 0 ? $zoomed : .constant(false),
                                onTap: { barsHidden.toggle() },
                                onInfo: overGrid ? { showInfo = true } : nil
                            )
                        }
                    }
                    .frame(width: width, height: space.size.height)
                    .offset(x: CGFloat(place) * width + dragX)
                    // The pages beside the one on screen are off it: VoiceOver does not read them.
                    .accessibilityHidden(place != 0)
                }
            }
            .offset(y: pull)
            .contentShape(Rectangle())
            .gesture(pageDrag(keys: keys, index: index, width: width), including: zoomed ? .subviews : .all)
            // VoiceOver's three-finger swipe turns the page, which the drag above cannot take from it.
            .accessibilityScrollAction { edge in
                if edge == .trailing, index < keys.count - 1 { selection = keys[index + 1] }
                if edge == .leading, index > 0 { selection = keys[index - 1] }
            }
        }
        .ignoresSafeArea()
    }

    private func pageDrag(keys: [String], index: Int, width: CGFloat) -> some Gesture {
        DragGesture(minimumDistance: 10)
            .onChanged { value in
                let dx = value.translation.width, dy = value.translation.height
                if axis == nil { axis = abs(dx) > abs(dy) ? .horizontal : .vertical }
                if axis == .horizontal {
                    // Past the first or last photo the page only gives a little.
                    let edge = (index == 0 && dx > 0) || (index == keys.count - 1 && dx < 0)
                    dragX = edge ? dx / 3 : dx
                } else {
                    pull = max(0, dy)
                }
            }
            .onEnded { value in
                defer { axis = nil }
                if axis == .horizontal {
                    let moved = value.translation.width, flung = value.predictedEndTranslation.width
                    var next = index
                    if (moved < -width * 0.25 || flung < -width * 0.5), index < keys.count - 1 { next = index + 1 }
                    if (moved > width * 0.25 || flung > width * 0.5), index > 0 { next = index - 1 }
                    let target = CGFloat(index - next) * width
                    withAnimation(.spring(duration: 0.28, bounce: 0)) {
                        dragX = target
                    } completion: {
                        var still = Transaction()
                        still.disablesAnimations = true
                        withTransaction(still) {
                            selection = keys[next]
                            dragX = 0
                        }
                    }
                } else if pull > 120 {
                    dismiss()
                } else if overGrid, value.translation.height < -60 {
                    // A swipe up is the Info button. A video's position bar takes its own drags first.
                    pull = 0
                    showInfo = true
                } else {
                    withAnimation(.spring(duration: 0.25)) { pull = 0 }
                }
            }
    }

    private func topBar(_ viewer: IosViewer) -> some View {
        let millis = viewer.dateMillis(key: selection)
        let date = Date(timeIntervalSince1970: Double(millis) / 1000)
        return HStack(alignment: .center) {
            RoundGlassButton(name: "Back", symbol: "chevron.backward") { dismiss() }
            Spacer()
            if millis > 0 {
                VStack(spacing: 1) {
                    // The photo's name over its date; without a name, the date over its time.
                    if let title = viewer.title(key: selection) {
                        Text(title).font(.subheadline.weight(.semibold)).lineLimit(1).truncationMode(.middle)
                        Text(date.formatted(.dateTime.month(.wide).day().hour().minute()))
                            .font(.caption2).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.7)
                    } else {
                        Text(date.formatted(.dateTime.month(.wide).day())).font(.subheadline.weight(.semibold))
                        Text(date.formatted(.dateTime.hour().minute())).font(.caption2).foregroundStyle(.secondary)
                    }
                    // Auto-delete is set (Owner, build 13: show it in the viewer too).
                    if case let .grid(tab, _) = over, let timer = tab.timerText(key: selection) {
                        Label(timer, systemImage: "timer")
                            .font(.caption2.weight(.medium))
                            .foregroundStyle(Palette.ember)
                            .lineLimit(1)
                            .minimumScaleFactor(0.7)
                    }
                }
                .foregroundStyle(.white)
                .accessibilityElement(children: .combine)
            }
            Spacer()
            RoundGlassButton(name: W.LOCK, symbol: "lock.fill") { gallery.lockNow() }
        }
        // A bar: its words stop growing where they would push the buttons off a small iPhone.
        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
        .padding(.horizontal, 16)
        .padding(.top, 6)
        .padding(.bottom, 14)
        .background(
            LinearGradient(colors: [.black.opacity(0.7), .clear], startPoint: .top, endPoint: .bottom)
                .ignoresSafeArea(edges: .top)
        )
        .environment(\.colorScheme, .dark)
    }

    private func bottomBar(_ viewer: IosViewer) -> some View {
        GlassEffectContainer(spacing: 10) {
            HStack(spacing: 12) {
                switch over {
                case let .grid(tab, _):
                    let favourite = viewer.favourite(key: selection)
                    let photo = !viewer.isVideo(key: selection)
                    RoundGlassButton(name: W.SHARE, symbol: "square.and.arrow.up") { shareKeys = [selection] }
                    RoundGlassButton(name: favourite ? W.UNFAVOURITE : W.FAVOURITE, symbol: favourite ? "heart.fill" : "heart") {
                        tab.setFavourite(key: selection, on: !favourite)
                    }
                    .symbolEffect(.bounce, value: favourite)
                    RoundGlassButton(name: W.INFO, symbol: "info.circle") { showInfo.toggle() }
                    if photo {
                        RoundGlassButton(name: W.EDIT, symbol: "slider.horizontal.3") { openEditor(tab, viewer) }
                            .disabled(viewer.pageKind(key: selection) != 1)
                    }
                    RoundGlassButton(name: W.DELETE, symbol: "trash") { deleteKey = selection }
                    moreMenu(tab, viewer)
                case let .deleted(deleted):
                    RoundGlassButton(name: W.RESTORE, symbol: "arrow.uturn.backward") { deleted.restore(key: selection) }
                    RoundGlassButton(name: W.DELETE_NOW, symbol: "trash") { deleteKey = selection }
                case .note:
                    EmptyView()
                }
            }
        }
        .padding(.bottom, 12)
        .environment(\.colorScheme, .dark)
    }
}

extension ViewerScreen {
    /// "…": Save to Device, Slideshow, and Auto-delete with its choices (the timer set now, as its subtitle).
    fileprivate func moreMenu(_ tab: IosPhotosTab, _ viewer: IosViewer) -> some View {
        // The photo the menu was opened on.
        let key: String = selection
        return Menu {
            if let who { WhoMenu(box: who) }
            Button(W.SAVE_TO_DEVICE, systemImage: "square.and.arrow.down") { tab.saveToDevice(key: key) }
            Button(W.SLIDESHOW, systemImage: "play.rectangle") {
                barsHidden = false
                slideshow = true
            }
            .disabled(viewer.photoKeys.isEmpty)
            Menu {
                ForEach(Array(tab.timerChoices.enumerated()), id: \.offset) { i, choice in
                    Button(choice) { tab.setTimer(keys: [key], index: Int32(i)) }
                }
                Button(W.PICK_A_DATE) { dateFor = KeyTarget(key: key) }
                if tab.anyTimer(keys: [key]) {
                    Button(W.REMOVE_TIMER, role: .destructive) { tab.removeTimer(keys: [key]) }
                }
            } label: {
                Label {
                    Text(W.AUTO_DELETE)
                    if let line = tab.timerText(key: key) { Text(line) }
                } icon: {
                    Image(systemName: "timer")
                }
            }
        } label: {
            Label(W.MORE, systemImage: "ellipsis")
                .labelStyle(.iconOnly)
                .font(.body.weight(.medium))
                .frame(width: 30, height: 30)
                .dynamicTypeSize(...DynamicTypeSize.xxLarge)
        }
        .menuStyle(.button)
        .buttonStyle(.glass)
        .buttonBorderShape(.circle)
    }
}

/// "…": "Who Is This?" for a photo, and "Not in X" where the viewer was opened from a category or a person.
private struct WhoMenu: View {
    let box: WhoBox

    var body: some View {
        let _ = box.watch.tick
        let who = box.who
        if who.canAskWho {
            Button(who.whoTitle, systemImage: "person.crop.square") { who.askWho() }
        }
        if let name = who.takeOutHereName {
            Button(name, systemImage: "person.crop.circle.badge.minus") { who.takeOutHere() }
        }
    }
}

/// Over the grid: Share's question, card and summary; Save to Device's note; Auto-delete's problem.
private struct ViewerExtras: ViewModifier {
    let over: ViewerOver
    let watch: KotlinWatch
    @Binding var shareKeys: [String]?

    func body(content: Content) -> some View {
        let _ = watch.tick
        switch over {
        case let .grid(tab, _):
            content
                .modifier(ShareFlow(tab: tab, watch: watch, keys: $shareKeys, active: true))
                .alert(
                    tab.exportNote ?? "",
                    isPresented: Binding(get: { tab.exportNote != nil }, set: { if !$0 { tab.dismissExportNote() } })
                ) {
                    Button(W.OK) { tab.dismissExportNote() }
                }
                .alert(
                    tab.timerProblem ?? "",
                    isPresented: Binding(get: { tab.timerProblem != nil }, set: { if !$0 { tab.dismissTimerProblem() } })
                ) {
                    Button(W.OK) { tab.dismissTimerProblem() }
                }
        case .deleted, .note:
            content
        }
    }
}

/// One page: the photo when decoded, its thumbnail meanwhile, or why it cannot be shown. Pinch and double tap zoom;
/// only a zoomed photo takes a drag (to move it), so the pager has every other drag to itself.
private struct PhotoPage: View {
    let viewer: IosViewer
    let watch: KotlinWatch
    let key: String
    @Binding var zoomed: Bool
    let onTap: () -> Void
    /// VoiceOver's way to the swipe up; nil where there is no Info.
    let onInfo: (() -> Void)?

    @State private var scale: CGFloat = 1
    @State private var lastScale: CGFloat = 1
    @State private var offset: CGSize = .zero
    @State private var lastOffset: CGSize = .zero

    var body: some View {
        let _ = watch.tick
        let kind = viewer.pageKind(key: key)
        ZStack {
            if kind == 1, let photo = viewer.photo(key: key) {
                Image(uiImage: photo)
                    .resizable()
                    .scaledToFit()
                    .scaleEffect(scale)
                    .offset(offset)
                    .accessibilityLabel(viewer.isVideo(key: key) ? "Video" : "Photo")
                    .accessibilityActions {
                        if let onInfo { Button(W.INFO, action: onInfo) }
                    }
            } else {
                ThumbView(key: key) { k, done in viewer.thumbnail(key: k, onReady: done) }
                    .aspectRatio(1, contentMode: .fit)
                    .opacity(kind == 0 ? 0.6 : 1)
                    .accessibilityHidden(true)
                if kind != 0 {
                    Text(kind == 2 ? W.TOO_LARGE : W.NOT_SHOWN)
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 14).padding(.vertical, 8)
                        .background(.black.opacity(0.6), in: Capsule())
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .contentShape(Rectangle())
        // Folded, unfolded or turned: the zoom stays, the move is measured in the old size, so it starts again.
        .onGeometryChange(for: CGSize.self) { $0.size } action: { _ in
            offset = .zero
            lastOffset = .zero
        }
        .onTapGesture(count: 2) {
            withAnimation(.spring(duration: 0.3)) {
                if scale > 1 { reset() } else { setScale(2.5) }
            }
        }
        .onTapGesture(perform: onTap)
        .gesture(
            MagnifyGesture()
                .onChanged { value in setScale(min(max(lastScale * value.magnification, 1), 5), keep: false) }
                .onEnded { _ in
                    lastScale = scale
                    if scale <= 1.01 { withAnimation(.spring(duration: 0.25)) { reset() } }
                }
        )
        .gesture(
            DragGesture(minimumDistance: 4)
                .onChanged { value in
                    offset = CGSize(width: lastOffset.width + value.translation.width, height: lastOffset.height + value.translation.height)
                }
                .onEnded { _ in lastOffset = offset },
            including: scale > 1 ? .all : .subviews
        )
        .onDisappear { reset() }
    }

    private func setScale(_ value: CGFloat, keep: Bool = true) {
        scale = value
        if keep { lastScale = value }
        zoomed = value > 1
    }

    private func reset() {
        scale = 1
        lastScale = 1
        offset = .zero
        lastOffset = .zero
        zoomed = false
    }
}
