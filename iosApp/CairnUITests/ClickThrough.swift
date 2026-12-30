import XCTest

/*
 * The click-through of the iPhone app, for a simulator (codemagic.yaml, "iOS app (unsigned)", input "clicks"). One test
 * for each area, in the order of their names; each starts the app anew and makes what it needs, so one that fails takes no
 * other with it. Left for a real iPhone, since a simulator can't show them: a camera's picture, Face ID, a real backup, and
 * what Smart Search makes of the photos (its models are never downloaded here).
 *
 * It uses a throwaway vault. It never reads the 12 words, and takes no picture while they can be on the screen.
 */
final class ClickThrough: XCTestCase {
    @MainActor
    func test01FirstRun() throws {
        let walk = try Walk(self, "first-run")
        // Apple's largest text first, while the welcome is still there to see.
        if walk.start(largest: true) == .welcome {
            walk.look("welcome-largest-text", buttons: [L.goOn, L.skip, L.haveBackup])
            walk.tap(L.skip)
            walk.look("choose-pin-largest-text", title: L.choosePin)
        }
        guard walk.start() == .welcome else {
            walk.fault("the app did not start with its welcome")
            return walk.end()
        }
        let titles = [L.welcome1, L.welcome2, L.welcome3, L.welcome4, L.welcome5, L.welcome6]
        for (i, title) in titles.enumerated() {
            let last = i == titles.count - 1
            var buttons = [last ? L.createVault : L.goOn]
            if !last { buttons.append(L.skip) }
            if i == 0 { buttons.append(L.haveBackup) }
            if i == 1 { buttons.append(L.how) }
            walk.look("welcome-\(i + 1)", title: title, buttons: buttons)
            if i == 0, walk.tap(L.haveBackup) {
                walk.look("restore", title: L.restoreTitle, buttons: [L.cancel])
                walk.tap(L.cancel)
                walk.rest(0.6)
            }
            if i == 1, walk.tap(L.how) {
                walk.look("how-it-works", title: L.how, buttons: [L.close])
                walk.tap(L.close)
                walk.rest(0.6)
            }
            walk.tap(last ? L.createVault : L.goOn)
        }
        if walk.makePin(pictures: true), walk.passWords(), walk.arrive() {
            walk.look("photos-empty", title: L.photos, buttons: [L.importPhotos, L.camera, L.vault, L.more, L.lock])
            if !walk.app.staticTexts[L.emptyVault].exists { walk.fault("a new vault does not say \"\(L.emptyVault)\"") }
        }
        walk.end()
    }

    @MainActor
    func test02AddPhotos() throws {
        let walk = try Walk(self, "add-photos")
        if walk.home(), walk.needPhotos(pictures: true) {
            if walk.tileDownThePage(video: true) == nil { walk.fault("the video is not in the grid") }
        }
        walk.end()
    }

    @MainActor
    func test03Photos() throws {
        let walk = try Walk(self, "photos")
        guard walk.home() else { return walk.end() }
        let hasPhotos = walk.needPhotos()
        walk.look("photos", title: L.photos, buttons: [L.importPhotos, L.camera, L.vault, L.more, L.lock])
        if walk.tapIfThere(L.getStarted, starts: true) {
            walk.look("get-started", title: L.getStarted, buttons: [L.close])
            walk.tap(L.close)
        } else {
            walk.note("no Get Started card")
        }
        // A made-up photo is a year old to the day.
        if walk.tapIfThere(L.memory, starts: true) {
            walk.tapIfThere(L.pause)
            walk.look("memory", buttons: [L.play, L.close], audit: false)
            walk.tap(L.close)
        } else {
            walk.note("no memory card (it comes with the Memories screen, and needs the photos)")
        }
        if walk.tap(L.more) {
            var rows = [L.select, L.zoomIn, L.zoomOut, L.sort, L.show, L.newAlbum, L.recentlyDeleted]
            if !hasPhotos { rows = [L.select, L.newAlbum, L.recentlyDeleted] }
            walk.look("photos-menu", buttons: rows, audit: false)
            if walk.tapIfThere(L.dates, starts: true) {
                walk.look("dates", title: L.dates, buttons: [L.cancel])
                walk.tap(L.cancel)
            } else {
                walk.leaveQuestion()
            }
        }
        if hasPhotos { select(walk) }
        album(walk)
        if walk.tap(L.camera) {
            walk.allowIfAsked()
            walk.look("camera", buttons: [L.close], audit: false)
            if walk.tapIfThere(L.cameraSettings) {
                walk.look("camera-settings", audit: false)
                walk.tapAside()
            }
            walk.tap(L.close)
        }
        walk.end()
    }

