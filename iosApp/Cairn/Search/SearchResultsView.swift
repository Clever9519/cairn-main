import Shared
import SwiftUI

/*
 * What the search page shows (Owner's screen 2): before anything is typed People, Categories and colours; then the groups
 * with their counts and See All. On a wide screen (iPhone Duo open) two even columns: before typing the offers side by
 * side, with results the groups beside them, so nothing lies on the fold. Drawn from `IosSearch` only.
 */

/// From this width on there is room for two columns of a phone's width each.
private let twoColumns: CGFloat = 700

/// What a tap on the page asks for.
struct SearchTaps {
    let smart: (String) -> Void
    let colour: (String) -> Void
    /// The photo, and the photos it is shown among.
    let photo: (String, [String]) -> Void
    let row: (IphoneSearchRow) -> Void
    /// A recording's circle: it plays in its row, or closes.
    let play: (String) -> Void
    /// Its note and its words, under the player.
    let note: (String) -> Void
    let showText: (String) -> Void
    /// What a hold offers on a photo (kind "photo") or a row.
    let hold: (String, String, Bool) -> SearchHoldMenu?
    /// A swipe on a recording or a file: the same question as on its tab.
    let swipeDelete: (String) -> Void
    let journal: () -> Void
}

struct SearchResultsView: View {
    let gallery: IosGallery
    let box: SessionBox<IosSearch>
    /// What plays the recordings found, and the one that is open.
    let audio: IosAudioTab?
    let sound: SearchSound
    let taps: SearchTaps
    /// The viewer grows out of its tile.
    let zoom: Namespace.ID
    /// How many photos stand across, for the page's choosing bar.
    var onColumns: (Int32) -> Void = { _ in }

    private var search: IosSearch { box.session }
    @Environment(\.dynamicTypeSize) private var textSize
    /// The faces' columns grow with the text, so a name is not cut to a few letters; capped, as the albums row is.
    @ScaledMetric(relativeTo: .caption) private var scaledChip: CGFloat = 80
    private var chipWidth: CGFloat { min(max(scaledChip, 80), 160) }
    /// Drag to select, as on the Photos grid: where the tiles stand, and the scroll that follows the finger.
    @State private var frames = TileFrames()
    @State private var scroller = GridScroller()
    @State private var dragging = false
    @State private var lastPoint: CGPoint = .zero

    /// Where the headers and rows stand, to keep the place when the page changes between the grid and the list.
    @State private var places = ScrollPlaces()
    /// The place left for See All, to go back to.
    @State private var beforeAll: String?

    var body: some View {
        let _ = box.watch.tick
        GeometryReader { space in
            let _ = box.watch.tick
            let wide = space.size.width >= twoColumns
            let beside = wide && search.active
            // The Photos grid's own size, which a pinch changes, and twice as many on a wide screen.
            let width = beside ? space.size.width / 2 : space.size.width
            let columns: Int32 = GridZoom.companion.columns(step: Int32(GridSteps.shared.step), wide: width > 600)
            let sections: [IphoneSearchSection] = search.active ? search.sections(columns: columns) : []
            ScrollViewReader { scroll in
                Watched(box.watch) {
                    HStack(spacing: 0) {
                        if beside {
                            groupList(sections) { key in withAnimation { scroll.scrollTo(key, anchor: .top) } }
                                .frame(width: space.size.width / 2)
                        }
                        // The same list whether the groups stand beside it or not, so its place is kept at a fold.
                        Group {
                            if search.active {
                                // Kotlin decides which: a page with photos is never a list.
                                if search.usesList(columns: columns) {
                                    listed(sections, columns: columns)
                                } else {
                                    scrolled(sections, columns: columns)
                                }
                            } else {
                                ScrollView { start(wide: wide) }
                            }
                        }
                        .scrollDismissesKeyboard(.immediately)
                        // Where the results begin, on the screen: the list is UIKit's, which a named space does not reach.
                        .onGeometryChange(for: CGFloat.self) { $0.frame(in: .global).minY } action: { places.origin = $0 }
                        // The same place in the other one; See All starts at its top and Back returns.
                        .onChange(of: search.active && search.usesList(columns: columns)) { _, _ in
                            if let place = places.top { restore(scroll, place) }
                        }
                        .onChange(of: search.allKey) { old, now in
                            if old == nil, now != nil {
                                beforeAll = places.top
                            } else if now == nil, let back = beforeAll {
                                beforeAll = nil
                                restore(scroll, back)
                            }
                        }
                    }
                }
            }
            .onChange(of: columns, initial: true) { _, now in onColumns(now) }
        }
        // Back from See All; the button is in the bar.
        .accessibilityAction(.escape) { _ = search.leaveAll() }
        // And by a swipe from the leading edge, as back anywhere else. While choosing, the drag selects.
        .gesture(BackEdgePan {
            if !search.selecting { _ = search.leaveAll() }
        })
    }

