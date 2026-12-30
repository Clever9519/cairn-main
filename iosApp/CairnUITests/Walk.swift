import UIKit
import XCTest

/*
 * The hands and eyes of the click-through (ClickThrough.swift): it finds things by the words on them, taps, takes named
 * pictures and checks each screen. No place on the screen and no phone model is written here, so it runs on the smallest
 * iPhone and the largest. A failed check is written down and the walk goes on.
 *
 * What it writes goes to the folder in CLICKS_OUT (tools/ios_clicks.py gives it), at once, so that a walk stopped halfway
 * loses nothing, and into the test's result as well. While recovery words can be on the screen (`secret`) it takes no
 * picture, runs no audit and reads no texts.
 */
@MainActor
final class Walk {
    let app = XCUIApplication()
    /// The words of a vault are, or may be, on the screen: no pictures, and nothing is read out.
    var secret = false
    /// The app is gone, or the time is up: the rest of this walk is left out, without waiting for each button.
    private(set) var over = false

    private let test: XCTestCase
    private let area: String
    private var place = "start"
    private var shots = 0
    private let began = Date()

    private static let folder: URL? = ProcessInfo.processInfo.environment["CLICKS_OUT"].map { URL(fileURLWithPath: $0) }
    /// When the whole walk must be over, in seconds since 1970.
    private static let until: Double = ProcessInfo.processInfo.environment["CLICKS_UNTIL"].flatMap { Double($0) } ?? .infinity
    /// What the audit said already: a bar's button is on many screens and is told once.
    private static var told: Set<String> = []

    private static var late: Bool { Date().timeIntervalSince1970 > until }

    init(_ test: XCTestCase, _ area: String) throws {
        self.test = test
        self.area = area
        test.continueAfterFailure = true
        if Walk.late {
            write("NOT RUN  \(area): the walk's time was up")
            throw XCTSkip("The walk's time was up")
        }
    }

    /// Last in every area: how long it took.
    func end() {
        write("DONE     \(area): \(shots) pictures, \(Int(Date().timeIntervalSince(began))) seconds")
    }

    // MARK: - Writing down

    func fault(_ what: String) {
        write("FAULT    \(area), \(place): \(what)")
        XCTFail("\(area), \(place): \(what)")
    }

    /// Worth a look, but no failure by itself.
    func note(_ what: String) {
        write("NOTE     \(area), \(place): \(what)")
    }

    private func write(_ line: String) {
        guard let folder = Walk.folder else { return }
        let file = folder.appendingPathComponent("faults.txt")
        let data = Data((line.replacingOccurrences(of: "\n", with: " ") + "\n").utf8)
        if let handle = try? FileHandle(forWritingTo: file) {
            _ = try? handle.seekToEnd()
            try? handle.write(contentsOf: data)
            try? handle.close()
        } else {
            try? data.write(to: file)
        }
    }

    func picture(_ name: String) {
        guard !secret, alive(), !wordsPageIsUp() else { return }
        shots += 1
        let number = shots < 10 ? "0\(shots)" : "\(shots)"
        let full = "\(area)-\(number)-\(name)"
        // What was moving comes to rest.
        rest(0.5)
        guard let data = XCUIScreen.main.screenshot().image.jpegData(compressionQuality: 0.7) else { return }
        if let folder = Walk.folder { try? data.write(to: folder.appendingPathComponent("shot-\(full).jpg")) }
        let attachment = XCTAttachment(data: data, uniformTypeIdentifier: "public.jpeg")
        attachment.name = "shot-\(full)"
        attachment.lifetime = .keepAlways
        test.add(attachment)
    }

    /// What Apple's own part has on it, as text, for when it is not what this file expects.
    func writeTree(_ name: String) {
        guard !secret, !wordsPageIsUp(), let folder = Walk.folder else { return }
        try? Data(app.debugDescription.utf8).write(to: folder.appendingPathComponent("tree-\(name).txt"))
    }

    /// A page made for the 12 words is up: each has one of these buttons. Asked before every picture, so that one that comes
    /// at the wrong moment, after a step that failed, is never taken.
    func wordsPageIsUp() -> Bool {
        let same = NSPredicate(format: "label == %@ OR label == %@ OR label BEGINSWITH %@", L.showWords, L.wroteDown, L.keepInApp)
        return app.buttons.matching(same).count > 0
    }

