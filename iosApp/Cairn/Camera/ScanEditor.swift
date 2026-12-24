import Shared
import SwiftUI
import UIKit

// MARK: - The one window

/// Every page in one window (P33.22): the open page, and under it the lines, what the chosen tool offers, the switch for
/// all pages, the strip of pages and the tool bar. Mark Up happens here too (P33.24). Held sideways, the page stands on
/// the left and the rest beside it.
struct EditorPage: View {
    let box: CameraBox
    @Binding var toast: String?
    @Environment(\.verticalSizeClass) private var height
    /// The marks' watch, while Mark Up is on.
    @State private var markWatch: KotlinWatch?
    @State private var pad = false
    /// A short screen (iPhone SE): smaller look pictures, so the page keeps its room.
    @State private var short = false

    var body: some View {
        let _ = box.scanWatch.tick
        let _ = markWatch?.tick
        let scan = box.camera.scan
        let marking: Bool = scan.step == 3
        window(scan, marking: marking)
            .toolbar {
                if !marking {
                    ToolbarItem(placement: .topBarTrailing) {
                        Watched(box.scanWatch) { undo(scan) }
                    }
                    ToolbarSpacer(.fixed, placement: .topBarTrailing)
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Watched(box.scanWatch) {
                        if scan.step == 3 {
                            Button(W.DONE) { scan.back() }.fontWeight(.semibold)
                        } else {
                            next(scan)
                        }
                    }
                }
            }
            .onAppear { ask(scan) }
            .onChange(of: scan.step) { _, step in if step == 2 { ask(scan) } }
            .onChange(of: scan.coversState) { _, _ in scan.requestCovers() }
            .onChange(of: scan.onLook) { _, look in if look { scan.requestResult() } }
            // Not in Mark Up: there each mark would draw the same page again.
            .onChange(of: scan.lookState) { _, _ in if scan.onLook && scan.step != 3 { scan.requestResult() } }
            .onChange(of: marking, initial: true) { _, now in
                if now { startMarks(scan) } else { stopMarks(scan) }
            }
            // Also when the window goes, at a lock.
            .onDisappear { stopMarks(scan) }
            .sheet(isPresented: $pad, onDismiss: { scan.clearPad() }) { SignaturePad(scan: scan) }
    }

    /// The page and what stands under it, in the editor's dark look. Apart from [body], so each is small to compile.
    private func window(_ scan: IosScan, marking: Bool) -> some View {
        let wide: Bool = height == .compact
        // One layout or the other, the same views: a turned phone does not make them anew.
        let layout: AnyLayout = wide ? AnyLayout(HStackLayout(spacing: 8)) : AnyLayout(VStackLayout(spacing: 8))
        let title: String = marking ? iphoneCase(scan.markupPageTitle) : scan.windowTitle
        return layout {
            PageArea(box: box, watch: markWatch)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            UnderPage(box: box, toast: $toast, watch: markWatch, pad: $pad, short: short, wide: wide)
                .frame(width: wide ? 360 : nil)
        }
        .padding(.bottom, 4)
        .onGeometryChange(for: Bool.self) { proxy in proxy.size.height < 640 } action: { short = $0 }
        .background(Color.black.ignoresSafeArea())
        // Dark also while the Save page slides over it, in the phone's own look.
        .environment(\.colorScheme, .dark)
        .toolbarColorScheme(.dark, for: .navigationBar)
        .navigationTitle(title)
    }

    private func ask(_ scan: IosScan) {
        scan.requestCovers()
        if scan.onLook { scan.requestResult() }
    }

    /// Once for each visit to Mark Up: the watch says whether one is going on.
    private func startMarks(_ scan: IosScan) {
        guard markWatch == nil else { return }
        scan.beginMarkup()
        markWatch = KotlinWatch { scan.watchedMarks() }
    }

    private func stopMarks(_ scan: IosScan) {
        guard let watch = markWatch else { return }
        watch.close()
        markWatch = nil
        pad = false
        scan.endMarkup()
        if scan.step == 2 { ask(scan) }
    }

    private func undo(_ scan: IosScan) -> some View {
        Button {
            if let words = scan.undoChange() { AccessibilityNotification.Announcement(words).post() }
        } label: {
            Label("Undo", systemImage: "arrow.uturn.backward")
        }
        .tint(.white)
        .disabled(!scan.canUndoChange)
    }

    private func next(_ scan: IosScan) -> some View {
        let on: Bool = scan.canGoOn
        return Button { scan.toSave() } label: {
            Text(scan.windowNext).font(.headline).foregroundStyle(on ? Palette.onEmber : Color.secondary)
        }
        .buttonStyle(.glassProminent)
        .tint(Palette.emberFill)
        .disabled(!on)
    }
}

