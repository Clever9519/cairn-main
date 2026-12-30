package com.cairnlabs.core.unlock

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P5.4b: fingerprint unlock on the unlock screen (spec §2.2). The prompt itself is Android's; here it is answered by hand. */
class FingerprintUnlockTest {

    private lateinit var fs: MemoryFileSystem
    private val platform = FakeUnlockPlatform()
    private val finger = FakeFingerprint()
    private val unlocked = mutableListOf<UnlockedVaultV2>()

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        AppVaults.create(fs).lock()
    }

    private fun flow() = UnlockFlow(
        VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() },
        onUnlocked = { vault, _ -> unlocked += vault },
        fingerprint = finger,
    ).also { it.start() }

    private fun failures() = (VaultStoreV2(fs).readAttempts() as AttemptsState.Known).failedAttempts

    @Test
    fun offeredOnlyWhenOnAndAvailable() {
        assertTrue(flow().fingerprintOffered)
        finger.on = false
        assertFalse(flow().fingerprintOffered)
        finger.on = true
        finger.available = false
        assertFalse(flow().fingerprintOffered)
    }

    /** P33.6: Android's prompt starts as the screen opens; the iPhone's Face ID waits for its button. */
    @Test
    fun thePromptStartsAtOpenOnlyWhereThePhoneSaysSo() {
        flow().opened()
        assertEquals(1, finger.prompts)
        finger.answer(FingerprintResult.Ended)
        finger.atOpen = false
        val f = flow()
        f.opened()
        assertEquals(1, finger.prompts, "no prompt at open")
        f.useFingerprint()
        assertEquals(2, finger.prompts, "the button still starts it")
    }

    @Test
    fun anAcceptedFingerOpensTheVaultAndKeepsTheCount() {
        val f = flow()
        repeat(3) { f.submit(SecretBytes.of(AppVaults.wrongPattern)) }
        assertEquals(3, failures())
        f.useFingerprint()
        finger.answer(FingerprintResult.Opened(AppVaults.open(fs)))
        assertEquals(1, unlocked.size)
        // Spec v2 §11 (P14.7): a right entry, the fingerprint's included, does not clear the count.
        assertEquals(3, failures())
        assertEquals(UnlockStep.ENTER, f.step, "P8.8: the pad is back, in case the vault locks again at once")
        unlocked.single().lock()
    }

    @Test
    fun itWorksDuringADelayAndIsNeverCounted() {
        val f = flow()
        repeat(5) { f.submit(SecretBytes.of(AppVaults.wrongPattern)) }
        assertTrue(f.remainingMs() > 0)
        f.useFingerprint()
        assertEquals(1, finger.prompts, "spec §2.2: available while a delay runs")
        finger.answer(FingerprintResult.Ended)
        assertEquals(5, failures(), "a closed prompt costs nothing")
        f.useFingerprint()
        finger.answer(FingerprintResult.Opened(AppVaults.open(fs)))
        assertEquals(1, unlocked.size)
        unlocked.single().lock()
    }

    @Test
    fun anInvalidatedKeyTurnsItOffAndSaysWhy() {
        val f = flow()
        f.useFingerprint()
        finger.answer(FingerprintResult.TurnedOff)
        assertFalse(f.fingerprintOffered)
        assertNotNull(f.fingerprintNotice)
        f.useFingerprint()
        assertEquals(1, finger.prompts, "not offered again")
    }

    @Test
    fun aSlotThatWouldNotOpenIsClearedAtTheNextPatternUnlock() {
        val f = flow()
        f.useFingerprint()
        finger.answer(FingerprintResult.SlotFailed)
        assertFalse(f.fingerprintOffered)
        f.submit(SecretBytes.of(AppVaults.pattern))
        assertEquals(true, platform.lastFingerprintFailed, "spec §2.2: clean up after the pattern")
        unlocked.single().lock()
    }

    /**
     * P15.2 fix round I2, W-7: after a duress erase slot 2 opens nothing under the kept key. It must
     * fail the way an enrolment change does: the same words, no longer offered, and fingerprint
     * unlock cleaned up at the next pattern or PIN unlock (the gallery then says BIOMETRIC_OFF, as
     * for an enrolment change).
     */
    @Test
    fun aSlotThatOpensNothingFailsLikeAnEnrolmentChange() {
        val changed = flow()
        changed.useFingerprint()
        finger.answer(FingerprintResult.TurnedOff)
        val erased = flow()
        erased.useFingerprint()
        finger.answer(FingerprintResult.OpensNothing)
        assertEquals(changed.fingerprintNotice, erased.fingerprintNotice)
        assertEquals(FINGERPRINT_CHANGED, erased.fingerprintNotice)
        assertEquals(changed.fingerprintOffered, erased.fingerprintOffered)
        assertFalse(erased.fingerprintOffered)
        assertEquals(changed.step, erased.step)
        erased.useFingerprint()
        assertEquals(2, finger.prompts, "not offered again")
        erased.submit(SecretBytes.of(AppVaults.pattern))
        assertEquals(true, platform.lastFingerprintFailed, "cleaned up after the pattern, as an invalidated key is")
        unlocked.single().lock()
    }

    @Test
    fun withNoFailureThePatternUnlockSaysSo() {
        flow().submit(SecretBytes.of(AppVaults.pattern))
        assertEquals(false, platform.lastFingerprintFailed)
        unlocked.single().lock()
    }

    @Test
    fun damageAndRollbackGoToTheirScreens() {
        val a = flow()
        a.useFingerprint()
        finger.answer(FingerprintResult.VaultDamaged)
        assertEquals(UnlockStep.DAMAGED, a.step)
        val b = flow()
        b.useFingerprint()
        finger.answer(FingerprintResult.Rollback)
        assertEquals(UnlockStep.ROLLBACK, b.step)
    }

    @Test
    fun choosingThePatternChangesNothing() {
        val f = flow()
        f.useFingerprint()
        finger.answer(FingerprintResult.UsePattern)
        assertTrue(f.fingerprintOffered)
        assertNull(f.fingerprintNotice)
        assertEquals(UnlockStep.ENTER, f.step)
    }

    @Test
    fun oneSecondPromptIsNotStackedAndLeavingClosesIt() {
        val f = flow()
        f.useFingerprint()
        f.useFingerprint()
        assertEquals(1, finger.prompts)
        f.stop()
        assertEquals(1, finger.cancelled)
    }

    @Test
    fun aFingerprintUnlockIsAProCheckpointToo() {
        var opened = 0
        val f = UnlockFlow(
            VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() },
            onUnlocked = { vault, _ -> unlocked += vault },
            fingerprint = finger,
            onVaultOpened = { opened++ },
        ).also { it.start() }
        f.useFingerprint()
        finger.answer(FingerprintResult.Opened(AppVaults.open(fs)))
        assertEquals(1, opened)
        unlocked.single().lock()
    }
}
