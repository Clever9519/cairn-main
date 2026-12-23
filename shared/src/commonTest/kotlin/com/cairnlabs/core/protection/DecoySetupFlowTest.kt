package com.cairnlabs.core.protection

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setDuressSecret
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.unlock.FakeUnlockPlatform
import com.cairnlabs.core.unlock.UnlockFlow
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P15.1: setting up a decoy from Settings, end to end on the JVM (plan behaviours 1, 3, 4, 7). */
class DecoySetupFlowTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val platform = FakeUnlockPlatform()
    private val handedOut = mutableListOf<SecretBytes>()
    private val phrases = mutableListOf<RecoveryPhrase>()

    private val decoyPin = "58392047".encodeToByteArray()
    private val otherPin = "60718254".encodeToByteArray()
    private val decoyPattern = byteArrayOf(6, 3, 0, 1, 2, 5)
    private val duressPattern = byteArrayOf(8, 7, 6, 3, 4, 5)
    private val deepPattern = byteArrayOf(0, 3, 6, 7, 8, 5)

    private fun phraseEntropy(n: Int) = ByteArray(16) { (it * 11 + n).toByte() }

    private var phraseCount = 0

    /** Each flow's phrase is known to the test, to prove the phrase shown is the decoy's. */
    private fun flow(vault: UnlockedVaultV2, fs: VaultFileSystem): DecoySetupFlow {
        val n = ++phraseCount
        return DecoySetupFlow(
            vault, VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onDamaged = {},
            newPhrase = { RecoveryPhrase.fromEntropy(phraseEntropy(n)).also { phrases += it } },
        ).also { it.start() }
    }

    private fun secret(bytes: ByteArray) = SecretBytes.of(bytes).also { handedOut += it }

    /** The pad's two entries, with "Use anyway" if the choice is easy to guess. */
    private fun enter(f: DecoySetupFlow, bytes: ByteArray) {
        f.entered(secret(bytes))
        if (f.step == DecoyStep.WARNINGS) f.useAnyway()
        assertEquals(DecoyStep.CONFIRM, f.step)
        f.confirmed(secret(bytes))
    }

    /** Explain → the kind → the secret, up to the phrase. */
    private fun upToPhrase(f: DecoySetupFlow, bytes: ByteArray, kind: UnlockKind) {
        assertEquals(DecoyStep.EXPLAIN, f.step)
        f.begin()
        assertEquals(if (f.fixedKind != null) DecoyStep.ENTER else DecoyStep.CHOOSE, f.step)
        f.choose(kind)
        enter(f, bytes)
    }

    private fun open(fs: VaultFileSystem, secret: ByteArray) = VaultStoreV2(fs).unlock(secret, AppVaults.hardware)

    @Test
    fun aDecoySetUpFromSettingsOpensAnEmptyVaultOfItsOwn() { // behaviour 1
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        val parentArea = AppVaults.create(fs).use { v ->
            v.addItem(AppVaults.photo(), AppVaults.source(AppVaults.content(5_000)), null)
            val f = flow(v, fs)
            assertEquals(UnlockKind.PIN, f.fixedKind)
            upToPhrase(f, decoyPin, UnlockKind.PIN)
            assertEquals(DecoyStep.PHRASE, f.step)
            assertEquals(12, f.words?.size)
            f.phraseWrittenDown()
            assertEquals(DecoyStep.DONE, f.step)
            assertNull(f.words, "the words leave with the setup")
            assertTrue(phrases.single().isClosed, "the phrase is wiped")
            assertEquals(DecoyStatus.ON, ProtectionModel.of(v.manifest).decoy)
            assertEquals(1, v.items.size, "the parent keeps its own")
            v.area
        }
        assertTrue(handedOut.all { it.isClosed })

        // The app's own unlock path opens it.
        val unlocked = mutableListOf<UnlockedVaultV2>()
        val unlock = UnlockFlow(VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onUnlocked = { v, _ -> unlocked += v })
        unlock.start()
        unlock.submit(SecretBytes.of(decoyPin))
        unlocked.single().use { decoy ->
            assertNotEquals(parentArea, decoy.area)
            assertTrue(decoy.items.isEmpty() && decoy.recentlyDeleted.isEmpty(), "nothing of the parent is listed or counted")
            assertEquals(0, decoy.sweepOrphans(), "nor touched")
            assertEquals(30L, decoy.manifest.areaSettings?.backupReminderDays, "D2")
            assertEquals(DecoyStatus.NONE, ProtectionModel.of(decoy.manifest).decoy, "a decoy may set up its own (V-3)")
        }
        RecoveryPhrase.fromEntropy(phraseEntropy(1)).use { p ->
            VaultStoreV2(fs).unlockWithPhrase(p).use { assertNotEquals(parentArea, it.area, "the phrase shown is the decoy's") }
        }
    }

    @Test
    fun p27TheRepeatContinuesAtTheFirstLengthAndASingleKindSkipsTheChoice() {
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.create(fs).use { v ->
            val f = flow(v, fs)
            f.begin()
            assertEquals(DecoyStep.ENTER, f.step, "no CHOOSE for a fixed kind")
            assertNull(f.repeatContinuesAt)
            f.entered(secret(decoyPin))
            if (f.step == DecoyStep.WARNINGS) f.useAnyway()
            assertEquals(DecoyStep.CONFIRM, f.step)
            assertEquals(decoyPin.size, f.repeatContinuesAt)
            f.startOver()
            assertEquals(DecoyStep.ENTER, f.step, "start over never lands on an empty CHOOSE")
            f.dispose()
            assertFalse(f.choice.hasFirst)
        }
    }

    @Test
    fun theDecoyUsesTheKindTheUnlockScreenShows() { // spec §2
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PATTERN)
        AppVaults.create(fs).use { v ->
            val f = flow(v, fs)
            assertEquals(UnlockKind.PATTERN, f.choice.kind)
            f.begin()
            f.choose(UnlockKind.PIN)
            assertEquals(DecoyStep.ENTER, f.step, "P27.2: one fixed kind skips the choice; the other kind is not offered")
            assertEquals(UnlockKind.PATTERN, f.choice.kind)
            f.choose(UnlockKind.PATTERN)
            assertEquals(DecoyStep.ENTER, f.step)
            f.dispose()
        }
        fs.delete("unlock.kind")
        AppVaults.create(MemoryFileSystem()).use { v ->
            val f = flow(v, fs)
            assertNull(f.fixedKind, "no unlock.kind: both kinds are offered")
            f.begin()
            f.choose(UnlockKind.PIN)
            assertEquals(DecoyStep.ENTER, f.step)
            f.dispose()
        }
    }

    private fun failures(fs: VaultFileSystem) = (VaultStoreV2(fs).readAttempts() as com.cairnlabs.core.format.AttemptsState.Known).failedAttempts

    /**
     * Behaviour 3: the parent's own, the decoy's and a duress secret are refused alike,
     * right after the second entry and before any phrase is shown; each refusal is
     * counted as an unlock guess, and an accepted one puts the count back (fix round).
     */
    @Test
    fun aSecretThatOpensAnySlotIsRefusedWithOneSentence() {
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PATTERN)
        val refusals = mutableListOf<Pair<Boolean, DecoyStep>>()
        AppVaults.create(fs).use { v ->
            val f = flow(v, fs)
            upToPhrase(f, AppVaults.pattern, UnlockKind.PATTERN)
            refusals += f.inUse to f.step
            assertNull(f.words, "no phrase was made for a refused secret")
            assertTrue(f.choice.assessment == null && !f.choice.hasFirst, "the refused one is wiped")
            assertEquals(1L, failures(fs), "counted as a wrong guess")
            enter(f, decoyPattern)
            assertEquals(DecoyStep.PHRASE, f.step)
            assertFalse(f.inUse)
            assertEquals(1L, failures(fs), "an accepted secret puts the count back where it was")
            f.phraseWrittenDown()
            assertEquals(DecoyStep.DONE, f.step)
            v.setDuressSecret(duressPattern, AppVaults.hardware)
        }
        // Inside the decoy: the vault above, its own and the duress one; the same refusal, counted the same.
        open(fs, decoyPattern).use { decoy ->
            for (s in listOf(AppVaults.pattern, decoyPattern, duressPattern)) {
                val f = flow(decoy, fs)
                upToPhrase(f, s, UnlockKind.PATTERN)
                refusals += f.inUse to f.step
                f.dispose()
            }
            assertEquals(DecoyStatus.NONE, ProtectionModel.of(decoy.manifest).decoy, "nothing was set up")
        }
        assertEquals(4L, failures(fs), "every refusal stays counted, in a decoy as in its parent")
        assertEquals(List(4) { true to DecoyStep.ENTER }, refusals, "the same refusal whichever area it opened")
        assertEquals("Choose another pattern or PIN.", DecoySetupFlow.IN_USE)
        assertTrue(handedOut.all { it.isClosed })
        assertTrue(phrases.all { it.isClosed })
        assertEquals(1, phrases.size, "only the accepted secret got a phrase")
    }

    /** Fix round: past the free tries a refusal starts the unlock screen's wait, and nothing is checked during it. */
    @Test
    fun refusalsStartTheUnlockScreensWaitAndADelayIsEnforced() {
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PATTERN)
        AppVaults.create(fs).use { v ->
            val f = flow(v, fs)
            f.begin()
            f.choose(UnlockKind.PATTERN)
            repeat(com.cairnlabs.core.unlock.LockoutPolicy.FREE_ATTEMPTS + 1) {
                enter(f, AppVaults.pattern)
                assertEquals(DecoyStep.ENTER, f.step)
            }
            assertTrue(f.status.remainingMs() > 0, "the fifth refusal starts a wait")
            val counted = failures(fs)
            var used = 0
            platform.onKeyUse = { used++ }
            enter(f, decoyPattern) // a secret that would be accepted
            assertEquals(DecoyStep.ENTER, f.step, "not checked while the wait runs")
            assertFalse(f.inUse)
            assertEquals(0, used, "no derivation ran")
            assertEquals(counted, failures(fs), "and nothing was counted")
            platform.onKeyUse = {}
            platform.lockoutClock.sinceBoot += f.status.remainingMs() + 1
            enter(f, decoyPattern)
            assertEquals(DecoyStep.PHRASE, f.step, "after the wait it is checked")
            f.dispose()
        }
    }

    @Test
    fun aBusyKeystoreIsTriedAgainWithNothingLost() {
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.create(fs).use { v ->
            val f = flow(v, fs)
            upToPhrase(f, decoyPin, UnlockKind.PIN)
            platform.busy = 1
            f.phraseWrittenDown()
            assertEquals(DecoyStep.FAILED, f.step)
            assertEquals(DecoyError.KEYSTORE_BUSY, f.error)
            f.retry()
            assertEquals(DecoyStep.DONE, f.step)
        }
        open(fs, decoyPin).close()
    }

    @Test
    fun leavingTheScreenWipesTheSecretAndThePhrase() {
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.create(fs).use { v ->
            val f = flow(v, fs)
            upToPhrase(f, decoyPin, UnlockKind.PIN)
            f.dispose()
            assertNull(f.words)
            assertTrue(handedOut.all { it.isClosed })
            assertTrue(phrases.single().isClosed)
            assertEquals(DecoyStatus.NONE, ProtectionModel.of(v.manifest).decoy)
        }
    }

    private class DiskTrouble : Exception("disk trouble")

    /** An error part-way (not a crash) is undone by the flow at once, silently, and "Try again" then works. */
    @Test
    fun anErrorPartWayIsUndoneAtOnceAndTryAgainWorks() {
        val base = MemoryFileSystem()
        UnlockKindStore(base).write(UnlockKind.PIN)
        AppVaults.create(base).close()
        val counting = CrashingFileSystem(base.copy())
        val openSteps = AppVaults.open(counting).use { v ->
            // Counted from the phrase step on: the check before it is the attempt counter's, tested on its own.
            val f = flow(v, counting)
            upToPhrase(f, decoyPin, UnlockKind.PIN)
            val at = counting.steps
            f.phraseWrittenDown()
            at
        }
        val total = counting.steps
        assertTrue(total > openSteps)
        var lockedItself = 0
        for (k in openSteps + 1..total) {
            val disk = base.copy()
            val failing = CrashingFileSystem(disk, k, die = { throw DiskTrouble() })
            val locked = AppVaults.open(failing).use { v ->
                val f = flow(v, failing)
                upToPhrase(f, decoyPin, UnlockKind.PIN)
                f.phraseWrittenDown()
                assertEquals(DecoyStep.FAILED, f.step, "step $k")
                if (v.isLocked) {
                    // P12.3c fix A: the error came after a rename, so the vault locked itself; undoing
                    // now would be one more save over a memory that may be behind the disk.
                    assertEquals(DecoyError.LOCKED, f.error, "step $k")
                    return@use true
                }
                assertEquals(DecoyError.FAILED, f.error, "step $k")
                assertTrue(v.manifest.children.isEmpty(), "step $k: undone at once")
                assertEquals(2, v.manifest.freeAreas.size, "step $k: the areas are back")
                assertFalse(v.decoySetupUndone, "step $k: the failure screen said it; Settings does not again")
                f.retry()
                assertEquals(DecoyStep.DONE, f.step, "step $k")
                false
            }
            if (locked) {
                lockedItself++
                // The owner's next unlock settles it (§2): a whole decoy, or none and the areas back.
                AppVaults.open(disk).use { v ->
                    if (ProtectionModel.of(v.manifest).decoy != DecoyStatus.ON) {
                        assertTrue(v.manifest.children.isEmpty(), "step $k: undone at the next unlock")
                        assertEquals(2, v.manifest.freeAreas.size, "step $k: the areas are back")
                        v.decoyNoticeShown()
                        val f = flow(v, disk)
                        upToPhrase(f, decoyPin, UnlockKind.PIN)
                        f.phraseWrittenDown()
                        assertEquals(DecoyStep.DONE, f.step, "step $k: set up again")
                    }
                }
            }
            open(disk, decoyPin).close()
            AppVaults.open(disk).use { assertEquals(DecoyStatus.ON, ProtectionModel.of(it.manifest).decoy, "step $k") }
        }
        assertTrue(lockedItself in 1 until total - openSteps, "both kinds of error were tried: $lockedItself")
    }

    /**
     * Behaviour 4: a crash at any step of the setup leaves either a working decoy,
     * or none and the parent's one-time message (none at all before the first write).
     */
    @Test
    fun aCrashAtAnyStepLeavesAWorkingDecoyOrNoneAndTheParentIsTold() {
        val base = MemoryFileSystem()
        UnlockKindStore(base).write(UnlockKind.PIN)
        AppVaults.create(base).close()
        val run = { fs: VaultFileSystem ->
            AppVaults.open(fs).use { v -> flow(v, fs).also { upToPhrase(it, decoyPin, UnlockKind.PIN); it.phraseWrittenDown() } }
            Unit
        }
        val counting = CrashingFileSystem(base.copy())
        run(counting)
        val outcomes = mutableListOf<Pair<Boolean, Boolean>>()
        for (k in 1..counting.steps) {
            val disk = base.copy()
            try {
                run(CrashingFileSystem(disk, k))
            } catch (_: com.cairnlabs.core.io.SimulatedCrash) {
                // The app died here.
            }
            VaultStoreV2(disk).launchSweep()
            // The owner's next unlock comes first: it undoes a setup cut short (§2).
            AppVaults.open(disk).use { v ->
                val decoyOpens = try {
                    open(disk, decoyPin).close()
                    true
                } catch (_: com.cairnlabs.core.engine.WrongCredentialException) {
                    false
                }
                val status = ProtectionModel.of(v.manifest).decoy
                assertEquals(decoyOpens, status == DecoyStatus.ON, "step $k: the decoy opens exactly when the parent shows it On")
                assertFalse(decoyOpens && v.decoySetupUndone, "step $k")
                if (!decoyOpens) assertEquals(2, v.manifest.freeAreas.size, "step $k: undone, the areas are back")
                outcomes += decoyOpens to v.decoySetupUndone
                v.decoyNoticeShown()
                assertFalse(v.decoySetupUndone, "once")
            }
            AppVaults.open(disk).use { assertFalse(it.decoySetupUndone, "step $k: said once, not at every unlock") }
        }
        assertTrue((true to false) in outcomes && (false to true) in outcomes, "both ends happen: $outcomes")
        // No message only before the first write that made a child; after it, the message until the decoy is whole.
        val firstTold = outcomes.indexOf(false to true)
        assertTrue(outcomes.subList(firstTold, outcomes.size).all { it != (false to false) }, "$outcomes")
    }

    /**
     * Behaviour 7: a decoy's unlock is the parent's code path: the same device-key calls and the
     * same Argon2id runs (counted at `VaultCrypto.deriveKeyFromPassword`), nothing more.
     */
    @Test
    fun aDecoyUnlockCostsWhatTheParentsDoes() {
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.create(fs).use { v ->
            flow(v, fs).also { upToPhrase(it, decoyPin, UnlockKind.PIN); it.phraseWrittenDown() }
            open(fs, decoyPin).use { d ->
                flow(d, fs).also { upToPhrase(it, otherPin, UnlockKind.PIN); it.phraseWrittenDown() }
            }
        }
        fun costOf(secret: ByteArray): Pair<Int, Long> {
            var uses = 0
            platform.onKeyUse = { uses++ }
            val unlocked = mutableListOf<UnlockedVaultV2>()
            val f = UnlockFlow(VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onUnlocked = { u, _ -> unlocked += u })
            f.start()
            val kdfBefore = VaultCrypto.passwordDerivations
            f.submit(SecretBytes.of(secret))
            val kdf = VaultCrypto.passwordDerivations - kdfBefore
            unlocked.single().close()
            platform.onKeyUse = {}
            return uses to kdf
        }
        val parent = costOf(AppVaults.pattern)
        assertEquals(1 to 1L, parent, "one device-key call and one Argon2id")
        assertEquals(parent, costOf(decoyPin), "the decoy")
        assertEquals(parent, costOf(otherPin), "the decoy's decoy")
    }

    // ---- P19.6: the decoy's words, written down, saved as a file, or skipped ------------

    @Test
    fun theDecoyKeepsItsOwnWordsSavedOrNotAsChosen() {
        for (skip in listOf(false, true)) {
            val fs = MemoryFileSystem()
            UnlockKindStore(fs).write(UnlockKind.PIN)
            AppVaults.create(fs).use { v ->
                val f = flow(v, fs)
                upToPhrase(f, decoyPin, UnlockKind.PIN)
                val shown = f.words!!
                if (skip) f.skipPhrase() else f.phraseWrittenDown()
                assertEquals(DecoyStep.DONE, f.step)
                assertTrue(v.wordsSaved, "the parent's own flag is untouched")
                VaultStoreV2(fs).unlock(decoyPin, platform.existingDeviceKey()).use { d ->
                    assertEquals(!skip, d.wordsSaved)
                    d.recoveryWords()!!.use { assertEquals(shown, it.words()) }
                }
            }
        }
    }

    @Test
    fun aSavedFileMakesTheDecoyACancelledOneGoesBackAFailedOneSaysSo() {
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        val saves = mutableListOf<(com.cairnlabs.core.recovery.SaveWordsOutcome) -> Unit>()
        AppVaults.create(fs).use { v ->
            val f = DecoySetupFlow(
                v, VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onDamaged = {},
                newPhrase = { RecoveryPhrase.fromEntropy(phraseEntropy(77)).also { phrases += it } },
                saveWords = { _, done -> saves += done },
            ).also { it.start() }
            upToPhrase(f, decoyPin, UnlockKind.PIN)
            f.saveAsFile()
            assertEquals(DecoyStep.SAVING_FILE, f.step)
            saves.last()(com.cairnlabs.core.recovery.SaveWordsOutcome.CANCELLED)
            assertEquals(DecoyStep.PHRASE, f.step)
            f.saveAsFile()
            saves.last()(com.cairnlabs.core.recovery.SaveWordsOutcome.FAILED)
            assertTrue(f.saveFailed)
            assertEquals(DecoyStep.PHRASE, f.step)
            f.saveAsFile()
            saves.last()(com.cairnlabs.core.recovery.SaveWordsOutcome.SAVED)
            assertEquals(DecoyStep.DONE, f.step)
            VaultStoreV2(fs).unlock(decoyPin, platform.existingDeviceKey()).use { d -> assertTrue(d.wordsSaved) }
        }
    }

    @Test
    fun dontKeepMakesTheDecoyWithNoWordsInItsIndex() {
        // P19.8: the decoy's own words, not kept; they count as saved.
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.create(fs).use { v ->
            val f = flow(v, fs)
            upToPhrase(f, decoyPin, UnlockKind.PIN)
            f.dontKeepPhrase()
            assertEquals(DecoyStep.DONE, f.step)
            assertTrue(v.wordsKept, "the parent keeps its own")
            VaultStoreV2(fs).unlock(decoyPin, platform.existingDeviceKey()).use { d ->
                assertFalse(d.wordsKept)
                assertTrue(d.wordsSaved)
            }
        }
    }
    @Test
    fun p28WroteDownAsksFirstAndKeepMakesTheDecoyWithItsWords() {
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.create(fs).use { v ->
            val f = flow(v, fs)
            upToPhrase(f, decoyPin, UnlockKind.PIN)
            assertNull(f.keepAsk)
            f.wroteDown()
            assertEquals(com.cairnlabs.core.setup.KeepAsk.PAPER, f.keepAsk)
            assertEquals(DecoyStep.PHRASE, f.step, "nothing is made until the question is answered")
            f.keepWords()
            assertNull(f.keepAsk)
            assertEquals(DecoyStep.DONE, f.step)
            VaultStoreV2(fs).unlock(decoyPin, platform.existingDeviceKey()).use { d ->
                assertTrue(d.wordsKept)
                assertTrue(d.wordsSaved)
            }
        }
    }

    @Test
    fun p28RemoveFromThisPhoneMakesTheDecoyWithNoWordsInItsIndex() {
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.create(fs).use { v ->
            val f = flow(v, fs)
            upToPhrase(f, decoyPin, UnlockKind.PIN)
            f.wroteDown()
            f.removeWords()
            assertNull(f.keepAsk)
            assertEquals(DecoyStep.DONE, f.step)
            VaultStoreV2(fs).unlock(decoyPin, platform.existingDeviceKey()).use { d ->
                assertFalse(d.wordsKept)
                assertTrue(d.wordsSaved)
            }
        }
    }

    @Test
    fun p28ClosingTheQuestionGoesBackToTheWords() {
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.create(fs).use { v ->
            val f = flow(v, fs)
            upToPhrase(f, decoyPin, UnlockKind.PIN)
            f.wroteDown()
            f.dismissKeepAsk()
            assertNull(f.keepAsk)
            assertEquals(DecoyStep.PHRASE, f.step)
            f.wroteDown()
            f.dispose()
            assertNull(f.keepAsk, "leaving drops the question")
        }
    }

    @Test
    fun theDecoysWordsStartHiddenAndLeaveHidden() {
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.create(fs).use { v ->
            val f = flow(v, fs)
            upToPhrase(f, decoyPin, UnlockKind.PIN)
            assertFalse(f.wordsShown)
            f.showWords()
            assertTrue(f.wordsShown)
            f.dispose()
            assertFalse(f.wordsShown)
        }
    }
}
