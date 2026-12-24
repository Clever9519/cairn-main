package com.cairnlabs.core.ui

import com.cairnlabs.core.audio.AudioDays
import kotlin.test.Test
import kotlin.test.assertEquals

/** P36.7: a recording's automatic name and its row's date follow the phone's clock; a name of its own never changes. */
class RecordingDatesTest {
    private val at = 1_763_154_840_000L // 14 Nov 2025, 21:14 UTC
    private val utc: (Long) -> Int = { 0 }

    @Test
    fun theAutomaticNameFollowsTheClockSetting() {
        val name = AudioDays.nameOf("", at, 0)
        assertEquals("Recording 14 Nov, 21:14", shownRecordingName(name, "", is24 = true))
        assertEquals("Recording 14 Nov, 9:14 pm", shownRecordingName(name, "", is24 = false))
    }

    @Test
    fun aNameOfItsOwnIsLeftAsItIs() {
        assertEquals("Call at 10, 21:14", shownRecordingName("Call at 10, 21:14", "Call at 10, 21:14", is24 = false))
    }

    @Test
    fun aShortRowDateTakesTheClockSettingToo() {
        val time = AudioDays.stamp(at, 0).substringAfterLast(", ")
        val day = AudioDays.dayLabel(at, at + 40L * 86_400_000, utc)
        assertEquals("14 Nov, 9:14 pm", clockStamp("$day, $time", is24 = false))
        assertEquals("Today, 9:14 pm", clockStamp("${AudioDays.dayLabel(at, at, utc)}, $time", is24 = false))
    }
}
