package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P33.10b: video, Share, Save to Device, Edit, Slideshow, Auto-delete and drag to select on iPhone, read as text (Swift
 * cannot be compiled on a PC).
 * - A video plays from memory through the player's resource loader, never from a decrypted file (rule 6 on iPhone).
 * - A picked video's file sits only in `capture/` (complete protection) and is deleted once sealed; nothing in the app
 *   deletes or changes an original in Photos (Owner, 2026-12-22: "original copy should not be deleted without user
 *   consent").
 * - Share opens Apple's share sheet under the share-sheet grace; a lock closes it and the export picker.
 * - The app links the frameworks the Kotlin code now calls.
 */
class IosPhotos10bSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val photos = root.resolve("iosApp/Cairn/Photos")
    private val iosMain = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core")

    private fun code(file: File): String {
        val noBlock = file.readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private fun swift(name: String) = code(photos.resolve(name))

    private fun kotlin(path: String) = code(iosMain.resolve(path))

    @Test
    fun aVideoPlaysFromMemory() {
        val page = swift("VideoPage.swift")
        assertTrue("resourceLoader.setDelegate(loader, queue: loader.queue)" in page)
        assertTrue("video.read(offset: offset, count: count)" in page)
        assertTrue("allowsExternalPlayback = false" in page, "AirPlay is off")
        for (banned in listOf("fileURLWithPath", "URL(fileURLWithPath", "FileManager", "write(to:", "AVPlayer(url:")) {
            assertFalse(banned in page, banned)
        }
        val video = kotlin("session/IosVideo.kt")
        assertTrue("\"cairn-video://" in iosMain.resolve("session/IosVideo.kt").readText(), "the player's URL is the app's own scheme")
        assertTrue("DecryptingReader(vault.openItem(item.id))" in video)
        assertTrue("VaultCrypto.wipe(buffer)" in video)
        assertFalse("openWrite" in video)
    }

    @Test
    fun aVideoPageGivesBackTheScreenAndTheLock() {
        val page = swift("VideoPage.swift")
        assertTrue("video.playing(on: now)" in page)
        assertTrue(".onDisappear { shut() }" in page)
        assertTrue("video.close()" in page)
        val video = kotlin("session/IosVideo.kt")
        assertTrue("keepScreenOn(false)" in video)
    }

    @Test
    fun aPickedVideoLivesOnlyInCaptureUntilSealed() {
        val picked = kotlin("imports/IosPickedVideo.kt")
        assertTrue("VaultPaths.CAPTURE" in picked)
        assertTrue("NSFileProtectionComplete" in picked)
        assertTrue("files.delete(p)" in picked, "wipe deletes the copy")
        val pickers = kotlin("imports/IosPickers.kt")
        assertTrue("PHPickerFilter.videosFilter" in pickers)
        val importer = pickers.substringAfter("if (IosPickedVideo.isVideo(provider)) {").substringBefore("return autoreleasepool {\n            val source = IosPickedPhoto")
        assertTrue("source.wipe()" in importer.substringAfter("finally {"), "sealed or not, the copy goes")
    }

    @Test
    fun noOriginalInPhotosIsEverDeleted() {
        val swiftFiles = root.resolve("iosApp").walkTopDown().filter { it.extension == "swift" }.toList()
        val kotlinFiles = iosMain.walkTopDown().filter { it.extension == "kt" }.toList()
        for (file in swiftFiles + kotlinFiles) {
            val text = code(file)
            for (banned in listOf("PHAssetChangeRequest", "deleteAssets", "PHPhotoLibrary", "performChanges")) {
                assertFalse(banned in text, "${file.name}: $banned")
            }
        }
    }

    @Test
    fun shareUsesTheGraceAndALockClosesIt() {
        val host = kotlin("IosAppHost.kt")
        assertTrue("lock.beginGrace(com.cairnlabs.core.session.GraceKind.SHARE_SHEET)" in host)
        val lockBlock = host.substringAfter("lock.manager.addLockListener {").substringBefore("\n    }")
        assertTrue("shareSheet?.close()" in lockBlock)
        assertTrue("exportPicker.close()" in lockBlock)
        val sheet = kotlin("share/IosShareSheet.kt")
        assertTrue(Regex("token\\?\\.release\\(\\)").findAll(sheet).count() >= 2, "the grace ends with the sheet and at a lock")
        assertTrue("asCopy = true" in sheet, "Save to Device hands Files a copy")
        val flow = swift("ShareFlow.swift")
        assertTrue("W.SHARE_AS_STORED" in flow && "W.SHARE_KEEPS_COPY" in flow, "the question says what leaves")
    }

    @Test
    fun replacingTheOriginalIsAskedTwice() {
        val edit = swift("EditScreen.swift")
        val save = edit.substringAfter(".confirmationDialog(W.SAVE_THE_EDIT").substringBefore(".alert(W.REPLACE_TITLE")
        assertFalse("save(replace: true)" in save, "Replace Original asks again before it saves")
        assertTrue("Button(W.REPLACE, role: .destructive) { editor.save(replace: true) }" in edit)
    }

    @Test
    fun theSlideshowKeepsTheScreenOnOnlyWhileItRuns() {
        val show = swift("SlideshowScreen.swift")
        assertTrue("gallery.holdAwake()" in show)
        assertTrue("hold?.cancel()" in show)
        assertTrue(".seconds(3)" in show)
    }

    @Test
    fun dragToSelectStartsOnlySideways() {
        val flow = swift("ShareFlow.swift")
        // Build 13: the grid did not scroll in Select, so the pan itself fails on an up or down move.
        assertTrue("if dy > 6, dy >= dx {" in flow)
        assertTrue("state = .failed" in flow)
        assertFalse("pan.delegate" in flow, "SwiftUI owns a representable's delegate")
        val grid = swift("PhotosScreen.swift")
        assertTrue("SelectPan(enabled: selecting" in grid)
    }

    @Test
    fun aDragToSelectScrollsBothWaysInOneCount() {
        // Owner, iPhone 12, build 17: it scrolled up but not down. The step is made on the scroll view itself.
        val grid = swift("PhotosScreen.swift")
        assertFalse("ScrollPosition" in grid || ".scrollTo(y:" in grid)
        assertTrue("scroller.step()" in grid)
        val scroller = swift("ShareFlow.swift").substringAfter("final class GridScroller").substringBefore("final class SidewaysPan")
        assertTrue("grid.contentOffset = CGPoint(" in scroller)
        assertTrue("step = -fastest" in scroller && "step = fastest" in scroller)
    }

    @Test
    fun aTapAnywhereStartsAVideo() {
        // Owner, iPhone 12, build 17: the play mark took no tap. It is a picture now, and the page plays.
        val page = swift("VideoPage.swift")
        val mark = page.substringAfter("struct PlayMark: View")
        assertFalse("Button" in mark)
        assertTrue(".allowsHitTesting(false)" in mark)
        val tapped = page.substringAfter("private func tapped()").substringBefore("withAnimation")
        assertTrue("box.play()" in tapped && "open()" in tapped)
    }

    @Test
    fun buildThirteensAsksAreIn() {
        // Owner, iPhone 12, build 13: every keypad letter works; a video has sound, a play mark, and controls clear
        // of the bars; Auto-delete shows in the grid and the viewer.
        val words = code(root.resolve("iosApp/Cairn/Screens/Words.swift"))
        assertFalse("letterOn" in words, "no letter is greyed")
        val page = swift("VideoPage.swift")
        assertTrue("setCategory(.playback, mode: .moviePlayback)" in page)
        assertTrue("PlayMark(large: true)" in page)
        // Build 15: the video fills the page, fitted whole, and its own controls take the place of the faded bars.
        assertTrue("videoGravity = .resizeAspect" in page && "barsHidden = now" in page)
        assertFalse("VideoPlayer(player:" in page, "Apple's controls covered the video")
        assertTrue("tile.hasTimer" in swift("PhotosScreen.swift"))
        assertTrue("tab.timerText(key: selection)" in swift("ViewerScreen.swift").substringAfter("private func topBar("))
    }

    @Test
    fun theAppLinksTheVideoFrameworks() {
        val project = root.resolve("iosApp/project.yml").readText()
        for (framework in listOf("AVFoundation", "CoreMedia", "AVKit")) {
            assertTrue(Regex("- \"-framework\"\\s*\n\\s*- \"$framework\"").containsMatchIn(project), framework)
        }
    }
}
