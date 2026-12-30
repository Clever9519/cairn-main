package com.cairnlabs.core.protection

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** P23.5: "Add shortcuts to home screen" asks the launcher for each in turn and reports what the phone then lists. */
class ShortcutPinFlowTest {

    private class Phone : CameraWhileLockedControl {
        var on = false
        var refusesSwitch = false
        var turnedOn = 0
        val pinnedNow = mutableSetOf<LockedShortcut>()
        val asked = mutableListOf<LockedShortcut>()
        var launcherRefuses = emptySet<LockedShortcut>()
        override fun isOn() = on
        override fun set(on: Boolean): Boolean {
            if (refusesSwitch) return false
            if (on) turnedOn++
            this.on = on
            return true
        }
        override fun pinned(): Set<LockedShortcut> = if (on) pinnedNow.toSet() else emptySet()
        override fun pinToHome(shortcut: LockedShortcut): Boolean {
            if (!on || shortcut in launcherRefuses) return false
            asked += shortcut
            return true
        }

        /** The person taps Add on the launcher's question. */
        fun accept() = pinnedNow.add(asked.last())
    }

    private val phone = Phone()
    private val flow = ShortcutPinFlow(phone)

    @Test
    fun eachChosenOneIsAskedInTurnAndTheSwitchGoesOn() {
        flow.start(setOf(LockedShortcut.RECORD, LockedShortcut.CAPTURE))
        assertEquals(1, phone.turnedOn)
        assertEquals(LockedShortcut.CAPTURE, flow.asking)
        assertEquals(listOf(LockedShortcut.CAPTURE), phone.asked, "one question at a time")
        phone.accept()
        flow.answered()
        assertEquals(LockedShortcut.RECORD, flow.asking)
        assertNull(flow.added)
        phone.accept()
        flow.answered()
        assertNull(flow.asking)
        assertEquals(listOf(LockedShortcut.CAPTURE, LockedShortcut.RECORD), flow.added)
        flow.dismiss()
        assertNull(flow.added)
    }

    @Test
    fun onlyWhatThePhoneListsIsReportedAsAdded() {
        flow.start(LockedShortcut.entries)
        flow.answered() // cancelled
        phone.accept()
        flow.answered()
        flow.answered() // cancelled
        assertEquals(listOf(LockedShortcut.SCAN), flow.added)
    }

    @Test
    fun whatIsThereAlreadyIsNotAskedAgain() {
        phone.on = true
        phone.pinnedNow += LockedShortcut.SCAN
        flow.start(LockedShortcut.entries)
        assertEquals(0, phone.turnedOn, "already on: not set again")
        assertEquals(LockedShortcut.CAPTURE, flow.asking)
        flow.answered()
        assertEquals(LockedShortcut.RECORD, flow.asking)
    }

    @Test
    fun allThereAlreadySaysSoStraightAway() {
        phone.on = true
        phone.pinnedNow += LockedShortcut.entries
        flow.start(LockedShortcut.entries)
        assertNull(flow.asking)
        assertEquals(LockedShortcut.entries.toList(), flow.added)
        assertEquals(emptyList(), phone.asked)
    }

    @Test
    fun aRefusalGoesOnToTheNextAndASwitchRefusedAddsNothing() {
        phone.launcherRefuses = setOf(LockedShortcut.CAPTURE)
        flow.start(setOf(LockedShortcut.CAPTURE, LockedShortcut.SCAN))
        assertEquals(LockedShortcut.SCAN, flow.asking)

        val refused = Phone().also { it.refusesSwitch = true }
        val other = ShortcutPinFlow(refused)
        other.start(LockedShortcut.entries)
        assertEquals(emptyList(), other.added)
        assertEquals(emptyList(), refused.asked)
    }

    @Test
    fun nothingChosenOrAQuestionAlreadyOutDoesNothing() {
        flow.start(emptySet())
        assertEquals(0, phone.turnedOn)
        flow.start(LockedShortcut.entries)
        flow.start(setOf(LockedShortcut.SCAN))
        assertEquals(listOf(LockedShortcut.CAPTURE), phone.asked)
        flow.answered()
        assertEquals(LockedShortcut.SCAN, flow.asking, "the first run goes on")
    }

    @Test
    fun everyQuestionCancelledPutsTheSwitchBackOff() {
        flow.start(LockedShortcut.entries)
        assertEquals(true, phone.on, "on while the questions are out")
        repeat(3) { flow.answered() }
        assertEquals(emptyList(), flow.added)
        assertEquals(false, phone.on, "nothing added: Capture while locked is off again")
    }

    @Test
    fun oneAddedKeepsTheSwitchOn() {
        flow.start(LockedShortcut.entries)
        flow.answered()
        phone.accept()
        flow.answered()
        flow.answered()
        assertEquals(true, phone.on)
    }

    @Test
    fun aSwitchThatWasOnStaysOnWhenNothingIsAdded() {
        phone.on = true
        flow.start(LockedShortcut.entries)
        repeat(3) { flow.answered() }
        assertEquals(true, phone.on, "the owner's own choice is left alone")
    }
}