    @MainActor
    private func select(_ walk: Walk) {
        guard walk.tap(L.more), walk.tap(L.select) else { return }
        walk.look("select", title: L.selectItems, buttons: [L.selectAll, L.done])
        if let tile = walk.tile() {
            tile.tap()
            walk.look("one-selected", title: L.oneSelected, buttons: [L.selectNone, L.done, L.share, L.favourite, L.addToAlbum, L.delete])
            if walk.tap(L.addToAlbum) {
                walk.look("add-to-album", title: L.addToAlbum, buttons: [L.cancel])
                walk.tap(L.cancel)
            }
            if walk.tap(L.delete) {
                walk.look("delete-question", audit: false)
                walk.leaveQuestion()
            }
        }
        walk.tap(L.done)
    }

    @MainActor
    private func album(_ walk: Walk) {
        guard walk.tap(L.more), walk.tap(L.newAlbum) else { return }
        walk.look("new-album", buttons: [L.create, L.cancel], audit: false)
        guard walk.type("Weekend", into: L.albumName) else { return walk.leaveQuestion() }
        walk.answer(L.create)
        walk.rest(1)
        guard walk.tap("Weekend", starts: true) else { return }
        walk.look("album", title: "Weekend", buttons: [L.more, L.lock])
        if !walk.app.staticTexts[L.emptyAlbum].exists { walk.fault("a new album does not say \"\(L.emptyAlbum)\"") }
        walk.goBack()
    }

    @MainActor
    func test04OnePhoto() throws {
        let walk = try Walk(self, "viewer")
        guard walk.home(), walk.needPhotos(), let tile = walk.tileDownThePage() else { return walk.end() }
        tile.tap()
        walk.look("photo", buttons: [L.back, L.lock, L.share, L.favourite, L.info, L.edit, L.delete, L.more])
        if walk.tap(L.info) {
            walk.look("info", title: L.info, buttons: [L.done])
            walk.tap(L.done)
            walk.rest(0.6)
        }
        if walk.tap(L.favourite) {
            if walk.wait(L.unfavourite) == nil { walk.fault("the heart did not change") }
            walk.tapIfThere(L.unfavourite)
        }
        if walk.tap(L.share) {
            walk.look("share-question", audit: false)
            if !walk.app.staticTexts[L.shareOne].exists { walk.note("the question \"\(L.shareOne)\" was not found") }
            walk.leaveQuestion()
        }
        if walk.tap(L.edit) { edit(walk) }
        if walk.tap(L.more) {
            walk.look("photo-menu", buttons: [L.saveToDevice, L.slideshow, L.autoDelete], audit: false)
            if walk.tap(L.slideshow) {
                walk.rest(1.5)
                walk.picture("slideshow")
                walk.tapAside()
                walk.rest(0.8)
            }
        }
        // It goes to Recently Deleted, where the next page finds it.
        if walk.tap(L.delete) {
            walk.look("delete-question", audit: false)
            if walk.answer(L.delete), walk.wait(L.undo, seconds: 4) == nil { walk.fault("no Undo after deleting") }
        }
        walk.tap(L.back)
        walk.rest(1)
        if let video = walk.tileDownThePage(video: true) {
            video.tap()
            walk.rest(1)
            walk.look("video", buttons: [L.back, L.lock, L.share], audit: false)
            walk.tapIfThere(L.play)
            walk.rest(1.5)
            walk.picture("video-playing")
            if walk.find(L.back) == nil { walk.app.tap() }
            walk.tap(L.back)
            walk.rest(1)
        }
        if walk.tap(L.more), walk.tap(L.recentlyDeleted, starts: true) {
            walk.look("recently-deleted", title: L.recentlyDeleted, buttons: [L.select])
            if walk.tile() == nil { walk.fault("the deleted photo is not in Recently Deleted") }
        }
        walk.end()
    }

