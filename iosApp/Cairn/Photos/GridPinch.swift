import Shared
import SwiftUI
import UIKit
import UIKit.UIGestureRecognizerSubclass

/*
 * P33.24: the grid's pinch zoom, as in Apple Photos (plan 2026-12-24-ios-p33-24-motion.md, section 1). While pinching,
 * two layers lie over the real grid: the step below and the step above the wanted tile side. Only their two containers
 * are scaled and moved; SwiftUI draws nothing. Letting go springs to the nearer step, the real grid takes it, and the
 * layers fade away. All the places come from `GridZoom` (shared Kotlin). Pictures are leased while the layers live and
 * given back when they go, at once at a lock or when the page goes. With Reduce Motion there are no layers.
 */

/// The grid's step (2, 3 or 5 across), one for Photos and albums. Build 21 (Owner: it went back to 3 at each launch):
/// the step alone is kept, in its own four-byte file outside the vault (`GridSizeStore`), through the gallery. Nothing
/// on these screens writes anything else.
@MainActor
@Observable
final class GridSteps {
    static let shared = GridSteps()
    var step: Int = 1
    @ObservationIgnored private var gallery: IosGallery?

    /// Once, at launch, before the grid is drawn: the step from the last launch, if any.
    func start(with gallery: IosGallery) {
        guard self.gallery == nil else { return }
        self.gallery = gallery
        let saved = Int(gallery.savedGridStep)
        if saved >= 0 && saved <= Int(GridZoom.companion.LAST) { step = saved }
    }

    /// After a pinch or the menu settles on a new step.
    func keep() {
        gallery?.keepGridStep(step: Int32(step))
    }
}

/// Where the months lie, in the window. Not observed: scrolling redraws nothing.
final class GridPlace {
    var months: CGRect = .zero
}

/// What the screen is now, for the next pinch.
struct GridPinchSetup {
    let tab: IosPhotosTab
    let place: GridPlace
    let header: CGFloat
    let wide: Bool
    let selecting: Bool
    let reduceMotion: Bool
}

/// A pinch that runs beside the scroll view's pan: neither stops the other (SwiftUI owns a representable's delegate).
///
/// Build 20 (Owner: smooth when it works, but most pinches did nothing): each tile is a Button with a context menu,
/// and their press and long press began as soon as a finger touched a tile, which kept the pinch from starting. Most
/// often on the larger tiles, where both fingers stay on one tile. Now nothing but the drag to select can stop the
/// pinch or make it wait; once it starts it cancels the tile's press, so letting go opens no photo.
final class GridPinchRecognizer: UIPinchGestureRecognizer {
    override func canPrevent(_ preventedGestureRecognizer: UIGestureRecognizer) -> Bool {
        if isScroll(preventedGestureRecognizer) { return false }
        return super.canPrevent(preventedGestureRecognizer)
    }

    override func canBePrevented(by preventingGestureRecognizer: UIGestureRecognizer) -> Bool {
        preventingGestureRecognizer is SidewaysPan
    }

    override func shouldRequireFailure(of otherGestureRecognizer: UIGestureRecognizer) -> Bool {
        false
    }

    override func shouldBeRequiredToFail(by otherGestureRecognizer: UIGestureRecognizer) -> Bool {
        // The scroll view's pan waits for no pinch; everything else may, as before.
        isScroll(otherGestureRecognizer) ? false : super.shouldBeRequiredToFail(by: otherGestureRecognizer)
    }

    /// Not the drag that selects photos: only one of the two may run.
    private func isScroll(_ other: UIGestureRecognizer) -> Bool {
        other is UIPanGestureRecognizer && !(other is SidewaysPan)
    }
}

struct GridPinchGesture: UIGestureRecognizerRepresentable {
    let controller: GridPinchController
    let enabled: Bool

    func makeUIGestureRecognizer(context: Context) -> GridPinchRecognizer {
        let pinch = GridPinchRecognizer(target: nil, action: nil)
        // Once the pinch starts, the tile under the fingers gets no tap.
        pinch.cancelsTouchesInView = true
        pinch.delaysTouchesBegan = false
        return pinch
    }

