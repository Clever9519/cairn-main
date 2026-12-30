package com.cairnlabs.core.ui

import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.smart.speech.TranscriptShown

/*
 * What a recording's page needs to show what was said (docs/SMART_SCREENS_SPEC.md, "Text you can read and copy"),
 * and what it says when there is nothing to show.
 */

internal const val TRANSCRIPT_LOADING = "Getting the text…"
internal const val TRANSCRIPT_FAILED = "The text of this recording could not be read."
internal const val TRANSCRIPT_COPIED_PART = "Copied the first part of the text. It was too long to copy all of it."
internal const val TRANSCRIPT_COPY_FAILED = "No text could be copied from this recording."

internal const val SPEECH_OFF_TITLE = "See what was said"
internal const val SPEECH_OFF_TEXT = "Turn on $SPEECH_TITLE to read along and copy."
internal const val SPEECH_OFF_ACTION = "Turn on"
internal const val SPEECH_WRITING_TITLE = "Writing down what was said"
internal const val SPEECH_WRITING_TEXT = "This can take a few minutes."
internal const val SPEECH_NONE_TITLE = "No speech found"
internal const val SPEECH_NONE_TEXT = "$SPEECH_TITLE understands English only."

/** What a recording's page needs to show its text; null where this build has no speech model. */
class TranscriptActions(
    /** Reads [ItemV2]'s text; answers on the main thread, null when it could not. */
    val load: (ItemV2, (TranscriptShown?) -> Unit) -> Unit,
    /** Puts text on the sensitive clipboard; answers with what to say, or null when the phone shows its own. */
    val copy: (String, (String?) -> Unit) -> Unit,
    /** Speech to text is on in this area. */
    val speechOn: Boolean,
)

/** What stands between a recording's title and its player. */
internal enum class RecordingText { LOADING, LINES, OFF, WRITING, NO_SPEECH, FAILED }

/** Saved lines are shown even while speech to text is off: it keeps what it has read. */
internal fun recordingText(shown: TranscriptShown?, failed: Boolean, speechOn: Boolean): RecordingText = when {
    failed -> RecordingText.FAILED
    shown == null -> RecordingText.LOADING
    shown.lines.isNotEmpty() -> RecordingText.LINES
    shown.read -> RecordingText.NO_SPEECH
    !speechOn -> RecordingText.OFF
    else -> RecordingText.WRITING
}

/** What copying a recording's text says: the host's failure line names a PDF, so a recording gets its own. */
internal fun transcriptNotice(said: String?, cut: Boolean): String? = when {
    said == com.cairnlabs.core.COPY_PDF_TEXT_FAILED -> TRANSCRIPT_COPY_FAILED
    cut -> TRANSCRIPT_COPIED_PART
    else -> said
}
