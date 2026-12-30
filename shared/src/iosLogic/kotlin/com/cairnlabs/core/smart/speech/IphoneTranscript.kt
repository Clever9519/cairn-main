package com.cairnlabs.core.smart.speech

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.ui.PHRASE_COPY
import com.cairnlabs.core.ui.RecordingText
import com.cairnlabs.core.ui.SPEECH_NONE_TEXT
import com.cairnlabs.core.ui.SPEECH_NONE_TITLE
import com.cairnlabs.core.ui.SPEECH_OFF_ACTION
import com.cairnlabs.core.ui.SPEECH_OFF_TEXT
import com.cairnlabs.core.ui.SPEECH_OFF_TITLE
import com.cairnlabs.core.ui.SPEECH_WRITING_TEXT
import com.cairnlabs.core.ui.SPEECH_WRITING_TITLE
import com.cairnlabs.core.ui.TRANSCRIPT_FAILED
import com.cairnlabs.core.ui.TRANSCRIPT_LOADING
import com.cairnlabs.core.ui.TranscriptFollow
import com.cairnlabs.core.ui.recordingText
import com.cairnlabs.core.ui.transcriptNotice

/** One line that was said: its start ("1:05") and the words. */
class IphoneSpokenLine(val index: Int, val time: String, val text: String)

/** What stands where the lines would: a title (or none), a line, and a button (or none). */
class IphoneSpokenCard(val title: String?, val text: String, val action: String?)

/**
 * The spoken words beside the player, for the iPhone (Android ui/RecordingPage.kt): the lines with their times, which one
 * is being said at the player's position, where a tap plays from, copying, and every state there is nothing to show. The
 * words are held only while the page is open, and [close] (the page going, or a lock) lets go of them. Main thread.
 */
class IphoneTranscript(
    private val load: ((TranscriptShown?) -> Unit) -> Unit,
    private val copy: (String, (String?) -> Unit) -> Unit,
    private val speechOn: () -> Boolean,
    private val vaultOpen: () -> Boolean,
) {
    private var closed = false
    private var loading = false
    private val live: Boolean get() = !closed && vaultOpen()
    private val following = TranscriptFollow()

    private var shown by mutableStateOf<TranscriptShown?>(null)
    private var failed by mutableStateOf(false)

    /** What to say after a copy, or null. */
    var notice by mutableStateOf<String?>(null)
        private set

    fun dismissNotice() {
        notice = null
    }

    /** Reads the text again: when the page opens, and every 5 seconds while [waiting]. */
    fun reload() {
        if (!live || loading) return
        loading = true
        load { got ->
            loading = false
            if (live) {
                shown = got
                failed = got == null
            }
        }
    }

    /** Speech to text is on and this recording is still to be written down: it arrives on this page. */
    val waiting: Boolean get() = live && speechOn() && shown?.read != true && !failed

    private val now: RecordingText get() = recordingText(shown, failed, live && speechOn())

    private var madeFor: TranscriptShown? = null
    private var made: List<IphoneSpokenLine> = emptyList()

    /** Made once for each text read: the page asks many times a second. */
    val lines: List<IphoneSpokenLine>
        get() {
            val now = shown
            if (closed) return emptyList()
            if (now !== madeFor) {
                made = now?.lines.orEmpty().mapIndexed { i, l -> IphoneSpokenLine(i, transcriptTime(l.startMs), l.text) }
                madeFor = now
            }
            return made
        }

    /** Null while there are lines. */
    val card: IphoneSpokenCard?
        get() = when (now) {
            RecordingText.LINES -> null
            RecordingText.LOADING -> IphoneSpokenCard(null, TRANSCRIPT_LOADING, null)
            RecordingText.OFF -> IphoneSpokenCard(SPEECH_OFF_TITLE, SPEECH_OFF_TEXT, SPEECH_OFF_ACTION)
            RecordingText.WRITING -> IphoneSpokenCard(SPEECH_WRITING_TITLE, SPEECH_WRITING_TEXT, null)
            RecordingText.NO_SPEECH -> IphoneSpokenCard(SPEECH_NONE_TITLE, SPEECH_NONE_TEXT, null)
            RecordingText.FAILED -> IphoneSpokenCard(null, TRANSCRIPT_FAILED, null)
        }

    val copyWord: String get() = PHRASE_COPY

    /** The line being said at [positionMs] of the recording, or -1 before the first. */
    fun current(positionMs: Long): Int = if (closed) -1 else TranscriptPlace.current(shown?.lines.orEmpty(), positionMs) ?: -1

    /** A tap on line [index]: the list follows again, and the player goes there; -1: no such line. */
    fun playFrom(index: Int): Long {
        val at = TranscriptPlace.seekMs(shown?.lines.orEmpty(), index) ?: return -1
        following.asked()
        return at
    }

    /** Whether the list should follow the line being said: until a scroll by hand, again after a tap or play. */
    val follows: Boolean get() = following.following

    fun scrolledByHand() = following.scrolledByHand()

    fun played() = following.asked()

    fun copyLine(index: Int) {
        if (!live) return
        val line = shown?.lines?.getOrNull(index) ?: return
        put(line.text, cut = false)
    }

    fun copyAll() {
        if (!live) return
        val all = shown?.lines.orEmpty()
        if (all.isEmpty()) return
        val (text, cut) = TranscriptText.all(all)
        put(text, cut)
    }

    private fun put(text: String, cut: Boolean) {
        copy(text) { said -> if (!closed) notice = transcriptNotice(said, cut) }
    }

    /** Reads everything the page draws, for its watch. */
    fun watched(): Any? {
        shown; failed; notice; following.following
        return null
    }

    fun close() {
        closed = true
        made = emptyList()
        madeFor = null
        shown = null
        notice = null
    }
}
