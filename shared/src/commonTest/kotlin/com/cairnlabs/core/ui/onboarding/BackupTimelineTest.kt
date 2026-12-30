package com.cairnlabs.core.ui.onboarding

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BackupTimelineTest {
    @Test
    fun itPlaysOnceToTheFinishedPicture() {
        val t = BackupTimeline.END
        // "Everything's back" is up by 4.4 s; the cat's pop and blink follow to 5.48 s.
        assertEquals(4.4f, BackupTimeline.done.end, 0.001f)
        assertTrue(t >= 5.48f)
        for (line in BackupTimeline.captions + BackupTimeline.words + BackupTimeline.pictures) assertEquals(1f, line.at(t))
        assertEquals(1f, BackupTimeline.tick.at(t), 0.001f)
        assertEquals(360f, BackupTimeline.spin.at(t))
        assertEquals(0f, BackupTimeline.catHead.at(t), 0.001f)
        assertTrue(BackupTimeline.catShown(t) && !BackupTimeline.catShut(t))
    }
}
