package com.cairnlabs.core.ui

import com.cairnlabs.core.backup.auto.DownloadState
import com.cairnlabs.core.backup.auto.DownloadsAhead
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** docs/PLAN_CLOUD_3.md, 3.14: the row and each row of the card's table. */
class DownloadCardsTest {
    private val gb = 1024L * 1024 * 1024
    private val running = DownloadState.Running(312, 3134, 235 * gb / 100, 26 * gb)
    private val nothingLeft = DownloadsAhead(0, 0, true)
    private val someLeft = DownloadsAhead(3134, 26 * gb, true)

    private fun card(state: DownloadState, ahead: DownloadsAhead? = null, goesOn: Boolean = true, then: AfterDownload? = null, onPhotos: Boolean = false) =
        downloadCard(state, ahead, goesOn, then, onPhotos)

    private fun words(c: DownloadCardView?) = c?.let { listOf(it.title) + it.lines + it.button }

    @Test
    fun running() {
        assertEquals(listOf("Downloading", "312 of 3,134 · 2.3 GB of 26 GB", "Goes on when Cairn is closed.", "Stop"), words(card(running)))
        assertEquals(listOf("Downloading", "312 of 3,134 · 2.3 GB of 26 GB", "Stop"), words(card(running, goesOn = false)))
    }

    @Test
    fun waiting() {
        assertEquals(listOf("Waiting for Wi-Fi", "Mobile data is off for backup.", "Stop"), words(card(DownloadState.WaitsForWifi)))
        assertEquals(listOf("Waiting for the internet", "It goes on by itself.", "Stop"), words(card(DownloadState.WaitsForInternet)))
        assertEquals(listOf("Sign in to Google again", "Downloads wait until you do.", "Sign in"), words(card(DownloadState.WaitsForSignIn("a@example.com"))))
    }

    @Test
    fun noSpace() {
        assertEquals(
            listOf("Not enough space", "The rest needs 12 GB. This phone has room for 3 GB.", "See storage"),
            words(card(DownloadState.NoSpace(12 * gb, 3 * gb))),
        )
    }

    @Test
    fun done() {
        assertEquals(listOf("Everything is on this phone", "Got it"), words(card(DownloadState.Done, nothingLeft)))
        assertEquals(listOf("Everything is on this phone", "You can turn backup off now.", "Got it"), words(card(DownloadState.Done, nothingLeft, then = AfterDownload.TURN_OFF)))
        assertEquals(listOf("Everything is on this phone", "You can delete the backup now.", "Got it"), words(card(DownloadState.Done, nothingLeft, then = AfterDownload.DELETE)))
        assertEquals(listOf("Your photos are here", "The rest is in the encrypted cloud.", "Got it"), words(card(DownloadState.Done, someLeft, onPhotos = true)))
    }

    /** Never "Everything" while something is only in the cloud, or while that is not known. */
    @Test
    fun noCardWhereItWouldNotBeTrue() {
        assertNull(card(DownloadState.Done, someLeft, then = AfterDownload.DELETE))
        assertNull(card(DownloadState.Done, null, then = AfterDownload.DELETE))
        assertNull(card(DownloadState.Done, null, onPhotos = true))
        assertNull(card(DownloadState.None, nothingLeft))
    }

    @Test
    fun theRow() {
        assertNull(downloadRow(null, 0))
        assertEquals(DownloadRowView("3,134 items only in the encrypted cloud · 26 GB", true), downloadRow(someLeft, 100 * gb))
        assertEquals(DownloadRowView("Needs 26 GB. This phone has room for 11 GB.", false), downloadRow(DownloadsAhead(3134, 26 * gb, false), 11 * gb))
        assertEquals(DownloadRowView("Everything is on this phone", false), downloadRow(nothingLeft, gb))
        assertEquals("3,134 items, 26 GB. They stay in your encrypted backup too.", downloadQuestion(someLeft))
    }
}
