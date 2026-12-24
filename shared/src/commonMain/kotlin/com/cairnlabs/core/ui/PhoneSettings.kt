package com.cairnlabs.core.ui

import androidx.compose.runtime.Composable

/** Whether the phone's clock is set to 24 hours. */
@Composable
internal expect fun uses24HourClock(): Boolean

/** Whether a screen reader is exploring by touch (TalkBack): then nothing steps out of its way. */
@Composable
internal expect fun screenReaderOn(): Boolean
