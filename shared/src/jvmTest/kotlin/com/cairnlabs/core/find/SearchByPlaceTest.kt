package com.cairnlabs.core.find

import com.cairnlabs.core.backup.auto.CloudVault
import com.cairnlabs.core.backup.auto.DeviceSync
import com.cairnlabs.core.backup.auto.DownloadQueue
import com.cairnlabs.core.backup.auto.DownloadState
import com.cairnlabs.core.backup.set.ArrivingFiles
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestDrive
import com.cairnlabs.core.files.FilesLibrary
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.gallery.GalleryView
import com.cairnlabs.core.gallery.Shelf
import com.cairnlabs.core.ui.VaultTab
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** docs/PLAN_CLOUD_3.md, job 3: a search says how many are here and how many in the cloud, and downloads nothing. */
class SearchByPlaceTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val red = ItemSearch.terms("red")

    @Test
    fun aSearchCountsBothPlaces() {
        val c = CloudVault()
        fun some(kind: Long, here: Int, away: Int) {
            repeat(here) { c.add(kind, caption = "red") }
            repeat(away) { c.send(c.add(kind, caption = "red")) }
            c.add(kind, caption = "blue")
            c.send(c.add(kind, caption = "blue"))
        }
        some(ItemV2.MEDIA_PHOTO, 2, 3)
        some(ItemV2.MEDIA_VIDEO, 1, 1)
        some(ItemV2.MEDIA_FILE, 0, 2)
        some(ItemV2.MEDIA_AUDIO, 1, 0)
        // Always on the phone, also while its file is still to come (rule 9).
        c.send(c.add(ItemV2.MEDIA_NOTE, caption = "red"))
        val view = GalleryView()
        view.cloud.tell(c.whereabouts().also { it.look() }.places)
        val found = ItemSearch.countsByPlace(c.vault.items, red, { "" }, view.cloud::isInCloud)
        assertEquals(mapOf(VaultTab.PHOTOS to Found(3, 4), VaultTab.AUDIO to Found(1, 0), VaultTab.FILES to Found(0, 2), VaultTab.NOTES to Found(1, 0)), found)
        val plain = ItemSearch.counts(c.vault.items, red) { "" }
        assertEquals(found.mapValues { it.value.all }, plain)
        assertEquals(plain.keys.toList(), found.keys.toList(), "in the order of the tabs")
        // What the tab itself then shows.
        val files = FilesLibrary(c.vault, c.now, view = view.files).also { it.setSearch(red) }
        assertEquals(0 to 2, files.rows.size to files.shelfPage.more)
        files.setShelf(Shelf.CLOUD)
        assertEquals(2, files.rows.size)
        c.vault.lock()
    }

    /** With the queue there as in the app, a Drive that fails every request, and a disk that refuses. */
    @Test
    fun aSearchAsksForNothing() {
        val c = CloudVault()
        val drive = TestDrive().apply { before = { call, name -> throw AssertionError("Drive is asked: $call $name") } }
        val sync = DeviceSync(c.sets, c.states, { _, _, _ -> drive }, { SyncDevice("A", SyncDevice.ANDROID, 0, 0) }, c.now)
        val queue = assertNotNull(DownloadQueue.of(c.vault, sync, BackupSetStore(c.noBackup), ArrivingFiles(c.disk), c.states, { it() }, { it() }, on = true))
        repeat(3) { c.send(c.add(ItemV2.MEDIA_FILE, caption = "red")) }
        c.add(ItemV2.MEDIA_FILE, caption = "red")
        val view = GalleryView()
        view.cloud.tell(c.whereabouts().also { it.look() }.places)
        val files = FilesLibrary(c.vault, c.now, view = view.files)
        c.disk.closed = true
        c.noBackup.closed = true
        for ((shelf, size) in listOf(Shelf.PHONE to 1, Shelf.CLOUD to 3, Shelf.ALL to 4)) {
            files.setShelf(shelf)
            files.setSearch(red)
            assertEquals(size, files.rows.size)
            files.setSearch(emptyList())
        }
        assertEquals(Found(1, 3), ItemSearch.countsByPlace(c.vault.items, red, { "" }, view.cloud::isInCloud)[VaultTab.FILES])
        assertEquals(DownloadState.None, queue.state)
        c.disk.closed = false
        c.noBackup.closed = false
        c.vault.lock()
    }
}