    @MainActor
    private func edit(_ walk: Walk) {
        walk.look("edit", title: L.edit, buttons: [L.cancel, L.save, L.rotate, L.reset], audit: false)
        walk.tap(L.rotate)
        if walk.tapIfThere(L.cover) {
            walk.look("edit-cover", buttons: [L.done], audit: false)
            walk.tap(L.done)
        } else {
            walk.note("no Cover tool (it comes with the viewer's piece)")
        }
        walk.tap(L.cancel)
        if walk.wait(L.discard) != nil {
            walk.look("edit-discard-question", audit: false)
            walk.answer(L.discard)
        } else {
            walk.fault("leaving a changed photo asks nothing")
        }
        walk.rest(0.8)
    }

    @MainActor
    func test05Audio() throws {
        let walk = try Walk(self, "audio")
        guard walk.home(), walk.openTab(L.audio) else { return walk.end() }
        walk.look("audio-empty", title: L.audio, buttons: [L.record, L.addSounds, L.vault, L.more, L.lock])
        if !walk.app.staticTexts[L.noRecordings].exists { walk.fault("\"\(L.noRecordings)\" is missing") }
        guard walk.tap(L.record) else { return walk.end() }
        walk.allowIfAsked()
        guard walk.wait(L.stopAndSave, seconds: 10) != nil else {
            walk.look("recorder-not-recording", title: L.newRecording, buttons: [L.close])
            walk.note("no recording started: a build Mac may have no microphone")
            walk.tapIfThere(L.close)
            return walk.end()
        }
        walk.look("recorder", title: L.newRecording, buttons: [L.stopAndSave, L.pause, L.favourite])
        walk.type("Click sound\n", into: L.name)
        walk.tap(L.stopAndSave)
        walk.rest(1.5)
        walk.look("audio", title: L.audio, buttons: ["Click sound", L.record])
        if walk.tap("Click sound", starts: true) {
            walk.look("recording-open", title: L.audio, buttons: [L.addNote])
        }
        walk.end()
    }

    @MainActor
    func test06Files() throws {
        let walk = try Walk(self, "files")
        guard walk.home(), walk.openTab(L.files) else { return walk.end() }
        walk.look("files", title: L.files, buttons: [L.docScan, L.addFiles, L.vault, L.more, L.lock])
        if walk.tap(L.more) {
            walk.look("files-menu", buttons: [L.sort, L.newFolder, L.recentlyDeleted], audit: false)
            if walk.tap(L.newFolder) {
                walk.look("new-folder", buttons: [L.create, L.cancel], audit: false)
                if walk.type("Papers", into: L.folderName) {
                    walk.answer(L.create)
                    walk.rest(1)
                    walk.visit("Papers", "folder", title: "Papers", buttons: [L.more, L.lock])
                } else {
                    walk.leaveQuestion()
                }
            }
        }
        if walk.tap(L.docScan) {
            walk.allowIfAsked()
            walk.look("doc-scan", buttons: [L.close], audit: false)
            walk.tap(L.close)
        }
        walk.end()
    }

    @MainActor
    func test07Notes() throws {
        let walk = try Walk(self, "notes")
        guard walk.home(), walk.openTab(L.notes) else { return walk.end() }
        walk.look("notes-empty", title: L.notes, buttons: [L.newNote, L.newChecklist, L.journal, L.vault, L.more, L.lock])
        if !walk.app.staticTexts[L.noNotes].exists { walk.note("\"\(L.noNotes)\" is missing (or there is a note already)") }
        if walk.tap(L.newNote) {
            walk.type("Garden plan", into: L.noteTitle)
            walk.type("Beans along the fence", into: L.noteText)
            walk.look("note", buttons: [L.saveAndClose, L.attach, L.more])
            walk.tap(L.saveAndClose)
            walk.rest(1)
        }
        if walk.tap(L.newChecklist) {
            walk.type("Packing", into: L.noteTitle)
            walk.tapIfThere(L.addItem)
            walk.type("Torch", into: L.item)
            walk.look("checklist", buttons: [L.saveAndClose, L.attach, L.more])
            walk.tap(L.saveAndClose)
            walk.rest(1)
        }
        walk.look("notes", title: L.notes, buttons: ["Garden plan", "Packing", L.newNote])
        if walk.tap(L.journal) {
            walk.look("journal", title: L.journal, buttons: [L.today])
            if walk.tap(L.today) {
                walk.type("Rain all day", into: L.noteText)
                walk.look("journal-entry", buttons: [L.saveAndClose])
                walk.tap(L.saveAndClose)
                walk.rest(1)
                walk.look("journal-with-entry", title: L.journal)
            }
        }
        walk.end()
    }

