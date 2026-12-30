package com.cairnlabs.core.unlock

import com.cairnlabs.core.crypto.GuessSpentException
import com.cairnlabs.core.crypto.HardwareSecretTemporarilyUnavailableException
import com.cairnlabs.core.crypto.HardwareSecretUnavailableException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame

/**
 * [AttemptCounter]'s rule for what stays counted (P5.3 decision 2; P33.4 decision 2): a wrong guess and
 * [GuessSpentException] stay counted; every other failure puts the count back.
 */
class AttemptCounterTest {

    private val fs = MemoryFileSystem()
    private val store = VaultStoreV2(fs)
    private val counter = AttemptCounter(store, FakeLockoutClock())

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        AppVaults.create(fs).lock()
    }

    private fun failures() = (store.readAttempts() as AttemptsState.Known).failedAttempts

    @Test
    fun aWrongGuessStaysCounted() {
        val r = counter.guess<Unit> { throw WrongCredentialException(WrongCredentialException.Credential.PATTERN) }
        assertIs<AttemptCounter.Result.Wrong>(r)
        assertEquals(1, failures())
    }

    @Test
    fun aGuessTheHardwareAlreadyAnsweredStaysCountedButIsNotCalledWrong() {
        val spent = GuessSpentException(IllegalStateException())
        val r = assertIs<AttemptCounter.Result.NotAGuess>(counter.guess<Unit> { throw spent })
        assertSame(spent, r.cause)
        assertEquals(1, r.state.failedAttempts, "the screen is shown the counted state")
        assertEquals(1, failures(), "it stays counted")
    }

    @Test
    fun everyOtherFailurePutsTheCountBack() {
        counter.guess<Unit> { throw WrongCredentialException(WrongCredentialException.Credential.PATTERN) }
        val others = listOf(
            HardwareSecretUnavailableException(),
            HardwareSecretTemporarilyUnavailableException(),
            IllegalStateException("anything else"),
        )
        for (e in others) {
            var countedWhileEvaluating = -1L
            val r = assertIs<AttemptCounter.Result.NotAGuess>(counter.guess<Unit> { countedWhileEvaluating = failures(); throw e })
            assertEquals(2, countedWhileEvaluating, "written first, as always")
            assertSame(e, r.cause)
            assertEquals(1, r.state.failedAttempts)
            assertEquals(1, failures(), "${e::class.simpleName} is put back")
        }
    }
}
