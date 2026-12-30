package com.cairnlabs.core.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard

/** The text a copy put in [entry], or null. */
internal expect fun clipText(entry: ClipEntry): String?

/** A clipboard whose every write goes through [copy], the app's own path (marked sensitive), never straight to the system. */
internal class PrivateClipboard(private val system: Clipboard, private val copy: (String) -> Unit) : Clipboard by system {
    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        clipEntry?.let(::clipText)?.takeIf { it.isNotEmpty() }?.let(copy)
    }
}

/**
 * Selectable text from the vault. Its Copy goes through [onCopy] ([PrivateClipboard]), and its menu offers only Copy
 * and Select all: no "Translate", "Share" or other entry that would hand the words to another app.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PrivateSelection(onCopy: (String) -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val system = LocalClipboard.current
    val latest = rememberUpdatedState(onCopy)
    val own = remember(system) { PrivateClipboard(system) { latest.value(it) } }
    CompositionLocalProvider(LocalClipboard provides own) {
        Box(modifier.filterTextContextMenuComponents { it.key == TextContextMenuKeys.CopyKey || it.key == TextContextMenuKeys.SelectAllKey }) {
            SelectionContainer(content = content)
        }
    }
}
