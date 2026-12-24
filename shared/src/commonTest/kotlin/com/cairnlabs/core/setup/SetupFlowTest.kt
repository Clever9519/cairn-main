package com.cairnlabs.core.setup

import com.cairnlabs.core.crypto.Argon2idCalibration
import com.cairnlabs.core.crypto.Argon2idCalibrationException
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.HardwareSecretTemporarilyUnavailableException
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.FakeHardwareSecret
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.unlock.StrengthWarning
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P5.2: first-run setup, driven end to end with a real vault in memory. */
class SetupFlowTest {

    private lateinit var fs: MemoryFileSystem
    private val platform = FakePlatform()
    private val created = mutableListOf<UnlockedVaultV2>()
    private var alreadyExists = 0
    private val handedOut = mutableListOf<SecretBytes>()
    private var phraseMade: RecoveryPhrase? = null
    private var calibrate: () -> Argon2idCalibration = { calibration() }
    private val queued = ArrayDeque<() -> Unit>()
    private var runWorkerInline = true

    private val irregularPattern = byteArrayOf(3, 1, 8, 4, 2, 7)
    private val goodPin = "83920571".encodeToByteArray()

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
    }

    private fun calibration() = Argon2idCalibration(AppVaults.PARAMETERS, 1, 1, false, false, true)

    private fun flow(startTrial: () -> Unit = {}) = SetupFlow(
        store = VaultStoreV2(fs),
        kindStore = UnlockKindStore(fs),
        platform = platform,
        worker = { task -> if (runWorkerInline) task() else queued += task },
        main = { it() },
        calibrate = { calibrate() },
        onCreated = { created += it },
        onAlreadyExists = { alreadyExists++ },
        newPhrase = { AppVaults.phrase().also { phraseMade = it } },
        startTrial = startTrial,
    ).also { it.start() }

    /** A secret as a pad would hand it over, remembered so the test can check it was closed. */
    private fun secret(bytes: ByteArray) = SecretBytes.of(bytes).also { handedOut += it }

    private fun toPhrase(f: SetupFlow, kind: UnlockKind = UnlockKind.PATTERN, bytes: ByteArray = irregularPattern) {
        f.continueFromWelcome()
        f.choose(kind)
        f.entered(secret(bytes))
        assertEquals(SetupStep.CONFIRM, f.step)
        f.confirmed(secret(bytes))
        assertEquals(SetupStep.SHOW_PHRASE, f.step)
    }

    private fun theWords(f: SetupFlow): List<String?> = f.words!!.toList()

    @Test
    fun theWholeFlowCreatesAVaultThatOpensWithThePatternAndWithThePhrase() {
        val f = flow()
        toPhrase(f)
        f.wroteDown()
        f.keepWords()

        assertEquals(SetupStep.DONE, f.step)
        assertEquals(1, created.size)
        created.single().lock()
        VaultStoreV2(fs).unlock(irregularPattern, platform.hardware).lock()
        AppVaults.phrase().use { VaultStoreV2(fs).unlockWithPhrase(it).lock() }
        assertEquals(UnlockKind.PATTERN, UnlockKindStore(fs).read())
    }

    @Test
    fun newVaultRemindsAfter30Days() {
        val f = flow()
        toPhrase(f)
        f.wroteDown()
        f.keepWords()
        assertEquals(SetupStep.DONE, f.step)
        val settings = created.single().manifest.areaSettings
        assertEquals(30L, settings!!.backupReminderDays)
        created.single().lock()
    }

    @Test
    fun aPinVaultRecordsPinAndOpensWithIt() {
        val f = flow()
        toPhrase(f, UnlockKind.PIN, goodPin)
        f.wroteDown()
        f.keepWords()
        created.single().lock()
        VaultStoreV2(fs).unlock(goodPin, platform.hardware).lock()
        assertEquals(UnlockKind.PIN, UnlockKindStore(fs).read())
    }

    @Test
    fun everySecretIsWipedOnceTheVaultExists() {
        val f = flow()
        toPhrase(f)
        f.wroteDown()
        f.keepWords()
        assertTrue(handedOut.all { it.isClosed }, "both entries closed")
        assertTrue(phraseMade!!.isClosed, "the phrase is closed")
        assertNull(f.words)
        created.single().lock()
    }

    @Test
    fun noScreenLockMeansNoVault() {
        platform.screenLock = false
        val f = flow()
        f.continueFromWelcome()
        assertEquals(SetupStep.NEEDS_SCREEN_LOCK, f.step)
        f.recheckScreenLock()
        assertEquals(SetupStep.NEEDS_SCREEN_LOCK, f.step)
        f.openScreenLockSettings()
        assertEquals(1, platform.settingsOpened)
        platform.screenLock = true
        f.recheckScreenLock()
        assertEquals(SetupStep.ENTER, f.step, "the PIN pad first (P21.33)")
        assertEquals(UnlockKind.PIN, f.kind)
    }

    @Test
    fun aWeakChoiceShowsItsWarningsAndCanBeKeptOrReplaced() {
        val f = flow()
        f.continueFromWelcome()
        f.choose(UnlockKind.PATTERN)
        val z = byteArrayOf(0, 1, 2, 4, 6, 7, 8)
        f.entered(secret(z))
        assertEquals(SetupStep.WARNINGS, f.step)
        assertTrue(StrengthWarning.COMMON_SHAPE in f.choice.assessment!!.warnings)
        assertTrue(f.warned)

        f.back()
        assertEquals(SetupStep.ENTER, f.step, "Back clears it and stays on its page")
        assertFalse(f.warned || f.choice.hasFirst)
        assertTrue(handedOut.last().isClosed)
        f.entered(secret(z))

        f.tryAnother()
        assertEquals(SetupStep.ENTER, f.step)
        assertTrue(handedOut.last().isClosed, "a replaced choice is wiped")

        f.entered(secret(z))
        f.useAnyway()
        assertFalse(f.warned)
        assertEquals(SetupStep.CONFIRM, f.step)
        f.confirmed(secret(z))
        assertEquals(SetupStep.SHOW_PHRASE, f.step)
        assertNull(f.choice.assessment, "the verdict is dropped once the secret is chosen")
    }

    @Test
    fun aMismatchStaysOnConfirmAndStartOverForgetsTheFirst() {
        val f = flow()
        f.continueFromWelcome()
        f.choose(UnlockKind.PATTERN)
        f.entered(secret(irregularPattern))
        f.confirmed(secret(byteArrayOf(3, 1, 8, 4, 2, 6)))
        assertEquals(SetupStep.CONFIRM, f.step)
        assertTrue(f.choice.mismatch)
        assertNull(f.words, "no phrase until the two entries match")

        f.startOver()
        assertEquals(SetupStep.ENTER, f.step)
        assertTrue(handedOut.all { it.isClosed })
    }

    @Test
    fun aPatternAndAPinWithTheSameMeaningNeverMatch() {
        // Dots 0–8 against ASCII digits: switching kind between entries cannot match.
        val f = flow()
        f.continueFromWelcome()
        f.choose(UnlockKind.PIN)
        f.entered(secret(goodPin))
        f.confirmed(secret(byteArrayOf(8, 3, 2, 0, 5, 7, 1)))
        assertTrue(f.choice.mismatch)
    }


    // ---- P19.3: written down, saved as a file, or skipped; no typing back -------------

    private var saveCalls = mutableListOf<Pair<List<String>, (com.cairnlabs.core.recovery.SaveWordsOutcome) -> Unit>>()
    private var clock = 0L

    private fun flowWithSave() = SetupFlow(
        store = VaultStoreV2(fs),
        kindStore = UnlockKindStore(fs),
        platform = platform,
        worker = { task -> task() },
        main = { it() },
        calibrate = { calibrate() },
        onCreated = { created += it },
        onAlreadyExists = { alreadyExists++ },
        newPhrase = { AppVaults.phrase().also { phraseMade = it } },
        saveWords = { words, done -> saveCalls += words to done },
        now = { clock },
    ).also { it.start() }

    @Test
    fun writtenDownMakesTheVaultAtOnceWithTheWordsKeptAndSaved() {
        val f = flow()
        toPhrase(f)
        f.wroteDown()
        f.keepWords()
        assertEquals(SetupStep.DONE, f.step)
        created.single().use { v ->
            assertTrue(v.wordsSaved)
            v.recoveryWords()!!.use { p -> AppVaults.phrase().use { assertEquals(it.words(), p.words()) } }
        }
    }

    @Test
    fun aSavedFileMakesTheVaultAndTheWordsAreTheOnesShown() {
        val f = flowWithSave()
        toPhrase(f)
        val shown = f.words!!
        f.saveAsFile()
        assertEquals(SetupStep.SAVING_FILE, f.step)
        assertEquals(shown, saveCalls.single().first, "the picker gets the words on screen")
        f.onBackground() // the picker covers the app
        assertEquals(SetupStep.SAVING_FILE, f.step, "leaving the app for the picker wipes nothing")
        clock = 20_000
        saveCalls.single().second(com.cairnlabs.core.recovery.SaveWordsOutcome.SAVED)
        assertEquals(SetupStep.SHOW_PHRASE, f.step, "then the keep-or-remove question (P21.33)")
        assertEquals(KeepAsk.FILE, f.keepAsk)
        assertTrue(created.isEmpty())
        f.keepWords()
        assertEquals(SetupStep.DONE, f.step)
        created.single().use { assertTrue(it.wordsSaved) }
    }

    @Test
    fun aCancelledOrFailedFileGoesBackToTheSameWords() {
        val f = flowWithSave()
        toPhrase(f)
        val shown = f.words!!
        f.saveAsFile()
        saveCalls.last().second(com.cairnlabs.core.recovery.SaveWordsOutcome.CANCELLED)
        assertEquals(SetupStep.SHOW_PHRASE, f.step)
        assertEquals(shown, f.words)
        assertFalse(f.saveFailed)
        f.saveAsFile()
        saveCalls.last().second(com.cairnlabs.core.recovery.SaveWordsOutcome.FAILED)
        assertEquals(SetupStep.SHOW_PHRASE, f.step)
        assertTrue(f.saveFailed, "the screen says it couldn't be saved")
        assertFalse(VaultStoreV2(fs).exists())
        f.wroteDown()
        f.keepWords()
        assertEquals(SetupStep.DONE, f.step)
        created.single().close()
    }

    @Test
    fun aPickerOpenLongerThanTheGraceStartsSetupAgain() {
        val f = flowWithSave()
        toPhrase(f)
        f.saveAsFile()
        clock = SetupFlow.SAVE_FILE_GRACE_MS + 1
        saveCalls.single().second(com.cairnlabs.core.recovery.SaveWordsOutcome.SAVED)
        assertEquals(SetupStep.WELCOME, f.step)
        assertTrue(f.phraseDiscarded, "the welcome screen says the saved words belong to no vault")
        assertNull(f.words)
        assertTrue(phraseMade!!.isClosed)
        assertFalse(VaultStoreV2(fs).exists())
    }

    @Test
    fun skippingAsksFirstThenMakesTheVaultWithTheWordsNotSaved() {
        val f = flow()
        toPhrase(f)
        val shown = f.words!!
        f.skip()
        assertEquals(SetupStep.CONFIRM_SKIP, f.step)
        f.skipCancelled()
        assertEquals(SetupStep.SHOW_PHRASE, f.step)
        assertEquals(shown, f.words, "Go back keeps the same words")
        f.skip()
        f.skipConfirmed()
        assertEquals(SetupStep.DONE, f.step)
        created.single().use { v ->
            assertFalse(v.wordsSaved)
            assertTrue(v.wordsKept, "the words are kept, so they can be saved later")
        }
    }

    @Test
    fun dontKeepMakesTheVaultWithNoWordsInItAndTheyCountAsSaved() {
        // P19.8, after both confirmations on the screen.
        val f = flow()
        toPhrase(f)
        f.dontKeep()
        assertEquals(SetupStep.DONE, f.step)
        assertTrue(phraseMade!!.isClosed)
        created.single().use { v ->
            assertFalse(v.wordsKept, "never stored")
            assertTrue(v.wordsSaved, "option 1: backups may be turned on")
            assertNull(v.recoveryWords())
        }
        // The words the owner kept still open it.
        AppVaults.phrase().use { VaultStoreV2(fs).unlockWithPhrase(it).close() }
    }

    // ---- P21.33: keep or remove, after either way of saving ----

    @Test
    fun writtenDownAsksFirstAndRemoveMakesTheVaultWithoutTheWords() {
        val f = flow()
        toPhrase(f)
        f.wroteDown()
        assertEquals(SetupStep.SHOW_PHRASE, f.step, "nothing is made before the answer")
        assertEquals(KeepAsk.PAPER, f.keepAsk)
        assertTrue(created.isEmpty())
        f.removeWords()
        assertEquals(SetupStep.DONE, f.step)
        assertNull(f.keepAsk)
        created.single().use { v ->
            assertFalse(v.wordsKept)
            assertTrue(v.wordsSaved)
            assertNull(v.recoveryWords())
        }
        AppVaults.phrase().use { VaultStoreV2(fs).unlockWithPhrase(it).close() }
    }

    @Test
    fun keepMakesTheVaultWithTheWordsInIt() {
        val f = flow()
        toPhrase(f)
        f.wroteDown()
        f.keepWords()
        created.single().use { v ->
            assertTrue(v.wordsKept)
            assertTrue(v.wordsSaved)
            assertNotNull(v.recoveryWords())
        }
    }

    @Test
    fun aSavedFileThenRemove() {
        val f = flowWithSave()
        toPhrase(f)
        f.saveAsFile()
        saveCalls.single().second(com.cairnlabs.core.recovery.SaveWordsOutcome.SAVED)
        assertEquals(KeepAsk.FILE, f.keepAsk)
        f.removeWords()
        created.single().use { assertFalse(it.wordsKept) }
    }

    @Test
    fun closingTheQuestionOrBackReturnsToTheSameWords() {
        val f = flow()
        toPhrase(f)
        val shown = f.words
        f.wroteDown()
        f.dismissKeepAsk()
        assertNull(f.keepAsk)
        assertEquals(SetupStep.SHOW_PHRASE, f.step)
        assertEquals(shown, f.words)
        f.wroteDown()
        f.back()
        assertNull(f.keepAsk, "Back closes the question first")
        assertEquals(SetupStep.SHOW_PHRASE, f.step)
        assertEquals(shown, f.words)
        assertTrue(created.isEmpty())
    }

    @Test
    fun leavingTheAppWithTheQuestionOpenStartsAgain() {
        val f = flow()
        toPhrase(f)
        f.wroteDown()
        f.onBackground()
        assertEquals(SetupStep.WELCOME, f.step)
        assertNull(f.keepAsk)
        assertTrue(f.phraseDiscarded)
        assertTrue(phraseMade!!.isClosed)
        assertTrue(created.isEmpty())
    }

    @Test
    fun setupOpensOnThePinPadAndTheKindCanBeSwitchedThere() {
        val f = flow()
        f.continueFromWelcome()
        assertEquals(SetupStep.ENTER, f.step)
        assertEquals(UnlockKind.PIN, f.kind)
        f.choose(UnlockKind.PATTERN)
        assertEquals(SetupStep.ENTER, f.step)
        assertEquals(UnlockKind.PATTERN, f.kind)
        f.entered(secret(byteArrayOf(0, 1, 2, 5)))
        assertEquals(SetupStep.WARNINGS, f.step)
        f.choose(UnlockKind.PIN)
        assertEquals(SetupStep.ENTER, f.step, "switching from a warned pattern drops it")
        assertFalse(f.choice.hasFirst)
        assertTrue(handedOut.all { it.isClosed })
    }

    @Test
    fun leavingTheAppOnTheSkipQuestionWipesAsOnTheWords() {
        val f = flow()
        toPhrase(f)
        f.skip()
        f.onBackground()
        assertEquals(SetupStep.WELCOME, f.step)
        assertTrue(phraseMade!!.isClosed)
    }

    @Test
    fun leavingTheAppBeforeCreationWipesEverythingAndStartsAgain() {
        val f = flow()
        toPhrase(f)
        f.onBackground()
        assertEquals(SetupStep.WELCOME, f.step)
        assertTrue(f.phraseDiscarded, "the welcome screen tells them to cross out the old phrase")
        assertTrue(handedOut.all { it.isClosed })
        assertTrue(phraseMade!!.isClosed)
        assertNull(f.words)
        assertFalse(VaultStoreV2(fs).exists())
    }

    /**
     * P36.1 F4: what an activity being recreated does to setup (the composition goes and a new flow is made): the place
     * and every secret are gone. On purpose (rule 2), so the activity must not be recreated by a fold or a resize.
     */
    @Test
    fun aRecreatedActivityWouldStartSetupAgain() {
        val before = flow()
        toPhrase(before)
        before.dispose()
        assertTrue(handedOut.all { it.isClosed })
        assertTrue(phraseMade!!.isClosed)

        val after = flow()
        assertEquals(SetupStep.WELCOME, after.step)
        assertEquals(0, after.welcomePage)
        assertNull(after.words)
        assertFalse(after.phraseDiscarded)
        after.dispose()
    }

    @Test
    fun leavingBeforeAnySecretChangesNothing() {
        platform.screenLock = false
        val f = flow()
        f.continueFromWelcome()
        f.onBackground() // e.g. off to Settings to set a screen lock
        assertEquals(SetupStep.NEEDS_SCREEN_LOCK, f.step)
        assertFalse(f.phraseDiscarded)
    }

    @Test
    fun leavingAfterOnlyTheFirstEntryWipesItButSaysNothingAboutAPhrase() {
        val f = flow()
        f.continueFromWelcome()
        f.choose(UnlockKind.PIN)
        f.entered(secret(goodPin))
        f.onBackground()
        assertEquals(SetupStep.WELCOME, f.step)
        assertFalse(f.phraseDiscarded)
        assertTrue(handedOut.single().isClosed)
    }

    @Test
    fun leavingWhileCreatingDoesNotInterrupt() {
        runWorkerInline = false
        val f = flow()
        queued.removeFirst()() // calibration
        toPhrase(f)
        f.wroteDown()
        f.keepWords()
        assertEquals(SetupStep.CREATING, f.step)
        f.onBackground()
        assertEquals(SetupStep.CREATING, f.step)
        queued.removeFirst()() // creation
        assertEquals(SetupStep.DONE, f.step)
        created.single().lock()
    }

    @Test
    fun disposingWhileCreatingLetsCreationFinishAndCleanUp() {
        runWorkerInline = false
        val f = flow()
        queued.removeFirst()()
        toPhrase(f)
        f.wroteDown()
        f.keepWords()
        f.dispose()
        assertFalse(handedOut.first().isClosed, "the worker still needs the chosen pattern")
        queued.removeFirst()()
        assertTrue(handedOut.all { it.isClosed })
        assertEquals(1, created.size)
        created.single().lock()
    }

    @Test
    fun aBusyKeystoreFailsWithTryAgainAndKeepsEverything() {
        platform.busy = 1
        val f = flow()
        toPhrase(f)
        f.wroteDown()
        f.keepWords()
        assertEquals(SetupStep.FAILED, f.step)
        assertEquals(SetupError.KEYSTORE_BUSY, f.error)
        assertFalse(VaultStoreV2(fs).exists())

        f.retry()
        assertEquals(SetupStep.DONE, f.step)
        assertNull(f.error)
        created.single().lock()
        VaultStoreV2(fs).unlock(irregularPattern, platform.hardware).lock()
    }

    @Test
    fun aPhoneThatCannotAllocateTheFloorIsToldSo() {
        calibrate = { throw Argon2idCalibrationException("no memory") }
        val f = flow()
        toPhrase(f)
        f.wroteDown()
        f.keepWords()
        assertEquals(SetupStep.FAILED, f.step)
        assertEquals(SetupError.NOT_ENOUGH_MEMORY, f.error)
    }

    @Test
    fun anExistingVaultIsNeverReplaced() {
        AppVaults.create(fs).lock()
        val f = flow()
        toPhrase(f)
        f.wroteDown()
        f.keepWords()
        assertEquals(1, alreadyExists)
        assertTrue(created.isEmpty())
        AppVaults.open(fs).lock() // still the old vault
    }

    @Test
    fun theRecoverySlotUsesTheCalibratedParameters() {
        // Decision 4: both slots take this phone's calibration.
        val f = flow()
        toPhrase(f)
        f.wroteDown()
        f.keepWords()
        created.single().lock()
        val header = com.cairnlabs.core.format.v2.HeaderV2.decode(fs.readBytes("vault/vault.hdr"))
        assertEquals(AppVaults.PARAMETERS, header.unlockParameters)
        assertEquals(AppVaults.PARAMETERS, header.recoveryParameters)
    }

    /** P14.7: a new vault is always a v2 vault. */
    @Test
    fun setupMakesAV2Vault() {
        val f = flow()
        toPhrase(f)
        f.wroteDown()
        f.keepWords()
        created.single().lock()
        assertEquals(com.cairnlabs.core.engine.VaultFolder.V2, com.cairnlabs.core.engine.VaultFolder.detect(fs))
    }

    @Test
    fun aScreenReaderIsReported() {
        platform.screenReader = true
        assertTrue(flow().screenReaderOn)
    }

    // ---- F21: the words are hidden again whenever setup starts them again ------------------

    @Test
    fun theWordsStartHiddenAndARestartHidesThemAgain() {
        val f = flow()
        toPhrase(f)
        assertFalse(f.wordsShown)
        f.showWords()
        assertTrue(f.wordsShown)
        f.onBackground()
        assertFalse(f.wordsShown, "gone with the words")
        toPhrase(f)
        assertFalse(f.wordsShown, "the new words wait for Show")
    }

    @Test
    fun theWordsStayShownAcrossTheFilePickerAndTheSkipQuestion() {
        val f = flowWithSave()
        toPhrase(f)
        f.showWords()
        f.saveAsFile()
        assertTrue(f.wordsShown)
        saveCalls.single().second(com.cairnlabs.core.recovery.SaveWordsOutcome.CANCELLED)
        f.skip()
        f.skipCancelled()
        assertTrue(f.wordsShown)
    }

    @Test
    fun aPickerOpenTooLongHidesTheWordsAndGoesToTheFirstScreen() {
        val f = flowWithSave()
        f.showWelcomePage(4)
        toPhrase(f)
        f.showWords()
        f.saveAsFile()
        clock = SetupFlow.SAVE_FILE_GRACE_MS + 1
        saveCalls.single().second(com.cairnlabs.core.recovery.SaveWordsOutcome.SAVED)
        assertFalse(f.wordsShown)
        assertEquals(0, f.welcomePage, "the screen that says the words are dead")
    }

    // ---- F22, F23: the system Back ---------------------------------------------------------

    @Test
    fun backStepsThroughTheValueScreensAndLeavesOnlyFromTheFirst() {
        val f = flow()
        assertFalse(f.handlesBack, "the first screen: Back may leave the app")
        f.showWelcomePage(2)
        assertTrue(f.handlesBack)
        f.back()
        assertEquals(1, f.welcomePage)
        f.back()
        assertEquals(0, f.welcomePage)
        assertFalse(f.handlesBack)
        f.back()
        assertEquals(0, f.welcomePage)
        assertEquals(SetupStep.WELCOME, f.step)
    }

    @Test
    fun leavingOnAValueScreenStaysOnIt() {
        val f = flow()
        f.showWelcomePage(2)
        f.onBackground()
        assertEquals(2, f.welcomePage)
    }

    @Test
    fun backBeforeTheWordsGoesAStepBackAndSaysNothing() {
        val f = flow()
        f.showWelcomePage(4)
        f.continueFromWelcome()
        assertEquals(SetupStep.ENTER, f.step, "the PIN comes straight after the value screens (P26.2)")
        f.back()
        assertEquals(SetupStep.WELCOME, f.step)
        assertEquals(4, f.welcomePage, "where Get started was")
        assertFalse(f.phraseDiscarded)

        f.continueFromWelcome()
        f.choose(UnlockKind.PATTERN)
        f.back()
        assertEquals(SetupStep.WELCOME, f.step)
        assertEquals(4, f.welcomePage)

        f.continueFromWelcome()
        f.choose(UnlockKind.PIN)
        f.entered(secret("111111".encodeToByteArray()))
        assertEquals(SetupStep.WARNINGS, f.step)
        f.back()
        assertEquals(SetupStep.ENTER, f.step)

        f.entered(secret(goodPin))
        assertEquals(SetupStep.CONFIRM, f.step)
        f.back()
        assertEquals(SetupStep.ENTER, f.step, "as Start over")
        assertTrue(handedOut.all { it.isClosed })
    }

    @Test
    fun backOnTheScreenLockStepReturnsToTheValueScreens() {
        platform.screenLock = false
        val f = flow()
        f.continueFromWelcome()
        assertEquals(SetupStep.NEEDS_SCREEN_LOCK, f.step)
        assertTrue(f.handlesBack)
        f.back()
        assertEquals(SetupStep.WELCOME, f.step)
    }

    // ---- P24.3: the repeat continues by itself ----

    @Test
    fun theRepeatOfAPinContinuesAtTheFirstsLengthOnly() {
        val f = flow()
        f.continueFromWelcome()
        assertNull(f.repeatContinuesAt, "not on the picker")
        assertNull(f.repeatContinuesAt, "not on the first entry")
        f.entered(secret(goodPin))
        assertEquals(SetupStep.CONFIRM, f.step)
        assertEquals(goodPin.size, f.repeatContinuesAt)
        // A wrong repeat of the same length: wiped, still on the repeat, still continuing at the same length.
        f.confirmed(secret("83920572".encodeToByteArray()))
        assertTrue(f.choice.mismatch)
        assertEquals(SetupStep.CONFIRM, f.step)
        assertEquals(goodPin.size, f.repeatContinuesAt)
        f.confirmed(secret(goodPin))
        assertEquals(SetupStep.SHOW_PHRASE, f.step)
        assertNull(f.repeatContinuesAt)
    }

    @Test
    fun aPatternRepeatKeepsItsOwnWay() {
        val f = flow()
        f.continueFromWelcome()
        f.choose(UnlockKind.PATTERN)
        f.entered(secret(irregularPattern))
        assertEquals(SetupStep.CONFIRM, f.step)
        assertNull(f.repeatContinuesAt, "a pattern is compared when the finger lifts")
        f.startOver()
        assertNull(f.repeatContinuesAt)
    }

    // ---- P24.2: "What will you keep here?" ----

    private fun foldersOf(vault: UnlockedVaultV2): List<String> = vault.manifest.albums.filter { it.forFiles }.map { it.name }

    private fun flowWithStarters() = SetupFlow(
        store = VaultStoreV2(fs),
        kindStore = UnlockKindStore(fs),
        platform = platform,
        worker = { task -> task() },
        main = { it() },
        calibrate = { calibration() },
        onCreated = { created += it },
        onAlreadyExists = { alreadyExists++ },
        newPhrase = { AppVaults.phrase().also { phraseMade = it } },
        starterFoldersAt = { 1_000L },
    ).also { it.start() }

    private fun createWith(picks: Set<KeepPick>, ending: (SetupFlow) -> Unit = { it.wroteDown(); it.keepWords() }): UnlockedVaultV2 {
        val f = flowWithStarters()
        f.continueFromWelcome()
        for (p in KeepPick.entries) if ((p in f.picks) != (p in picks)) f.togglePick(p)
        assertEquals(picks, f.picks)
        f.entered(secret(goodPin))
        f.confirmed(secret(goodPin))
        ending(f)
        assertEquals(SetupStep.DONE, f.step)
        return created.last()
    }

    @Test
    fun noPageComesBetweenTheValueScreensAndThePin() {
        // P26.2 (audit H7): "Create my vault" goes straight to the PIN; the picks stay at their default.
        val f = flow()
        f.continueFromWelcome()
        assertEquals(SetupStep.ENTER, f.step)
        assertTrue(f.handlesBack)
        assertEquals(KeepPicks.DEFAULT, f.picks)
        assertTrue(SetupStep.entries.map { it.name }.none { it == "PICK" })
    }

    @Test
    fun noPaperKindPickedMakesTheUsualPair() {
        val v = createWith(setOf(KeepPick.PHOTOS))
        assertEquals(listOf("IDs & cards", "Health records"), foldersOf(v))
        v.lock()
    }

    @Test
    fun nothingPickedMakesTheUsualPair() {
        val v = createWith(emptySet())
        assertEquals(listOf("IDs & cards", "Health records"), foldersOf(v))
        v.lock()
    }

    @Test
    fun onePaperKindMakesOnlyItsFolder() {
        val v = createWith(setOf(KeepPick.MONEY, KeepPick.NOTES))
        assertEquals(listOf("Money & tax"), foldersOf(v))
        v.lock()
    }

    @Test
    fun everyPaperKindMakesFourFoldersInTileOrder() {
        val v = createWith(KeepPick.entries.toSet())
        assertEquals(listOf("IDs & cards", "Health records", "Money & tax", "Work & study"), foldersOf(v))
        v.lock()
    }

    @Test
    fun thePicksChangeNothingInTheWordsEndings() {
        // The three words endings still reach the store exactly as before: written down and kept, removed, skipped.
        createWith(setOf(KeepPick.WORK)).let { v ->
            assertFalse(v.manifest.wordsNotSaved)
            assertNotNull(v.manifest.recoveryEntropy)
            v.lock()
        }
        fs = MemoryFileSystem()
        createWith(setOf(KeepPick.WORK)) { it.wroteDown(); it.removeWords() }.let { v ->
            assertFalse(v.manifest.wordsNotSaved)
            assertNull(v.manifest.recoveryEntropy)
            v.lock()
        }
        fs = MemoryFileSystem()
        createWith(setOf(KeepPick.WORK)) { it.skip(); it.skipConfirmed() }.let { v ->
            assertTrue(v.manifest.wordsNotSaved)
            assertNotNull(v.manifest.recoveryEntropy)
            v.lock()
        }
    }

    @Test
    fun thePicksSurviveBackFromThePadAndARestartResetsThem() {
        val f = flow()
        f.continueFromWelcome()
        f.togglePick(KeepPick.HEALTH)
        f.entered(secret(goodPin))
        f.back()
        assertEquals(SetupStep.ENTER, f.step)
        f.back()
        assertEquals(SetupStep.WELCOME, f.step)
        assertEquals(setOf(KeepPick.PHOTOS, KeepPick.HEALTH), f.picks)
        f.continueFromWelcome()
        f.entered(secret(goodPin))
        f.onBackground()
        assertEquals(SetupStep.WELCOME, f.step)
        assertEquals(KeepPicks.DEFAULT, f.picks, "leaving the app starts setup again, picks too")
    }

    @Test
    fun thePicksAreKeptForTheReadyScreenUntilTheFlowIsDisposed() {
        val f = flowWithStarters()
        f.continueFromWelcome()
        f.togglePick(KeepPick.IDS)
        f.entered(secret(goodPin))
        f.confirmed(secret(goodPin))
        f.wroteDown()
        f.keepWords()
        assertEquals(setOf(KeepPick.PHOTOS, KeepPick.IDS), f.picks)
        f.dispose()
        assertEquals(KeepPicks.DEFAULT, f.picks)
        created.single().lock()
    }

    @Test
    fun backFromTheWordsKeepsTheSameWordsForANewPinAndHidesThem() {
        val f = flow()
        toPhrase(f)
        val made = phraseMade!!
        val shown = f.words!!.toList()
        f.showWords()
        f.back()
        assertEquals(SetupStep.ENTER, f.step)
        assertNull(f.words)
        assertFalse(f.wordsShown)
        assertFalse(made.isClosed, "what was written down stays right")
        assertTrue(handedOut.all { it.isClosed }, "the confirmed pattern is dropped")

        f.choose(UnlockKind.PIN)
        f.entered(secret(goodPin))
        f.confirmed(secret(goodPin))
        assertEquals(SetupStep.SHOW_PHRASE, f.step)
        assertTrue(made === phraseMade, "no new words")
        assertEquals(shown, f.words)
        assertFalse(f.wordsShown)
        f.wroteDown()
        f.keepWords()
        created.single().lock()
        VaultStoreV2(fs).unlock(goodPin, platform.hardware).lock()
        AppVaults.phrase().use { VaultStoreV2(fs).unlockWithPhrase(it).close() }
    }

    @Test
    fun backPastTheChoiceAfterTheWordsDropsThemAndSaysSo() {
        val f = flow()
        f.showWelcomePage(4)
        toPhrase(f)
        val made = phraseMade!!
        f.back()
        assertEquals(SetupStep.ENTER, f.step)
        f.back()
        assertEquals(SetupStep.WELCOME, f.step, "Back from the pad, the first step (P21.33)")
        assertEquals(0, f.welcomePage)
        assertTrue(f.phraseDiscarded)
        assertTrue(made.isClosed)
        assertFalse(f.handlesBack)

        f.continueFromWelcome()
        assertFalse(f.phraseDiscarded)
        f.choose(UnlockKind.PATTERN)
        f.entered(secret(irregularPattern))
        f.confirmed(secret(irregularPattern))
        assertTrue(made !== phraseMade, "new words")
    }

    @Test
    fun leavingTheAppAfterBackFromTheWordsSaysSoToo() {
        val f = flow()
        toPhrase(f)
        f.back()
        f.onBackground()
        assertEquals(SetupStep.WELCOME, f.step)
        assertTrue(f.phraseDiscarded)
        assertTrue(phraseMade!!.isClosed)
    }

    @Test
    fun backOnTheSkipQuestionAndAfterAFailureReturnsToTheWords() {
        platform.busy = 1
        val f = flow()
        toPhrase(f)
        f.skip()
        f.back()
        assertEquals(SetupStep.SHOW_PHRASE, f.step)
        f.wroteDown()
        f.keepWords()
        assertEquals(SetupStep.FAILED, f.step)
        f.back()
        assertEquals(SetupStep.SHOW_PHRASE, f.step)
        f.wroteDown()
        f.keepWords()
        assertEquals(SetupStep.DONE, f.step)
        created.single().close()
    }

    @Test
    fun backDoesNothingWhileTheVaultIsMadeOrThePickerIsOpen() {
        val saving = flowWithSave()
        toPhrase(saving)
        saving.saveAsFile()
        saving.back()
        assertEquals(SetupStep.SAVING_FILE, saving.step)

        val f = flow()
        toPhrase(f)
        runWorkerInline = false
        f.wroteDown()
        f.keepWords()
        assertTrue(f.handlesBack, "Back must not leave while the vault is made")
        f.back()
        assertEquals(SetupStep.CREATING, f.step)
    }

    private class FakePlatform : SetupPlatform {
        var screenLock = true
        var screenReader = false
        var settingsOpened = 0
        var busy = 0
        val hardware = FakeHardwareSecret()

        override fun isScreenLockSet() = screenLock
        override fun openScreenLockSettings() {
            settingsOpened++
        }
        override fun isScreenReaderOn() = screenReader
        override fun hardwareSecret(): HardwareSecret {
            if (busy > 0) {
                busy--
                throw HardwareSecretTemporarilyUnavailableException()
            }
            return hardware
        }
    }

    // ---- P11.1b: the Pro trial starts when the vault is made ---------------------------

    @Test
    fun theTrialStartsWhenTheVaultIsMadeAndNotBefore() {
        var starts = 0
        val f = flow(startTrial = { starts++ })
        toPhrase(f)
        assertEquals(0, starts)
        f.wroteDown()
        f.keepWords()
        assertEquals(1, starts)
        created.single().lock()
    }

    @Test
    fun aTrialThatCannotStartDoesNotStopSetup() {
        val f = flow(startTrial = { error("no disk") })
        toPhrase(f)
        f.skip()
        f.skipConfirmed()
        assertEquals(SetupStep.DONE, f.step)
        created.single().lock()
    }

    @Test
    fun noTrialWhenAVaultTurnsOutToExist() {
        var starts = 0
        val f = flow(startTrial = { starts++ })
        toPhrase(f)
        AppVaults.create(fs).lock()
        f.wroteDown()
        f.keepWords()
        assertEquals(1, alreadyExists)
        assertEquals(0, starts)
    }

    // ---- P24.5: the Camera shortcut sheet after the Private camera page ----

    private class Launcher(var supported: Boolean = true) : com.cairnlabs.core.protection.CameraWhileLockedControl {
        var on = false
        val asked = mutableListOf<com.cairnlabs.core.protection.LockedShortcut>()
        val there = mutableSetOf<com.cairnlabs.core.protection.LockedShortcut>()
        override fun isOn() = on
        override fun set(on: Boolean): Boolean {
            this.on = on
            return true
        }
        override fun pinSupported() = supported
        override fun pinToHome(shortcut: com.cairnlabs.core.protection.LockedShortcut): Boolean {
            if (!on || !supported) return false
            asked += shortcut
            return true
        }
        override fun pinned() = if (on) there.toSet() else emptySet()
    }

    private fun flowWithLauncher(launcher: Launcher, proEnded: () -> Boolean = { false }, startTrial: () -> Unit = {}) = SetupFlow(
        store = VaultStoreV2(fs),
        kindStore = UnlockKindStore(fs),
        platform = platform,
        worker = { task -> task() },
        main = { it() },
        calibrate = { calibration() },
        onCreated = { created += it },
        onAlreadyExists = { alreadyExists++ },
        newPhrase = { AppVaults.phrase().also { phraseMade = it } },
        startTrial = startTrial,
        shortcutControl = launcher,
        proEnded = proEnded,
    ).also { it.start() }

    @Test
    fun theShortcutSheetIsOfferedOnceAndAddTurnsOnThenAsksTheLauncher() {
        val launcher = Launcher()
        val f = flowWithLauncher(launcher)
        f.offerShortcut()
        assertTrue(f.shortcutAsk)
        assertTrue(f.handlesBack, "Back closes the sheet, even on the first value page")
        f.addShortcut()
        assertFalse(f.shortcutAsk)
        assertTrue(launcher.on, "Capture while locked is on before the launcher is asked")
        assertEquals(listOf(com.cairnlabs.core.protection.LockedShortcut.CAPTURE), launcher.asked)
        assertEquals(com.cairnlabs.core.protection.LockedShortcut.CAPTURE, f.shortcutPins!!.asking)
        launcher.there += com.cairnlabs.core.protection.LockedShortcut.CAPTURE
        f.shortcutPins!!.answered()
        assertTrue(launcher.on, "added: it stays on into the new vault")
        // Once per setup: not again, nor after Back to the first page.
        f.showWelcomePage(0)
        f.offerShortcut()
        assertFalse(f.shortcutAsk)
        assertEquals(SetupStep.WELCOME, f.step, "the sheet changes no step")
    }

    @Test
    fun theLaunchersNoTurnsTheSwitchOffAgainAndSkipOrBackAsksNothing() {
        val launcher = Launcher()
        val f = flowWithLauncher(launcher)
        f.offerShortcut()
        f.addShortcut()
        f.shortcutPins!!.answered() // cancelled: nothing on the home screen
        assertFalse(launcher.on, "off again, as it was")

        val skipped = Launcher()
        val g = flowWithLauncher(skipped)
        g.showWelcomePage(1)
        g.offerShortcut()
        g.back()
        assertFalse(g.shortcutAsk)
        assertEquals(1, g.welcomePage, "Back closed only the sheet")
        g.offerShortcut()
        assertFalse(g.shortcutAsk, "not asked again")
        assertTrue(skipped.asked.isEmpty())
        assertFalse(skipped.on)
    }

    @Test
    fun noSheetWhereTheLauncherCannotPinOrOffTheValuePages() {
        val f = flowWithLauncher(Launcher(supported = false))
        f.offerShortcut()
        assertFalse(f.shortcutAsk)
        assertNull(flow().shortcutPins, "no control, no sheet")
        val g = flowWithLauncher(Launcher())
        g.continueFromWelcome()
        g.offerShortcut()
        assertFalse(g.shortcutAsk, "only on the value pages")
    }

    /** P24.R (Owner 2026-12-04): free during the trial, Pro after. Once Pro has ended on this install, no sheet. */
    @Test
    fun noSheetOnceProHasEnded() {
        val launcher = Launcher()
        val f = flowWithLauncher(launcher, proEnded = { true })
        f.offerShortcut()
        assertFalse(f.shortcutAsk)
        assertTrue(launcher.asked.isEmpty())
        assertFalse(launcher.on)
        // A read that fails offers it, as a first install (trial not started) does.
        val g = flowWithLauncher(Launcher(), proEnded = { error("unreadable") })
        g.offerShortcut()
        assertTrue(g.shortcutAsk)
    }

    /** P12.2 (Owner 2026-12-08): a new vault has "Capture while locked" on, with no Add. */
    @Test
    fun aNewVaultHasCaptureWhileLockedOnWithoutAnAdd() {
        val launcher = Launcher()
        val f = flowWithLauncher(launcher)
        f.offerShortcut()
        f.skipShortcut()
        toPhrase(f)
        assertFalse(launcher.on, "not before the vault exists")
        f.wroteDown()
        f.keepWords()
        assertEquals(SetupStep.DONE, f.step)
        assertTrue(launcher.on, "on once the vault is made, though the sheet was skipped")
        assertTrue(launcher.asked.isEmpty(), "nothing pinned without the owner's Add")
    }

    @Test
    fun aNewVaultHasItOnOnceProHasEnded() {
        // Review: not gated on Pro; opened without it, the locked camera asks for it (P24.R).
        val launcher = Launcher()
        val g = flowWithLauncher(launcher, proEnded = { true })
        g.offerShortcut()
        assertFalse(g.shortcutAsk, "no sheet once Pro has ended, as before")
        toPhrase(g)
        g.wroteDown()
        g.keepWords()
        assertEquals(SetupStep.DONE, g.step)
        assertTrue(launcher.on, "on though Pro has ended here")
    }

    @Test
    fun aCancelledAddBeforeTheVaultIsMadeStillEndsOn() {
        val launcher = Launcher()
        val f = flowWithLauncher(launcher)
        f.offerShortcut()
        f.addShortcut()
        f.shortcutPins!!.answered() // cancelled: nothing on the home screen
        assertFalse(launcher.on)
        toPhrase(f)
        f.wroteDown()
        f.keepWords()
        assertTrue(launcher.on)
    }

    /** The Add starts no trial and makes no vault. */
    @Test
    fun theSheetKnowsNothingOfProAndMakesNothing() {
        var trials = 0
        val launcher = Launcher()
        val f = flowWithLauncher(launcher, startTrial = { trials++ })
        f.offerShortcut()
        f.addShortcut()
        assertEquals(0, trials)
        assertTrue(created.isEmpty())
        assertTrue(fs.allFiles().none { it.startsWith("vault") }, "no vault file before setup makes one")
    }
}
