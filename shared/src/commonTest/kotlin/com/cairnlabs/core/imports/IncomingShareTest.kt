package com.cairnlabs.core.imports

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P9.2: what a share from another app may bring in, and how long it waits. */
class IncomingShareTest {

    private val own = setOf("com.cairnlabs.core.capture", "com.cairnlabs.core.share")

    @Test
    fun onlyContentUrisFromOtherAppsAreAccepted() {
        assertTrue(IncomingShare.accepts("content", "media", own))
        assertTrue(IncomingShare.accepts("CONTENT", "com.whatsapp.provider.media", own))
        assertFalse(IncomingShare.accepts("file", null, own), "file:// would need storage access, and is refused")
        assertFalse(IncomingShare.accepts("http", "example.com", own))
        assertFalse(IncomingShare.accepts(null, null, own))
        assertFalse(IncomingShare.accepts("content", "", own))
        assertFalse(IncomingShare.accepts("content", "com.cairnlabs.core.share", own), "never the vault's own temp copies")
        assertFalse(IncomingShare.accepts("content", "com.cairnlabs.core.capture", own))
    }

    @Test
    fun aNewShareReplacesTheOldAndTakeForgetsIt() {
        val share = IncomingShare()
        assertFalse(share.waiting)
        share.arrived(listOf("a", "b"))
        share.arrived(listOf("c"))
        assertEquals(listOf<Any>("c"), share.items)
        assertEquals(listOf<Any>("c"), share.take())
        assertFalse(share.waiting)
        assertEquals(0, share.sent)
    }

    @Test
    fun dropForgetsEverything() {
        val share = IncomingShare()
        share.arrived(listOf("a"))
        share.drop()
        assertFalse(share.waiting)
        assertTrue(share.take().isEmpty())
    }

    @Test
    fun aHugeShareIsCappedAndSaysSo() {
        val share = IncomingShare()
        share.arrived((1..600).map { "u$it" })
        assertEquals(IncomingShare.MAX_ITEMS, share.items.size)
        assertEquals(600, share.sent)
        assertEquals("Only the first 500 of the 600 shared items will be saved.", IncomingShare.capNote(share.sent))
        assertNull(IncomingShare.capNote(500))
    }

    @Test
    fun anEmptyShareWaitsForNothing() {
        val share = IncomingShare()
        share.arrived(emptyList())
        assertFalse(share.waiting)
        assertEquals(0, share.sent)
    }

    @Test
    fun aShareOfOnlyTextSaysOnlyFilesCanBeSaved() {
        // P16.5 final review: share-in takes */*, so a link or some text reaches the vault too.
        val share = IncomingShare()
        assertNull(share.notice)
        share.onlyText()
        assertEquals("Only files can be saved into the vault.", share.notice)
        assertFalse(share.waiting, "nothing is offered to save")
        share.dismissNotice()
        assertNull(share.notice)
        // Gone when the app leaves the screen or locks, as a waiting share is, and replaced by a real share.
        share.onlyText()
        share.drop()
        assertNull(share.notice)
        share.onlyText()
        share.arrived(listOf("a"))
        assertNull(share.notice)
        assertTrue(share.waiting)
    }

    @Test
    fun theWordsCountItems() {
        assertEquals("Unlock to save 1 item into the vault.", IncomingShare.unlockNote(1))
        assertEquals("Unlock to save 3 items into the vault.", IncomingShare.unlockNote(3))
        assertEquals("Save 3 items into the vault?", IncomingShare.question(3))
        assertTrue(IncomingShare.promise(1).startsWith("It is"))
        assertTrue(IncomingShare.promise(2).startsWith("They are"))
        assertFalse(IncomingShare.promise(1).contains("location"), "P21.21: nothing is removed")
        assertFalse(IncomingShare.promise(2).contains("location"))
        assertTrue(IncomingShare.setupNote(2).contains("2 items"))
    }
}
