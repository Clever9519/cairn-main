package com.cairnlabs.core.unlock

import com.cairnlabs.core.engine.v2.repairWithPhrase
import com.cairnlabs.core.crypto.GuessSpentException
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.LockoutV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.intruder.IntruderPhotoTrigger
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P5.3: the unlock screen's logic and spec §8's two rules, with a real vault in memory. */
class UnlockFlowTest {

    private lateinit var fs: MemoryFileSystem
    private val platform = FakeUnlockPlatform()
    private val unlocked = mutableListOf<UnlockedVaultV2>()
    private val clock get() = platform.lockoutClock

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        AppVaults.create(fs).lock()
    }

    private fun flow(kindStore: UnlockKindStore = UnlockKindStore(fs)) = UnlockFlow(
        store = VaultStoreV2(fs),
        kindStore = kindStore,
        platform = platform,
        worker = { it() },
        main = { it() },
        onUnlocked = { vault, _ -> unlocked += vault },
    ).also { it.start() }

    private fun attempts(): AttemptsState = VaultStoreV2(fs).readAttempts()
    private fun failures() = (attempts() as AttemptsState.Known).failedAttempts

    private fun right() = SecretBytes.of(AppVaults.pattern)
    private fun wrong() = SecretBytes.of(AppVaults.wrongPattern)

    /** Waits out whatever delay is running. */
    private fun waitOut(f: UnlockFlow) {
        clock.sinceBoot += f.remainingMs()
    }

    // ---- P14.7: v2's counter rule, and a v1 vault --------------------------------------

    @Test
    fun wrongGuessesFallByOneEveryTwoHours() {
        val f = flow()
        repeat(3) { f.submit(wrong()); waitOut(f) }
        assertEquals(3, failures())
        clock.sinceBoot += 2 * 60 * 60 * 1000L + 1
        flow()
        assertEquals(2, failures(), "spec v2 §11: one fall after 2 hours")
        clock.sinceBoot += 4 * 60 * 60 * 1000L
        flow()
        assertEquals(0, failures())
    }

    @Test
    fun aV1VaultOpensWithTheV1EngineAndGoesToTheUpgrade() {
        val v1fs = MemoryFileSystem()
        com.cairnlabs.core.engine.TestVaults.create(v1fs).lock()
        val upgrades = mutableListOf<Pair<com.cairnlabs.core.engine.UnlockedVault, SecretBytes>>()
        val f = UnlockFlow(
            store = VaultStoreV2(v1fs), kindStore = UnlockKindStore(v1fs), platform = platform,
            worker = { it() }, main = { it() },
            onUnlocked = { vault, _ -> unlocked += vault },
            legacy = com.cairnlabs.core.engine.VaultStore(v1fs),
            onUpgrade = { v, s -> upgrades += v to s },
        ).also { it.start() }
        f.submit(SecretBytes.of(com.cairnlabs.core.engine.TestVaults.wrongPattern))
        assertTrue(f.wrong)
        waitOut(f)
        f.submit(SecretBytes.of(com.cairnlabs.core.engine.TestVaults.pattern))
        assertTrue(unlocked.isEmpty(), "never handed to the gallery")
        val (v1, secret) = upgrades.single()
        assertFalse(v1.isLocked)
        assertTrue(secret.use { it.contentEquals(com.cairnlabs.core.engine.TestVaults.pattern) }, "a copy of the secret, for the v2 slot")
        assertFalse(f.fingerprintOffered, "the upgrade needs the pattern itself")
        v1.lock()
        secret.close()
    }

    @Test
    fun theRightPatternUnlocksAndClearsTheCount() {
        val f = flow()
        f.submit(wrong())
        assertEquals(1, failures())
        f.submit(right())
        assertEquals(1, unlocked.size)
        // Since 2026-11-25 (Owner, undoing W-4 for the unlock): an unlock clears the count.
        assertEquals(0, failures())
        assertEquals(1, platform.afterPatternUnlocks, "spec §2.2: after every pattern unlock")
        unlocked.single().lock()
    }

    @Test
    fun theGuessIsCountedBeforeItIsEvaluated() {
        // Spec §8 rule 1: while the Keystore is being asked, the file already says "failed".
        var seen: Long? = null
        platform.onKeyUse = { seen = failures() }
        val f = flow()
        f.submit(right())
        assertEquals(1, seen, "counted before Argon2id and the Keystore ran")
        assertEquals(0, failures(), "and reset only after the slot opened")
        unlocked.single().lock()
    }

    @Test
    fun aGuessKilledMidEvaluationStaysCounted() {
        // The process dies inside the Keystore call: nothing after it runs.
        platform.onKeyUse = { throw KilledProcess() }
        val f = flow()
        runCatching { f.submit(right()) }
        assertEquals(1, failures())
    }

    @Test
    fun fourWrongGuessesAreFreeThenTheDelaysEscalate() {
        val f = flow()
        repeat(4) {
            f.submit(wrong())
            assertTrue(f.wrong)
            assertEquals(0, f.remainingMs(), "guess ${it + 1} is free")
        }
        val expected = listOf(30_000L, 60_000L, 300_000L, 900_000L, 1_800_000L, 3_600_000L, 3_600_000L)
        for ((i, delay) in expected.withIndex()) {
            f.submit(wrong())
            assertEquals(delay, f.remainingMs(), "after wrong guess ${i + 5}")
            waitOut(f)
        }
        assertEquals(11, f.failedAttempts)
    }

    @Test
    fun aGuessDuringADelayIsRefusedAndNotCounted() {
        val f = flow()
        repeat(5) { f.submit(wrong()) }
        assertEquals(5, failures())
        val tooEarly = right()
        f.submit(tooEarly)
        assertTrue(tooEarly.isClosed, "the refused guess is still wiped")
        assertEquals(5, failures())
        assertTrue(unlocked.isEmpty())
        waitOut(f)
        f.submit(right())
        assertEquals(1, unlocked.size)
        unlocked.single().lock()
    }

    @Test
    fun aDelaySurvivesANewScreenAndARebootRestartsIt() {
        repeat(5) { flow().submit(wrong()) }
        clock.sinceBoot += 10_000
        assertEquals(20_000, flow().remainingMs(), "a new screen reads the same delay")

        clock.sinceBoot = 1_000 // rebooted
        clock.boot = 8
        assertEquals(30_000, flow().remainingMs(), "a reboot restarts the delay in full, never ends it")
    }

    @Test
    fun aDamagedCounterFailsClosedAndIsSaidSo() {
        fs.writeDurably("vault/vault.attempts", ByteArray(32) { 9 })
        val f = flow()
        assertTrue(f.counterWasDamaged)
        assertEquals(LockoutPolicy.LONGEST_MS, f.remainingMs())
        assertEquals(LockoutPolicy.DAMAGED_FAILED_ATTEMPTS, failures(), "written at once, never treated as zero")
        clock.sinceBoot += 30 * 60_000
        assertEquals(LockoutPolicy.LONGEST_MS - 30 * 60_000, flow().remainingMs(), "reopening does not restart it")
    }

    @Test
    fun aMissingCounterFailsClosedToo() {
        fs.delete("vault/vault.attempts")
        assertEquals(LockoutPolicy.LONGEST_MS, flow().remainingMs())
    }

    @Test
    fun theRecoveryPhraseIsNeverHeldUpByADelay() {
        // Decision 1: only the pad is rate-limited; repairs run whatever the counter says.
        fs.writeDurably("vault/vault.attempts", ByteArray(32) { 9 })
        flow()
        AppVaults.phrase().use { VaultStoreV2(fs).repairWithPhrase(it, byteArrayOf(3, 4, 5, 8), AppVaults.hardware, now = 1).vault.lock() }
        assertEquals(0, failures(), "and the repair resets it")
    }

    @Test
    fun aBusyKeystoreIsTryAgainAndNotCounted() {
        platform.busy = 1
        val f = flow()
        f.submit(right())
        assertTrue(f.tryAgain)
        assertFalse(f.wrong)
        assertEquals(0, failures())
        f.submit(right())
        assertEquals(1, unlocked.size)
        unlocked.single().lock()
    }

    @Test
    fun aMissingDeviceKeyIsKeyGoneAndNotCounted() {
        platform.keyGone = true
        val f = flow()
        f.submit(wrong())
        assertEquals(UnlockStep.KEY_GONE, f.step)
        assertEquals(0, failures())
    }

    @Test
    fun aDamagedHeaderIsDamagedAndNotCounted() {
        val header = fs.readBytes("vault/vault.hdr")
        // In the prefix its checksum covers (v2 §3): a damaged slot of an area not in use would not be seen.
        header[40] = (header[40].toInt() xor 1).toByte()
        fs.writeDurably("vault/vault.hdr", header)
        val f = flow()
        f.submit(right())
        assertEquals(UnlockStep.DAMAGED, f.step)
        assertEquals(0, failures())
        f.backToPad()
        assertEquals(UnlockStep.ENTER, f.step)
    }

    @Test
    fun aRolledBackIndexIsRollbackAndNotCounted() {
        val older = fs.readBytes("vault/index")
        AppVaults.open(fs).use { it.addItem(AppVaults.photo(), AppVaults.source(AppVaults.content(5_000)), null) }
        fs.writeDurably("vault/index", older)
        repeat(2) { flow().submit(wrong()) } // a count from before the rollback is seen
        val f = flow()
        f.submit(right())
        assertEquals(UnlockStep.ROLLBACK, f.step)
        assertEquals(2, failures(), "the earlier count is kept, this guess is not added")
    }

    @Test
    fun aMissingUnlockKindShowsThePatternPadFirst() {
        val f = flow()
        assertEquals(UnlockKind.PATTERN, f.kind)
        f.switchKind()
        assertEquals(UnlockKind.PIN, f.kind)
    }

    /** P21.12, spec v2 §2: `unlock.kind` picks the first pad; the other is one tap away in every install. */
    @Test
    fun aKnownUnlockKindOnlyPicksTheFirstPad() {
        UnlockKindStore(fs).write(UnlockKind.PIN)
        val f = flow()
        assertEquals(UnlockKind.PIN, f.kind)
        f.switchKind()
        assertEquals(UnlockKind.PATTERN, f.kind)
        f.switchKind()
        assertEquals(UnlockKind.PIN, f.kind)
        assertEquals(UnlockKind.PIN, UnlockKindStore(fs).read(), "switching writes nothing")
    }

    @Test
    fun aWrongGuessOnTheOtherPadIsCountedTheSameAndSwitchingClearsItsLine() {
        UnlockKindStore(fs).write(UnlockKind.PATTERN)
        val f = flow()
        f.switchKind()
        f.submit(SecretBytes.of("40718293".encodeToByteArray()))
        assertTrue(f.wrong)
        assertEquals(1, failures())
        f.switchKind()
        assertFalse(f.wrong, "the new pad does not start in error")
        assertEquals(1, failures(), "and the try stays counted")
    }

    @Test
    fun switchingThePadClearsTheBusyLine() {
        platform.busy = 1
        val f = flow()
        f.submit(right())
        assertTrue(f.tryAgain)
        f.switchKind()
        assertFalse(f.tryAgain, "the line was about the guess on the other pad")
    }

    @Test
    fun thePadCannotBeSwitchedWhileAGuessIsChecked() {
        val queued = mutableListOf<() -> Unit>()
        val f = UnlockFlow(VaultStoreV2(fs), UnlockKindStore(fs), platform, { queued += it }, { it() }, onUnlocked = { v, _ -> unlocked += v })
        f.submit(wrong())
        assertEquals(UnlockStep.CHECKING, f.step)
        f.switchKind()
        assertEquals(UnlockKind.PATTERN, f.kind)
        queued.removeAt(0)()
        f.switchKind()
        assertEquals(UnlockKind.PIN, f.kind)
    }

    @Test
    fun everyGuessIsWiped() {
        val f = flow()
        val a = wrong()
        val b = right()
        f.submit(a)
        f.submit(b)
        assertTrue(a.isClosed && b.isClosed)
        unlocked.single().lock()
    }

    /**
     * P8.8: the app left the screen while the guess was checked, so the lock
     * manager locked the vault the moment it was handed over. The same flow is
     * on screen on return, and its pad must work.
     */
    @Test
    fun aVaultLockedTheMomentItOpensLeavesAPadThatWorks() {
        val f = UnlockFlow(
            VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() },
            onUnlocked = { vault, _ -> vault.lock(); unlocked += vault },
        ).also { it.start() }
        f.submit(wrong())
        f.submit(right())
        assertEquals(1, unlocked.size)
        assertEquals(UnlockStep.ENTER, f.step, "not left at CHECKING, which disables the pad for good")
        assertFalse(f.wrong)
        assertEquals(0, f.failedAttempts, "the screen shows the counter as it now is (an unlock clears it, 2026-11-25)")
        f.submit(right())
        assertEquals(2, unlocked.size, "and the next guess is taken")
    }

    /** P8.8: full storage or a failing disk must not crash the unlock screen; it fails closed instead. */
    @Test
    fun aCounterThatCannotBeWrittenRefusesGuessesWithoutCrashing() {
        fs.delete("vault/vault.attempts") // damaged, so opening the screen has to rewrite it
        val failing = com.cairnlabs.core.io.FailingFileSystem(fs).apply { failWrites = true }
        val f = UnlockFlow(
            VaultStoreV2(failing), UnlockKindStore(failing), platform, { it() }, { it() },
            onUnlocked = { vault, _ -> unlocked += vault },
        )
        f.start() // threw on the worker thread before P8.8
        assertEquals(UnlockStep.ENTER, f.step)
        f.submit(right())
        assertTrue(f.tryAgain)
        assertTrue(unlocked.isEmpty(), "a guess that cannot be counted is not evaluated (spec §8 rule 1)")

        failing.failWrites = false
        val again = UnlockFlow(
            VaultStoreV2(failing), UnlockKindStore(failing), platform, { it() }, { it() },
            onUnlocked = { vault, _ -> unlocked += vault },
        ).also { it.start() }
        assertEquals(LockoutPolicy.LONGEST_MS, again.remainingMs(), "once it can be written, it fails closed as before")
    }

    /** An Error, not an Exception: like a real kill, no catch block in the flow sees it. */
    private class KilledProcess : Error()

    // ---- P17.5: unlock history, the note a wrong guess leaves ---------------------------------------

    /** A flow with the history switch [on] and [note] as the host's wrong-guess hook; [log] sees the pad's answer and the note in order. */
    private fun historyFlow(on: Boolean, log: MutableList<String>, note: () -> Unit): UnlockFlow {
        var f: UnlockFlow? = null
        f = UnlockFlow(
            store = VaultStoreV2(fs), kindStore = UnlockKindStore(fs), platform = platform,
            worker = { it() },
            main = { task -> task(); log += "pad: wrong=${f!!.wrong} failures=${f!!.failedAttempts}" },
            onUnlocked = { vault, _ -> unlocked += vault },
            settings = { com.cairnlabs.core.settings.AppSettings(unlockHistory = on) },
            onWrongGuess = { _ -> log += "note"; note() },
        )
        return f.also { it.start() }
    }

    @Test
    fun aCountedWrongGuessIsNotedAfterThePadHasItsAnswerAndOnlyWithTheSwitchOn() {
        val log = mutableListOf<String>()
        val f = historyFlow(on = true, log = log) {}
        log.clear()
        f.submit(wrong())
        assertEquals(listOf("pad: wrong=true failures=1", "note"), log, "the pad answers first; the note never delays it")
        assertEquals(1, failures())

        val quiet = mutableListOf<String>()
        val off = historyFlow(on = false, log = quiet) {}
        quiet.clear()
        waitOut(off)
        off.submit(wrong())
        assertEquals(1, quiet.size, "the switch is off: nothing is noted")
        assertFalse("note" in quiet)
    }

    @Test
    fun aNoteThatFailsNeverChangesTheGuessOrItsCount() {
        val log = mutableListOf<String>()
        val f = historyFlow(on = true, log = log) { throw IllegalStateException("the disk is full") }
        f.submit(wrong())
        assertTrue(f.wrong)
        assertEquals(UnlockStep.ENTER, f.step)
        assertEquals(1, failures(), "the guess still counts")
        waitOut(f)
        f.submit(right())
        assertEquals(1, unlocked.size, "and the next, right guess still opens the vault")
        unlocked.single().lock()
    }

    @Test
    fun aWrongGuessWithNoInboxStillCountsAndSaysWrong() {
        fs.delete("vault/inbox.pub")
        val f = historyFlow(on = true, log = mutableListOf()) {
            assertFalse(com.cairnlabs.core.history.HistoryInbox.recordWrongGuess(com.cairnlabs.core.engine.v2.InboxWriterV2(fs), 1_750_000_000_000), "nothing to seal to")
        }
        f.submit(wrong())
        assertTrue(f.wrong)
        assertEquals(1, failures())
    }

    @Test
    fun onlyAWrongGuessIsNotedNotARightOneNorOneThatWasNotAGuess() {
        val log = mutableListOf<String>()
        val f = historyFlow(on = true, log = log) {}
        f.submit(right())
        assertEquals(1, unlocked.size)
        unlocked.single().lock()
        platform.busy = 1
        f.submit(wrong()) // a busy Keystore: not a guess
        assertTrue(f.tryAgain)
        platform.keyGone = true
        f.submit(wrong())
        assertEquals(UnlockStep.KEY_GONE, f.step)
        assertFalse("note" in log, "no wrong guess was made: $log")
    }

    // ---- P33.4 decision 7: a guess the iPhone's hardware spent never erases ----------------------

    @Test
    fun aSpentGuessAtTheLastCountBeforeTheEraseIsTryAgainAndTheNextWrongGuessErases() {
        var erases = 0
        var erasedShown = 0
        var photos = 0
        val notes = mutableListOf<Long>()
        val armed = object : AutoWipe {
            override fun isArmed() = true
            override fun erase(): Boolean {
                erases++
                return true
            }
        }
        val f = UnlockFlow(
            store = VaultStoreV2(fs), kindStore = UnlockKindStore(fs), platform = platform,
            worker = { it() }, main = { it() },
            onUnlocked = { vault, _ -> unlocked += vault },
            autoWipe = armed,
            onErased = { erasedShown++ },
            settings = { com.cairnlabs.core.settings.AppSettings(unlockHistory = true, intruderPhotoAfter = 1) },
            onWrongGuess = { notes += it },
            intruder = IntruderPhotoTrigger(canShoot = { true }, shoot = { _, finished -> photos++; finished() }, now = { 42L }),
        ).also { it.start() }

        // The wiring works: an ordinary wrong guess is noted and photographed.
        f.submit(wrong())
        assertEquals(listOf(42L), notes)
        assertEquals(1, photos)

        // One count short of the erase, then a guess that fails after the hardware answered.
        VaultStoreV2(fs).writeAttempts(LockoutV2.wrongGuess(AutoWipe.AFTER_FAILURES - 1, 0, clock))
        platform.onKeyUse = { throw GuessSpentException() }
        f.submit(wrong())
        assertEquals(0, erases, "a spent guess never erases")
        assertEquals(0, erasedShown)
        assertTrue(f.tryAgain, "the pad says try again")
        assertFalse(f.wrong, "not a wrong guess")
        assertEquals(UnlockStep.ENTER, f.step)
        assertEquals(AutoWipe.AFTER_FAILURES, failures(), "the hardware answered, so it stays counted")
        assertEquals(listOf(42L), notes, "no history note")
        assertEquals(1, photos, "no intruder photo")

        // The next real wrong guess erases, and is neither noted nor photographed.
        platform.onKeyUse = {}
        waitOut(f)
        f.submit(wrong())
        assertEquals(1, erases)
        assertEquals(1, erasedShown)
        assertEquals(listOf(42L), notes)
        assertEquals(1, photos)
        assertTrue(unlocked.isEmpty())
    }

    // ---- P11.1b: every opened vault is a Pro checkpoint --------------------------------

    @Test
    fun anOpenedVaultIsToldBeforeItIsHandedOverAndAWrongGuessIsNot() {
        val calls = mutableListOf<String>()
        val f = UnlockFlow(
            VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() },
            onUnlocked = { vault, _ -> calls += "unlocked"; unlocked += vault },
            onVaultOpened = { calls += "opened" },
        ).also { it.start() }
        f.submit(wrong())
        assertEquals(emptyList(), calls)
        f.submit(right())
        assertEquals(listOf("opened", "unlocked"), calls)
        unlocked.single().lock()
    }

    @Test
    fun aCheckpointThatFailsDoesNotStopTheUnlock() {
        val f = UnlockFlow(
            VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() },
            onUnlocked = { vault, _ -> unlocked += vault },
            onVaultOpened = { error("no disk") },
        ).also { it.start() }
        f.submit(right())
        unlocked.single().lock()
    }
}
