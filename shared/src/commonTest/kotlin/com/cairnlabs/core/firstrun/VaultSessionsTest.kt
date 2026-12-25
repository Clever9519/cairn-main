package com.cairnlabs.core.firstrun

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.protection.DecoySetupFlow
import com.cairnlabs.core.protection.DecoyStatus
import com.cairnlabs.core.protection.DuressSetupFlow
import com.cairnlabs.core.protection.DuressStatus
import com.cairnlabs.core.protection.ProtectionModel
import com.cairnlabs.core.recovery.RecoveryWordsFlow
import com.cairnlabs.core.recovery.SaveWordsOutcome
import com.cairnlabs.core.ui.VaultWords
import com.cairnlabs.core.unlock.BiometricWords
import com.cairnlabs.core.unlock.ChangeSecretFlow
import com.cairnlabs.core.unlock.FakeUnlockPlatform
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P33.13: the iPhone Vault tab's secret pages, driven one key at a time as SwiftUI drives them. */
class VaultSessionsTest {

    private lateinit var fs: MemoryFileSystem
    private lateinit var vault: UnlockedVaultV2
    private val platform = FakeUnlockPlatform()
    private val background = mutableListOf<() -> Unit>()
    private val locks = mutableListOf<() -> Unit>()
    private val saves = mutableListOf<(SaveWordsOutcome) -> Unit>()
    private val hooks = PageHooks(
        background = { l -> background += l; { background -= l } },
        onLock = { l -> locks += l; { locks -= l } },
    )
    private val expected by lazy { AppVaults.phrase().use { it.words() } }

    private val newPin = "73950264"
    private val decoyPin = "58392047"
    private val duressPin = "60718254"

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

    private fun failures() = (VaultStoreV2(fs).readAttempts() as AttemptsState.Known).failedAttempts

    private fun change() = ChangeSecretSession(
        ChangeSecretFlow(VaultStoreV2(fs), UnlockKindStore(fs), platform, vault, { it() }, { it() }, onDamaged = {}), hooks, { false },
    )

    private fun words() = RecoveryWordsSession(
        RecoveryWordsFlow(
            VaultStoreV2(fs), UnlockKindStore(fs), platform, vault, { it() }, { it() }, onDamaged = {}, saveWords = { _, done -> saves += done },
        ),
        hooks, { false },
    )

    private fun decoy(note: String? = null) = DecoySetupSession(
        DecoySetupFlow(vault, VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onDamaged = {}), hooks, { false }, { it(note) },
    )

    private fun duress() = DuressSetupSession(
        DuressSetupFlow(vault, VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onDamaged = {}), hooks, { false },
    )

    private fun AskSecretModel.draw(dots: ByteArray) {
        patternBegin()
        dots.forEach { patternTouch(it.toInt()) }
        patternEnd()
    }

    private fun NewSecretModel.type(pin: String) = pin.forEach { press(if (it == '0') 9 else it - '1') }

    private fun NewSecretModel.typeTwice(pin: String) {
        type(pin)
        ok()
        assertTrue(isConfirming)
        type(pin) // goes on by itself at the first PIN's length
    }

    private fun lockNow() = locks.toList().forEach { it() }

    @Test
    fun changingThePinAsksTheOldOneCountsWrongTriesAndSetsTheNew() {
        val s = change()
        assertTrue(s.asksCurrent)
        assertFalse(s.choosing)
        s.current.draw(AppVaults.wrongPattern)
        assertTrue(s.current.wrong)
        assertTrue(s.current.line().alarm)
        assertEquals(1, failures(), "counted as on the unlock screen")
        s.current.draw(AppVaults.pattern)
        assertTrue(s.choosing)
        if (s.secret.pattern) s.secret.switchKind()
        s.secret.typeTwice(newPin)
        assertTrue(s.done)
        assertEquals("PIN", s.what)
        assertTrue(s.leave())
        s.close()
        VaultStoreV2(fs).unlock(newPin.encodeToByteArray(), AppVaults.hardware).close()
        assertTrue(background.isEmpty() && locks.isEmpty(), "nothing listens after the page")
    }

