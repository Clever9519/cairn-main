package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P21.22: share sends what is stored, and the viewer saves a photo or video to the device. */
class ShareAsIsSourceTest {

    private val shared: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set"))
        .parentFile.resolve("shared/src")

    private fun source(path: String): String = shared.resolve(path).readText()

    @Test
    fun theShareSheetNoLongerPromisesRemoval() {
        val dialogs = source("commonMain/kotlin/com/cairnlabs/core/ui/ShareDialogs.kt")
        assertFalse(dialogs.contains("are removed from the copies"))
        assertFalse(dialogs.contains("Removing location"))
        assertFalse(source("commonMain/kotlin/com/cairnlabs/core/share/ShareModel.kt").contains("ShareCleaner.clean("))
    }

    @Test
    fun theViewerOffersSaveToDevice() {
        assertTrue(source("commonMain/kotlin/com/cairnlabs/core/ui/ViewerScreen.kt").contains("text = saveNotice"), "F18: the result is said over the viewer")
        assertTrue(source("commonMain/kotlin/com/cairnlabs/core/ui/ViewerScreen.kt").contains("SAVE_TO_DEVICE, onSaveToDevice"))
        assertTrue(source("commonMain/kotlin/com/cairnlabs/core/VaultApp.kt").contains("saveNotice = viewerSaveNotice"))
        assertTrue(source("androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").contains("com.cairnlabs.core.files.sharedExtension(item.mimeType)"))
    }
}
