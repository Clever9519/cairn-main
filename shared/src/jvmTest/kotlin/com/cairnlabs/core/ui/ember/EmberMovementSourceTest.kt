package com.cairnlabs.core.ui.ember

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P36.4: the wiring around [EmberPictures], and that nothing secret is ever near a picture (A1). */
class EmberMovementSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")
    private fun code(name: String) = main.resolve(name).readText().replace("\r\n", "\n")
    private val app = code("VaultApp.kt")

    @Test
    fun aLockTakesThePicturesBeforeAnythingElse() {
        val listener = app.substringAfter("val remove = app.attach {").trimStart()
        assertTrue(listener.startsWith("pictures.locked()"))
        // P33.7: the lock is heard in the shared model, which runs this first, inside the lock itself.
        assertTrue("host.addLockListener {\n        first()\n        locked()\n    }" in code("AppNav.kt"))
        assertEquals(1, app.split("EmberPicturesScope(").size - 1, "only the unlocked app has pictures")
        assertTrue("AppScreen.HOME -> com.cairnlabs.core.ui.UnlockArrival { com.cairnlabs.core.ui.ember.EmberPicturesScope(pictures, host.openVault())" in app)
    }

    @Test
    fun onlyTheStageRecordsAPictureAndOnlyThroughTheRegistry() {
        val recording = main.resolve("ui").walkTopDown().filter { it.extension == "kt" }
            .filter { ".record {" in it.readText() }.map { it.name }.toSet()
        // TabBar.kt is the old look's glass bar, which stands down under Ember.
        assertEquals(setOf("EmberStage.kt", "TabBar.kt"), recording)
        val glass = code("ui/TabBar.kt").substringAfter("fun Modifier.glassSource()").substringBefore("\n}\n")
        assertTrue(glass.indexOf("emberUi()) return this") in 0 until glass.indexOf("layer.record"))
        val stage = code("ui/ember/EmberStage.kt")
        assertEquals(1, stage.split(".record {").size - 1)
        assertEquals(1, stage.split("createGraphicsLayer()").size - 1)
        for (file in listOf("ui/ember/EmberStage.kt", "ui/ember/EmberPictures.kt")) {
            for (never in listOf("toImageBitmap", "ImageBitmap", "Bitmap", "java.io", "okio")) assertFalse(never in code(file), "$file never uses $never")
        }
    }

    @Test
    fun thePadsTheWordsTheCameraAndTheScannerAreNeverPictured() {
        val movers = listOf("EmberStage(", "emberRetractFrom", "emberTabPage", "emberTabButtons", "EmberRetractBack")
        for (file in listOf("UnlockScreens.kt", "SetupScreens.kt", "CameraScreen.kt", "ScanScreens.kt", "ScanEditor.kt", "PinPad.kt", "PatternPad.kt")) {
            val source = main.resolve("ui/$file")
            if (!source.exists()) continue
            for (mover in movers) assertFalse(mover in source.readText(), "$file has no $mover")
        }
        // Every pad on a page of the open vault is on a page that keeps no picture (emberPagePictured).
        val camera = app.substringAfter("GalleryParts.CameraLayer(")
        assertTrue(camera.indexOf("EmberNoPictures()") in 0 until camera.indexOf("CameraScreen("), "nothing is pictured under the camera")
        assertTrue("EmberPlace.CAMERA, picture = false)" in app)
        val scan = app.substringAfter("GalleryParts.ViewerScanLayer(")
        assertTrue(scan.indexOf("EmberNoPictures()") in 0 until scan.indexOf("ScanScreen("), "nor under the scanner")
        assertEquals(2, app.split("ember.EmberNoPictures()").size - 1)
    }

    @Test
    fun theSecretPagesDoNotFollowTheFinger() {
        for (page in listOf("ChangeSecret", "RecoveryWords", "DecoySetup", "DuressSetup", "DecoyFind")) {
            val body = app.substringAfter("private fun $page(", "").substringBefore("\n}\n")
            assertTrue(body.isNotEmpty(), "$page is still there")
            assertFalse("setBackPreview" in body, "$page stands still")
        }
    }

    @Test
    fun theUnlockSaysNothingAboutWhichVaultOpened() {
        val unlock = code("ui/ember/EmberStage.kt").substringAfter("fun EmberUnlock(").substringBefore("\n}\n")
        for (word in listOf("decoy", "vault", "host", "drawLayer", "record")) assertFalse(word in unlock, "no $word")
        assertTrue("fun EmberUnlock(content: @Composable () -> Unit)" in code("ui/ember/EmberStage.kt"))
        val pad = code("ui/UnlockScreens.kt")
        assertEquals(1, pad.split("EmberKeys.UNLOCK_CAT").size - 1)
        assertTrue(pad.indexOf("if (look.showCat) {") < pad.indexOf("emberOrigin(EmberKeys.UNLOCK_CAT)"))
        assertTrue(pad.indexOf("emberOrigin(EmberKeys.UNLOCK_CAT)") < pad.indexOf("DisguisedMark(look, if (short) SHORT_MARK else 88.dp)"), "only the cat, never the disguise")
    }

    @Test
    fun theVaultCardsAppearTogether() {
        assertEquals(listOf(0, 0, 0), (0..2).map { com.cairnlabs.core.ui.vaultCardOrder(it, ember = true) })
        assertEquals(listOf(0, 1, 2), (0..2).map { com.cairnlabs.core.ui.vaultCardOrder(it, ember = false) })
    }

    @Test
    fun aBackThatDidNotLeaveIsTold() {
        val host = root.resolve("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").readText().replace("\r\n", "\n")
        val back = host.substringAfter("fun onBack() {").substringBefore("\n    }\n")
        assertTrue(back.indexOf("backHandler?.invoke()") < back.indexOf("preview?.committed()"))
    }
}
