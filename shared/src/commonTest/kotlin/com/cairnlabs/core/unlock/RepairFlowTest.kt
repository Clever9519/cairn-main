package com.cairnlabs.core.unlock

import kotlin.test.assertFalse
import com.cairnlabs.core.crypto.Argon2idCalibration
import com.cairnlabs.core.crypto.Argon2idCalibrationException
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.RepairResultV2
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P5.3: the recovery-phrase reset and repair (spec §7.4), driven end to end. */
class RepairFlowTest {

    private lateinit var fs: MemoryFileSystem
    private val platform = FakeUnlockPlatform()
    private val repaired = mutableListOf<RepairResultV2>()
    private var calibrate: () -> Argon2idCalibration = { Argon2idCalibration(AppVaults.PARAMETERS, 1, 1, false, false, true) }
    private val handedOut = mutableListOf<SecretBytes>()

    private val newPin = "83920571".encodeToByteArray()

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        AppVaults.create(fs).lock()
        UnlockKindStore(fs).write(UnlockKind.PATTERN)
    }

    private fun flow(reason: RepairReason = RepairReason.FORGOT) = RepairFlow(
        store = VaultStoreV2(fs),
        kindStore = UnlockKindStore(fs),
        platform = platform,
        worker = { it() },
        main = { it() },
        calibrate = { calibrate() },
        reason = reason,
        onRepaired = { repaired += it },
    ).also { it.start() }

    private fun words(): List<String> = AppVaults.phrase().use { it.words() }
    private fun secret(bytes: ByteArray) = SecretBytes.of(bytes).also { handedOut += it }

    /** Phrase, then a new PIN entered twice. */
    private fun throughNewPin(f: RepairFlow, phrase: List<String> = words()) {
        f.phraseEntered(phrase)
        assertEquals(RepairStep.ENTER, f.step)
        f.choose(UnlockKind.PIN)
        f.entered(secret(newPin))
        assertEquals(RepairStep.CONFIRM, f.step)
        f.confirmed(secret(newPin))
    }

    @Test
    fun forgotPatternSetsANewPinAndOnlyItOpens() {
        val f = flow()
        throughNewPin(f)
        val result = repaired.single()
        result.vault.lock()
        VaultStoreV2(fs).unlock(newPin, AppVaults.hardware).lock()
        assertFailsWith<Exception> { VaultStoreV2(fs).unlock(AppVaults.pattern, AppVaults.hardware) }
        assertEquals(UnlockKind.PIN, UnlockKindStore(fs).read(), "unlock.kind follows the new choice")
        assertEquals(1, platform.biometricKeysDeleted, "the dropped slot's key goes too")
        assertTrue(handedOut.all { it.isClosed })
    }

    @Test
    fun aRepairResetsTheCounter() {
        fs.writeDurably("vault/vault.attempts", ByteArray(32) { 9 })
        throughNewPin(flow())
        repaired.single().vault.lock()
        assertEquals(0, (VaultStoreV2(fs).readAttempts() as AttemptsState.Known).failedAttempts)
    }

    @Test
    fun aMistypedPhraseIsCaughtByItsChecksumBeforeAnythingElse() {
        // The checksum is 4 bits, so 15 in 16 single-word slips fail it; pick one that does.
        // The other 1 in 16 reach the repair and come back as WRONG_PHRASE.
        val f = flow()
        val typo = words().toMutableList()
        typo[4] = com.cairnlabs.core.crypto.Bip39EnglishWordlist.words.first { candidate ->
            candidate != words()[4] && runCatching {
                com.cairnlabs.core.crypto.RecoveryPhrase.fromWords(typo.toMutableList().also { it[4] = candidate }).close()
            }.isFailure
        }
        f.phraseEntered(typo)
        assertEquals(RepairStep.PHRASE, f.step)
        assertEquals(RepairError.INVALID_PHRASE, f.error)
    }

    @Test
    fun anotherVaultsPhraseIsRefusedAtTheWordsWithNothingElseAsked() {
        // F28: refused at step 1, before a new PIN is asked for.
        val f = flow()
        val before = fs.allFiles().associateWith { fs.readBytes(it).toList() }
        f.phraseEntered(AppVaults.wrongPhrase().use { it.words() })
        assertEquals(RepairStep.PHRASE, f.step)
        assertEquals(RepairError.WRONG_PHRASE, f.error)
        assertFalse(f.checking)
        assertTrue(repaired.isEmpty())
        assertEquals(before, fs.allFiles().associateWith { fs.readBytes(it).toList() }, "nothing written")
        // The right words then go on.
        f.phraseEntered(words())
        assertEquals(RepairStep.ENTER, f.step)
        assertEquals(null, f.error)
    }

    @Test
    fun wordsTheCheckCannotBeSureOfStillReachTheRepairWhichRefusesThem() {
        // The late path: a damaged slot might have been this vault's, so the check lets the words on; the repair
        // then finds no slot opens under an intact header and refuses them, wiping everything.
        val header = fs.readBytes("vault/vault.hdr")
        header[200] = (header[200].toInt() xor 1).toByte() // slot 0's CRC fails
        fs.writeDurably("vault/vault.hdr", header)
        val f = flow()
        throughNewPin(f, AppVaults.wrongPhrase().use { it.words() })
        assertEquals(RepairStep.PHRASE, f.step)
        assertEquals(RepairError.WRONG_PHRASE, f.error)
        assertTrue(handedOut.all { it.isClosed })
        assertTrue(repaired.isEmpty())
    }

    /** A worker that runs only when told to, so the main thread can act while a check is under way. */
    private class QueuedWorker {
        val queue = ArrayDeque<() -> Unit>()
        fun post(job: () -> Unit) { queue.addLast(job) }
        fun runAll() { while (queue.isNotEmpty()) queue.removeFirst()() }
    }

    private fun queuedFlow(worker: QueuedWorker) = RepairFlow(
        store = VaultStoreV2(fs),
        kindStore = UnlockKindStore(fs),
        platform = platform,
        worker = worker::post,
        main = { it() },
        calibrate = { calibrate() },
        reason = RepairReason.FORGOT,
        onRepaired = { repaired += it },
    ).also { it.start() }

    @Test
    fun theWordsAreCheckedOnTheWorkerAndASecondSubmitIsIgnored() {
        val w = QueuedWorker()
        val f = queuedFlow(w)
        w.runAll() // calibration
        f.phraseEntered(AppVaults.wrongPhrase().use { it.words() })
        assertTrue(f.checking)
        assertEquals(RepairStep.PHRASE, f.step)
        f.phraseEntered(words()) // ignored: no second check
        assertEquals(1, w.queue.size)
        w.runAll()
        assertFalse(f.checking)
        assertEquals(RepairStep.PHRASE, f.step)
        assertEquals(RepairError.WRONG_PHRASE, f.error)
    }

    @Test
    fun aNewSubmitClearsTheOldError() {
        val w = QueuedWorker()
        val f = queuedFlow(w)
        f.phraseEntered(AppVaults.wrongPhrase().use { it.words() })
        w.runAll()
        assertEquals(RepairError.WRONG_PHRASE, f.error)
        f.phraseEntered(words())
        assertEquals(null, f.error)
        w.runAll()
        assertEquals(RepairStep.ENTER, f.step)
    }

    @Test
    fun aLateResultAfterCancelDoesNothing() {
        val w = QueuedWorker()
        val f = queuedFlow(w)
        f.phraseEntered(words())
        assertFalse(f.back(), "the words: Back is Cancel")
        f.dispose()
        assertFalse(f.checking)
        w.runAll()
        assertEquals(RepairStep.PHRASE, f.step)
        assertEquals(null, f.error)
    }

    @Test
    fun aLateResultAfterLeavingTheAppDoesNothing() {
        val w = QueuedWorker()
        val f = queuedFlow(w)
        f.phraseEntered(AppVaults.wrongPhrase().use { it.words() })
        f.onBackground()
        assertFalse(f.checking)
        w.runAll()
        assertEquals(RepairStep.PHRASE, f.step)
        assertEquals(null, f.error, "the late refusal is not shown")
        // The words can be entered again and go on.
        f.phraseEntered(words())
        w.runAll()
        assertEquals(RepairStep.ENTER, f.step)
    }

    @Test
    fun aV1VaultChecksItsWordsWithTheV1Engine() {
        val v1fs = MemoryFileSystem()
        com.cairnlabs.core.engine.TestVaults.create(v1fs).lock()
        val before = v1fs.allFiles().associateWith { v1fs.readBytes(it).toList() }
        val f = RepairFlow(
            VaultStoreV2(v1fs), UnlockKindStore(v1fs), platform, { it() }, { it() }, { calibrate() }, RepairReason.FORGOT,
            onRepaired = { repaired += it }, legacy = com.cairnlabs.core.engine.VaultStore(v1fs),
        ).also { it.start() }
        f.phraseEntered(com.cairnlabs.core.engine.TestVaults.wrongPhrase().use { it.words() })
        assertEquals(RepairStep.PHRASE, f.step)
        assertEquals(RepairError.WRONG_PHRASE, f.error)
        assertEquals(before, v1fs.allFiles().associateWith { v1fs.readBytes(it).toList() }, "nothing written")
        f.phraseEntered(com.cairnlabs.core.engine.TestVaults.phrase().use { it.words() })
        assertEquals(RepairStep.ENTER, f.step)
        f.dispose()
    }

    @Test
    fun aLateRightResultAfterLeavingTheAppDoesNotMoveOn() {
        val w = QueuedWorker()
        val f = queuedFlow(w)
        f.phraseEntered(words())
        f.onBackground()
        w.runAll()
        assertEquals(RepairStep.PHRASE, f.step, "no step 2 with words the screen no longer holds")
        assertFalse(f.back(), "nothing is held: still the words step")
    }

    @Test
    fun aKeyGoneVaultGetsANewDeviceKey() {
        platform.keyGone = true
        throughNewPin(flow(RepairReason.KEY_GONE))
        repaired.single().vault.lock()
        assertEquals(1, platform.resetKeysMade)
    }

    @Test
    fun aDamagedHeaderIsRepaired() {
        val header = fs.readBytes("vault/vault.hdr")
        header[200] = (header[200].toInt() xor 1).toByte()
        fs.writeDurably("vault/vault.hdr", header)
        throughNewPin(flow(RepairReason.DAMAGED))
        repaired.single().vault.lock()
        VaultStoreV2(fs).unlock(newPin, AppVaults.hardware).lock()
    }

    @Test
    fun unreadableItemsNeedConsentBeforeAnythingIsWritten() {
        val a = AppVaults.open(fs).use { it.addItem(AppVaults.photo(), AppVaults.source(AppVaults.content(5_000)), null) }
        val older = fs.readBytes("vault/index")
        AppVaults.open(fs).use { it.deleteForGood(a.id) }
        fs.writeDurably("vault/index", older) // names A, whose key was destroyed

        val f = flow(RepairReason.ROLLBACK)
        val before = fs.allFiles().associateWith { fs.readBytes(it).toList() }
        throughNewPin(f)
        assertEquals(RepairStep.CONSENT, f.step)
        assertEquals(1, f.unreadableCount)
        assertEquals(before, fs.allFiles().associateWith { fs.readBytes(it).toList() }, "nothing written yet")

        f.agreeToLeaveOut()
        val result = repaired.single()
        assertEquals(listOf(a.id), result.droppedItems)
        result.vault.lock()
    }

    @Test
    fun aBusyKeystoreCanBeRetriedWithNothingLost() {
        var calls = 0
        val busyOnce = object : UnlockPlatform by platform {
            override fun deviceKeyForReset() =
                if (calls++ == 0) throw com.cairnlabs.core.crypto.HardwareSecretTemporarilyUnavailableException() else platform.deviceKeyForReset()
        }
        val f = RepairFlow(VaultStoreV2(fs), UnlockKindStore(fs), busyOnce, { it() }, { it() }, { calibrate() }, RepairReason.FORGOT, onRepaired = { repaired += it })
        f.start()
        throughNewPin(f)
        assertEquals(RepairStep.FAILED, f.step)
        assertEquals(RepairError.KEYSTORE_BUSY, f.error)
        f.retry()
        repaired.single().vault.lock()
    }

    @Test
    fun noMemoryForArgon2idIsSaid() {
        calibrate = { throw Argon2idCalibrationException("none") }
        val f = flow()
        throughNewPin(f)
        assertEquals(RepairStep.FAILED, f.step)
        assertEquals(RepairError.NOT_ENOUGH_MEMORY, f.error)
    }

    @Test
    fun leavingTheAppWipesAndReturnsToThePhrase() {
        val f = flow()
        f.phraseEntered(words())
        f.choose(UnlockKind.PIN)
        f.entered(secret(newPin))
        f.onBackground()
        assertEquals(RepairStep.PHRASE, f.step)
        assertTrue(handedOut.all { it.isClosed })
    }

    @Test
    fun theNewSecretStartsAsTheOldKind() {
        UnlockKindStore(fs).write(UnlockKind.PIN)
        assertEquals(UnlockKind.PIN, flow().choice.kind)
    }
    @Test
    fun backGoesAStepBackAndLeavesFromTheWords() {
        val f = flow()
        assertFalse(f.back(), "the words: Back is Cancel")
        f.phraseEntered(words())
        assertTrue(f.back())
        assertEquals(RepairStep.PHRASE, f.step)
        f.phraseEntered(words())
        assertEquals(RepairStep.ENTER, f.step, "P27.2: the PIN pad comes first")
        assertTrue(f.back())
        assertEquals(RepairStep.PHRASE, f.step)
        f.phraseEntered(words())
        f.choose(UnlockKind.PIN)
        f.entered(secret("111111".encodeToByteArray()))
        assertEquals(RepairStep.WARNINGS, f.step)
        assertTrue(f.back())
        assertEquals(RepairStep.ENTER, f.step)
        f.entered(secret(newPin))
        assertTrue(f.back())
        assertEquals(RepairStep.ENTER, f.step)
        assertTrue(handedOut.all { it.isClosed })
        assertTrue(repaired.isEmpty())
    }

    @Test
    fun p28APatternOwnerOpensOnThePatternPadAndAPinOwnerOnThePinPad() {
        val f = flow()
        f.phraseEntered(words())
        assertEquals(UnlockKind.PATTERN, f.choice.kind)
        f.dispose()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        val g = flow()
        g.phraseEntered(words())
        assertEquals(UnlockKind.PIN, g.choice.kind)
        g.dispose()
    }

    @Test
    fun p28AScreenReaderKeepsAPatternOwnerOnThePinPad() {
        platform.screenReader = true
        val f = flow()
        f.phraseEntered(words())
        assertEquals(UnlockKind.PIN, f.choice.kind)
        f.dispose()
    }

    @Test
    fun p28StartOverGoesBackToTheOwnersOwnPad() {
        val f = flow()
        f.phraseEntered(words())
        f.choose(UnlockKind.PIN)
        f.entered(secret(newPin))
        f.startOver()
        assertEquals(RepairStep.ENTER, f.step)
        assertEquals(UnlockKind.PATTERN, f.choice.kind)
        f.dispose()
    }

    @Test
    fun p27StartsOnThePinPadAndTheRepeatContinuesAtTheFirstLength() {
        val f = flow()
        f.phraseEntered(words())
        assertEquals(RepairStep.ENTER, f.step)
        f.choose(UnlockKind.PIN)
        assertEquals(UnlockKind.PIN, f.choice.kind)
        assertNull(f.repeatContinuesAt, "nothing entered yet")
        f.entered(secret(newPin))
        assertEquals(RepairStep.CONFIRM, f.step)
        assertEquals(newPin.size, f.repeatContinuesAt)
        // Leaving (Cancel, Back) drops the first entry: nothing is held.
        f.dispose()
        assertFalse(f.choice.hasFirst)
        assertTrue(handedOut.all { it.isClosed })
    }

    @Test
    fun backAfterAFailureIsCancel() {
        calibrate = { throw Argon2idCalibrationException("none") }
        val f = flow()
        throughNewPin(f)
        assertEquals(RepairStep.FAILED, f.step)
        assertFalse(f.back())
    }
}