    @Test
    fun anAcceptedPatternLeavesThePad() {
        val s = change()
        s.current.draw(AppVaults.wrongPattern)
        assertTrue((s.current.patternPadModel?.length ?: 0) > 0, "a wrong one stays drawn")
        s.current.draw(AppVaults.pattern)
        s.current.clear() // the page it was on is gone (AskSecretPage's onDisappear)
        assertEquals(0, s.current.patternPadModel?.length)
        if (!s.secret.pattern) s.secret.switchKind()
        val fresh = byteArrayOf(0, 4, 8, 5, 2, 1, 6)
        repeat(2) {
            s.secret.patternBegin()
            fresh.forEach { s.secret.patternTouch(it.toInt()) }
            s.secret.patternEnd()
            if (s.secret.warned) s.secret.useAnyway()
        }
        assertTrue(s.done)
        assertEquals(0, s.secret.patternPadModel?.length ?: 0)
        s.close()
    }

    @Test
    fun aLockClosesThePageAndNothingWorksAfter() {
        val s = change()
        s.current.draw(AppVaults.pattern)
        if (s.secret.pattern) s.secret.switchKind()
        s.secret.type("7395")
        lockNow()
        assertNull(s.secret.pin, "the pad is wiped and gone")
        assertNull(s.current.pin)
        assertFalse(s.current.padEnabled())
        s.secret.press(1)
        s.secret.ok()
        s.retry()
        assertTrue(s.leave(), "Back always leaves a closed page")
        s.close()
        assertTrue(background.isEmpty() && locks.isEmpty())
    }

    @Test
    fun leavingTheAppWipesWhatWasTyped() {
        val s = change()
        s.current.patternBegin()
        s.current.patternTouch(0)
        s.current.patternTouch(1)
        background.toList().forEach { it() }
        assertEquals(0, s.current.patternPadModel?.length)
        s.current.draw(AppVaults.pattern)
        if (s.secret.pattern) s.secret.switchKind()
        s.secret.type("7395")
        background.toList().forEach { it() }
        assertEquals(0, s.secret.pin?.length)
        s.close()
    }

    @Test
    fun theWordsComeOnlyAfterThePatternAndTheShowButton() {
        val s = words()
        assertNull(s.wordAt(0))
        s.showWords()
        s.dontKeep()
        s.wroteDown()
        s.saveAsFile()
        assertTrue(s.asksCurrent && saves.isEmpty(), "no button works before the pattern")
        s.current.draw(AppVaults.pattern)
        assertTrue(s.showsWords)
        assertNull(s.wordAt(0), "hidden until Show")
        s.wroteDown()
        s.dontKeep()
        assertTrue(s.showsWords, "words not seen cannot be marked saved or removed")
        s.showWords()
        assertEquals(expected, (0 until 12).map { s.wordAt(it) })
        assertNull(s.wordAt(12))
        s.saveAsFile()
        assertTrue(s.savingFile)
        assertFalse(s.leave(), "the page waits for the folder picker")
        saves.last()(SaveWordsOutcome.FAILED)
        assertTrue(s.saveFailed)
        assertFalse(vault.wordsSaved)
        s.wroteDown()
        assertTrue(s.done)
        assertTrue(vault.wordsSaved)
        assertNull(s.wordAt(0))
        s.close()
    }

    @Test
    fun aLockTakesTheWordsAway() {
        val s = words()
        s.current.draw(AppVaults.pattern)
        s.showWords()
        assertNotNull(s.wordAt(3))
        lockNow()
        assertNull(s.wordAt(3))
        s.saveAsFile()
        assertTrue(saves.isEmpty(), "a late tap writes no file")
        assertFalse(vault.wordsSaved)
    }

    @Test
    fun aDecoyIsSetUpInTheKindTheUnlockScreenShows() {
        UnlockKindStore(fs).write(UnlockKind.PIN)
        val s = decoy(note = "note")
        assertTrue(s.explains)
        s.chooseKind(pattern = true)
        s.skipWords()
        assertTrue(s.explains, "buttons of later steps do nothing")
        s.begin()
        assertTrue(s.choosing && !s.secret.offersOtherKind)
        assertNotNull(s.secret.note, "it says why there is no choice")
        s.secret.typeTwice(decoyPin)
        assertTrue(s.showsWords)
        assertNull(s.wordAt(0))
        assertNull(s.note)
        s.doneSeen()
        assertNull(s.note, "only on the last page")
        s.skipWords()
        assertTrue(s.done)
        s.doneSeen()
        assertEquals("note", s.note)
        assertEquals(DecoyStatus.ON, ProtectionModel.of(vault.manifest).decoy)
        s.close()
        VaultStoreV2(fs).unlock(decoyPin.encodeToByteArray(), AppVaults.hardware).use { assertTrue(it.items.isEmpty()) }
    }

