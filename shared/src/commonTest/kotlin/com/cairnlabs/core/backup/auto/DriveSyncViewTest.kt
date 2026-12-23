package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.sync.DeviceView
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P35.13: Google access is given back only when a sync saw this phone alone in the set. */
class DriveSyncViewTest {
    private fun device(n: Int, me: Boolean = false, revoked: Boolean = false) =
        DeviceView(ObjectId.of(ByteArray(16) { n.toByte() }), null, revoked, 0, me)

    private fun view(vararg d: DeviceView, oldApp: Boolean = false, revoked: Boolean = false) =
        DriveSyncView(d.toList(), 0, oldAppSeen = oldApp, revoked = revoked, account = "a")

    @Test
    fun aloneOnlyWhenTheSyncSawNoOtherPhoneInTheSet() {
        assertTrue(view(device(1, me = true)).onlyThisPhoneOn("a"))
        assertFalse(view(device(1, me = true), device(2, revoked = true)).onlyThisPhoneOn("a"), "a removed phone has yet to learn it")
        assertFalse(view(device(1, me = true), device(2)).onlyThisPhoneOn("a"))
    }

    @Test
    fun notKnownIsNeverAlone() {
        assertFalse(view(device(1, me = true)).onlyThisPhoneOn("b"), "that sync was on another account")
        assertFalse(view().onlyThisPhoneOn("a"), "no sync since the unlock")
        assertFalse(view(device(1, me = true), oldApp = true).onlyThisPhoneOn("a"), "an older Cairn writes there too")
        assertFalse(view(device(1, me = true), revoked = true).onlyThisPhoneOn("a"), "another phone took over")
    }

    /** P35.18: the phone the owner removed shows as removed before any sync says so; the others do not change. */
    @Test
    fun aRemovedPhoneShowsAsRemovedAtOnce() {
        val seen = view(device(1, me = true), device(2), device(3))
        val after = seen.withRemoved(device(2).id)
        assertEquals(listOf(false, true, false), after.devices.map { it.revoked })
        assertEquals(seen.devices.map { it.id to it.isThisPhone }, after.devices.map { it.id to it.isThisPhone })
        assertFalse(after.onlyThisPhoneOn("a"))
    }
}
