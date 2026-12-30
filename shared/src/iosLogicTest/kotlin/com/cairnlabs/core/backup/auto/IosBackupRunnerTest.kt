package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P33.14a: when the folder backup runs on iPhone, with the queues, iOS's time and the copying in the test's hands. */
class IosBackupRunnerTest {

    private val day = 86_400_000L
    private var now = 1_000L * day
    private val states = AutoBackupStateStore(MemoryFileSystem())
    private var head: Long? = 3L

    private val queue = ArrayDeque<() -> Unit>()
    private val waits = mutableListOf<() -> Unit>()
    private val plans = mutableListOf<Long?>()
    private val ranOut = mutableListOf<() -> Unit>()
    private var given = 0
    private var back = 0
    private var hasTime = true
    private var interrupts = 0
    private var copies = 0
    private var during: (stop: () -> Boolean) -> RunOutcome = { RunOutcome.DONE }

    private val runner = IosBackupRunner(
        states = states,
        headHere = { head },
        copy = { stop -> copies++; during(stop) },
        interrupt = { interrupts++ },
        queue = { queue.addLast(it) },
        post = { it() },
        later = { _, block -> waits += block },
        backgroundTime = { end ->
            if (hasTime) {
                given++
                ranOut += end
                { back++ }
            } else {
                null
            }
        },
        plan = { plans += it },
        clock = { now },
    )

    private fun run() {
        while (queue.isNotEmpty()) queue.removeFirst()()
    }

    private fun state(
        interval: BackupInterval = BackupInterval.AFTER_CHANGES, there: Long = 3, success: Long = now, problem: Problem? = null,
    ) = AutoBackupState(interval, FolderDestinationState("mark", "Backups", headGenerationThere = there, lastSuccessAt = success, lastProblem = problem))

    // ---- What is due ----

    @Test
    fun afterChangesIsDueWhenTheFolderIsBehindAndOnceADay() {
        assertTrue(folderRunDue(state(there = 2), 3, now))
        assertFalse(folderRunDue(state(), 3, now + day - 1))
        assertTrue(folderRunDue(state(), 3, now + day))
    }

    @Test
    fun theOthersGoByTheLastSuccess() {
        assertFalse(folderRunDue(state(BackupInterval.DAILY, there = 1), 3, now + day - 1), "behind, but the day is not over")
        assertTrue(folderRunDue(state(BackupInterval.DAILY), 3, now + day))
        assertFalse(folderRunDue(state(BackupInterval.WEEKLY), 3, now + 6 * day))
        assertTrue(folderRunDue(state(BackupInterval.WEEKLY), 3, now + 7 * day))
        assertTrue(folderRunDue(state(BackupInterval.WEEKLY, success = 0), 3, now), "never backed up")
        assertTrue(folderRunDue(state(BackupInterval.WEEKLY, success = now + 400 * day), 3, now), "the clock was set back")
    }

    @Test
    fun nothingIsDueAtNeverWithNoFolderOrWithNoSet() {
        assertFalse(folderRunDue(state(BackupInterval.NEVER, there = 0, success = 0), 3, now))
        assertFalse(folderRunDue(AutoBackupState(BackupInterval.DAILY), 3, now))
        assertFalse(folderRunDue(state(there = 0, success = 0), null, now))
        assertNull(nextFolderRunAt(state(BackupInterval.NEVER), 3, now))
        assertNull(nextFolderRunAt(AutoBackupState(), 3, now))
        assertNull(nextFolderRunAt(state(), null, now))
    }

    @Test
    fun iphoneIsAskedForTheNextTimeThatFits() {
        assertEquals(now + 7 * day, nextFolderRunAt(state(BackupInterval.WEEKLY), 3, now))
        assertEquals(now + 15 * 60_000L, nextFolderRunAt(state(there = 1), 3, now))
        assertEquals(now + 60 * 60_000L, nextFolderRunAt(state(there = 1, problem = Problem.UNREACHABLE), 3, now))
    }

    // ---- Running ----

    @Test
    fun aLockCopiesWhatIsDueAndGivesTheTimeBack() {
        states.write(state(there = 2))
        runner.ifDue()
        assertEquals(1, given, "asked for before anything else")
        assertEquals(NowJob.WAITING, runner.nowJob())
        during = {
            assertEquals(NowJob.RUNNING, runner.nowJob())
            states.write(state(there = 3))
            RunOutcome.DONE
        }
        run()
        assertEquals(1, copies)
        assertEquals(1, back)
        assertEquals(NowJob.NONE, runner.nowJob())
        assertEquals(now + day, plans.last())
    }

    @Test
    fun nothingDueCopiesNothingButAsksIphoneForTheNextTime() {
        states.write(state(BackupInterval.WEEKLY))
        runner.ifDue()
        run()
        assertEquals(0, copies)
        assertEquals(1, back)
        assertEquals(now + 7 * day, plans.last())
    }

    @Test
    fun backUpNowRunsAlsoAtNever() {
        states.write(state(BackupInterval.NEVER))
        runner.now()
        run()
        assertEquals(1, copies)
        assertNull(plans.last())
    }

    @Test
    fun timeRunningOutStopsTheRunAndItGoesOnNextTime() {
        states.write(state(BackupInterval.NEVER, there = 1))
        during = { stop ->
            ranOut.last()()
            assertTrue(stop(), "asked to stop, in the middle of it")
            RunOutcome.STOPPED
        }
        runner.now()
        run()
        assertEquals(1, interrupts, "one waiting for a cloud folder comes back too")
        assertEquals(1, back)
        waits.single()()
        assertEquals(1, back, "given back once")

        during = { RunOutcome.DONE }
        runner.ifDue() // the next open: what the owner asked for goes on, although the interval is Never
        run()
        assertEquals(2, copies)
        runner.ifDue()
        run()
        assertEquals(2, copies, "done now")
    }