/// What stands under the page, always the same height for one text size and page count, Mark Up included.
private struct UnderPage: View {
    let box: CameraBox
    @Binding var toast: String?
    let watch: KotlinWatch?
    @Binding var pad: Bool
    let short: Bool
    let wide: Bool

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        let marking: Bool = scan.step == 3
        ScrollView {
            VStack(spacing: short ? 4 : 8) {
                EditorLines(box: box, watch: watch, short: short).dynamicTypeSize(...DynamicTypeSize.accessibility1)
                PageStrip(box: box).modifier(OutOfUse(hidden: marking))
                EditorOptions(box: box, toast: $toast, short: short).dynamicTypeSize(...DynamicTypeSize.xxLarge)
                if scan.allOffered {
                    AllSwitch(box: box)
                        .dynamicTypeSize(...DynamicTypeSize.xxLarge)
                        .modifier(OutOfUse(hidden: marking))
                }
                EditorBar(box: box, toast: $toast, watch: watch, pad: $pad)
            }
        }
        .scrollBounceBehavior(.basedOnSize)
        .scrollIndicators(.hidden)
        .scrollClipDisabled(!wide)
        // Upright it takes its own height; sideways it has the screen's, and scrolls.
        .fixedSize(horizontal: false, vertical: !wide)
    }
}

/// Keeps a part's room while it is not there to be used.
private struct OutOfUse: ViewModifier {
    let hidden: Bool

    func body(content: Content) -> some View {
        content
            .opacity(hidden ? 0 : 1)
            .allowsHitTesting(!hidden)
            .accessibilityHidden(hidden)
            .animation(.easeInOut(duration: 0.2), value: hidden)
    }
}

// MARK: - The page

/// The open page: as it will be saved, or its photo with the corners to drag. A new page is a new view, so no picture
/// stays behind; nothing here changes its place when All is left, so a drag that leaves All goes on.
private struct PageArea: View {
    let box: CameraBox
    let watch: KotlinWatch?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        let look: Bool = scan.onLook || scan.step == 3
        ZStack {
            if scan.pageFailed {
                Text("This photo could not be opened for scanning.").foregroundStyle(Palette.muted)
                    .multilineTextAlignment(.center).padding(20)
            } else if scan.pageId == 0 {
                LateSpinner(waits: true)
            } else if look {
                LookPager(box: box, watch: watch).transition(lookChange)
            } else {
                EdgesSpace(box: box)
                    .modifier(TurnSpin(page: Int(scan.pageId), turns: Int(scan.turns)))
                    .transition(.opacity)
            }
        }
        .animation(.easeInOut(duration: 0.25), value: look)
        .id(scan.pageId)
    }

    /// From the edges, the page comes a little smaller and straightens out.
    private var lookChange: AnyTransition {
        reduceMotion ? AnyTransition.opacity : AnyTransition.scale(scale: 0.94).combined(with: .opacity)
    }
}

private struct EdgesSpace: View {
    let box: CameraBox

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        GeometryReader { space in
            Watched(box.scanWatch) {
                if let shot = scan.shot {
                    EdgesArea(box: box, shot: shot, space: space.size)
                } else {
                    LateSpinner(waits: true)
                }
            }
        }
    }
}