    @MainActor
    func test08Search() throws {
        let walk = try Walk(self, "search")
        guard walk.home(), walk.makeNote("Quince jam", "Two jars") else { return walk.end() }
        walk.rest(1)
        guard walk.openTab(L.search) else { return walk.end() }
        walk.look("search", title: L.search)
        let field = walk.app.searchFields.firstMatch
        guard field.waitForExistence(timeout: 5) else {
            walk.fault("there is no search field")
            return walk.end()
        }
        if walk.type("Quince", in: field) {
            walk.rest(1.5)
            walk.look("search-found")
            if walk.find("Quince jam", starts: true) == nil { walk.fault("the note is not found") }
            field.typeText("zzqx")
            walk.rest(1.5)
            walk.look("search-nothing", title: L.nothingMatches)
        }
        walk.end()
    }

    @MainActor
    func test09Vault() throws {
        let walk = try Walk(self, "vault")
        guard walk.home(), walk.openVault() else { return walk.end() }
        walk.look("vault", title: L.vault, buttons: [L.backup, L.lockPage, L.privacy])
        walk.visit(L.backup, "backup", title: L.backup) {
            walk.lookFurther("backup-2")
            walk.visit(L.howBackupsWork, "how-backups-work", title: L.howBackupsWork)
        }
        walk.visit(L.lockPage, "unlock-and-lock", title: L.lockPage) {
            if walk.tap(L.changePin, starts: true) {
                // Asks for the PIN there is; nothing is changed.
                walk.look("change-pin", buttons: [L.back, "1"])
                walk.tap(L.back)
                walk.rest(0.6)
            }
            walk.lookFurther("unlock-and-lock-2")
        }
        walk.visit(L.privacy, "decoy-and-duress", title: L.privacy, buttons: [L.decoyRow])
        walk.visit(L.storage, "storage", title: L.storage) {
            if walk.tapIfThere(L.findDuplicates, scroll: true) {
                if walk.wait(L.checkAgainDuplicates, seconds: 25) == nil { walk.fault("the search for duplicates does not end") }
                walk.look("duplicates")
            } else {
                walk.fault("\"\(L.findDuplicates)\" is not there")
            }
            if walk.tapIfThere(L.findSimilar, scroll: true) {
                walk.rest(8)
                walk.look("similar-photos")
            }
            walk.toTop()
            walk.lookFurther("storage-2")
        }
        walk.end()
    }

    @MainActor
    func test10VaultMore() throws {
        let walk = try Walk(self, "vault-more")
        guard walk.home(), walk.openVault() else { return walk.end() }
        smart(walk)
        walk.visit(L.recentlyDeleted, "recently-deleted", title: L.recentlyDeleted)
        walk.visit(L.history, "unlock-history", title: L.history)
        walk.visit(L.about, "about-security", title: L.about) { walk.lookFurther("about-security-2") }
        walk.visit(L.help, "help", title: L.help) {
            if walk.tap(L.policy, starts: true) {
                walk.look("privacy-policy", title: L.policy, buttons: [L.done])
                walk.tap(L.done)
                walk.rest(0.6)
            }
            if walk.tap(L.licences, starts: true) {
                walk.look("licences", title: L.licences, buttons: [L.done])
                walk.tap(L.done)
                walk.rest(0.6)
            }
        }
        walk.closeVault()
        if walk.tabButton(L.photos) == nil { walk.fault("the tabs did not come back when the Vault page closed") }
        walk.end()
    }

