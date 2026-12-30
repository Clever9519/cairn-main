package com.cairnlabs.core.protection

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P17.2, plan E1: "Camera while locked" turns the Capture tile and the shortcut on and off together. */
class CameraWhileLockedTest {

    private val steps = mutableListOf<String>()

    private inner class FakeTile : CameraWhileLocked.Tile {
        var state = false
        var failNext = false
        override fun isEnabled() = state
        override fun setEnabled(on: Boolean) {
            if (failNext) {
                failNext = false
                throw IllegalStateException("the phone refused")
            }
            steps += if (on) "tile on" else "tile off"
            state = on
        }
    }

    private inner class FakeShortcut : CameraWhileLocked.Shortcut {
        var added = false
        var refuse = false
        override fun isAdded() = added
        var onOldEntry = false
        override fun isCurrent() = added && !onOldEntry
        override fun add() {
            if (refuse) throw IllegalStateException("the launcher refused")
            steps += "shortcut added"
            onOldEntry = false
            added = true
        }
        override fun remove() {
            steps += "shortcut removed"
            added = false
        }
    }

    private val tile = FakeTile()
    private val shortcut = FakeShortcut()
    private val control = CameraWhileLocked(tile, shortcut)

    @Test
    fun offUntilTurnedOnThenBothTogether() {
        assertFalse(control.isOn(), "off at install: the tile's service is disabled in the manifest")
        assertTrue(control.set(true))
        assertTrue(control.isOn())
        assertTrue(tile.state && shortcut.added)
        assertEquals(listOf("shortcut added", "tile on"), steps, "on: the shortcut first, then the switch itself")

        steps.clear()
        assertTrue(control.set(false))
        assertFalse(control.isOn())
        assertFalse(tile.state || shortcut.added)
        assertEquals(listOf("tile off", "shortcut removed"), steps, "off: the switch first, then the shortcut")
    }

    @Test
    fun theSwitchIsTheTilesComponentStateNothingElse() {
        tile.state = true
        assertTrue(control.isOn(), "read back from the component state")
        tile.state = false
        assertFalse(control.isOn())
    }

    @Test
    fun aChangeCutShortIsSettledByRepair() {
        // On, cut short after the shortcut: the switch reads off, and the shortcut goes.
        tile.failNext = true
        assertFalse(control.set(true))
        assertFalse(control.isOn())
        assertTrue(shortcut.added)
        control.repair()
        assertFalse(shortcut.added, "no shortcut while the switch is off")

        // A shortcut the phone dropped (a disguise switch) comes back while it is on.
        control.set(true)
        shortcut.added = false
        control.repair()
        assertTrue(shortcut.added)

        // Still listed, but hung from the launcher entry a disguise switch turned off: added again, on the new one.
        shortcut.onOldEntry = true
        steps.clear()
        control.repair()
        assertEquals(listOf("shortcut added"), steps)
        assertTrue(shortcut.isCurrent())
    }

    @Test
    fun aLauncherThatRefusesShortcutsDoesNotStopTheTile() {
        shortcut.refuse = true
        assertTrue(control.set(true))
        assertTrue(control.isOn())
        assertFalse(shortcut.added)
        shortcut.refuse = false
        control.repair()
        assertTrue(shortcut.added)
    }

    @Test
    fun theLabelIsNeutralAndTheHelpSaysItsThreeLimits() {
        assertEquals("Capture", CameraWhileLocked.LABEL)
        val help = CameraWhileLocked.SHEET_POINTS.joinToString(" ") { "${it.first} ${it.second}" }
        assertTrue("can't look at what you took until you unlock" in help)
        assertTrue("open your real vault once" in help)
        assertTrue("Anyone holding the phone can add photos" in help)
        assertFalse("vault" in CameraWhileLocked.LABEL.lowercase())
    }

    // ---- P23.5 ----------------------------------------------------------------------

    @Test
    fun pinnedListsOursOnlyWhileOn() {
        val pin = object : CameraWhileLocked.Pin {
            override fun isSupported() = true
            override fun request(shortcut: LockedShortcut) {}
            override fun pinned() = setOf("record", "capture", "someone-else")
        }
        val c = CameraWhileLocked(FakeTile(), FakeShortcut(), pin = pin)
        assertTrue(c.pinSupported(), "asked before it is on")
        assertEquals(emptySet(), c.pinned(), "greyed out while off")
        assertTrue(c.turnOnForShortcuts())
        assertEquals(listOf(LockedShortcut.CAPTURE, LockedShortcut.RECORD), c.pinned().toList())
    }

