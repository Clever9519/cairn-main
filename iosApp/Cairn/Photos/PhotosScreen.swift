import Shared
import SwiftUI
import UIKit

/*
 * P33.10: the grid (board "photos" and "select"): large title, album row on top, months with their counts, tiles edge
 * to edge (2, 3 or 5 columns, start 3; twice as many, always even, on a regular width so a gap lies on iPhone Duo's
 * fold), Search, "…" and Lock top right, the floating Import and Camera bottom right, the undo bar above them. An
 * album is the same screen pushed over it (`inAlbum`). Selecting hides the tab bar and shows a bottom toolbar (Share,
 * Favourite, Add to Album, Delete); a sideways drag across tiles selects them all (P33.10b).
 *
 * P33.24: a pinch zooms the whole grid between the steps (`GridPinch.swift`), "…" has Zoom In and Zoom Out, and the
 * step is kept while the app runs. So that every place in the grid is known (`GridZoom`), the page is a plain stack
 * and each month's grid has its exact height.
 */
struct PhotosScreen: View {
    let gallery: IosGallery
    let tab: IosPhotosTab
    let watch: KotlinWatch
    let inAlbum: Bool
    let onDeleted: () -> Void

    @Environment(\.horizontalSizeClass) private var widthClass
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var selecting = false
    /// The grid's width and a month header's height, measured, for the sums.
    @State private var gridWidth: CGFloat = 0
    @State private var headerHeight: CGFloat = 0
    @State private var place = GridPlace()
    @State private var pinch = GridPinchController()
    @State private var searchText = ""
    @State private var searching = false
    @State private var viewing: ViewerTarget?
    @State private var askDelete = false
    @State private var addToAlbum: AlbumTarget?
    @State private var naming: NameTarget?
    @State private var askDeleteAlbum = false
    @State private var shareKeys: [String]?
    @State private var frames = TileFrames()
    @State private var drag: SelectDrag?
    /// Build 15 (Owner): a drag to select reaching the top or bottom of the screen scrolls the grid on.
    @State private var scroller = GridScroller()
    @State private var lastPoint: CGPoint = .zero
    @Namespace private var zoom

    /// A regular width (iPhone Duo's inner display) gets twice the columns: always even (plan §4.8).
    private var wide: Bool { widthClass == .regular }

    private var step: Int { GridSteps.shared.step }

