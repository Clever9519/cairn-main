package com.cairnlabs.core.unlock

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.secretOpensAnySlot
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * P15.1 fix round (coordinator ruling on review C1 and I4): every new pattern or
 * PIN is refused if it opens any slot, and every such check is counted exactly
 * like an unlock guess, in a parent and in a decoy alike.
 */
class NewSecretCheckTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val platform = FakeUnlockPlatform()
    private val decoyPin = "58392047".encodeToByteArray()
    private val newPin = "83920571".encodeToByteArray()

    /** A parent opened with [AppVaults.pattern], and its decoy opened with [decoyPin]. */
    private fun withDecoy(): MemoryFileSystem {
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.create(fs).use { v ->
            RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 5 + 3).toByte() }).use { p -> v.setUpDecoy(decoyPin, p, AppVaults.hardware) }
        }
        return fs
    }

    private fun failures(fs: MemoryFileSystem) = (VaultStoreV2(fs).readAttempts() as AttemptsState.Known).failedAttempts

    private fun gate(fs: MemoryFileSystem, wipe: AutoWipe = AutoWipe.Off) =
        NewSecretCheck(AttemptCounter(VaultStoreV2(fs), platform.lockoutClock), wipe)

    private fun inUse(v: UnlockedVaultV2, secret: ByteArray) = v.secretOpensAnySlot(secret, AppVaults.hardware)

    @Test
    fun aRefusalCountsAndAnAcceptanceRestoresTheCount() {
        val fs = withDecoy()
        AppVaults.open(fs).use { v ->
            val g = gate(fs)
            var countedBeforeEvaluating = -1L
            val refused = g.check { countedBeforeEvaluating = failures(fs); inUse(v, decoyPin) }
            assertIs<NewSecretCheck.Outcome.Refused>(refused)
            assertEquals(1L, countedBeforeEvaluating, "the attempt is written first")
            assertEquals(1L, failures(fs), "a refused secret stays counted")
            assertIs<NewSecretCheck.Outcome.Accepted>(g.check { inUse(v, newPin) })
            assertEquals(1L, failures(fs), "an accepted one puts the count back, as a slot opening does")
        }
    }

    @Test
    fun aDelayIsEnforcedAndNothingIsCheckedDuringIt() {
        val fs = withDecoy()
        AppVaults.open(fs).use { v ->
            val g = gate(fs)
            repeat(LockoutPolicy.FREE_ATTEMPTS + 1) { assertIs<NewSecretCheck.Outcome.Refused>(g.check { inUse(v, decoyPin) }) }
            var ran = false
            val waiting = g.check { ran = true; false }
            assertIs<NewSecretCheck.Outcome.Waiting>(waiting)
            assertFalse(ran, "nothing is evaluated while the wait runs")
            assertEquals(LockoutPolicy.FREE_ATTEMPTS + 1L, failures(fs))
            val status = NewSecretCheck.Status(platform.lockoutClock).apply { show(waiting.state, armed = false) }
            assertTrue(status.remainingMs() > 0, "the screen shows the wait")
        }
    }

    @Test
    fun theSameInADecoyAsInItsParent() {
        val fs = withDecoy()
        val parent = AppVaults.open(fs).use { v -> gate(fs).check { inUse(v, decoyPin) }::class }
        val decoy = VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).use { d -> gate(fs).check { inUse(d, AppVaults.pattern) }::class }
        assertEquals(parent, decoy)
        assertEquals(NewSecretCheck.Outcome.Refused::class, decoy)
        assertEquals(2L, failures(fs))
    }

    @Test
    fun theLastRefusedTryErasesWhenTheAutoWipeIsOn() {
        val fs = withDecoy()
        var erased = 0
        val wipe = object : AutoWipe {
            override fun isArmed() = true
            override fun erase(): Boolean { erased++; return true }
        }
        VaultStoreV2(fs).writeAttempts(AttemptsState.Known(failedAttempts = AutoWipe.AFTER_FAILURES - 1))
        AppVaults.open(fs).use { v ->
            assertIs<NewSecretCheck.Outcome.Erased>(gate(fs, wipe).check { inUse(v, decoyPin) })
        }
        assertEquals(1, erased)
    }

    // ---- Change pattern or PIN (review I4) ------------------------------------------

    private val handedOut = mutableListOf<SecretBytes>()
    private fun secret(b: ByteArray) = SecretBytes.of(b).also { handedOut += it }

    private fun change(v: UnlockedVaultV2, fs: MemoryFileSystem, current: ByteArray, next: ByteArray, kind: UnlockKind = UnlockKind.PIN): ChangeSecretFlow {
        val f = ChangeSecretFlow(VaultStoreV2(fs), UnlockKindStore(fs), platform, v, { it() }, { it() }, onDamaged = {}).also { it.start() }
        f.submitCurrent(secret(current))
        assertEquals(ChangeStep.ENTER, f.step)
        f.choose(kind)
        f.entered(secret(next))
        if (f.step == ChangeStep.WARNINGS) f.useAnyway()
        f.confirmed(secret(next))
        return f
    }

    @Test
    fun changePinRefusesTheDecoysSecretAndCountsIt() {
        val fs = withDecoy()
        AppVaults.open(fs).use { v ->
            val f = change(v, fs, AppVaults.pattern, decoyPin)
            assertEquals(ChangeStep.ENTER, f.step)
            assertTrue(f.inUse)
            assertEquals(1L, failures(fs))
            f.entered(secret(newPin))
            if (f.step == ChangeStep.WARNINGS) f.useAnyway()
            f.confirmed(secret(newPin))
            assertEquals(ChangeStep.DONE, f.step)
            assertFalse(f.inUse)
        }
        VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).use { d -> assertTrue(d.manifest.children.isEmpty(), "the decoy PIN still opens the decoy") }
        VaultStoreV2(fs).unlock(newPin, AppVaults.hardware).use { a -> assertEquals(1, a.manifest.children.size, "the parent took the new PIN") }
        assertTrue(handedOut.all { it.isClosed })
    }

    @Test
    fun changePinInADecoyRefusesTheParentsSecretTheSameWay() {
        val fs = withDecoy()
        VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).use { d ->
            val f = change(d, fs, decoyPin, AppVaults.pattern, UnlockKind.PATTERN)
            assertEquals(ChangeStep.ENTER, f.step)
            assertTrue(f.inUse)
            f.dispose()
        }
        assertEquals(1L, failures(fs), "counted, so it is no cheaper than a guess at the unlock screen")
        AppVaults.open(fs).close()
        assertTrue(runCatching { VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).close() }.isSuccess, "nothing was changed")
        assertFalse(runCatching { VaultStoreV2(fs).unlock(newPin, AppVaults.hardware) }.exceptionOrNull() !is WrongCredentialException)
        assertTrue(handedOut.all { it.isClosed })
    }
}
