package com.cairnlabs.core.protection

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setDuressSecret
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.v2.HeaderV2
import com.cairnlabs.core.format.v2.SlotsV2
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.settings.AppSettings
import com.cairnlabs.core.ui.settingsOutline
import com.cairnlabs.core.unlock.FakeFingerprint
import com.cairnlabs.core.unlock.FakeUnlockPlatform
import com.cairnlabs.core.unlock.Fingerprint
import com.cairnlabs.core.unlock.FingerprintSetup
import com.cairnlabs.core.unlock.UnlockFlow
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P15.3: lockdown (plan D5) and "Require pattern or PIN after restart" (plan D6), driven the way the app drives
 * them: the unlock screen's [UnlockFlow], the [LockdownModel] over the host's settings, real vaults
 * (an owner with a decoy and a duress PIN) on a fake file system.
 */
class LockdownTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val platform = FakeUnlockPlatform()
    private val ownerPin = AppVaults.pattern
    private val decoyPin = "58392047".encodeToByteArray()
    private val duressPin = "46461739".encodeToByteArray()
    private fun decoyPhrase() = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 5 + 3).toByte() })

    /** The host's settings in memory, as `AndroidAppHost` holds them. */
    private var settings = AppSettings()
    private var saves = 0
    private val locks = mutableListOf<String>()

    private fun model(fingerprint: Fingerprint, lock: () -> Unit = { locks += "lock" }) = LockdownModel(
        settings = { settings },
        save = { settings = it; saves++ },
        bootCount = { platform.bootCount() },
        fingerprint = fingerprint,
        lock = lock,
    )

    private fun openArea(fs: com.cairnlabs.core.io.VaultFileSystem, secret: ByteArray) = VaultStoreV2(fs).unlock(secret, AppVaults.hardware)

    /** An owner with a decoy and a duress PIN, the fingerprint on the owner (or on the decoy). */
    private fun family(fingerprintOnDecoy: Boolean = false, duress: Boolean = false): MemoryFileSystem {
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.create(fs).use { v ->
            decoyPhrase().use { p -> v.setUpDecoy(decoyPin, p, AppVaults.hardware) }
            if (duress) v.setDuressSecret(duressPin, AppVaults.hardware)
            if (!fingerprintOnDecoy) v.enableFingerprint(TestVaultsV2::fakeSeal)
        }
        if (fingerprintOnDecoy) openArea(fs, decoyPin).use { it.enableFingerprint(TestVaultsV2::fakeSeal) }
        return fs
    }

    /** One pass of the unlock screen with [secret]: the vault it opened, locked again at once, and whether the host was told. */
    private class Pass(val offered: Boolean, val toldHost: Boolean, val vault: UnlockedVaultV2?)

    private fun unlock(fs: MemoryFileSystem, secret: ByteArray, fingerprint: FakeFingerprint, keepOpen: Boolean = false): Pass {
        var opened: UnlockedVaultV2? = null
        var told = false
        val flow = UnlockFlow(
            VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() },
            onUnlocked = { v, _ -> opened = v },
            fingerprint = fingerprint,
            settings = { settings },
            onSecretUnlockOfFingerprintArea = { told = true; model(fingerprint).secretUnlockOfFingerprintArea() },
            onFingerprintMustGo = { model(fingerprint).fingerprintOff() },
        ).also { it.start() }
        val offered = flow.fingerprintOffered
        flow.submit(SecretBytes.of(secret))
        val v = opened
        if (!keepOpen) v?.lock()
        return Pass(offered, told, if (keepOpen) v else null)
    }

    /** What the unlock screen offers now, with nothing entered. */
    private fun offered(fs: MemoryFileSystem, fingerprint: FakeFingerprint): Boolean =
        UnlockFlow(
            VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onUnlocked = { _, _ -> },
            fingerprint = fingerprint, settings = { settings },
        ).fingerprintOffered

    // ---- D6: "Require pattern or PIN after restart" ---------------------------------------------------

    @Test
    fun withTheRuleOffTheFingerprintIsOfferedAfterAnyRestart() {
        val fs = family()
        val fp = FakeFingerprint()
        assertTrue(offered(fs, fp))
        platform.lockoutClock.boot = 8
        assertTrue(offered(fs, fp))
        platform.lockoutClock.boot = null
        assertTrue(offered(fs, fp), "the rule is off: nothing about the boot count matters")
    }

    @Test
    fun withTheRuleOnTheFingerprintWaitsForAPinUnlockOfTheAreaItOpensAfterEachRestart() {
        val fs = family()
        val fp = FakeFingerprint()
        settings = AppSettings(pinAfterRestart = true)
        assertFalse(offered(fs, fp), "never a PIN unlock yet: not offered")

        val first = unlock(fs, ownerPin, fp)
        assertTrue(first.toldHost, "the owner's pattern or PIN opened the area the fingerprint opens")
        assertEquals(7L, settings.lastSecretUnlockBoot)
        assertTrue(offered(fs, fp), "now it is offered, until the phone restarts")

        platform.lockoutClock.boot = 8 // a restart
        assertFalse(offered(fs, fp), "after a restart, not offered until a PIN unlock")
        unlock(fs, ownerPin, fp)
        assertEquals(8L, settings.lastSecretUnlockBoot)
        assertTrue(offered(fs, fp))

        platform.lockoutClock.boot = null // the phone will not say: fails closed
        assertFalse(offered(fs, fp))
        platform.lockoutClock.boot = 0 // and 0 is not a boot count
        assertFalse(offered(fs, fp))
    }

    @Test
    fun aForcedDecoyOrDuressUnlockNeverBringsTheFingerprintBackForTheRealVault() {
        val fs = family(duress = true)
        val fp = FakeFingerprint()
        settings = AppSettings(pinAfterRestart = true, lastSecretUnlockBoot = 7)
        platform.lockoutClock.boot = 8 // restarted since the owner's last PIN unlock
        assertFalse(offered(fs, fp))

        val decoy = unlock(fs, decoyPin, fp)
        assertFalse(decoy.toldHost, "the decoy is not the area the fingerprint opens")
        assertEquals(7L, settings.lastSecretUnlockBoot)
        assertTrue(settings.lockdownPending, "the fingerprint went off (review I1), and the real vault will ask")
        assertFalse(offered(fs, fp), "and the real vault's fingerprint is still not offered")

        // The duress PIN opens the decoy too, and writes nothing either (it also erases the owner, spec §13).
        val duress = unlock(fs, duressPin, fp)
        assertFalse(duress.toldHost)
        assertEquals(7L, settings.lastSecretUnlockBoot)
        assertFalse(offered(fs, fp))
    }

    @Test
    fun theRuleFollowsTheAreaTheFingerprintWasPointedAt() {
        val fs = family(fingerprintOnDecoy = true)
        val fp = FakeFingerprint()
        settings = AppSettings(pinAfterRestart = true)
        assertTrue(unlock(fs, decoyPin, fp).toldHost, "the decoy's own PIN counts: it is the area the fingerprint opens")
        assertEquals(7L, settings.lastSecretUnlockBoot)
        assertTrue(offered(fs, fp))
        // On a phone that has restarted, the owner's PIN is not that area's: it does not count, and (review I1)
        // it turns the fingerprint off, since the restart rule is unmet and this is not the fingerprint's area.
        platform.lockoutClock.boot = 8
        assertFalse(unlock(fs, ownerPin, fp).toldHost, "the fingerprint opens the decoy, so the owner's unlock does not count")
        assertEquals(7L, settings.lastSecretUnlockBoot)
        assertFalse(offered(fs, fp))
    }

    @Test
    fun aFingerprintUnlockWritesNothingAndTurningTheFingerprintOnCountsAsThisBoots() {
        // A fingerprint unlock never reaches the unlock screen's pattern path: only turning on records the boot.
        val fp = FakeFingerprint(on = false)
        settings = AppSettings(pinAfterRestart = true, lockdownPending = true)
        model(fp).fingerprintTurnedOn()
        assertEquals(7L, settings.lastSecretUnlockBoot, "the area was opened by its pattern or PIN, the fingerprint being off")
        assertFalse(settings.lockdownPending)
        assertTrue(settings.pinAfterRestart, "the switch is left as it was")
        val saved = saves
        model(fp).fingerprintTurnedOn()
        assertEquals(saved, saves, "nothing changed, nothing written")
        platform.lockoutClock.boot = null
        model(fp).secretUnlockOfFingerprintArea()
        assertEquals(saved, saves, "an unknown boot count writes nothing")
    }

    // ---- D5: lockdown -----------------------------------------------------------------------

    @Test
    fun lockdownFromTheOwnerLocksTurnsTheFingerprintOffAndTheQuestionComesInTheOwnersAreaOnly() {
        val fs = family()
        val fp = FakeFingerprint().also { it.onLockdown = { VaultStoreV2(fs).clearFingerprintSlot() } }
        val m = model(fp)
        val owner = unlock(fs, ownerPin, fp, keepOpen = true).vault!!
        m.lockdown()
        owner.lock()
        assertEquals(listOf("lock"), locks)
        assertEquals(1, fp.lockdowns)
        assertFalse(fp.isOn(), "the key is gone")
        assertTrue(settings.lockdownPending)
        assertFails("slot 2 is random: the fingerprint opens nothing") { VaultStoreV2(fs).unlockWithFingerprint(TestVaultsV2.fakeOpen(fs)).close() }
        assertFalse(offered(fs, fp), "and the unlock screen does not offer it")

        // The owner's PIN still works, and the owner's area still holds its hash: the question is asked there.
        val again = unlock(fs, ownerPin, fp, keepOpen = true).vault!!
        assertNotNull(again.manifest.fingerprintSlotHash)
        assertTrue(m.shouldAsk(again))
        again.lock()

        // A decoy the owner was forced to open never sees it, and clears nothing.
        val decoy = unlock(fs, decoyPin, fp, keepOpen = true).vault!!
        assertNull(decoy.manifest.fingerprintSlotHash)
        assertFalse(m.shouldAsk(decoy))
        assertTrue(settings.lockdownPending, "the owner's question is still waiting")
        decoy.lock()
    }

    @Test
    fun lockdownFromADecoyTurnsTheOwnersFingerprintOffTooAndTheQuestionStillWaitsInTheOwnersArea() {
        val fs = family()
        val fp = FakeFingerprint().also { it.onLockdown = { VaultStoreV2(fs).clearFingerprintSlot() } }
        val m = model(fp)
        val decoy = unlock(fs, decoyPin, fp, keepOpen = true).vault!!
        m.lockdown()
        decoy.lock()
        assertEquals(1, fp.lockdowns, "the fingerprint is install-wide (§3.4)")
        assertFalse(fp.isOn())
        assertTrue(settings.lockdownPending)
        assertFails { VaultStoreV2(fs).unlockWithFingerprint(TestVaultsV2.fakeOpen(fs)).close() }

        val decoyAgain = unlock(fs, decoyPin, fp, keepOpen = true).vault!!
        assertFalse(m.shouldAsk(decoyAgain), "the decoy never asks")
        decoyAgain.lock()
        val owner = unlock(fs, ownerPin, fp, keepOpen = true).vault!!
        assertTrue(m.shouldAsk(owner), "the owner's area did hold the hash")
        owner.lock()
    }

    @Test
    fun lockdownWhenTheFingerprintWasOffLocksAndLeavesNoQuestion() {
        val fp = FakeFingerprint(on = false)
        model(fp).lockdown()
        assertEquals(listOf("lock"), locks)
        assertFalse(settings.lockdownPending, "there was nothing to turn back on")
        assertEquals(1, fp.lockdowns, "it still clears slot 2 and the key, as the spec says")
    }

    @Test
    fun theQuestionIsAnsweredOnceWhateverTheAnswer() {
        val fs = family()
        val fp = FakeFingerprint().also { it.onLockdown = { VaultStoreV2(fs).clearFingerprintSlot() } }
        val m = model(fp)
        fun lockedDown(): UnlockedVaultV2 {
            settings = settings.copy(lockdownPending = false)
            fp.on = true
            val v = unlock(fs, ownerPin, fp, keepOpen = true).vault!!
            m.lockdown()
            v.lock()
            return unlock(fs, ownerPin, fp, keepOpen = true).vault!!
        }

        // Yes, and the finger is accepted.
        var v = lockedDown()
        assertTrue(m.shouldAsk(v))
        var result: FingerprintSetup? = null
        m.turnBackOn(v) { result = it }
        assertEquals(1, fp.turnOns, "the same prompt Settings uses")
        assertTrue(settings.lockdownPending, "not cleared until the prompt ends")
        fp.answerTurnOn(FingerprintSetup.ON)
        assertEquals(FingerprintSetup.ON, result)
        assertFalse(settings.lockdownPending)
        assertEquals(7L, settings.lastSecretUnlockBoot)
        assertFalse(m.shouldAsk(v), "answered")
        v.lock()

        // Yes, then the prompt is cancelled: cleared either way, the fingerprint stays off.
        v = lockedDown()
        m.turnBackOn(v) { result = it }
        fp.answerTurnOn(FingerprintSetup.CANCELLED)
        assertFalse(settings.lockdownPending)
        assertFalse(fp.isOn())
        v.lock()

        // Yes, then it fails.
        v = lockedDown()
        m.turnBackOn(v) { result = it }
        fp.answerTurnOn(FingerprintSetup.FAILED)
        assertEquals(FingerprintSetup.FAILED, result)
        assertFalse(settings.lockdownPending)
        v.lock()

        // No.
        v = lockedDown()
        assertTrue(m.shouldAsk(v))
        m.declined()
        assertFalse(settings.lockdownPending)
        assertFalse(m.shouldAsk(v))
        assertFalse(fp.isOn())
        v.lock()

        // A lock while the prompt is up gives no answer: the question is still due at the next unlock.
        v = lockedDown()
        m.turnBackOn(v) { error("no answer") }
        v.lock()
        assertTrue(settings.lockdownPending)
        val next = unlock(fs, ownerPin, fp, keepOpen = true).vault!!
        assertTrue(m.shouldAsk(next))
        next.lock()
    }

    @Test
    fun theQuestionIsNotAskedWhereThePhoneCannotDoItOrItIsAlreadyOn() {
        val fs = family()
        val owner = openArea(fs, ownerPin)
        settings = AppSettings(lockdownPending = true)
        assertTrue(model(FakeFingerprint(available = true, on = false)).shouldAsk(owner))
        assertFalse(model(FakeFingerprint(available = false, on = false)).shouldAsk(owner))
        assertFalse(model(FakeFingerprint(available = true, on = true)).shouldAsk(owner))
        settings = AppSettings(lockdownPending = false)
        assertFalse(model(FakeFingerprint(available = true, on = false)).shouldAsk(owner), "no lockdown waiting")
        owner.lock()
    }

    /** Rule 5: the lock comes first and nothing after it, or before it, can stop it. */
    @Test
    fun theVaultLocksFirstAndNothingThatFailsCanStopIt() {
        val order = mutableListOf<String>()
        val failing = object : Fingerprint by FakeFingerprint() {
            override fun isOn(): Boolean = true
            override fun lockdown() {
                order += "fingerprint"
                error("the Keystore is busy")
            }
        }
        val m = LockdownModel({ settings }, { order += "save"; error("disk full") }, { 7L }, failing) { order += "lock" }
        m.lockdown()
        assertEquals(listOf("lock", "save", "fingerprint"), order, "locked first; the save failing does not stop the fingerprint")

        val throwingIsOn = object : Fingerprint by FakeFingerprint() {
            override fun isOn(): Boolean = error("no Keystore")
        }
        order.clear()
        LockdownModel({ settings }, { order += "save" }, { 7L }, throwingIsOn) { order += "lock" }.lockdown()
        assertEquals(listOf("lock"), order)

        order.clear()
        assertFails {
            LockdownModel({ settings }, { order += "save" }, { 7L }, failing) { error("lock failed") }.lockdown()
        }
        assertTrue("fingerprint" in order, "even a failing lock does not leave the fingerprint on")
    }

    // ---- The engine's slot 2 clear ---------------------------------------------------------------

    @Test
    fun clearingSlotTwoLeavesEveryAreaItsHashAndNothingElseChanges() {
        val fs = family()
        val before = HeaderV2.decode(fs.readBytes("vault/vault.hdr"))
        val indexBefore = fs.readBytes("vault/index").copyOf()
        VaultStoreV2(fs).unlockWithFingerprint(TestVaultsV2.fakeOpen(fs)).use { assertTrue(it.fingerprintIsMine()) }

        VaultStoreV2(fs).clearFingerprintSlot()

        val after = HeaderV2.decode(fs.readBytes("vault/vault.hdr"))
        assertFalse(before.slot(2).contentEquals(after.slot(2)), "slot 2 is new random bytes")
        assertTrue(SlotsV2.isIntact(after.slot(2)), "a well-formed slot, like any other (§3.4)")
        for (i in 0 until 16) if (i != 2) assertContentEquals(before.slot(i), after.slot(i), "slot $i")
        assertContentEquals(indexBefore, fs.readBytes("vault/index"), "no index record was written")
        assertFails { VaultStoreV2(fs).unlockWithFingerprint(TestVaultsV2.fakeOpen(fs)).close() }
        openArea(fs, ownerPin).use {
            assertNotNull(it.manifest.fingerprintSlotHash, "the owner's area still holds its hash")
            assertFalse(it.fingerprintIsMine(), "which no longer matches slot 2")
        }
        openArea(fs, decoyPin).close()
        // Again, and with no vault: harmless.
        VaultStoreV2(fs).clearFingerprintSlot()
        VaultStoreV2(MemoryFileSystem()).clearFingerprintSlot()
    }

    @Test
    fun aCrashDuringTheClearLeavesAVaultThatOpens() {
        val before = family()
        val counter = CrashingFileSystem(before.copy())
        VaultStoreV2(counter).clearFingerprintSlot()
        val steps = counter.steps
        assertTrue(steps > 0)
        for (step in 1..steps) {
            val disk = before.copy()
            assertFails("step $step of $steps") { VaultStoreV2(CrashingFileSystem(disk, step)).clearFingerprintSlot() }
            VaultStoreV2(disk).launchSweep()
            openArea(disk, ownerPin).close()
            openArea(disk, decoyPin).close()
            AppVaults.phrase().use { p -> VaultStoreV2(disk).unlockWithPhrase(p).close() }
        }
    }

    // ---- Review I1: a forced decoy unlock after a restart cannot leave a fingerprint for the real vault ----

    @Test
    fun aDecoyUnlockAfterARestartTurnsTheFingerprintOffAndTheRealVaultAsksAtItsNextPinUnlock() {
        val fs = family()
        val fp = FakeFingerprint().also { it.onLockdown = { VaultStoreV2(fs).clearFingerprintSlot() } }
        settings = AppSettings(pinAfterRestart = true, lastSecretUnlockBoot = 7)
        platform.lockoutClock.boot = 8 // restarted: the rule is on and unmet
        assertFalse(offered(fs, fp))

        val decoy = unlock(fs, decoyPin, fp, keepOpen = true).vault!!
        assertEquals(1, fp.lockdowns, "the decoy's unlock turned the fingerprint off, as a lockdown does")
        assertFalse(fp.isOn())
        assertTrue(settings.lockdownPending)
        assertEquals(7L, settings.lastSecretUnlockBoot, "and wrote no boot count")
        assertFails("slot 2 is random") { VaultStoreV2(fs).unlockWithFingerprint(TestVaultsV2.fakeOpen(fs)).close() }
        assertFalse(model(fp).shouldAsk(decoy), "the decoy never asks")
        decoy.lock()

        // Switching the rule off afterwards (the decoy's Settings has the row too) brings nothing back.
        settings = settings.copy(pinAfterRestart = false)
        assertFalse(offered(fs, fp), "the key is gone")

        // The real vault's PIN unlock asks.
        val owner = unlock(fs, ownerPin, fp, keepOpen = true).vault!!
        assertTrue(model(fp).shouldAsk(owner))
        owner.lock()
    }

    @Test
    fun theFingerprintGoesOnlyWhenTheRuleIsOnUnmetAndTheAreaIsNotTheFingerprints() {
        // The owner's own unlock is the fingerprint's area: it counts, and nothing goes.
        var fs = family()
        var fp = FakeFingerprint()
        settings = AppSettings(pinAfterRestart = true)
        assertTrue(unlock(fs, ownerPin, fp).toldHost)
        assertEquals(0, fp.lockdowns)
        assertFalse(settings.lockdownPending)

        // The rule is met this boot (the owner unlocked): a decoy opened later in the same boot costs nothing.
        assertFalse(unlock(fs, decoyPin, fp).toldHost)
        assertEquals(0, fp.lockdowns)
        assertTrue(offered(fs, fp))

        // The rule is off: a decoy after a restart costs nothing either.
        settings = AppSettings(pinAfterRestart = false, lastSecretUnlockBoot = 7)
        platform.lockoutClock.boot = 8
        assertFalse(unlock(fs, decoyPin, fp).toldHost)
        assertEquals(0, fp.lockdowns)
        assertTrue(offered(fs, fp))

        // The fingerprint is already off: nothing to turn off, and no question is made up.
        settings = AppSettings(pinAfterRestart = true, lastSecretUnlockBoot = 7)
        fp = FakeFingerprint(on = false)
        assertFalse(unlock(fs, decoyPin, fp).toldHost)
        assertEquals(0, fp.lockdowns)
        assertFalse(settings.lockdownPending)

        // The duress PIN opens the decoy: the same, here too (the real vault is gone, so it never asks).
        fs = family(duress = true)
        fp = FakeFingerprint()
        settings = AppSettings(pinAfterRestart = true, lastSecretUnlockBoot = 7)
        platform.lockoutClock.boot = 8
        unlock(fs, duressPin, fp)
        assertEquals(1, fp.lockdowns)
    }

    // ---- Review I2: only the area the fingerprint was last pointed at holds a hash ---------------------

    @Test
    fun aParentTurningTheFingerprintOnOrOffClearsEveryDecoysOldHash() {
        val fs = family(fingerprintOnDecoy = true)
        openArea(fs, decoyPin).use { assertNotNull(it.manifest.fingerprintSlotHash, "the decoy holds the hash it was pointed with") }
        // The owner turns it on for the real vault: the decoy's hash is now stale and goes.
        openArea(fs, ownerPin).use { it.enableFingerprint(TestVaultsV2::fakeSeal) }
        openArea(fs, decoyPin).use { assertNull(it.manifest.fingerprintSlotHash) }
        openArea(fs, ownerPin).use { assertTrue(it.fingerprintIsMine()) }
        VaultStoreV2(fs).unlockWithFingerprint(TestVaultsV2.fakeOpen(fs)).use { assertTrue(it.fingerprintIsMine()) }

        // The decoy turns it on again (a forced session): it holds the hash.
        openArea(fs, decoyPin).use { it.enableFingerprint(TestVaultsV2::fakeSeal) }
        openArea(fs, decoyPin).use { assertNotNull(it.manifest.fingerprintSlotHash) }
        // The owner turning it off clears the decoy's too.
        openArea(fs, ownerPin).use { it.disableFingerprint() }
        openArea(fs, decoyPin).use { assertNull(it.manifest.fingerprintSlotHash) }
        openArea(fs, ownerPin).use { assertNull(it.manifest.fingerprintSlotHash) }
    }

    @Test
    fun theQuestionNeverShowsInADecoyEvenOneThatOnceHeldTheFingerprint() {
        val fs = family(fingerprintOnDecoy = true)
        // The owner points the fingerprint at the real vault later; the decoy's old hash is cleared.
        openArea(fs, ownerPin).use { it.enableFingerprint(TestVaultsV2::fakeSeal) }
        val fp = FakeFingerprint().also { it.onLockdown = { VaultStoreV2(fs).clearFingerprintSlot() } }
        val m = model(fp)
        val owner = unlock(fs, ownerPin, fp, keepOpen = true).vault!!
        m.lockdown()
        owner.lock()
        val decoy = unlock(fs, decoyPin, fp, keepOpen = true).vault!!
        assertFalse(m.shouldAsk(decoy), "D5: a decoy never sees the question")
        decoy.lock()
        assertTrue(settings.lockdownPending, "and it did not clear the owner's")
        val again = unlock(fs, ownerPin, fp, keepOpen = true).vault!!
        assertTrue(m.shouldAsk(again))
        again.lock()
    }

    @Test
    fun clearingADecoysHashSurvivesACrashAtEveryStep() {
        val before = family(fingerprintOnDecoy = true)
        val operation = { fs: com.cairnlabs.core.io.VaultFileSystem ->
            VaultStoreV2(fs).unlock(ownerPin, AppVaults.hardware).use { it.enableFingerprint(TestVaultsV2::fakeSeal) }
        }
        val counter = CrashingFileSystem(before.copy())
        operation(counter)
        val steps = counter.steps
        assertTrue(steps > 0)
        for (step in 1..steps) {
            val disk = before.copy()
            assertFails("step $step of $steps") { operation(CrashingFileSystem(disk, step)) }
            VaultStoreV2(disk).launchSweep()
            openArea(disk, ownerPin).close()
            openArea(disk, decoyPin).close()
            AppVaults.phrase().use { p -> VaultStoreV2(disk).unlockWithPhrase(p).close() }
        }
        val done = before.copy()
        operation(done)
        openArea(done, decoyPin).use { assertNull(it.manifest.fingerprintSlotHash) }
    }

    // ---- Review M3 and M6 ------------------------------------------------------------------------------

    @Test
    fun aLockWhileThePromptIsUpGivesNoAnswerEvenIfItsResultIsAFailure() {
        val fs = family()
        val fp = FakeFingerprint().also { it.onLockdown = { VaultStoreV2(fs).clearFingerprintSlot() } }
        val m = model(fp)
        val owner = unlock(fs, ownerPin, fp, keepOpen = true).vault!!
        m.lockdown()
        owner.lock()
        val again = unlock(fs, ownerPin, fp, keepOpen = true).vault!!
        var result: FingerprintSetup? = null
        m.turnBackOn(again) { result = it }
        again.lock() // the vault locks while the prompt is up
        fp.answerTurnOn(FingerprintSetup.FAILED) // enableFingerprint threw on the locked vault
        assertEquals(FingerprintSetup.FAILED, result)
        assertTrue(settings.lockdownPending, "no answer was given: the question comes back")
    }

    @Test
    fun theRestartRuleIsUnavailableWhereThePhoneDoesNotReportItsBootCount() {
        val fp = FakeFingerprint()
        assertTrue(model(fp).restartRuleAvailable())
        platform.lockoutClock.boot = null
        assertFalse(model(fp).restartRuleAvailable())
        platform.lockoutClock.boot = 0
        assertFalse(model(fp).restartRuleAvailable())
    }

    // ---- Settings -----------------------------------------------------------------------------------

    /**
     * The Global Constraint (review M9): the same Settings rows in (a) a first vault, (b) a decoy and
     * (c) a parent with a decoy. The switch and its help line come right after "Duress PIN", and the
     * row is the install's: it reads the settings only.
     */
    @Test
    fun theSwitchAndItsHelpAreRowsInEveryAreasProtectionSectionUnderDuressPin() {
        fun rowsOf(v: UnlockedVaultV2) = settingsOutline(
            fingerprintShown = true, storage = true, backup = true, autoBackup = true, reminder = true,
            coercion = ProtectionModel.of(v.manifest),
        )
        val first = AppVaults.create(MemoryFileSystem()).use { rowsOf(it) }
        val fs = family()
        val decoy = openArea(fs, decoyPin).use { rowsOf(it) }
        val parent = openArea(fs, ownerPin).use { rowsOf(it) }
        for ((name, rows) in listOf("first vault" to first, "decoy" to decoy, "parent" to parent)) {
            // P26.4: Unlocking has the restart rule after the fingerprint; the lockdown tip follows the locking rows.
            val at = rows.indexOf("Require pattern or PIN after restart")
            assertTrue(at > rows.indexOf(com.cairnlabs.core.ui.VaultGroup.LOCK.title), name)
            assertTrue(at < rows.indexOf("Erase after ${com.cairnlabs.core.unlock.AutoWipe.AFTER_FAILURES} wrong attempts"), name)
            assertEquals(rows.indexOf(ProtectionModel.PANIC_LOCK_TITLE) + 1, rows.indexOf(com.cairnlabs.core.ui.SettingsWords.LOCKDOWN_TIP), name)
        }
        assertEquals(first, decoy, "a decoy's rows are a first vault's")
        assertEquals(first, parent)
        assertEquals("Require pattern or PIN after restart", LockdownModel.PIN_AFTER_RESTART_TITLE)
        val noSection = settingsOutline(fingerprintShown = true, storage = true, backup = true, autoBackup = true, reminder = true, coercion = null)
        assertFalse("Require pattern or PIN after restart" in noSection)
    }

    @Test
    fun theRestartRuleIsADecisionOnTheBootCountAlone() {
        val on = AppSettings(pinAfterRestart = true, lastSecretUnlockBoot = 5)
        assertTrue(LockdownModel.fingerprintMayBeOffered(on, 5))
        assertFalse(LockdownModel.fingerprintMayBeOffered(on, 6))
        assertFalse(LockdownModel.fingerprintMayBeOffered(on, null))
        assertFalse(LockdownModel.fingerprintMayBeOffered(AppSettings(pinAfterRestart = true), 0), "0 is none")
        assertFalse(LockdownModel.fingerprintMayBeOffered(AppSettings(pinAfterRestart = true), -1))
        assertTrue(LockdownModel.fingerprintMayBeOffered(AppSettings(), null))
        assertTrue(LockdownModel.fingerprintMayBeOffered(AppSettings(lastSecretUnlockBoot = 5), 9))
    }
}