    func rest(_ seconds: Double) {
        Thread.sleep(forTimeInterval: seconds)
    }

    /// The app still runs, in front, and there is time left.
    @discardableResult
    func alive() -> Bool {
        if over { return false }
        if Walk.late {
            over = true
            write("CUT      \(area), \(place): the walk's time was up")
            return false
        }
        if app.state != .runningForeground {
            rest(1)
            if app.state != .runningForeground {
                over = true
                fault("the app is not running in front (state \(app.state.rawValue)); the rest of this part was left out")
                return false
            }
        }
        return true
    }

    // MARK: - Looking at a screen

    /// The screen is up: its picture, its title, its buttons, and what a machine can see of its layout.
    func look(_ name: String, title: String? = nil, buttons: [String] = [], audit: Bool = true) {
        guard !over else { return }
        place = name
        guard !secret, alive() else { return }
        if wordsPageIsUp() {
            fault("the page of the 12 words is up instead of \"\(name)\"; no picture was taken")
            return
        }
        if let title {
            if !titled(title) { fault("the title \"\(title)\" is not there") }
        } else if let first = buttons.first {
            _ = wait(first, starts: true, seconds: 4)
        }
        picture(name)
        for button in buttons where find(button, starts: true, in: Walk.controls, greyToo: true) == nil {
            fault("\"\(button)\" is not there, or something covers it")
        }
        checkLayout()
        if audit { runAudit() }
    }

    func titled(_ title: String, seconds: Double = 5) -> Bool {
        let end = Date().addingTimeInterval(seconds)
        repeat {
            if app.navigationBars[title].exists || app.staticTexts[title].exists { return true }
            rest(0.3)
        } while Date() < end
        return false
    }

    /// One control as it stood when the screen was read. [group] is the bar, list or window it stands in.
    private struct Control {
        let kind: XCUIElement.ElementType
        let label: String
        let frame: CGRect
        let group: Int
        let scrolls: Bool
    }

    private static let controls: [XCUIElement.ElementType] = [.button, .switch, .cell]
    private static let checked: Set<XCUIElement.ElementType> = [.button, .switch, .textField, .secureTextField, .searchField, .slider]
    private static let scrollers: Set<XCUIElement.ElementType> = [.scrollView, .table, .collectionView]
    private static let bars: Set<XCUIElement.ElementType> = [.navigationBar, .tabBar, .toolbar, .alert, .sheet, .popover, .menu]

    /// Buttons inside the window, and none over another. Things that scroll may lie outside it, and floating buttons stand
    /// over a list on purpose, so only those of one bar, one list or the bare window are held against each other.
    private func checkLayout() {
        guard let root = try? app.snapshot() else {
            note("the screen could not be read")
            return
        }
        var all: [Control] = []
        var groups = 0
        collect(root, group: 0, scrolls: false, groups: &groups, into: &all)
        let window = root.frame
        guard !window.isEmpty else { return }
        let inside = all.filter { $0.frame.intersects(window) }
        for one in inside where !one.scrolls && !window.insetBy(dx: -2, dy: -2).contains(one.frame) {
            fault("\"\(one.label)\" sticks out of the window: \(short(one.frame)) in \(short(window))")
        }
        var asked = 0
        for (i, one) in inside.enumerated() {
            for other in inside.dropFirst(i + 1) where other.group == one.group && other.label != one.label {
                let common = one.frame.intersection(other.frame)
                guard !common.isNull, common.width > 6, common.height > 6, asked < 4 else { continue }
                asked += 1
                // Under a sheet or a menu the things of the page before still count as there, but take no tap.
                if takesTap(one) && takesTap(other) {
                    fault("\"\(one.label)\" and \"\(other.label)\" overlap: \(short(one.frame)), \(short(other.frame))")
                }
            }
        }
    }

