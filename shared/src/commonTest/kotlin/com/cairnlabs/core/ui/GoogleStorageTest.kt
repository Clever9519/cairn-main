package com.cairnlabs.core.ui

import com.cairnlabs.core.backup.drive.DriveBackupsProblem
import com.cairnlabs.core.backup.drive.DriveQuota
import com.cairnlabs.core.backup.drive.DriveStorage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Step 7a: every row of the table in HANDOFF_ADDITIONS.md B. */
class GoogleStorageTest {
    private val gb = 1L shl 30
    private val mb = 1L shl 20
    private val now = 1_800_000_000_000L

    private fun storage(used: Long, limit: Long?, mine: Long?, ago: Long = 0) = DriveStorage(DriveQuota(used = used, limit = limit), mine, now - ago * 60_000)
    private fun room(s: DriveStorage?, problem: DriveBackupsProblem? = null, connected: Boolean = true) = googleRoom(s, problem, connected, now)
    private fun GoogleRoom.sizes() = legend.map { it.size }

    @Test
    fun theNumbers() {
        val r = room(storage(60 * gb, 100 * gb, 38 * gb))
        assertEquals("60 GB of 100 GB used", r.line)
        assertEquals(listOf("This backup", "Everything else", "Free"), r.legend.map { it.kind.label })
        assertEquals(listOf("38 GB", "22 GB", "40 GB"), r.sizes())
        assertEquals(listOf(RoomPiece(RoomKind.BACKUP, 0.38f), RoomPiece(RoomKind.OTHERS, 0.22f)), r.bar)
        assertNull(r.below); assertNull(r.button)
        assertEquals("Google storage, 60 GB of 100 GB used, This backup 38 GB, Everything else 22 GB, Free 40 GB.", r.spoken)
    }

    @Test
    fun beforeTheFirstNumbers() {
        val r = room(null)
        assertEquals("Checking…", r.line)
        assertEquals(emptyList(), r.bar, "the empty bar")
        assertEquals(listOf("", "", ""), r.sizes())
        assertEquals("Google storage, Checking….", r.spoken)
    }

    @Test
    fun countingIsNeverZero() {
        val r = room(storage(60 * gb, 100 * gb, null))
        assertEquals("60 GB of 100 GB used", r.line)
        assertEquals(listOf("Counting…", "Counting…", "40 GB"), r.sizes())
        assertEquals(listOf(RoomPiece(RoomKind.OTHERS, 0.6f)), r.bar, "one grey piece")
    }

    @Test
    fun noLimitHasNoBarAndNoFree() {
        val r = room(storage(250 * gb, null, 38 * gb))
        assertEquals("250 GB used, no limit", r.line)
        assertEquals(listOf("38 GB", "212 GB"), r.sizes())
        assertNull(r.bar)
    }

    @Test
    fun nearlyFullAndFull() {
        val nearly = room(storage(100 * gb - 640 * mb, 100 * gb, 38 * gb))
        assertEquals("Nearly full, 640 MB free" to Tone.WARN, nearly.line to nearly.tone)
        assertEquals("Make room in Gmail, Google Photos or Google Drive.", nearly.below)
        assertEquals("640 MB", nearly.sizes().last())
        assertEquals(Tone.NEUTRAL, room(storage(99 * gb, 100 * gb, 38 * gb)).tone, "1 GB is not under 1 GB")
        val full = room(storage(100 * gb, 100 * gb, 38 * gb))
        assertEquals("Full" to Tone.ERROR, full.line to full.tone)
        assertEquals(listOf("38 GB", "62 GB", "None"), full.sizes())
        assertEquals("Nothing new is backed up until there is room. Make room in Gmail, Google Photos or Google Drive.", full.below)
        assertNull(full.button)
    }

    @Test
    fun notReached() {
        val none = room(null, DriveBackupsProblem.UNREACHABLE, connected = false)
        assertEquals(GoogleRoom("No internet", below = "The numbers come from Google.", button = RoomButton.TRY_AGAIN), none)
        assertEquals("Google Drive isn't answering", room(null, DriveBackupsProblem.UNREACHABLE).line)
        val old = room(storage(60 * gb, 100 * gb, 38 * gb, ago = 12), DriveBackupsProblem.UNREACHABLE, connected = false)
        assertEquals("60 GB of 100 GB used", old.line)
        assertEquals("No internet. Checked 12 minutes ago.", old.below)
        assertEquals("Try again", old.button?.label)
        assertEquals("Google Drive isn't answering. Checked 12 minutes ago.", room(storage(60 * gb, 100 * gb, 38 * gb, ago = 12), DriveBackupsProblem.UNREACHABLE).below)
    }

    @Test
    fun signedOutShowsNoOldNumbers() {
        val r = room(storage(60 * gb, 100 * gb, 38 * gb), DriveBackupsProblem.SIGNED_OUT)
        assertEquals(GoogleRoom("Sign in to Google again", below = "To see how full it is.", button = RoomButton.SIGN_IN), r)
        assertEquals("Sign in", r.button?.label)
        assertEquals(r, room(null, DriveBackupsProblem.SIGNED_OUT))
    }

    @Test
    fun failed() {
        assertEquals(GoogleRoom("Couldn't check", below = "Something went wrong.", button = RoomButton.TRY_AGAIN), room(null, DriveBackupsProblem.FAILED))
        val r = room(storage(60 * gb, 100 * gb, 38 * gb, ago = 12), DriveBackupsProblem.FAILED)
        assertEquals("60 GB of 100 GB used", r.line)
        assertEquals("Couldn't check just now. These numbers are from 12 minutes ago.", r.below)
        assertEquals("Try again", r.button?.label)
    }

    @Test
    fun aVerySmallPieceCanStillBeSeen() {
        val r = room(storage(60 * gb, 100 * gb, 1))
        assertTrue(r.bar!!.first().share >= MIN_BAR_SHARE)
        assertEquals("0 KB", room(storage(60 * gb, 100 * gb, 0)).sizes().first(), "nothing there yet, and that is known")
        assertEquals(1, room(storage(60 * gb, 100 * gb, 0)).bar!!.size)
    }

    @Test
    fun howLongAgo() {
        assertEquals("just now", agoWords(now, now))
        assertEquals("just now", agoWords(now + 5_000, now), "the clock was set back")
        assertEquals("1 minute ago", agoWords(now - 60_000, now))
        assertEquals("59 minutes ago", agoWords(now - 59 * 60_000, now))
        assertEquals("1 hour ago", agoWords(now - 60 * 60_000, now))
        assertEquals("3 hours ago", agoWords(now - 200 * 60_000, now))
    }

    /** Owner's words (2026-12-29), right after the part about Google Drive. */
    @Test
    fun thePrivacyPolicySaysThatGoogleIsAsked() {
        val backup = PrivacyPolicyText.sections.single { it.heading == "Backup" }.paragraphs
        assertEquals(
            "If you back up to Google Drive, Cairn asks Google how much storage your account has and how much is used, so it can show you how full it is. This is not sent to us or anyone else.",
            backup[backup.indexOfFirst { it.startsWith("Google Drive backup:") } + 1],
        )
    }
}
