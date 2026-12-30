package com.cairnlabs.core.recovery

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.unlock.FakeUnlockPlatform
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P19.4: Settings > Recovery words, the current secret first (counted, never the fingerprint), then the words. */
class RecoveryWordsFlowTest {

    private lateinit var fs: MemoryFileSystem
    private lateinit var vault: UnlockedVaultV2
    private val platform = FakeUnlockPlatform()
    private val saves = mutableListOf<Pair<List<String>, (SaveWordsOutcome) -> Unit>>()

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        vault = AppVaults.phrase().use {
            VaultStoreV2(fs).create(AppVaults.pattern, it, AppVaults.hardware, AppVaults.PARAMETERS, AppVaults.PARAMETERS, wordsNotSaved = true)
        }
        UnlockKindStore(fs).write(UnlockKind.PATTERN)
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun flow() = RecoveryWordsFlow(
        VaultStoreV2(fs), UnlockKindStore(fs), platform, vault, { it() }, { it() }, onDamaged = {},
        saveWords = { words, done -> saves += words to done },
    ).also { it.start() }

    private fun failures() = (VaultStoreV2(fs).readAttempts() as AttemptsState.Known).failedAttempts

    private val expected by lazy { AppVaults.phrase().use { it.words() } }

    @Test
    fun theWordsShowOnlyAfterTheRightPatternAndWrongOnesCount() {
        val f = flow()
        assertEquals(WordsStep.CURRENT, f.step)
        assertNull(f.words)
        f.submitCurrent(SecretBytes.of(AppVaults.wrongPattern))
        assertTrue(f.wrong)
        assertEquals(WordsStep.CURRENT, f.step)
        assertEquals(1, failures(), "counted as on the unlock screen")
        assertNull(f.words)
        f.submitCurrent(SecretBytes.of(AppVaults.pattern))
        assertEquals(WordsStep.SHOW, f.step)
        assertEquals(expected, f.words)
        assertEquals("pattern", f.secretName)
    }

    @Test
    fun writtenDownMarksThemSavedAndDropsTheWords() {
        val f = flow()
        f.submitCurrent(SecretBytes.of(AppVaults.pattern))
        assertFalse(vault.wordsSaved)
        f.wroteDown()
        assertEquals(WordsStep.DONE, f.step)
        assertNull(f.words)
        assertTrue(vault.wordsSaved)
    }

    @Test
    fun aSavedFileMarksThemSavedACancelledOneGoesBackAFailedOneSaysSo() {
        val f = flow()
        f.submitCurrent(SecretBytes.of(AppVaults.pattern))
        f.saveAsFile()
        assertEquals(WordsStep.SAVING_FILE, f.step)
        assertEquals(expected, saves.single().first)
        saves.last().second(SaveWordsOutcome.CANCELLED)
        assertEquals(WordsStep.SHOW, f.step)
        assertFalse(vault.wordsSaved)
        f.saveAsFile()
        saves.last().second(SaveWordsOutcome.FAILED)
        assertTrue(f.saveFailed)
        assertFalse(vault.wordsSaved)
        f.saveAsFile()
        saves.last().second(SaveWordsOutcome.SAVED)
        assertEquals(WordsStep.DONE, f.step)
        assertTrue(vault.wordsSaved)
    }

    @Test
    fun leavingTheScreenDropsTheWords() {
        val f = flow()
        f.submitCurrent(SecretBytes.of(AppVaults.pattern))
        f.dispose()
        assertNull(f.words)
        assertFalse(vault.wordsSaved, "nothing was chosen")
    }

    @Test
    fun anOlderVaultKeepsNoWordsAndSaysSo() {
        vault.commitIndex(vault.manifest.copy(generation = vault.manifest.generation + 1, recoveryEntropy = null, wordsNotSaved = false))
        val f = flow()
        assertEquals(WordsStep.NOT_KEPT, f.step)
        f.submitCurrent(SecretBytes.of(AppVaults.pattern))
        assertEquals(WordsStep.NOT_KEPT, f.step, "no pad to try")
        assertEquals(0, failures())
    }

    @Test
    fun theRowSaysWhereTheWordsStand() {
        assertEquals("Not saved yet", com.cairnlabs.core.ui.RecoveryWordsText.rowDetail(kept = true, saved = false))
        assertEquals("Saved", com.cairnlabs.core.ui.RecoveryWordsText.rowDetail(kept = true, saved = true))
        assertEquals("Not kept on this phone", com.cairnlabs.core.ui.RecoveryWordsText.rowDetail(kept = false, saved = true))
    }

    // ---- P19.8: "Don't keep them on this phone" ----------------------------------------

    @Test
    fun dontKeepRemovesTheWordsForGoodAndTheyCountAsSaved() {
        val f = flow()
        f.submitCurrent(SecretBytes.of(AppVaults.pattern))
        f.dontKeep()
        assertEquals(WordsStep.REMOVED, f.step)
        assertNull(f.words)
        assertFalse(vault.wordsKept)
        assertTrue(vault.wordsSaved, "option 1: the owner says they have them, so backups may be turned on")
        assertNull(vault.recoveryWords())
        // Read from disk: gone there too, and the page says so without a pad.
        vault.close()
        vault = AppVaults.open(fs)
        assertFalse(vault.wordsKept)
        assertEquals(WordsStep.NOT_KEPT, flow().step)
        // They still open the vault's recovery slot.
        AppVaults.phrase().use { VaultStoreV2(fs).unlockWithPhrase(it).close() }
    }

    @Test
    fun dontKeepOnlyFromTheWords() {
        val f = flow()
        f.dontKeep()
        assertEquals(WordsStep.CURRENT, f.step, "not before the PIN")
        assertTrue(vault.wordsKept)
    }
    @Test
    fun theWordsStartHiddenAndAreHiddenAgainOnceTheyGo() {
        val f = flow()
        f.submitCurrent(SecretBytes.of(AppVaults.pattern))
        assertFalse(f.wordsShown)
        f.showWords()
        assertTrue(f.wordsShown)
        f.dispose()
        assertFalse(f.wordsShown)
        assertNull(f.words)
    }
}