    @Test
    fun aRunThatDoesNotLetGoIsNotWaitedFor() {
        states.write(state(there = 1))
        runner.ifDue()
        ranOut.last()()
        assertEquals(0, back)
        waits.single()()
        assertEquals(1, back, "the time goes back before iOS ends the app")
        run()
        assertEquals(0, copies, "stopped before it began")
        assertEquals(1, back)
    }

    @Test
    fun withNoTimeOnlyWhatTheOwnerAskedForRuns() {
        hasTime = false
        states.write(state(there = 1))
        runner.ifDue()
        run()
        assertEquals(0, copies)
        assertNotNull(plans.last(), "iPhone is asked instead")
        runner.now()
        run()
        assertEquals(1, copies)
    }

    @Test
    fun askedAgainMeanwhileItRunsOnceMore() {
        states.write(state(there = 1))
        during = {
            if (copies == 1) {
                runner.ifDue()
                runner.ifDue()
                assertEquals(1, copies, "never two at a time")
            }
            RunOutcome.DONE
        }
        runner.ifDue()
        run()
        assertEquals(2, copies)
        assertEquals(given, back)
    }

    /** The owner comes back while the copy from their lock is still under way: it stops for a moment, and goes on by itself. */
    @Test
    fun aRunThatMadeWayForTheOwnersOwnVaultIsFollowedByAnother() {
        states.write(state(there = 1))
        during = { stop ->
            if (copies == 1) {
                runner.vaultOpened()
                assertTrue(stop())
                runner.ifDue()
                RunOutcome.STOPPED
            } else {
                assertFalse(stop())
                RunOutcome.DONE
            }
        }
        runner.ifDue()
        run()
        assertEquals(2, copies)
        assertEquals(given, back)
    }

    @Test
    fun turningItOffStopsTheRunAndTheRequest() {
        states.write(state(there = 1))
        during = { stop ->
            runner.now()
            runner.cancel()
            assertTrue(stop())
            RunOutcome.STOPPED
        }
        runner.now()
        run()
        states.write(AutoBackupState())
        run()
        assertEquals(1, copies, "nothing of it goes on")
        assertTrue(null in plans)
        runner.ifDue()
        run()
        assertEquals(1, copies)
        assertNull(plans.last())
    }

    // ---- iPhone's own background time ----

    @Test
    fun iphonesTimeRunsWhatIsDueAndIsAnsweredOnce() {
        states.write(state(there = 1))
        val answers = mutableListOf<Boolean>()
        val expired = runner.inBackground { answers += it }
        run()
        assertEquals(1, copies)
        assertEquals(0, given, "it has iPhone's time, which is longer")
        assertEquals(listOf(true), answers)
        expired()
        assertEquals(listOf(true), answers)
    }

    @Test
    fun iphonesTimeEndingStopsTheRun() {
        states.write(state(there = 1))
        val answers = mutableListOf<Boolean>()
        lateinit var expired: () -> Unit
        during = { stop ->
            expired()
            assertTrue(stop())
            RunOutcome.STOPPED
        }
        expired = runner.inBackground { answers += it }
        run()
        assertEquals(listOf(false), answers)
        assertEquals(now + 15 * 60_000L, plans.last(), "asked for again")
    }

    @Test
    fun iphoneIsAskedForTheNextTimeBeforeItIsAnswered() {
        states.write(state(there = 1))
        var askedBy = -1
        runner.inBackground { askedBy = plans.size }
        queue.removeFirst()()
        assertEquals(listOf<Long?>(now + 15 * 60_000L), plans, "before the copy even begins")
        run()
        assertEquals(2, askedBy, "and again with what is left, before the time is given back")
    }

    @Test
    fun anotherFolderChosenRightAfterTurningOffIsCopiedTo() {
        states.write(state(there = 1))
        during = {
            if (copies == 1) {
                runner.cancel()
                runner.now()
                RunOutcome.STOPPED
            } else {
                RunOutcome.DONE
            }
        }
        runner.ifDue()
        run()
        assertEquals(2, copies)
        assertEquals(given, back)
    }

    @Test
    fun iphonesTimeGoesOnWithARunThatRanOut() {
        states.write(state(there = 1))
        val answers = mutableListOf<Boolean>()
        during = { stop ->
            if (copies == 1) {
                ranOut.last()()
                runner.inBackground { answers += it }
                RunOutcome.STOPPED
            } else {
                assertFalse(stop())
                RunOutcome.DONE
            }
        }
        runner.ifDue()
        run()
        assertEquals(2, copies)
        assertEquals(listOf(true), answers)
    }

    @Test
    fun aStateThatCannotBeReadChangesNoRequest() {
        val damaged = MemoryFileSystem().also {
            it.createDirectories("backupset")
            it.writeDurably("backupset/state", byteArrayOf(9, 9, 9))
        }
        val asked = mutableListOf<Long?>()
        IosBackupRunner(
            AutoBackupStateStore(damaged), { null }, { RunOutcome.DONE }, {}, { it() }, { it() }, { _, _ -> }, { null }, { asked += it }, { now },
        ).planNext()
        assertTrue(asked.isEmpty())
    }
}
