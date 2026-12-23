package com.cairnlabs.core.protection

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.session.GraceKind
import com.cairnlabs.core.session.LockManager
import com.cairnlabs.core.session.LockReason
import com.cairnlabs.core.session.PanicResponder
import com.cairnlabs.core.session.PanicSignal
import com.cairnlabs.core.session.SaveBudget
import com.cairnlabs.core.settings.AppSettings
import com.cairnlabs.core.ui.settingsOutline
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P15.6: what the platform does with a [com.cairnlabs.core.session.PanicDetector] signal (the lock, with
 * no grace) and the Settings rows. The detector has its own test; the sensor and the host's
 * registration rules are Android code, checked on the phone (TEST_PLAN "P15.6").
 */
class PanicLockTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private var now = 1_000_000L
    private val locks = mutableListOf<LockReason>()
    private var sweeps = 0
    private var before = 0

    private fun manager() = LockManager(clock = { now }, background = { it() }, onLocked = { sweeps++ }, beforeLock = { before++ })
        .also { m -> m.addLockListener { locks += it } }

    private fun assertLockedVault(vault: UnlockedVaultV2) {
        assertFailsWith<VaultLockedException>("the keys must be wiped") { vault.sweepOrphans() }
    }

    /** Panic lock locks exactly as the Lock button's tap does, whatever a camera, a recording or a hold is doing. */
    @Test
    fun panicLocksAtOnceAsATapDoesUnderEveryGraceAndHold() {
        val fs = MemoryFileSystem().also { AppVaults.create(it).close() }
        for (kind in GraceKind.entries) {
            locks.clear()
            val m = manager()
            val vault = AppVaults.open(fs).also(m::unlocked)
            val hold = m.holdIdle()
            val token = m.beginGrace(kind)
            m.panicNow()
            assertEquals(listOf(LockReason.PANIC), locks, "$kind")
            assertNull(m.vault, "$kind")
            assertLockedVault(vault)
            hold.release()
            token.release()
        }
        // The tap, for comparison, runs the very same steps.
        val m = manager()
        val before1 = before
        val sweeps1 = sweeps
        AppVaults.open(fs).also(m::unlocked)
        m.panicNow()
        assertEquals(before1 + 1, before, "beforeLock ran once")
        assertEquals(sweeps1 + 1, sweeps, "and onLocked, as at any lock")
        AppVaults.open(fs).also(m::unlocked)
        m.lockNow()
        assertEquals(before1 + 2, before)
        assertEquals(sweeps1 + 2, sweeps)
        m.panicNow()
        assertEquals(before1 + 2, before, "nothing to lock: no second lock")
    }

    @Test
    fun panicIsNotWaitedForOnTheClock() {
        // No time passes between the signal and the lock: no grace, no deadline.
        val fs = MemoryFileSystem().also { AppVaults.create(it).close() }
        val m = manager()
        AppVaults.open(fs).also(m::unlocked)
        m.panicNow()
        assertEquals(1_000_000L, now)
        assertFalse(m.isUnlocked)
        assertNull(m.nextDeadlineMs(), "locked: nothing pending")
    }

    // ---- Review I2: a face-down lock saves a sound recording first, a shake locks at once -----------

    private val events = mutableListOf<String>()
    private var budgets = mutableListOf<SaveBudget>()

    private fun responder(saveFirst: (SaveBudget) -> Unit = { budgets += it; events += "save" }, capMs: Long = PanicResponder.FACE_DOWN_SAVE_CAP_MS) =
        PanicResponder(lockNow = { events += "lock" }, saveFirst = saveFirst, clock = { now }, capMs = capMs)

    @Test
    fun eitherSignalSavesFirstThenLocks() {
        val r = responder()
        r.onPanic(PanicSignal.FACE_DOWN)
        assertEquals(listOf("save", "lock"), events, "the save runs while the vault is still open, then the lock")
        events.clear()
        // A shake saves first too: it locked at once and lost an open note (phone check P15.6 #10, 2026-11-24).
        r.onPanic(PanicSignal.SHAKE)
        assertEquals(listOf("save", "lock"), events)
    }

    @Test
    fun theSaveIsCappedAtOneSecondForEverythingSavedBeforeTheLock() {
        assertEquals(1_000L, PanicResponder.FACE_DOWN_SAVE_CAP_MS)
        assertFailsWith<IllegalArgumentException> { responder(capMs = 1_001) }
        responder().onPanic(PanicSignal.FACE_DOWN)
        val budget = budgets.single()
        assertEquals(1_000L, budget.capMs)
        assertEquals(1_000L, budget.remainingMs())
        // The recording took 400 ms: the note editor is left 600, then nothing, never negative.
        now += 400
        assertEquals(600L, budget.remainingMs())
        now += 5_000
        assertEquals(0L, budget.remainingMs())
        assertTrue(budget.remainingMs() >= 0)
    }

    @Test
    fun aSaveThatFailsStillLocks() {
        val r = responder(saveFirst = { events += "save"; error("the recorder broke") })
        r.onPanic(PanicSignal.FACE_DOWN)
        assertEquals(listOf("save", "lock"), events)
    }

    @Test
    fun theSaveRunsWithTheVaultOpenAndTheLockFollowsOnTheRealManager() {
        val fs = MemoryFileSystem().also { AppVaults.create(it).close() }
        val m = manager()
        val vault = AppVaults.open(fs).also(m::unlocked)
        var openDuringSave = false
        val r = PanicResponder(
            lockNow = { m.panicNow() },
            saveFirst = { openDuringSave = m.isUnlocked },
            clock = { now },
        )
        r.onPanic(PanicSignal.FACE_DOWN)
        assertTrue(openDuringSave, "the recording is saved into an open vault")
        assertEquals(listOf(LockReason.PANIC), locks)
        assertLockedVault(vault)
    }

    @Test
    fun theSettingIsOffByDefaultAndTheHostReadsItFromTheSettings() {
        assertFalse(AppSettings().panicLock)
        assertTrue(AppSettings(panicLock = true).panicLock)
    }

    private val ownerPin = AppVaults.pattern
    private val decoyPin = "58392047".encodeToByteArray()

    /** The Global Constraint: the same Settings rows in (a) a first vault, (b) a decoy and (c) a parent with a decoy. */
    @Test
    fun theSwitchIsARowInEveryAreasProtectionSectionAfterTheKeypadRows() {
        fun rowsOf(v: UnlockedVaultV2) = settingsOutline(
            fingerprintShown = true, storage = true, backup = true, autoBackup = true, reminder = true,
            coercion = ProtectionModel.of(v.manifest),
        )
        val first = AppVaults.create(MemoryFileSystem()).use { rowsOf(it) }
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.create(fs).use { v ->
            RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 5 + 3).toByte() }).use { p -> v.setUpDecoy(decoyPin, p, AppVaults.hardware) }
        }
        val decoy = VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).use { rowsOf(it) }
        val parent = VaultStoreV2(fs).unlock(ownerPin, AppVaults.hardware).use { rowsOf(it) }
        for ((name, rows) in listOf("first vault" to first, "decoy" to decoy, "parent" to parent)) {
            val at = rows.indexOf(ProtectionModel.PANIC_LOCK_TITLE)
            assertTrue(at > rows.indexOf(com.cairnlabs.core.ui.VaultGroup.LOCK.title), name)
            assertEquals(at - 1, rows.indexOf("Lock after inactivity"), name)
        }
        assertEquals(first, decoy)
        assertEquals(first, parent)
        assertEquals("Lock by turning over", ProtectionModel.PANIC_LOCK_TITLE)
        val noSection = settingsOutline(fingerprintShown = true, storage = true, backup = true, autoBackup = true, reminder = true, coercion = null)
        assertFalse(ProtectionModel.PANIC_LOCK_TITLE in noSection)
    }
}
