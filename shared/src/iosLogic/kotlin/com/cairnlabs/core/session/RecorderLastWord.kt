package com.cairnlabs.core.session

import com.cairnlabs.core.audio.RecorderProblem
import com.cairnlabs.core.ui.recorderProblemText

/**
 * What the sound recorder has to say when its page can't: the page closes as soon as a recording is saved, so why it stopped
 * by itself (a call, a phone that is almost full) is said after it, once. Main thread.
 */
internal class RecorderLastWord(private val say: (String) -> Unit) {
    private var closed = false
    private var said = false

    /** A recording was saved; [problem]: why it had ended. */
    fun saved(problem: RecorderProblem?) = tell(problem)

    fun closed(problem: RecorderProblem?) {
        closed = true
        tell(problem)
    }

    private fun tell(problem: RecorderProblem?) {
        if (!closed || said || problem?.kept != true) return
        said = true
        say(recorderProblemText(problem))
    }
}