/// The page as it will be saved, with the pages beside it one width away: they follow the finger. In Mark Up the page
/// stays where it is and the marks lie over it.
private struct LookPager: View {
    let box: CameraBox
    let watch: KotlinWatch?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var shift: CGFloat = 0
    @State private var width: CGFloat = 0
    /// Whether the drag going on is across; nil with none. One up or down is left alone.
    @State private var across: Bool?
    @State private var going = false
    @State private var seen = false
    @GestureState private var touching = false

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        let marking: Bool = scan.step == 3
        let pages: [IosScanPage] = scan.pages
        let open: Int32 = scan.pageId
        let at: Int = pages.firstIndex(where: { $0.id == open }) ?? -1
        let before: IosScanPage? = at > 0 ? pages[at - 1] : nil
        let after: IosScanPage? = at >= 0 && at + 1 < pages.count ? pages[at + 1] : nil
        ZStack {
            if !marking && !reduceMotion && width > 0 {
                if let before { NeighbourPage(page: before).offset(x: -width) }
                if let after { NeighbourPage(page: after).offset(x: width) }
            }
            middle(scan, at >= 0 ? pages[at] : nil, previous: before != nil, next: after != nil)
                .modifier(TurnSpin(page: Int(open), turns: Int(scan.turns)))
        }
        .offset(x: shift)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .contentShape(.rect)
        .clipped()
        .onGeometryChange(for: CGFloat.self) { proxy in proxy.size.width } action: { width = $0 }
        .gesture(swipe(scan, open: open, previous: before != nil, next: after != nil), including: marking ? .subviews : .all)
        // The system took the touch away.
        .onChange(of: touching) { _, now in
            if !now && !going && across != nil {
                across = nil
                withAnimation(.easeOut(duration: 0.25)) { shift = 0 }
            }
        }
        // With Reduce Motion nothing slides: the new page fades in.
        .opacity(reduceMotion && !seen ? 0 : 1)
        .onAppear { withAnimation(.easeIn(duration: 0.2)) { seen = true } }
    }

    private func middle(_ scan: IosScan, _ page: IosScanPage?, previous: Bool, next: Bool) -> some View {
        let marking: Bool = scan.step == 3
        var picture: UIImage? = scan.result
        var turns: Int = Int(scan.resultTurns)
        if picture == nil {
            picture = scan.standIn
            turns = Int(scan.standInTurns)
        }
        // A marked page's older picture could show what a box now covers.
        if picture == nil, let page, !page.marked {
            picture = page.picture
            turns = Int(page.pictureTurns)
        }
        return ZStack {
            LookLayers(
                picture: picture, turns: turns, waits: scan.resultWaits,
                label: marking ? "The page" : "The page as it will be saved",
                previous: previous && !marking ? scan.previousPageLabel : nil,
                next: next && !marking ? scan.nextPageLabel : nil,
                turnPage: { by in scan.selectNeighbour(by: by) }
            )
            if marking { MarkLayer(box: box, watch: watch) }
        }
        .padding(10)
    }

    private func swipe(_ scan: IosScan, open: Int32, previous: Bool, next: Bool) -> some Gesture {
        DragGesture(minimumDistance: 20)
            .updating($touching) { _, state, _ in state = true }
            .onChanged { value in
                guard !going else { return }
                let moved: CGSize = value.translation
                if across == nil { across = abs(moved.width) > abs(moved.height) * 1.5 }
                guard across == true, !reduceMotion else { return }
                // Past the first or last page it gives a third.
                let past: Bool = (moved.width > 0 && !previous) || (moved.width < 0 && !next)
                shift = past ? moved.width / 3 : moved.width
            }
            .onEnded { value in
                let sideways: Bool = across == true
                across = nil
                guard !going, sideways else { return }
                let third: CGFloat = width / 3
                let moved: CGFloat = value.translation.width
                let ahead: CGFloat = value.predictedEndTranslation.width
                var by: Int32 = 0
                if next && (moved < -third || ahead < -third) {
                    by = 1
                } else if previous && (moved > third || ahead > third) {
                    by = -1
                }
                settle(scan, by: by, open: open)
            }
    }

    /// Runs on to the neighbour, then the shared model is told: the new page's view starts where this one ends.
    private func settle(_ scan: IosScan, by: Int32, open: Int32) {
        if by == 0 {
            withAnimation(.easeOut(duration: 0.25)) { shift = 0 }
        } else if reduceMotion {
            scan.selectNeighbour(by: by)
        } else {
            going = true
            withAnimation(.easeOut(duration: 0.25), completionCriteria: .logicallyComplete) {
                shift = -CGFloat(by) * width
            } completion: {
                // Another page was tapped, or this one deleted, meanwhile.
                guard scan.pageId == open else { return }
                scan.selectNeighbour(by: by)
                if scan.pageId == open {
                    shift = 0
                    going = false
                }
            }
        }
    }
}

/// The page beside the open one, as the strip has it.
private struct NeighbourPage: View {
    let page: IosScanPage