    var body: some View {
        let _ = watch.tick
        let months = tab.months
        let empty = tab.empty
        let sums: GridZoom? = gridWidth > 0 ? tab.gridZoom(width: Double(gridWidth), header: Double(headerHeight), wide: wide) : nil
        // What changes Get Started's height: gone, the next step, or "You're all set".
        let guideShape: Int = tab.guide.visible ? (tab.guide.allSet ? 2 : 1) : 0
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                if !inAlbum && !selecting && !tab.albums.isEmpty {
                    AlbumRow(tab: tab, watch: watch, onNew: { naming = NameTarget(kind: .new, withSelection: false) })
                }
                if !inAlbum && !selecting, let card = tab.backupCard {
                    BackupCard(card: card, onOpen: { tab.openBackup() }, onClose: { tab.closeBackupCard() })
                }
                if !inAlbum && !selecting && !searching && searchText.isEmpty {
                    GetStartedCard(
                        guide: tab.guide, watch: watch,
                        covered: viewing != nil || addToAlbum != nil || shareKeys != nil
                    )
                }
                if let line = tab.importLine {
                    ImportCard(tab: tab, watch: watch, line: line)
                }
                if empty != IosEmpty.notEmpty {
                    // Not while photos are still coming in: the page is not empty for long.
                    if !tab.importing { emptyView(empty) }
                } else {
                    VStack(alignment: .leading, spacing: 0) {
                        ForEach(Array(months.enumerated()), id: \.element.key) { pair in
                            monthSection(pair.element, index: pair.offset, sums: sums)
                        }
                    }
                    .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { place.months = $0 }
                }
                Color.clear.frame(height: 80)
            }
            .animation(reduceMotion ? nil : .snappy, value: guideShape)
            .coordinateSpace(.named(photosGridSpace))
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { gridWidth = $0 }
            .gesture(SelectPan(enabled: selecting, space: photosGridSpace, scroller: scroller) { point, state in dragSelect(point, state) })
        }
        .scrollDismissesKeyboard(.immediately)
        .task(id: drag != nil) {
            guard drag != nil else { return }
            var moving = false
            while !Task.isCancelled, drag != nil {
                // The grid moved under a held finger: the finger now points at the tiles that came under it. Asked once
                // more after the last step, when the new tiles have their places.
                let moved: CGFloat = scroller.step()
                if moved != 0 || moving {
                    dragSelect(CGPoint(x: lastPoint.x, y: lastPoint.y + moved), .changed)
                }
                moving = moved != 0
                try? await Task.sleep(for: .milliseconds(16))
            }
        }
        // Off while a drag to select is running.
        .gesture(GridPinchGesture(controller: pinch, enabled: drag == nil))
        .navigationTitle(selecting ? W.selected(count: tab.selectedCount) : tab.title)
        .navigationBarTitleDisplayMode(selecting ? .inline : .large)
        .navigationBarBackButtonHidden(selecting)
        .searchable(text: $searchText, isPresented: $searching, placement: .navigationBarDrawer(displayMode: .automatic), prompt: W.SEARCH)
        .autocorrectionDisabled()
        .textInputAutocapitalization(.never)
        .writingToolsBehavior(.disabled)
        .onChange(of: searchText) { _, text in tab.setSearch(text: text) }
        .toolbar { toolbar }
        // Hidden while selecting; otherwise left to the system, so a page pushed over this one can hide it too.
        .toolbar(selecting ? .hidden : .automatic, for: .tabBar)
        // The two layers of a pinch, under the floating buttons.
        .overlay { pinchLayers }
        .onDisappear { pinch.stop() }
        .overlay(alignment: .bottomTrailing) {
            if !selecting {
                VStack(alignment: .trailing, spacing: 10) {
                    if let undo = tab.undoText {
                        UndoBar(text: undo, onUndo: { tab.undo() }, onTimeout: { tab.dismissUndo() }, paused: viewing != nil)
                    }
                    FloatingPair(
                        side: W.IMPORT, sideSymbol: "square.and.arrow.down", main: W.CAMERA, mainSymbol: "camera.fill",
                        onSide: { tab.importPhotos() }, onMain: { tab.askForCamera() }
                    )
                }
            }
        }
        .fullScreenCover(item: $viewing) { target in
            ViewerScreen(box: target.box, gallery: gallery, startKey: target.key, over: .grid(tab, inAlbum: inAlbum))
                .navigationTransition(.zoom(sourceID: target.key, in: zoom))
        }
        .sheet(item: $addToAlbum) { target in
            AddToAlbumSheet(tab: tab, watch: watch, itemKey: target.itemKey, onNew: {
                addToAlbum = nil
                naming = NameTarget(kind: .new, withSelection: target.itemKey.isEmpty, itemKey: target.itemKey)
            }, onDone: {
                addToAlbum = nil
                if target.itemKey.isEmpty { selecting = false }
            })
        }
        .modifier(NameAlert(tab: tab, target: $naming, onMade: { selecting = false }))
        .modifier(ShareFlow(tab: tab, watch: watch, keys: $shareKeys, active: viewing == nil))
        .confirmationDialog(
            W.moveToDeleted(count: Int32(tab.selectedCount), video: tab.selectionIsOneVideo),
            isPresented: $askDelete, titleVisibility: .visible
        ) {
            Button(W.DELETE, role: .destructive) {
                tab.deleteSelected()
                selecting = false
            }
            if inAlbum {
                Button(W.REMOVE_FROM_ALBUM) {
                    tab.removeFromAlbum(itemKey: "")
                    selecting = false
                }
            }
            Button(W.CANCEL, role: .cancel) {}
        } message: {
            Text(W.KEPT_30_DAYS)
        }
        .confirmationDialog(W.DELETE_ALBUM, isPresented: $askDeleteAlbum, titleVisibility: .visible) {
            Button(W.DELETE_ALBUM, role: .destructive) { tab.deleteAlbum() }
            Button(W.CANCEL, role: .cancel) {}
        } message: {
            Text(W.DELETE_ALBUM_LINE)
        }
        .alert(
            tab.problem ?? "",
            // Only the screen on top says it (the grid stays under a pushed album).
            isPresented: Binding(get: { tab.problem != nil && inAlbum == tab.inAlbum }, set: { if !$0 { tab.dismissProblem() } })
        ) {
            Button(W.OK) { tab.dismissProblem() }
        }
    }

    private var pinchLayers: some View {
        let setup = GridPinchSetup(tab: tab, place: place, header: headerHeight, wide: wide,
                                   selecting: selecting, reduceMotion: reduceMotion)
        return GridPinchLayers(controller: pinch, setup: setup)
            .ignoresSafeArea()
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }

    /// One month: its one-line header and its grid, exactly as tall as the sums say.
    @ViewBuilder
    private func monthSection(_ month: IosMonth, index: Int, sums: GridZoom?) -> some View {
        let columns = Int(GridZoom.companion.columns(step: Int32(step), wide: wide))
        let items: [GridItem] = Array(repeating: GridItem(.flexible(), spacing: 2), count: columns)
        let height: CGFloat? = sums.map { CGFloat($0.gridHeight(month: Int32(index), step: Int32(step))) }
        // 5 across (10 on a wide screen): too small for marks.
        let bare: Bool = step == Int(GridZoom.companion.LAST)
        MonthHeader(tab: tab, watch: watch, month: month, selecting: selecting)
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { headerHeight = $0 }
        LazyVGrid(columns: items, spacing: 2) {
            ForEach(month.tiles, id: \.key) { tile in
                TileView(tab: tab, watch: watch, tile: tile, selecting: selecting, inAlbum: inAlbum, bare: bare, zoom: zoom,
                         onOpen: { open(tile.key) },
                         onAddToAlbum: { addToAlbum = AlbumTarget(itemKey: tile.key) },
                         onShare: { shareKeys = [tile.key] })
                    .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(photosGridSpace)) } action: { frames.frames[tile.key] = $0 }
            }
        }
        .frame(height: height, alignment: .top)
    }

    /// Drag to select: from the tile the drag started on to the one under the finger, every tile takes the first
    /// tile's new state; tiles the drag leaves again go back to how they were.
    private func dragSelect(_ point: CGPoint, _ state: UIGestureRecognizer.State) {
        let tiles = tab.tiles.map(\.key)
        lastPoint = point
        switch state {
        case .began:
            guard let key = frames.key(at: point), let start = tiles.firstIndex(of: key) else { return }
            let before = Set(tiles.filter { tab.isSelected(key: $0) })
            let on = !before.contains(key)
            drag = SelectDrag(startIndex: start, selecting: on, before: before, lastIndex: start)
            tab.setSelected(key: key, on: on)
        case .changed:
            guard var now = drag, let key = frames.key(at: point), let index = tiles.firstIndex(of: key), index != now.lastIndex else { return }
            let old = min(now.startIndex, now.lastIndex)...max(now.startIndex, now.lastIndex)
            let new = min(now.startIndex, index)...max(now.startIndex, index)
            for i in min(old.lowerBound, new.lowerBound)...max(old.upperBound, new.upperBound) where i < tiles.count {
                let k = tiles[i]
                tab.setSelected(key: k, on: new.contains(i) ? now.selecting : now.before.contains(k))
            }
            now.lastIndex = index
            drag = now
        default:
            drag = nil
        }
    }

    /// The viewer's model is made before it opens, so its first frame already has the photo (build 12 flickered).
    private func open(_ key: String) {
        // A finger lifted from a pinch is not a tap on the photo under it.
        guard !pinch.busy else { return }
        guard let viewer = tab.openViewer(key: key) else { return }
        viewing = ViewerTarget(key: key, box: ViewerBox(viewer))
    }

    @ToolbarContentBuilder
    private var toolbar: some ToolbarContent {
        if selecting {
            ToolbarItem(placement: .topBarLeading) {
                if tab.selectedCount > 0 {
                    Button(W.SELECT_NONE) { tab.clearSelection() }
                } else {
                    Button(W.SELECT_ALL) { tab.selectAll() }
                }
            }
            ToolbarItem(placement: .topBarTrailing) {
                Button(W.DONE) {
                    tab.clearSelection()
                    selecting = false
                }
                .buttonStyle(.glassProminent)
                .tint(Palette.emberFill)
            }
            ToolbarItemGroup(placement: .bottomBar) {
                Button {
                    shareKeys = tab.selectedKeys
                } label: {
                    Label(W.SHARE, systemImage: "square.and.arrow.up")
                }
                .disabled(tab.selectedCount == 0)
                Spacer()
                Button {
                    tab.favouriteSelected()
                } label: {
                    Label(tab.selectionAllFavourite ? W.UNFAVOURITE : W.FAVOURITE, systemImage: tab.selectionAllFavourite ? "heart.slash" : "heart")
                }
                .disabled(tab.selectedCount == 0)
                Spacer()
                Button {
                    addToAlbum = AlbumTarget(itemKey: "")
                } label: {
                    Label(W.ADD_TO_ALBUM, systemImage: "rectangle.stack.badge.plus")
                }
                .disabled(tab.selectedCount == 0)
                Spacer()
                Button(role: .destructive) {
                    askDelete = true
                } label: {
                    Label(W.DELETE, systemImage: "trash")
                }
                .disabled(tab.selectedCount == 0)
            }
        } else {
            ToolbarItemGroup(placement: .topBarTrailing) {
                Button {
                    searching = true
                } label: {
                    Label(W.SEARCH, systemImage: "magnifyingglass")
                }
                Menu {
                    moreMenu
                } label: {
                    Label(W.MORE, systemImage: "ellipsis")
                }
            }
            // Lock stands alone, so the system never folds it into the overflow (plan §4.3). A long press offers
            // lockdown, as Android's long press does.
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    Button("Lockdown", systemImage: "lock.trianglebadge.exclamationmark") { gallery.lockdown() }
                } label: {
                    Label(W.LOCK, systemImage: "lock.fill")
                } primaryAction: {
                    gallery.lockNow()
                }
            }
        }
    }

    @ViewBuilder
    private var moreMenu: some View {
        Button(W.SELECT, systemImage: "checkmark.circle") { selecting = true }
        Button(W.ZOOM_IN, systemImage: "plus.magnifyingglass") { pinch.zoom(by: -1) }
            .disabled(step == 0 || tab.empty != IosEmpty.notEmpty)
        Button(W.ZOOM_OUT, systemImage: "minus.magnifyingglass") { pinch.zoom(by: 1) }
            .disabled(step == Int(GridZoom.companion.LAST) || tab.empty != IosEmpty.notEmpty)
        Picker(selection: Binding(get: { Int(tab.sortIndex) }, set: { tab.setSort(index: Int32($0)) })) {
            Text(W.SORT_TAKEN_NEWEST).tag(0)
            Text(W.SORT_TAKEN_OLDEST).tag(1)
            Text(W.SORT_ADDED_NEWEST).tag(2)
            Text(W.SORT_ADDED_OLDEST).tag(3)
        } label: {
            Label(W.SORT, systemImage: "arrow.up.arrow.down")
        }
        .pickerStyle(.menu)
        Picker(selection: Binding(get: { Int(tab.showIndex) }, set: { tab.setShow(index: Int32($0)) })) {
            Text(W.SHOW_ALL).tag(0)
            Text(W.SHOW_PHOTOS).tag(1)
            Text(W.SHOW_VIDEOS).tag(2)
            Text(W.SHOW_FAVOURITES).tag(3)
        } label: {
            Label(W.SHOW, systemImage: "line.3.horizontal.decrease")
        }
        .pickerStyle(.menu)
        if inAlbum {
            Button(W.RENAME_ALBUM, systemImage: "pencil") { naming = NameTarget(kind: .rename, withSelection: false) }
            Button(W.DELETE_ALBUM, systemImage: "trash", role: .destructive) { askDeleteAlbum = true }
        } else {
            Button(W.NEW_ALBUM, systemImage: "plus.rectangle.on.rectangle") { naming = NameTarget(kind: .new, withSelection: false) }
            Divider()
            Button {
                onDeleted()
            } label: {
                Label("\(W.RECENTLY_DELETED) (\(tab.deletedCount))", systemImage: "trash")
            }
        }
    }

    @ViewBuilder
    private func emptyView(_ empty: IosEmpty) -> some View {
        if empty == IosEmpty.emptyVault {
            // No button: Camera and Import float below.
            EmptyMessage(title: W.EMPTY_VAULT, line: W.EMPTY_VAULT_LINE, mood: CatMood.sayCheese)
        } else if empty == IosEmpty.emptyAlbum {
            EmptyMessage(title: W.EMPTY_ALBUM, line: W.EMPTY_ALBUM_LINE, mood: CatMood.sayCheese)
        } else if empty == IosEmpty.inAlbums {
            EmptyMessage(
                title: W.IN_ALBUMS, line: W.IN_ALBUMS_LINE, mood: CatMood.sayCheese,
                button: W.SHOW_EVERYTHING, action: { tab.setShow(index: 0) }
            )
        } else if empty == IosEmpty.noFavourites {
            EmptyMessage(
                title: W.NO_FAVOURITES, line: W.NO_FAVOURITES_LINE, mood: CatMood.nothingFound,
                button: W.SHOW_EVERYTHING, action: { tab.clearFilter() }
            )
        } else if empty == IosEmpty.nothingMatches {
            EmptyMessage(title: W.NOTHING_MATCHES, mood: CatMood.nothingFound, button: W.CLEAR_SEARCH, action: {
                searchText = ""
                tab.setSearch(text: "")
            })
        } else {
            EmptyMessage(title: W.NO_FIT, mood: CatMood.nothingFound, button: W.SHOW_EVERYTHING, action: { tab.clearFilter() })
        }
    }
}