    private func groupList(_ sections: [IphoneSearchSection], go: @escaping (String) -> Void) -> some View {
        List(sections, id: \.key) { section in
            Button { go(section.key) } label: {
                LabeledContent(section.title, value: "\(section.count)")
                    .frame(maxWidth: .infinity, minHeight: 44)
                    .contentShape(.rect)
            }
            .buttonStyle(.plain)
        }
        .listStyle(.plain)
        .privacySensitive()
    }

    // MARK: Before anything is typed

    private func start(wide: Bool) -> some View {
        let start = search.start
        let layout = wide
            ? AnyLayout(HStackLayout(alignment: .top, spacing: 24))
            : AnyLayout(VStackLayout(alignment: .leading, spacing: 20))
        return VStack(alignment: .leading, spacing: 20) {
            if let title = start.introTitle {
                intro(title, start.introBody ?? "")
            }
            layout {
                VStack(alignment: .leading, spacing: 20) {
                    if !start.people.isEmpty { people(start.people) }
                    if !start.categories.isEmpty { categories(start.categories) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                if !start.colours.isEmpty {
                    colours(start.colours).frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            if let line = start.notReadLine { notRead(line) }
        }
        .padding(16)
        .privacySensitive()
    }

    private func intro(_ title: String, _ line: String) -> some View {
        Button { gallery.openSmartFeatures() } label: {
            HStack(spacing: 14) {
                Image(systemName: "sparkles").font(.title2).foregroundStyle(Palette.ember).accessibilityHidden(true)
                TwoLines(title: title, line: line)
                Spacer(minLength: 0)
                Image(systemName: "chevron.forward").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary).accessibilityHidden(true)
            }
            .padding(16)
            .background(Color(.secondarySystemBackground), in: .rect(cornerRadius: 16))
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
    }

    private func heading(_ title: String) -> some View {
        Text(title).font(.headline).accessibilityAddTraits(.isHeader)
    }

    private func people(_ chips: [IphoneSearchChip]) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            heading("People")
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(alignment: .top, spacing: 14) {
                    ForEach(chips, id: \.key) { chip in
                        Button { taps.smart(chip.key) } label: {
                            VStack(spacing: 6) {
                                SearchFace(search: search, key: chip.key).frame(width: 64, height: 64)
                                Text(chip.name).font(.caption)
                                    .lineLimit(textSize.isAccessibilitySize ? nil : 2)
                                    .multilineTextAlignment(.center)
                            }
                            .frame(width: chipWidth)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }
    }

    private func categories(_ chips: [IphoneSearchChip]) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            heading("Categories")
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(chips, id: \.key) { chip in
                        Button { taps.smart(chip.key) } label: {
                            HStack(spacing: 8) {
                                cover(chip.cover).frame(width: 32, height: 32).clipShape(.circle)
                                Text(chip.name).font(.subheadline.weight(.medium)).lineLimit(1)
                            }
                            .padding(.leading, 6)
                            .padding(.trailing, 14)
                            .frame(minHeight: 44)
                            .background(Color(.secondarySystemBackground), in: .capsule)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }
    }

    @ViewBuilder private func cover(_ key: String?) -> some View {
        if let key {
            ThumbView(key: key) { key, done in search.thumbnail(key: key, onReady: done) }
        } else {
            Color(.secondarySystemFill)
        }
    }

    private func colours(_ words: [String]) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            heading("Colours")
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 44), spacing: 4)], spacing: 8) {
                ForEach(words, id: \.self) { word in
                    Button { taps.colour(word) } label: {
                        Circle()
                            .fill(colour(word))
                            .overlay { Circle().strokeBorder(Palette.muted.opacity(0.4), lineWidth: 1) }
                            .frame(width: 36, height: 36)
                            .frame(width: 44, height: 44)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(word)
                }
            }
        }
    }

