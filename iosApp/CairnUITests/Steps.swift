import XCTest

/*
 * The ways the areas of the click-through share: starting the app, the first run, the pad, Apple's picker, the tabs.
 * The app is started as an owner starts it, and gets in only by the PIN typed on its own pad: it has no way round that.
 */

/// Throwaway: two vaults on a simulator that is deleted after the walk.
enum Secret {
    static let pin = "739184"
    static let decoyPin = "826057"
}

extension Walk {
    enum Opening { case welcome, locked, open, noPasscode, nothing }

    /// iOS's own setting for the text size, for this start of the app only. Every app has it.
    private static let largestText = ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]

    func start(largest: Bool = false) -> Opening {
        app.launchArguments = largest ? Walk.largestText : []
        app.launch()
        let end = Date().addingTimeInterval(30)
        repeat {
            if find(L.forgotPin, in: [.button]) != nil || app.staticTexts[L.enterPin].exists { return .locked }
            if find(L.skip, in: [.button]) != nil { return .welcome }
            if tabButton(L.photos) != nil { return .open }
            if find(L.checkAgain, in: [.button]) != nil { return .noPasscode }
            guard alive() else { return .nothing }
            rest(0.5)
        } while Date() < end
        fault("the app shows neither its welcome nor its unlock screen")
        picture("start")
        return .nothing
    }

    /// Starts the app and comes to the Photos tab, making the vault first if there is none.
    @discardableResult
    func home(largest: Bool = false) -> Bool {
        switch start(largest: largest) {
        case .welcome:
            guard tap(L.skip) else { return false }
            return makePin() && passWords() && arrive()
        case .locked:
            if largest { look("unlock", buttons: [L.forgotPin, L.usePattern]) }
            return unlock()
        case .open:
            return true
        case .noPasscode:
            fault("the simulator counts as a phone without a passcode, so no vault can be made")
            return false
        case .nothing:
            return false
        }
    }

    // MARK: - The pad

    func press(_ pin: String) -> Bool {
        for digit in pin {
            guard tap(String(digit), scroll: true) else { return false }
        }
        return true
    }

    @discardableResult
    func unlock(_ pin: String = Secret.pin) -> Bool {
        guard press(pin), tap(L.ok) else { return false }
        return arrive()
    }

    /// Choosing the PIN, and again: the second time goes on by itself.
    func makePin(_ pin: String = Secret.pin, title: String = L.choosePin, pictures: Bool = false) -> Bool {
        guard titled(title, seconds: 8) else {
            fault("the page \"\(title)\" did not come")
            return false
        }
        if pictures { look("choose-pin", title: title, buttons: ["1", "5", "0", L.delete, L.back]) }
        guard press(pin) else { return false }
        tapIfThere(L.ok)
        if titled(L.onceMore, seconds: 2) == false { tapIfThere(L.useAnyway, scroll: true) }
        guard titled(L.onceMore, seconds: 5) else {
            fault("the page \"\(L.onceMore)\" did not come")
            return false
        }
        if pictures { look("once-more", title: L.onceMore, buttons: ["1", "5", "0", L.back]) }
        return press(pin)
    }

    /// Setup's page of 12 words: shown and "written down", since the app asks for that. The walk never reads a word, and
    /// takes no picture until the page has gone.
    func passWords() -> Bool {
        secret = true
        guard tap(L.showWords, seconds: 20), tap(L.wroteDown, seconds: 8), tap(L.keepInApp, starts: true, scroll: true) else { return false }
        // Gone three times in a row, so that a moment between two pages does not count.
        var gone = 0
        let end = Date().addingTimeInterval(30)
        while gone < 3, Date() < end, alive() {
            gone = wordsPageIsUp() ? 0 : gone + 1
            rest(0.5)
        }
        guard gone == 3 else {
            fault("the page of the 12 words did not go")
            return false
        }
        secret = false
        return true
    }

    /// To the Photos tab after a setup or an unlock: past the first camera, and past what the app has to say.
    func arrive() -> Bool {
        let end = Date().addingTimeInterval(40)
        var asked = false
        repeat {
            if app.alerts.firstMatch.exists {
                let words = app.alerts.staticTexts.firstMatch
                note("the app says: \(words.exists ? words.label : "an alert without words")")
                if !tapIfThere(L.ok, seconds: 0.5) { app.alerts.buttons.firstMatch.tap() }
            } else if tabButton(L.photos) != nil {
                return true
            } else if find(L.close, in: [.button]) != nil || find(L.skip, in: [.button]) != nil {
                if !asked {
                    // The first camera, right after setup. The simulator has none.
                    asked = true
                    allowIfAsked()
                    if app.staticTexts[L.firstCamera].exists { look("first-camera", buttons: [L.skip, L.close], audit: false) }
                }
                if !tapIfThere(L.skip, seconds: 0.5) { tapIfThere(L.close, seconds: 0.5) }
            }
            guard alive() else { return false }
            rest(0.5)
        } while Date() < end
        fault("the Photos tab did not come")
        picture("no-photos-tab")
        return false
    }

    // MARK: - Tabs

    func tabButton(_ name: String) -> XCUIElement? {
        guard !over else { return nil }
        let one = app.tabBars.buttons[name].firstMatch
        return one.exists && one.isHittable ? one : nil
    }

    @discardableResult
    func openTab(_ name: String) -> Bool {
        let end = Date().addingTimeInterval(5)
        repeat {
            if let one = tabButton(name) {
                one.tap()
                rest(0.6)
                return true
            }
            guard alive() else { return false }
            rest(0.3)
        } while Date() < end
        fault("the tab \"\(name)\" is not in the bar")
        return false
    }

    // MARK: - Photos

    /// A photo's or a video's tile. "Photos" is the tab, so the whole word or the word and a comma.
    func tile(video: Bool = false) -> XCUIElement? {
        guard !over else { return nil }
        let word = video ? L.oneVideo : L.onePhoto
        let tiles = app.buttons.matching(NSPredicate(format: "label == %@ OR label BEGINSWITH %@", word, "\(word),"))
        for i in 0..<min(tiles.count, 12) {
            let one = tiles.element(boundBy: i)
            if one.exists && one.isHittable { return one }
        }
        return nil
    }

    func tileDownThePage(video: Bool = false) -> XCUIElement? {
        for _ in 0..<5 {
            if let one = tile(video: video) { return one }
            guard alive() else { return nil }
            app.swipeUp()
            rest(0.4)
        }
        return tile(video: video)
    }

    /// Some of the made-up photos and the video, through Apple's picker, unless there are any already.
    @discardableResult
    func needPhotos(pictures: Bool = false) -> Bool {
        guard openTab(L.photos) else { return false }
        if !app.staticTexts[L.emptyVault].exists, tileDownThePage() != nil {
            toTop()
            return true
        }
        guard tap(L.importPhotos) else { return false }
        let taken = pick(limit: 12, pictures: pictures)
        guard taken > 0 else { return false }
        // The card over the grid: "12 added.", with OK.
        guard let ok = wait(L.ok, seconds: 90) else {
            fault("the photos were not added within 90 seconds")
            picture("import-stuck")
            return false
        }
        if pictures {
            look("photos-added", title: L.photos, buttons: [L.ok, L.importPhotos, L.camera])
            if !app.staticTexts[L.originals].exists { fault("nothing says that the originals are still in Photos") }
        }
        if ok.exists { ok.tap() }
        rest(0.8)
        guard tileDownThePage() != nil else {
            fault("no photo is in the grid after the import")
            return false
        }
        toTop()
        return true
    }

    /// Taps up to [limit] things in Apple's picker, the video among them, then its Add. How many it took.
    private func pick(limit: Int, pictures: Bool) -> Int {
        let video = NSPredicate(format: "label BEGINSWITH[c] 'Video'")
        let photo = NSPredicate(format: "label BEGINSWITH[c] 'Photo,' OR label == 'Photo'")
        // Which kind of thing Apple calls a picture there is not known for sure.
        let kinds: [XCUIElement.ElementType] = [.image, .cell, .button, .other]
        var found: (kind: XCUIElement.ElementType, count: Int)?
        let end = Date().addingTimeInterval(25)
        while found == nil, Date() < end, alive() {
            for kind in kinds where found == nil {
                let count = app.descendants(matching: kind).matching(photo).count
                if count > 0 { found = (kind, count) }
            }
            if found == nil { rest(1) }
        }
        if pictures { picture("apples-picker") }
        guard let found else {
            fault("Apple's photo picker shows no photos this walk can find; what it has is in tree-picker.txt")
            writeTree("picker")
            closePicker()
            return 0
        }
        var taken = 0
        let all = app.descendants(matching: found.kind)
        for (query, most) in [(all.matching(video), 1), (all.matching(photo), limit - 1)] {
            var here = 0
            for i in 0..<min(query.count, 30) where here < most {
                let one = query.element(boundBy: i)
                // The picker is another program's window in the app's: its things are tapped by where they are.
                // Its bars lie over the top and the bottom of them.
                let whole = app.frame
                guard one.exists, one.frame.width > 20, one.frame.minY > whole.minY + whole.height * 0.15,
                      one.frame.maxY < whole.minY + whole.height * 0.85 else { continue }
                one.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
                here += 1
            }
            taken += here
        }
        guard let add = findApple(Apple.add) else {
            fault("Apple's photo picker has no Add this walk can find; what it has is in tree-picker.txt")
            picture("picker-without-add")
            writeTree("picker")
            closePicker()
            return 0
        }
        add.tap()
        return taken
    }

    private func closePicker() {
        if let cancel = findApple(Apple.cancel) { cancel.tap() }
        rest(1)
    }

    // MARK: - Notes and the Vault page

    func makeNote(_ title: String, _ words: String) -> Bool {
        guard openTab(L.notes), tap(L.newNote), type(title, into: L.noteTitle), type(words, into: L.noteText) else { return false }
        return tap(L.saveAndClose)
    }

    func openVault() -> Bool {
        guard tap(L.vault) else { return false }
        return titled(L.vault)
    }

    /// The X of the Vault page, which is Apple's own button.
    func closeVault() {
        if let x = findApple(Apple.closeSheet) { x.tap() } else { fault("the Vault page has no X this walk can find") }
        rest(0.6)
    }

    /// Opens [row] of a page, looks at what it opens, and comes back.
    func visit(_ row: String, _ name: String, title: String, buttons: [String] = [], inside: () -> Void = {}) {
        guard tap(row, starts: true, scroll: true) else { return }
        look(name, title: title, buttons: buttons)
        inside()
        goBack()
    }

    /// The rest of a long page, and back to its top. Only on a page opened from the Vault list: that one stays when swiped.
    func lookFurther(_ name: String) {
        guard alive() else { return }
        app.swipeUp()
        rest(0.4)
        look(name)
        toTop()
    }
}
