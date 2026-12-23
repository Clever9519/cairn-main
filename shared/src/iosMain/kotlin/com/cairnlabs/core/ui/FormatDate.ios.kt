package com.cairnlabs.core.ui

import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDateFormatterMediumStyle
import platform.Foundation.NSDateFormatterNoStyle
import platform.Foundation.NSDateFormatterShortStyle
import platform.Foundation.NSDateFormatterStyle
import platform.Foundation.NSTimeZone
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.localTimeZone

private fun date(epochMs: Long): NSDate = NSDate.dateWithTimeIntervalSince1970(epochMs / 1000.0)

private fun format(epochMs: Long, day: NSDateFormatterStyle, time: NSDateFormatterStyle): String =
    NSDateFormatter().apply {
        dateStyle = day
        timeStyle = time
    }.stringFromDate(date(epochMs))

/** The phone's own date and time style and time zone. */
internal actual fun formatDate(epochMs: Long): String = format(epochMs, NSDateFormatterMediumStyle, NSDateFormatterShortStyle)

/** The phone's time of day, in its own style. */
internal actual fun formatTime(epochMs: Long): String = format(epochMs, NSDateFormatterNoStyle, NSDateFormatterShortStyle)

/** The phone's time zone offset at [epochMs], for grouping by day. */
internal actual fun localOffsetMs(epochMs: Long): Int = NSTimeZone.localTimeZone.secondsFromGMTForDate(date(epochMs)).toInt() * 1000
