package com.cairnlabs.core.ui

import androidx.compose.runtime.Composable

/** The iPhone's screens are SwiftUI: `TouchWindow` sees every touch in the app's windows, sheets and alerts included. */
@Composable
internal actual fun WindowCountsAsUse() {}

@Composable
internal actual fun TypingCountsAsUse(content: @Composable () -> Unit) = content()
