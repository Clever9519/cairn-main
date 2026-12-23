import Shared
import SwiftUI
import UIKit

/*
 * P33.11: the scanner's pages, over the camera: the pages taken, one page's edges and look, its marks (ScanMarkup.swift),
 * the save, and "saved". `ScanModel` (shared) holds the pages and decides the steps; everything is in memory and wiped
 * by the shared code when the scan, the camera or the vault ends. Follows the phone's light or dark look.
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
                case 1: PagesPage(box: box)
                case 2: EditPage(box: box, toast: $toast)
                case 3: MarkupPage(box: box)
                case 4: SavePage(box: box)
                case 5: SealingPage(scan: scan)
                case 6: SavedPage(scan: scan)
                default: Color.clear
                }
            }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if scan.step >= 1 && scan.step <= 4 {
                    ToolbarItem(placement: .topBarLeading) {
                        Button { scan.back() } label: { Label("Back", systemImage: "chevron.backward") }
                    }
                }
            }
        }
        .tint(Palette.ember)
        .overlay(alignment: .bottom) { ToastLine(words: $toast).padding(.bottom, 150).allowsHitTesting(false) }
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

// MARK: - The pages

private struct PagesPage: View {
    let box: CameraBox

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        let pages = scan.pages
        ScrollView {
            VStack(spacing: 16) {
                Text(scan.pagesLine).font(.subheadline).foregroundStyle(Palette.muted).multilineTextAlignment(.center)
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 140), spacing: 14)], spacing: 14) {
                    ForEach(pages, id: \.id) { page in card(scan, page, pages.count) }
                    if scan.canAdd {
                        Button { scan.addPage() } label: {
                            VStack(spacing: 8) {
                                Image(systemName: "plus").font(.title2.weight(.medium))
                                Text("Add Page").font(.subheadline.weight(.semibold))
                            }
                            .frame(maxWidth: .infinity).aspectRatio(0.72, contentMode: .fit)
                            .overlay { RoundedRectangle(cornerRadius: 16).strokeBorder(Palette.muted.opacity(0.6), style: StrokeStyle(lineWidth: 1.5, dash: [6, 5])) }
                            .contentShape(.rect)
                        }
                        .buttonStyle(.plain)
                        .foregroundStyle(Palette.ember)
                    }
                }
                if let note = scan.pagesNote {
                    Text(note).font(.footnote).foregroundStyle(Palette.amberText).multilineTextAlignment(.center)
                        .accessibilityAddTraits(.updatesFrequently)
                }
            }
            .padding(16)
        }
        .navigationTitle(iphoneCase(scan.pagesTitle))
        .safeAreaInset(edge: .bottom) {
            MainButton(title: scan.nextLabel) { scan.toSave() }
                .disabled(!scan.canGoOn)
                .padding(.horizontal, 16).padding(.vertical, 8)
        }
        .onAppear { scan.requestCovers() }
        .onChange(of: scan.coversState) { _, _ in scan.requestCovers() }
    }

    private func card(_ scan: IosScan, _ page: IosScanPage, _ count: Int) -> some View {
        let place = Int(page.number) - 1
        return Button { scan.edit(id: page.id) } label: {
            Color(.secondarySystemFill)
                .aspectRatio(0.72, contentMode: .fit)
                .overlay { if let picture = page.picture { Image(uiImage: picture).resizable().scaledToFit().padding(6) } }
                .clipShape(.rect(cornerRadius: 16))
                .overlay(alignment: .bottomLeading) {
                    Text("\(page.number)").font(.footnote.weight(.bold).monospacedDigit()).foregroundStyle(.white)
                        .frame(minWidth: 28, minHeight: 28).background(.black.opacity(0.65), in: .capsule).padding(8)
                }
                .overlay(alignment: .topTrailing) {
                    if page.marked {
                        Image(systemName: "pencil.tip").font(.footnote.weight(.bold)).foregroundStyle(.white)
                            .frame(width: 28, height: 28).background(.black.opacity(0.65), in: .circle).padding(8)
                    }
                }
                .contentShape(.rect(cornerRadius: 16))
                .privacySensitive()
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Page \(page.number)")
        .accessibilityHint("Opens the page to fix it")
        // Held and dragged onto another page, it takes that page's place. Only its place in the scan travels.
        .draggable("page-\(place)")
        .dropDestination(for: String.self) { dropped, _ in
            guard let first = dropped.first, first.hasPrefix("page-"), let from = Int32(first.dropFirst(5)) else { return false }
            scan.move(from: from, to: Int32(place))
            return true
        }
        .contextMenu {
            if place > 0 { Button("Move Earlier", systemImage: "arrow.backward") { scan.move(from: Int32(place), to: Int32(place - 1)) } }
            if place < count - 1 { Button("Move Later", systemImage: "arrow.forward") { scan.move(from: Int32(place), to: Int32(place + 1)) } }
            Button("Delete Page", systemImage: "trash", role: .destructive) { scan.remove(id: page.id) }
        }
    }
}

// MARK: - One page: its edges and its look

private struct EditPage: View {
    let box: CameraBox
    @Binding var toast: String?
    @State private var askDelete = false

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        VStack(spacing: 10) {
            if !scan.flat {
                Picker("View", selection: Binding(get: { scan.onLook }, set: { scan.showLook(look: $0) })) {
                    Text(scan.edgesLabel).tag(false)
                    Text(scan.lookLabel).tag(true)
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 16)
            }
            Group {
                if scan.pageFailed {
                    Text("This photo could not be opened for scanning.").foregroundStyle(Palette.muted).multilineTextAlignment(.center)
                } else if scan.onLook {
                    LookPicture(scan: scan)
                } else if let shot = scan.shot {
                    GeometryReader { space in EdgesArea(box: box, shot: shot, space: space.size) }
                } else {
                    ProgressView().controlSize(.large)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .padding(.horizontal, 12)
            if scan.flat {
                note(scan.cardSheetLine)
            } else if !scan.onLook {
                note(scan.edgesHint)
            }
            if scan.onLook { LookStrip(box: box) }
            tools(scan)
            pager(scan)
        }
        .padding(.bottom, 8)
        .navigationTitle(iphoneCase(scan.editTitle))
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button("Delete Page", systemImage: "trash") { askDelete = true }.disabled(scan.pageId == 0)
            }
            ToolbarItem(placement: .topBarTrailing) {
                Button(W.DONE) { scan.donePage() }.fontWeight(.semibold)
            }
        }
        .confirmationDialog("Delete this page?", isPresented: $askDelete, titleVisibility: .visible) {
            Button("Delete Page", role: .destructive) { scan.remove(id: scan.pageId) }
            Button(W.CANCEL, role: .cancel) {}
        }
        .onAppear { if scan.onLook { scan.requestResult() } }
        .onChange(of: scan.onLook) { _, look in if look { scan.requestResult() } }
        .onChange(of: scan.lookState) { _, _ in if scan.onLook { scan.requestResult() } }
    }

    private func note(_ words: String) -> some View {
        Text(words).font(.footnote).foregroundStyle(Palette.muted).multilineTextAlignment(.center).padding(.horizontal, 20)
    }

    private func tools(_ scan: IosScan) -> some View {
        HStack(alignment: .top, spacing: 4) {
            ScanTool(name: "Turn", symbol: "rotate.right", on: false) { scan.rotate() }
            if !scan.onLook {
                ScanTool(name: "Auto", symbol: "viewfinder", on: scan.onAuto) {
                    if let words = scan.autoCorners() { toast = words }
                }
                .opacity(scan.autoFound ? 1 : 0.5)
                ScanTool(name: "Whole", symbol: "rectangle.dashed", on: scan.onWhole) { scan.wholePhoto() }
            } else if scan.allPagesOffered {
                ScanTool(name: iphoneCase(scan.allPagesLabel), symbol: "square.on.square", on: false) {
                    scan.useLookForAll()
                    toast = "Every page has this look"
                }
            }
            ScanTool(name: "Mark Up", symbol: "pencil.tip.crop.circle", on: false) { scan.openMarkup() }
        }
        .disabled(scan.pageId == 0)
        .padding(.horizontal, 12)
    }

    private func pager(_ scan: IosScan) -> some View {
        HStack {
            if scan.canRetake {
                Button("Retake", systemImage: "camera") { scan.retake() }.buttonStyle(.bordered).buttonBorderShape(.capsule).lineLimit(1)
            }
            Spacer()
            Button { scan.selectNeighbour(by: -1) } label: { Label("Previous Page", systemImage: "chevron.left").labelStyle(.iconOnly).frame(width: 44, height: 44) }
                .disabled(!scan.hasPrevious)
            Text(scan.pagerText).font(.subheadline.monospacedDigit()).lineLimit(1)
            Button { scan.selectNeighbour(by: 1) } label: { Label("Next Page", systemImage: "chevron.right").labelStyle(.iconOnly).frame(width: 44, height: 44) }
                .disabled(!scan.hasNext)
        }
        .padding(.horizontal, 16)
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
    }
}

/// A tool under the page: a symbol with its name below.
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

/// The page as it will be saved.
private struct LookPicture: View {
    let scan: IosScan

    var body: some View {
        ZStack {
            if let picture = scan.result {
                Image(uiImage: picture).resizable().scaledToFit()
                    .clipShape(.rect(cornerRadius: 6)).shadow(radius: 4)
                    .privacySensitive()
                    .accessibilityLabel("The page as it will be saved")
            }
            if scan.resultBusy || scan.result == nil { ProgressView().controlSize(.large) }
        }
    }
}

/// The five looks as small pictures of this page.
private struct LookStrip: View {
    let box: CameraBox

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        ScrollView(.horizontal) {
            HStack(alignment: .top, spacing: 10) {
                ForEach(Array(scan.lookNames.enumerated()), id: \.offset) { i, name in
                    let chosen = Int(scan.lookIndex) == i
                    Button { scan.chooseLook(index: Int32(i)) } label: {
                        VStack(spacing: 4) {
                            Color(.secondarySystemFill)
                                .overlay { if let picture = scan.lookPicture(index: Int32(i)) { Image(uiImage: picture).resizable().scaledToFill() } }
                                .frame(width: 56, height: 68).clipShape(.rect(cornerRadius: 10))
                                .overlay { RoundedRectangle(cornerRadius: 10).strokeBorder(chosen ? Palette.ember : .clear, lineWidth: 3) }
                                .privacySensitive()
                            Text(name).font(.caption.weight(chosen ? .semibold : .regular)).foregroundStyle(Color.primary).fixedSize()
                            if chosen && scan.lookPicked { Text(scan.pickedLabel).font(.caption2).foregroundStyle(Palette.muted) }
                        }
                        .frame(minWidth: 64)
                        .contentShape(.rect)
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(chosen ? .isSelected : [])
                }
            }
            .padding(.horizontal, 16)
        }
        .scrollIndicators(.hidden)
        .fixedSize(horizontal: false, vertical: true)
        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
        .onAppear { scan.requestLooks() }
        .onChange(of: scan.looksState) { _, _ in scan.requestLooks() }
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
                    .overlay { if let picture = page.picture { Image(uiImage: picture).resizable().scaledToFill() } }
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
