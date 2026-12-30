package com.cairnlabs.core.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P7.1, P8.8: the cameras and players released together when the app is left or locks. */
class OpenDevicesTest {

    private class Device {
        var releases = 0
        val released get() = releases > 0
        fun release() { releases++ }
    }

    private val devices = OpenDevices()

    private fun open() = devices.track(Device(), { it.release() }, { it.released })

    @Test
    fun leavingTheAppReleasesEveryOpenDevice() {
        val camera = open()
        val player = open()
        devices.releaseAll()
        assertTrue(camera.released && player.released)
        assertEquals(0, devices.count)
        devices.releaseAll()
        assertEquals(1, camera.releases, "released once")
    }

    /** P35.23: copies are made only while none is open. */
    @Test
    fun anyOpenFollowsTheDevices() {
        assertFalse(devices.anyOpen)
        val camera = open()
        assertTrue(devices.anyOpen)
        camera.release() // by its own screen
        assertFalse(devices.anyOpen)
        open()
        devices.releaseAll()
        assertFalse(devices.anyOpen)
    }

    /** P8.8: a session of lens switches and videos must not keep every dead camera and player. */
    @Test
    fun devicesTheirScreensAlreadyReleasedAreNotKept() {
        repeat(40) {
            val player = open()
            player.release() // the viewer swiped on to the next video
        }
        assertEquals(1, devices.count, "only the last one is still listed, until the next is tracked")
        val live = open()
        assertEquals(1, devices.count)
        devices.releaseAll()
        assertTrue(live.released)
    }

    @Test
    fun oneThatThrowsDoesNotStopTheRest() {
        devices.track(Device(), { throw IllegalStateException("already gone") }, { false })
        val camera = open()
        devices.releaseAll()
        assertTrue(camera.released)
    }
}
