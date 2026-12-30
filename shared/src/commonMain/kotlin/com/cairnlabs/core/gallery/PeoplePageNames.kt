package com.cairnlabs.core.gallery

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.v2.CorrectionResult
import com.cairnlabs.core.engine.v2.CorrectionUndo
import com.cairnlabs.core.engine.v2.Corrected
import com.cairnlabs.core.engine.v2.HiddenJoin
import com.cairnlabs.core.format.v2.SmartPeople
import com.cairnlabs.core.smart.face.PersonShown
import com.cairnlabs.core.ui.PeopleText

/**
 * Names given on the People page: the question before someone hidden is joined, the message after with its Undo, and what went
 * wrong. In memory only, for one open vault; leaving the page or locking drops it. Every call answers on the main thread.
 */
internal class PeoplePageNames(
    private val rename: (PersonShown, String, (Corrected) -> Unit) -> Unit,
    private val agree: (HiddenJoin, (Corrected) -> Unit) -> Unit,
    private val takeBack: (CorrectionUndo, (Boolean) -> Unit) -> Unit,
    private val peopleKept: () -> Int,
    /** The people are to be worked out again. */
    private val changed: () -> Unit,
) {
    /** Nothing is changed while this is asked, and never without its yes. */
    var asking by mutableStateOf<HiddenAsk?>(null)
        private set
    var notice by mutableStateOf<CorrectionNotice?>(null)
        private set
    var problem by mutableStateOf<String?>(null)

    fun name(person: PersonShown, name: String) {
        val clean = name.trim().take(SmartPeople.MAX_NAME).trim()
        if (clean.isEmpty() || clean == person.name) return
        save(person, clean) { rename(person, clean, it) }
    }

    private fun save(person: PersonShown, name: String, call: ((Corrected) -> Unit) -> Unit) {
        asking = null
        notice = null
        problem = null
        call { out ->
            val ask = out.ask
            when {
                ask != null -> asking = HiddenAsk(ask.question) { save(person, name) { agree(ask, it) } }
                out.result == CorrectionResult.SAVED -> {
                    if (out.undo != null) notice = CorrectionNotice(CorrectionText.named(person, name, out), out.undo)
                    changed()
                }
                out.result == CorrectionResult.FULL -> problem = PeopleText.notSaved(peopleKept())
                else -> problem = PeopleText.NOT_SAVED
            }
        }
    }

    fun agree() {
        val ask = asking ?: return
        asking = null
        ask.agree()
    }

    /** Cancel, or Back: nothing is changed. */
    fun cancel() {
        asking = null
    }

    fun undo() {
        val undo = notice?.undo ?: return
        notice = null
        takeBack(undo) { ok -> if (ok) changed() else problem = CorrectionText.NOT_UNDONE }
    }

    /** The message has been seen, or another change ends it. */
    fun end() {
        notice = null
    }
}