    var body: some View {
        ZStack {
            if let picture = page.picture {
                TurnedPicture(picture: picture, turns: Int(page.pictureTurns)).privacySensitive()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .padding(10)
        .accessibilityHidden(true)
    }
}

/// The page's picture. A new one fades in over the old. It takes plain values: a view that held the scanner itself would
/// not be drawn again.
private struct LookLayers: View {
    let picture: UIImage?
    let turns: Int
    let waits: Bool
    let label: String
    let previous: String?
    let next: String?
    let turnPage: (Int32) -> Void

    var body: some View {
        let shown: ObjectIdentifier? = picture.map { ObjectIdentifier($0) }
        let keep: AnyTransition = AnyTransition.opacity.animation(Animation.linear(duration: 0.01).delay(0.2))
        ZStack {
            if let picture {
                TurnedPicture(picture: picture, turns: turns)
                    .privacySensitive()
                    .accessibilityElement()
                    .accessibilityLabel(label)
                    .accessibilityActions {
                        if let previous { Button(previous) { turnPage(-1) } }
                        if let next { Button(next) { turnPage(1) } }
                    }
                    .id(ObjectIdentifier(picture))
                    // The old one stays, whole, until the new one is.
                    .transition(AnyTransition.asymmetric(insertion: AnyTransition.opacity, removal: keep))
            }
            LateSpinner(waits: waits)
        }
        .animation(.easeIn(duration: 0.2), value: shown)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

/// A spinner that shows only after 0.4 s of waiting, and goes at once.
private struct LateSpinner: View {
    let waits: Bool
    @State private var long = false

    var body: some View {
        Color.clear
            .overlay { if waits && long { ProgressView().controlSize(.large) } }
            .allowsHitTesting(false)
            .task(id: waits) {
                long = false
                guard waits else { return }
                try? await Task.sleep(for: .milliseconds(400))
                if !Task.isCancelled { long = true }
            }
    }
}

/// A turn of the open page is seen to turn, unless Reduce Motion. The picture is already turned: it is held back a
/// quarter and comes round, from where it is if it was still moving.
private struct TurnSpin: ViewModifier {
    let page: Int
    let turns: Int
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var spun: Double = 0

    func body(content: Content) -> some View {
        content
            .rotationEffect(.degrees(spun))
            .animation(.snappy(duration: 0.3), value: spun)
            // This one is not animated, so together they start a quarter back.
            .rotationEffect(.degrees(-spun))
            .onChange(of: [page, turns]) { old, now in
                // Another page is not a turn.
                guard !reduceMotion, old[0] == now[0] else { return }
                let by: Int = (now[1] - old[1] + 4) % 4
                guard by == 1 || by == 3 else { return }
                spun += by == 1 ? 90 : -90
            }
    }
}

/// A picture turned `turns` quarters clockwise, inside the room it has.
struct TurnedPicture: View {
    let picture: UIImage
    let turns: Int
    var fill = false

    var body: some View {
        GeometryReader { space in
            let sideways: Bool = turns % 2 != 0
            let wide: CGFloat = sideways ? space.size.height : space.size.width
            let high: CGFloat = sideways ? space.size.width : space.size.height
            Image(uiImage: picture).resizable()
                .aspectRatio(contentMode: fill ? .fill : .fit)
                .frame(width: wide, height: high)
                .rotationEffect(.degrees(Double(turns) * 90))
                .frame(width: space.size.width, height: space.size.height)
        }
    }
}

/// The lines under the page, in a room of one height, so that nothing jumps when a line comes or goes. In Mark Up, its
/// hint.
private struct EditorLines: View {
    let box: CameraBox
    let watch: KotlinWatch?
    let short: Bool
    @ScaledMetric(relativeTo: .footnote) private var room: CGFloat = 38

    var body: some View {
        let _ = box.scanWatch.tick
        let _ = watch?.tick
        let scan = box.camera.scan
        let marking: Bool = scan.step == 3
        let warnings: [String] = marking ? [] : scan.warningLines
        let progress: String? = marking ? nil : scan.progressLine
        let done: String? = marking ? nil : scan.doneLine
        let hint: String? = marking ? scan.markHint : scan.hintLine
        let warns: Bool = !marking && scan.hintWarns
        let tall: CGFloat = short ? room - 6 : room
        ScrollView {
            VStack(spacing: 2) {
                ForEach(warnings, id: \.self) { line($0, Palette.amber) }
                if let progress { line(progress, Color.white.opacity(0.7)) }
                if let done { line(done, Color.white.opacity(0.7)) }
                if let hint { line(hint, warns ? Palette.amber : Color.white.opacity(0.7)) }
            }
            .frame(maxWidth: .infinity, minHeight: tall)
            .padding(.horizontal, 16)
            .animation(.easeInOut(duration: 0.2), value: marking)
        }
        .scrollBounceBehavior(.basedOnSize)
        .frame(height: tall)
        .onChange(of: scan.doneNumber) { _, number in
            if number > 0, let words = scan.doneLine { AccessibilityNotification.Announcement(words).post() }
        }
    }

    private func line(_ words: String, _ color: Color) -> some View {
        Text(words).font(.footnote).foregroundStyle(color).multilineTextAlignment(.center)
    }
}

/// What the chosen tool offers: the five looks, or Auto and Whole for the edges. Empty in Mark Up, at the same height.
private struct EditorOptions: View {
    let box: CameraBox
    @Binding var toast: String?
    let short: Bool
    /// The words under the pictures.
    @ScaledMetric(relativeTo: .caption) private var words: CGFloat = 38

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        let room: CGFloat = (short ? 52 : 68) + words
        ZStack {
            if scan.pageId == 0 || scan.step == 3 {
                Color.clear
            } else if scan.onLook {
                LookStrip(box: box, short: short).transition(.opacity)
            } else {
                HStack(spacing: 28) {
                    EdgeChoice(name: "Auto", symbol: "wand.and.stars", on: scan.onAuto, dim: !scan.autoFound) {
                        if let words = scan.autoCorners() { toast = words }
                    }
                    EdgeChoice(name: "Whole", symbol: "rectangle.dashed", on: scan.onWhole, dim: false) { scan.wholePhoto() }
                }
                .transition(.opacity)
            }
        }
        .animation(.easeInOut(duration: 0.25), value: scan.onLook)
        .frame(maxWidth: .infinity)
        .frame(height: room)
    }
}

/// Every page at once, for Look, Turn and Edges. Only with more than one page.
private struct AllSwitch: View {
    let box: CameraBox

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        let all = Binding<Bool>(get: { scan.allChosen }, set: { on in if on != scan.allChosen { scan.chooseAll() } })
        Toggle(scan.applyAllLabel, isOn: all)
            .font(.subheadline)
            .foregroundStyle(Color.white)
            .tint(Palette.switchOn)
            .padding(.horizontal, 16)
    }
}

/// A round button with its name under it.
private struct EdgeChoice: View {
    let name: String
    let symbol: String
    let on: Bool
    let dim: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(spacing: 6) {
                Image(systemName: symbol).font(.body.weight(.medium))
                    .foregroundStyle(on ? Palette.onEmber : Color.white)
                    .frame(width: 48, height: 48)
                    .background(on ? Palette.emberFill : Color.white.opacity(0.16), in: .circle)
                Text(name).font(.caption).foregroundStyle(Color.white).lineLimit(1)
            }
            .frame(minWidth: 56)
            .opacity(dim ? 0.5 : 1)
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(on ? .isSelected : [])
    }
}

// MARK: - The strip of pages

/// Every page, and "+". A tap opens a page; a page held and dragged onto another takes its place.
private struct PageStrip: View {
    let box: CameraBox

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        ScrollViewReader { reader in
            Watched(box.scanWatch) {
                let pages: [IosScanPage] = scan.pages
                let open: Int32 = scan.pageId
                let place: Int32 = scan.numberOf(id: open)
                ScrollView(.horizontal) {
                    HStack(spacing: 6) {
                        ForEach(pages, id: \.id) { page in tile(scan, page) }
                        if scan.canAdd { addTile(scan) }
                    }
                    .padding(.horizontal, 12).padding(.vertical, 3)
                }
                .scrollIndicators(.hidden)
                .defaultScrollAnchor(.center, for: .alignment)
                // The open page is kept in view, after a tap, a swipe or a move.
                .onAppear { reader.scrollTo(open) }
                .onChange(of: [open, place]) { _, _ in withAnimation { reader.scrollTo(open) } }
            }
        }
        .frame(height: 66)
        .dynamicTypeSize(...DynamicTypeSize.large)
    }