/// The grid's content, where tiles' places are measured for drag to select.
private let photosGridSpace = "photos-grid"

struct ViewerTarget: Identifiable {
    let key: String
    let box: ViewerBox
    var id: String { key }
}

struct AlbumTarget: Identifiable {
    /// Empty: the selection.
    let itemKey: String
    var id: String { "album-" + itemKey }
}

/// The album row: square covers with name and count; a "New Album" card last. Kept inside the safe area, so on
/// iPhone Duo's outer display it stops at the side rail (boards fix 3).
private struct AlbumRow: View {
    let tab: IosPhotosTab
    let watch: KotlinWatch
    let onNew: () -> Void

    var body: some View {
        let _ = watch.tick
        ScrollView(.horizontal, showsIndicators: false) {
            LazyHStack(alignment: .top, spacing: 12) {
                ForEach(tab.albums, id: \.key) { album in
                    Button {
                        tab.openAlbum(key: album.key)
                    } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            ThumbView(key: album.key) { key, done in tab.albumCover(albumKey: key, onReady: done) }
                                .frame(width: 110, height: 110)
                                .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                            Text(album.name).font(.subheadline.weight(.medium)).foregroundStyle(.primary).lineLimit(1)
                            Text(album.countText).font(.caption).foregroundStyle(Palette.muted)
                        }
                        .frame(width: 110, alignment: .leading)
                    }
                    .buttonStyle(.plain)
                    .accessibilityElement(children: .combine)
                }
                Button(action: onNew) {
                    VStack(spacing: 6) {
                        Image(systemName: "plus").font(.title2)
                        Text(W.NEW_ALBUM).font(.subheadline)
                    }
                    .frame(width: 110, height: 110)
                    .background(Color(.secondarySystemFill), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                }
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 16)
        }
        .padding(.top, 4)
        .padding(.bottom, 12)
    }
}