    func updateUIGestureRecognizer(_ recognizer: GridPinchRecognizer, context: Context) {
        recognizer.isEnabled = enabled
    }

    func handleUIGestureRecognizerAction(_ recognizer: GridPinchRecognizer, context: Context) {
        controller.handle(recognizer)
    }
}

/// The view over the grid that the layers are drawn in.
struct GridPinchLayers: UIViewRepresentable {
    let controller: GridPinchController
    let setup: GridPinchSetup

    func makeUIView(context: Context) -> GridLayersView {
        let view = GridLayersView()
        view.controller = controller
        controller.host = view
        return view
    }

    func updateUIView(_ view: GridLayersView, context: Context) {
        controller.host = view
        controller.setup = setup
    }

    static func dismantleUIView(_ view: GridLayersView, coordinator: ()) {
        view.controller?.stop()
    }
}

/// Empty until a pinch. `cover` is the page colour over the months' part of the screen.
final class GridLayersView: UIView {
    weak var controller: GridPinchController?
    let cover = UIView()

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        accessibilityElementsHidden = true
        cover.clipsToBounds = true
        cover.isHidden = true
        addSubview(cover)
    }

    required init?(coder: NSCoder) {
        fatalError("not used")
    }
}

/// One step's grid. Its origin is its own top left corner, so scale and position are all it needs.
private final class GridStepView: UIView {
    var tiles: [Int: CALayer] = [:]
    var pictures: [Int: CALayer] = [:]
    var titles: Set<Int> = []

    init() {
        super.init(frame: .zero)
        layer.anchorPoint = .zero
    }

    required init?(coder: NSCoder) {
        fatalError("not used")
    }
}

/// One pinch, from the first touch to the last layer gone.
private struct GridPinchRun {
    let scroll: UIScrollView
    let sums: GridZoom
    let tiles: [IosTile]
    let months: [IosMonth]
    let anchor: GridAnchor
    let view: GridViewport
    /// The scroll view's frame and the grid's left edge, in the window.
    let frame: CGRect
    let left: CGFloat
    /// Where the anchor was when the pinch began, from the viewport's top, and how far the fingers have moved since.
    let startY: Double
    var moved: Double
    /// The wanted tile side: the one number that drives everything.
    var side: Double
    var nearest: Int

    var fingerY: Double { startY + moved }
}

@MainActor
final class GridPinchController: NSObject {
    weak var host: GridLayersView?
    var setup: GridPinchSetup?

    private var run: GridPinchRun?
    private var pinching = false
    /// When the last pinch ended: a tile tapped just after it opens nothing.
    private var endedAt: CFTimeInterval = 0

    /// A pinch is held or still settling, or ended a moment ago.
    var busy: Bool {
        pinching || link != nil || CACurrentMediaTime() - endedAt < 0.35
    }
    /// The pinch's side and height when the fingers took hold.
    private var baseSide: Double = 0
    private var baseY: CGFloat = 0

    private var link: CADisplayLink?
    private var springTarget: Int = 1
    private var springStart: CFTimeInterval = 0
    private var springFrom: Double = 0
    private var springSpeed: Double = 0

    /// The step is set and the scroll place is still to come.
    private var pending: CGFloat?
    private var turn: Int = 0

    private var steps: [Int: GridStepView] = [:]
    private var leases: [String: IosCancel] = [:]
    private var images: [String: UIImage] = [:]
    private var waiting: [String: [CALayer]] = [:]
    private let haptic = UISelectionFeedbackGenerator()

    // MARK: - The fingers

    func handle(_ recognizer: UIPinchGestureRecognizer) {
        let point: CGPoint = recognizer.location(in: nil)
        switch recognizer.state {
        case .began:
            take(at: point)
            recognizer.scale = 1
        case .changed:
            guard pinching, recognizer.numberOfTouches >= 2, var now = run else { return }
            now.side = baseSide * Double(recognizer.scale)
            now.moved = Double(point.y - baseY)
            run = now
            tick()
            draw()
        case .ended:
            release(speed: baseSide * Double(recognizer.velocity))
        case .cancelled, .failed:
            release(speed: 0)
        default:
            break
        }
    }

