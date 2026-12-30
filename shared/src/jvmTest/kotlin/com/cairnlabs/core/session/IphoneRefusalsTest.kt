package com.cairnlabs.core.session

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.LockoutV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setDuressSecret
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.firstrun.ChangeSecretSession
import com.cairnlabs.core.firstrun.DecoySetupSession
import com.cairnlabs.core.firstrun.DuressSetupSession
import com.cairnlabs.core.firstrun.NewSecretModel
import com.cairnlabs.core.firstrun.PageHooks
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.protection.DecoySetupFlow
import com.cairnlabs.core.protection.DuressSetupFlow
import com.cairnlabs.core.unlock.ChangeSecretFlow
import com.cairnlabs.core.unlock.ChoosesNewSecret
import com.cairnlabs.core.unlock.FakeUnlockPlatform
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Change PIN, the decoy setup and the duress setup on the iPhone: a refused new secret never erases (Owner, 2026-12-29; the rule is
 * proved on real vaults in `NoEraseByRefusalTest`). Here its pages' lines and the host.
 */
class IphoneRefusalsTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val platform = FakeUnlockPlatform()
    private val hooks = PageHooks(background = { {} }, onLock = { {} })
    private val decoyPin = "58392047".encodeToByteArray()
    private val duressPin = "46461739".encodeToByteArray()

    private fun phone() = MemoryFileSystem().also { fs ->
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.create(fs).use { v ->
            RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 5 + 3).toByte() }).use { v.setUpDecoy(decoyPin, it, AppVaults.hardware) }
            v.setDuressSecret(duressPin, AppVaults.hardware)
        }
    }

    private fun ChoosesNewSecret.take(pin: ByteArray) {
        entered(SecretBytes.of(pin))
        if (warned) useAnyway()
        confirmed(SecretBytes.of(pin))
    }

    /** What the page says after a refusal with [n] tries used: the usual words, the wait, and never a word about an erase. */
    private fun says(n: Long, open: (MemoryFileSystem) -> UnlockedVaultV2, page: (MemoryFileSystem, UnlockedVaultV2) -> Pair<ChoosesNewSecret, NewSecretModel>, pin: ByteArray) {
        val fs = phone()
        VaultStoreV2(fs).writeAttempts(LockoutV2.wrongGuess(n, 0, platform.lockoutClock))
        open(fs).use { v ->
            val (flow, secret) = page(fs, v)
            assertNull(secret.waitingLine())
            flow.take(pin)
            assertEquals("Choose another pattern or PIN.", secret.hint?.line)
            assertEquals(if (n < 4) null else "Too many wrong attempts. Try again in 1:00:00.", secret.waitingLine())
            platform.lockoutClock.sinceBoot += 3_600_000
            assertNull(secret.waitingLine(), "no warning of an erase: there is none")
            assertFalse(v.isLocked)
        }
        assertEquals(maxOf(n, minOf(n + 1, 10L)), (VaultStoreV2(fs).readAttempts() as AttemptsState.Known).failedAttempts)
        assertTrue(VaultStoreV2(fs).exists())
    }

    @Test
    fun thePagesSayTheWaitAndNothingOfAnErase() {
        val fromDecoy = { fs: MemoryFileSystem -> VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware) }
        for (n in listOf(0L, 9L, 10L, 19L)) {
            for ((open, current) in listOf<Pair<(MemoryFileSystem) -> UnlockedVaultV2, ByteArray>>(AppVaults::open to AppVaults.pattern, fromDecoy to decoyPin)) says(
                n, open,
                { fs, v ->
                    val f = ChangeSecretFlow(VaultStoreV2(fs), UnlockKindStore(fs), platform, v, { it() }, { it() }, onDamaged = {})
                    ChangeSecretSession(f, hooks) { false }.also { f.submitCurrent(SecretBytes.of(current)) }.let { f to it.secret }
                },
                duressPin,
            )
            says(
                n, fromDecoy,
                { fs, v ->
                    val f = DecoySetupFlow(v, VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onDamaged = {})
                    DecoySetupSession(f, hooks, { false }, { it(null) }).also { f.begin() }.let { f to it.secret }
                },
                duressPin,
            )
            says(
                n, AppVaults::open,
                { fs, v ->
                    val f = DuressSetupFlow(v, VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onDamaged = {})
                    f to DuressSetupSession(f, hooks) { false }.secret
                },
                decoyPin,
            )
        }
    }

    /** The erase is reached from the unlock screen, and by the duress PIN there: from no page of an open vault. */
    @Test
    fun theHostGivesTheEraseToTheUnlockScreenAlone() {
        val host = File("src/iosMain/kotlin/com/cairnlabs/core/IosAppHost.kt").readText()
        fun made(name: String) = host.substringAfter("override fun $name(").substringBefore("override ")
        for (name in listOf("newChangeSecretFlow", "newDecoySetup", "newDuressSetup")) {
            assertTrue("onDamaged = ::disarmWipe" in made(name), name)
            assertFalse("autoWipe" in made(name) || "onErased" in made(name), name)
        }
        assertEquals(1, host.split("autoWipe = autoWipe,").size - 1)
        assertTrue("autoWipe = autoWipe," in made("newUnlockFlow"))
        assertTrue("override fun newDecoyFind(vault: UnlockedVaultV2): com.cairnlabs.core.protection.DecoyFindFlow? = null" in host)
    }
}