    private func collect(_ node: any XCUIElementSnapshot, group: Int, scrolls: Bool, groups: inout Int, into all: inout [Control]) {
        let kind = node.elementType
        if kind == .keyboard || kind == .statusBar { return }
        if Walk.checked.contains(kind) {
            if !node.frame.isEmpty, !node.label.isEmpty {
                all.append(Control(kind: kind, label: node.label, frame: node.frame, group: group, scrolls: scrolls))
            }
            return
        }
        var mine = group
        var moves = scrolls
        if Walk.scrollers.contains(kind) {
            groups += 1
            mine = groups
            moves = true
        } else if Walk.bars.contains(kind) {
            groups += 1
            mine = groups
            moves = false
        }
        for child in node.children { collect(child, group: mine, scrolls: moves, groups: &groups, into: &all) }
    }

    private func takesTap(_ control: Control) -> Bool {
        let same = app.descendants(matching: control.kind).matching(NSPredicate(format: "label == %@", control.label))
        for i in 0..<min(same.count, 6) {
            let one = same.element(boundBy: i)
            if one.exists, abs(one.frame.midX - control.frame.midX) < 2, abs(one.frame.midY - control.frame.midY) < 2 {
                return one.isHittable
            }
        }
        return false
    }

    private func short(_ r: CGRect) -> String {
        "(\(Int(r.minX)), \(Int(r.minY)), \(Int(r.width)) x \(Int(r.height)))"
    }

    /// Apple's own check. Cut-off text is a fault; a small touch area or a missing name is a note.
    private func runAudit() {
        do {
            try app.performAccessibilityAudit(for: [.textClipped, .hitRegion, .sufficientElementDescription]) { issue in
                self.heard(issue)
                return true
            }
        } catch {
            note("Apple's check did not run: \(error.localizedDescription)")
        }
    }

    private func heard(_ issue: XCUIAccessibilityAuditIssue) {
        var name = ""
        if let element = issue.element, element.exists { name = element.label }
        let line = "\(issue.compactDescription): \"\(name)\""
        guard Walk.told.insert(line).inserted else { return }
        if issue.auditType == .textClipped { fault("cut off: \(line)") } else { note(line) }
    }

    // MARK: - Finding and tapping

    /// The first thing with these words that takes a tap now.
    func find(_ label: String, starts: Bool = false, in kinds: [XCUIElement.ElementType] = [.button, .switch, .cell, .staticText], greyToo: Bool = false) -> XCUIElement? {
        guard !over else { return nil }
        let same = starts ? NSPredicate(format: "label BEGINSWITH %@", label) : NSPredicate(format: "label == %@", label)
        for kind in kinds {
            if let one = usable(app.descendants(matching: kind).matching(same), greyToo: greyToo) { return one }
        }
        return nil
    }

    private func usable(_ query: XCUIElementQuery, greyToo: Bool = false) -> XCUIElement? {
        for i in 0..<min(query.count, 8) {
            let one = query.element(boundBy: i)
            if one.exists && one.isHittable && (greyToo || one.isEnabled) { return one }
        }
        return nil
    }

    func wait(_ label: String, starts: Bool = false, seconds: Double = 6) -> XCUIElement? {
        let end = Date().addingTimeInterval(seconds)
        repeat {
            if let one = find(label, starts: starts) { return one }
            guard alive() else { return nil }
            rest(0.3)
        } while Date() < end
        return nil
    }

    /// Taps the thing with these words; with [scroll], looks for it down the page. Nothing there is a fault.
    @discardableResult
    func tap(_ label: String, starts: Bool = false, seconds: Double = 6, scroll: Bool = false) -> Bool {
        guard let one = reach(label, starts: starts, seconds: seconds, scroll: scroll) else {
            if !over { fault("\"\(label)\" can't be found, or takes no tap") }
            return false
        }
        one.tap()
        return true
    }

    /// As [tap], but for something that need not be there.
    @discardableResult
    func tapIfThere(_ label: String, starts: Bool = false, seconds: Double = 1.5, scroll: Bool = false) -> Bool {
        guard let one = reach(label, starts: starts, seconds: seconds, scroll: scroll) else { return false }
        one.tap()
        return true
    }

    /// To the top of a page. Not in a sheet's first page: a swipe down there closes the sheet.
    func toTop() {
        for _ in 0..<4 where alive() { app.swipeDown() }
        rest(0.4)
    }

