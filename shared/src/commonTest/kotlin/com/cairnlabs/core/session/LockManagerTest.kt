package com.cairnlabs.core.session

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** P4.5 and CLAUDE.md rule 5, with a fake clock and a real vault in memory. */
class LockManagerTest {

    private var now = 1_000_000L

    /** What the phone reports as its time spent asleep (P8.7). */
    private var asleep = 0L
    private val locks = mutableListOf<LockReason>()
    private var shareSweeps = 0
    private lateinit var fs: MemoryFileSystem

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        AppVaults.create(fs).close()
    }

    private fun manager(idle: Long = 120_000, grace: Long = 60_000, googleGrace: Long = 180_000) =
        LockManager(
            clock = { now },
            background = { it() },
            onLocked = { shareSweeps++ },
            idleTimeoutMs = idle,
            graceMs = grace,
            googleGraceMs = googleGrace,
            asleepMs = { asleep },
        )
            .also { m -> m.addLockListener { locks += it } }

    /** A manager holding a freshly unlocked vault. */
    private fun unlocked(m: LockManager = manager()): Pair<LockManager, UnlockedVaultV2> {
        val vault = AppVaults.open(fs)
        m.unlocked(vault)
        return m to vault
    }

    private fun assertLockedVault(vault: UnlockedVaultV2) {
        assertFailsWith<VaultLockedException>("the keys must be wiped") { vault.sweepOrphans() }
    }

    @Test
    fun backgroundListenersHearEveryBackgroundingLockedOrNot() {
        // P5.1: a pad on screen before any unlock still wipes its entry.
        val m = manager()
        var heard = 0
        val remove = m.addBackgroundListener { heard++ }
        m.onBackground()
        assertEquals(1, heard, "heard while locked")
        m.onForeground()
        unlocked(m)
        m.onBackground()
        assertEquals(2, heard, "heard while unlocked")
        assertEquals(listOf(LockReason.BACKGROUND), locks)
        m.onForeground()
        remove()
        m.onBackground()
        assertEquals(2, heard, "removed")
    }

    /**
     * P15.3: a long press on a Lock button is the same lock as its tap, with its own reason: keys wiped, the
     * lock's own steps run, an idle hold or a grace token (a recording, the camera) changes nothing.
     */
    @Test
    fun lockdownLocksAsATapDoesWithItsOwnReason() {
        var before = 0
        val m = LockManager(clock = { now }, background = { it() }, onLocked = { shareSweeps++ }, beforeLock = { before++ })
            .also { it.addLockListener { r -> locks += r } }
        val vault = AppVaults.open(fs).also(m::unlocked)
        val hold = m.holdIdle()
        val token = m.beginGrace(GraceKind.CAMERA)
        m.lockdownNow()
        assertEquals(listOf(LockReason.LOCKDOWN), locks)
        assertEquals(1, before, "the lock's own steps ran: beforeLock, once")
        assertEquals(1, shareSweeps, "and onLocked")
        assertLockedVault(vault)
        assertNull(m.vault)
        hold.release()
        token.release()
        // The tap, for comparison, runs the very same steps.
        val again = AppVaults.open(fs).also(m::unlocked)
        m.lockNow()
        assertEquals(listOf(LockReason.LOCKDOWN, LockReason.MANUAL), locks)
        assertEquals(2, before)
        assertLockedVault(again)
        m.lockdownNow()
        assertEquals(2, locks.size, "nothing to lock: no second lock")
    }

    @Test
    fun aFailingBackgroundListenerDoesNotStopTheLock() {
        val (m, vault) = unlocked()
        m.addBackgroundListener { error("boom") }
        m.onBackground()
        assertLockedVault(vault)
    }

    @Test
    fun aVaultHandedOverWhileInTheBackgroundLocksAtOnce() {
        // P5.2: creation finishes on vault-io after the app has left the screen.
        val m = manager()
        m.onBackground()
        val vault = AppVaults.open(fs)
        m.unlocked(vault)
        assertNull(m.vault)
        assertLockedVault(vault)
        assertEquals(listOf(LockReason.BACKGROUND), locks)
    }

    @Test
    fun aVaultThatLockedItselfBeforeTheHandOverIsLockedTheUsualWay() {
        // P12.3b review: a save that failed before the hand-over locked the vault; the app must not open on it.
        val m = manager()
        val vault = AppVaults.open(fs).also { it.lock() }
        m.unlocked(vault)
        assertNull(m.vault)
        assertEquals(false, m.isUnlocked)
        assertEquals(listOf(LockReason.MANUAL), locks)
        assertEquals(1, shareSweeps, "the lock's own steps ran")
    }

    @Test
    fun aGraceBegunWhileLockedDoesNothing() {
        // P16.5 final review: a launch that races a lock must not hold a later vault open.
        val m = manager()
        val token = m.beginGrace(GraceKind.OPEN_IN_APP)
        m.onBackground()
        val vault = AppVaults.open(fs)
        m.unlocked(vault)
        assertNull(m.vault, "the token covers nothing: the vault handed over in the background locks at once")
        assertLockedVault(vault)
        assertEquals(listOf(LockReason.BACKGROUND), locks)
        token.release() // a no-op
        token.release()

        // Nor does it count once a vault is open: leaving the screen locks at once.
        m.onForeground()
        val (_, second) = unlocked(m)
        val inert = m.beginGrace(GraceKind.SHARE_SHEET).also { m.lockNow() }
        val (_, third) = unlocked(m)
        inert.release()
        assertSame(third, m.vault, "releasing a token from before the lock changes nothing")
        m.onBackground()
        assertLockedVault(third)
        assertLockedVault(second)
        // A video grace begun while locked does not block a real one later.
        m.onForeground()
        m.lockNow()
        m.beginGrace(GraceKind.PHONE_CAMERA_VIDEO)
        unlocked(m)
        m.beginGrace(GraceKind.PHONE_CAMERA_VIDEO).release()
    }

    @Test
    fun aRemovedLockListenerHearsNothing() {
        val (m, _) = unlocked()
        var heard = 0
        val remove = m.addLockListener { heard++ }
        remove()
        m.lockNow()
        assertEquals(0, heard)
    }

    @Test
    fun theIdleTimeoutCanBeChangedAndTheNextDeadlineFollows() {
        // P5.4: Settings offers 1, 2, 5 or 10 minutes.
        val (m, vault) = unlocked()
        m.idleTimeoutMs = 60_000
        assertEquals(now + 60_000, m.nextDeadlineMs())
        now += 60_000
        m.onDeadline()
        assertLockedVault(vault)
        assertEquals(listOf(LockReason.IDLE), locks)
        assertFailsWith<IllegalArgumentException> { m.idleTimeoutMs = 0 }
    }

    @Test
    fun goingToTheBackgroundLocksAtOnce() {
        val (m, vault) = unlocked()
        m.onBackground()
        assertNull(m.vault)
        assertLockedVault(vault)
        assertEquals(listOf(LockReason.BACKGROUND), locks)
        assertEquals(1, shareSweeps, "share/ is emptied on lock (spec §1)")
    }

    @Test
    fun aGraceTokenAllowsAtMostSixtySecondsFromWhenItWasTaken() {
        val (m, vault) = unlocked()
        m.beginGrace(GraceKind.PHOTO_PICKER)
        now += 1_000
        m.onBackground()
        assertSame(vault, m.vault)
        assertEquals(now - 1_000 + 60_000, m.nextDeadlineMs())
        now += 58_999
        m.onDeadline()
        assertSame(vault, m.vault, "59.999 s after the token: still open")
        now += 1
        m.onDeadline()
        assertLockedVault(vault)
        assertEquals(listOf(LockReason.GRACE_ENDED), locks)
    }

    @Test
    fun releasingTheTokenWhileStillInTheBackgroundLocks() {
        val (m, vault) = unlocked()
        val token = m.beginGrace(GraceKind.SHARE_SHEET)
        m.onBackground()
        now += 5_000
        token.release()
        assertLockedVault(vault)
        assertEquals(listOf(LockReason.GRACE_ENDED), locks)
        token.release() // twice is harmless
    }

    @Test
    fun returningWithinTheGraceKeepsTheVaultOpen() {
        val (m, vault) = unlocked()
        val token = m.beginGrace(GraceKind.CAMERA)
        m.onBackground()
        now += 30_000
        m.onForeground()
        token.release()
        assertSame(vault, m.vault)
        assertEquals(emptyList(), locks)
    }

    @Test
    fun returningAfterTheGraceLocksBeforeAnythingIsShownEvenIfNoTimerFired() {
        val (m, vault) = unlocked()
        m.beginGrace(GraceKind.FILE_PICKER)
        m.onBackground()
        now += 61_000 // Android froze the app: onDeadline never ran
        m.onForeground()
        assertNull(m.vault, "locked by the time onForeground returns")
        assertLockedVault(vault)
    }

    @Test
    fun aTokenNeverReleasedDoesNotCoverALaterBackground() {
        val (m, vault) = unlocked()
        m.beginGrace(GraceKind.PHOTO_PICKER) // leaked
        now += 70_000
        m.onUserInteraction()
        m.onBackground()
        assertLockedVault(vault)
        assertEquals(listOf(LockReason.BACKGROUND), locks)
    }

    @Test
    fun idleLocksAfterTheTimeoutAndEveryTouchResetsIt() {
        val (m, vault) = unlocked(manager(idle = 120_000))
        assertEquals(now + 120_000, m.nextDeadlineMs())
        now += 100_000
        m.onUserInteraction()
        now += 100_000
        m.onDeadline()
        assertSame(vault, m.vault, "the touch reset the timer")
        now += 20_000
        m.onDeadline()
        assertLockedVault(vault)
        assertEquals(listOf(LockReason.IDLE), locks)
    }

    // ---- "Lock after no touch" follows the setting: use in every window, and typing, moves it ----

    @Test
    fun tenMinutesLocksAtTenMinutesAndNotBefore() {
        val (m, vault) = unlocked(manager(idle = 120_000))
        m.idleTimeoutMs = 10 * 60_000L // Settings, while the vault is open
        val start = now
        assertEquals(start + 600_000, m.nextDeadlineMs())
        now = start + 599_999
        m.onDeadline()
        assertSame(vault, m.vault, "not a moment early")
        now = start + 600_000
        m.onDeadline()
        assertLockedVault(vault)
        assertEquals(listOf(LockReason.IDLE), locks)
    }

    @Test
    fun useAt9Minutes59MovesTheIdleLockByTheWholeTimeout() {
        for (use in listOf(LockManager::onUserInteraction, LockManager::onUserActive)) {
            locks.clear()
            val (m, vault) = unlocked(manager(idle = 600_000))
            now += 599_000
            use(m)
            val used = now
            now += 1_000
            m.onDeadline() // the timer set at the unlock still fires at 10:00
            assertSame(vault, m.vault, "used a second ago")
            assertEquals(used + 600_000, m.nextDeadlineMs())
            now = used + 599_999
            m.onDeadline()
            assertSame(vault, m.vault)
            now = used + 600_000
            m.onDeadline()
            assertLockedVault(vault)
            assertEquals(listOf(LockReason.IDLE), locks, "and with no more use it still locks on time")
        }
    }

    @Test
    fun typingOrDraggingNeverEndsAGraceLimitEarly() {
        // Rule 5: only a new touch says the owner is back. A finger still down from the tap that opened the sheet, or
        // typing, moves the idle lock and nothing else.
        val (m, vault) = unlocked(manager(idle = 600_000))
        val start = now
        m.beginGrace(GraceKind.SHARE_SHEET)
        for (at in listOf(1L, 30_000L, 59_999L)) {
            now = start + at
            m.onUserActive()
            assertEquals(start + 60_000, m.nextDeadlineMs(), "the sheet's limit stays")
        }
        now = start + 60_000
        m.onDeadline()
        assertLockedVault(vault)
        assertEquals(listOf(LockReason.GRACE_ENDED), locks)
    }

    @Test
    fun useNeverHoldsTheVaultOpenInTheBackground() {
        val (m, vault) = unlocked(manager(idle = 600_000))
        val start = now
        m.beginGrace(GraceKind.CAMERA)
        m.onBackground()
        now = start + 59_000
        m.onUserActive()
        m.onUserInteraction()
        now = start + 60_000
        m.onDeadline()
        assertLockedVault(vault)
        assertEquals(listOf(LockReason.GRACE_ENDED), locks)
        val (m2, vault2) = unlocked(manager(idle = 600_000))
        m2.onUserActive()
        m2.onBackground()
        assertLockedVault(vault2)
        assertEquals(LockReason.BACKGROUND, locks.last())
    }

    @Test
    fun anIdleHoldPausesTheIdleLockButNeverTheBackgroundLock() {
        val (m, vault) = unlocked()
        val hold = m.holdIdle()
        assertNull(m.nextDeadlineMs())
        now += 10 * 60_000
        m.onDeadline()
        assertSame(vault, m.vault, "a video playing for 10 minutes keeps it open")
        m.onBackground()
        assertLockedVault(vault)
        hold.release()
        hold.release()
    }

    @Test
    fun lockIsIdempotentAndManualLockSaysSo() {
        val (m, _) = unlocked()
        m.lockNow()
        m.lockNow()
        m.onBackground()
        assertEquals(listOf(LockReason.MANUAL), locks)
        assertEquals(1, shareSweeps)
        assertFalse(m.isUnlocked)
        assertNull(m.nextDeadlineMs())
    }

    @Test
    fun theOrphanSweepRunsAfterEachUnlock() {
        // This vault's own container that its index does not name (a crash between write and commit).
        val orphan = ObjectId.random()
        AppVaults.open(fs).use { v ->
            v.writeContainer(com.cairnlabs.core.crypto.ItemKind.BLOB, orphan, v.paths.tmpBlob(orphan), v.paths.blob(orphan)) { it.write(ByteArray(300) { 1 }) }
        }
        // And one it cannot open, which may be another area's: left alone (spec v2 §12).
        val foreign = ObjectId.random()
        fs.writeDurably("vault/files/${foreign.toHex()}.blob", ByteArray(300) { 1 })
        unlocked()
        assertEquals(listOf("${foreign.toHex()}.blob"), fs.list("vault/files"), "spec §9 and v2 §12: its own orphan swept after unlock")
    }

    @Test
    fun unlockingAnotherVaultLocksThePreviousOne() {
        val (m, first) = unlocked()
        val second = AppVaults.open(fs)
        m.unlocked(second)
        assertLockedVault(first)
        assertSame(second, m.vault)
    }

    @Test
    fun aGraceLongerThanSixtySecondsIsRefused() {
        assertFailsWith<IllegalArgumentException> { manager(grace = 60_001) }
    }

    @Test
    fun aTokenTakenByABackgroundListenerKeepsTheVaultOpenToFinishARecording() {
        // P7.3 decision 3: leaving the app mid-recording, the host takes a camera
        // grace token in its background listener, before the manager looks for one.
        val (m, vault) = unlocked()
        var token: GraceToken? = null
        m.addBackgroundListener { token = m.beginGrace(GraceKind.CAMERA) }
        m.onBackground()
        assertTrue(locks.isEmpty(), "still open while the recording is saved")
        vault.sweepOrphans() // the keys are still there
        now += 5_000
        token!!.release() // saved
        assertEquals(listOf(LockReason.GRACE_ENDED), locks, "and locked the moment it is done")
        assertLockedVault(vault)
    }

    @Test
    fun aRecordingThatTakesLongerThanTheGraceIsCutOffAtSixtySeconds() {
        val (m, vault) = unlocked()
        m.addBackgroundListener { m.beginGrace(GraceKind.CAMERA) }
        m.onBackground()
        now += 60_000
        m.onDeadline()
        assertEquals(listOf(LockReason.GRACE_ENDED), locks)
        assertLockedVault(vault)
    }

    // ---- P8.7: the phone-camera video, the one grace with no time limit ----------------

    @Test
    fun theVideoGraceOutlastsSixtySecondsAndFiveMinutesAndAnHour() {
        val (m, vault) = unlocked()
        m.beginGrace(GraceKind.PHONE_CAMERA_VIDEO)
        m.onBackground()
        assertNull(m.nextDeadlineMs(), "nothing is pending while the camera records")
        for (elapsed in listOf(60_000L, 5 * 60_000L, 60 * 60_000L)) {
            now = 1_000_000L + elapsed
            m.onDeadline()
            assertTrue(locks.isEmpty(), "still open after ${elapsed / 1000} s")
        }
        vault.sweepOrphans() // the keys are still there
    }

    @Test
    fun theVideoGraceEndsWhenTheCameraReturnsAndTheVaultStaysOpen() {
        val (m, vault) = unlocked()
        val token = m.beginGrace(GraceKind.PHONE_CAMERA_VIDEO)
        m.onBackground()
        now += 20 * 60_000
        m.onForeground()
        token.release()
        assertTrue(locks.isEmpty(), "back in the vault with no unlock")
        vault.sweepOrphans()
        assertEquals(now + 120_000, m.nextDeadlineMs(), "the idle lock counts again, from the return")
        m.onBackground()
        assertEquals(listOf(LockReason.BACKGROUND), locks, "and leaving now locks at once, as always")
    }

    @Test
    fun theVideoGraceCoversOneStayInTheBackgroundEvenIfTheCameraNeverAnswers() {
        // A camera app that sends no result must not leave the door open for good.
        val (m, vault) = unlocked()
        m.beginGrace(GraceKind.PHONE_CAMERA_VIDEO) // never released
        m.onBackground()
        now += 10 * 60_000
        m.onForeground()
        assertTrue(locks.isEmpty())
        assertEquals(now + 120_000, m.nextDeadlineMs(), "the idle lock is no longer held off")
        now += 120_000
        m.onDeadline()
        assertEquals(listOf(LockReason.IDLE), locks)
        assertLockedVault(vault)
    }

    @Test
    fun aVideoGraceNeverReleasedDoesNotCoverALaterBackground() {
        val (m, vault) = unlocked()
        m.beginGrace(GraceKind.PHONE_CAMERA_VIDEO)
        m.onBackground()
        m.onForeground()
        m.onBackground()
        assertEquals(listOf(LockReason.BACKGROUND), locks)
        assertLockedVault(vault)
    }

    @Test
    fun theVideoGraceReleasedWhileStillInTheBackgroundLocks() {
        val (m, vault) = unlocked()
        val token = m.beginGrace(GraceKind.PHONE_CAMERA_VIDEO)
        m.onBackground()
        now += 7 * 60_000
        token.release()
        assertEquals(listOf(LockReason.GRACE_ENDED), locks)
        assertLockedVault(vault)
    }

    @Test
    fun theScreenTurningOffUnderTheVideoGraceLocksAtOnce() {
        val (m, vault) = unlocked()
        m.beginGrace(GraceKind.PHONE_CAMERA_VIDEO)
        m.onBackground()
        now += 3 * 60_000
        m.onScreenOff()
        assertEquals(listOf(LockReason.SCREEN_OFF), locks)
        assertLockedVault(vault)
        assertEquals(1, shareSweeps, "the lock sweep runs, which deletes the temp video")
        assertNull(m.nextDeadlineMs())
        m.onForeground()
        assertNull(m.vault, "and it is still locked on return")
    }

    @Test
    fun theScreenTurningOffBeforeTheCameraCoversTheAppLocksToo() {
        val (m, vault) = unlocked()
        m.beginGrace(GraceKind.PHONE_CAMERA_VIDEO)
        m.onScreenOff()
        assertEquals(listOf(LockReason.SCREEN_OFF), locks)
        assertLockedVault(vault)
    }

    @Test
    fun theScreenTurningOffWithNoGraceChangesNothing() {
        val (m, vault) = unlocked()
        m.onScreenOff()
        assertTrue(locks.isEmpty(), "in the foreground: leaving the screen is what locks, as before")
        vault.sweepOrphans()
        m.beginGrace(GraceKind.PHOTO_PICKER).release()
        m.onScreenOff()
        assertTrue(locks.isEmpty(), "a released token is no grace")
    }

    /** P11.2 (Owner 2026-12-02, rule 5): the screen turning off under any grace locks at once, in the background. */
    @Test
    fun theScreenTurningOffUnderEveryKindLocksAtOnceInTheBackground() {
        for (kind in GraceKind.entries) {
            locks.clear()
            shareSweeps = 0
            val (m, vault) = unlocked(manager(idle = 600_000))
            m.beginGrace(kind)
            m.onBackground()
            now += 5_000
            m.onScreenOff()
            assertEquals(listOf(LockReason.SCREEN_OFF), locks, "$kind")
            assertLockedVault(vault)
            assertEquals(1, shareSweeps, "$kind: the lock sweep runs (a phone-camera shot is deleted, not saved)")
            assertNull(m.nextDeadlineMs(), "$kind")
            m.onForeground()
            assertNull(m.vault, "$kind: still locked on return")
        }
    }

    // ---- P11.2 option A: a recording being sealed is finished first, then the vault locks ----

    /** App stop first (the recording-finish token is taken), then the screen off: the seal finishes, then it locks. */
    @Test
    fun screenOffWhileARecordingIsSealedLocksTheMomentItIsSealed() {
        val (m, vault) = unlocked(manager(idle = 600_000))
        var token: GraceToken? = null
        m.addBackgroundListener { token = m.beginGrace(GraceKind.CAMERA, sealsFirst = true) }
        m.onBackground()
        now += 1_000
        m.onScreenOff()
        assertTrue(locks.isEmpty(), "still open while the recording is sealed")
        vault.sweepOrphans() // the keys are still there
        now += 4_000
        token!!.release() // sealed
        assertEquals(listOf(LockReason.SCREEN_OFF), locks, "locked the moment it is sealed")
        assertLockedVault(vault)
    }

    /** A seal still running at 60 s is cut off, as today. */
    @Test
    fun aSealStillRunningAt60SecondsLocks() {
        val (m, vault) = unlocked(manager(idle = 600_000))
        val start = now
        m.addBackgroundListener { m.beginGrace(GraceKind.CAMERA, sealsFirst = true) }
        m.onBackground()
        now = start + 2_000
        m.onScreenOff()
        assertEquals(start + 60_000, m.nextDeadlineMs())
        now = start + 59_999
        m.onDeadline()
        assertTrue(locks.isEmpty())
        now = start + 60_000
        m.onDeadline()
        assertEquals(1, locks.size, "locked at 60 s")
        assertLockedVault(vault)
    }

    /** Screen off first, while the camera still records in front (no token yet), then the app stop: sealed, then locked. */
    @Test
    fun screenOffBeforeTheAppStopsAlsoSealsThenLocks() {
        val (m, vault) = unlocked(manager(idle = 600_000))
        var token: GraceToken? = null
        m.addBackgroundListener { token = m.beginGrace(GraceKind.CAMERA, sealsFirst = true) }
        m.onScreenOff()
        assertTrue(locks.isEmpty(), "no token yet: nothing to end")
        m.onBackground()
        assertTrue(locks.isEmpty(), "the stop takes the token; the recording is sealed")
        vault.sweepOrphans()
        now += 3_000
        token!!.release()
        assertEquals(listOf(LockReason.GRACE_ENDED), locks, "locked the moment it is sealed")
        assertLockedVault(vault)
    }

    /** The owner wakes the phone and comes back while the seal runs: it still locks when sealed, and at 60 s at most. */
    @Test
    fun aReturnWhileSealingAfterScreenOffStillLocksWhenSealedOrAt60Seconds() {
        for (sealed in listOf(true, false)) {
            locks.clear()
            val (m, vault) = unlocked(manager(idle = 600_000))
            val start = now
            var token: GraceToken? = null
            m.addBackgroundListener { token = m.beginGrace(GraceKind.CAMERA, sealsFirst = true) }
            m.onBackground()
            now = start + 1_000
            asleep += 5_000 // the app was frozen and never heard the screen go off
            now = start + 10_000
            m.onForeground()
            assertTrue(locks.isEmpty(), "sealed=$sealed: the seal is not cut short")
            m.onUserInteraction() // a touch does not cancel the lock owed to the screen going off
            assertEquals(start + 60_000, m.nextDeadlineMs(), "sealed=$sealed")
            if (sealed) {
                now = start + 12_000
                token!!.release()
            } else {
                now = start + 60_000
                m.onDeadline()
            }
            assertEquals(listOf(LockReason.SCREEN_OFF), locks, "sealed=$sealed")
            assertLockedVault(vault)
        }
    }

    /** Only the recording-finish token waits: with another grace beside it, the screen going off locks at once. */
    @Test
    fun sealsFirstWaitsOnlyWhenNoOtherGraceIsActive() {
        val (m, vault) = unlocked()
        m.beginGrace(GraceKind.CAMERA, sealsFirst = true)
        m.beginGrace(GraceKind.SHARE_SHEET)
        m.onScreenOff()
        assertEquals(listOf(LockReason.SCREEN_OFF), locks)
        assertLockedVault(vault)
        locks.clear()
        val (m2, vault2) = unlocked()
        m2.beginGrace(GraceKind.PHOTO_PICKER, sealsFirst = true) // ignored for any kind but CAMERA
        m2.onScreenOff()
        assertEquals(listOf(LockReason.SCREEN_OFF), locks)
        assertLockedVault(vault2)
    }

    /** The same while the system screen is drawn over the app without stopping it (the share sheet, Play's sheet). */
    @Test
    fun theScreenTurningOffUnderEveryKindLocksAtOnceOnScreen() {
        for (kind in GraceKind.entries) {
            locks.clear()
            val (m, vault) = unlocked(manager(idle = 600_000))
            m.beginGrace(kind)
            now += 1_000
            m.onScreenOff()
            assertEquals(listOf(LockReason.SCREEN_OFF), locks, "$kind")
            assertLockedVault(vault)
        }
    }

    /** An app frozen in the background may never hear the screen go off: sleep under any token locks on return. */
    @Test
    fun aPhoneThatSleptUnderAnyKindLocksOnReturnBeforeAnythingShows() {
        for (kind in GraceKind.entries) {
            locks.clear()
            val (m, vault) = unlocked(manager(idle = 600_000))
            val heard = mutableListOf<Boolean>()
            m.addForegroundListener { heard += m.isUnlocked }
            m.beginGrace(kind)
            m.onBackground()
            now += 20_000
            asleep += 15_000
            m.onForeground()
            assertEquals(listOf(LockReason.SCREEN_OFF), locks, "$kind")
            assertEquals(listOf(false), heard, "$kind: locked before the return is heard")
            assertLockedVault(vault)
        }
    }

    @Test
    fun openInAppGraceIsSixtySeconds() {
        // P16.5: another app opening a file from the vault, under rule 5's 60 s, as the share sheet.
        val (m, vault) = unlocked()
        val start = now
        val token = m.beginGrace(GraceKind.OPEN_IN_APP)
        m.onBackground()
        assertEquals(start + 60_000, m.nextDeadlineMs())
        now = start + 59_999
        m.onDeadline()
        assertSame(vault, m.vault, "still open just before 60 s")
        now = start + 60_000
        m.onDeadline()
        assertEquals(listOf(LockReason.GRACE_ENDED), locks)
        assertLockedVault(vault)
        token.release() // the other app came back after the lock: harmless
    }

    @Test
    fun foregroundListenersHearTheReturnAfterAnExpiredGraceHasLocked() {
        val (m, vault) = unlocked()
        val heard = mutableListOf<Boolean>()
        val remove = m.addForegroundListener { heard += m.isUnlocked }
        m.beginGrace(GraceKind.OPEN_IN_APP)
        m.onBackground()
        now += 10_000
        m.onForeground()
        assertEquals(listOf(true), heard, "back within the grace: open")
        m.onBackground()
        now += 61_000
        m.onForeground()
        assertEquals(listOf(true, false), heard, "the lock came first")
        assertLockedVault(vault)
        remove()
        m.onForeground()
        assertEquals(2, heard.size)
    }

    @Test
    fun everyOtherKindStillEndsAtSixtySeconds() {
        val longer = setOf(GraceKind.PHONE_CAMERA_VIDEO, GraceKind.GOOGLE_ACCOUNT, GraceKind.PLAY_PURCHASE)
        for (kind in GraceKind.entries - longer) {
            locks.clear()
            val (m, vault) = unlocked()
            val start = now
            m.beginGrace(kind)
            m.onBackground()
            assertEquals(start + 60_000, m.nextDeadlineMs(), "$kind")
            now = start + 59_999
            m.onDeadline()
            assertTrue(locks.isEmpty(), "$kind is still open just before 60 s")
            now = start + 60_000
            m.onDeadline()
            assertEquals(listOf(LockReason.GRACE_ENDED), locks, "$kind ends at 60 s")
            assertLockedVault(vault)
        }
    }

    // ---- P11.1c: Play's purchase screen gets 300 s ---------------------------------------

    @Test
    fun aPlayPurchaseGraceHoldsUntilExactly300SecondsInTheBackground() {
        val (m, vault) = unlocked()
        val start = now
        m.beginGrace(GraceKind.PLAY_PURCHASE)
        m.onBackground() // a UPI app or a bank page has taken over
        assertEquals(start + 300_000, m.nextDeadlineMs())
        now = start + 299_999
        m.onDeadline()
        assertSame(vault, m.vault, "still open just before 300 s")
        assertTrue(locks.isEmpty())
        now = start + 300_000
        m.onDeadline()
        assertEquals(listOf(LockReason.GRACE_ENDED), locks)
        assertLockedVault(vault)
    }

    /** Play's sheet leaves the app counted as on screen (P11.1a), so the overlay rule is what ends the grace. */
    @Test
    fun aPlaySheetOverTheAppLocksAt300SecondsWithNoTouch() {
        val (m, vault) = unlocked(manager(idle = 600_000))
        val start = now
        m.beginGrace(GraceKind.PLAY_PURCHASE)
        assertEquals(start + 300_000, m.nextDeadlineMs())
        now = start + 299_999
        m.onDeadline()
        assertSame(vault, m.vault)
        now = start + 300_000
        m.onDeadline()
        assertEquals(listOf(LockReason.GRACE_ENDED), locks)
        assertLockedVault(vault)
    }

    /**
     * P11.1c review: Play's sheet opens a UPI app (background), which returns to the sheet (foreground, no touch in
     * the app). The return must not count as the owner back: the vault still locks at 300 s, not at the idle lock.
     */
    @Test
    fun aReturnFromAPaymentAppToPlaysSheetKeepsThe300SecondCeiling() {
        val (m, vault) = unlocked(manager(idle = 600_000))
        val start = now
        m.beginGrace(GraceKind.PLAY_PURCHASE)
        now = start + 30_000
        m.onBackground()
        now = start + 200_000
        m.onForeground()
        assertSame(vault, m.vault)
        assertEquals(start + 300_000, m.nextDeadlineMs())
        now = start + 300_000
        m.onDeadline()
        assertEquals(listOf(LockReason.GRACE_ENDED), locks)
        assertLockedVault(vault)
    }

    /** A real touch in the app after the sheet still means the owner is back: no lock at 300 s. */
    @Test
    fun aTouchAfterPlaysSheetEndsTheCeilingQuietly() {
        val (m, vault) = unlocked(manager(idle = 600_000))
        val start = now
        m.beginGrace(GraceKind.PLAY_PURCHASE)
        now = start + 100_000
        m.onUserInteraction()
        now = start + 300_000
        m.onDeadline()
        assertSame(vault, m.vault)
        assertTrue(locks.isEmpty())
    }

    /** The idle lock still applies under the sheet: the 300 s is a ceiling, not a promise. */
    @Test
    fun theIdleLockStillAppliesUnderAPlaySheet() {
        val (m, vault) = unlocked()
        m.beginGrace(GraceKind.PLAY_PURCHASE)
        now += 120_000
        m.onDeadline()
        assertEquals(listOf(LockReason.IDLE), locks)
        assertLockedVault(vault)
    }

    @Test
    fun aReleasedPlayGraceNoLongerCoversTheBackground() {
        val (m, vault) = unlocked()
        m.beginGrace(GraceKind.PLAY_PURCHASE).release()
        m.onBackground()
        assertNull(m.vault)
        assertLockedVault(vault)
    }

    @Test
    fun aPlayGraceAboveTheRuleIsRefused() {
        assertFailsWith<IllegalArgumentException> { LockManager(clock = { now }, background = { it() }, playGraceMs = 300_001) }
        assertFailsWith<IllegalArgumentException> { LockManager(clock = { now }, background = { it() }, playGraceMs = 0) }
    }

    // ---- P10.8: Google's account screens get 180 s, every other kind keeps 60 s ----------

    @Test
    fun aGoogleGraceHoldsFor180Seconds() {
        val (m, vault) = unlocked()
        val start = now
        m.beginGrace(GraceKind.GOOGLE_ACCOUNT)
        m.onBackground()
        assertEquals(start + 180_000, m.nextDeadlineMs())
        now = start + 179_000
        m.onDeadline()
        assertSame(vault, m.vault, "still open at 179 s")
        assertTrue(locks.isEmpty())
        now = start + 180_000
        m.onDeadline()
        assertEquals(listOf(LockReason.GRACE_ENDED), locks)
        assertLockedVault(vault)
    }

    @Test
    fun otherKindsStillEndAt60Seconds() {
        val (m, vault) = unlocked()
        val start = now
        m.beginGrace(GraceKind.FILE_PICKER)
        m.onBackground()
        assertEquals(start + 60_000, m.nextDeadlineMs())
        now = start + 59_000
        m.onDeadline()
        assertSame(vault, m.vault, "still open at 59 s")
        now = start + 60_000
        m.onDeadline()
        assertEquals(listOf(LockReason.GRACE_ENDED), locks)
        assertLockedVault(vault)
    }

    @Test
    fun theDeadlineIsTheLatestEndNotTheLatestStart() {
        val (m, _) = unlocked()
        val start = now
        m.beginGrace(GraceKind.GOOGLE_ACCOUNT)
        now = start + 30_000
        m.beginGrace(GraceKind.FILE_PICKER)
        m.onBackground()
        assertEquals(start + 180_000, m.nextDeadlineMs(), "the Google token ends last, though the picker started last")
    }

    @Test
    fun aGoogleGraceAboveTheRuleIsRefused() {
        assertFailsWith<IllegalArgumentException> { manager(googleGrace = 180_001) }
        assertFailsWith<IllegalArgumentException> { manager(googleGrace = 0) }
    }

    @Test
    fun anExpiredGoogleGraceLocksOnReturn() {
        val (m, vault) = unlocked()
        m.beginGrace(GraceKind.GOOGLE_ACCOUNT)
        m.onBackground()
        now += 181_000 // Android froze the app: onDeadline never ran
        m.onForeground()
        assertNull(m.vault, "locked by the time onForeground returns")
        assertLockedVault(vault)
        assertEquals(listOf(LockReason.GRACE_ENDED), locks)
    }

    @Test
    fun anotherKindBesideTheVideoGraceNeitherShortensNorOutlivesIt() {
        val (m, vault) = unlocked()
        val video = m.beginGrace(GraceKind.PHONE_CAMERA_VIDEO)
        m.beginGrace(GraceKind.CAMERA)
        m.onBackground()
        now += 5 * 60_000
        m.onDeadline()
        assertTrue(locks.isEmpty(), "the video grace is not cut to the other token's 60 s")
        video.release()
        assertEquals(listOf(LockReason.GRACE_ENDED), locks, "and the other token ran out long ago")
        assertLockedVault(vault)
    }

    @Test
    fun onlyOneVideoGraceCanBeActive() {
        val (m, _) = unlocked()
        val first = m.beginGrace(GraceKind.PHONE_CAMERA_VIDEO)
        assertFailsWith<IllegalStateException> { m.beginGrace(GraceKind.PHONE_CAMERA_VIDEO) }
        first.release()
        m.beginGrace(GraceKind.PHONE_CAMERA_VIDEO).release() // free again once the first has ended
    }

    @Test
    fun theVideoGraceHoldsTheIdleLockOffUntilTheCameraCoversTheApp() {
        val (m, vault) = unlocked()
        m.beginGrace(GraceKind.PHONE_CAMERA_VIDEO)
        assertNull(m.nextDeadlineMs())
        now += 30 * 60_000
        m.onDeadline()
        assertTrue(locks.isEmpty())
        vault.sweepOrphans()
    }

    @Test
    fun aPhoneThatSleptUnderTheVideoGraceLocksOnReturnBeforeAnythingShows() {
        // A frozen app never hears the screen turn off; the sleep it caused still shows.
        val (m, vault) = unlocked()
        m.beginGrace(GraceKind.PHONE_CAMERA_VIDEO)
        m.onBackground()
        now += 40 * 60_000
        asleep += 30 * 60_000
        m.onForeground()
        assertEquals(listOf(LockReason.SCREEN_OFF), locks)
        assertLockedVault(vault)
    }

    @Test
    fun sleepBeforeTheVideoGraceWasTakenDoesNotCount() {
        asleep = 8 * 3_600_000L // last night
        val (m, vault) = unlocked()
        val token = m.beginGrace(GraceKind.PHONE_CAMERA_VIDEO)
        m.onBackground()
        now += 12 * 60_000
        asleep += 999 // under the threshold: the two clocks are read a moment apart
        m.onForeground()
        token.release()
        assertTrue(locks.isEmpty())
        vault.sweepOrphans()
    }

    @Test
    fun sleepBeforeAnyGraceWasTakenDoesNotCount() {
        for (kind in GraceKind.entries - GraceKind.PHONE_CAMERA_VIDEO) {
            locks.clear()
            asleep = 8 * 3_600_000L // last night
            val (m, vault) = unlocked()
            m.beginGrace(kind)
            m.onBackground()
            now += 30_000
            asleep += 999 // under the threshold
            m.onForeground()
            assertTrue(locks.isEmpty(), "$kind: inside its limit, no sleep since it was taken")
            vault.sweepOrphans()
        }
    }

    @Test
    fun beforeLockSeesTheKeysStillThere() {
        // P10.6: the seal at lock reads the manifest with the keys still open.
        var lockedInsideTheHook: Boolean? = null
        val m = LockManager(clock = { now }, background = { it() }, beforeLock = { v -> lockedInsideTheHook = v.isLocked })
            .also { it.addLockListener { reason -> locks += reason } }
        val (_, vault) = unlocked(m)
        m.onBackground()
        assertEquals(false, lockedInsideTheHook, "the hook runs before the keys are wiped")
        assertTrue(vault.isLocked, "and the vault is locked after it")
        assertEquals(listOf(LockReason.BACKGROUND), locks)
    }

    @Test
    fun aThrowingBeforeLockStillLocks() {
        // Review focus 2 (rule 5): the lock never fails because of a backup.
        val m = LockManager(clock = { now }, background = { it() }, onLocked = { shareSweeps++ }, beforeLock = { error("disk full") })
            .also { it.addLockListener { reason -> locks += reason } }
        val (_, vault) = unlocked(m)
        m.onBackground()
        assertTrue(vault.isLocked)
        assertLockedVault(vault)
        assertNull(m.vault)
        assertEquals(1, shareSweeps, "onLocked still runs")
        assertEquals(listOf(LockReason.BACKGROUND), locks)
    }

    @Test
    fun afterUnlockRunsInTheBackgroundAfterTheSweep() {
        val orphan = ObjectId.random()
        AppVaults.open(fs).use { v ->
            v.writeContainer(com.cairnlabs.core.crypto.ItemKind.BLOB, orphan, v.paths.tmpBlob(orphan), v.paths.blob(orphan)) { it.write(ByteArray(300) { 1 }) }
        }
        val queued = mutableListOf<() -> Unit>()
        var heard: UnlockedVaultV2? = null
        var filesSeen: List<String>? = null
        val m = LockManager(
            clock = { now },
            background = { queued += it },
            afterUnlock = { v -> heard = v; filesSeen = fs.list("vault/files") },
        )
        val vault = AppVaults.open(fs)
        m.unlocked(vault)
        assertNull(heard, "not on the caller's thread: it waits for the background")
        assertEquals(1, queued.size, "one task: the sweep, then the hook")
        queued.single()()
        assertSame(vault, heard)
        assertEquals(emptyList<String>(), filesSeen, "the orphan was already swept when the hook ran")
        m.lockNow()
    }

    @Test
    fun aThrowingAfterUnlockLeavesTheVaultOpen() {
        val m = LockManager(clock = { now }, background = { it() }, afterUnlock = { error("corrupt bundle") })
        val vault = AppVaults.open(fs)
        m.unlocked(vault)
        assertSame(vault, m.vault)
        assertFalse(vault.isLocked)
        m.lockNow()
    }

    // ---- P10.10: a grace that runs out while the app stays on screen ----------------------

    @Test
    fun aShareSheetOverTheAppLocksAt60Seconds() {
        // The share sheet is drawn over the app without stopping it: no onBackground ever comes.
        val (m, vault) = unlocked(manager(idle = 120_000))
        now += 5_000
        m.onUserInteraction() // the tap that opens the sheet
        val start = now
        m.beginGrace(GraceKind.SHARE_SHEET)
        assertEquals(start + 60_000, m.nextDeadlineMs(), "the sheet's end comes before the idle lock")
        now = start + 59_999
        m.onDeadline()
        assertSame(vault, m.vault, "still open just before 60 s")
        now = start + 60_000
        m.onDeadline()
        assertEquals(listOf(LockReason.GRACE_ENDED), locks)
        assertLockedVault(vault)
    }

    @Test
    fun aTouchInTheAppAfterTheGraceBeganEndsItQuietly() {
        // A result that never came back must not lock the vault under the owner's hands.
        val (m, vault) = unlocked(manager(idle = 120_000))
        val start = now
        m.beginGrace(GraceKind.PHOTO_PICKER)
        now = start + 10_000
        m.onUserInteraction()
        assertEquals(now + 120_000, m.nextDeadlineMs(), "only the idle lock is left")
        now = start + 60_000
        m.onDeadline()
        assertSame(vault, m.vault)
        assertTrue(locks.isEmpty())
        now = start + 10_000 + 120_000
        m.onDeadline()
        assertEquals(listOf(LockReason.IDLE), locks, "the idle lock still works")
    }

    @Test
    fun aReleasedGraceDoesNotLockOnScreen() {
        val (m, vault) = unlocked()
        val start = now
        val token = m.beginGrace(GraceKind.SHARE_SHEET)
        now = start + 20_000
        token.release() // the sheet's result came back
        now = start + 60_000
        m.onDeadline()
        assertSame(vault, m.vault)
        assertTrue(locks.isEmpty())
    }

    @Test
    fun aVideoPlayingBehindTheSheetDoesNotHoldItOpen() {
        // The idle hold pauses the idle lock only; rule 5's limit still applies.
        val (m, vault) = unlocked()
        m.holdIdle()
        val start = now
        m.beginGrace(GraceKind.SHARE_SHEET)
        assertEquals(start + 60_000, m.nextDeadlineMs())
        now = start + 60_000
        m.onDeadline()
        assertEquals(listOf(LockReason.GRACE_ENDED), locks)
        assertLockedVault(vault)
    }

    @Test
    fun googleScreensOverTheAppGet180Seconds() {
        val (m, vault) = unlocked(manager(idle = 600_000))
        val start = now
        m.beginGrace(GraceKind.GOOGLE_ACCOUNT)
        now = start + 179_000
        m.onDeadline()
        assertSame(vault, m.vault)
        now = start + 180_000
        m.onDeadline()
        assertEquals(listOf(LockReason.GRACE_ENDED), locks)
    }

    // ---- P11.2: a return to the foreground is not a touch, for every kind with a limit ---------

    private fun limitOf(kind: GraceKind): Long = when (kind) {
        GraceKind.GOOGLE_ACCOUNT -> 180_000
        GraceKind.PLAY_PURCHASE -> 300_000
        else -> 60_000
    }

    /**
     * P11.2 (rule 5): the app can come back to the foreground under a system screen still drawn over it (Home, then
     * back to the share sheet, the photo picker or Google's chooser). That return must not end the ceiling: with no
     * touch since the token was taken, every limited kind still locks exactly at its limit, not at the idle lock.
     */
    @Test
    fun aReturnWithNoTouchKeepsEveryLimitedKindsCeiling() {
        for (kind in GraceKind.entries - GraceKind.PHONE_CAMERA_VIDEO) {
            locks.clear()
            val (m, vault) = unlocked(manager(idle = 600_000))
            val start = now
            val limit = limitOf(kind)
            m.beginGrace(kind)
            now = start + 5_000
            m.onBackground()
            now = start + 20_000
            m.onForeground()
            assertSame(vault, m.vault, "$kind: back within its limit, still open")
            assertEquals(start + limit, m.nextDeadlineMs(), "$kind: the ceiling, not the idle lock, is next")
            now = start + limit - 1
            m.onDeadline()
            assertTrue(locks.isEmpty(), "$kind: open 1 ms before its limit")
            now = start + limit
            m.onDeadline()
            assertEquals(listOf(LockReason.GRACE_ENDED), locks, "$kind: locks at its limit with no touch")
            assertLockedVault(vault)
        }
    }

    /** A real touch after the return still means the owner is back: no kind locks at its limit, only idle remains. */
    @Test
    fun aTouchAfterTheReturnEndsEveryLimitedKindQuietly() {
        for (kind in GraceKind.entries - GraceKind.PHONE_CAMERA_VIDEO) {
            locks.clear()
            val (m, vault) = unlocked(manager(idle = 600_000))
            val start = now
            m.beginGrace(kind)
            m.onBackground()
            now = start + 20_000
            m.onForeground()
            now = start + 21_000
            m.onUserInteraction()
            assertEquals(now + 600_000, m.nextDeadlineMs(), "$kind: only the idle lock is left")
            now = start + limitOf(kind)
            m.onDeadline()
            assertSame(vault, m.vault, "$kind")
            assertTrue(locks.isEmpty(), "$kind: a touch ended it quietly")
        }
    }

    /** P8.7 is unchanged: the phone-camera video's token ends with the return itself, touch or not. */
    @Test
    fun theVideoGraceStillEndsOnTheReturnWithNoTouch() {
        val (m, vault) = unlocked(manager(idle = 600_000))
        val start = now
        m.beginGrace(GraceKind.PHONE_CAMERA_VIDEO)
        m.onBackground()
        now = start + 3_600_000
        m.onForeground()
        assertSame(vault, m.vault)
        assertEquals(now + 600_000, m.nextDeadlineMs(), "only the idle lock is left after the return")
        m.onBackground()
        assertEquals(listOf(LockReason.BACKGROUND), locks, "and it covers no later stay")
    }
}
