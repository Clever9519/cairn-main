package com.cairnlabs.core.backup.auto

import kotlin.test.Test
import kotlin.test.assertEquals

/** P10.7 review: how a run's outcome becomes the job's answer to WorkManager. */
class WorkResultTest {

    @Test
    fun aStoppedRunIsTriedAgain() {
        assertEquals(WorkAnswer.RETRY, workResultFor(RunOutcome.STOPPED, startedFromApp = false))
        assertEquals(WorkAnswer.RETRY, workResultFor(RunOutcome.STOPPED, startedFromApp = true))
    }

    @Test
    fun aBusyBackUpNowIsTriedAgainButAPeriodicOneIsNot() {
        assertEquals(WorkAnswer.RETRY, workResultFor(RunOutcome.BUSY, startedFromApp = true))
        assertEquals(WorkAnswer.SUCCESS, workResultFor(RunOutcome.BUSY, startedFromApp = false))
    }

    /** P35.26: never a retry, which WorkManager counts: five of those and the photos would wait for the next lock. */
    @Test
    fun anOpenVaultUsesUpNoTry() {
        for (tries in listOf(true, false)) {
            assertEquals(WorkAnswer.LOOK_AGAIN, workResultFor(RunOutcome.VAULT_OPEN, startedFromApp = true, triesLeft = tries, afterChanges = true))
            assertEquals(WorkAnswer.SUCCESS, workResultFor(RunOutcome.VAULT_OPEN, startedFromApp = tries))
        }
    }

    @Test
    fun everyOtherEndIsASuccess() {
        for (outcome in listOf(RunOutcome.NOTHING, RunOutcome.DONE, RunOutcome.FAILED)) {
            assertEquals(WorkAnswer.SUCCESS, workResultFor(outcome, startedFromApp = false), "$outcome periodic")
            assertEquals(WorkAnswer.SUCCESS, workResultFor(outcome, startedFromApp = true), "$outcome now")
        }
    }
}
