package com.cairnlabs.core.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.KeyboardCapitalization
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.ItemNotes
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.tabular

/** The menu entry that opens the note dialog: "Add note" when there is none, otherwise "Edit note" (P16.3). */
internal fun noteMenuLabel(item: ItemV2): String = if (item.caption.isEmpty()) "Add note" else "Edit note"

/** Show the counter once the text is this long, so the limit is no surprise. */
private const val COUNTER_FROM = 1_800

/**
 * Edits an item's note (P16.3). [onSave] gets the text as typed; the caller
 * cleans it (blank removes the note). The text is kept in plain state, never
 * saved state, so a note does not end up in a Bundle (a note is never logged
 * or put in saved state). The keyboard gets no suggestions and is asked not to learn.
 */
@Composable
internal fun ItemNoteDialog(initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    val limit = ItemNotes.limitFor(initial)
    val focus = remember { FocusRequester() }
    VaultDialog(
        title = "Note",
        onDismiss = onDismiss,
        confirm = DialogAction("Save", { onSave(text) }, DialogStyle.FILLED),
        dismiss = DialogAction("Cancel", onDismiss),
    ) {
        NoKeyboardLearning {
            OutlinedTextField(
                value = text,
                onValueChange = { text = clipNote(it, text, limit) },
                minLines = 3,
                maxLines = 8,
                shape = MaterialTheme.shapes.small,
                colors = if (emberUi()) emberFieldColors() else OutlinedTextFieldDefaults.colors(),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        }
        Row(Modifier.fillMaxWidth()) {
            Text(
                "Kept encrypted with the item. Your keyboard app still sees what you type.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (text.length > COUNTER_FROM) {
                Text(
                    "${text.length} / $limit",
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/**
 * [typed] cut to the note [limit], without splitting an emoji. With a joined note that is longer than any other may be ([ItemNotes.limitFor]) nothing is
 * cut: what would make it longer still is not taken, and [before] stays, or a word typed in front would push the end of it out.
 */
internal fun clipNote(typed: String, before: String = "", limit: Int = ItemNotes.MAX_CHARS): String {
    if (typed.length <= limit) return typed
    if (limit > ItemNotes.MAX_CHARS) return before
    val end = if (typed[ItemNotes.MAX_CHARS - 1].isHighSurrogate()) ItemNotes.MAX_CHARS - 1 else ItemNotes.MAX_CHARS
    return typed.substring(0, end)
}
