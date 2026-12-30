package com.cairnlabs.core.pro

import com.cairnlabs.core.io.FailingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.VaultFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P11.1b: the status and its changes (plan §3.3, §3.5, §6.2). */
class ProModelTest {

    private val fs = MemoryFileSystem()
    private val clock = FakeProClock()
    private val play = FakePurchaseStore()
    private val hash = List(32) { 5.toByte() }

    private fun model(on: VaultFileSystem = fs) = ProModel(ProStore(on), clock, play)

    private fun listed(status: PlayStatus) = PlayAnswer.Ok(status, hash)

    private fun trialOver(m: ProModel) {
        m.startTrial()
        clock.pass(ProRules.TRIAL_MS)
        m.checkpoint()
    }

    @Test
    fun aNewInstallIsFreeUntilSomethingStartsTheTrial() {
        val m = model()
        assertEquals(ProStatus.Free, m.status.value)
        m.checkpoint()
        assertEquals(ProStatus.Free, m.status.value, "a checkpoint alone starts nothing")
        assertEquals(emptyList(), fs.allFiles())
    }

    @Test
    fun aRestoreOfAnOldVaultEndsTheTrialAtOnce() {
        val m = model()
        m.startTrialAt(clock.wall - 10 * ProRules.DAY_MS)
        assertFalse(m.status.value.hasPro)
        assertTrue(ProStore(fs).read().proEnded)
        assertEquals(ProAtUnlock(lastDay = false, trialEnded = true), m.atUnlock(), "the trial-ended sheet is still due once")
    }

    @Test
    fun aRestoreOfAnEmptyVaultGetsAFullTrial() {
        val m = model()
        m.startTrial()
        assertEquals(ProStatus.Trial(ProRules.TRIAL_MS), m.status.value)
    }

    @Test
    fun setupStartsTheTrialOnceAndItOutlivesTheProcess() {
        model().startTrial()
        val start = clock.wall
        clock.pass(60_000)
        val again = model()
        assertEquals(ProStatus.Trial(ProRules.TRIAL_MS), again.status.value, "as last counted")
        again.startTrial()
        again.checkpoint()
        assertEquals(start, ProStore(fs).read().trialStartWall)
        assertEquals(ProStatus.Trial(ProRules.TRIAL_MS - 60_000), again.status.value)
    }

    @Test
    fun theFirstUnlockStartsTheTrialForAVaultWithNoProFile() {
        val m = model()
        m.onVaultOpened()
        assertEquals(ProStatus.Trial(ProRules.TRIAL_MS), m.status.value)
        clock.pass(1_000)
        m.onVaultOpened()
        assertEquals(ProStatus.Trial(ProRules.TRIAL_MS - 1_000), m.status.value, "and a later one only counts")
    }

    @Test
    fun aDamagedFileGivesAFreshTrialAtTheNextUnlock() {
        trialOver(model())
        fs.writeDurably("pro", ByteArray(80))
        val m = model()
        assertEquals(ProStatus.Free, m.status.value)
        m.onVaultOpened()
        assertEquals(ProStatus.Trial(ProRules.TRIAL_MS), m.status.value)
    }

    @Test
    fun trialToFree() {
        val m = model()
        trialOver(m)
        assertEquals(ProStatus.Free, m.status.value)
        assertFalse(m.status.value.hasPro)
        m.onVaultOpened()
        assertEquals(ProStatus.Free, m.status.value, "an unlock never restarts it")
    }

    @Test
    fun trialToPro() {
        val m = model()
        m.startTrial()
        m.buy()
        assertEquals(ProStatus.Pro, m.status.value)
        clock.pass(10 * ProRules.TRIAL_MS)
        m.checkpoint()
        assertEquals(ProStatus.Pro, model().status.value, "kept across launches, offline")
    }

    @Test
    fun pendingToPro() {
        val m = model()
        trialOver(m)
        play.onBuy = listed(PlayStatus.PENDING)
        m.buy()
        assertEquals(ProStatus.Pending, m.status.value)
        assertFalse(m.status.value.hasPro, "not Pro until Play confirms")
        play.onRestore = listed(PlayStatus.OWNED)
        m.restorePurchases()
        assertEquals(ProStatus.Pro, m.status.value)
        assertEquals(hash, ProStore(fs).read().purchaseTokenHash)
    }

    @Test
    fun aPurchasePendingDuringTheTrialLeavesTheTrialOn() {
        val m = model()
        m.startTrial()
        play.onBuy = listed(PlayStatus.PENDING)
        m.buy()
        assertTrue(m.status.value is ProStatus.Trial)
        assertEquals(PlayStatus.PENDING, ProStore(fs).read().playStatus)
        clock.pass(ProRules.TRIAL_MS)
        m.checkpoint()
        assertEquals(ProStatus.Pending, m.status.value)
    }

    @Test
    fun proIsNeverRemovedWithoutAnOkAnswer() {
        val m = model()
        trialOver(m)
        m.buy()
        play.onRestore = PlayAnswer.NoAnswer
        m.restorePurchases()
        play.onBuy = PlayAnswer.NoAnswer // an error, or the owner closed the sheet
        m.buy()
        assertEquals(ProStatus.Pro, m.status.value)
        assertEquals(ProStatus.Pro, model().status.value)
    }

    @Test
    fun anOkAnswerWithoutThePurchaseTakesProAway() {
        val m = model()
        trialOver(m)
        m.buy()
        play.onRestore = PlayAnswer.Ok(PlayStatus.NONE, hash)
        m.restorePurchases()
        assertEquals(ProStatus.Free, m.status.value)
        assertEquals(null, ProStore(fs).read().purchaseTokenHash)
    }

    @Test
    fun aRefundDuringTheTrialFallsBackToTheTrial() {
        val m = model()
        m.startTrial()
        m.buy()
        play.onRestore = PlayAnswer.Ok(PlayStatus.NONE)
        m.restorePurchases()
        assertEquals(ProStatus.Trial(ProRules.TRIAL_MS), m.status.value)
    }

    @Test
    fun theGateFollowsTheStatusForEveryFeature() {
        val m = model()
        for (f in ProFeature.entries) assertFalse(m.gate.allows(f))
        m.startTrial()
        for (f in ProFeature.entries) assertTrue(m.gate.allows(f))
        clock.pass(ProRules.TRIAL_MS)
        m.checkpoint()
        for (f in ProFeature.entries) assertFalse(m.gate.allows(f))
        m.buy()
        for (f in ProFeature.entries) assertTrue(m.gate.allows(f))
    }

    @Test
    fun aFileThatCannotBeWrittenDoesNotThrow() {
        val failing = FailingFileSystem(fs)
        val m = model(failing)
        failing.failWrites = true
        m.startTrial()
        assertTrue(m.status.value is ProStatus.Trial)
    }
}