    @Test
    fun aLockDuringDecoySetupMakesNone() {
        UnlockKindStore(fs).write(UnlockKind.PIN)
        val s = decoy()
        s.begin()
        s.secret.typeTwice(decoyPin)
        s.showWords()
        lockNow()
        assertNull(s.wordAt(0))
        s.skipWords()
        s.wroteDown()
        s.saveAsFile()
        s.keepWords()
        s.removeWords()
        assertEquals(DecoyStatus.NONE, ProtectionModel.of(vault.manifest).decoy)
    }

    @Test
    fun theDuressPinNeedsItsTickAndIsRefusedWhenItOpensAVault() {
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.phrase().use { vault.setUpDecoy(decoyPin.encodeToByteArray(), com.cairnlabs.core.crypto.RecoveryPhrase.generate(), AppVaults.hardware) }
        val s = duress()
        assertTrue(s.explains && !s.changing)
        s.begin(understood = false)
        assertTrue(s.explains, "nothing is chosen before the tick")
        s.begin(understood = true)
        assertTrue(s.choosing)
        s.secret.typeTwice(decoyPin)
        assertFalse(s.done)
        assertEquals(DecoySetupFlow.IN_USE, s.secret.hint?.line, "it says so by the dots, not whose it is")
        assertEquals(DuressStatus.OFF, ProtectionModel.of(vault.manifest).duress)
        s.secret.typeTwice(duressPin)
        assertTrue(s.done)
        assertEquals(DuressStatus.ON, ProtectionModel.of(vault.manifest).duress)
        assertTrue(s.leave())
        s.close()
        assertTrue(duress().also { it.close() }.changing)
    }

    @Test
    fun theIphoneWordsNameNothingItHasNot() {
        val before = BiometricWords.now
        BiometricWords.now = BiometricWords.Words.iphone("Face ID", "the iPhone's Face ID or passcode")
        val said = try { iphoneTexts() } finally { BiometricWords.now = before }
        for (other in listOf("Google", "Drive", "Android", "Play", "uninstall", "launcher", "screenshot", "fingerprint", "while locked", "—")) {
            assertFalse(other.lowercase() in said.lowercase(), other)
        }
        assertEquals(3, VaultWords.duressFacts(null).size)
        assertEquals(4, VaultWords.DECOY_POINTS.size)
        assertTrue("erases" in VaultWords.DURESS_IS_ON_DETAIL && "erase" in VaultWords.UNDERSTAND.lowercase())
    }

    private fun iphoneTexts() =
        buildList {
            // P33.14a
            with(VaultWords) {
                addAll(listOf(BACK_UP_NOW, NOT_UP_TO_DATE, CHOOSE_FOLDER_AGAIN, BACKUP_NOTE, NO_FOLDER_YET, WORDS_FIRST, AUTOMATIC, FOLDER, AUTOMATIC_NOTE))
                addAll(listOf(FOLDER_OFF_TITLE, FOLDER_OFF_BODY, BY_HAND_NOTE, REMIND_NOTE, NEVER_BACKED_UP, WHY_BACK_UP, savedAs("backup.vault")))
                add(backupMessage(com.cairnlabs.core.backup.auto.AutoBackupModel.REFUSED_FOLDER))
                addAll(com.cairnlabs.core.backup.CheckResult.entries.map(::checkText))
            }
            addAll(VaultWords.DECOY_POINTS.map { it.title + it.detail })
            addAll(VaultWords.DURESS_POINTS.map { it.title })
            for (kind in listOf(UnlockKind.PIN, UnlockKind.PATTERN)) {
                addAll(VaultWords.duressFacts(kind).map { it.title + it.detail })
                add(VaultWords.duressLaw(kind))
                add(VaultWords.decoyDeleteBody(duressOn = true, kind))
                add(VaultWords.decoyDeleteDetail(duressOn = true, kind))
            }
            add(VaultWords.ERASE_BODY)
            add(VaultWords.RESTORE_BODY)
            // Build 22: OFFLINE_DETAIL names Google Drive, the one thing the iPhone app now connects to (IphoneOnboardingTest).
            add(VaultWords.LOCK_AFTER_NOTE)
            add(VaultWords.SAVE_FILE_BODY)
        }.joinToString("\n")
}
