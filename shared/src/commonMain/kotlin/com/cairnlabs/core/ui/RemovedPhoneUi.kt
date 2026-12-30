package com.cairnlabs.core.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.backup.auto.AnswerLook
import com.cairnlabs.core.backup.auto.AutoBackupModel
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.emberUi
import kotlin.time.TimeSource

/*
 * Step 4, §26.7: a phone that the owner removed backs up on the Google account that this one uses now. The question about it, the backup that is paused until the answer,
 * and the delete that is refused till then. Words approved by Owner (docs/design/plan-home-smart-cloud: HANDOFF_FINAL.md 3.15, HANDOFF_ADDITIONS.md C and D). The new
 * look only. All of it reads [AutoBackupModel], which says nothing in an area whose backup this is not, so a decoy never shows any of it.
 */

/** Google Drive backup is paused until the owner's answer. [folder]: a folder backup is on as well, and works, so it goes on. [look]: what the last tap on Answer came to. */
internal data class Paused(val folder: Boolean, val look: AnswerLook? = null)

internal fun pausedOf(model: AutoBackupModel): Paused? = if (model.paused) Paused(model.folderGoesOn, model.answerLook) else null

internal object RemovedPhoneWords {
    const val TITLE = "A phone you removed backs up here"
    const val SHARE = "Share this backup with it"
    const val SHARE_DETAIL = "Both phones show the same photos. A delete on one deletes on both."
    const val KEEP = "Keep it removed"
    const val KEEP_DETAIL = "It stops backing up. Nothing on it is deleted. Its photos that aren't on your other phones yet won't show there."

    fun line(name: String?): String = "You removed ${name ?: "a phone"} from your other backup. It uses this Google account."

    /** As everywhere in the app; the question stays. */
    const val NOT_SAVED = "That could not be saved. Try again."

    const val ANSWER = "Answer"
    const val CHECKING = "Checking…"
    const val NEEDS_ANSWER = "It needs your answer below."
    const val ROW = "Paused until you answer"
    const val MENU_ROW = "Paused"

    fun title(p: Paused): String = if (p.folder) "Google Drive backup is paused" else "Backup is paused"

    fun line(p: Paused): String =
        if (p.folder) "Nothing is deleted. New photos still go to your folder, and to Google Drive after you answer."
        else "Nothing is deleted. New photos stay on this phone and back up after you answer."

    /** On the Backup page, whose title is that of the question. */
    fun pageLine(p: Paused): String = "Google Drive backup is paused. ${line(p)}"

    fun button(p: Paused): String = if (p.look == AnswerLook.CHECKING) CHECKING else ANSWER

    fun look(p: Paused): String? = when (p.look) {
        AnswerLook.NO_INTERNET -> "No internet. Connect, then tap Answer again."
        AnswerLook.NOT_ANSWERING -> "Google Drive isn't answering. Tap Answer again later."
        AnswerLook.CHECKING, null -> null
    }

    const val REFUSED = "This backup can't be deleted yet"
    const val REFUSED_LINE = "A phone you removed backs up here too. Deleting this backup would delete its photos from Google Drive."
    const val ANSWER_FIRST = "Answer first"
    const val ANSWER_FIRST_DETAIL = "Share this backup with it, or keep it removed."
    const val WITHOUT = "Turn off without deleting"
    const val WITHOUT_DETAIL = "The backup stays on Google Drive."
}

/** The card on the Backup page (no cross) and on Photos ([onClose]: until the next unlock). */
@Composable
internal fun PausedCard(paused: Paused, title: String, line: String, onAnswer: () -> Unit, modifier: Modifier = Modifier, onClose: (() -> Unit)? = null) {
    NoticeCard(
        title,
        modifier = modifier,
        tone = Tone.WARN,
        detail = line,
        onDismiss = onClose,
        action = {
            Column {
                RemovedPhoneWords.look(paused)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = toneTile(Tone.WARN).second, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
                VaultTextButton(onClick = onAnswer, enabled = paused.look != AnswerLook.CHECKING) { Text(RemovedPhoneWords.button(paused)) }
            }
        },
    )
}

/** The card on Photos, set by the app around the gallery; null for none, also once closed. While [paused] no other card about Google Drive or a backup that is due shows. */
internal class PausedOnPhotos(val paused: Boolean = false, val card: (@Composable (Modifier) -> Unit)? = null)

internal val LocalPausedOnPhotos = compositionLocalOf { PausedOnPhotos() }

internal fun pausedOnPhotos(paused: Paused?, closed: Boolean, onAnswer: () -> Unit, onClose: () -> Unit): PausedOnPhotos = when {
    paused == null -> PausedOnPhotos()
    closed -> PausedOnPhotos(paused = true)
    else -> PausedOnPhotos(paused = true) { place -> PausedCard(paused, RemovedPhoneWords.title(paused), RemovedPhoneWords.line(paused), onAnswer, place, onClose) }
}

/** The question can come by itself, under a finger that was on its way to something else: taps in its first moment do nothing. */
internal const val QUESTION_SETTLES_MS = 600L

/**
 * What waits for the owner about a removed phone: the refused delete, else the question. [mayAsk]: nothing is open that the question would come over by itself. Back, a tap
 * beside it and Cancel answer nothing.
 */
@Composable
internal fun RemovedPhoneAsks(model: AutoBackupModel, mayAsk: Boolean) {
    if (!emberUi()) return
    if (model.deleteWaits) {
        VaultSheet(onDismiss = model::leaveDeleteWaits, title = RemovedPhoneWords.REFUSED) {
            SheetLine(RemovedPhoneWords.REFUSED_LINE)
            SheetChoice(RemovedPhoneWords.ANSWER_FIRST, RemovedPhoneWords.ANSWER_FIRST_DETAIL, onClick = model::answerFirst)
            SheetChoice(RemovedPhoneWords.WITHOUT, RemovedPhoneWords.WITHOUT_DETAIL, onClick = model::turnOffWithoutDeleting)
            QuietAction("Cancel", model::leaveDeleteWaits, Modifier.fillMaxWidth())
        }
        return
    }
    val asked = model.removedPhone ?: return
    if (!mayAsk) return
    val since = remember(asked.phone) { TimeSource.Monotonic.markNow() }
    fun settled(): Boolean = since.elapsedNow().inWholeMilliseconds >= QUESTION_SETTLES_MS
    fun tap(then: () -> Unit): () -> Unit = { if (settled()) then() }
    val free = !model.busy
    // Swept away while an answer is being saved, or in its first moment, the sheet comes back: that is no answer, and Cancel does not count then ([AutoBackupModel.leaveRemoved]).
    var round by remember { mutableIntStateOf(0) }
    key(round) { VaultSheet(onDismiss = { if (free && settled()) model.leaveRemoved() else round++ }, title = RemovedPhoneWords.TITLE) {
        SheetLine(RemovedPhoneWords.line(asked.name))
        SheetChoice(RemovedPhoneWords.SHARE, RemovedPhoneWords.SHARE_DETAIL, enabled = free, onClick = tap { model.shareWithRemoved(asked.phone) })
        SheetChoice(RemovedPhoneWords.KEEP, RemovedPhoneWords.KEEP_DETAIL, enabled = free, onClick = tap { model.keepRemoved(asked.phone) })
        if (model.answerFailed) {
            Text(
                RemovedPhoneWords.NOT_SAVED, style = Ember.type.meta, color = Ember.colors.danger,
                modifier = Modifier.padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        QuietAction("Cancel", tap(model::leaveRemoved), Modifier.fillMaxWidth(), enabled = free)
    } }
}