    private func addTile(_ scan: IosScan) -> some View {
        Button { scan.addPage() } label: {
            Image(systemName: "plus").font(.title3.weight(.medium)).foregroundStyle(Color.white)
                .frame(width: 52, height: 60)
                .overlay { ring(false) }
                .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Add Page")
    }

    private func ring(_ on: Bool) -> some View {
        RoundedRectangle(cornerRadius: 10).strokeBorder(on ? Palette.emberFill : Color.white.opacity(0.2), lineWidth: on ? 2.5 : 1)
    }

    private func tile(_ scan: IosScan, _ page: IosScanPage) -> some View {
        let id: Int32 = page.id
        let earlier: Bool = page.canMoveEarlier
        let later: Bool = page.canMoveLater
        return Button { scan.choosePage(id: id) } label: {
            Color.white.opacity(0.1)
                .overlay { if let picture = page.picture { TurnedPicture(picture: picture, turns: Int(page.pictureTurns), fill: true) } }
                .frame(width: 52, height: 60)
                .clipShape(.rect(cornerRadius: 10))
                .overlay { ring(page.chosen) }
                .overlay(alignment: .bottomLeading) {
                    Text("\(page.number)").font(.caption2.weight(.bold).monospacedDigit()).foregroundStyle(.white)
                        .frame(minWidth: 18, minHeight: 18).background(.black.opacity(0.75), in: .capsule).padding(3)
                }
                .overlay(alignment: .bottomTrailing) {
                    if page.marked {
                        Image(systemName: "pencil.tip").font(.system(size: 10, weight: .bold)).foregroundStyle(.white)
                            .frame(width: 18, height: 18).background(.black.opacity(0.75), in: .circle).padding(3)
                    }
                }
                .overlay(alignment: .topTrailing) {
                    if page.noEdges {
                        Image(systemName: "exclamationmark").font(.system(size: 10, weight: .heavy)).foregroundStyle(.black)
                            .frame(width: 18, height: 18).background(Palette.amber, in: .circle).padding(2)
                    }
                }
                .contentShape(.rect(cornerRadius: 10))
                .privacySensitive()
        }
        .buttonStyle(.plain)
        .accessibilityLabel(page.label)
        .accessibilityAddTraits(page.chosen ? .isSelected : [])
        .accessibilityActions {
            if earlier { Button(scan.moveEarlierLabel) { scan.moveEarlier(id: id) } }
            if later { Button(scan.moveLaterLabel) { scan.moveLater(id: id) } }
        }
        // Only the page's id travels, and the places are read when it is dropped: one move, one Undo.
        .draggable("page-\(id)")
        .dropDestination(for: String.self) { dropped, _ in
            guard let first = dropped.first, first.hasPrefix("page-"), let moved = Int32(first.dropFirst(5)) else { return false }
            let from: Int32 = scan.numberOf(id: moved)
            let to: Int32 = scan.numberOf(id: id)
            guard from > 0, to > 0 else { return false }
            scan.move(from: from - 1, to: to - 1)
            return true
        }
    }
}

// MARK: - The tools

/// The floating glass bar: the five tools, or Mark Up's four.
private struct EditorBar: View {
    let box: CameraBox
    @Binding var toast: String?
    let watch: KotlinWatch?
    @Binding var pad: Bool

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        let marking: Bool = scan.step == 3
        ZStack {
            if marking {
                MarkBar(box: box, watch: watch, pad: $pad).transition(.opacity)
            } else {
                ToolRow(box: box, toast: $toast).transition(.opacity)
            }
        }
        .animation(.easeInOut(duration: 0.2), value: marking)
        .modifier(GlassBar())
        .padding(.horizontal, 12)
        .dynamicTypeSize(...DynamicTypeSize.xxLarge)
    }
}

