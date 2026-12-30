package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P33.22, items 7 to 10 on iPhone, read as text (Swift and `iosMain` do not run here): the words pages' one button, the
 * first camera, the proof, and Get Started's bridge.
 */
class IosFirstShotSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    private fun code(path: String): String =
        root.resolve(path).readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
            .lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }

    private fun swift(name: String) = code("iosApp/Cairn/$name")
    private fun ios(name: String) = code("shared/src/iosMain/kotlin/com/cairnlabs/core/$name")
    private fun shared(name: String) = code("shared/src/commonMain/kotlin/com/cairnlabs/core/$name")

    // ---- Item 7: the words ----

    @Test
    fun oneButtonShowsTheWordsAndThenSaysTheyAreWrittenDown() {
        val words = swift("Screens/Words.swift")
        val pages = swift("Vault/SecretPages.swift")
        val button = words.substringAfter("struct ShowOrWroteDownButton").substringBefore("struct WordColumns")
        assertTrue("let ready = settled == shown && !busy" in button)
        assertTrue(".disabled(!ready)" in button && "guard ready else { return }" in button)
        assertTrue(".task(id: shown)" in button && "WORDS_WAIT_MS" in button, "700 ms after it comes up, and again after it changes")
        assertTrue("if !Task.isCancelled { settled = shown }" in button)
        for (page in listOf(words.substringBefore("struct ShowOrWroteDownButton"), pages.substringAfter("struct KeepWordsPage"))) {
            assertTrue("ShowOrWroteDownButton(shown: shown" in page && "cat: CatMood.careful" in page)
        }
        assertFalse("RecoveryWordsText.shared.WROTE_DOWN" in words + pages || "RecoveryWordsText.shared.SHOW" in words + pages)
    }

    @Test
    fun nothingLiesOverTheWordsAndHiddenTheySayNothing() {
        val columns = swift("Screens/Words.swift").substringAfter("struct WordColumns").substringBefore("struct KeepSheet")
        assertFalse("Button(" in columns || "onShow" in columns || "ZStack" in columns)
        assertTrue("Text(shown ? (word(i) ?? \"\") : \" \")" in columns, "a hidden word is not even read")
        assertTrue(".accessibilityElement(children: .ignore)" in columns.substringAfter("} else {").substringBefore("private var columns"))
        assertTrue("WORDS_HIDDEN" in columns)
        assertTrue("frame(width: 64, height: 10)" in columns, "one length for all twelve")
    }

    @Test
    fun theSmallCatOnlyWhereThePageStillFits() {
        val pages = swift("Screens/Pages.swift")
        assertTrue("if let cat, !textSize.isAccessibilitySize {" in pages)
        val fits = pages.substringAfter("ViewThatFits(in: .vertical) {").substringBefore("}")
        assertEquals(listOf("withCat(cat)", "scrolling"), fits.lines().map { it.trim() }.filter { it.isNotEmpty() })
        assertTrue("frame(width: 64, height: 64)" in pages && ".allowsHitTesting(false)" in pages)
        assertTrue(".accessibilityHidden(true)" in swift("MoodCat.swift"))
    }

    /** Owner, 2026-12-24: a page before a restore never promises that the words bring everything back. */
    @Test
    fun noPagePromisesThatTheWordsBringEverythingBack() {
        val all = root.resolve("iosApp/Cairn").walkTopDown().filter { it.extension == "swift" }.joinToString("\n") { it.readText() }
        for (gone in listOf("SpareKeyText.shared.body(", "WELCOME_3", "VaultGroup.backup.intro", "bring everything back", "bring it all back")) {
            assertFalse(gone in all, gone)
        }
        assertTrue("IphoneFirstRunWords.shared.wordsBody(secretName: secretName)" in all)
    }

    // ---- Items 8 and 9: the first photo and the proof ----

    @Test
    fun theFirstCamerasMessageAndSkipLieInThePicture() {
        val camera = swift("Camera/CameraScreen.swift")
        val lines = camera.substringAfter("private func lines(").substringBefore("private func zooms(")
        assertTrue("if camera.firstCamera { firstShot(camera) }" in lines)
        assertTrue("CAMERA_TITLE" in lines && "CAMERA_LINE" in lines)
        assertTrue("Button { camera.leave() }" in lines && "frame(minHeight: 44)" in lines, "Skip leaves as the X does")
        assertEquals(2, Regex("allowsHitTesting\\(false\\)").findAll(lines).count(), "a touch still sets the focus under the words")
        assertFalse("firstCamera" in camera.substringAfter("private func top(").substringBefore("private func finder("), "no button of the camera moves")
    }

    @Test
    fun onlyTheProofFollowsAndTheSwitchIsNotEmber() {
        val app = shared("VaultApp.kt").substringAfter("internal fun startPagesAfter(").substringBefore("internal fun firstShot(")
        val iphone = app.lines().single { "startPagesElsewhere" in it }
        assertTrue("if (host.incoming.waiting) null" in iphone && "proofAlone(firstShot(it, end), end)" in iphone)
        assertTrue(app.indexOf("startPagesElsewhere") < app.indexOf("if (!host.emberUi"), "before the shortcut and the price are thought of")
        val host = ios("IosAppHost.kt")
        assertTrue("override val startPagesElsewhere: Boolean get() = true" in host)
        assertFalse("override val emberUi" in host, "Ember stays off on iPhone")
        assertFalse("startPagesElsewhere" in code("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt"))
    }

    @Test
    fun theProofGoesWithTheLockAndItsPictureWithIt() {
        val gallery = ios("session/IosGallery.kt")
        assertTrue("nav.home.start?.step" in gallery.substringAfter("fun watched()").substringBefore("return null"), "a lock is seen in the same frame")
        val due = gallery.substringAfter("val proof: IosProof?").substringBefore("val cameraShown")
        assertTrue("nav.screen == AppScreen.HOME" in due && "proofMade = null" in due, "no locked vault stays reachable")
        val app = swift("Screens/AppRoot.swift")
        assertTrue("if let proof = app.gallery.proof {" in app && "} else if app.gallery.photosShown {" in app)
        assertTrue("proof" in app.substringAfter("var screenKey").substringBefore("var composeCovered"))
        val page = swift("Screens/ProofPage.swift")
        assertTrue(".onDisappear { loader.stop() }" in page)
        assertTrue("screenshotNote" in page, "rule 4: the note after a screenshot")
        assertTrue("MoodCat(mood: CatMood.saved)" in page && "if !textSize.isAccessibilitySize" in page)
        for (banned in listOf("FileManager", "write(to", "PHPhotoLibrary", "UIImageWriteToSavedPhotosAlbum")) assertFalse(banned in page, banned)
        val picture = ios("IosAppHost.kt").substringAfter("internal fun swiftPictureOf(").substringBefore("internal fun newSwiftViewer(")
        assertTrue("gone || vault.isLocked" in picture)
        for (closed in listOf("lease?.close()", "photos.close()", "thumbnails.close()")) assertTrue(closed in picture, closed)
    }

    /** Doc Scan's "+" can take photos from Apple's Photos, which still has them. */
    @Test
    fun theProofNeverSaysNoneInPhotosAboutAPickedPhoto() {
        val host = ios("IosAppHost.kt")
        assertTrue("scanUsedPhotos = false" in host.substringAfter("override fun newScan(").substringBefore("private val scanGallery"))
        assertTrue("scanUsedPhotos = true" in host.substringAfter("private val scanGallery").substringBefore("override fun read("))
        assertTrue("val inPhotos: String? = if (host.scanUsedPhotos) null else IphoneFirstRunWords.IN_PHOTOS" in ios("session/IosProof.kt"))
        assertTrue("if let inPhotos = proof.inPhotos {" in swift("Screens/ProofPage.swift"))
    }

    // ---- Item 10: Get Started's model ----

    @Test
    fun getStartedIsRealAndItsFileGoesWithTheVault() {
        val host = ios("IosAppHost.kt")
        assertTrue("GuideStore(files), io = worker, tasks = com.cairnlabs.core.guide.IphoneGuideWords.TASKS" in host)
        assertTrue("guide.forget()" in host.substringAfter("AutoWipe {").substringBefore("private fun disarmWipe"))
        assertTrue("host.guide?.reset()" in shared("AppNav.kt"), "a new vault starts it afresh")
        val backups = ios("backup/auto/IosBackups.kt").substringAfter("fun folderOn(").substringBefore("fun trouble(")
        assertTrue("== SetStatus.OWNED" in backups, "another vault's backup is not told")
        assertTrue("autoBackupOn = { backups.folderOn(vault) }" in host.substringAfter("internal fun newSwiftGallery("))
    }

    @Test
    fun getStartedsButtonsReachTheirPlaces() {
        val guide = ios("session/IosGuide.kt")
        for (place in listOf("home.askForWords()", "CameraAsk(null))", "CameraAsk(null, scan = true)", "home.openGroup(VaultGroup.BACKUP)")) assertTrue(place in guide, place)
        val gallery = ios("session/IosGallery.kt")
        assertTrue("guide.watched()" in gallery && "guide.close()" in gallery && "nav.home.wordsAsked" in gallery)
        assertTrue("asksForWordsPage: gallery.asksForWordsPage" in swift("Photos/PhotosHome.swift"))
        val vault = swift("Vault/VaultScreen.swift").substringAfter(".onChange(of: asksForWordsPage, initial: true)").substringBefore("// A page")
        assertTrue("path = [.words]" in vault && "gallery.groupOpened()" in vault)
    }
}
