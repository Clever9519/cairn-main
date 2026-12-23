package com.cairnlabs.core.ui

import androidx.compose.runtime.Composable

/**
 * Does nothing: the iPhone app has its own SwiftUI text fields, which ask for no autocorrection and no suggestions.
 * Any keyboard the owner has set may be used (CLAUDE.md, rule 2 on iPhone).
 */
@Composable
internal actual fun NoKeyboardLearning(content: @Composable () -> Unit) = content()
