package com.cairnlabs.core.ui

import androidx.compose.runtime.Composable
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.currentLocale
import platform.UIKit.UIAccessibilityIsVoiceOverRunning

/** The iPhone's "24-Hour Time" switch: "j" is the hour as the phone writes it, and only a 12-hour clock adds am and pm ("a"). */
@Composable
internal actual fun uses24HourClock(): Boolean =
    NSDateFormatter.dateFormatFromTemplate("j", 0u, NSLocale.currentLocale)?.contains('a') != true

@Composable
internal actual fun screenReaderOn(): Boolean = UIAccessibilityIsVoiceOverRunning()
