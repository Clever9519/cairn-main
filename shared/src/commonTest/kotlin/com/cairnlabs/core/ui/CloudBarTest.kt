package com.cairnlabs.core.ui

import com.cairnlabs.core.backup.auto.ChosenDownloads
import com.cairnlabs.core.backup.auto.CloudFailed
import com.cairnlabs.core.backup.auto.CloudItem
import com.cairnlabs.core.backup.auto.CloudReason
import com.cairnlabs.core.backup.auto.CloudSeveral
import com.cairnlabs.core.backup.auto.CloudSource
import com.cairnlabs.core.backup.auto.CloudState
import com.cairnlabs.core.backup.auto.DownloadState
import com.cairnlabs.core.format.ObjectId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** docs/PLAN_CLOUD_3.md, 3.12: both tables, row by row. */
class CloudBarTest {
    private val mb = 1024L * 1024
    private val gb = 1024L * mb
    private val item = CloudItem(ObjectId.of(ByteArray(16) { 1 }), "pier.jpg", 1, (3.4 * mb).toLong() + 1)
    private val look = "You see a small preview."

    private fun bar(state: CloudState?, folder: Boolean = false, preview: Boolean = true, cancelled: Boolean = false) = cloudBar(state, folder, preview, cancelled)

    /** Title, line, button and action, as the table has them. */
    private fun row(b: CloudBar?): List<Any?> = listOf(b?.title, b?.line, b?.button, b?.action)

    private fun stopped(why: CloudReason, preview: Boolean = true) = bar(CloudState.Stopped(item, why), preview = preview).also { assertNull(it?.progress) }

    @Test
    fun whileItOpensAndOnceItIsThere() {
        assertNull(bar(null))
        val loading = bar(CloudState.Loading(item, (1.25 * mb).toLong(), item.size, CloudSource.Drive))!!
        assertEquals(listOf<Any?>("Encrypted cloud", "Opening, 1.2 of 3.4 MB", "Cancel", CloudAction.CANCEL), row(loading))
        assertEquals(1.25f / 3.4f, loading.progress!!, 0.001f)
        assertEquals("Encrypted folder", bar(CloudState.Loading(item, 0, item.size, CloudSource.Folder("SD card")))!!.title)

        // Right at the start it is the same bar; after Cancel it is the small preview.
        assertEquals(listOf<Any?>("Encrypted cloud", "Opening, 0 of 3.4 MB", "Cancel", CloudAction.CANCEL), row(bar(CloudState.Preview(item, true))))
        assertEquals(0f, bar(CloudState.Preview(item, true))!!.progress)
        assertEquals(listOf<Any?>("Small preview", null, "Open", CloudAction.OPEN), row(bar(CloudState.Preview(item, true), cancelled = true)))
        assertEquals("Encrypted folder", bar(CloudState.Preview(item, false), folder = true, preview = false, cancelled = true)!!.title, "there is no preview to speak of")

        assertNull(bar(CloudState.Shown(item, smallerCopy = false)))
        assertNull(bar(CloudState.Shown(item, smallerCopy = true)))
        assertEquals(
            listOf<Any?>("Encrypted cloud", "Couldn't download. Try again.", "Try again", CloudAction.TRY_AGAIN),
            row(bar(CloudState.Shown(item, smallerCopy = false, notKept = true))),
        )
        assertEquals(listOf<Any?>("Downloaded to this phone", null, null, null), row(bar(CloudState.Kept(item))))
    }

    @Test
    fun everyReasonHasItsOwnWords() {
        val again = listOf<Any?>("Try again", CloudAction.TRY_AGAIN)
        val rows = listOf(
            CloudReason.NoInternet to listOf<Any?>("No internet", look) + again,
            CloudReason.DriveNotAnswering to listOf<Any?>("Google Drive isn't answering", look) + again,
            CloudReason.WaitsForWifi(59 * mb + 300) to listOf<Any?>("Waiting for Wi-Fi", "This is 59 MB.", "Use mobile data", CloudAction.USE_MOBILE_DATA),
            CloudReason.SignIn("a@example.com") to listOf<Any?>("Sign in to Google again", "To open your encrypted backup.", "Sign in", CloudAction.SIGN_IN),
            CloudReason.DriveOff to listOf<Any?>("Google Drive backup is off", "Turn it on to open this.", "Turn on", CloudAction.TURN_ON),
            CloudReason.OtherAccount("b@example.com") to listOf<Any?>("In another Google account", "It was backed up with b@example.com.", null, null),
            CloudReason.OtherAccount(null) to listOf<Any?>("In another Google account", null, null, null),
            CloudReason.FolderNotReachable("SD card") to listOf<Any?>("The backup folder can't be reached", "Choose it again to open this.", "Choose folder", CloudAction.CHOOSE_FOLDER),
            CloudReason.NoSpace(gb, 640 * mb) to listOf<Any?>("Not enough space", "Needs 1 GB, 640 MB free.", "See storage", CloudAction.SEE_STORAGE),
            CloudReason.Damaged to listOf<Any?>("This copy can't be opened", look) + again,
            CloudReason.Nowhere to listOf<Any?>("Not in any backup", "Only the small preview is left.", "Delete", CloudAction.DELETE),
            CloudReason.NotHereYet to listOf<Any?>("Not here yet", "Another phone is still backing it up.") + again,
            CloudReason.RemovedFromBackup to listOf<Any?>("This phone was removed from the backup", look, null, null),
        )
        for ((why, expected) in rows) {
            assertEquals(expected, row(stopped(why)), "$why")
            // Without a preview nothing is said of one, and the rest stays.
            val bare = row(stopped(why, preview = false))
            assertEquals(expected.map { if (it == look || it == "Only the small preview is left.") null else it }, bare, "$why")
        }
    }

