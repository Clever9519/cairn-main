package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** How the screens about a removed phone hang in the app, read as text: what no test can draw here. */
class RemovedPhoneSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private fun code(path: String) = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/$path").readText()
    private val app = code("VaultApp.kt")

    /** Back, a tap beside the sheet and Cancel lead to the one call that answers nothing, and each answer is a tap of its own, not in the sheet's first moment. */
    @Test
    fun closingAnswersNothing() {
        val asks = code("ui/RemovedPhoneUi.kt").substringAfter("fun RemovedPhoneAsks(")
        assertTrue("onDismiss = { if (free && settled()) model.leaveRemoved() else round++ }" in asks)
        assertTrue("QuietAction(\"Cancel\", tap(model::leaveRemoved)" in asks)
        assertTrue("VaultSheet(onDismiss = model::leaveDeleteWaits" in asks)
        assertEquals(1, Regex("tap \\{ model.shareWithRemoved\\(asked.phone\\) \\}").findAll(asks).count())
        assertEquals(1, Regex("tap \\{ model.keepRemoved\\(asked.phone\\) \\}").findAll(asks).count())
        assertEquals(1, Regex("shareWithRemoved").findAll(asks).count())
        assertEquals(1, Regex("keepRemoved").findAll(asks).count())
    }

    /** The question comes by itself only over the tabs and the Backup page, with nothing open there, and after the other questions of an unlock; only while unlocked. */
    @Test
    fun itDoesNotComeOverTheCameraAnEditorOrAnotherQuestion() {
        val place = app.substringAfter("if (autoBackup != null && host.isUnlocked()) {").substringBefore("if (askFingerprintBack && host.isUnlocked())")
        assertTrue("RemovedPhoneAsks(" in place)
        assertTrue("LaunchedEffect(autoBackup, host.driveSyncView) { autoBackup.refresh() }" in place, "it comes after the sync of an unlock")
        assertTrue("Page.HOME -> !homeInUse && !darkOverlay && (nav.group == null || autoBackup.wantsToAnswer)" in place && "in BESIDE_THE_VAULT -> !darkOverlay && autoBackup.wantsToAnswer" in place && "Page.AUTO_BACKUP -> !darkOverlay" in place && "else -> false" in place)
        for (other in listOf("app.backupQuestionMayShow", "autoBackup.cloudQuestion == null", "autoBackup.deleteAsk.ask == null")) {
            assertTrue(other in place, other)
        }
        // P33.7: the other questions of an unlock are known to the navigation that both phones share.
        val nav = code("AppNav.kt")
        val waits = nav.substringAfter("private val sheetMayShow: Boolean").substringBefore("/** Phase 11 §6.3: the trial-end sheet. */")
        assertTrue("val backupQuestionMayShow: Boolean get() = sheetMayShow && " in waits)
        for (other in listOf("!askFingerprintBack", "!askTrialEnd", "!askCapturePro", "!host.incomingWaiting()", "home.start == null", "home.restored == null")) {
            assertTrue(other in waits, other)
        }
    }

    /** The dots are for the area whose backup this is, never in a decoy. */
    @Test
    fun noDotInADecoy() {
        assertTrue("return backup != null && !backup.closed && (com.cairnlabs.core.ui.deletesWait(host.driveSyncView) ||" in app)
        assertTrue("deletesWait = autoBackup?.closed == false && com.cairnlabs.core.ui.deletesWait(host.driveSyncView)," in app)
    }

    /** The card on Photos is counted for the fast-scroll thumb, stands where the trouble card does, and no other card about the backup shows beside it. */
    @Test
    fun theCardOnPhotos() {
        val photos = code("ui/GalleryScreen.kt")
        assertTrue("downloadCard != null, pausedCard != null," in photos)
        assertTrue("!(pausedBackup.paused && trouble.kind == com.cairnlabs.core.backup.auto.DestinationKind.DRIVE)" in photos && "val showBackupReminder = !pausedBackup.paused &&" in photos)
        assertTrue(photos.indexOf("key = \"backup-paused\"") in 0 until photos.indexOf("key = \"backup-trouble\""))
        assertTrue("pausedBackup.card.takeIf { !selecting && !searching && !inAlbum }" in photos)
    }

    /** On the Backup page the pause stands above every other notice, and nothing asks Google for the storage's numbers while it lasts. */
    @Test
    fun theBackupPage() {
        val page = code("ui/BackupEmber.kt")
        val notices = page.substringAfter("if (paused != null || parts.any { it in NOTICES })")
        assertTrue(notices.indexOf("PausedCard(paused") in 0 until notices.indexOf("BackupPart.MESSAGE in parts"))
        assertTrue("if (storage) GoogleStorage(model, now)" in page)
        assertFalse("storageBar" in page)
        assertEquals(listOf("GoogleStorageUi.kt"), root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui").walk().filter { it.isFile && ".storageBar" in it.readText() }.map { it.name }.toList())
    }
}