    private func reach(_ label: String, starts: Bool, seconds: Double, scroll: Bool) -> XCUIElement? {
        if let one = wait(label, starts: starts, seconds: scroll ? min(seconds, 2) : seconds) { return one }
        guard scroll else { return nil }
        for _ in 0..<6 {
            guard alive() else { return nil }
            app.swipeUp()
            rest(0.4)
            if let one = find(label, starts: starts) { return one }
        }
        return nil
    }

    /// The first of Apple's words that is there.
    func findApple(_ labels: [String]) -> XCUIElement? {
        for label in labels { if let one = find(label, in: [.button]) { return one } }
        return nil
    }

    /// A tap beside what is open: near the top, in the middle.
    func tapAside() {
        guard alive() else { return }
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.12)).tap()
        rest(0.5)
    }

    /// Leaves a question or a menu without answering it. On iOS 26 a question may be a bubble with no Cancel.
    func leaveQuestion() {
        if !tapIfThere(L.cancel) { tapAside() }
        rest(0.4)
    }

    /// The question's own button: the page behind it may have one with the same word.
    @discardableResult
    func answer(_ label: String) -> Bool {
        guard alive() else { return false }
        let same = NSPredicate(format: "label == %@", label)
        for query in [app.alerts.buttons, app.sheets.buttons, app.popovers.buttons] {
            if let one = usable(query.matching(same)) {
                one.tap()
                return true
            }
        }
        // The last one drawn is the one on top.
        let all = app.buttons.matching(same)
        for i in stride(from: min(all.count, 8) - 1, through: 0, by: -1) {
            let one = all.element(boundBy: i)
            if one.exists && one.isHittable {
                one.tap()
                return true
            }
        }
        fault("the question has no \"\(label)\"")
        return false
    }

    func goBack() {
        guard alive() else { return }
        for label in Apple.back {
            if let one = usable(app.navigationBars.buttons.matching(NSPredicate(format: "identifier == %@ OR label == %@", label, label))) {
                one.tap()
                rest(0.6)
                return
            }
        }
        if tapIfThere(L.back, seconds: 0.5) {
            rest(0.6)
            return
        }
        // The bar's leftmost button.
        let bar = app.navigationBars.firstMatch
        var first: XCUIElement?
        if bar.exists {
            let buttons = bar.buttons
            for i in 0..<min(buttons.count, 8) {
                let one = buttons.element(boundBy: i)
                if one.exists, one.isHittable, one.frame.minX < (first?.frame.minX ?? .infinity) { first = one }
            }
        }
        if let first { first.tap() } else { fault("there is no way back") }
        rest(0.6)
    }

    // MARK: - Typing

    func field(_ label: String) -> XCUIElement? {
        let same = NSPredicate(format: "label == %@ OR placeholderValue == %@", label, label)
        for kind in [XCUIElement.ElementType.textField, .textView] {
            if let one = usable(app.descendants(matching: kind).matching(same)) { return one }
        }
        return nil
    }

    @discardableResult
    func type(_ text: String, into label: String) -> Bool {
        let end = Date().addingTimeInterval(5)
        var found = field(label)
        while found == nil, Date() < end, alive() {
            rest(0.3)
            found = field(label)
        }
        guard let found else {
            if !over { fault("the field \"\(label)\" can't be found") }
            return false
        }
        return type(text, in: found)
    }

    @discardableResult
    func type(_ text: String, in field: XCUIElement) -> Bool {
        field.tap()
        // A simulator that counts a Mac's keyboard as its own shows none; typing works all the same.
        if !app.keyboards.firstMatch.waitForExistence(timeout: 4) { note("no keyboard came up on the screen") }
        field.typeText(text)
        return true
    }

    // MARK: - Apple's permission questions

    /// The camera's and the microphone's question, which the home screen's process draws. The app counts it as not in front.
    func allowIfAsked() {
        let home = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        for _ in 0..<2 {
            guard home.alerts.firstMatch.waitForExistence(timeout: 2) else { return }
            var tapped = false
            for label in Apple.allow where !tapped {
                let button = home.alerts.buttons[label]
                if button.exists {
                    button.tap()
                    tapped = true
                }
            }
            if !tapped { note("iOS asked something this walk has no answer for") }
            rest(1)
        }
    }
}
