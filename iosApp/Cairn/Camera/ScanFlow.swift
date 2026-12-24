import Shared
import SwiftUI
import UIKit

/*
 * P33.11: the scanner's pages, over the camera: the one-window editor (P33.22), its marks (ScanMarkup.swift), the save,
 * and "saved". `ScanModel` (shared) holds the pages and decides the steps; everything is in memory and wiped by the
 * shared code when the scan, the camera or the vault ends. The editor is always dark, like the camera (CameraHome); the
 * other pages follow the phone's light or dark look.
 */
struct ScanFlow: View {
    let box: CameraBox
    @State private var toast: String?

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        NavigationStack {
            Group {
                switch scan.step {
                case 2: EditorPage(box: box, toast: $toast)
                case 3: MarkupPage(box: box)
                case 4: SavePage(box: box)
                case 5: SealingPage(scan: scan)
                case 6: SavedPage(scan: scan)
                default: Color.clear
                }
            }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if scan.step >= 2 && scan.step <= 4 {
                    ToolbarItem(placement: .topBarLeading) {
                        Button { scan.back() } label: { Label("Back", systemImage: "chevron.backward") }
                            .tint(scan.step == 2 ? Color.white : Palette.ember)
                    }
                }
            }
        }
        .tint(Palette.ember)
        // In the editor the words stand over the page, above the strip and the tools.
        .overlay(alignment: .bottom) { ToastLine(words: $toast).padding(.bottom, scan.step == 2 ? 250 : 150).allowsHitTesting(false) }
        .alert(scan.errorTitle, isPresented: Binding(get: { scan.error != nil }, set: { if !$0 { scan.dismissError() } })) {
            Button(W.OK) { scan.dismissError() }
        } message: {
            Text(scan.error ?? "")
        }
        .alert(scan.largeTitle, isPresented: Binding(get: { scan.largeText != nil }, set: { _ in })) {
            Button("Save Anyway") { scan.confirmLarge() }
            Button("Not Now", role: .cancel) { scan.dismissLarge() }
        } message: {
            Text(scan.largeText ?? "")
        }
    }
}

// MARK: - The one window

/// Every page in one window (P33.22): the open page, what the chosen tool offers, the strip of pages and the six tools.
/// Held sideways, the page stands on the left and the rest beside it.
private struct EditorPage: View {
    let box: CameraBox
    @Binding var toast: String?
    @Environment(\.verticalSizeClass) private var height

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        let wide: Bool = height == .compact
        // One layout or the other, the same views: a turned phone does not make them anew.
        let layout: AnyLayout = wide ? AnyLayout(HStackLayout(spacing: 8)) : AnyLayout(VStackLayout(spacing: 8))
        layout {
            PageArea(box: box)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(Color.white.opacity(0.08), in: .rect(cornerRadius: 16))
                .padding(.horizontal, 12)
            VStack(spacing: 8) {
                EditorLines(box: box).dynamicTypeSize(...DynamicTypeSize.accessibility1)
                EditorOptions(box: box, toast: $toast).dynamicTypeSize(...DynamicTypeSize.xxLarge)
                PageStrip(box: box)
                ToolRow(box: box, toast: $toast).dynamicTypeSize(...DynamicTypeSize.xxLarge)
            }
            .frame(width: wide ? 360 : nil)
        }
        .padding(.bottom, 4)
        .background(Color.black.ignoresSafeArea())
        .navigationTitle(scan.windowTitle)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Watched(box.scanWatch) { undo(scan) }
            }
            ToolbarSpacer(.fixed, placement: .topBarTrailing)
            ToolbarItem(placement: .topBarTrailing) {
                Watched(box.scanWatch) { next(scan) }
            }
        }
        .onAppear {
            scan.requestCovers()
            if scan.onLook { scan.requestResult() }
        }
        .onChange(of: scan.coversState) { _, _ in scan.requestCovers() }
        .onChange(of: scan.onLook) { _, look in if look { scan.requestResult() } }
        .onChange(of: scan.lookState) { _, _ in if scan.onLook { scan.requestResult() } }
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