    private func take(at point: CGPoint) {
        flush()
        if let now = run, link != nil {
            // Caught while settling: the same anchor, from the side it has reached.
            halt()
            baseSide = now.side
            baseY = point.y - CGFloat(now.moved)
        } else {
            clear()
            guard let now = prepare(at: point) else { return }
            run = now
            baseSide = now.side
            baseY = point.y
        }
        pinching = true
        run?.scroll.panGestureRecognizer.isEnabled = false
        haptic.prepare()
        draw()
    }

    private func release(speed: Double) {
        guard pinching, let now = run else { return }
        pinching = false
        endedAt = CACurrentMediaTime()
        now.scroll.panGestureRecognizer.isEnabled = true
        let target = Int(now.sums.nearestStep(wanted: now.side, velocity: speed))
        if setup?.reduceMotion == true {
            // Nothing changed: nothing fades.
            if target == GridSteps.shared.step {
                clear()
                return
            }
            hand(to: target, fade: true)
        } else {
            spring(to: target, speed: speed)
        }
    }

    // MARK: - The menu

    /// Zoom In (-1) and Zoom Out (1), about the middle of the screen.
    func zoom(by change: Int) {
        guard !pinching else { return }
        flush()
        let from: Int = link != nil ? springTarget : GridSteps.shared.step
        let target: Int = min(max(from + change, 0), Int(GridZoom.companion.LAST))
        guard target != from else { return }
        if link == nil {
            clear()
            guard let window = host?.window else { return }
            let middle = CGPoint(x: window.bounds.midX, y: window.bounds.midY)
            guard let now = prepare(at: middle) else {
                GridSteps.shared.step = target
                GridSteps.shared.keep()
                return
            }
            run = now
        }
        halt()
        if setup?.reduceMotion == true {
            hand(to: target, fade: false)
        } else {
            draw()
            spring(to: target, speed: 0)
        }
    }

    // MARK: - Beginning

    private func prepare(at point: CGPoint) -> GridPinchRun? {
        guard let setup, let window = host?.window, let scroll = grid(window, at: point) else { return nil }
        let months: CGRect = setup.place.months
        guard months.width > 0 else { return nil }
        // A scroll still running stops where it is.
        scroll.setContentOffset(scroll.contentOffset, animated: false)
        let sums: GridZoom = setup.tab.gridZoom(width: Double(months.width), header: Double(setup.header), wide: setup.wide)
        let step = Int32(GridSteps.shared.step)
        let x = Double(point.x - months.minX)
        let y = Double(max(0, point.y - months.minY))
        let anchor: GridAnchor = sums.anchor(x: x, y: y, step: step)
        guard anchor.index >= 0 else { return nil }
        let frame: CGRect = scroll.convert(scroll.bounds, to: nil)
        let offset = Double(scroll.contentOffset.y)
        let inset: UIEdgeInsets = scroll.adjustedContentInset
        let gridTop = Double(months.minY - frame.minY) + offset
        let view = GridViewport(
            startOffset: offset,
            gridTop: gridTop,
            height: Double(scroll.bounds.height),
            insetTop: Double(inset.top),
            insetBottom: Double(inset.bottom),
            restHeight: Double(scroll.contentSize.height) - sums.contentHeight(step: step)
        )
        let startY: Double = gridTop + sums.anchorY(anchor: anchor, step: step) - offset
        return GridPinchRun(
            scroll: scroll, sums: sums, tiles: setup.tab.tiles, months: setup.tab.months, anchor: anchor, view: view,
            frame: frame, left: months.minX, startY: startY, moved: 0, side: sums.side(step: step), nearest: Int(step)
        )
    }

