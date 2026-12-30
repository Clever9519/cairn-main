package com.cairnlabs.core.protection

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * P23.5: "Add shortcuts to home screen". Android lets an app add one only through the launcher's own "Add to Home
 * screen?" question, once for each, so this asks them in turn: [asking] is the one whose question is out, and the
 * screen calls [answered] once the app is back in front. At the end [added] lists those of the chosen ones that the
 * phone says are on the home screen (also those that were there already). Adding turns "Capture while locked" on:
 * it has to be on while the questions are out (a shortcut is offered only then), and if it was off and none of ours is
 * on the home screen at the end, it is turned off again (plan §5: "Adding turns on Capture while locked").
 * Main thread. A lock ends the screen, and this with it.
 */
class ShortcutPinFlow(private val control: CameraWhileLockedControl) {

    /** The shortcut whose question is out; null before and after. */
    var asking by mutableStateOf<LockedShortcut?>(null)
        private set

    /** How it ended: the chosen shortcuts now on the home screen (maybe none); null while not ended. */
    var added by mutableStateOf<List<LockedShortcut>?>(null)
        private set

    private var wanted: List<LockedShortcut> = emptyList()

    /** The switch was off when [start] turned it on: put back if nothing is added. */
    private var turnedOnHere = false
    private val queue = ArrayDeque<LockedShortcut>()

    /** Adds [chosen] that are not there yet. Nothing happens while a question is out, or with nothing chosen. */
    fun start(chosen: Collection<LockedShortcut>) {
        if (asking != null || chosen.isEmpty()) return
        added = null
        wanted = LockedShortcut.entries.filter { it in chosen }
        queue.clear()
        turnedOnHere = !control.isOn()
        if (!control.turnOnForShortcuts()) {
            turnedOnHere = false
            added = emptyList()
            return
        }
        val there = control.pinned()
        queue.addAll(wanted.filter { it !in there })
        next()
    }

    /** The launcher's question has gone: on to the next one. */
    fun answered() {
        if (asking == null) return
        next()
    }

    /** The "added" sheet was closed. */
    fun dismiss() {
        added = null
    }

    private fun next() {
        while (queue.isNotEmpty()) {
            val shortcut = queue.removeFirst()
            if (control.pinToHome(shortcut)) {
                asking = shortcut
                return
            }
        }
        asking = null
        val there = control.pinned()
        // Every question cancelled, and none of ours there from before: off again, as it was.
        if (turnedOnHere && there.isEmpty()) control.set(false)
        turnedOnHere = false
        added = wanted.filter { it in there }
    }
}