/// The open page: as it will be saved, or its photo with the corners to drag. Nothing here changes its place when All
/// is left, so a drag that leaves All goes on.
private struct PageArea: View {
    let box: CameraBox

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        Group {
            if scan.pageFailed {
                Text("This photo could not be opened for scanning.").foregroundStyle(Palette.muted)
                    .multilineTextAlignment(.center).padding(20)
            } else if scan.pageId == 0 {
                ProgressView().controlSize(.large)
            } else if scan.onLook {
                LookPicture(
                    picture: scan.result ?? scan.standIn,
                    turns: Int(scan.result != nil ? scan.resultTurns : scan.standInTurns),
                    waits: scan.resultWaits
                )
                .padding(10)
                .contentShape(.rect)
                .gesture(swipe(scan))
            } else {
                GeometryReader { space in
                    Watched(box.scanWatch) {
                        if let shot = scan.shot {
                            EdgesArea(box: box, shot: shot, space: space.size)
                        } else {
                            ProgressView().controlSize(.large).frame(width: space.size.width, height: space.size.height)
                        }
                    }
                }
            }
        }
        .modifier(TurnSpin(page: Int(scan.pageId), turns: Int(scan.turns)))
    }

    /// Left or right on the page as it will be saved goes to the page beside it.
    private func swipe(_ scan: IosScan) -> some Gesture {
        DragGesture(minimumDistance: 30)
            .onEnded { value in
                let across: CGFloat = value.translation.width
                guard abs(across) > 50, abs(across) > abs(value.translation.height) * 1.5 else { return }
                scan.selectNeighbour(by: across < 0 ? 1 : -1)
            }
    }
}

/// A turn of the open page is seen to turn, unless Reduce Motion: it starts a quarter back and comes round.
private struct TurnSpin: ViewModifier {
    let page: Int
    let turns: Int
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var angle: Double = 0

    func body(content: Content) -> some View {
        content
            .rotationEffect(.degrees(angle))
            .onChange(of: [page, turns]) { old, now in
                // Another page is not a turn.
                guard !reduceMotion, old[0] == now[0] else { return }
                let by = (now[1] - old[1] + 4) % 4
                guard by == 1 || by == 3 else { return }
                angle = by == 1 ? -90 : 90
                Task { withAnimation(.snappy(duration: 0.3)) { angle = 0 } }
            }
    }
}

/// A picture turned `turns` quarters clockwise, inside the room it has.
private struct TurnedPicture: View {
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

/// The lines under the page, in a room of one height, so that nothing jumps when a line comes or goes.
private struct EditorLines: View {
    let box: CameraBox
    @ScaledMetric(relativeTo: .footnote) private var room: CGFloat = 38

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        let warnings: [String] = scan.warningLines
        let progress: String? = scan.progressLine
        let done: String? = scan.doneLine
        let hint: String? = scan.hintLine
        let warns: Bool = scan.hintWarns
        ScrollView {
            VStack(spacing: 2) {
                ForEach(warnings, id: \.self) { line($0, Palette.amber) }
                if let progress { line(progress, Color.white.opacity(0.7)) }
                if let done { line(done, Color.white.opacity(0.7)) }
                if let hint { line(hint, warns ? Palette.amber : Color.white.opacity(0.7)) }
            }
            .frame(maxWidth: .infinity, minHeight: room)
            .padding(.horizontal, 16)
        }
        .scrollBounceBehavior(.basedOnSize)
        .frame(height: room)
        .onChange(of: scan.doneNumber) { _, number in
            if number > 0, let words = scan.doneLine { AccessibilityNotification.Announcement(words).post() }
        }
    }

    private func line(_ words: String, _ color: Color) -> some View {
        Text(words).font(.footnote).foregroundStyle(color).multilineTextAlignment(.center)
    }
}

