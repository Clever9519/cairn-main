package com.cairnlabs.core.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import com.cairnlabs.core.audio.AudioDays
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.ItemNames

/** A name or note field on a card's colour (P21.7): the recorder's, and the rename dialogs'. */
@Composable
internal fun cardFieldColors(): TextFieldColors = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
)

/**
 * A recording's name, typed (FEEDBACK 2026-11-17): while recording, and when renaming. Empty means
 * the automatic name, shown as the hint. The keyboard is told not to learn what is typed.
 */
@Composable
internal fun RecordingNameField(
    value: String,
    onValueChange: (String) -> Unit,
    automaticName: String,
    modifier: Modifier = Modifier,
    onDone: () -> Unit = {},
) {
    NoKeyboardLearning {
        OutlinedTextField(
            value = value,
            onValueChange = { onValueChange(it.replace('\n', ' ').take(AudioDays.MAX_NAME_CHARS)) },
            singleLine = true,
            label = { Text("Name") },
            placeholder = { Text(automaticName) },
            shape = MaterialTheme.shapes.small,
            colors = cardFieldColors(),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onDone() }),
            modifier = modifier.fillMaxWidth(),
        )
    }
}

/**
 * A recording's note, typed while it records (P18.1b), next to the Name field. Saved as the recording's
 * note. The keyboard is told not to learn what is typed.
 */
@Composable
internal fun RecordingNoteField(value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier) {
    NoKeyboardLearning {
        OutlinedTextField(
            value = value,
            onValueChange = { onValueChange(it.take(com.cairnlabs.core.gallery.ItemNotes.MAX_CHARS)) },
            maxLines = 3,
            label = { Text("Note") },
            shape = MaterialTheme.shapes.small,
            colors = cardFieldColors(),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            modifier = modifier.fillMaxWidth(),
        )
    }
}

/** Rename a recording: in the index only (the sound is not rewritten). Empty goes back to the automatic name. */
@Composable
internal fun RenameRecordingDialog(item: ItemV2, automaticName: String, onRename: (String) -> Unit, onDismiss: () -> Unit) {
    val initial = item.originalName
    var field by remember(item.id) { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val focus = remember { FocusRequester() }
    VaultDialog(
        title = "Rename recording",
        onDismiss = onDismiss,
        confirm = DialogAction("Rename", { onRename(field.text) }, DialogStyle.FILLED),
        dismiss = DialogAction("Cancel", onDismiss),
    ) {
        NoKeyboardLearning {
            OutlinedTextField(
                value = field,
                onValueChange = { field = it.copy(text = it.text.replace('\n', ' ').take(AudioDays.MAX_NAME_CHARS)) },
                singleLine = true,
                label = { Text("Name") },
                placeholder = { Text(automaticName) },
                supportingText = { Text("Only in the vault. Leave it empty for the automatic name.") },
                shape = MaterialTheme.shapes.small,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onRename(field.text) }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/**
 * Rename a photo or video (P21.24): in the index only (the picture is not rewritten). The extension stays beside the
 * field and is not typed over ([ItemNames]). Empty leaves it with no name. [onRename] gets the whole name.
 */
@Composable
internal fun RenameMediaDialog(item: ItemV2, onRename: (String) -> Unit, onDismiss: () -> Unit) {
    val parts = remember(item.id) { ItemNames.parts(item.originalName, item.mimeType) }
    var field by remember(item.id) { mutableStateOf(TextFieldValue(parts.stem, TextRange(0, parts.stem.length))) }
    val focus = remember { FocusRequester() }
    fun submit() = onRename(ItemNames.join(field.text, parts.extension))
    val extension: (@Composable () -> Unit)? = if (parts.extension.isEmpty()) null else ({ Text(parts.extension) })
    VaultDialog(
        title = if (item.mediaType == ItemV2.MEDIA_VIDEO) "Rename video" else "Rename photo",
        onDismiss = onDismiss,
        confirm = DialogAction("Rename", ::submit, DialogStyle.FILLED),
        dismiss = DialogAction("Cancel", onDismiss),
    ) {
        NoKeyboardLearning {
            OutlinedTextField(
                value = field,
                onValueChange = { field = it.copy(text = it.text.replace('\n', ' ').take(255)) },
                singleLine = true,
                label = { Text("Name") },
                suffix = extension,
                supportingText = { Text("Only in the vault. Leave it empty for no name.") },
                shape = MaterialTheme.shapes.small,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}
