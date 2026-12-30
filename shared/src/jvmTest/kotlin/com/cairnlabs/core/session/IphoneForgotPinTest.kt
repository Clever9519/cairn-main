package com.cairnlabs.core.session

import com.cairnlabs.core.AppHost
import com.cairnlabs.core.AppNav
import com.cairnlabs.core.AppNavHost
import com.cairnlabs.core.backup.auto.AutoBackupStateStore
import com.cairnlabs.core.backup.auto.iphoneBackupSets
import com.cairnlabs.core.backup.auto.iphoneRepairFlow
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.crypto.Argon2idCalibration
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setDuressSecret
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.firstrun.RepairSession
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.unlock.FakeUnlockPlatform
import com.cairnlabs.core.unlock.LockoutPolicy
import com.cairnlabs.core.unlock.RefusedChoiceWait
import com.cairnlabs.core.unlock.RepairReason
import com.cairnlabs.core.unlock.RepairStep
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import java.io.File
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Forgot PIN" on the iPhone refuses a new PIN that opens something else, with Change PIN's words and wait, and never erases by it
 * (Owner, 2026-12-29; the rule itself is proved in `RepairChoiceTest`). Its own wiring ([iphoneRepairFlow]) and its own pages'
 * model ([RepairSession]), on a real vault.
 */
class IphoneForgotPinTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val fs = MemoryFileSystem()
    private val platform = FakeUnlockPlatform()
    private val wait = RefusedChoiceWait()
    private var counterDamaged = 0
    private val duressPin = "46461739".encodeToByteArray()
    private val newPin = "83920571".encodeToByteArray()

    private inline fun <reified T> played(crossinline answer: (String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { proxy, method, args ->
            val given = args ?: emptyArray()
            answer(method.name, given) ?: run {
                check(method.isDefault) { "${method.name} is not played here" }
                InvocationHandler.invokeDefault(proxy, method, *given)
            }
        } as T

    /** What waits for the worker while [queued] is on, and what the app calls when it is left. */
    private val tasks = mutableListOf<() -> Unit>()
    private var queued = false
    private var left: () -> Unit = {}

    private fun session(): RepairSession {
        val noBackup = MemoryFileSystem()
        val sets = iphoneBackupSets(BackupSetStore(noBackup), AutoBackupStateStore(noBackup), { 1L }, {})
        val host = played<AppHost> { name, args ->
            when (name) {
                "newRepairFlow" -> iphoneRepairFlow(
                    fs, sets, platform, { if (queued) tasks += it else it() }, { it() }, { Argon2idCalibration(AppVaults.PARAMETERS, 1, 1, false, false, true) },
                    args[0] as RepairReason, { it.vault.lock() }, { _, _ -> }, { counterDamaged++ }, wait,
                )
                "getBackground" -> { heard: () -> Unit ->
                    left = heard
                    val remove: () -> Unit = {}
                    remove
                }
                else -> null
            }
        }
        val nav = AppNav(played<AppNavHost> { name, _ -> if (name == "vaultExists") true else if (name == "isUnlocked" || name == "lockedShareShown" || name == "getHasFilePicker") false else null })
        return RepairSession(host, nav, RepairReason.FORGOT) { false }
    }

    private fun phone() {
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.create(fs).use { v ->
            RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 5 + 3).toByte() }).use { v.setUpDecoy("58392047".encodeToByteArray(), it, AppVaults.hardware) }
            v.setDuressSecret(duressPin, AppVaults.hardware)
        }
    }

    private fun RepairSession.words() = flow.phraseEntered(AppVaults.phrase().use { it.words() })

    private fun RepairSession.choose(pin: ByteArray) {
        flow.entered(SecretBytes.of(pin))
        if (flow.warned) flow.useAnyway()
        flow.confirmed(SecretBytes.of(pin))
    }

    private fun failures() = (VaultStoreV2(fs).readAttempts() as AttemptsState.Known).failedAttempts

    @Test
    fun itIsSaidByTheDotsAndTheWaitUnderThePad() {
        phone()
        val s = session()
        assertNull(s.wordsNotice())
        s.words()
        s.choose(duressPin)
        assertEquals("Choose another pattern or PIN.", s.secret.hint?.line)
        assertNull(s.secret.waitingLine(), "four free tries")
        repeat(LockoutPolicy.FREE_ATTEMPTS) { s.choose(duressPin) }
        assertEquals("Choose another pattern or PIN.", s.secret.hint?.line)
        assertEquals("Too many wrong attempts. Try again in 0:30.", s.secret.waitingLine())
        s.close()
        // Cancel and "Forgot PIN" again: the same wait, over the words.
        val again = session()
        assertEquals("Too many wrong attempts. Try again in 0:30.", again.wordsNotice())
        platform.lockoutClock.sinceBoot += 30_000
        assertNull(again.wordsNotice())
        again.words()
        again.choose(newPin)
        VaultStoreV2(fs).unlock(newPin, AppVaults.hardware).use { assertEquals(false, it.openedByDuress) }
        again.close()
    }

    @Test
    fun fromTenOnTheWordsAreAskedAgainWithTheWaitAndWhy() {
        phone()
        for ((used, now) in listOf(9L to 10L, 10L to 10L, 19L to 19L)) {
            VaultStoreV2(fs).writeAttempts(AttemptsState.Known(failedAttempts = used))
            val s = session()
            s.words()
            s.choose(duressPin)
            assertEquals(RepairStep.PHRASE, s.flow.step)
            assertEquals("Choose another pattern or PIN. Too many wrong attempts. Try again in 1:00:00.", s.wordsNotice(), "auto-wipe is not named")
            assertEquals(now, failures())
            s.close()
        }
    }

    /** The app is left while the new PIN is checked: the words again, with the wait and not the answer, and nothing typed is left. */
    @Test
    fun leavingWhileItIsCheckedSaysNothingOfTheAnswer() {
        phone()
        VaultStoreV2(fs).writeAttempts(AttemptsState.Known(failedAttempts = 9))
        val s = session()
        s.words()
        queued = true
        s.choose(duressPin)
        assertEquals(RepairStep.REPAIRING, s.flow.step)
        left()
        while (tasks.isNotEmpty()) tasks.removeAt(0)()
        assertEquals(RepairStep.PHRASE, s.flow.step)
        assertEquals("Too many wrong attempts. Try again in 1:00:00.", s.wordsNotice())
        assertEquals(false, s.words.complete || s.flow.choice.hasFirst)
        assertEquals(10L, failures())
        s.close()
    }

    /** All twelve words typed, before "Continue" and while they are checked: gone when the app is left. */
    @Test
    fun typedWordsGoWhenTheAppIsLeft() {
        phone()
        val s = session()
        fun type() = AppVaults.phrase().use { it.words() }.forEachIndexed { i, word ->
            s.words.select(i)
            s.words.take(word)
        }
        type()
        assertTrue(s.words.complete)
        left()
        assertEquals(false, s.words.complete)
        assertNull(s.words.wordAt(0))
        type()
        queued = true
        s.submitWords()
        assertTrue(s.flow.checking)
        left()
        while (tasks.isNotEmpty()) tasks.removeAt(0)()
        assertEquals(RepairStep.PHRASE, s.flow.step)
        assertEquals(false, s.words.complete)
        s.close()
    }

    @Test
    fun aDamagedCounterStandsTheAutoWipeDown() {
        phone()
        fs.writeDurably("vault/vault.attempts", ByteArray(32) { 9 })
        val s = session()
        s.words()
        s.choose(duressPin)
        assertEquals(1, counterDamaged)
        s.close()
    }

    @Test
    fun theHostAndThePagesUseIt() {
        val made = File("src/iosMain/kotlin/com/cairnlabs/core/IosAppHost.kt").readText().substringAfter("override fun newRepairFlow(").substringBefore("override fun ")
        assertTrue("onCounterDamaged = ::disarmWipe, refusedWait = refusedRepairWait" in made)
        assertTrue("private val refusedRepairWait = com.cairnlabs.core.unlock.RefusedChoiceWait()" in made, "one for every reset")
        val screens = File("../iosApp/Cairn/Screens")
        val steps = File(screens, "Recovery.swift").readText().substringAfter("private struct RepairSteps")
        assertTrue("notice: { session.wordsNotice() }" in steps)
        val page = File(screens, "RecoveryChrome.swift").readText().substringAfter("struct RecoveryWordsPage").substringBefore("struct WordGrid")
        assertTrue("TimelineView(.periodic(from: .now, by: 0.5))" in page && "if let line = notice() { NoticeLine(text: line) }" in page)
    }
}
