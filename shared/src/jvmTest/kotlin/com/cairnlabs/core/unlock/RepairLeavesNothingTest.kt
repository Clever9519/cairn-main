package com.cairnlabs.core.unlock

import com.cairnlabs.core.crypto.Argon2idCalibration
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.HardwareSecretTemporarilyUnavailableException
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.TestVaults
import com.cairnlabs.core.engine.VaultStore
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.LockoutV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setDuressSecret
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The twelve words and the new PIN of "Forgot PIN" are zeroes in memory once the app or the reset was left, whatever the repair that
 * was running answers (Owner, 2026-12-29). Before, they stayed when it ended in the question about damaged photos or in a failure.
 * The very arrays are looked at, taken from the flow by reflection.
 */
class RepairLeavesNothingTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val duressPin = "46461739".encodeToByteArray()
    private val newPin = "83920571".encodeToByteArray()

    /** One repair: the phone it runs on, what is chosen, and where it ends when nobody leaves. */
    private inner class Case(
        val name: String,
        val ends: RepairStep,
        val error: RepairError? = null,
        val pin: ByteArray = newPin,
        val words: () -> RecoveryPhrase = AppVaults::phrase,
        val v1: Boolean = false,
        val busy: Boolean = false,
        val calibrates: Boolean = true,
        val phone: (MemoryFileSystem, FakeUnlockPlatform) -> Unit = { _, _ -> },
        /** Already refused once, with the wait that brings. */
        val waits: Boolean = false,
    )

    private val cases = listOf(
        Case("the question about damaged photos", RepairStep.CONSENT, phone = { fs, _ ->
            val photo = AppVaults.open(fs).use { v -> v.paths.blob(v.addItem(AppVaults.photo(), AppVaults.source(AppVaults.content(3_000)), null).id) }
            fs.writeDurably(photo, fs.readBytes(photo).also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() })
        }),
        Case("a busy Keystore", RepairStep.FAILED, RepairError.KEYSTORE_BUSY, busy = true),
        Case("no memory", RepairStep.FAILED, RepairError.NOT_ENOUGH_MEMORY, calibrates = false),
        Case("no repair possible", RepairStep.FAILED, RepairError.UNREPAIRABLE, phone = { fs, _ -> fs.writeDurably("vault/vault.hdr", ByteArray(50)) }),
        // Without an index the words are not checked before the repair.
        Case("wrong words", RepairStep.PHRASE, RepairError.WRONG_PHRASE, words = AppVaults::wrongPhrase, phone = { fs, _ -> fs.delete("vault/index") }),
        Case("a refusal", RepairStep.ENTER, pin = duressPin),
        Case("a refusal that asks for the words", RepairStep.PHRASE, pin = duressPin, phone = { fs, p ->
            VaultStoreV2(fs).writeAttempts(LockoutV2.wrongGuess(9, 0, p.lockoutClock))
        }),
        Case("a wait", RepairStep.ENTER, waits = true, phone = { fs, p -> VaultStoreV2(fs).writeAttempts(LockoutV2.wrongGuess(5, 0, p.lockoutClock)) }),
        Case("a repair", RepairStep.REPAIRING),
        Case("a repair of an old vault", RepairStep.REPAIRING, v1 = true, words = TestVaults::phrase),
    )

    private class Queue : (() -> Unit) -> Unit {
        private val tasks = mutableListOf<() -> Unit>()
        override fun invoke(task: () -> Unit) { tasks += task }
        fun run() { while (tasks.isNotEmpty()) tasks.removeAt(0)() }
    }

    private fun Any.held(name: String): Any? = javaClass.getDeclaredField(name).let { it.isAccessible = true; it.get(this) }
    private fun RepairFlow.wordBytes() = held("phrase")!!.held("entropy")!!.held("bytes") as ByteArray
    private fun RepairFlow.pinBytes() = held("candidate")!!.held("bytes") as ByteArray

    private inner class Run(val case: Case) {
        val fs = MemoryFileSystem()
        val platform = FakeUnlockPlatform()
        val q = Queue()
        val opened = mutableListOf<UnlockedVaultV2>()
        var upgrades = 0
        val typed = mutableListOf<ByteArray>()
        val flow: RepairFlow

        init {
            UnlockKindStore(fs).write(UnlockKind.PIN)
            if (case.v1) {
                TestVaults.create(fs).lock()
            } else {
                AppVaults.create(fs).use { v ->
                    RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 5 + 3).toByte() }).use { v.setUpDecoy("58392047".encodeToByteArray(), it, AppVaults.hardware) }
                    v.setDuressSecret(duressPin, AppVaults.hardware)
                }
            }
            case.phone(fs, platform)
            val used = object : UnlockPlatform by platform {
                override fun deviceKeyForReset(): HardwareSecret =
                    if (case.busy) throw HardwareSecretTemporarilyUnavailableException() else platform.deviceKeyForReset()
            }
            flow = RepairFlow(
                VaultStoreV2(fs), UnlockKindStore(fs), used, q, { it() },
                { if (case.calibrates) Argon2idCalibration(AppVaults.PARAMETERS, 1, 1, false, false, true) else throw com.cairnlabs.core.crypto.Argon2idCalibrationException("none") },
                RepairReason.DAMAGED, onRepaired = { opened += it.vault }, legacy = VaultStore(fs),
                onUpgrade = { v, s ->
                    upgrades++
                    v.lock()
                    s.close()
                },
            )
            flow.start()
            flow.phraseEntered(case.words().use { it.words() })
            q.run()
            if (case.waits) {
                choose(duressPin)
                q.run()
                assertTrue(flow.status.remainingMs() > 0, case.name)
            }
            choose(case.pin)
            assertEquals(RepairStep.REPAIRING, flow.step, case.name)
        }

        private fun secret(bytes: ByteArray) = bytes.copyOf().let { typed += it; SecretBytes.adopt(it) }

        private fun choose(pin: ByteArray) {
            flow.entered(secret(pin))
            if (flow.warned) flow.useAnyway()
            flow.confirmed(secret(pin))
        }
    }

    private fun ByteArray.wiped() = all { it == 0.toByte() }

    @Test
    fun leavingWhileTheRepairRunsWipesBothWhateverItAnswers() {
        for (case in cases) for ((how, leave) in listOf<Pair<String, (RepairFlow) -> Unit>>("app left" to { it.onBackground() }, "reset left" to { it.dispose() })) {
            val what = "${case.name}, $how"
            val run = Run(case)
            val words = run.flow.wordBytes()
            val pin = run.flow.pinBytes()
            assertFalse(words.wiped() || pin.wiped(), what)
            leave(run.flow)
            run.q.run()
            assertTrue(words.wiped(), "the words: $what")
            assertTrue(pin.wiped() && run.typed.all { it.wiped() }, "the new PIN: $what")
            assertNull(run.flow.held("phrase"), what)
            assertNull(run.flow.held("candidate"), what)
            assertNull(run.flow.error, what)
            assertFalse(run.flow.inUse, what)
            assertEquals(0, run.upgrades, "no old vault is handed on that nothing would lock: $what")
            if (case.name == "a repair") {
                // Whoever opened the app again meanwhile stands before the unlock screen, and the new PIN works.
                assertTrue(run.opened.single().isLocked, "it is handed over locked: $what")
                VaultStoreV2(run.fs).unlock(newPin, AppVaults.hardware).lock()
            } else assertEquals(RepairStep.PHRASE, run.flow.step, what)
        }
    }

    /** Nobody leaves: it ends where it should, and what is no longer needed is wiped there too. The rest goes with Cancel. */
    @Test
    fun eachEndsWhereItShouldAndCancelWipesTheRest() {
        for (case in cases) {
            val run = Run(case)
            val words = run.flow.wordBytes()
            val pin = run.flow.pinBytes()
            run.q.run()
            assertEquals(case.ends, run.flow.step, case.name)
            assertEquals(case.error, run.flow.error, case.name)
            val kept = case.ends == RepairStep.CONSENT || case.ends == RepairStep.FAILED
            assertEquals(!kept, pin.wiped(), "the new PIN: ${case.name}")
            assertEquals(!kept && case.ends != RepairStep.ENTER, words.wiped(), "the words: ${case.name}")
            run.flow.dispose()
            assertTrue(words.wiped() && pin.wiped() && run.typed.all { it.wiped() }, "Cancel: ${case.name}")
            run.opened.forEach { it.lock() }
        }
    }

    /** The typed words on the page itself: they go when the app is left, also before "Continue" and while they are checked. */
    @Test
    fun theWordsPageForgetsWhatWasTypedWhenTheAppIsLeft() {
        val main = java.io.File("src/commonMain/kotlin/com/cairnlabs/core/ui")
        val entry = java.io.File(main, "SetupScreens.kt").readText().substringAfter("internal fun TwelveWordEntry(").substringBefore("internal fun WordGrid(")
        assertTrue("val remove = background { slots.clear() }" in entry && "onDispose { remove() }" in entry)
        val unlock = java.io.File(main, "UnlockScreens.kt").readText()
        assertTrue("RepairStep.PHRASE -> RepairPhrase(flow, background, onCancel)" in unlock)
        assertTrue("background = background," in unlock.substringAfter("private fun RepairPhrase(").substringBefore("\n}"))
    }
}
