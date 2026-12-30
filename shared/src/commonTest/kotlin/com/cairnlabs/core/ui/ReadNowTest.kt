package com.cairnlabs.core.ui

import com.cairnlabs.core.SmartPause
import com.cairnlabs.core.smart.ModelDownload
import com.cairnlabs.core.smart.ModelDownload.State
import com.cairnlabs.core.smart.SmartProgress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** When "Keep the screen on" may hold the screen and auto-lock (reviews 9.8 and F3, 2026-12-25). */
class ReadNowTest {
    private fun feature(progress: SmartProgress?, download: State? = State.READY) =
        FeatureProgress("Text in photos", progress, download = download?.let { ModelDownload(it) })

    private fun read(done: Int, total: Int, running: Boolean = false, failed: Int = 0, notHere: Int = 0, noModel: Boolean = false, notSaved: Boolean = false) =
        SmartProgress(1L, done, total, running, failed, notHere, noModel, notSaved)

    @Test
    fun itHoldsOnlyWhileTheLoopIsBusyOrAModelDownloads() {
        fun holds(reading: Boolean, vararg f: FeatureProgress) = ReadNow.holds(f.toList(), reading, null)
        assertTrue(holds(true, feature(read(1, 5, running = true))))
        assertTrue(holds(true, feature(null)), "a run is asked for or planned: no counts yet")
        assertTrue(holds(true, feature(read(5, 5)), feature(null)), "between two runs: the counts say ended")
        assertTrue(holds(false, feature(null, State.DOWNLOADING)))
        assertTrue(holds(false, feature(null, State.QUEUED)))
        assertTrue(holds(false, feature(read(5, 5)), feature(null, State.DOWNLOADING)), "one is enough")

        assertFalse(holds(true), "no feature is on")
        assertFalse(holds(false, feature(null, State.MISSING)), "a download that never started")
        assertFalse(holds(false, feature(null, State.FAILED)), "a download that failed")
        assertFalse(holds(false, feature(read(1, 5))), "ended early: results that could not be saved")
        assertFalse(holds(false, feature(read(0, 5, noModel = true))), "a model that would not load")
        assertFalse(holds(false, feature(read(3, 5, failed = 1, notHere = 1))), "nothing left to try")
        assertFalse(holds(false, feature(read(5, 5))))
    }

    @Test
    fun aPauseLetsGoAndTheEndOfItHoldsAgain() {
        val features = listOf(feature(read(1, 5, running = true)), feature(null, State.DOWNLOADING))
        for (pause in SmartPause.entries) assertFalse(ReadNow.holds(features, true, pause))
        assertTrue(ReadNow.holds(features, true, null))
    }

    @Test
    fun theSearchHintGoesWhenNothingIsLeftToTry() {
        assertEquals("388 of 400 photos ready", SmartText.ready(listOf(read(388, 400, running = true, failed = 4))))
        assertNull(SmartText.ready(listOf(read(388, 400, failed = 8, notHere = 4))))
    }
}