    /// The page's scroll view under [point]: a tall one, never the album row. The last one drawn is on top.
    private func grid(_ view: UIView, at point: CGPoint) -> UIScrollView? {
        if view.isHidden || view.alpha < 0.01 { return nil }
        for child in view.subviews.reversed() {
            if let found = grid(child, at: point) { return found }
        }
        guard let found = view as? UIScrollView, let window = found.window else { return nil }
        guard found.bounds.height > window.bounds.height / 2 else { return nil }
        // Nor a menu that is still closing.
        guard found.bounds.width > window.bounds.width * 0.9 else { return nil }
        return found.convert(found.bounds, to: nil).contains(point) ? found : nil
    }

    // MARK: - Drawing

    private func tick() {
        guard var now = run else { return }
        let nearest = Int(now.sums.nearestStep(wanted: now.side, velocity: 0))
        guard nearest != now.nearest else { return }
        now.nearest = nearest
        run = now
        haptic.selectionChanged()
        haptic.prepare()
    }

    private func draw() {
        guard let now = run, let host, setup?.reduceMotion != true else { return }
        let pose: GridPose = now.sums.pose(wanted: now.side, anchor: now.anchor, fingerY: now.fingerY, view: now.view)
        let startTop: Double = now.view.gridTop - now.view.startOffset
        let top: CGFloat = now.frame.minY + CGFloat(max(0, min(startTop, pose.monthsTop)))
        let covered = CGRect(x: now.frame.minX, y: top, width: now.frame.width, height: max(0, now.frame.maxY - top))
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        let cover: UIView = host.cover
        cover.frame = host.convert(covered, from: nil)
        cover.backgroundColor = UIColor.systemBackground.resolvedColor(with: host.traitCollection)
        cover.alpha = 1
        cover.isHidden = false
        let wanted: [Int] = [Int(pose.from.step), Int(pose.to.step)]
        for (step, old) in steps where !wanted.contains(step) {
            old.removeFromSuperview()
            steps[step] = nil
        }
        draw(pose.from, run: now, covered: covered)
        draw(pose.to, run: now, covered: covered)
        CATransaction.commit()
    }

    private func draw(_ layer: GridLayer, run now: GridPinchRun, covered: CGRect) {
        guard let host else { return }
        let step = Int(layer.step)
        let view: GridStepView
        if let old = steps[step] {
            view = old
        } else {
            view = GridStepView()
            steps[step] = view
        }
        // The step with more columns lies on top.
        if view.superview !== host.cover {
            host.cover.addSubview(view)
        }
        host.cover.bringSubviewToFront(view)
        let scale = CGFloat(layer.scale)
        let originX: CGFloat = now.left + CGFloat(layer.x) - covered.minX
        let originY: CGFloat = now.frame.minY + CGFloat(layer.y) - covered.minY
        view.center = CGPoint(x: originX, y: originY)
        view.transform = CGAffineTransform(scaleX: scale, y: scale)
        view.alpha = CGFloat(layer.alpha)
        guard layer.alpha > 0 else { return }
        let top = Double(-originY / scale)
        let bottom = Double((covered.height - originY) / scale)
        addTiles(view, step: step, run: now, top: top, bottom: bottom)
        addTitles(view, step: step, run: now, top: top, bottom: bottom)
    }

    private func addTiles(_ view: GridStepView, step: Int, run now: GridPinchRun, top: Double, bottom: Double) {
        let first = Int(now.sums.firstIndex(step: Int32(step), top: top, bottom: bottom))
        let last = Int(now.sums.lastIndex(step: Int32(step), top: top, bottom: bottom))
        guard first >= 0, last >= first, last < now.tiles.count else { return }
        let fill: CGColor = UIColor.secondarySystemFill.resolvedColor(with: view.traitCollection).cgColor
        for index in first...last where view.tiles[index] == nil {
            let rect: GridRect = now.sums.rect(index: Int32(index), step: Int32(step))
            let side = CGFloat(rect.side)
            let box = CALayer()
            box.frame = CGRect(x: CGFloat(rect.x), y: CGFloat(rect.y), width: side, height: side)
            box.backgroundColor = fill
            box.masksToBounds = true
            let picture = CALayer()
            picture.bounds = CGRect(x: 0, y: 0, width: side, height: side)
            picture.position = CGPoint(x: side / 2, y: side / 2)
            picture.contentsGravity = .resizeAspectFill
            picture.masksToBounds = true
            box.addSublayer(picture)
            view.layer.addSublayer(box)
            view.tiles[index] = box
            view.pictures[index] = picture
            fillPicture(picture, key: now.tiles[index].key)
        }
    }

