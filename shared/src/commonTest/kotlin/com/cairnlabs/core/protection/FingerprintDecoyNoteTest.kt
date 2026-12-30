package com.cairnlabs.core.protection

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.TestVaultsV2.hardware
import com.cairnlabs.core.engine.v2.deleteDecoy
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P12.1b part 2: the "fingerprint opens this vault, not its decoy" note (Owner, 2026-12-08). */
class FingerprintDecoyNoteTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val decoyPin = TestVaultsV2.otherPin

    private fun withDecoy(): MemoryFileSystem {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v -> TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(decoyPin, p, hardware) } }
        return fs
    }

    @Test
    fun showsOnlyWhenOnPointedHereAndADecoyExists() {
        assertTrue(FingerprintDecoyNote.shows(fingerprintOn = true, opensThisArea = true, hasDecoy = true))
        assertFalse(FingerprintDecoyNote.shows(fingerprintOn = false, opensThisArea = true, hasDecoy = true))
        assertFalse(FingerprintDecoyNote.shows(fingerprintOn = true, opensThisArea = false, hasDecoy = true))
        assertFalse(FingerprintDecoyNote.shows(fingerprintOn = true, opensThisArea = true, hasDecoy = false))
    }

    @Test
    fun theParentWithItsOwnFingerprintAndADecoyShowsIt() {
        val fs = withDecoy()
        TestVaultsV2.open(fs).use { it.enableFingerprint(TestVaultsV2::fakeSeal) }
        TestVaultsV2.open(fs).use { parent ->
            assertTrue(FingerprintDecoyNote.hasDecoy(parent))
            assertTrue(FingerprintDecoyNote.opensThisArea(parent))
        }
    }

    @Test
    fun theDecoyNeverShowsItAboutItsParent() {
        val fs = withDecoy()
        TestVaultsV2.open(fs).use { it.enableFingerprint(TestVaultsV2::fakeSeal) }
        TestVaultsV2.open(fs, decoyPin).use { decoy ->
            assertFalse(FingerprintDecoyNote.hasDecoy(decoy), "a decoy with no decoy of its own")
            assertFalse(FingerprintDecoyNote.opensThisArea(decoy), "and the fingerprint is the parent's")
        }
    }

    @Test
    fun aFingerprintPointedAtTheDecoyIsNotTheParents() {
        val fs = withDecoy()
        TestVaultsV2.open(fs, decoyPin).use { it.enableFingerprint(TestVaultsV2::fakeSeal) }
        TestVaultsV2.open(fs).use { parent ->
            assertTrue(FingerprintDecoyNote.hasDecoy(parent))
            assertFalse(FingerprintDecoyNote.opensThisArea(parent), "the parent's note would be wrong, so it is not shown")
        }
    }

    /** The "Your decoy is ready" page: the fingerprint was on before the decoy, and stays the parent's. */
    @Test
    fun aDecoySetUpWhileTheFingerprintIsOnShowsItOnTheSameOpenVault() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            v.enableFingerprint(TestVaultsV2::fakeSeal)
            assertFalse(FingerprintDecoyNote.hasDecoy(v))
            TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(decoyPin, p, hardware) }
            assertTrue(FingerprintDecoyNote.hasDecoy(v), "read from the same open vault, as the done page does")
            assertTrue(FingerprintDecoyNote.opensThisArea(v))
        }
    }

    @Test
    fun noDecoyNoNote() {
        val fs = withDecoy()
        TestVaultsV2.open(fs).use { it.enableFingerprint(TestVaultsV2::fakeSeal) }
        TestVaultsV2.open(fs).use { parent ->
            parent.deleteDecoy()
            assertFalse(FingerprintDecoyNote.hasDecoy(parent))
        }
    }
}
