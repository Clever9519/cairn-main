package com.cairnlabs.core.bridge

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import kotlin.test.Test
import kotlin.test.assertEquals

/** P33.7: the Swift bridge's watch says when, and only when, what it reads has changed. */
class StateWatchTest {

    private var ticks = 0
    private val posted = ArrayDeque<() -> Unit>()

    private fun watch(read: () -> Any?) = StateWatch(read, post = { posted.addLast(it) }, changed = { ticks++ })

    /** As the main thread's queue: what was posted runs now. */
    private fun runPosted() {
        while (posted.isNotEmpty()) posted.removeFirst()()
    }

    @Test
    fun aChangeToWhatItReadsIsSaidOnce() {
        val count = mutableIntStateOf(0)
        val w = watch { count.intValue }
        Snapshot.withMutableSnapshot { count.intValue = 1 }
        runPosted()
        assertEquals(1, ticks)
        w.close()
    }

    @Test
    fun aChangeToSomethingElseIsNotSaid() {
        val read = mutableIntStateOf(0)
        val other = mutableIntStateOf(0)
        val w = watch { read.intValue }
        Snapshot.withMutableSnapshot { other.intValue = 5 }
        runPosted()
        assertEquals(0, ticks)
        w.close()
    }

    @Test
    fun aGlobalWriteIsSaidOnceItsChangesAreSent() {
        val name = mutableStateOf("a")
        val w = watch { name.value }
        name.value = "b"
        Snapshot.sendApplyNotifications()
        runPosted()
        assertEquals(1, ticks)
        w.close()
    }

    @Test
    fun itFollowsWhatItReadsNow() {
        val useSecond = mutableStateOf(false)
        val first = mutableIntStateOf(0)
        val second = mutableIntStateOf(0)
        val w = watch { if (useSecond.value) second.intValue else first.intValue }
        Snapshot.withMutableSnapshot { second.intValue = 1 }
        runPosted()
        assertEquals(0, ticks, "not read yet")
        Snapshot.withMutableSnapshot { useSecond.value = true }
        runPosted()
        assertEquals(1, ticks)
        Snapshot.withMutableSnapshot { second.intValue = 2 }
        runPosted()
        assertEquals(2, ticks, "read since the last change")
        Snapshot.withMutableSnapshot { first.intValue = 1 }
        runPosted()
        assertEquals(2, ticks, "no longer read")
        w.close()
    }

    @Test
    fun aClosedWatchSaysNothing() {
        val count = mutableIntStateOf(0)
        val w = watch { count.intValue }
        Snapshot.withMutableSnapshot { count.intValue = 1 }
        w.close() // between the change and the main thread's turn
        runPosted()
        Snapshot.withMutableSnapshot { count.intValue = 2 }
        runPosted()
        assertEquals(0, ticks)
    }
}