    private func colour(_ word: String) -> Color {
        switch word {
        case "red": .red
        case "orange": .orange
        case "yellow": .yellow
        case "green": .green
        case "blue": .blue
        case "purple": .purple
        default: .white
        }
    }

    private func notRead(_ line: String) -> some View {
        Text(line).font(.footnote).foregroundStyle(Palette.muted).frame(maxWidth: .infinity)
    }

    // MARK: Results

    /// Once the other view has drawn.
    private func restore(_ scroll: ScrollViewProxy, _ place: String) {
        Task {
            try? await Task.sleep(for: .milliseconds(50))
            scroll.scrollTo(place, anchor: .top)
        }
    }

    /// Only for a page without photos: a recording's or a file's row swipes as on its tab.
    private func listed(_ sections: [IphoneSearchSection], columns: Int32) -> some View {
        List {
            ForEach(sections, id: \.key) { section in
                Section {
                    ForEach(section.rows, id: \.key) { row in
                        entry(row)
                            .placed(row.key, in: places)
                            .swipeActions(edge: .trailing) {
                                // As on the tabs: recordings and files swipe, notes are held.
                                if !search.selecting && row.kind != "note" {
                                    Button(W.DELETE, systemImage: "trash") { taps.swipeDelete(row.key) }.tint(.red)
                                }
                            }
                    }
                    lessButton(section)
                } header: {
                    head(section).textCase(nil).foregroundStyle(Color.primary).placed(section.key, in: places)
                }
            }
            bottom(columns: columns).listRowBackground(Color.clear)
        }
        .listStyle(.insetGrouped)
        .modifier(SaidResults(said: search.announcement(columns: columns)))
    }

    /// With photos: a scrolling lazy grid, its rows drawn as the list's inset groups. A row's Delete is in its hold.
    private func scrolled(_ sections: [IphoneSearchSection], columns: Int32) -> some View {
        ScrollView {
            // The header, the grid and each row are the stack's own children, so it makes only what shows.
            LazyVStack(alignment: .leading, spacing: 0) {
                ForEach(sections, id: \.key) { section in
                    head(section)
                        .padding(.horizontal, 16)
                        .padding(.top, 20)
                        .padding(.bottom, 8)
                        .placed(section.key, in: places)
                    if !section.months.isEmpty {
                        // See All of photos: under months, as on the Photos tab.
                        ForEach(section.months, id: \.key) { month in
                            monthLine(month)
                            grid(month.photos, columns: columns)
                        }
                    } else if !section.photos.isEmpty {
                        grid(section.photos, columns: columns)
                    }
                    ForEach(section.rows, id: \.key) { row in
                        let first: Bool = row.key == section.rows.first?.key
                        let last: Bool = row.key == section.rows.last?.key
                        VStack(spacing: 0) {
                            if !first { Divider().padding(.leading, 52) }
                            entry(row).padding(.horizontal, 16).padding(.vertical, 6)
                        }
                        .background(
                            Color(.secondarySystemGroupedBackground),
                            in: UnevenRoundedRectangle(
                                topLeadingRadius: first ? 10 : 0, bottomLeadingRadius: last ? 10 : 0,
                                bottomTrailingRadius: last ? 10 : 0, topTrailingRadius: first ? 10 : 0
                            )
                        )
                        .padding(.horizontal, 16)
                        .placed(row.key, in: places)
                    }
                    lessButton(section)
                }
                bottom(columns: columns).padding(.horizontal, 16)
            }
            .padding(.vertical, 8)
            .coordinateSpace(.named(searchGridSpace))
            .gesture(SelectPan(enabled: search.selecting, space: searchGridSpace, scroller: scroller) { point, state in
                drag(point, state, columns: columns)
            })
        }
        // A pinch changes the size, as on the Photos grid, without its moving layers.
        .simultaneousGesture(MagnifyGesture().onEnded { value in pinched(value.magnification) })
        // The grid moved under a held finger: the finger now points at the tiles that came under it.
        .task(id: dragging) {
            while dragging, !Task.isCancelled {
                let moved: CGFloat = scroller.step()
                if moved != 0 { drag(CGPoint(x: lastPoint.x, y: lastPoint.y + moved), .changed, columns: columns) }
                try? await Task.sleep(for: .milliseconds(16))
            }
        }
        .background(Color(.systemGroupedBackground))
        .modifier(SaidResults(said: search.announcement(columns: columns)))
    }