/// "December 2026" and its count; while selecting, "Select" or "Clear" for the whole month.
private struct MonthHeader: View {
    let tab: IosPhotosTab
    let watch: KotlinWatch
    let month: IosMonth
    let selecting: Bool

    var body: some View {
        let _ = watch.tick
        let all = selecting && tab.monthSelected(monthKey: month.key)
        HStack(alignment: .firstTextBaseline) {
            Text(month.title).font(.headline).lineLimit(1).minimumScaleFactor(0.6)
            Spacer()
            if selecting {
                Button(all ? "Clear" : W.SELECT) { tab.toggleMonth(monthKey: month.key) }
                    .font(.subheadline.weight(.medium))
                    .frame(minHeight: 44)
            } else {
                Text(month.countText).font(.footnote).foregroundStyle(Palette.muted).monospacedDigit()
                    .lineLimit(1).minimumScaleFactor(0.6)
            }
        }
        .padding(.horizontal, 16)
        .padding(.top, 14)
        .padding(.bottom, 6)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isHeader)
    }
}

/// One tile: the thumbnail, a video's length, a favourite's heart, and the selection tick.
private struct TileView: View {
    let tab: IosPhotosTab
    let watch: KotlinWatch
    let tile: IosTile
    let selecting: Bool
    let inAlbum: Bool
    /// The smallest step: no heart or timer (VoiceOver still says them), and a smaller video length.
    let bare: Bool
    let zoom: Namespace.ID
    let onOpen: () -> Void
    let onAddToAlbum: () -> Void
    let onShare: () -> Void

