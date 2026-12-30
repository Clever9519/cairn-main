package com.cairnlabs.core.ui

import java.text.DateFormat
import java.util.Date

/** The phone's own date and time style and time zone (P6.3). Android and the JVM tests share this. */
internal actual fun formatDate(epochMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(epochMs))

/** The phone's time of day, in its own style ("2:04 am", "14:04"); Unlock history's rows (P21.8b). */
internal actual fun formatTime(epochMs: Long): String =
    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(epochMs))

/** The phone's time zone offset at [epochMs], for grouping by day. */
internal actual fun localOffsetMs(epochMs: Long): Int = java.util.TimeZone.getDefault().getOffset(epochMs)