    private func addTitles(_ view: GridStepView, step: Int, run now: GridPinchRun, top: Double, bottom: Double) {
        guard let setup else { return }
        let header = CGFloat(setup.header)
        let width: CGFloat = setup.place.months.width
        for (month, group) in now.months.enumerated() where !view.titles.contains(month) {
            let y: Double = now.sums.monthTop(month: Int32(month), step: Int32(step))
            if y > bottom || y + Double(header) < top { continue }
            view.titles.insert(month)
            let title = UILabel()
            title.font = UIFont.preferredFont(forTextStyle: .headline)
            title.textColor = .label
            title.text = group.title
            title.adjustsFontSizeToFitWidth = true
            title.minimumScaleFactor = 0.6
            let line: CGFloat = title.font.lineHeight
            let titleY: CGFloat = CGFloat(y) + 14 + max(0, (header - 20 - line) / 2)
            title.frame = CGRect(x: 16, y: titleY, width: width * 0.6, height: line)
            view.addSubview(title)
            if setup.selecting { continue }
            let count = UILabel()
            let small: UIFont = UIFont.preferredFont(forTextStyle: .footnote)
            count.font = UIFont.monospacedDigitSystemFont(ofSize: small.pointSize, weight: .regular)
            count.textColor = UIColor(Palette.muted)
            count.text = group.countText
            count.textAlignment = .right
            let countY: CGFloat = titleY + title.font.ascender - count.font.ascender
            count.frame = CGRect(x: width * 0.6, y: countY, width: width * 0.4 - 16, height: count.font.lineHeight)
            view.addSubview(count)
        }
    }

    // MARK: - Pictures

    private func fillPicture(_ layer: CALayer, key: String) {
        if let image = images[key] {
            show(image, in: layer)
            return
        }
        waiting[key, default: []].append(layer)
        guard leases[key] == nil, let tab = setup?.tab else { return }
        leases[key] = tab.thumbnail(key: key) { [weak self] picture in
            // Kotlin calls this on the main thread.
            MainActor.assumeIsolated { self?.arrived(picture, key: key) }
        }
    }

    private func arrived(_ picture: UIImage?, key: String) {
        guard let picture else { return }
        images[key] = picture
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        for layer in waiting[key] ?? [] {
            show(picture, in: layer)
        }
        CATransaction.commit()
        waiting[key] = nil
    }

    /// The bitmap is not turned yet, so the layer turns it (the tile is square).
    private func show(_ image: UIImage, in layer: CALayer) {
        layer.contents = image.cgImage
        layer.setAffineTransform(turned(image.imageOrientation))
    }

    private func turned(_ orientation: UIImage.Orientation) -> CGAffineTransform {
        switch orientation {
        case .down: return CGAffineTransform(a: -1, b: 0, c: 0, d: -1, tx: 0, ty: 0)
        case .left: return CGAffineTransform(a: 0, b: -1, c: 1, d: 0, tx: 0, ty: 0)
        case .right: return CGAffineTransform(a: 0, b: 1, c: -1, d: 0, tx: 0, ty: 0)
        case .upMirrored: return CGAffineTransform(a: -1, b: 0, c: 0, d: 1, tx: 0, ty: 0)
        case .downMirrored: return CGAffineTransform(a: 1, b: 0, c: 0, d: -1, tx: 0, ty: 0)
        case .leftMirrored: return CGAffineTransform(a: 0, b: 1, c: 1, d: 0, tx: 0, ty: 0)
        case .rightMirrored: return CGAffineTransform(a: 0, b: -1, c: -1, d: 0, tx: 0, ty: 0)
        default: return .identity
        }
    }

    // MARK: - Settling