/// A capsule, or a rounded box when the words are large.
struct GlassBar: ViewModifier {
    @Environment(\.dynamicTypeSize) private var size

    func body(content: Content) -> some View {
        let shape: AnyShape = size >= .xxLarge ? AnyShape(RoundedRectangle(cornerRadius: 24)) : AnyShape(Capsule())
        content.padding(5).glassEffect(.regular, in: shape)
    }
}

/// A tool in the bar: a symbol with its name below.
struct BarLabel: View {
    let name: String
    let symbol: String
    let color: Color
    var marked = false

    var body: some View {
        VStack(spacing: 4) {
            Image(systemName: symbol).font(.system(size: 20, weight: .medium)).frame(height: 24)
                .overlay(alignment: .topTrailing) {
                    if marked { Circle().fill(Palette.emberFill).frame(width: 7, height: 7).offset(x: 6, y: -2) }
                }
            Text(name).font(.caption2.weight(.medium)).lineLimit(1).minimumScaleFactor(0.7)
        }
        .foregroundStyle(color)
        .frame(maxWidth: .infinity, minHeight: 48)
        .contentShape(.rect)
    }
}

private func scanSymbol(_ kind: Int) -> String {
    switch kind {
    case 0: return "crop"
    case 1: return "slider.horizontal.3"
    case 2: return "arrow.clockwise"
    case 3: return "pencil.tip"
    case 4: return "camera"
    default: return "trash"
    }
}

/// Edges, Look, Turn, Mark Up and More. A grey one is still tapped: it says why it cannot be used.
private struct ToolRow: View {
    let box: CameraBox
    @Binding var toast: String?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Namespace private var space

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        let tools: [IosScanTool] = scan.tools
        let bar: [IosScanTool] = tools.filter { $0.kind < 4 }
        let more: [IosScanTool] = tools.filter { $0.kind >= 4 }
        let canAdd: Bool = scan.canAdd
        let chosen: Int32 = bar.first(where: { $0.chosen })?.kind ?? -1
        HStack(spacing: 2) {
            ForEach(bar, id: \.kind) { tool in button(scan, tool) }
            if canAdd || !more.isEmpty {
                MoreMenu(scan: scan, canAdd: canAdd, tools: more) { kind in
                    if let words = scan.tapTool(kind: kind) { toast = words }
                }
            }
        }
        .animation(reduceMotion ? nil : .snappy, value: chosen)
    }

    private func button(_ scan: IosScan, _ tool: IosScanTool) -> some View {
        let color: Color = !tool.enabled ? Color.white.opacity(0.35) : (tool.chosen ? Palette.emberFill : Color.white)
        let state: String = !tool.enabled ? "Not available" : (tool.marked ? "Has marks" : "")
        return Button {
            if let words = scan.tapTool(kind: tool.kind) { toast = words }
        } label: {
            BarLabel(name: tool.name, symbol: scanSymbol(Int(tool.kind)), color: color, marked: tool.marked)
                .background {
                    if tool.chosen { Capsule().fill(Color.white.opacity(0.16)).matchedGeometryEffect(id: "chosen", in: space) }
                }
        }
        .buttonStyle(.plain)
        .accessibilityLabel(tool.spoken)
        .accessibilityValue(state)
        .accessibilityAddTraits(tool.chosen ? .isSelected : [])
    }
}

/// Add Pages, Retake Page and Delete Page. One that cannot be used says why under its name.
private struct MoreMenu: View {
    let scan: IosScan
    let canAdd: Bool
    let tools: [IosScanTool]
    let tap: (Int32) -> Void

    var body: some View {
        Menu {
            if canAdd { Button(scan.addPagesName, systemImage: "plus") { scan.addPage() } }
            ForEach(tools, id: \.kind) { tool in item(tool) }
        } label: {
            BarLabel(name: scan.moreName, symbol: "ellipsis", color: Color.white)
        }
        .tint(.white)
    }

    private func item(_ tool: IosScanTool) -> some View {
        let kind: Int32 = tool.kind
        let name: String = kind == 4 ? scan.retakeName : scan.deleteName
        let why: String? = tool.enabled ? nil : tool.refusal
        let role: ButtonRole? = kind == 4 ? nil : .destructive
        return Button(role: role) { tap(kind) } label: {
            Text(name)
            if let why { Text(why) }
            Image(systemName: scanSymbol(Int(kind)))
        }
        .disabled(!tool.enabled)
    }
}

