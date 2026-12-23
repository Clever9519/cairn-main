package com.cairnlabs.core.unlock

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.VaultEraser
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P5.4c: when the auto-wipe fires on the unlock screen, and when it must not (spec §2.1, §8 rule 2). */
class AutoWipeTest {

    private lateinit var fs: MemoryFileSystem
    private val platform = FakeUnlockPlatform()
    private var armed = true
    private var erased = 0
    private var damagedSeen = 0
    private val unlocked = mutableListOf<UnlockedVaultV2>()

    private val wipe = object : AutoWipe {
        override fun isArmed() = armed
        override fun erase(): Boolean = VaultEraser(fs, deleteKeys = {}).erase()
    }

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        AppVaults.create(fs).lock()
    }

    private fun flow() = UnlockFlow(
        VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() },
        onUnlocked = { v, _ -> unlocked += v },
        onDamaged = { damagedSeen++ },
        autoWipe = wipe,
        onErased = { erased++ },
    ).also { it.start() }

    /** As if [n] wrong guesses had already been made, with their delay over. */
    private fun failuresSoFar(n: Long) = VaultStoreV2(fs).writeAttempts(AttemptsState.Known(failedAttempts = n))

    private fun wrong() = SecretBytes.of(AppVaults.wrongPattern)

    @Test
    fun theTwentiethWrongGuessErasesTheVault() {
        failuresSoFar(19)
        val f = flow()
        assertTrue(f.wipeArmed)
        f.submit(wrong())
        assertEquals(1, erased)
        assertFalse(VaultStoreV2(fs).exists())
    }

    @Test
    fun theNineteenthDoesNot() {
        failuresSoFar(18)
        flow().submit(wrong())
        assertEquals(0, erased)
        assertTrue(VaultStoreV2(fs).exists())
    }

    @Test
    fun offOrDisarmedItNeverFires() {
        armed = false
        failuresSoFar(40)
        val f = flow()
        assertFalse(f.wipeArmed)
        f.submit(wrong())
        assertEquals(0, erased)
        assertTrue(VaultStoreV2(fs).exists())
    }

    @Test
    fun aDamagedCounterNeverArmsItAndSaysSo() {
        // Spec §8 rule 2: the 10 failures a damaged counter becomes are not real.
        fs.writeDurably("vault/vault.attempts", ByteArray(32) { 9 })
        val f = flow()
        assertEquals(1, damagedSeen, "the host disarms the wipe on this")
        platform.lockoutClock.sinceBoot += f.remainingMs()
        f.submit(wrong())
        assertEquals(0, erased)
    }

    @Test
    fun aDamagedHeaderNeverErasesEvenAtTwenty() {
        failuresSoFar(19)
        val header = fs.readBytes("vault/vault.hdr")
        header[200] = (header[200].toInt() xor 1).toByte()
        fs.writeDurably("vault/vault.hdr", header)
        val f = flow()
        f.submit(wrong())
        assertEquals(UnlockStep.DAMAGED, f.step)
        assertEquals(0, erased)
        assertTrue(fs.exists("vault/vault.hdr"), "the recovery phrase may still open it")
    }

    @Test
    fun theRightPatternAtTwentyStillOpens() {
        failuresSoFar(19)
        flow().submit(SecretBytes.of(AppVaults.pattern))
        assertEquals(1, unlocked.size)
        assertEquals(0, erased)
        unlocked.single().lock()
    }

    @Test
    fun theTriesLeftBeforeAWaitCountTheOneThatStartsIt() {
        // FEEDBACK 2026-11-25: it said one fewer than the tries really left. 4 free; the 5th wrong guess starts the wait.
        assertEquals("Wrong PIN. 4 more tries before a wait.", com.cairnlabs.core.ui.wrongText("PIN", 1))
        assertEquals("Wrong PIN. 1 more try before a wait.", com.cairnlabs.core.ui.wrongText("PIN", 4))
        assertEquals(0L, LockoutPolicy.delayAfter(4), "the 4th wrong guess still costs nothing")
        assertTrue(LockoutPolicy.delayAfter(5) > 0, "the 5th starts the wait")
        assertEquals("Wrong PIN.", com.cairnlabs.core.ui.wrongText("PIN", 5))
    }

    @Test
    fun theScreenWarnsAsItNears() {
        val ui = com.cairnlabs.core.ui.wrongText("pattern", 15, wipeArmed = true)
        assertEquals("Wrong pattern. 5 more wrong tries erase the vault.", ui)
        assertEquals("Wrong pattern. One more wrong try erases the vault.", com.cairnlabs.core.ui.wrongText("pattern", 19, wipeArmed = true))
        assertEquals("Wrong pattern.", com.cairnlabs.core.ui.wrongText("pattern", 19, wipeArmed = false))
        // From 15 on every wrong guess starts an hour's wait; the warning must show with the countdown.
        assertEquals(
            "Too many wrong attempts. Try again in 59:57. One more wrong try erases the vault.",
            com.cairnlabs.core.ui.lockedText(3_597_000, 19, wipeArmed = true),
        )
        assertEquals("Too many wrong attempts. Try again in 0:30.", com.cairnlabs.core.ui.lockedText(30_000, 5, wipeArmed = true))
    }
}
