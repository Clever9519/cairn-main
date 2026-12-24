package com.cairnlabs.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal actual fun FullPageWindow(onBack: () -> Unit, darkIcons: Boolean, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onBack, properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false)) { content() }
}