    /// Smart Search's pages, all off. "Turn On" is never tapped: it would download the models.
    @MainActor
    private func smart(_ walk: Walk) {
        guard walk.tap(L.smart, starts: true, scroll: true) else { return }
        walk.look("smart-intro", title: L.smartIntro, buttons: [L.smartChoose])
        if walk.tap(L.smartChoose, scroll: true) {
            walk.look("smart", title: L.smart)
            walk.lookFurther("smart-2")
            for (row, name) in [(L.categories, "smart-categories"), (L.people, "smart-people"), (L.smartWhere, "smart-where"),
                                (L.smartDownloads, "smart-downloads"), (L.smartFound, "smart-found")] {
                if walk.tapIfThere(row, starts: true, scroll: true) {
                    walk.look(name, title: row)
                    walk.goBack()
                } else {
                    walk.note("no row \"\(row)\" while everything is off")
                }
                walk.toTop()
            }
        }
        // One step or two, as the page was opened.
        // By the title: on the smallest iPhone the list's rows may all be further down, and one step too many closes the page.
        for _ in 0..<3 where !walk.app.navigationBars[L.vault].waitForExistence(timeout: 1) { walk.goBack() }
    }

    @MainActor
    func test11Lock() throws {
        let walk = try Walk(self, "lock")
        guard walk.home() else { return walk.end() }
        if walk.tap(L.lock) {
            walk.look("unlock", buttons: ["1", "5", "0", L.forgotPin, L.usePattern])
            if walk.tap(L.usePattern) {
                walk.look("unlock-pattern", buttons: [L.usePin])
                walk.tap(L.usePin)
            }
            if walk.tap(L.forgotPin) {
                // The page to type the words on: empty, and left so.
                walk.look("forgot-pin", title: L.resetTitle, buttons: [L.cancel])
                walk.tap(L.cancel)
            }
            if walk.unlock() { walk.look("after-unlock", title: L.photos, buttons: [L.lock]) }
        }
        XCUIDevice.shared.press(.home)
        walk.rest(2)
        walk.app.activate()
        walk.rest(1)
        if walk.wait(L.forgotPin, seconds: 8) == nil { walk.fault("the vault is not locked after a visit to the home screen") }
        walk.look("back-from-home-screen", buttons: [L.forgotPin])
        walk.end()
    }

    @MainActor
    func test12LightAndDark() throws {
        let walk = try Walk(self, "looks")
        guard walk.home() else { return walk.end() }
        for (look, name) in [(XCUIDevice.Appearance.light, "light"), (XCUIDevice.Appearance.dark, "dark")] {
            XCUIDevice.shared.appearance = look
            walk.rest(1)
            for tab in [L.photos, L.audio, L.files, L.notes] where walk.openTab(tab) {
                walk.look("\(tab.lowercased())-\(name)", title: tab)
            }
            if name == "dark", walk.openVault() {
                walk.look("vault-dark", title: L.vault)
                walk.closeVault()
            }
        }
        XCUIDevice.shared.appearance = .light
        walk.end()
    }

    @MainActor
    func test13LargestText() throws {
        let walk = try Walk(self, "largest-text")
        guard walk.home(largest: true) else { return walk.end() }
        for tab in [L.photos, L.audio, L.files, L.notes] where walk.openTab(tab) {
            walk.look(tab.lowercased(), title: tab, buttons: [L.vault, L.lock])
        }
        if walk.openVault() {
            walk.look("vault", title: L.vault)
            walk.visit(L.backup, "backup", title: L.backup) { walk.lookFurther("backup-2") }
            walk.visit(L.lockPage, "unlock-and-lock", title: L.lockPage)
            walk.visit(L.storage, "storage", title: L.storage)
            walk.closeVault()
        }
        if walk.openTab(L.photos), let tile = walk.tileDownThePage() {
            tile.tap()
            walk.look("photo", buttons: [L.back, L.share, L.info, L.delete])
        }
        walk.end()
    }