    private func spring(to target: Int, speed: Double) {
        guard let now = run else { return }
        halt()
        springTarget = target
        springFrom = now.side - now.sums.side(step: Int32(target))
        springSpeed = speed
        springStart = CACurrentMediaTime()
        let next = CADisplayLink(target: self, selector: #selector(frame(_:)))
        next.add(to: .main, forMode: .common)
        link = next
    }

    /// A spring without bounce, about 0.3 s.
    @objc private func frame(_ sender: CADisplayLink) {
        guard var now = run else {
            halt()
            return
        }
        let time: Double = sender.targetTimestamp - springStart
        let pull: Double = 2 * Double.pi / 0.3
        let carried: Double = (springSpeed + pull * springFrom) * time
        let away: Double = (springFrom + carried) * exp(-pull * time)
        let done: Bool = time > 0.5 || (time > 0.1 && abs(away) < 0.25)
        now.side = now.sums.side(step: Int32(springTarget)) + (done ? 0 : away)
        run = now
        tick()
        draw()
        if done { hand(to: springTarget, fade: false) }
    }

    private func halt() {
        link?.invalidate()
        link = nil
    }

    // MARK: - Handing over

    /// The real grid takes the step and its scroll place, and the layers fade away. [fade]: Reduce Motion's short fade.
    private func hand(to target: Int, fade: Bool) {
        halt()
        guard let now = run else { return }
        let offset: Double = now.sums.offset(step: Int32(target), anchor: now.anchor, fingerY: now.fingerY, view: now.view)
        if fade { now.scroll.alpha = 0 }
        var still = Transaction()
        still.disablesAnimations = true
        withTransaction(still) { GridSteps.shared.step = target }
        GridSteps.shared.keep()
        pending = CGFloat(offset)
        let mine: Int = turn
        let height: Double = now.view.restHeight + now.sums.contentHeight(step: Int32(target))
        Task { [weak self] in
            // The scroll place counts from the new content's top, so SwiftUI must have laid it out first: the next frame
            // as a rule, ten at most. The layers lie over the grid until then.
            for _ in 0..<10 {
                try? await Task.sleep(for: .milliseconds(8))
                guard let self, mine == self.turn else { return }
                if self.laidOut(height) { break }
            }
            self?.finish(mine, fade: fade)
        }
    }

    private func laidOut(_ height: Double) -> Bool {
        guard let scroll = run?.scroll else { return true }
        return abs(Double(scroll.contentSize.height) - height) < 2
    }

    private func flush() {
        guard let offset = pending, let scroll = run?.scroll else { return }
        pending = nil
        scroll.layoutIfNeeded()
        scroll.contentOffset = CGPoint(x: scroll.contentOffset.x, y: offset)
        scroll.alpha = 1
        clear()
    }

    private func finish(_ mine: Int, fade: Bool) {
        guard mine == turn, let offset = pending, let scroll = run?.scroll else { return }
        pending = nil
        scroll.layoutIfNeeded()
        scroll.contentOffset = CGPoint(x: scroll.contentOffset.x, y: offset)
        if fade {
            UIView.animate(withDuration: 0.2, delay: 0, options: [.allowUserInteraction]) {
                scroll.alpha = 1
            }
            run = nil
            clear()
            return
        }
        guard let cover = host?.cover else {
            clear()
            return
        }
        UIView.animate(withDuration: 0.12, delay: 0, options: [.allowUserInteraction]) {
            cover.alpha = 0
        } completion: { [weak self] _ in
            guard let self, mine == self.turn else { return }
            self.clear()
        }
    }

    // MARK: - The end

    /// Everything goes at once: a lock, or the page going.
    func stop() {
        if let now = run {
            now.scroll.panGestureRecognizer.isEnabled = true
            if pending != nil { now.scroll.alpha = 1 }
        }
        clear()
    }

    /// The layers go and every picture is given back.
    private func clear() {
        halt()
        turn += 1
        pinching = false
        pending = nil
        run = nil
        for lease in leases.values {
            lease.cancel()
        }
        leases = [:]
        images = [:]
        waiting = [:]
        for view in steps.values {
            view.removeFromSuperview()
        }
        steps = [:]
        host?.cover.layer.removeAllAnimations()
        host?.cover.isHidden = true
    }
}
