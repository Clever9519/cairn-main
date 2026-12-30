package com.cairnlabs.core.smart.speech

import com.cairnlabs.core.COPY_PDF_TEXT_FAILED
import com.cairnlabs.core.ui.TRANSCRIPT_COPIED_PART
import com.cairnlabs.core.ui.TRANSCRIPT_COPY_FAILED
import com.cairnlabs.core.ui.transcriptNotice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A failed copy from a recording says so, not "from this PDF". */
class TranscriptNoticeTest {
    @Test
    fun aRecordingSaysItsOwnLine() {
        assertEquals(TRANSCRIPT_COPY_FAILED, transcriptNotice(COPY_PDF_TEXT_FAILED, cut = true))
        assertEquals(TRANSCRIPT_COPY_FAILED, transcriptNotice(COPY_PDF_TEXT_FAILED, cut = false))
        assertEquals(TRANSCRIPT_COPIED_PART, transcriptNotice(null, cut = true))
        assertNull(transcriptNotice(null, cut = false))
    }
}