    var body: some View {
        let _ = watch.tick
        let selected = selecting && tab.isSelected(key: tile.key)
        Button {
            if selecting { tab.toggle(key: tile.key) } else { onOpen() }
        } label: {
            ThumbView(key: tile.key) { key, done in tab.thumbnail(key: key, onReady: done) }
                .aspectRatio(1, contentMode: .fit)
                // Build 20 (Owner: videos could not be told apart): a video's length at the bottom right on a soft
                // shade, as in Apple Photos, at every size. A video whose length is unknown shows the video mark.
                .overlay(alignment: .bottom) {
                    if tile.isVideo && !selected {
                        LinearGradient(colors: [.clear, .black.opacity(0.45)], startPoint: .top, endPoint: .bottom)
                            .frame(height: bare ? 18 : 26)
                            .allowsHitTesting(false)
                    }
                }
                .overlay(alignment: .bottomTrailing) {
                    if tile.isVideo && !selected {
                        Group {
                            if let length = tile.durationText {
                                Text(length)
                                    .font(.system(size: bare ? 9 : 12, weight: .semibold))
                                    .monospacedDigit()
                                    .lineLimit(1)
                                    .minimumScaleFactor(0.7)
                            } else {
                                Image(systemName: "video.fill").font(.system(size: bare ? 8 : 10))
                            }
                        }
                        .foregroundStyle(.white)
                        .shadow(color: .black.opacity(0.4), radius: 1)
                        .padding(.trailing, bare ? 3 : 5)
                        .padding(.bottom, bare ? 2 : 4)
                        .allowsHitTesting(false)
                    }
                }
                .overlay(alignment: .bottomLeading) {
                    HStack(spacing: 3) {
                        if !bare && tile.favourite {
                            Image(systemName: "heart.fill").font(.caption2)
                        }
                        if !bare && tile.hasTimer {
                            // Auto-delete is set (Owner, build 13: show it in the grid).
                            Image(systemName: "timer").font(.caption2.weight(.semibold))
                        }
                    }
                    .foregroundStyle(.white)
                    .shadow(color: .black.opacity(0.5), radius: 2)
                    .padding(5)
                }
                .overlay(alignment: .bottomTrailing) {
                    if selected {
                        Image(systemName: "checkmark.circle.fill")
                            .font(.title3)
                            .symbolRenderingMode(.palette)
                            .foregroundStyle(.white, Palette.emberFill)
                            .padding(4)
                    }
                }
                .opacity(selected ? 0.85 : 1)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .matchedTransitionSource(id: tile.key, in: zoom)
        .accessibilityLabel(tile.label)
        .accessibilityAddTraits(selected ? .isSelected : [])
        .contextMenu {
            if !selecting {
                Button(W.SHARE, systemImage: "square.and.arrow.up", action: onShare)
                Button(tile.favourite ? W.UNFAVOURITE : W.FAVOURITE, systemImage: tile.favourite ? "heart.slash" : "heart") {
                    tab.setFavourite(key: tile.key, on: !tile.favourite)
                }
                Button(W.ADD_TO_ALBUM, systemImage: "rectangle.stack.badge.plus", action: onAddToAlbum)
                if inAlbum {
                    Button(W.USE_AS_COVER, systemImage: "photo") { tab.useAsCover(itemKey: tile.key) }
                    Button(W.REMOVE_FROM_ALBUM, systemImage: "rectangle.stack.badge.minus") { tab.removeFromAlbum(itemKey: tile.key) }
                }
                Button(W.DELETE, systemImage: "trash", role: .destructive) { tab.delete(key: tile.key) }
            }
        }
    }
}

/// A backup that keeps failing, or the reminder (Android's two cards): closed until the next unlock.
private struct BackupCard: View {
    let card: IosBackupCard
    let onOpen: () -> Void
    let onClose: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Image(systemName: "exclamationmark.shield.fill")
                    .foregroundStyle(card.failing ? Palette.rose : Palette.amberText)
                    .accessibilityHidden(true)
                Text(card.title).font(.subheadline.weight(.semibold))
                Spacer(minLength: 4)
                Button(action: onClose) {
                    Image(systemName: "xmark").font(.footnote.weight(.semibold)).foregroundStyle(Palette.muted).frame(width: 44, height: 32)
                }
                .accessibilityLabel(V.CLOSE)
            }
            Text(card.detail).font(.footnote).foregroundStyle(Palette.muted)
            Button(V.BACKUP, action: onOpen).font(.subheadline.weight(.semibold)).tint(Palette.ember).frame(minHeight: 32)
        }
        .padding(.leading, 14).padding(.trailing, 4).padding(.vertical, 8)
        .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .padding(.horizontal, 16)
        .padding(.bottom, 10)
    }
}