    // ---- P20.1 ----------------------------------------------------------------------

    private class FakePin(var supported: Boolean = true) : CameraWhileLocked.Pin {
        var asked = 0
        override fun isSupported() = supported
        val kinds = mutableListOf<LockedShortcut>()
        override fun request(shortcut: LockedShortcut) { asked++; kinds += shortcut }
    }

    @Test
    fun pinningIsOfferedOnlyWhileOnAndWhereTheLauncherCan() {
        val pin = FakePin()
        val sc = FakeShortcut()
        val c = CameraWhileLocked(FakeTile(), sc, pin = pin)
        assertFalse(c.canPinToHome(), "off")
        assertFalse(c.pinToHome())
        c.set(true)
        assertTrue(c.canPinToHome())
        sc.onOldEntry = true
        assertTrue(c.pinToHome())
        assertEquals(1, pin.asked)
        assertTrue(sc.isCurrent(), "the shortcut is put back on the current entry before it is pinned")
        pin.supported = false
        assertFalse(c.canPinToHome())
        assertFalse(control.canPinToHome(), "no pin at all")
    }

    // ---- P23.3 ----------------------------------------------------------------------

    @Test
    fun scanIsPinnedThroughTheSameSwitch() {
        val pin = FakePin()
        val c = CameraWhileLocked(FakeTile(), FakeShortcut(), pin = pin)
        assertFalse(c.pinToHome(LockedShortcut.SCAN), "off: nothing to pin")
        c.set(true)
        assertTrue(c.pinToHome(LockedShortcut.SCAN))
        assertTrue(c.pinToHome())
        assertEquals(listOf(LockedShortcut.SCAN, LockedShortcut.CAPTURE), pin.kinds, "Capture stays the default")
        // P23.4: Record, through the same switch.
        assertTrue(c.pinToHome(LockedShortcut.RECORD))
        assertEquals(LockedShortcut.RECORD, pin.kinds.last())
    }

    @Test
    fun theShortcutsAreNeutralAndOpenTheirOwnLockedWindows() {
        assertEquals(listOf("Camera", "Doc scan", "Record"), LockedShortcut.entries.map { it.label })
        assertEquals(listOf(LockedShortcut.CAPTURE, LockedShortcut.RECORD), LockedShortcut.OFFERED, "P23.9: one Camera shortcut, Scan not offered")
        assertEquals(listOf("capture", "scan", "record"), LockedShortcut.entries.map { it.id })
        assertEquals(listOf("app.fl.Capture", "app.fl.ScanCapture", "app.fl.RecordCapture"), LockedShortcut.entries.map { it.activity })
        for (s in LockedShortcut.entries) {
            assertFalse("vault" in s.label.lowercase() || "cairn" in s.label.lowercase(), s.name)
            assertEquals("Add ${s.label} to home screen", s.pinTitle)
        }
        assertEquals("Capture while locked", CameraWhileLocked.ROW_TITLE)
        assertTrue("scans" in CameraWhileLocked.ROW_DETAIL)
        // P23.4: the recorder too, in the row and the help.
        assertTrue("recordings" in CameraWhileLocked.ROW_DETAIL)
        val how = CameraWhileLocked.SHEET_POINTS.first().second
        assertTrue("\"Record\"" in how && "\"Camera\"" in how && "scans" in how)
        assertFalse("\"Scan\"" in how, "no Scan icon to add")
    }

    @Test
    fun aSetOnlyPartlyAddedIsRemovedWhenOff() {
        val partial = object : CameraWhileLocked.Shortcut {
            var capture = true
            var scan = false
            override fun isAdded() = capture && scan
            override fun isAnyAdded() = capture || scan
            override fun add() { capture = true; scan = true }
            override fun remove() { capture = false; scan = false }
        }
        val c = CameraWhileLocked(FakeTile(), partial)
        c.repair()
        assertFalse(partial.capture || partial.scan, "off, and Capture left from before: removed")
        val on = FakeTile().apply { state = true }
        partial.capture = true
        CameraWhileLocked(on, partial).repair()
        assertTrue(partial.capture && partial.scan, "on, and Scan missing (an update from before P23.3): both added")
    }
}
