package com.cairnlabs.core.smart.speech

/**
 * A decoder with no key and value cache (the iPhone's Core ML export, 2026-12-25): it takes a fixed [PLACES] tokens,
 * filled from the start and zero after the real ones, with the place of the last real one, and gives the scores at
 * that place only. It is causal, so the zeros after the last real token never change those scores.
 */
fun interface WhisperStep {
    /** The scores at place [last] of [tokens] ([PLACES] long), [Whisper.VOCAB] of them, written into [into] from [at]. */
    fun scores(tokens: IntArray, last: Int, into: FloatArray, at: Int)
}

/**
 * [WhisperWindow] over a [WhisperStep], so the shared greedy decoding ([WhisperGreedy]) runs unchanged on a model with no
 * cache: it keeps the window's tokens itself and asks the model once for every fed place, feeding the whole list each
 * time. Android's decoder keeps its cache and never uses this.
 *
 * The model has [PLACES] places: the start and all but the last of the [Whisper.MAX_TOKENS] tokens a window may write, so a
 * window's text ends where Android's does. A token fed past the last place gets a row where only the end scores, so the text
 * could only end there. [close] zero-fills the tokens and calls [onClose].
 */
class StatelessWhisperWindow(private val step: WhisperStep, private val onClose: () -> Unit = {}) : WhisperWindow {
    private val tokens = IntArray(PLACES)
    private var count = 0

    /** How many places hold a real token. */
    val placed: Int get() = count

    override fun feed(tokens: IntArray): FloatArray {
        val out = FloatArray(tokens.size * Whisper.VOCAB)
        for ((k, t) in tokens.withIndex()) {
            val at = k * Whisper.VOCAB
            if (count >= PLACES) {
                out.fill(NO_PLACE, at, at + Whisper.VOCAB)
                out[at + Whisper.END] = 0f
                continue
            }
            this.tokens[count++] = t
            step.scores(this.tokens, count - 1, out, at)
        }
        return out
    }

    override fun close() {
        tokens.fill(0)
        count = 0
        onClose()
    }

    companion object {
        /** The exported decoder's token places (tools/whisper_coreml_export.py, `N`). */
        const val PLACES = 224

        /** The score of every token but the end once the places are full: far under any real score, and finite. */
        const val NO_PLACE = -1e9f
    }
}