    @Test
    fun itsTimes() {
        val opening = bar(CloudState.Loading(item, 0, item.size, CloudSource.Drive))!!
        assertFalse(opening.isUp(photo = true, sinceMs = 799))
        assertTrue(opening.isUp(photo = true, sinceMs = 800))
        assertTrue(opening.isUp(photo = false, sinceMs = 0), "a video, a file and a recording say it at once")
        val done = bar(CloudState.Kept(item))!!
        assertTrue(done.isUp(photo = true, sinceMs = 1_999))
        assertFalse(done.isUp(photo = true, sinceMs = 2_000))
        assertTrue(stopped(CloudReason.NoInternet)!!.isUp(photo = true, sinceMs = 0))
        assertTrue(bar(CloudState.Preview(item, true), cancelled = true)!!.isUp(photo = true, sinceMs = 0))
    }

    @Test
    fun sizesAreShortAndNeverSayLessThanIsNeeded() {
        assertEquals(listOf("1 KB", "640 MB", "3.4 MB", "10 MB", "1 GB", "2.3 GB", "26 GB"), listOf(300, 640 * mb, (3.45 * mb).toLong(), 10 * mb + 9, gb, (2.31 * gb).toLong(), 26 * gb).map { CloudText.size(it) })
        assertEquals("Needs 1.1 GB, 1 GB free.", CloudText.needs(gb + 1, gb), "not the same number twice")
        assertEquals("Needs 1 GB, 1,023 MB free.", CloudText.needs(gb - 1, gb - 1))
        assertEquals("12 of 59 MB", CloudText.partOf(12 * mb + 5, 59 * mb))
        assertEquals("0.2 of 1.4 GB", CloudText.partOf(300 * mb, (1.45 * gb).toLong()), "both in one unit")
        assertEquals("3 of 40 KB", CloudText.partOf(3 * 1024, 40 * 1024))
        assertEquals("0 of 0 KB", CloudText.partOf(5, 0))
    }

    @Test
    fun severalAtOnce() {
        assertEquals("Getting 2 of 5", CloudText.getting(CloudSeveral.Fetching(1, 5, 0, 9)))
        assertEquals("Getting 5 of 5", CloudText.getting(CloudSeveral.Fetching(5, 5, 9, 9)))
        assertNull(CloudText.getting(CloudSeveral.Fetching(0, 0, 0, 0)))
        assertEquals("Not enough space for all of them. Needs 2 GB, 640 MB free.", CloudText.noSpaceForAll(2 * gb, 640 * mb))

        fun failed(vararg why: CloudReason) = why.map { CloudFailed(item, it) }
        assertNull(CloudText.gotSeveral(5, emptyList()))
        assertEquals("3 ready. 2 couldn't be opened.", CloudText.gotSeveral(3, failed(CloudReason.NoInternet, CloudReason.Damaged)))
        assertEquals("No internet.", CloudText.gotSeveral(0, failed(CloudReason.NoInternet)))
        assertEquals("None of them could be opened. No internet.", CloudText.gotSeveral(0, failed(CloudReason.NoInternet, CloudReason.NoInternet)))
        assertEquals("None of them could be opened.", CloudText.gotSeveral(0, failed(CloudReason.NoInternet, CloudReason.Damaged)))
    }

    @Test
    fun whatCameOfDownloadingTheChosen() {
        val other = CloudFailed(item, CloudReason.OtherAccount("b@example.com"))
        assertEquals("Couldn't download. Try again.", CloudText.chosen(ChosenDownloads(0, 0, emptyList(), failed = true)))
        assertEquals("Not enough space for all of them. Needs 26 GB, 11 GB free.", CloudText.chosen(ChosenDownloads(0, 1, emptyList(), noSpace = DownloadState.NoSpace(26 * gb, 11 * gb))))
        assertEquals("1 item is downloading.", CloudText.chosen(ChosenDownloads(1, 4, emptyList())))
        assertEquals("1,200 items are downloading. 2 can't be downloaded.", CloudText.chosen(ChosenDownloads(1_200, 0, listOf(other, other))))
        assertEquals("It can't be downloaded. In another Google account.", CloudText.chosen(ChosenDownloads(0, 0, listOf(other))))
        assertEquals("2 can't be downloaded.", CloudText.chosen(ChosenDownloads(0, 3, listOf(other, CloudFailed(item, CloudReason.Nowhere)))))
        assertEquals("Already on this phone.", CloudText.chosen(ChosenDownloads(0, 3, emptyList())))
        assertNull(CloudText.chosen(ChosenDownloads(0, 0, emptyList())))
    }
}
