package com.cairnlabs.core.unlock

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setDuressSecret
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.recovery.RecoveryWordsFlow
import com.cairnlabs.core.recovery.WordsStep
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/**
 * P21.12, spec v2 §2 "Pattern or PIN, per area" (W-15): each area keeps its own kind, `unlock.kind` only says which
 * pad is shown first, and the other pad is one tap away wherever a current pattern or PIN is asked.
 */
class OtherPadTest {

    private val platform = FakeUnlockPlatform()
    private lateinit var fs: MemoryFileSystem
    private var realArea = -1

    private val decoyPattern = byteArrayOf(6, 3, 0, 1, 2, 5)
    private val duressPattern = byteArrayOf(8, 7, 6, 3, 4, 5)
    private val newPin = "83920571".encodeToByteArray()

    /** A pattern vault with a pattern decoy and a pattern duress secret, as the app sets them up. */
    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        AppVaults.create(fs).use { real ->
            realArea = real.area
            UnlockKindStore(fs).write(UnlockKind.PATTERN)
            RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 11 + 1).toByte() }).use { real.setUpDecoy(decoyPattern, it, AppVaults.hardware) }
            real.setDuressSecret(duressPattern, AppVaults.hardware)
        }
    }

    private val opened = mutableListOf<UnlockedVaultV2>()

    private fun unlockScreen() = UnlockFlow(
        VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onUnlocked = { v, _ -> opened += v },
    ).also { it.start() }

    private fun open(secret: ByteArray) = VaultStoreV2(fs).unlock(secret, AppVaults.hardware)

    private fun changeFlow(vault: UnlockedVaultV2) = ChangeSecretFlow(
        VaultStoreV2(fs), UnlockKindStore(fs), platform, vault, { it() }, { it() }, onDamaged = {},
    ).also { it.start() }

    private fun wordsFlow(vault: UnlockedVaultV2) = RecoveryWordsFlow(
        VaultStoreV2(fs), UnlockKindStore(fs), platform, vault, { it() }, { it() }, onDamaged = {},
        saveWords = { _, _ -> },
    ).also { it.start() }

    /** The app's own Change pattern or PIN, from the area [current] opens. */
    private fun changeToPin(current: ByteArray, pin: ByteArray) {
        open(current).use { vault ->
            val f = changeFlow(vault)
            if (f.currentPad != UnlockKind.PATTERN) f.switchCurrentPad()
            f.submitCurrent(SecretBytes.of(current))
            f.choose(UnlockKind.PIN)
            f.entered(SecretBytes.of(pin))
            if (f.step == ChangeStep.WARNINGS) f.useAnyway()
            f.confirmed(SecretBytes.of(pin))
            assertEquals(ChangeStep.DONE, f.step)
        }
    }

    @Test
    fun afterTheRealVaultChangesToPinTheDecoyStillOpensOnThePatternPad() {
        changeToPin(AppVaults.pattern, newPin)
        val f = unlockScreen()
        assertEquals(UnlockKind.PIN, f.kind, "the pad shown first")
        f.switchKind()
        assertEquals(UnlockKind.PATTERN, f.kind)
        f.submit(SecretBytes.of(decoyPattern))
        opened.single().use { assertNotEquals(realArea, it.area) }
    }

    @Test
    fun afterTheDecoyChangesToPinTheRealVaultStillOpensOnThePatternPad() {
        changeToPin(decoyPattern, newPin)
        val f = unlockScreen()
        assertEquals(UnlockKind.PIN, f.kind)
        f.switchKind()
        assertEquals(UnlockKind.PATTERN, f.kind)
        f.submit(SecretBytes.of(AppVaults.pattern))
        opened.single().use { assertEquals(realArea, it.area) }
    }

    /** The real vault, reached by fingerprint after the decoy changed kind, asks for its current pattern. */
    @Test
    fun changePatternOrPinTakesAnAreasOwnKindAfterAnotherAreaChangedKind() {
        changeToPin(decoyPattern, newPin)
        open(AppVaults.pattern).use { real ->
            val f = changeFlow(real)
            assertEquals(UnlockKind.PIN, f.currentPad)
            f.switchCurrentPad()
            assertEquals(UnlockKind.PATTERN, f.currentPad)
            f.submitCurrent(SecretBytes.of(AppVaults.pattern))
            assertEquals(ChangeStep.ENTER, f.step)
            f.switchCurrentPad()
            assertEquals(UnlockKind.PATTERN, f.currentPad, "only while the current one is asked")
            f.dispose()
        }
    }

    @Test
    fun recoveryWordsTakeAnAreasOwnKindAndNameIt() {
        changeToPin(decoyPattern, newPin)
        open(AppVaults.pattern).use { real ->
            val f = wordsFlow(real)
            assertEquals(UnlockKind.PIN, f.currentPad)
            f.switchCurrentPad()
            assertEquals(UnlockKind.PATTERN, f.currentPad)
            f.submitCurrent(SecretBytes.of(AppVaults.pattern))
            assertEquals(WordsStep.SHOW, f.step)
            assertEquals("pattern", f.secretName, "the pad used, not the one unlock.kind names")
            f.switchCurrentPad()
            assertEquals(UnlockKind.PATTERN, f.currentPad, "only while the current one is asked")
            f.dispose()
        }
    }

    /** The line under a change of kind reads the two pads only: a vault with a decoy and one without say the same. */
    @Test
    fun changingKindSaysThatOlderSecretsKeepTheirsInEveryAreaAlike() {
        val bare = MemoryFileSystem().also { UnlockKindStore(it).write(UnlockKind.PATTERN) }
        fun noticeAfterChoosingPin(files: MemoryFileSystem, vault: UnlockedVaultV2, current: ByteArray): String? {
            val f = ChangeSecretFlow(VaultStoreV2(files), UnlockKindStore(files), platform, vault, { it() }, { it() }, onDamaged = {})
            f.submitCurrent(SecretBytes.of(current))
            f.choose(UnlockKind.PATTERN)
            assertNull(f.keptKindNotice, "the same kind needs no line")
            f.choose(UnlockKind.PIN)
            return f.keptKindNotice.also { f.dispose() }
        }
        val line = "A decoy or duress pattern you already set up stays a pattern."
        open(AppVaults.pattern).use { assertEquals(line, noticeAfterChoosingPin(fs, it, AppVaults.pattern)) }
        open(decoyPattern).use { assertEquals(line, noticeAfterChoosingPin(fs, it, decoyPattern)) }
        AppVaults.create(bare).use { assertEquals(line, noticeAfterChoosingPin(bare, it, AppVaults.pattern)) }
    }

    /** The line follows the pad the current secret was entered on, not `unlock.kind`. */
    @Test
    fun theKeptKindLineFollowsTheAreasOwnKind() {
        changeToPin(decoyPattern, newPin)
        open(newPin).use { decoy ->
            val f = changeFlow(decoy)
            f.submitCurrent(SecretBytes.of(newPin))
            f.choose(UnlockKind.PATTERN)
            assertEquals("A decoy or duress PIN you already set up stays a PIN.", f.keptKindNotice)
            f.dispose()
        }
        open(AppVaults.pattern).use { real ->
            val f = changeFlow(real)
            f.switchCurrentPad()
            f.submitCurrent(SecretBytes.of(AppVaults.pattern))
            f.choose(UnlockKind.PATTERN)
            assertNull(f.keptKindNotice, "pattern to pattern, whatever unlock.kind says")
            f.dispose()
        }
    }

    @Test
    fun switchingTheCurrentPadClearsTheBusyLine() {
        open(AppVaults.pattern).use { real ->
            val change = changeFlow(real)
            platform.busy = 1
            change.submitCurrent(SecretBytes.of(AppVaults.pattern))
            assertEquals(true, change.tryAgain)
            change.switchCurrentPad()
            assertEquals(false, change.tryAgain)
            val words = wordsFlow(real)
            platform.busy = 1
            words.submitCurrent(SecretBytes.of(AppVaults.pattern))
            assertEquals(true, words.tryAgain)
            words.switchCurrentPad()
            assertEquals(false, words.tryAgain)
        }
    }

    @Test
    fun switchingTheCurrentPadClearsTheWrongLine() {
        open(AppVaults.pattern).use { real ->
            val change = changeFlow(real)
            change.submitCurrent(SecretBytes.of(AppVaults.wrongPattern))
            assertEquals(true, change.wrong)
            change.switchCurrentPad()
            assertEquals(false, change.wrong, "the new pad does not start in error")
            val words = wordsFlow(real)
            words.submitCurrent(SecretBytes.of(AppVaults.wrongPattern))
            words.switchCurrentPad()
            assertEquals(false, words.wrong)
            assertEquals(2, (VaultStoreV2(fs).readAttempts() as AttemptsState.Known).failedAttempts, "both tries stay counted")
        }
    }
}