    private func grid(_ keys: [String], columns: Int32) -> some View {
        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 2), count: Int(columns)), spacing: 2) {
            ForEach(keys, id: \.self) { key in
                photo(key, columns: columns)
            }
        }
        .clipShape(.rect(cornerRadius: 10))
        .padding(.horizontal, 16)
    }

    private func monthLine(_ month: IphoneSearchMonth) -> some View {
        let _ = box.watch.tick
        let selecting: Bool = search.selecting
        let all: Bool = selecting && search.allChosen(keys: month.photos)
        return MonthLine(title: month.title, countText: month.countText, selecting: selecting, all: all) { search.toggleAll(keys: month.photos) }
    }

    private func drag(_ point: CGPoint, _ state: UIGestureRecognizer.State, columns: Int32) {
        lastPoint = point
        let key: String? = frames.keys(at: point).first
        switch state {
        case .began:
            if let key {
                search.dragStart(key: key)
                dragging = true
            }
        case .changed:
            if let key { search.dragTo(key: key, columns: columns) }
        default:
            dragging = false
            search.dragEnd()
        }
    }

    private func pinched(_ scale: CGFloat) {
        if scale > 1.2 { GridSteps.shared.zoom(by: -1) }
        if scale < 0.8 { GridSteps.shared.zoom(by: 1) }
    }

    @ViewBuilder private func lessButton(_ section: IphoneSearchSection) -> some View {
        if let less = section.lessLikely {
            Button { search.showLessLikely() } label: {
                Text(less).frame(maxWidth: .infinity, minHeight: 44).contentShape(.rect)
            }
        }
    }

    @ViewBuilder private func bottom(columns: Int32) -> some View {
        if search.pending {
            ProgressView().frame(maxWidth: .infinity)
        }
        if let everything = search.everythingLine(columns: columns) {
            // All of it on one page, to choose from in one round.
            Button { search.seeEverything() } label: {
                Text(everything).frame(maxWidth: .infinity, minHeight: 44).contentShape(.rect)
            }
        }
        if let nothing = search.nothingTitle(columns: columns) {
            // Narrowed by a filter, the way out is offered, as on the tabs.
            EmptyMessage(
                title: nothing, line: search.nothingBody, mood: CatMood.nothingFound,
                button: search.narrowed ? W.SHOW_EVERYTHING : nil, action: { search.showEverything() }
            )
        }
        if let line = search.notReadLine(columns: columns) { notRead(line) }
    }

    private func photo(_ key: String, columns: Int32) -> some View {
        let _ = box.watch.tick
        let mark: IphoneSearchMark? = search.mark(key: key)
        let chosen: Bool = search.selecting && search.isChosen(key: key)
        return Button {
            if search.selecting { search.toggle(key: key) } else { taps.photo(key, search.everyPhoto(columns: columns)) }
        } label: {
            Color.clear
                .aspectRatio(1, contentMode: .fit)
                .overlay { ThumbView(key: key) { key, done in search.thumbnail(key: key, onReady: done) } }
                .clipped()
                .overlay(alignment: .bottomLeading) { marks(mark) }
                .overlay(alignment: .bottomTrailing) {
                    if search.selecting { checkMark(chosen) } else { length(mark) }
                }
                .contentShape(.rect)
        }
        .buttonStyle(.borderless)
        .matchedTransitionSource(id: key, in: zoom)
        .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(searchGridSpace)) } action: { frames.frames[key] = $0 }
        .onAppear { frames.shown.insert(key) }
        .onDisappear { frames.shown.remove(key) }
        .accessibilityLabel(mark?.label ?? "Photo")
        .accessibilityAddTraits(chosen ? .isSelected : [])
        .contextMenu {
            if !search.selecting { taps.hold("photo", key, mark?.favourite ?? false) }
        }
    }

    private func marks(_ mark: IphoneSearchMark?) -> some View {
        HStack(spacing: 3) {
            if mark?.favourite == true { Image(systemName: "heart.fill") }
            if mark?.hasTimer == true { Image(systemName: "timer") }
        }
        .font(.caption2.weight(.semibold))
        .foregroundStyle(.white)
        .shadow(color: .black.opacity(0.5), radius: 2)
        .padding(5)
        .accessibilityHidden(true)
    }

    @ViewBuilder private func length(_ mark: IphoneSearchMark?) -> some View {
        if let mark, mark.isVideo {
            Group {
                if let text = mark.durationText {
                    Text(text).font(.caption2.weight(.semibold)).monospacedDigit().lineLimit(1)
                } else {
                    Image(systemName: "video.fill").font(.caption2)
                }
            }
            .foregroundStyle(.white)
            .shadow(color: .black.opacity(0.6), radius: 2)
            .padding(4)
            .dynamicTypeSize(...DynamicTypeSize.xxLarge)
            .accessibilityHidden(true)
        }
    }

    private func checkMark(_ chosen: Bool) -> some View {
        Image(systemName: chosen ? "checkmark.circle.fill" : "circle")
            .font(.title3)
            .symbolRenderingMode(.palette)
            .foregroundStyle(.white, chosen ? Palette.emberFill : .black.opacity(0.35))
            .padding(4)
            .accessibilityHidden(true)
    }

    /// The buttons stand beside the title; at the accessibility text sizes under it.
    private func head(_ section: IphoneSearchSection) -> some View {
        let _ = box.watch.tick
        let count: String = section.count == 1 ? "1 item" : "\(section.count) items"
        let large: Bool = textSize.isAccessibilitySize
        let layout = large
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
            : AnyLayout(HStackLayout(spacing: 10))
        return layout {
            HStack(spacing: 10) {
                if section.kind == "person" {
                    SearchFace(search: search, key: section.key).frame(width: 40, height: 40)
                }
                VStack(alignment: .leading, spacing: 1) {
                    Text(section.title).font(.headline)
                    Text(count).font(.footnote).foregroundStyle(Palette.muted)
                }
                .accessibilityElement(children: .combine)
                .accessibilityAddTraits(.isHeader)
            }
            if !large { Spacer(minLength: 8) }
            if section.journal {
                Button { taps.journal() } label: {
                    Text(T.JOURNAL).frame(minHeight: 44).contentShape(.rect)
                }
                .buttonStyle(.borderless)
            }
            // As the Photos tab's groups while choosing: the whole of one at a tap, where all of it is drawn.
            if search.selecting && !section.seeAll && search.allKey != section.key {
                let keys: [String] = section.photos + section.rows.map(\.key)
                let word: String = search.allChosen(keys: keys) ? "Clear" : W.SELECT
                Button { search.toggleAll(keys: keys) } label: {
                    Text(word).frame(minHeight: 44).contentShape(.rect)
                }
                    .buttonStyle(.borderless)
                    .accessibilityLabel("\(word), \(section.title)")
            }
            if section.seeAll {
                Button {
                    if section.album { taps.smart(section.key) } else { search.seeAll(key: section.key) }
                } label: {
                    Text(search.seeAllWord).frame(minHeight: 44).contentShape(.rect)
                }
                .buttonStyle(.borderless)
                .accessibilityLabel("See all, \(section.title)")
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// A recording plays in its row; while choosing it is a row like the others.
    @ViewBuilder private func entry(_ row: IphoneSearchRow) -> some View {
        let _ = box.watch.tick
        if row.kind == "audio", !search.selecting, let audio {
            SearchSoundRow(gallery: gallery, tab: audio, watch: box.watch, sound: sound, row: row, taps: taps)
        } else {
            found(row)
        }
    }

    private func found(_ row: IphoneSearchRow) -> some View {
        let _ = box.watch.tick
        let symbol: String = row.kind == "note" ? "note.text" : (row.kind == "audio" ? "waveform" : "doc")
        let chosen: Bool = search.selecting && search.isChosen(key: row.key)
        return Button {
            if search.selecting { search.toggle(key: row.key) } else { taps.row(row) }
        } label: {
            HStack(spacing: 14) {
                if search.selecting {
                    Image(systemName: chosen ? "checkmark.circle.fill" : "circle")
                        .font(.title3)
                        .foregroundStyle(chosen ? Palette.ember : Palette.muted)
                        .accessibilityHidden(true)
                }
                Image(systemName: symbol).foregroundStyle(Palette.ember).frame(width: 24).accessibilityHidden(true)
                SearchRowWords(row: row)
            }
            .frame(minHeight: 44)
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(chosen ? .isSelected : [])
        .contextMenu {
            if !search.selecting { taps.hold(row.kind, row.key, row.favourite) }
        }
    }
}

/// A person's round picture, erased by Kotlin when the view goes or the vault locks.
private struct SearchFace: View {
    let search: IosSearch
    let key: String
    @State private var loader = ThumbLoader()

    var body: some View {
        Circle()
            .fill(Color(.secondarySystemFill))
            .overlay {
                if let image = loader.image { Image(uiImage: image).resizable().scaledToFill() }
            }
            .clipShape(.circle)
            .accessibilityHidden(true)
            .onAppear { loader.load(key) { done in search.face(key: key, onReady: done) } }
            .onDisappear { loader.stop() }
    }
}

/// The grid's content, where tiles' places are measured for drag to select.
private let searchGridSpace = "search-grid"

/// How far down each header and row on screen stands. Not observed: writing it must not draw the page again.
private final class ScrollPlaces {
    var at: [String: CGFloat] = [:]
    var origin: CGFloat = 0

    /// The one at the top of what shows.
    var top: String? {
        at.filter { $0.value >= origin - 40 }.min { $0.value < $1.value }?.key
    }
}

private extension View {
    /// Gives a header or a row its name for scrolling to, and notes where it stands while it shows.
    func placed(_ key: String, in places: ScrollPlaces) -> some View {
        id(key)
            .onGeometryChange(for: CGFloat.self) { $0.frame(in: .global).minY } action: { places.at[key] = $0 }
            .onDisappear { places.at[key] = nil }
    }
}

/// A drag from the screen's leading edge (iOS counts about 20 points), at least 60 points to the right. Once it is one,
/// the touch is taken from what lies under it, so nothing is tapped; taps and scrolling elsewhere never start it.
private struct BackEdgePan: UIGestureRecognizerRepresentable {
    let onBack: () -> Void

    func makeUIGestureRecognizer(context: Context) -> UIScreenEdgePanGestureRecognizer {
        let pan = UIScreenEdgePanGestureRecognizer(target: nil, action: nil)
        pan.edges = .left
        pan.maximumNumberOfTouches = 1
        return pan
    }

    func handleUIGestureRecognizerAction(_ recognizer: UIScreenEdgePanGestureRecognizer, context: Context) {
        guard recognizer.state == .ended, recognizer.translation(in: recognizer.view).x >= 60 else { return }
        onBack()
    }
}

/// The number of results, said once the words have settled.
private struct SaidResults: ViewModifier {
    let said: String?

    func body(content: Content) -> some View {
        content
            .privacySensitive()
            .task(id: said) {
                guard let said else { return }
                try? await Task.sleep(for: .milliseconds(800))
                if !Task.isCancelled { AccessibilityNotification.Announcement(said).post() }
            }
    }
}
