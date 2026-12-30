package com.cairnlabs.core.camera

import com.cairnlabs.core.addedWhileLocked
import com.cairnlabs.core.addedWhileLockedText
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.protection.ProtectionModel
import com.cairnlabs.core.protection.CameraWhileLocked
import com.cairnlabs.core.protection.Disguise
import com.cairnlabs.core.ui.settingsOutline
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P17.2, plan E7: "3 items were added while the vault was locked.", once; and the Settings row in every area. */
class AddedWhileLockedTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val savers = InboxSavers(
        describePhoto = { PhotoFacts(null, 10, 10) },
        temp = MemoryFileSystem(),
        describeVideo = { null },
        now = { 1 },
    )

    @Test
    fun theUnlockAfterLockedCapturesSaysHowManyOnce() {
        val fs = MemoryFileSystem().also { AppVaults.create(it).close() }
        repeat(3) { InboxSavers.wipe(savers.savePhotoLocked(InboxWriterV2(fs), PhoneCameraFixtures.jpegWithGps())) }
        AppVaults.open(fs).use { v ->
            assertEquals(3, v.foldedIn)
            assertEquals("3 items were added while the vault was locked.", addedWhileLocked(v))
            assertNull(addedWhileLocked(v), "once")
        }
        AppVaults.open(fs).use { v ->
            assertEquals(0, v.foldedIn, "nothing new: no card")
            assertNull(addedWhileLocked(v))
        }
        InboxSavers.wipe(savers.savePhotoLocked(InboxWriterV2(fs), PhoneCameraFixtures.jpegWithGps()))
        AppVaults.open(fs).use { v -> assertEquals("1 item was added while the vault was locked.", addedWhileLocked(v)) }
        assertEquals("2 items were added while the vault was locked.", addedWhileLockedText(2))
    }

    /** E7 "every vault shows it the same way": a decoy's captures say so in the decoy, as in a first vault. */
    @Test
    fun aDecoyShowsTheCardTheSameWay() {
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        val decoyPin = "58392047".encodeToByteArray()
        AppVaults.create(fs).use { v ->
            RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 5 + 3).toByte() }).use { p -> v.setUpDecoy(decoyPin, p, AppVaults.hardware) }
        }
        VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).close() // inbox.pub is now the decoy's
        repeat(2) { InboxSavers.wipe(savers.savePhotoLocked(InboxWriterV2(fs), PhoneCameraFixtures.jpegWithGps())) }
        VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).use { d ->
            assertEquals("2 items were added while the vault was locked.", addedWhileLocked(d))
        }
    }

    /** The Global Constraint: the same Settings rows in a first vault, a decoy and a parent; the row is last in Protection. */
    @Test
    fun theSwitchIsTheLastProtectionRowInEveryArea() {
        fun rowsOf(v: com.cairnlabs.core.engine.v2.UnlockedVaultV2, camera: Boolean = true) = settingsOutline(
            fingerprintShown = true, storage = true, backup = true, autoBackup = true, reminder = true,
            coercion = ProtectionModel.of(v.manifest), cameraWhileLocked = camera,
        )
        val first = AppVaults.create(MemoryFileSystem()).use { rowsOf(it) }
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        val decoyPin = "58392047".encodeToByteArray()
        AppVaults.create(fs).use { v ->
            RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 5 + 3).toByte() }).use { p -> v.setUpDecoy(decoyPin, p, AppVaults.hardware) }
        }
        val decoy = VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).use { rowsOf(it) }
        val parent = VaultStoreV2(fs).unlock(AppVaults.pattern, AppVaults.hardware).use { rowsOf(it) }
        for ((name, rows) in listOf("first vault" to first, "decoy" to decoy, "parent" to parent)) {
            assertEquals(rows.indexOf(com.cairnlabs.core.ui.VaultGroup.CAMERA.title) + 1, rows.indexOf(CameraWhileLocked.ROW_TITLE), name)
            // P26.4: Disguise and decoy comes before Camera; Photo after wrong tries and Unlock history moved to Unlock and lock.
            assertTrue(rows.indexOf(CameraWhileLocked.ROW_TITLE) > rows.indexOf(com.cairnlabs.core.ui.VaultGroup.PRIVACY.title), name)
            assertEquals(rows.indexOf(com.cairnlabs.core.intruder.IntruderPhoto.ROW_TITLE) + 1, rows.indexOf(com.cairnlabs.core.history.HistoryText.ROW_TITLE), name)
            assertEquals(rows.indexOf(com.cairnlabs.core.ui.VaultGroup.PRIVACY.title) - 1, rows.indexOf(com.cairnlabs.core.history.HistoryText.ROW_TITLE), name)
        }
        assertEquals(first, decoy)
        assertEquals(first, parent)
        assertFalse(CameraWhileLocked.ROW_TITLE in AppVaults.create(MemoryFileSystem()).use { rowsOf(it, camera = false) })
        assertTrue(CameraWhileLocked.ROW_TITLE !in settingsOutline(true, true, true, true, true, coercion = null))
    }

    /** Review M2: the card is said with any other unlock message, never instead of it, and neither is dropped. */
    @Test
    fun theCardAndAnotherMessageAreBothSaid() {
        val added = addedWhileLockedText(3)
        assertEquals("The vault was upgraded.\n$added", com.cairnlabs.core.unlockNotice("The vault was upgraded.", null, added))
        assertEquals("A photo was lost.\n$added", com.cairnlabs.core.unlockNotice(null, "A photo was lost.", added))
        assertEquals("A photo was lost.\nThe vault was upgraded.", com.cairnlabs.core.unlockNotice("The vault was upgraded.", "A photo was lost.", null))
        assertEquals(added, com.cairnlabs.core.unlockNotice(null, null, added))
        assertNull(com.cairnlabs.core.unlockNotice(null, null, null))
    }
}
