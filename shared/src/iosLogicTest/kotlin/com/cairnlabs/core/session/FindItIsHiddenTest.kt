package com.cairnlabs.core.session

import com.cairnlabs.core.AppNav
import com.cairnlabs.core.AppNavHost
import com.cairnlabs.core.Page
import com.cairnlabs.core.backup.BackupReminder
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.RepairResultV2
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.TestVaultsV2.hardware
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.repairWithPhrase
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.protection.DecoyStatus
import com.cairnlabs.core.protection.ProtectionModel
import com.cairnlabs.core.unlock.RepairReason
import com.cairnlabs.core.unlock.UnlockKind
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Owner, 2026-12-29: no "Find it" on iPhone, in the main vault and in a decoy alike, so that its absence says nothing about
 * which one is open. After a repair that lost the index both say the same, in that session and at every unlock after it.
 * `FindItSourceTest` checks that the iPhone's host is the one this describes, and that no other way leads there.
 */
class FindItIsHiddenTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private class Host(override val findsLostDecoy: Boolean) : AppNavHost {
        var vault: UnlockedVaultV2? = null
        override fun vaultExists() = true
        override fun isUnlocked() = vault != null
        override fun lockedShareShown() = false
        override fun openArea() = vault?.area
        override val hasFilePicker get() = true
        override fun addLockListener(listener: () -> Unit): () -> Unit = {}
        override fun vaultReady(vault: UnlockedVaultV2) {
            this.vault = vault
        }
        override fun nowMillis() = 1_794_657_600_000L
        override fun unlockKind() = UnlockKind.PIN
        override fun takePhoneCameraCutShort() = false
        override fun proDowngrade(): String? = null
        override fun proAtUnlock() = null
        override fun proTrialEndSeen() {}
        override fun takeProAfterUnlock() = false
        override fun takeScanAfterUnlock() = false
        override fun takeRecordAfterUnlock() = false
        override fun shouldAskFingerprintBack(vault: UnlockedVaultV2) = false
        override fun resetGuide() {}
        override fun incomingWaiting() = false
        override fun incomingCount() = 0
        override fun incomingNotice(): String? = null
        override fun dismissIncomingNotice() {}
        override fun newUpgradeFlow(
            v1: com.cairnlabs.core.engine.UnlockedVault,
            secret: com.cairnlabs.core.crypto.SecretBytes,
            onDone: (UnlockedVaultV2) -> Unit,
            onStopped: () -> Unit,
        ) = error("no v1 vault here")
    }

    /** All a person can see or do about a decoy: the notice after the repair, and the two rows. */
    private data class Seen(val notice: String?, val decoy: String, val opens: Boolean, val duress: String, val duressOpens: Boolean)

    private fun rows(v: UnlockedVaultV2) = ProtectionModel.of(v.manifest, kind = UnlockKind.PIN)

    private fun seen(notice: String?, v: UnlockedVaultV2) = rows(v).let { Seen(notice, it.decoyDetail, it.decoyRowOpens, it.duressDetail, it.duressRowOpens) }

    private fun repair(fs: MemoryFileSystem, main: Boolean): RepairResultV2 =
        (if (main) TestVaultsV2.phrase() else TestVaultsV2.otherPhrase()).use {
            VaultStoreV2(fs).repairWithPhrase(it, if (main) TestVaultsV2.pin else TestVaultsV2.otherPin, hardware, now = 1)
        }

    private fun phone() = MemoryFileSystem().also { fs ->
        TestVaultsV2.create(fs).use { v ->
            BackupReminder.turnOnByDefault(v)
            TestVaultsV2.otherPhrase().use { v.setUpDecoy(TestVaultsV2.otherPin, it, hardware) }
        }
        fs.delete("vault/index")
    }

    @Test
    fun afterALostIndexTheMainVaultAndADecoySayTheSameAndNothingOfFinding() {
        val said = listOf(true, false).map { main ->
            val fs = phone()
            val host = Host(findsLostDecoy = false)
            val nav = AppNav(host)
            val result = repair(fs, main)
            assertTrue(result.rebuiltIndex, "the case is real")
            nav.repaired(RepairReason.DAMAGED, result)
            assertFalse(nav.decoyMayBeLost)
            val session = result.vault.use { v ->
                nav.openDecoy(rows(v).decoy)
                nav.openDecoy(DecoyStatus.MAY_BE_LOST)
                assertEquals(Page.HOME, nav.home.page, "no page, even if a row asked")
                seen(nav.notice, v)
            }
            val next = TestVaultsV2.open(fs, if (main) TestVaultsV2.pin else TestVaultsV2.otherPin).use { seen(nav.notice, it) }
            assertEquals(session, next, "nothing about it changes at the next unlock")
            session
        }
        assertEquals(said[0], said[1], "main and decoy")
        val s = said[0]
        assertEquals("The vault was repaired. Its index was rebuilt from the photo files.", s.notice)
        assertEquals("Can't set up here. This vault has no room for a decoy of its own.", s.decoy)
        assertFalse(s.opens || s.duressOpens)
        assertEquals("Needs a decoy vault first", s.duress)
    }

    /** Where the parameter is as it was, so is everything else: Android. */
    @Test
    fun withoutTheParameterNothingChanged() {
        val nav = AppNav(Host(findsLostDecoy = true))
        repair(phone(), main = true).let { r ->
            nav.repaired(RepairReason.DAMAGED, r)
            assertTrue("take it back in" in nav.notice!!)
            assertTrue(nav.decoyMayBeLost)
            nav.openDecoy(DecoyStatus.MAY_BE_LOST)
            assertEquals(Page.DECOY_FIND, nav.home.page)
            r.vault.close()
        }
    }
}
