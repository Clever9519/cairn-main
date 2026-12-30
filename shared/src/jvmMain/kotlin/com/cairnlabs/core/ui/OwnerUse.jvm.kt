package com.cairnlabs.core.ui

import androidx.compose.runtime.Composable

/** The JVM build is for tests only; it has no windows or keyboard to listen to. */
@Composable
internal actual fun WindowCountsAsUse() = Unit

@Composable
internal actual fun TypingCountsAsUse(content: @Composable () -> Unit) = content()
