package com.cairnlabs.core.protection

import com.cairnlabs.core.Page
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.duressPage
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.removeDuressSecret
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.AttemptsState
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P15.2b: setting up, changing and removing the duress PIN from Settings, end to end on the JVM. */
class DuressSetupFlowTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val platform = FakeUnlockPlatform()
    private val handedOut = mutableListOf<SecretBytes>()

    private val decoyPin = "58392047".encodeToByteArray()
    private val duressPin = "46461739".encodeToByteArray()
    private val newDuressPin = "73730291".encodeToByteArray()
    private val deepPin = "90901857".encodeToByteArray()
    private fun decoyPhrase() = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 5 + 3).toByte() })
    private fun deepPhrase() = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 3 + 9).toByte() })

    private val ownerPhoto = AppVaults.content(4_000, 1)
    private val decoyPhoto = AppVaults.content(3_000, 2)

    /** An owner (PIN pad shown first) with one photo, and a decoy with one photo. */
    private fun withDecoy(): MemoryFileSystem {
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.create(fs).use { v ->
            v.addItem(AppVaults.photo(), AppVaults.source(ownerPhoto), null)
            decoyPhrase().use { p -> v.setUpDecoy(decoyPin, p, AppVaults.hardware) }
        }
        open(fs, decoyPin).use { it.addItem(AppVaults.photo(), AppVaults.source(decoyPhoto), null) }
        return fs
    }

    private fun open(fs: VaultFileSystem, secret: ByteArray) = VaultStoreV2(fs).unlock(secret, AppVaults.hardware)

    private fun flow(vault: UnlockedVaultV2, fs: VaultFileSystem) =
        DuressSetupFlow(vault, VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onDamaged = {}).also { it.start() }

    private fun secret(bytes: ByteArray) = SecretBytes.of(bytes).also { handedOut += it }

    private fun enter(f: DuressSetupFlow, bytes: ByteArray) {
        f.entered(secret(bytes))
        if (f.step == DuressStep.WARNINGS) f.useAnyway()
        assertEquals(DuressStep.CONFIRM, f.step)
        f.confirmed(secret(bytes))
    }

    /** Explain → the kind → the PIN (or pattern) twice → saved or refused. */
    private fun setUp(f: DuressSetupFlow, bytes: ByteArray, kind: UnlockKind = UnlockKind.PIN) {
        assertEquals(DuressStep.EXPLAIN, f.step)
        f.begin()
        assertEquals(if (f.fixedKind != null) DuressStep.ENTER else DuressStep.CHOOSE, f.step)
        f.choose(kind)
        enter(f, bytes)
    }

    private fun failures(fs: VaultFileSystem) = (VaultStoreV2(fs).readAttempts() as AttemptsState.Known).failedAttempts

    /** True if [pin] opens a duress slot; tried on a copy, since a duress unlock erases. */
    private fun opensAsDuress(fs: MemoryFileSystem, pin: ByteArray): Boolean = try {
        open(fs.copy(), pin).use { it.openedByDuress }
    } catch (_: WrongCredentialException) {
        false
    }

    private fun status(fs: VaultFileSystem) = AppVaults.open(fs).use { ProtectionModel.of(it.manifest).duress }

    @Test
    fun theRowSaysWhatItCanAndLeadsWhereItsStatusSays() {
        assertEquals(Page.DURESS_SETUP, duressPage(DuressStatus.OFF))
        assertEquals(Page.DURESS, duressPage(DuressStatus.ON))
        assertNull(duressPage(DuressStatus.NEEDS_DECOY))
        val needs = ProtectionModel(DecoyStatus.NONE, DuressStatus.NEEDS_DECOY)
        assertFalse(needs.duressRowOpens)
        assertTrue(needs.duressDetail.startsWith("Needs a decoy vault first"), needs.duressDetail)
        assertTrue(ProtectionModel(DecoyStatus.ON, DuressStatus.OFF).duressDetail.startsWith("Not set up."))
        assertTrue(ProtectionModel(DecoyStatus.ON, DuressStatus.ON).duressDetail.startsWith("On."))
        assertEquals("Duress PIN", ProtectionModel.DURESS_ROW_TITLE)
    }

    /** The goal: set up from the parent's Settings; it then opens the decoy as a duress slot; the count is back. */
    @Test
    fun aDuressPinSetUpFromSettingsOpensTheDecoyAsDuress() {
        val fs = withDecoy()
        assertEquals(DuressStatus.OFF, status(fs))
        AppVaults.open(fs).use { v ->
            val f = flow(v, fs)
            assertFalse(f.changing)
            assertEquals(UnlockKind.PIN, f.fixedKind)
            val before = failures(fs)
            setUp(f, duressPin)
            assertEquals(DuressStep.DONE, f.step)
            assertEquals(before, failures(fs), "an accepted secret puts the count back")
            assertEquals(DuressStatus.ON, ProtectionModel.of(v.manifest).duress)
            assertEquals(1, v.items.size, "the parent keeps its own")
        }
        assertTrue(handedOut.all { it.isClosed }, "every entry is wiped")
        assertTrue(opensAsDuress(fs, duressPin))
        open(fs, decoyPin).use { assertFalse(it.openedByDuress, "the decoy's own PIN is unchanged") }
    }

    @Test
    fun theDuressPinUsesTheKindTheUnlockScreenShows() { // spec §2
        val fs = withDecoy()
        UnlockKindStore(fs).write(UnlockKind.PATTERN)
        AppVaults.open(fs).use { v ->
            val f = flow(v, fs)
            f.begin()
            f.choose(UnlockKind.PIN)
            assertEquals(DuressStep.ENTER, f.step, "P27.2: one fixed kind skips the choice; the other kind is not offered")
            assertEquals(UnlockKind.PATTERN, f.choice.kind)
            f.choose(UnlockKind.PATTERN)
            assertEquals(DuressStep.ENTER, f.step)
            f.dispose()
        }
    }

    /**
     * §2 and the P15.1 fix round: a secret that opens any other slot is refused with the
     * one sentence, counted as an unlock guess, and nothing is written. The same in a
     * decoy setting up a duress PIN for its own decoy.
     */
    @Test
    fun aSecretThatOpensAnyOtherSlotIsRefusedAndCounted() {
        val fs = withDecoy()
        fs.delete("unlock.kind") // no kind recorded, so the owner's pattern can be tried here
        val refusals = mutableListOf<Pair<Boolean, DuressStep>>()
        AppVaults.open(fs).use { v ->
            for ((s, kind) in listOf(AppVaults.pattern to UnlockKind.PATTERN, decoyPin to UnlockKind.PIN)) {
                val f = flow(v, fs)
                setUp(f, s, kind)
                refusals += f.inUse to f.step
                assertTrue(f.choice.assessment == null && !f.choice.hasFirst, "the refused one is wiped")
                f.dispose()
            }
            assertEquals(DuressStatus.OFF, ProtectionModel.of(v.manifest).duress, "nothing was written")
            flow(v, fs).also { setUp(it, duressPin) }
        }
        open(fs, decoyPin).use { d ->
            deepPhrase().use { p -> d.setUpDecoy(deepPin, p, AppVaults.hardware) }
            // The vault above's duress PIN opens this decoy's own row: not free for its decoy's.
            for (s in listOf(duressPin, deepPin)) {
                val f = flow(d, fs)
                setUp(f, s)
                refusals += f.inUse to f.step
                f.dispose()
            }
            assertEquals(DuressStatus.OFF, ProtectionModel.of(d.manifest).duress)
        }
        assertEquals(4L, failures(fs), "every refusal stays counted")
        assertEquals(List(4) { true to DuressStep.ENTER }, refusals, "the same refusal whichever area it opened")
        assertTrue(handedOut.all { it.isClosed })
        assertTrue(opensAsDuress(fs, duressPin), "the parent's duress PIN is unchanged")
    }

    /** Plan D4: a change starts at the kind, overwrites the old one, and may keep the same one. */
    @Test
    fun changingTheDuressPinReplacesTheOldOne() {
        val fs = withDecoy()
        AppVaults.open(fs).use { v ->
            flow(v, fs).also { setUp(it, duressPin) }
            val f = flow(v, fs)
            assertTrue(f.changing)
            assertEquals(if (f.fixedKind != null) DuressStep.ENTER else DuressStep.CHOOSE, f.step, "no explain step for a change")
            f.choose(UnlockKind.PIN)
            enter(f, newDuressPin)
            assertEquals(DuressStep.DONE, f.step)
            val same = flow(v, fs)
            same.choose(UnlockKind.PIN)
            enter(same, newDuressPin)
            assertEquals(DuressStep.DONE, same.step, "the same one again is not 'in use'")
        }
        assertEquals(0L, failures(fs))
        assertFalse(opensAsDuress(fs, duressPin))
        assertTrue(opensAsDuress(fs, newDuressPin))
    }

    /** Behaviour 6: removed, the duress PIN is a wrong guess at the unlock screen, and the decoy is unchanged. */
    @Test
    fun removingTheDuressPinMakesItAWrongGuessAtTheUnlockScreen() {
        val fs = withDecoy()
        AppVaults.open(fs).use { v ->
            flow(v, fs).also { setUp(it, duressPin) }
            v.removeDuressSecret() // what AppHost.removeDuress runs on the worker
            assertEquals(DuressStatus.OFF, ProtectionModel.of(v.manifest).duress)
        }
        val unlocked = mutableListOf<UnlockedVaultV2>()
        val unlock = UnlockFlow(VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onUnlocked = { u, _ -> unlocked += u })
        unlock.start()
        val before = failures(fs)
        unlock.submit(SecretBytes.of(duressPin))
        assertTrue(unlocked.isEmpty())
        assertEquals(before + 1, failures(fs), "counted as a wrong guess")
        unlock.submit(SecretBytes.of(decoyPin))
        unlocked.single().use { d ->
            assertFalse(d.openedByDuress)
            assertEquals(1, d.items.size)
            assertEquals(decoyPhoto.toList(), AppVaults.readAll(d, d.items.single()).toList())
        }
        AppVaults.open(fs).use { assertEquals(ownerPhoto.toList(), AppVaults.readAll(it, it.items.single()).toList()) }
    }

    @Test
    fun aBusyKeystoreIsTriedAgainWithNothingLost() {
        val fs = withDecoy()
        AppVaults.open(fs).use { v ->
            val f = flow(v, fs)
            platform.busy = 1
            setUp(f, duressPin)
            assertEquals(DuressStep.FAILED, f.step)
            assertEquals(DuressError.KEYSTORE_BUSY, f.error)
            assertEquals(0L, failures(fs), "not a try")
            f.retry()
            assertEquals(DuressStep.DONE, f.step)
        }
        assertTrue(opensAsDuress(fs, duressPin))
    }

    @Test
    fun leavingTheScreenWipesTheSecret() {
        val fs = withDecoy()
        AppVaults.open(fs).use { v ->
            val f = flow(v, fs)
            f.begin()
            f.choose(UnlockKind.PIN)
            f.entered(secret(duressPin))
            f.dispose()
            assertFalse(f.choice.hasFirst)
            assertTrue(handedOut.all { it.isClosed })
            assertEquals(DuressStatus.OFF, ProtectionModel.of(v.manifest).duress)
        }
    }

    private class DiskTrouble : Exception("disk trouble")

    /**
     * An error at any write of a first set leaves no armed duress PIN behind a row that
     * says "Set up": it is undone at once, in D4's order, and "Try again" works.
     */
    @Test
    fun anErrorPartWayNeverLeavesAnArmedPinBehindSetUp() {
        val base = withDecoy()
        val counting = CrashingFileSystem(base.copy())
        val openSteps = AppVaults.open(counting).use { v ->
            val f = flow(v, counting)
            val at = counting.steps
            setUp(f, duressPin)
            assertEquals(DuressStep.DONE, f.step)
            at
        }
        val total = counting.steps
        assertTrue(total > openSteps)
        var failedAt = 0
        var lockedItself = 0
        for (k in openSteps + 1..total) {
            val disk = base.copy()
            val failing = CrashingFileSystem(disk, k, die = { throw DiskTrouble() })
            val locked = AppVaults.open(failing).use { v ->
                val f = flow(v, failing)
                setUp(f, duressPin)
                if (v.isLocked) {
                    // P12.3c fix A: the error came after a rename, so the vault locked itself.
                    assertEquals(DuressStep.FAILED, f.step, "step $k")
                    assertEquals(DuressError.LOCKED, f.error, "step $k")
                    return@use true
                }
                if (f.step == DuressStep.FAILED) {
                    assertEquals(DuressError.FAILED, f.error, "step $k")
                    assertEquals(DuressStatus.OFF, ProtectionModel.of(v.manifest).duress, "step $k: the row says Set up")
                    assertFalse(opensAsDuress(disk, duressPin), "step $k: and nothing is armed")
                    // Not counted, except when the count's own write failed after it landed (its directory
                    // sync): then it stays one higher, which errs the safe way (AttemptCounter).
                    assertTrue(failures(disk) <= 1L, "step $k: not counted")
                    failedAt++
                    f.retry()
                }
                assertEquals(DuressStep.DONE, f.step, "step $k")
                false
            }
            if (locked) {
                lockedItself++
                // As a crash at the same step (DECISIONS P15.2 item 16): Off, "On" with nothing
                // armed, or On; never armed behind "Set up". Change (or Set up) then arms it.
                val armed = opensAsDuress(disk, duressPin)
                val on = status(disk) == DuressStatus.ON
                assertFalse(armed && !on, "step $k: never armed behind Set up")
                if (!armed) {
                    AppVaults.open(disk).use { v ->
                        val f = flow(v, disk)
                        if (f.changing) {
                            f.choose(UnlockKind.PIN)
                            enter(f, duressPin)
                        } else {
                            setUp(f, duressPin)
                        }
                        assertEquals(DuressStep.DONE, f.step, "step $k: armed again")
                    }
                }
            }
            assertTrue(opensAsDuress(disk, duressPin), "step $k")
            assertEquals(DuressStatus.ON, status(disk), "step $k")
            open(disk, decoyPin).use { assertEquals(1, it.items.size, "step $k") }
        }
        assertTrue(failedAt > 2, "errors inside both commits were tried: $failedAt")
        assertTrue(lockedItself > 0, "errors after a rename were tried: $lockedItself")
    }
}