    /// Last, since the vault has a decoy from here on. The duress PIN is only read about, never set.
    @MainActor
    func test14Decoy() throws {
        let walk = try Walk(self, "decoy")
        guard walk.home(), walk.makeNote("Walnut secret", "Only in the main vault") else { return walk.end() }
        walk.rest(1)
        walk.needPhotos()
        guard walk.openVault(), walk.tap(L.privacy, starts: true, scroll: true), walk.tap(L.decoyRow, starts: true) else { return walk.end() }
        if walk.wait(L.decoyBegin, seconds: 5) != nil {
            guard makeDecoy(walk) else { return walk.end() }
        } else {
            walk.note("there is a decoy already")
            walk.look("decoy-is-on", title: L.decoyRow)
            walk.goBack()
            walk.goBack()
            walk.closeVault()
            guard walk.tap(L.lock) else { return walk.end() }
        }
        guard walk.unlock(Secret.decoyPin) else { return walk.end() }
        lookAround(walk)
        // And the main vault is as it was.
        // Started again, which locks it: Search was open last, and its keyboard may hide the Lock button.
        guard walk.home() else { return walk.end() }
        if walk.tileDownThePage() == nil { walk.fault("the main vault's photos are gone after a visit to the decoy") }
        if walk.openVault() {
            walk.visit(L.privacy, "decoy-and-duress", title: L.privacy, buttons: [L.decoyRow, L.duressRow]) {
                walk.visit(L.decoyRow, "decoy-is-on", title: L.decoyRow)
                if !walk.over, walk.tap(L.duressRow, starts: true) {
                    walk.look("duress-explained", title: L.duressIntro, buttons: [L.back])
                    walk.tap(L.back)
                    walk.rest(0.6)
                }
            }
        }
        walk.end()
    }

    @MainActor
    private func makeDecoy(_ walk: Walk) -> Bool {
        walk.look("decoy-explained", title: L.decoyTitle, buttons: [L.decoyBegin, L.back])
        guard walk.tap(L.decoyBegin) else { return false }
        if walk.titled(L.decoyKind, seconds: 2) {
            walk.look("decoy-kind", title: L.decoyKind, buttons: [L.kindPin, L.back])
            walk.tap(L.kindPin)
        }
        guard walk.makePin(Secret.decoyPin, title: L.decoyPin, pictures: true), walk.passWords() else { return false }
        guard walk.titled(L.decoyReady, seconds: 40) else {
            walk.fault("\"\(L.decoyReady)\" did not come")
            return false
        }
        walk.look("decoy-ready", title: L.decoyReady, buttons: [L.done, L.openDecoy])
        return walk.tap(L.openDecoy)
    }

    /// The decoy: nothing of the main vault in any tab, in the search or in Recently Deleted.
    @MainActor
    private func lookAround(_ walk: Walk) {
        walk.look("decoy-photos", title: L.photos, buttons: [L.importPhotos, L.camera])
        if walk.tile() != nil || walk.tile(video: true) != nil { walk.fault("THE DECOY SHOWS A PHOTO OR VIDEO") }
        if !walk.app.staticTexts[L.emptyVault].exists { walk.fault("the decoy does not say \"\(L.emptyVault)\"") }
        walk.openTab(L.audio)
        walk.look("decoy-audio", title: L.audio)
        if !walk.app.staticTexts[L.noRecordings].exists { walk.fault("the decoy does not say \"\(L.noRecordings)\"") }
        walk.openTab(L.files)
        walk.look("decoy-files", title: L.files)
        if walk.find("Papers", starts: true) != nil { walk.fault("THE DECOY SHOWS A FOLDER OF THE MAIN VAULT") }
        walk.openTab(L.notes)
        walk.look("decoy-notes", title: L.notes)
        if !walk.app.staticTexts[L.noNotes].exists { walk.fault("the decoy does not say \"\(L.noNotes)\"") }
        if walk.find("Walnut secret", starts: true) != nil { walk.fault("THE DECOY SHOWS A NOTE OF THE MAIN VAULT") }
        if walk.openVault() {
            walk.look("decoy-vault", title: L.vault)
            walk.visit(L.storage, "decoy-storage", title: L.storage)
            walk.visit(L.recentlyDeleted, "decoy-recently-deleted", title: L.recentlyDeleted) {
                if walk.tile() != nil || walk.tile(video: true) != nil { walk.fault("THE DECOY SHOWS A DELETED PHOTO OR VIDEO") }
            }
            walk.closeVault()
        }
        if walk.openTab(L.search) {
            let field = walk.app.searchFields.firstMatch
            if field.waitForExistence(timeout: 5), walk.type("Walnut", in: field) {
                walk.rest(1.5)
                walk.look("decoy-search", title: L.nothingMatches)
                if walk.find("Walnut secret", starts: true) != nil { walk.fault("THE DECOY FINDS A NOTE OF THE MAIN VAULT") }
            }
        }
    }
}
