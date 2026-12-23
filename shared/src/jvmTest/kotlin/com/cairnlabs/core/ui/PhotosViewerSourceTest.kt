package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P21.5: the plaintext screens' wiring read as text (they cannot run on a JVM), for DESIGN principle 3 and plan
 * review focus 1 and 4:
 * - the grid, the viewer, its video page and the editor have no cascade, cross-fade or animation of their own on
 *   the way out, so a lock removes them in the same frame (the bars, buttons and badges that come and go inside an
 *   open vault may still animate). Since P22.4 the viewer's owner closes it through `ViewerFlight` alone (it flies
 *   back to its tile), which no lock path knows;
 * - nothing in the app's screens turns the secure flag off in a sheet or dialog;
 * - the editor keeps touches off the viewer under it.
 */
class PhotosViewerSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")

    /** The code without comments, so a KDoc that names a rule does not count as breaking it. */
    private fun code(file: File): String {
        val noBlock = file.readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private fun ui(name: String) = code(main.resolve("ui/$name"))

    @Test
    fun noCascadeOrCrossFadeOnTheGridTheViewerOrTheEditor() {
        for (name in listOf("GalleryScreen.kt", "GalleryFind.kt", "AlbumScreens.kt", "ViewerScreen.kt", "VideoPage.kt", "PhotoEditScreen.kt")) {
            val text = ui(name)
            assertTrue(text.length > 200, "$name was not found")
            for (term in listOf("riseIn(", "Crossfade")) assertFalse(term in text, "$name uses $term")
        }
        // The viewer and the editor as a whole are never wrapped in something that animates them away.
        val app = code(main.resolve("VaultApp.kt"))
        val viewer = app.substringAfter("viewing?.let { start ->").substringBefore("ViewerScreen(")
        assertTrue("arriveZoom(" in viewer, "the viewer arrives")
        assertFalse("AnimatedVisibility" in viewer, "the viewer leaves in one frame")
        val editor = ui("ViewerScreen.kt").substringAfter("editing?.let { (edit, image) ->").substringBefore("PhotoEditScreen(")
        assertFalse("AnimatedVisibility" in editor, "the editor leaves in one frame")
    }

    /**
     * Without a backdrop that only fades, the grid shows sharp in the rim around a zooming viewer. The camera's is solid
     * from the first frame (P22.11): its preview cuts a hole through anything that fades.
     */
    @Test
    fun theViewersAndTheCameraArriveOverABlackBackdrop() {
        val app = code(main.resolve("VaultApp.kt"))
        val dark = "arriveZoom(backdrop = androidx.compose.ui.graphics.Color.Black"
        assertTrue(app.split(dark).size - 1 == 2, "both viewers")
        val camera = app.substringBefore("CameraScreen(\n                model = camera,").substringAfterLast("Box(")
        assertTrue("fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)" in camera, "the camera")
        assertTrue("covered = fromCamera" in app, "from the camera to the viewer the backdrop is solid at once")
    }

    /**
     * P22.4 (plan B4 step 10, Owner's approval 1): the viewer's owner closes it only through [ViewerFlight] (Back
     * from any of its four overlays, the arrow, the swipe), on Photos and on Recently deleted. A delete that empties
     * it and the scan's finish stay instant.
     */
    @Test
    fun theViewersExitIsOwnedByTheFlightAlone() {
        val app = code(main.resolve("VaultApp.kt"))
        assertFalse("setBackHandler { viewing = null }" in app)
        assertFalse("setBackHandler(closeViewer)" in app)
        assertFalse("closeViewer else null" in app, "no overlay gives Back back to the viewer without its flight")
        val hold = app.substringAfter("val holdViewerBack: () -> Unit = {").lines().take(4).joinToString(" ")
        assertTrue("host.setBackHandler { viewerFlight[0]?.close() ?: closeViewer() }" in hold)
        assertTrue("host.setBackPreview(viewerFlight[0])" in hold, "handler and preview together")
        // The viewer, the editor's holdBack, the viewer's scan and the share crop.
        assertEquals(4, app.split("holdViewerBack()").size - 1)
        val viewer = app.substringAfter("viewing?.let { start ->").substringBefore("confirmShare?.takeIf")
        assertTrue("rememberViewerFlight(" in viewer && "flight = flight," in viewer)
        assertTrue("onClosed = closeViewer" in viewer)
        // The scan's finish ends the viewer at once: no flight to Files.
        val finish = viewer.substringAfter("val finishScan:").substringBefore("DisposableEffect(scan)")
        assertTrue("viewing = null" in finish)
        assertFalse("viewerFlight" in finish || "flight" in finish)
        // Recently deleted: its Back and its arrow through its own flight.
        val deleted = app.substringAfter("private fun RecentlyDeletedPage(").substringBefore("private fun Settings(")
        assertTrue("DeletedBack.CLOSE_VIEWER -> viewerFlight[0]?.close() ?: run { viewing = null }" in deleted)
        assertTrue("rememberViewerFlight(" in deleted && "flight = flight," in deleted && "host.setBackPreview(flight)" in deleted)
        // The arrow flies; onClose stays the instant close, for a delete that leaves nothing to show.
        val screen = ui("ViewerScreen.kt")
        assertTrue("VaultIconButton(onClick = { if (flight != null) flight.close() else onClose() })" in screen)
        assertTrue("if (items.isEmpty()) onClose()" in screen)
        // Only the flight's end closes the viewer it animated.
        val flight = ui("ViewerFlight.kt")
        assertEquals(1, flight.split("onClosed()").size - 1)
        assertTrue("if (closing) closeNow()" in flight, "a close whose animation is cancelled still ends the viewer")
    }

    /** P22.R: a new owner of Back cancels the old owner's preview before dropping it, so none is left mid-gesture. */
    @Test
    fun aNewBackOwnerCancelsTheOldPreview() {
        val host = code(root.resolve("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt"))
        val set = host.substringAfter("override fun setBackHandler(").substringBefore("override fun setBackPreview(")
        assertTrue("backPreview?.cancelled()" in set, "the old preview is told the gesture went")
        assertTrue(set.indexOf("backPreview?.cancelled()") < set.indexOf("backPreview = null"), "cancelled before it is dropped")
    }

    /** P22.4: a lock waits for nothing. No lock path knows the flight; the flight lives in the vault's composition. */
    @Test
    fun noLockPathMentionsTheFlight() {
        val lockPaths = listOf(
            "AppHost.kt", "session/LockManager.kt", "engine/UnlockedVault.kt", "engine/v2/UnlockedVaultV2.kt",
            "protection/LockdownModel.kt",
        ).map { main.resolve(it) } + root.resolve("shared/src/androidMain/kotlin/com/cairnlabs/core").let {
            listOf(it.resolve("AndroidAppHost.kt"), it.resolve("session/AndroidLockDriver.kt"))
        }
        for (file in lockPaths) {
            val text = code(file)
            assertTrue(text.length > 200, "${file.name} was not found")
            assertFalse("ViewerFlight" in text || "rememberViewerFlight" in text, "${file.name} mentions the flight")
        }
        // Its holders go with the unlocked vault; the flight itself is remembered only with an open viewer.
        val app = code(main.resolve("VaultApp.kt"))
        assertTrue("val viewerFlight = remember(vault) { arrayOfNulls<com.cairnlabs.core.ui.ViewerFlight>(1) }" in app)
        assertEquals(2, app.split("rememberViewerFlight(").size - 1)
        for (part in app.split("rememberViewerFlight(").drop(1)) {
            assertTrue("key = viewer," in part.substringBefore(")"), "keyed by the viewer, so it goes with it")
        }
        // Nothing in the flight suspends a lock: it never touches the lock or the vault.
        val flight = ui("ViewerFlight.kt")
        for (term in listOf("lockNow", "isLocked", "LockManager", "openVault")) assertFalse(term in flight, term)
    }

    /** P22.9: opened from the camera, the viewer goes back to it, however it is closed, and arrives with its photo. */
    @Test
    fun aViewerFromTheCameraGoesBackToItAndWaitsForItsPhoto() {
        val app = code(main.resolve("VaultApp.kt"))
        val viewer = app.substringAfter("viewing?.let { start ->").substringBefore("confirmShare?.takeIf")
        assertFalse("setBackHandler { viewing = null }" in viewer, "every Back of the viewer goes through closeViewer")
        assertFalse("({ viewing = null })" in viewer)
        assertTrue("onClose = closeViewer" in viewer)
        assertTrue("if (fromCamera && cameraReturn != null) cameraOpen = true" in app)
        assertTrue("ready = ready" in viewer)
    }

    /** P22.12: the corner photo is still there after looking at it, or after the phone's camera. */
    @Test
    fun theCameraComesBackWithItsCornerPhoto() {
        val app = code(main.resolve("VaultApp.kt"))
        assertTrue("it.corner = cornerShots[0] ?:" in app)
        assertTrue("if (cameraReturn == null && openPhone == null) cornerShots[0] = null" in app)
        assertTrue("camera.corner.newest(vault.items)" in app && "corner = corner," in app)
        assertTrue("LastShot(corner, gallery, onOpenPhoto)" in ui("CameraScreen.kt"))
    }

    /** P22.9: the camera's ways out (Close, the phone camera, the corner photo) ask before a scan's pages are lost. */
    @Test
    fun leavingTheCameraWithScanPagesAlwaysAsks() {
        val app = code(main.resolve("VaultApp.kt"))
        assertTrue(app.substringAfter("val openPhoto: (com.cairnlabs.core.format.v2.ItemV2) -> Unit = { item ->").trimStart().startsWith("keepingScan {"), "the corner photo")
        // Phase 11: the free limit is asked first, since a refused phone camera does not leave and loses nothing.
        assertTrue(
            app.substringAfter("onPhoneCamera = { mode ->").trimStart().startsWith("if (phoneCameraMayOpen(allowance, mode)) keepingScan {"),
            "the phone camera",
        )
        assertTrue("val leaveCamera = { keepingScan {" in app)
        assertFalse("pageCount ?: 0) == 0" in ui("CameraScreen.kt"), "the phone camera button stays with pages held")
    }

    @Test
    fun noSheetOrDialogTurnsTheSecureFlagOff() {
        val screens = main.resolve("ui").walk().filter { it.extension == "kt" }.toList() + main.resolve("VaultApp.kt")
        assertTrue(screens.size > 30)
        for (file in screens) {
            val text = code(file)
            for (term in listOf("SecureOff", "securePolicy")) assertFalse(term in text, "${file.name} uses $term")
        }
    }

    /** P21.24: More offers Rename, over the gallery only, and Details shows the name. */
    @Test
    fun theViewerOffersRename() {
        val viewer = ui("ViewerScreen.kt")
        val overTheGallery = viewer.substringAfter("if (gallery != null) {\n").substringBefore("if (deleted != null && deleted.failures > 0)")
        assertTrue("\"Rename\", { renaming = target }" in overTheGallery)
        assertTrue("gallery.setName(target.id, name)" in overTheGallery)
        assertTrue("name = item.originalName.ifBlank { null }" in viewer)
    }

    @Test
    fun theEditorKeepsTouchesFromTheViewerAndItsBarsAreNotComposedUnderIt() {
        val viewer = ui("ViewerScreen.kt")
        val editor = viewer.substringAfter("editing?.let { (edit, image) ->").substringBefore("PhotoEditScreen(")
        assertTrue("detectTapGestures" in editor)
        assertTrue("val chrome = barsShown && editing == null" in viewer)
    }
}
