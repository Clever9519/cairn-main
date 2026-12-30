package com.cairnlabs.core.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.smart.text.PhotoTextLine
import com.cairnlabs.core.ui.PDF_TEXT_COPIED_PART
import com.cairnlabs.core.ui.photoCopyAll

/**
 * One line of the text in a photo: where it is, as four corners (clockwise, x and y in turn) in fractions of the
 * upright picture, and its words.
 */
class IosPhotoLine internal constructor(val index: Int, val text: String, val corners: List<Double>)

/**
 * The "Text" view of one photo (Android's `PhotoTextScreen`): the words Android read in it, a tap copies a line,
 * "Copy all" copies them all. Copying goes only through [copy], the host's (this phone's pasteboard, for two minutes).
 * The words live here only while the view is open: [close] lets go of them, and a lock calls it. Main thread.
 */
class IosPhotoText internal constructor(
    load: (onDone: (List<PhotoTextLine>?) -> Unit) -> Unit,
    private val copy: (String, (String?) -> Unit) -> Unit,
    addLockListener: (() -> Unit) -> () -> Unit,
) {
    private var closed = false
    private var release: (() -> Unit)? = null
    private var read by mutableStateOf<List<IosPhotoLine>?>(null)
    private var held: List<PhotoTextLine> = emptyList()

    /** No words could be read: say [failedText] instead of opening the view. */
    var failed by mutableStateOf(false)
        private set

    /** What to say after a copy, or null. */
    var notice by mutableStateOf<String?>(null)
        private set

    /** The line copied last, marked; -1 for none. */
    var copied by mutableStateOf(-1)
        private set

    init {
        release = addLockListener { close() }
        load { out ->
            if (closed) return@load
            if (out.isNullOrEmpty()) {
                failed = true
            } else {
                held = out
                read = out.mapIndexed { i, l -> IosPhotoLine(i, l.text, l.corners.map { it / 65535.0 }) }
            }
        }
    }

    fun watched(): Any? {
        read
        failed
        notice
        copied
        return null
    }

    val loading: Boolean get() = !closed && !failed && read == null
    val lines: List<IosPhotoLine> get() = read.orEmpty()

    val title: String get() = com.cairnlabs.core.ui.PDF_TEXT_TITLE
    val button: String get() = com.cairnlabs.core.ui.TEXT_BUTTON
    val allName: String get() = com.cairnlabs.core.ui.iphoneCase(com.cairnlabs.core.ui.PDF_TEXT_COPY_ALL)
    val failedText: String get() = com.cairnlabs.core.COPY_TEXT_FAILED

    fun tapLine(index: Int) {
        val line = held.getOrNull(index) ?: return
        copied = index
        copy(line.text) { say(it, false) }
    }

    fun tapAll() {
        if (held.isEmpty()) return
        val all = photoCopyAll(held)
        copy(all.text) { say(it, all.cut) }
    }

    fun dismissNotice() {
        notice = null
    }

    private fun say(said: String?, cut: Boolean) {
        if (closed) return
        notice = when {
            said == com.cairnlabs.core.COPY_PDF_TEXT_FAILED -> com.cairnlabs.core.COPY_TEXT_FAILED
            cut -> PDF_TEXT_COPIED_PART
            else -> said
        }
    }

    fun close() {
        if (closed) return
        closed = true
        release?.invoke()
        release = null
        held = emptyList()
        read = null
        notice = null
        copied = -1
    }
}