/// The import's progress at the top of the grid, then once its summary (Android's `ImportStatus`).
private struct ImportCard: View {
    let tab: IosPhotosTab
    let watch: KotlinWatch
    let line: String

    var body: some View {
        let _ = watch.tick
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .firstTextBaseline) {
                Text(line).font(.subheadline.weight(.medium))
                Spacer()
                if tab.importing {
                    Button("Stop") { tab.stopImport() }.font(.subheadline)
                } else {
                    Button(W.OK) { tab.dismissImport() }.font(.subheadline.weight(.semibold))
                }
            }
            if tab.importing {
                ProgressView(value: tab.importProgress).tint(Palette.ember)
            }
            if let note = tab.importNote {
                Text(note).font(.footnote).foregroundStyle(Palette.muted)
            }
        }
        .padding(14)
        .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .padding(.horizontal, 16)
        .padding(.bottom, 10)
    }
}

/// "Moved to Recently Deleted. Undo", for 5 seconds, above the floating pair (LESSONS: Undo above the buttons).
struct UndoBar: View {
    let text: String
    let onUndo: () -> Void
    let onTimeout: () -> Void
    /// Covered by another screen (the viewer, an open note): the 6 seconds wait until it is seen again.
    var paused: Bool = false

    /*
     * Build 15 (Owner: "undo doesn't work anywhere"): the bar could time out while the viewer or a note covered it,
     * and its Undo was a small plain word. Now the time runs only while the bar is seen, Undo is a filled button that
     * is easy to hit, and a tap gives a light tap back.
     */
    var body: some View {
        HStack(spacing: 12) {
            Text(text).font(.subheadline).lineLimit(2)
            Button {
                UIImpactFeedbackGenerator(style: .light).impactOccurred()
                onUndo()
            } label: {
                Text(W.UNDO).font(.subheadline.weight(.semibold)).padding(.horizontal, 6).frame(minHeight: 32)
            }
            .buttonStyle(.glassProminent)
            .tint(Palette.emberFill)
            .foregroundStyle(Palette.onEmber)
        }
        .padding(.leading, 16)
        .padding(.trailing, 6)
        .padding(.vertical, 6)
        .glassEffect(.regular, in: Capsule())
        .padding(.trailing, 16)
        .task(id: "\(text)-\(paused)") {
            guard !paused else { return }
            try? await Task.sleep(for: .seconds(6))
            if !Task.isCancelled { onTimeout() }
        }
    }
}