/// The five looks as small pictures of this page.
private struct LookStrip: View {
    let box: CameraBox
    let short: Bool

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        ScrollView(.horizontal) {
            HStack(alignment: .top, spacing: 6) {
                ForEach(Array(scan.lookNames.enumerated()), id: \.offset) { i, name in
                    Watched(box.scanWatch) { look(scan, i, name) }
                }
            }
            .padding(.horizontal, 12)
        }
        .scrollIndicators(.hidden)
        .defaultScrollAnchor(.center, for: .alignment)
        .fixedSize(horizontal: false, vertical: true)
        .onAppear { scan.requestLooks() }
        .onChange(of: scan.looksState) { _, _ in scan.requestLooks() }
    }

    private func look(_ scan: IosScan, _ i: Int, _ name: String) -> some View {
        let chosen = Int(scan.lookIndex) == i
        let picture = scan.lookPicture(index: Int32(i))
        let turns = Int(scan.lookPictureTurns)
        let wide: CGFloat = short ? 44 : 56
        let high: CGFloat = short ? 52 : 68
        return Button { scan.chooseLook(index: Int32(i)) } label: {
            VStack(spacing: 4) {
                Color.white.opacity(0.1)
                    .overlay { if let picture { TurnedPicture(picture: picture, turns: turns, fill: true) } }
                    .frame(width: wide, height: high).clipShape(.rect(cornerRadius: 10))
                    .overlay { RoundedRectangle(cornerRadius: 10).strokeBorder(chosen ? Palette.ember : .clear, lineWidth: 3) }
                    .privacySensitive()
                Text(name).font(.caption.weight(chosen ? .semibold : .regular)).foregroundStyle(chosen ? Color.white : Color.white.opacity(0.7)).fixedSize()
                // Its room is kept, so the looks do not move when "Picked" comes or goes.
                Text(chosen && scan.lookPicked ? scan.pickedLabel : " ").font(.caption2).foregroundStyle(Palette.muted)
            }
            .frame(minWidth: 64)
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(chosen ? .isSelected : [])
    }
}

/// The shot with the page's four corners and edges to drag, and a loupe over the corner being held.
private struct EdgesArea: View {
    let box: CameraBox
    let shot: UIImage
    let space: CGSize

