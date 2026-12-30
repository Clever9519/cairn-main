package com.cairnlabs.core.ui

import android.content.Context
import android.text.format.DateFormat
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

@Composable
internal actual fun uses24HourClock(): Boolean = DateFormat.is24HourFormat(LocalContext.current)

@Composable
internal actual fun screenReaderOn(): Boolean =
    (LocalContext.current.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager)?.isTouchExplorationEnabled == true
