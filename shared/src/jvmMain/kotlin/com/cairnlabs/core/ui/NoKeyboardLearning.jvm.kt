package com.cairnlabs.core.ui

import androidx.compose.runtime.Composable

/** The JVM build is for tests only; it has no keyboard to tell. */
@Composable
internal actual fun NoKeyboardLearning(content: @Composable () -> Unit) = content()