/// What the chosen tool offers: the five looks, or Auto and Whole for the edges.
private struct EditorOptions: View {
    let box: CameraBox
    @Binding var toast: String?
    @ScaledMetric(relativeTo: .caption) private var room: CGFloat = 106

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        Group {
            if scan.pageId == 0 {
                Color.clear
            } else if scan.onLook {
                LookStrip(box: box)
            } else {
                HStack(spacing: 28) {
                    EdgeChoice(name: "Auto", symbol: "wand.and.stars", on: scan.onAuto, dim: !scan.autoFound) {
                        if let words = scan.autoCorners() { toast = words }
                    }
                    EdgeChoice(name: "Whole", symbol: "rectangle.dashed", on: scan.onWhole, dim: false) { scan.wholePhoto() }
                }
            }
        }
        .frame(maxWidth: .infinity)
        .frame(height: room)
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

/// All, every page, and "+". A tap opens a page; a page held and dragged onto another takes its place.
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
                        if scan.allOffered { allTile(scan, on: scan.allChosen, label: scan.allLabel) }
                        ForEach(pages, id: \.id) { page in tile(scan, page) }
                        if scan.canAdd { addTile(scan) }
                    }
                    .padding(.horizontal, 12).padding(.vertical, 3)
                }
                .scrollIndicators(.hidden)
                // The open page is kept in view, after a tap, a swipe or a move.
                .onAppear { reader.scrollTo(open) }
                .onChange(of: [open, place]) { _, _ in withAnimation { reader.scrollTo(open) } }
            }
        }
        .frame(height: 66)
        .dynamicTypeSize(...DynamicTypeSize.large)
    }

    private func allTile(_ scan: IosScan, on: Bool, label: String) -> some View {
        Button { scan.chooseAll() } label: {
            Text("All").font(.subheadline.weight(.semibold)).foregroundStyle(Color.white)
                .frame(width: 52, height: 60)
                .overlay { ring(on) }
                .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
        .accessibilityAddTraits(on ? .isSelected : [])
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

/// The tools under the strip. A grey one is still tapped: it says why it cannot be used.
private struct ToolRow: View {
    let box: CameraBox
    @Binding var toast: String?

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        let tools: [IosScanTool] = scan.tools
        HStack(spacing: 2) {
            ForEach(tools, id: \.kind) { tool in button(scan, tool) }
        }
        .padding(.horizontal, 8)
    }

    private func button(_ scan: IosScan, _ tool: IosScanTool) -> some View {
        let color: Color = !tool.enabled ? Color.white.opacity(0.35) : (tool.chosen ? Palette.emberFill : Color.white)
        let state: String = !tool.enabled ? "Not available" : (tool.marked ? "Has marks" : "")
        return Button {
            if let words = scan.tapTool(kind: tool.kind) { toast = words }
        } label: {
            VStack(spacing: 4) {
                Image(systemName: symbol(Int(tool.kind))).font(.system(size: 20, weight: .medium)).frame(height: 24)
                    .overlay(alignment: .topTrailing) {
                        if tool.marked { Circle().fill(Palette.emberFill).frame(width: 7, height: 7).offset(x: 6, y: -2) }
                    }
                Text(tool.name).font(.caption2.weight(.medium)).lineLimit(1).minimumScaleFactor(0.7)
            }
            .foregroundStyle(color)
            .frame(maxWidth: .infinity, minHeight: 52)
            .background(tool.chosen ? Color.white.opacity(0.16) : Color.clear, in: .rect(cornerRadius: 14))
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(tool.spoken)
        .accessibilityValue(state)
        .accessibilityAddTraits(tool.chosen ? .isSelected : [])
    }

    private func symbol(_ kind: Int) -> String {
        switch kind {
        case 0: return "crop"
        case 1: return "slider.horizontal.3"
        case 2: return "arrow.clockwise"
        case 3: return "pencil.tip"
        case 4: return "camera"
        default: return "trash"
        }
    }
}

/// A tool under Mark Up's page: a symbol with its name below.
struct ScanTool: View {
    let name: String, symbol: String, on: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(spacing: 4) {
                Image(systemName: symbol).font(.body.weight(.medium))
                    .foregroundStyle(on ? Palette.onEmber : Color.primary)
                    .frame(width: 52, height: 34)
                    .background(on ? AnyShapeStyle(Palette.emberFill) : AnyShapeStyle(Color(.secondarySystemFill)), in: .capsule)
                Text(name).font(.caption).foregroundStyle(Color.primary).lineLimit(2).multilineTextAlignment(.center)
            }
            .frame(maxWidth: .infinity, minHeight: 44)
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .accessibilityAddTraits(on ? .isSelected : [])
    }
}

/// The page as it will be saved. It takes plain values: a view that held the scanner itself would not be drawn again.
private struct LookPicture: View {
    let picture: UIImage?
    let turns: Int
    let waits: Bool

    var body: some View {
        ZStack {
            if let picture {
                TurnedPicture(picture: picture, turns: turns)
                    .privacySensitive()
                    .accessibilityElement()
                    .accessibilityLabel("The page as it will be saved")
            }
            if waits { ProgressView().controlSize(.large) }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

/// The five looks as small pictures of this page.
private struct LookStrip: View {
    let box: CameraBox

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
        .fixedSize(horizontal: false, vertical: true)
        .onAppear { scan.requestLooks() }
        .onChange(of: scan.looksState) { _, _ in scan.requestLooks() }
    }

    private func look(_ scan: IosScan, _ i: Int, _ name: String) -> some View {
        let chosen = Int(scan.lookIndex) == i
        let picture = scan.lookPicture(index: Int32(i))
        let turns = Int(scan.lookPictureTurns)
        return Button { scan.chooseLook(index: Int32(i)) } label: {
            VStack(spacing: 4) {
                Color.white.opacity(0.1)
                    .overlay { if let picture { TurnedPicture(picture: picture, turns: turns, fill: true) } }
                    .frame(width: 56, height: 68).clipShape(.rect(cornerRadius: 10))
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

// MARK: - Save

private struct SavePage: View {
    let box: CameraBox
    @State private var name = ""
    @State private var words = ""
    @State private var naming = false
    @State private var folderName = ""
    @State private var folderProblem: String?
    @State private var filled = false

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        Form {
            Section {
                fan(scan).frame(maxWidth: .infinity).listRowBackground(Color.clear)
                if let partial = scan.partialText { Text(partial).font(.footnote).foregroundStyle(Palette.amberText) }
            } footer: {
                Text(scan.saveLine)
            }
            if !scan.forNote {
                Section("Save As") {
                    Picker("Save As", selection: Binding(get: { scan.asPhotos }, set: { scan.chooseFormat(photos: $0) })) {
                        Text("PDF").tag(false)
                        Text("Photos").tag(true)
                    }
                    .pickerStyle(.segmented)
                }
            }
            if !scan.asPhotos && !scan.forNote {
                Section {
                    TextField("Name", text: $name)
                        .autocorrectionDisabled().writingToolsBehavior(.disabled).submitLabel(.done)
                        .onChange(of: name) { _, now in if filled { scan.rename(text: now) } }
                    Picker("Save To", selection: Binding(get: { scan.folderKey }, set: { scan.chooseFolder(key: $0) })) {
                        ForEach(scan.folders, id: \.key) { Text($0.name).tag($0.key) }
                    }
                    Button("New Folder…", systemImage: "folder.badge.plus") {
                        folderName = ""
                        folderProblem = nil
                        naming = true
                    }
                } footer: {
                    if scan.folderFailed { Text("The folder couldn't be made. Try again.").foregroundStyle(Palette.rose) }
                }
            }
            Section {
                Picker("Quality", selection: Binding(get: { Int(scan.qualityIndex) }, set: { scan.chooseQuality(index: Int32($0)) })) {
                    ForEach(Array(scan.qualityNames.enumerated()), id: \.offset) { i, label in Text(label).tag(i) }
                }
                .pickerStyle(.segmented)
            } header: {
                Text("Quality")
            } footer: {
                Text(scan.qualityLine)
            }
            if !scan.asPhotos {
                Section {
                    Toggle(iphoneCase(scan.watermarkTitle), isOn: Binding(get: { scan.watermark != nil }, set: { on in
                        if on, words.isEmpty { words = scan.watermarkDefault }
                        scan.chooseWatermark(words: on ? words : nil)
                    }))
                    .tint(Palette.switchOn)
                    if scan.watermark != nil {
                        TextField("Words", text: $words)
                            .autocorrectionDisabled().writingToolsBehavior(.disabled).submitLabel(.done)
                            .onChange(of: words) { _, now in
                                let most = Int(scan.watermarkMost)
                                if now.count > most { words = String(now.prefix(most)) }
                                // Blank words turn the watermark off in the shared code; the field stays until it is left.
                                if !words.trimmingCharacters(in: .whitespaces).isEmpty { scan.chooseWatermark(words: words) }
                            }
                    }
                } footer: {
                    Text(scan.watermark != nil ? scan.watermarkSavedLine : scan.watermarkDetail)
                }
            }
        }
        .navigationTitle(iphoneCase(scan.saveTitle))
        .scrollDismissesKeyboard(.interactively)
        .safeAreaInset(edge: .bottom) {
            MainButton(title: "Save to Vault") { scan.save() }.padding(.horizontal, 16).padding(.vertical, 8)
        }
        .onAppear {
            name = scan.name
            words = scan.watermark ?? ""
            filled = true
            scan.requestCovers()
        }
        .alert("New Folder", isPresented: $naming) {
            TextField("Folder Name", text: $folderName).autocorrectionDisabled().writingToolsBehavior(.disabled)
            Button(W.CREATE) {
                if let problem = scan.addFolder(name: folderName) {
                    folderProblem = problem
                    // Shown again with the rule, after this alert has gone.
                    Task { naming = true }
                }
            }
            Button(W.CANCEL, role: .cancel) {}
        } message: {
            if let folderProblem { Text(folderProblem) }
        }
    }

    /// The first pages, fanned.
    private func fan(_ scan: IosScan) -> some View {
        let pages = Array(scan.pages.prefix(3))
        return ZStack {
            ForEach(Array(pages.enumerated().reversed()), id: \.element.id) { i, page in
                Color(.secondarySystemFill)
                    .overlay { if let picture = page.picture { TurnedPicture(picture: picture, turns: Int(page.pictureTurns), fill: true) } }
                    .frame(width: 84, height: 112).clipShape(.rect(cornerRadius: 8)).shadow(radius: 3)
                    .rotationEffect(.degrees(Double(i) * 7), anchor: .bottomLeading)
            }
        }
        .frame(height: 136)
        .privacySensitive()
        .accessibilityHidden(true)
    }
}

private struct SealingPage: View {
    let scan: IosScan

    var body: some View {
        VStack(spacing: 18) {
            ProgressView().controlSize(.large)
            Text(iphoneCase(scan.sealingTitle)).font(.title2.weight(.semibold))
            Text(scan.sealingText).font(.body).foregroundStyle(Palette.muted)
        }
        .multilineTextAlignment(.center)
        .padding(32)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .combine)
    }
}

private struct SavedPage: View {
    let scan: IosScan

    var body: some View {
        ScrollView {
            VStack(spacing: 14) {
                Image(systemName: "checkmark.circle.fill").font(.system(size: 64)).foregroundStyle(Palette.green).accessibilityHidden(true)
                Text("Saved").font(.largeTitle.weight(.bold)).accessibilityAddTraits(.isHeader)
                Text(scan.savedPlace).foregroundStyle(Palette.muted)
                VStack(spacing: 4) {
                    Text(scan.savedName).font(.headline).lineLimit(2)
                    Text(scan.savedMeta).font(.subheadline).foregroundStyle(Palette.muted)
                }
                .privacySensitive()
                .padding(16).frame(maxWidth: .infinity)
                .background(Color(.secondarySystemBackground), in: .rect(cornerRadius: 20))
                .padding(.top, 8)
            }
            .multilineTextAlignment(.center)
            .padding(.horizontal, 24).padding(.top, 48)
        }
        .safeAreaInset(edge: .bottom) {
            VStack(spacing: 10) {
                if scan.forNote {
                    MainButton(title: "Back to the Note") { scan.doneSaved() }
                } else {
                    MainButton(title: scan.savedPhotos ? "View in Photos" : "Open") { scan.openSaved() }
                    SecondButton(title: "Scan Another") { scan.scanAnother() }
                    if !scan.savedPhotos { Button("Back to Files") { scan.doneSaved() }.frame(minHeight: 44) }
                }
            }
            .padding(.horizontal, 16).padding(.vertical, 8)
        }
    }
}
