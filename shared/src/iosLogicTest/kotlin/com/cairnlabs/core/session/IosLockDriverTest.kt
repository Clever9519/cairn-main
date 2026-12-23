package com.cairnlabs.core.session

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.io.FileProtection
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** CLAUDE.md, rules 4, 5 and 6 on iPhone, with a fake phone and a real vault in memory. */
class IosLockDriverTest {

    private var now = 1_000_000L
    private val locks = mutableListOf<LockReason>()
    private val covers = mutableListOf<Cover>()
    private lateinit var fs: MemoryFileSystem

    /** The timer: what would fire, and when. */
    private var dueAt: Long? = null
    private var due: (() -> Unit)? = null
    private val timer = object : LockTimer {
        override fun set(delayMs: Long, fire: () -> Unit) {
            dueAt = now + delayMs
            due = fire
        }

        override fun cancel() {
            dueAt = null
            due = null
        }
    }

    /** Background time: whether iOS gives any, how many are held, and the end of the newest. */
    private var givesTime = true
    private var held = 0
    private var ranOut: (() -> Unit)? = null

    /** Work the vault's worker has not finished yet. */
    private val queued = mutableListOf<() -> Unit>()

    private lateinit var driver: IosLockDriver

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        AppVaults.create(fs).close()
        driver = newDriver()
        driver.active()
        covers.clear()
    }

    private fun newDriver(): IosLockDriver {
        val manager = LockManager(clock = { now }, background = { it() })
        manager.addLockListener { locks += it }
        return IosLockDriver(
            manager = manager,
            clock = { now },
            timer = timer,
            backgroundTime = { end ->
                if (!givesTime) {
                    null
                } else {
                    held++
                    ranOut = end
                    var ended = false
                    { if (!ended) { ended = true; held-- } }
                }
            },
            post = { it() },
            afterWork = { queued += it },
            onCover = { covers += it },
        )
    }

    private fun open(): UnlockedVaultV2 = AppVaults.open(fs).also(driver::unlocked)

    private fun assertWiped(vault: UnlockedVaultV2) {
        assertFailsWith<VaultLockedException>("the keys must be wiped") { vault.sweepOrphans() }
    }

    /** Moves the clock, firing the timer as a phone that is awake would. */
    private fun advance(ms: Long) {
        val end = now + ms
        while (true) {
            val at = dueAt?.takeIf { it <= end } ?: break
            now = maxOf(now, at)
            due!!.invoke()
        }
        now = end
    }

    private fun finishWork() {
        val work = queued.toList()
        queued.clear()
        work.forEach { it() }
    }

    @Test
    fun leavingLocksAtOnceAndKeepsTheTimeUntilTheSweepIsDone() {
        val vault = open()
        driver.resigned()
        assertTrue(driver.manager.isUnlocked, "Control Centre or a call covers, it does not lock")
        assertEquals(listOf(Cover.INACTIVE), covers)
        driver.background()
        assertEquals(listOf(LockReason.BACKGROUND), locks)
        assertWiped(vault)
        assertEquals(1, held, "the sweep is still running")
        finishWork()
        assertEquals(0, held)
        driver.foreground()
        driver.active()
        assertEquals(listOf(Cover.INACTIVE, Cover.NONE), covers)
    }

    @Test
    fun leavingWhileLockedGivesTheTimeBackToo() {
        driver.background()
        finishWork()
        assertEquals(0, held)
        assertEquals(emptyList(), locks)
    }

    @Test
    fun aLateFinishNeverEndsTheNextStaysTime() {
        open()
        driver.background()
        driver.active()
        open()
        driver.beginGrace(GraceKind.SHARE_SHEET)
        driver.background()
        finishWork() // the first stay's
        assertEquals(1, held, "the second stay still needs its time")
        assertTrue(driver.manager.isUnlocked)
    }

    @Test
    fun theShareSheetGets60SecondsGoogle180AndApplesPurchase300() {
        for ((kind, limit) in listOf(
            GraceKind.SHARE_SHEET to 60_000L,
            GraceKind.OPEN_IN_APP to 60_000L,
            GraceKind.GOOGLE_ACCOUNT to 180_000L,
            GraceKind.PLAY_PURCHASE to 300_000L,
        )) {
            locks.clear()
            val vault = open()
            driver.beginGrace(kind)
            driver.background()
            advance(limit - 1)
            assertTrue(driver.manager.isUnlocked, "$kind before its limit")
            advance(1)
            assertEquals(listOf(LockReason.GRACE_ENDED), locks, "$kind at its limit")
            assertWiped(vault)
            driver.active()
        }
    }

    @Test
    fun theVaultLocksBeforeIosSuspendsTheAppWhateverTheGrace() {
        val vault = open()
        driver.beginGrace(GraceKind.PLAY_PURCHASE)
        driver.beginGrace(GraceKind.GOOGLE_ACCOUNT)
        driver.background()
        advance(25_000)
        ranOut!!.invoke()
        assertEquals(listOf(LockReason.GRACE_ENDED), locks)
        assertWiped(vault)
        assertEquals(0, held, "given back before the call returns, or iOS ends the app")
        assertNull(dueAt)
    }

    @Test
    fun noBackgroundTimeMeansNoGrace() {
        givesTime = false
        val vault = open()
        driver.beginGrace(GraceKind.SHARE_SHEET)
        driver.background()
        assertWiped(vault)
        assertEquals(1, locks.size)
    }

    @Test
    fun theTimeEndingAfterTheOwnerIsBackLocksNothing() {
        open()
        driver.beginGrace(GraceKind.SHARE_SHEET)
        driver.background()
        val late = ranOut!!
        driver.active()
        assertEquals(0, held)
        late()
        assertTrue(driver.manager.isUnlocked)
    }

    @Test
    fun pickersQuestionsTheOpenCameraAndThePhonesCameraGetNoGrace() {
        for (kind in listOf(GraceKind.PHOTO_PICKER, GraceKind.FILE_PICKER, GraceKind.CAMERA, GraceKind.PHONE_CAMERA_VIDEO)) {
            locks.clear()
            val vault = open()
            val token = driver.beginGrace(kind)
            driver.background()
            assertEquals(listOf(LockReason.BACKGROUND), locks, "$kind")
            assertWiped(vault)
            token.release()
            driver.active()
        }
    }

    @Test
    fun thePhoneBeingLockedEndsAGraceAtOnce() {
        val vault = open()
        driver.beginGrace(GraceKind.SHARE_SHEET)
        driver.background()
        driver.phoneLocking()
        assertEquals(listOf(LockReason.SCREEN_OFF), locks)
        assertWiped(vault)
    }

    @Test
    fun aRecordingIsSealedFirstThenTheVaultLocks() {
        val vault = open()
        val sealing = driver.beginGrace(GraceKind.CAMERA, sealsFirst = true)
        driver.background()
        driver.phoneLocking()
        assertTrue(driver.manager.isUnlocked, "sealing needs the keys")
        sealing.release()
        assertEquals(listOf(LockReason.SCREEN_OFF), locks)
        assertWiped(vault)
    }

    @Test
    fun aSealThatTakesTooLongLosesToTheSuspension() {
        val vault = open()
        driver.beginGrace(GraceKind.CAMERA, sealsFirst = true)
        driver.background()
        driver.phoneLocking()
        ranOut!!.invoke()
        assertWiped(vault)
        assertEquals(0, held)
    }

    @Test
    fun aGraceThatExpiredUnheardLocksBeforeTheCoverGoes() {
        open()
        driver.beginGrace(GraceKind.SHARE_SHEET)
        driver.background()
        now += 61_000 // the app was frozen: no timer fired
        covers.clear()
        driver.active() // even with no "entering the foreground" first
        assertFalse(driver.manager.isUnlocked)
        assertEquals(listOf(LockReason.GRACE_ENDED), locks)
        assertEquals(listOf(Cover.NONE), covers)
    }

    @Test
    fun recordingOrMirroringTheScreenKeepsTheCoverUp() {
        driver.captureChanged(true)
        assertTrue(driver.covered)
        driver.resigned()
        driver.active()
        assertTrue(driver.covered, "still recorded")
        driver.captureChanged(false)
        assertFalse(driver.covered)
        assertEquals(listOf(Cover.CAPTURED, Cover.NONE), covers)
    }

    @Test
    fun aCapturedCoverSaysWhyAndWinsOverInactive() {
        driver.captureChanged(true)
        assertEquals(Cover.CAPTURED, driver.cover)
        driver.resigned() // Control Centre while recording: still says why
        assertEquals(Cover.CAPTURED, driver.cover)
        driver.captureChanged(false) // recording stopped from Control Centre, which is still open
        assertEquals(Cover.INACTIVE, driver.cover)
        driver.active()
        assertEquals(Cover.NONE, driver.cover)
        assertEquals(listOf(Cover.CAPTURED, Cover.INACTIVE, Cover.NONE), covers)
        assertEquals("Hidden while the screen is recorded or shared.", Cover.CAPTURED.line)
        assertNull(Cover.INACTIVE.line, "no text, no logo")
        assertNull(Cover.NONE.line)
    }

    @Test
    fun theCoverIsUpBeforeTheAppIsFirstActive() {
        covers.clear()
        val fresh = newDriver()
        assertEquals(Cover.INACTIVE, fresh.cover, "the cover window is created with this, so it is up from the start")
        assertTrue(fresh.covered)
        assertEquals(emptyList(), covers, "the first value is read, not reported")
        fresh.captureChanged(true) // the app was opened during a recording: its first reading
        assertEquals(Cover.CAPTURED, fresh.cover)
        fresh.active()
        assertEquals(Cover.CAPTURED, fresh.cover, "still recorded")
        fresh.captureChanged(false)
        assertEquals(Cover.NONE, fresh.cover)
        assertEquals(listOf(Cover.CAPTURED, Cover.NONE), covers)
    }

    @Test
    fun theCoverGoesUpBeforeTheVaultLocksInTheBackground() {
        open()
        val seen = mutableListOf<List<Cover>>()
        // What onCover received by then, not driver.cover, which is set before onCover runs.
        driver.manager.addLockListener { seen += covers.toList() }
        driver.background()
        assertEquals(listOf(listOf(Cover.INACTIVE)), seen)
    }

    @Test
    fun idleLocksAfterTwoMinutesAndATouchMovesIt() {
        open()
        advance(100_000)
        driver.userInteraction()
        advance(119_999)
        assertTrue(driver.manager.isUnlocked)
        advance(1)
        assertEquals(listOf(LockReason.IDLE), locks)
    }

    @Test
    fun aVaultThatFinishesOpeningInTheBackgroundLocksAtOnce() {
        driver.background()
        assertWiped(open())
    }

    @Test
    fun plaintextFoldersGetTheStrictProtection() {
        assertEquals(FileProtection.COMPLETE, FileProtection.of("share"))
        assertEquals(FileProtection.COMPLETE, FileProtection.of("share/a/photo.jpg"))
        assertEquals(FileProtection.COMPLETE, FileProtection.of("capture/x"))
        assertEquals(FileProtection.COMPLETE_UNLESS_OPEN, FileProtection.of("rec/locked/x.mp4"))
        assertEquals(FileProtection.UNTIL_FIRST_UNLOCK, FileProtection.of("vault/files/x.blob"))
        assertEquals(FileProtection.UNTIL_FIRST_UNLOCK, FileProtection.of("restore/backup"))
    }
}
