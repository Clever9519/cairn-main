package com.cairnlabs.core.unlock

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P5.4 decision 2: changing the pattern or PIN from Settings. */
class ChangeSecretFlowTest {

    private lateinit var fs: MemoryFileSystem
    private lateinit var vault: UnlockedVaultV2
    private val platform = FakeUnlockPlatform()
    private val handedOut = mutableListOf<SecretBytes>()
    private val newPin = "83920571".encodeToByteArray()

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        vault = AppVaults.create(fs)
        UnlockKindStore(fs).write(UnlockKind.PATTERN)
    }

    @AfterTest
    fun tearDown() = vault.close()

    private var damagedSeen = 0

    private fun flow(files: com.cairnlabs.core.io.VaultFileSystem = fs) = ChangeSecretFlow(
        VaultStoreV2(files), UnlockKindStore(files), platform, vault, { it() }, { it() }, onDamaged = { damagedSeen++ },
    ).also { it.start() }

    /**
     * P8.8, spec §8 rule 2: a counter found damaged here is reset to failures
     * that never happened, exactly as on the unlock screen, so the app must be
     * told here too or those failures count towards the auto-wipe.
     */
    @Test
    fun aDamagedCounterFoundHereIsReportedSoTheAutoWipeStandsDown() {
        fs.writeDurably("vault/vault.attempts", ByteArray(32) { 9 })
        val f = flow()
        assertEquals(1, damagedSeen)
        assertEquals(LockoutPolicy.DAMAGED_FAILED_ATTEMPTS, failures())
        assertEquals(LockoutPolicy.LONGEST_MS, f.remainingMs())
    }

    /** P8.8: full storage or a failing disk must not crash this screen either. */
    @Test
    fun aCounterThatCannotBeWrittenRefusesTheCurrentPatternWithoutCrashing() {
        fs.delete("vault/vault.attempts")
        val failing = com.cairnlabs.core.io.FailingFileSystem(fs).apply { failWrites = true }
        val f = flow(failing) // threw on the worker thread before P8.8
        f.submitCurrent(secret(AppVaults.pattern))
        assertTrue(f.tryAgain)
        assertEquals(ChangeStep.CURRENT, f.step, "a guess that cannot be counted is not evaluated")
    }

    private fun secret(bytes: ByteArray) = SecretBytes.of(bytes).also { handedOut += it }
    private fun failures() = (VaultStoreV2(fs).readAttempts() as AttemptsState.Known).failedAttempts

    @Test
    fun p28APatternOwnerOpensOnThePatternPadAndAScreenReaderKeepsThePinPad() {
        val f = flow()
        f.submitCurrent(secret(AppVaults.pattern))
        assertEquals(ChangeStep.ENTER, f.step)
        assertEquals(UnlockKind.PATTERN, f.choice.kind)
        f.choose(UnlockKind.PIN)
        f.entered(secret(newPin))
        f.startOver()
        assertEquals(ChangeStep.ENTER, f.step)
        assertEquals(UnlockKind.PATTERN, f.choice.kind, "start over goes back to the owner's own pad")
        f.dispose()
        platform.screenReader = true
        val g = flow()
        g.submitCurrent(secret(AppVaults.pattern))
        assertEquals(UnlockKind.PIN, g.choice.kind)
        g.dispose()
    }

    @Test
    fun p27StartsOnThePinPadAndTheRepeatContinuesAtTheFirstLength() {
        val f = flow()
        f.submitCurrent(secret(AppVaults.pattern))
        assertEquals(ChangeStep.ENTER, f.step)
        f.choose(UnlockKind.PIN)
        assertEquals(UnlockKind.PIN, f.choice.kind)
        assertNull(f.repeatContinuesAt)
        f.entered(secret(newPin))
        assertEquals(newPin.size, f.repeatContinuesAt)
        f.dispose()
        assertFalse(f.choice.hasFirst, "Cancel from the repeat holds no secret")
        assertTrue(handedOut.all { it.isClosed })
    }

    @Test
    fun theRightCurrentPatternThenANewPinChangesIt() {
        val f = flow()
        f.submitCurrent(secret(AppVaults.pattern))
        assertEquals(ChangeStep.ENTER, f.step)
        f.choose(UnlockKind.PIN)
        f.entered(secret(newPin))
        f.confirmed(secret(newPin))
        assertEquals(ChangeStep.DONE, f.step)

        VaultStoreV2(fs).unlock(newPin, AppVaults.hardware).close()
        assertFailsWith<WrongCredentialException> { AppVaults.open(fs) }
        assertEquals(UnlockKind.PIN, UnlockKindStore(fs).read())
        assertTrue(handedOut.all { it.isClosed })
        assertTrue(!vault.isLocked, "the open vault stays open")
    }

    /**
     * P14.7: the current PIN is checked against this vault's own slot. A
     * decoy's PIN opens the decoy, not this vault, so it must not pass here.
     */
    @Test
    fun aDecoysPinIsNotThisVaultsCurrentPin() {
        val decoyPin = "1379".encodeToByteArray()
        com.cairnlabs.core.engine.v2.TestVaultsV2.otherPhrase().use { p -> vault.setUpDecoy(decoyPin, p, AppVaults.hardware) }
        val f = flow()
        f.submitCurrent(secret(decoyPin))
        assertEquals(ChangeStep.CURRENT, f.step)
        assertTrue(f.wrong)
        assertEquals(1, failures())
        VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).use { assertTrue(it.area != vault.area, "the decoy is untouched") }
    }

    @Test
    fun aWrongCurrentPatternIsCountedAndDelayedLikeTheUnlockScreen() {
        val f = flow()
        repeat(5) { f.submitCurrent(secret(AppVaults.wrongPattern)) }
        assertEquals(5, failures())
        assertEquals(30_000, f.remainingMs())
        f.submitCurrent(secret(AppVaults.pattern))
        assertEquals(ChangeStep.CURRENT, f.step, "refused during the delay")
        platform.lockoutClock.sinceBoot += 30_000
        f.submitCurrent(secret(AppVaults.pattern))
        assertEquals(ChangeStep.ENTER, f.step)
        // Spec v2 §11 (P14.7): the right one does not clear the shared count; it falls by one every 2 hours.
        assertEquals(5, failures(), "the right one keeps the shared count, its delay ended")
        assertEquals(0, f.remainingMs())
    }

    @Test
    fun aDelayStartedOnTheUnlockScreenAppliesHereToo() {
        val unlock = UnlockFlow(VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, { _, _ -> })
        unlock.start()
        repeat(5) { unlock.submit(secret(AppVaults.wrongPattern)) }
        assertEquals(30_000, flow().remainingMs())
    }

    @Test
    fun theCurrentPatternIsCountedBeforeItIsChecked() {
        var seen: Long? = null
        platform.onKeyUse = { if (seen == null) seen = failures() }
        flow().submitCurrent(secret(AppVaults.pattern))
        assertEquals(1, seen)
        assertEquals(0, failures())
    }

    @Test
    fun aBusyKeystoreWhileSavingCanBeRetried() {
        val f = flow()
        f.submitCurrent(secret(AppVaults.pattern))
        f.choose(UnlockKind.PIN)
        f.entered(secret(newPin))
        platform.busy = 1
        f.confirmed(secret(newPin))
        assertEquals(ChangeStep.FAILED, f.step)
        assertEquals(ChangeError.KEYSTORE_BUSY, f.error)
        AppVaults.open(fs).close() // the old one still works
        f.retry()
        assertEquals(ChangeStep.DONE, f.step)
    }

    @Test
    fun aVaultThatLockedMeansNothingChanged() {
        val f = flow()
        f.submitCurrent(secret(AppVaults.pattern))
        f.choose(UnlockKind.PIN)
        f.entered(secret(newPin))
        vault.lock()
        f.confirmed(secret(newPin))
        assertEquals(ChangeError.LOCKED, f.error)
        assertTrue(handedOut.all { it.isClosed })
        AppVaults.open(fs).close()
    }

    @Test
    fun leavingWipesEverything() {
        val f = flow()
        f.submitCurrent(secret(AppVaults.pattern))
        f.choose(UnlockKind.PIN)
        f.entered(secret(newPin))
        f.dispose()
        assertTrue(handedOut.all { it.isClosed })
    }
}