    /// 0 to 3 a corner, 4 to 7 the edge from corner (n - 4) to the next, -1 none within reach.
    @State private var held: Int?
    @GestureState private var touching = false

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        let size = fitted(scan.shownAspect)
        let points = scan.corners.map { CGPoint(x: CGFloat($0.x) * size.width, y: CGFloat($0.y) * size.height) }
        ZStack(alignment: .topLeading) {
            turned(scan, size)
            if points.count == 4 {
                Canvas { context, area in
                    var page = Path()
                    page.addLines(points)
                    page.closeSubpath()
                    var outside = Path(CGRect(origin: .zero, size: area))
                    outside.addPath(page)
                    context.fill(outside, with: .color(.black.opacity(0.45)), style: FillStyle(eoFill: true))
                    context.stroke(page, with: .color(Palette.emberFill), style: StrokeStyle(lineWidth: 2.5, lineJoin: .round))
                }
                .allowsHitTesting(false).accessibilityHidden(true)
                ForEach(0..<4, id: \.self) { edge in
                    let a: CGPoint = points[edge], b: CGPoint = points[(edge + 1) % 4]
                    let middle = CGPoint(x: (a.x + b.x) / 2, y: (a.y + b.y) / 2)
                    let slope: CGFloat = atan2(b.y - a.y, b.x - a.x)
                    Capsule().fill(.white).overlay { Capsule().strokeBorder(Palette.emberFill, lineWidth: 2) }
                        .frame(width: 26, height: 10)
                        .rotationEffect(.radians(Double(slope)))
                        .position(middle)
                        .modifier(NudgeActions(name: scan.edgeLabel(index: Int32(edge))) { dx, dy in
                            scan.beginDrag()
                            scan.dragEdge(edge: Int32(edge), dx: dx, dy: dy)
                            scan.endDrag()
                        })
                }
                ForEach(0..<4, id: \.self) { corner in
                    Circle().fill(.white).overlay { Circle().strokeBorder(Palette.emberFill, lineWidth: 3) }
                        .frame(width: 20, height: 20)
                        .scaleEffect(held == corner ? 1.25 : 1)
                        .position(points[corner])
                        .modifier(NudgeActions(name: scan.cornerLabel(index: Int32(corner))) { dx, dy in
                            scan.beginDrag()
                            scan.dragCorner(corner: Int32(corner), dx: dx, dy: dy)
                            scan.endDrag()
                        })
                }
                if let held, held >= 0, held < 4 { loupe(scan, size, points[held]) }
            }
        }
        .frame(width: size.width, height: size.height)
        .contentShape(Rectangle().inset(by: -28))
        .gesture(
            DragGesture(minimumDistance: 0)
                .updating($touching) { _, state, _ in state = true }
                .onChanged { value in
                    if held == nil {
                        held = handle(at: value.startLocation, points)
                        if held != -1 {
                            scan.beginDrag()
                            UISelectionFeedbackGenerator().selectionChanged()
                        }
                    }
                    guard let held, held >= 0, size.width > 0, size.height > 0 else { return }
                    let dx = Double(value.translation.width / size.width), dy = Double(value.translation.height / size.height)
                    if held < 4 {
                        scan.dragCorner(corner: Int32(held), dx: dx, dy: dy)
                    } else {
                        scan.dragEdge(edge: Int32(held - 4), dx: dx, dy: dy)
                    }
                }
        )
        // Also when the system takes the touch away.
        .onChange(of: touching) { _, now in
            if !now {
                held = nil
                scan.endDrag()
            }
        }
        .frame(width: space.width, height: space.height)
    }

    private func turned(_ scan: IosScan, _ size: CGSize) -> some View {
        let sideways = scan.turns % 2 != 0
        return Image(uiImage: shot).resizable()
            .frame(width: sideways ? size.height : size.width, height: sideways ? size.width : size.height)
            .rotationEffect(.degrees(Double(scan.turns) * 90))
            .frame(width: size.width, height: size.height)
            .privacySensitive()
            .accessibilityLabel("The photo of the page")
    }

    /// The photo's shape inside the space, with room for the handles at its rim.
    private func fitted(_ aspect: Double) -> CGSize {
        let room = CGSize(width: max(space.width - 28, 1), height: max(space.height - 28, 1))
        let wide = CGFloat(max(aspect, 0.05))
        return room.width / room.height > wide
            ? CGSize(width: room.height * wide, height: room.height)
            : CGSize(width: room.width, height: room.width / wide)
    }

    /// The nearest corner within reach; else the nearest edge's handle; else -1.
    private func handle(at point: CGPoint, _ points: [CGPoint]) -> Int {
        guard points.count == 4 else { return -1 }
        func nearest(_ places: [CGPoint]) -> Int? {
            let distances = places.map { hypot($0.x - point.x, $0.y - point.y) }
            guard let least = distances.min(), least <= 28 else { return nil }
            return distances.firstIndex(of: least)
        }
        if let corner = nearest(points) { return corner }
        let middles = (0..<4).map { i in
            let a = points[i], b = points[(i + 1) % 4]
            return CGPoint(x: (a.x + b.x) / 2, y: (a.y + b.y) / 2)
        }
        if let edge = nearest(middles) { return edge + 4 }
        return -1
    }

    /// Three times the size, in the top corner away from the finger.
    private func loupe(_ scan: IosScan, _ size: CGSize, _ at: CGPoint) -> some View {
        let wide: CGFloat = 120, margin: CGFloat = 8, clear: CGFloat = 12, zoom: CGFloat = 3
        func left(_ right: Bool) -> CGFloat { right ? max(0, size.width - wide - margin) : margin }
        func covers(_ x: CGFloat) -> Bool {
            let near = CGRect(x: x, y: margin, width: wide, height: wide).insetBy(dx: -clear, dy: -clear)
            let across: Bool = near.minX <= at.x && at.x <= near.maxX
            let down: Bool = near.minY <= at.y && at.y <= near.maxY
            return across && down
        }
        let right = at.x < size.width / 2
        let x = covers(left(right)) ? left(!right) : left(right)
        let shiftX: CGFloat = (size.width / 2 - at.x) * zoom
        let shiftY: CGFloat = (size.height / 2 - at.y) * zoom
        return Color.black
            .overlay {
                turned(scan, size)
                    .scaleEffect(zoom)
                    .offset(x: shiftX, y: shiftY)
            }
            .overlay {
                ZStack {
                    Rectangle().fill(Palette.emberFill).frame(width: 1.5, height: 26)
                    Rectangle().fill(Palette.emberFill).frame(width: 26, height: 1.5)
                }
            }
            .frame(width: wide, height: wide)
            .clipShape(.circle)
            .overlay { Circle().strokeBorder(.white, lineWidth: 3) }
            .offset(x: x, y: margin)
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }
}

/// VoiceOver moves a handle a hundredth of the picture at a time.
private struct NudgeActions: ViewModifier {
    let name: String
    let move: (Double, Double) -> Void

    func body(content: Content) -> some View {
        content
            .accessibilityElement()
            .accessibilityLabel(name)
            .accessibilityAction(named: "Move Up") { move(0, -0.01) }
            .accessibilityAction(named: "Move Down") { move(0, 0.01) }
            .accessibilityAction(named: "Move Left") { move(-0.01, 0) }
            .accessibilityAction(named: "Move Right") { move(0.01, 0) }
    }
}

