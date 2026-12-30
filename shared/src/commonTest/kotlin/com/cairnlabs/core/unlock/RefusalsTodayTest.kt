package com.cairnlabs.core.unlock

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.VaultAlreadyExistsException
import com.cairnlabs.core.engine.VaultEraser
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.SecretInUseException
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.deleteDecoy
import com.cairnlabs.core.engine.v2.setDuressSecret
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.protection.DecoySetupFlow
import com.cairnlabs.core.protection.DuressSetupFlow
import com.cairnlabs.core.protection.DuressStep
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What the other places where a pattern or PIN is chosen do with one that is in use. Until 2026-12-29 the 20th refusal erased with
 * auto-wipe on, and the three tests of it said so; Owner had that changed, and they now say that none erases. More of it is in
 * [NoEraseByRefusalTest]; "Forgot PIN" is in [RepairChoiceTest].
 */
class RefusalsTodayTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val platform = FakeUnlockPlatform()
    private val decoyPin = "58392047".encodeToByteArray()
    private val duressPin = "46461739".encodeToByteArray()
    private val wrongPin = "71935208".encodeToByteArray()
    private fun decoyPhrase() = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 5 + 3).toByte() })
    private fun secret(b: ByteArray) = SecretBytes.of(b)

    private fun phone(duress: Boolean = false) = MemoryFileSystem().also { fs ->
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.create(fs).use { v ->
            decoyPhrase().use { v.setUpDecoy(decoyPin, it, AppVaults.hardware) }
            if (duress) v.setDuressSecret(duressPin, AppVaults.hardware)
        }
    }

    private fun wipe(fs: MemoryFileSystem) = object : AutoWipe {
        override fun isArmed() = true
        override fun erase() = VaultEraser(fs, deleteKeys = {}).erase()
    }

    private fun failures(fs: MemoryFileSystem) = (VaultStoreV2(fs).readAttempts() as AttemptsState.Known).failedAttempts
    private fun tried(fs: MemoryFileSystem, n: Long) = VaultStoreV2(fs).writeAttempts(AttemptsState.Known(failedAttempts = n))

    /** §11 since 2026-11-25: whoever knows the decoy's PIN tries four PINs, opens the decoy, and has four more, with never a wait. */
    @Test
    fun atTheUnlockScreenTheDecoysPinClearsTheCountEachTime() {
        val fs = phone()
        val opened = mutableListOf<UnlockedVaultV2>()
        repeat(4) {
            val f = UnlockFlow(
                VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onUnlocked = { v, _ -> opened += v }, autoWipe = wipe(fs),
            ).also { it.start() }
            repeat(LockoutPolicy.FREE_ATTEMPTS) {
                f.submit(secret(wrongPin))
                assertEquals(0L, f.remainingMs(), "no wait")
            }
            assertEquals(LockoutPolicy.FREE_ATTEMPTS.toLong(), failures(fs))
            f.submit(secret(decoyPin))
            opened.removeAt(0).lock()
            assertEquals(0L, failures(fs))
        }
    }

    @Test
    fun changePinNeverErasesAtTheTwentiethRefusal() {
        for (n in listOf(18L, 19L)) {
            val fs = phone()
            AppVaults.open(fs).use { v ->
                val f = ChangeSecretFlow(
                    VaultStoreV2(fs), UnlockKindStore(fs), platform, v, { it() }, { it() }, onDamaged = {},
                ).also { it.start() }
                f.submitCurrent(secret(AppVaults.pattern))
                tried(fs, n)
                f.choose(UnlockKind.PIN)
                f.entered(secret(decoyPin))
                f.confirmed(secret(decoyPin))
            }
            assertEquals(n, failures(fs), "above 10 a refusal leaves the count")
            assertTrue(VaultStoreV2(fs).exists())
        }
    }

    @Test
    fun decoySetupNeverErasesAtTheTwentiethRefusal() {
        for (n in listOf(18L, 19L)) {
            val fs = phone(duress = true)
            // From the decoy, whose own decoy is set up with the duress PIN over it.
            VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).use { v ->
                val f = DecoySetupFlow(
                    v, VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onDamaged = {},
                ).also { it.start() }
                f.begin()
                tried(fs, n)
                f.choose(UnlockKind.PIN)
                f.entered(secret(duressPin))
                if (f.warned) f.useAnyway()
                f.confirmed(secret(duressPin))
            }
            assertEquals(n, failures(fs), "above 10 a refusal leaves the count")
            assertTrue(VaultStoreV2(fs).exists())
        }
    }

    @Test
    fun duressSetupNeverErasesAtTheTwentiethRefusal() {
        for (n in listOf(18L, 19L)) {
            val fs = phone()
            AppVaults.open(fs).use { v ->
                val f = DuressSetupFlow(
                    v, VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onDamaged = {},
                ).also { it.start() }
                f.begin()
                tried(fs, n)
                f.choose(UnlockKind.PIN)
                f.entered(secret(decoyPin))
                if (f.step == DuressStep.WARNINGS) f.useAnyway()
                f.confirmed(secret(decoyPin))
            }
            assertEquals(n, failures(fs), "above 10 a refusal leaves the count")
            assertTrue(VaultStoreV2(fs).exists())
        }
    }

    /** The engine under the decoy and duress setups refuses by itself too, main and decoy alike. */
    @Test
    fun theEngineRefusesADecoyOrDuressSecretThatIsInUse() {
        val fs = phone(duress = true)
        AppVaults.open(fs).use { v ->
            for (s in listOf(AppVaults.pattern, decoyPin)) assertFailsWith<SecretInUseException> { v.setDuressSecret(s, AppVaults.hardware) }
        }
        VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).use { d ->
            for (s in listOf(AppVaults.pattern, decoyPin, duressPin)) {
                decoyPhrase().use { p -> assertFailsWith<SecretInUseException> { d.setUpDecoy(s, p, AppVaults.hardware) } }
            }
        }
        AppVaults.open(fs).use { v ->
            v.deleteDecoy()
            decoyPhrase().use { p -> assertFailsWith<SecretInUseException> { v.setUpDecoy(AppVaults.pattern, p, AppVaults.hardware) } }
        }
    }

    /** First setup, restore, joining a backup and the upgrade make the only vault there is: over another one they do not start. */
    @Test
    fun aNewVaultIsNeverMadeBesideAnother() {
        val fs = phone()
        assertFailsWith<VaultAlreadyExistsException> { AppVaults.create(fs) }
        assertFalse(fs.exists("vault.new"))
        assertTrue(VaultStoreV2(fs).exists())
    }
}
