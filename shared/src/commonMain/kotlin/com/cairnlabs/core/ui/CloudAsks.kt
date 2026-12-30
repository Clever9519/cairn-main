package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.backup.auto.CloudQuestion
import com.cairnlabs.core.backup.auto.grouped
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.emberClickable
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.unlock.SecretGate
import com.cairnlabs.core.unlock.UnlockKind

/*
 * docs/PLAN_CLOUD_3.md, 3.15: the question before files that are only on Google Drive are let go of, and the pattern or
 * PIN before a backup is deleted there. These sentences keep their full meaning: someone could lose photos here. The new
 * look only.
 */

/** What an answer does: [com.cairnlabs.core.backup.auto.AutoBackupModel.downloadFirst] or `goOnWithout`, or the storage page. */
internal enum class CloudAnswer { DOWNLOAD_FIRST, GO_ON, SEE_STORAGE }

internal data class CloudChoice(val label: String, val answer: CloudAnswer, val detail: String? = null, val danger: Boolean = false, val enabled: Boolean = true)

/** A question as it is shown; Cancel stands under [choices] in every one. */
internal data class CloudAsk(val title: String, val line: String, val choices: List<CloudChoice>)

private const val FIRST = "Download them first"
private const val STORAGE = "See storage"

/** [room]: what this phone has room for, in bytes; only said where the files do not fit. */
internal fun cloudAsk(question: CloudQuestion, room: Long): CloudAsk {
    val n = question.items
    val items = if (n == 1) "1 item is" else "${grouped(n)} items are"
    val size = CloudText.size(question.bytes, up = true)
    fun first(detail: String) =
        if (question.fits) CloudChoice(FIRST, CloudAnswer.DOWNLOAD_FIRST, "$size. $detail")
        else CloudChoice(FIRST, CloudAnswer.DOWNLOAD_FIRST, "Needs $size. This phone has room for ${CloudText.size(room)}.", enabled = false)
    val storage = listOfNotNull(CloudChoice(STORAGE, CloudAnswer.SEE_STORAGE).takeIf { !question.fits })
    return when (question) {
        is CloudQuestion.TurningOff -> CloudAsk(
            "$items only in the encrypted cloud",
            "With backup off, you can't open them. They stay on Google Drive and open again once backup is back on.",
            listOf(first("Then turn backup off."), CloudChoice("Turn off anyway", CloudAnswer.GO_ON, "Nothing is deleted.")) + storage,
        )
        is CloudQuestion.Deleting -> CloudAsk(
            "$items only in the encrypted cloud",
            "Deleting the backup would lose them for good. " +
                if (question.fits) "Download them first." else "They don't fit on this phone, so the backup can't be deleted yet.",
            listOf(first("Then delete the backup.")) + storage,
        )
        is CloudQuestion.OtherAccount -> if (question.rejoins) {
            CloudAsk(
                "$items only in your old backup",
                "This phone was removed from that backup. Other phones can delete them for good.",
                listOf(
                    first("Backup turns on, then they download."),
                    CloudChoice("Turn on without them", CloudAnswer.GO_ON, "You may lose them.", danger = true),
                ) + storage,
            )
        } else {
            CloudAsk(
                "$items only in your other Google account",
                "They are in ${question.old}. The new account doesn't have them.",
                listOf(
                    first("You sign in to ${question.old} again, then switch."),
                    CloudChoice("Switch anyway", CloudAnswer.GO_ON, "You can't open them from the new account, and other phones there can delete them for good.", danger = true),
                ) + storage,
            )
        }
    }
}

@Composable
internal fun CloudQuestionSheet(ask: CloudAsk, onAnswer: (CloudAnswer) -> Unit, onCancel: () -> Unit) {
    if (!emberUi()) return
    VaultSheet(onDismiss = onCancel, title = ask.title) {
        SheetLine(ask.line)
        for (choice in ask.choices) {
            if (choice.answer == CloudAnswer.SEE_STORAGE) {
                QuietAction(choice.label, { onAnswer(choice.answer) }, Modifier.fillMaxWidth())
                continue
            }
            SheetChoice(choice.label, choice.detail, danger = choice.danger, enabled = choice.enabled) { onAnswer(choice.answer) }
        }
        QuietAction("Cancel", onCancel, Modifier.fillMaxWidth())
    }
}

/** The sentence under a question's title. */
@Composable
internal fun SheetLine(line: String) {
    Text(line, style = Ember.type.meta, color = Ember.colors.textSecondary, modifier = Modifier.padding(bottom = 8.dp))
}

/** One answer of a question's sheet: a card with its button's words and what they lead to. */
@Composable
internal fun SheetChoice(label: String, detail: String?, danger: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val c = Ember.colors
    Column(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).background(c.surface2, EmberShapes.Md).heightIn(min = 56.dp)
            .then(
                if (enabled) Modifier.emberClickable(EmberShapes.Md, role = Role.Button, onClick = onClick)
                else Modifier.semantics(mergeDescendants = true) { disabled() },
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(label, style = Ember.type.rowTitle, color = if (danger) c.danger else c.textPrimary, modifier = Modifier.alpha(if (enabled) 1f else 0.4f))
        detail?.let { Text(it, style = Ember.type.meta, color = c.textSecondary) }
    }
}

internal const val DELETE_SECRET_LINE = "To delete your encrypted backup from Google Drive."

internal fun deleteSecretTitle(pad: UnlockKind): String = if (pad == UnlockKind.PATTERN) "Draw your pattern" else "Enter your PIN"

/**
 * The pad of [gate], while it asks: a page of its own window over everything, which keeps FLAG_SECURE, takes Back, and
 * goes with a lock. Back changes nothing.
 */
@Composable
internal fun DeleteSecretPage(gate: SecretGate, background: BackgroundSignal, showTrail: Boolean) {
    val check = gate.ask ?: return
    if (!emberUi()) return
    FullPageWindow(onBack = gate::cancel, darkIcons = !Ember.colors.isDark) {
        WindowCountsAsUse()
        Column(Modifier.fillMaxSize().background(Ember.colors.bg).safeDrawingPadding()) {
            Box(Modifier.padding(8.dp)) {
                VaultIconButton(onClick = gate::cancel) { Icon(VaultIcons.ArrowBack, contentDescription = "Back") }
            }
            StepColumn(Modifier.weight(1f)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Current(check, background, showTrail, gate::cancel, title = deleteSecretTitle(check.currentPad), line = DELETE_SECRET_LINE)
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}
