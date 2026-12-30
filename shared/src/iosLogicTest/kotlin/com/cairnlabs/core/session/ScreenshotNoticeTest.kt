package com.cairnlabs.core.session

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** CLAUDE.md, rule 4 on iPhone; DECISIONS 2026-12-16, 1: the note after a screenshot, once per unlock, in memory only. */
class ScreenshotNoticeTest {

    private val decoyPin = "58392047".encodeToByteArray()
    private lateinit var fs: MemoryFileSystem
    private lateinit var manager: LockManager
    private lateinit var notice: ScreenshotNotice
    private var covered = false
    private val changes = mutableListOf<Boolean>()

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        AppVaults.create(fs).use { v ->
            RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 5 + 3).toByte() }).use { p ->
                v.setUpDecoy(decoyPin, p, AppVaults.hardware)
            }
        }
        manager = LockManager(clock = { 1_000L }, background = { it() })
        notice = ScreenshotNotice(manager) { covered }
        notice.onChange = { changes += it }
    }

    private fun unlock(): UnlockedVaultV2 = AppVaults.open(fs).also(manager::unlocked)

    private fun unlockDecoy(): UnlockedVaultV2 = VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).also(manager::unlocked)

    @Test
    fun showsOncePerUnlock() {
        unlock()
        assertTrue(notice.onScreenshot())
        assertTrue(notice.showing)
        notice.dismissed()
        assertFalse(notice.showing)
        assertFalse(notice.onScreenshot(), "once per unlock")
        assertFalse(notice.showing)
        assertEquals(listOf(true, false), changes)
    }

    @Test
    fun showsAgainAfterTheNextUnlock() {
        unlock()
        assertTrue(notice.onScreenshot())
        notice.dismissed()
        manager.lockNow()
        unlock()
        assertTrue(notice.onScreenshot(), "it reminds again after the next unlock")
    }

    @Test
    fun aNewUnlockWithoutALockFirstStillCountsAsNew() {
        unlock()
        assertTrue(notice.onScreenshot())
        notice.dismissed()
        unlock() // LockManager locks the open vault first
        assertTrue(notice.onScreenshot())
    }

    @Test
    fun notOnTheLockScreen() {
        assertFalse(notice.onScreenshot())
        unlock()
        manager.lockNow()
        assertFalse(notice.onScreenshot())
        assertFalse(notice.showing)
        assertEquals(emptyList(), changes)
    }

    @Test
    fun notWhileCovered() {
        unlock()
        covered = true
        assertFalse(notice.onScreenshot(), "the picture caught only the cover")
        assertFalse(notice.showing)
        covered = false
        assertTrue(notice.onScreenshot(), "not used up by a screenshot of the cover")
    }

    @Test
    fun aNoticeDueAtALockIsDropped() {
        unlock()
        assertTrue(notice.onScreenshot())
        manager.lockNow() // before the view appeared, or while it shows
        assertFalse(notice.showing, "a late notice after a lock is not shown")
        assertEquals(listOf(true, false), changes)
        unlock()
        assertFalse(notice.showing, "it does not come back with the next unlock")
    }

    @Test
    fun sameForTheDecoy() {
        unlockDecoy()
        assertTrue(notice.onScreenshot())
        notice.dismissed()
        assertFalse(notice.onScreenshot())
        manager.lockNow()
        unlockDecoy()
        assertTrue(notice.onScreenshot())
    }

    @Test
    fun nothingIsWrittenToDisk() {
        unlock()
        val before = fs.allFiles().associateWith { fs.readBytes(it).toList() }
        assertTrue(notice.onScreenshot())
        notice.dismissed()
        assertEquals(before, fs.allFiles().associateWith { fs.readBytes(it).toList() })
    }

    @Test
    fun theWordsAreTheApprovedOnes() {
        assertEquals(
            "Screenshot saved to Photos. It is outside the vault and may be in iCloud Photos.",
            ScreenshotNotice.TEXT,
        )
    }
}
