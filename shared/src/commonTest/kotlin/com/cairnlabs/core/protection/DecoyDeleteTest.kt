package com.cairnlabs.core.protection

import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.SetStatus
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.hardware
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.deleteDecoy
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P15.1 fix round: deleting a decoy (review I3, M5), and a setup undone at an unlock (review M3). */
class DecoyDeleteTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val decoyPin = TestVaultsV2.otherPin
    private val noBackup = MemoryFileSystem()
    private var forgets = 0
    private val sets = BackupSets(BackupSetStore(noBackup), clock = { 1_763_300_000_000L }, beforeForget = { forgets++ })

    private fun addPhoto(vault: UnlockedVaultV2, seed: Int) = vault.addItem(photo(), source(content(20_000 + seed * 1_000, seed)), content(300, seed))

    private fun withDecoy(): MemoryFileSystem {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            addPhoto(v, 1)
            TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(decoyPin, p, hardware) }
        }
        TestVaultsV2.open(fs, decoyPin).use { addPhoto(it, 2) }
        return fs
    }

    /** Review I3: a decoy that owns the backup set lets go of it when deleted, so the parent can set up its own. */
    @Test
    fun deletingADecoyThatOwnsTheBackupSetForgetsIt() {
        val fs = withDecoy()
        TestVaultsV2.open(fs, decoyPin).use { d -> sets.startSet(TestVaultsV2.asOlderBuild(d)) } // as a build before P35.27 let it
        TestVaultsV2.open(fs).use { parent ->
            // P35.16: the parent's unlock would let go of it already; here that step has not run.
            assertEquals(SetStatus.ELSEWHERE, sets.status(parent), "before: the parent cannot back up")
            assertTrue(sets.forgetIfDecoyOwns(parent)) // what AppHost.deleteDecoy runs first, on vaultIo
            parent.deleteDecoy()
            assertEquals(SetStatus.NONE, sets.status(parent))
            assertEquals(1, forgets, "Drive access is given up, as at a duress unlock")
            sets.startSet(parent)
            assertEquals(SetStatus.OWNED, sets.status(parent), "and the parent can set up its own")
        }
    }

    @Test
    fun aParentsOwnBackupSetIsLeftAlone() {
        val fs = withDecoy()
        TestVaultsV2.open(fs).use { parent ->
            sets.afterUnlock(parent)
            sets.startSet(parent)
            assertFalse(sets.forgetIfDecoyOwns(parent))
            parent.deleteDecoy()
            assertEquals(SetStatus.OWNED, sets.status(parent))
            assertEquals(0, forgets)
        }
    }

    /** Review M5: the delete says when it made slot 2 random, so the platform deletes the fingerprint's key. */
    @Test
    fun theDeleteSaysWhenTheFingerprintPointedAtTheDecoy() {
        val pointed = withDecoy()
        TestVaultsV2.open(pointed, decoyPin).use { it.enableFingerprint(TestVaultsV2::fakeSeal) }
        TestVaultsV2.open(pointed).use { assertTrue(it.deleteDecoy()) }
        val own = withDecoy()
        TestVaultsV2.open(own).use { it.enableFingerprint(TestVaultsV2::fakeSeal) }
        TestVaultsV2.open(own).use { parent ->
            assertFalse(parent.deleteDecoy(), "the parent's own fingerprint stays")
            assertTrue(parent.fingerprintIsMine())
        }
    }

    /**
     * Review M3: after the setup's header commit the decoy opens with its own PIN while the
     * parent still holds it "setting up". Items added then go with the undo, files and all.
     */
    @Test
    fun aSetupUndoneAtTheParentsUnlockTakesTheDecoysFilesWithIt() {
        val base = MemoryFileSystem()
        TestVaultsV2.create(base).use { addPhoto(it, 1) }
        val op = { d: com.cairnlabs.core.io.VaultFileSystem ->
            TestVaultsV2.open(d).use { v -> TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(decoyPin, p, hardware) } }
            Unit
        }
        val counting = CrashingFileSystem(base.copy())
        op(counting)
        var openedEarly = 0
        for (k in 1..counting.steps) {
            val disk = base.copy()
            try {
                op(CrashingFileSystem(disk, k))
            } catch (_: SimulatedCrash) {
            }
            VaultStoreV2(disk).launchSweep()
            // The decoy's PIN, before the owner's next unlock.
            val early = try {
                TestVaultsV2.open(disk, decoyPin).use { addPhoto(it, 3) }
                true
            } catch (_: WrongCredentialException) {
                false
            }
            TestVaultsV2.open(disk).use { v ->
                if (v.manifest.children.isEmpty()) {
                    if (early) openedEarly++
                    assertEquals(listOf(1, 1), listOf(disk.list("vault/files").size, disk.list("vault/thumbs").size),
                        "step $k: only the owner's photo is left")
                }
            }
        }
        assertTrue(openedEarly > 0, "the window exists and was tried")
    }
}
