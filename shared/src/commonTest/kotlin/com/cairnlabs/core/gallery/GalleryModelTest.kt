package com.cairnlabs.core.gallery

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.ui.duration
import com.cairnlabs.core.ui.noteMenuLabel
import com.cairnlabs.core.viewer.PhotoResult
import com.cairnlabs.core.viewer.ViewerModel
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P6.1: the gallery's order, loading, missing thumbnails and delete, with a real vault in memory. */
class GalleryModelTest {

    private lateinit var fs: MemoryFileSystem
    private lateinit var vault: UnlockedVaultV2
    private val source = FakeSource()
    private val queued = ArrayDeque<() -> Unit>()
    private val mainQueue = ArrayDeque<() -> Unit>()
    private var inline = true
    private var mainInline = true
    private val thumbBytes = AppVaults.content(600, seed = 4)

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        vault = AppVaults.create(fs)
    }

    @AfterTest
    fun tearDown() = vault.close()

    // ---- P10.4: the backup reminder card ---------------------------------------------

    private val day = 86_400_000L
    private val photoAdded = 1_000_000_000_000L

    private fun reminderModel(view: GalleryView = GalleryView()) =
        GalleryModel(vault, source, { it() }, { it() }, { v, item -> v.setThumbnail(item.id, thumbBytes); true }, noThumbnail, now = { clock }, view = view)

    private fun reminderVault(days: Long = 30, ageDays: Long = 4) {
        add(photoAdded, photoAdded)
        clock = photoAdded + ageDays * day
        vault.setAreaSettings(com.cairnlabs.core.backup.BackupReminder.withDays(vault.manifest.areaSettings, days))
    }

    @Test
    fun dueWhenNeverBackedUpAfterGrace() {
        reminderVault()
        val m = reminderModel()
        assertTrue(m.backupDue)
        assertTrue(m.neverBackedUp)
        assertEquals("Never backed up", m.lastBackupText)
    }

    @Test
    fun notDueWhenOff() {
        reminderVault(days = 0)
        assertFalse(reminderModel().backupDue)
    }

    @Test
    fun closeLastsForThisView() { // Review Focus 4
        reminderVault()
        val view = GalleryView()
        val m1 = reminderModel(view)
        assertTrue(m1.backupDue)
        m1.closeBackupReminder()
        assertFalse(m1.backupDue)
        assertFalse(reminderModel(view).backupDue, "Settings and back: same view, still closed")
        m1.refresh()
        assertFalse(m1.backupDue, "a refresh does not bring it back")
        assertTrue(reminderModel(GalleryView()).backupDue, "after a lock the app makes a new view")
    }

    @Test
    fun backupClearsIt() {
        reminderVault()
        val m = reminderModel()
        assertTrue(m.backupDue)
        vault.setLastBackupAt(clock)
        m.refresh()
        assertFalse(m.backupDue)
        assertFalse(m.neverBackedUp)
        assertEquals("Last backup today", m.lastBackupText)
    }

    /** P10.7d: an automatic backup counts as a last backup, the sealed date 40 days old. */
    @Test
    fun anAutomaticBackupCountsAsALastBackup() {
        reminderVault(ageDays = 40)
        vault.setLastBackupAt(photoAdded - 1)
        var auto = 0L
        val m = GalleryModel(
            vault, source, { it() }, { it() }, { v, item -> v.setThumbnail(item.id, thumbBytes); true }, noThumbnail,
            now = { clock }, lastAutoBackupAt = { auto },
        )
        assertTrue(m.backupDue, "only the sealed date: due")
        auto = clock - day
        m.refresh()
        assertFalse(m.backupDue)
        assertFalse(m.neverBackedUp)
        assertEquals("Last backup yesterday", m.lastBackupText)
    }

    @Test
    fun anAutomaticBackupAloneEndsNeverBackedUp() {
        reminderVault(ageDays = 40)
        val m = GalleryModel(
            vault, source, { it() }, { it() }, { v, item -> v.setThumbnail(item.id, thumbBytes); true }, noThumbnail,
            now = { clock }, lastAutoBackupAt = { clock - day },
        )
        assertFalse(m.neverBackedUp)
        assertFalse(m.backupDue)
        assertEquals("Last backup yesterday", m.lastBackupText)
    }

    // ---- P10.9: the trouble card ----------------------------------------------------------

    private fun troubleModel(view: GalleryView, trouble: () -> com.cairnlabs.core.backup.auto.BackupTrouble?) = GalleryModel(
        vault, source, { it() }, { it() }, { v, item -> v.setThumbnail(item.id, thumbBytes); true }, noThumbnail,
        now = { clock }, view = view, autoBackupTrouble = trouble,
    )

    private val driveFull = com.cairnlabs.core.backup.auto.BackupTrouble(
        com.cairnlabs.core.backup.auto.DestinationKind.DRIVE, com.cairnlabs.core.backup.set.Problem.FULL,
    )

    @Test
    fun troubleReplacesTheReminderCard() {
        reminderVault(ageDays = 40) // the reminder is due
        var trouble: com.cairnlabs.core.backup.auto.BackupTrouble? = null
        val m = troubleModel(GalleryView()) { trouble }
        assertEquals(null, m.trouble)
        assertTrue(m.backupDue, "no trouble: the reminder card")
        trouble = driveFull
        m.refresh()
        assertEquals(driveFull, m.trouble)
        assertFalse(m.backupDue, "the trouble card shows instead")
        trouble = null
        m.refresh()
        assertEquals(null, m.trouble)
        assertTrue(m.backupDue, "the trouble is over: the reminder is back")
    }

    // ---- P23.6: Get started and albums -------------------------------------------------

    @Test
    fun getStartedOpensClosedAndItsStateLastsForThisUnlockOnly() {
        val view = GalleryView()
        val m = troubleModel(view) { null }
        assertFalse(m.guideOpen)
        m.guideOpen = true
        m.guideAbout = com.cairnlabs.core.guide.GuideTask.PHOTO
        assertTrue(troubleModel(view) { null }.guideOpen, "a visit to Settings keeps it")
        m.guideOpen = false
        assertNull(m.guideAbout, "closing closes the line too")
        assertFalse(troubleModel(GalleryView()) { null }.guideOpen, "closed again at the next unlock")
    }

    /** P36.11: opened by itself it folds by itself, unless it was touched. */
    @Test
    fun getStartedFoldsByItselfUnlessItWasTouched() {
        val m = troubleModel(GalleryView()) { null }
        m.startGuidePeek()
        assertTrue(m.guideOpen)
        m.endGuidePeek()
        assertFalse(m.guideOpen)
        m.startGuidePeek()
        m.touchGuide()
        m.endGuidePeek()
        assertTrue(m.guideOpen, "a touch keeps it open")
    }

    /** P36.16, Owner's steps: all five, the cat, to Files, back to Photos. With the list open, and folded. */
    @Test
    fun getStartedStaysGoneAfterTheCat() {
        for (folded in listOf(false, true)) {
            val view = GalleryView()
            val m = troubleModel(view) { null }
            m.guideOpen = !folded
            m.guideAllSetShown()
            assertTrue(m.guideAllSet)
            assertFalse(m.guideOpen, "nothing to drop down again")
            m.guideAllSet = false // leaving Photos
            val back = troubleModel(view) { null }
            assertFalse(back.guideOpen)
            assertFalse(back.guideAllSet)
            // After a lock and unlock the view state is new.
            val unlocked = troubleModel(GalleryView()) { null }
            assertFalse(unlocked.guideOpen)
            assertFalse(unlocked.guideAllSet)
        }
    }

    @Test
    fun aFirstPhotoFromThePhonesOwnCameraCounts() {
        val m = troubleModel(GalleryView()) { null }
        assertFalse(m.guideHolds.cameraPhoto)
        addAs(ItemV2.MEDIA_PHOTO, ItemV2.SOURCE_PHONE_CAMERA)
        m.refresh()
        assertTrue(m.guideHolds.cameraPhoto, "never asked for a thing already done")
    }

    @Test
    fun getStartedReadsWhatTheAreaAlreadyHolds() {
        vault.commitIndex(vault.manifest.copy(generation = vault.manifest.generation + 1, wordsNotSaved = true))
        val m = troubleModel(GalleryView()) { null }
        assertEquals(com.cairnlabs.core.guide.GuideDone(), m.guideHolds)
        vault.markWordsSaved()
        addAs(ItemV2.MEDIA_PHOTO, ItemV2.SOURCE_IMPORT)
        addAs(ItemV2.MEDIA_VIDEO, ItemV2.SOURCE_VAULT_CAMERA)
        m.refresh()
        assertEquals(com.cairnlabs.core.guide.GuideDone(wordsSaved = true), m.guideHolds, "an import or a video is not a photo taken")
        addAs(ItemV2.MEDIA_PHOTO, ItemV2.SOURCE_VAULT_CAMERA)
        addAs(ItemV2.MEDIA_FILE, ItemV2.SOURCE_SCANNER)
        m.refresh()
        assertEquals(com.cairnlabs.core.guide.GuideDone(wordsSaved = true, cameraPhoto = true, scan = true), m.guideHolds)
    }

    /** P33.22, iPhone: automatic backup turned on in the Vault tab ticks its task when Photos comes back. */
    @Test
    fun getStartedAsksWhetherAutomaticBackupIsOn() {
        var on = false
        val m = GalleryModel(vault, source, { it() }, { it() }, { _, _ -> true }, noThumbnail, now = { clock }, autoBackupOn = { on })
        assertFalse(m.guideHolds.backupOn)
        on = true
        m.refresh()
        assertTrue(m.guideHolds.backupOn)
        assertFalse(troubleModel(GalleryView()) { null }.guideHolds.backupOn, "Android's screen adds it itself")
    }

    @Test
    fun whatIsAddedWhileAnAlbumIsFilledGoesIntoIt() {
        val before = addAs(ItemV2.MEDIA_PHOTO, ItemV2.SOURCE_IMPORT)
        val album = vault.createAlbum("Goa", 1L)
        val m = troubleModel(GalleryView()) { null }
        m.openAlbum(album.id)
        m.startAlbumFill(album.id)
        val photo = addAs(ItemV2.MEDIA_PHOTO, ItemV2.SOURCE_VAULT_CAMERA)
        m.added()
        assertEquals(listOf(photo), m.items.map { it.id }, "filed as it lands, and shown in the album")
        // A scan saved as a PDF is a file: albums hold none.
        val pdf = addAs(ItemV2.MEDIA_FILE, ItemV2.SOURCE_SCANNER)
        val video = addAs(ItemV2.MEDIA_VIDEO, ItemV2.SOURCE_VAULT_CAMERA)
        m.endAlbumFill()
        assertEquals(setOf(photo, video), vault.items.filter { album.id in it.albumIds }.map { it.id }.toSet())
        val later = addAs(ItemV2.MEDIA_PHOTO, ItemV2.SOURCE_SHARE_IN)
        m.added()
        val loose = vault.items.filter { it.albumIds.isEmpty() }.map { it.id }.toSet()
        assertEquals(setOf(before, pdf, later), loose, "what was there, the file, and what came after stay out")
    }

    @Test
    fun anAlbumDeletedWhileBeingFilledLeavesThePhotosOnTheGrid() {
        val album = vault.createAlbum("Goa", 1L)
        val m = troubleModel(GalleryView()) { null }
        m.startAlbumFill(album.id)
        vault.deleteAlbum(album.id)
        val photo = addAs(ItemV2.MEDIA_PHOTO, ItemV2.SOURCE_VAULT_CAMERA)
        m.added()
        assertEquals(listOf(photo), m.items.map { it.id })
    }

    private fun addAs(mediaType: Long, source: Long): ObjectId {
        val mime = when (mediaType) {
            ItemV2.MEDIA_PHOTO -> "image/jpeg"
            ItemV2.MEDIA_VIDEO -> "video/mp4"
            else -> "application/pdf"
        }
        return vault.addItem(NewItemV2(mediaType, mime, createdAt = 10, addedAt = 10, source = source), AppVaults.source(AppVaults.content(100)), null).id
    }

    @Test
    fun closingHidesItForThisUnlock() {
        reminderVault(ageDays = 40)
        val view = GalleryView()
        val m = troubleModel(view) { driveFull }
        assertEquals(driveFull, m.trouble)
        m.closeTrouble()
        assertEquals(null, m.trouble)
        assertFalse(m.backupDue, "the reminder does not take its place in this unlock")
        m.refresh()
        assertEquals(null, m.trouble, "a refresh does not bring it back")
        assertEquals(null, troubleModel(view) { driveFull }.trouble, "Settings and back: same view, still closed")
        assertEquals(driveFull, troubleModel(GalleryView()) { driveFull }.trouble, "after a lock the app makes a new view")
    }

    private fun add(createdAt: Long, addedAt: Long, thumb: Boolean = true, video: Boolean = false): ItemV2 =
        vault.addItem(
            NewItemV2(
                if (video) ItemV2.MEDIA_VIDEO else ItemV2.MEDIA_PHOTO,
                if (video) "video/mp4" else "image/jpeg",
                createdAt = createdAt, addedAt = addedAt, width = 10, height = 10,
                durationMs = if (video) 42_000 else 0,
            ),
            AppVaults.source(AppVaults.content(3_000)),
            if (thumb) thumbBytes else null,
        )

    private val noThumbnail = HashSet<ObjectId>()
    private var clock = 1_000L

    private fun model(make: (UnlockedVaultV2, ItemV2) -> Boolean = { v, item -> v.setThumbnail(item.id, thumbBytes); true }) =
        GalleryModel(vault, source, { if (inline) it() else queued += it }, { if (mainInline) it() else mainQueue += it }, make, noThumbnail, now = { clock }, view = takenView())

    /** Date taken, newest first: the grid's order before P32.6 made date added the default; these tests are about it. */
    private fun takenView() = GalleryView().apply { sort = GallerySort.TAKEN_NEWEST }

    /** P8.8: the vault has one worker thread, so the thumbnail pass must not be one long task on it. */
    /**
     * The S25 crash (2026-11-16): the grid slices the items by their months,
     * so the two must always come from the same moment. They are one value,
     * replaced whole; a reader holding the old one still has a matching pair.
     */
    @Test
    fun itemsAndTheirMonthsAreReplacedAsOne() {
        add(1, 1)
        val m = model()
        val before = m.arranged
        add(2, 2)
        add(3, 3)
        m.refresh()
        val after = m.arranged
        assertTrue(before !== after)
        for (a in listOf(before, after)) {
            assertEquals(a.items.size, a.sections.sumOf { it.count }, "the months cover exactly their own items")
            assertTrue(a.sections.all { it.start + it.count <= a.items.size })
        }
        assertEquals(1, before.items.size, "the old pair is unchanged")
        assertEquals(3, after.items.size)
    }

    @Test
    fun missingThumbnailsAreMadeOneTaskEachSoOtherWorkIsNotHeldUp() {
        add(1, 1, thumb = false)
        add(2, 2, thumb = false)
        val shown = add(3, 3)
        inline = false
        var made = 0
        val m = model { v, item -> made++; v.setThumbnail(item.id, thumbBytes); true }
        m.start()
        var got: ThumbnailLease<String>? = null
        m.requestThumbnail(shown.id) { got = it } // a tile on screen, asked for after the pass began
        assertEquals(2, queued.size, "one item is queued, not the whole pass")

        queued.removeFirst()()
        assertEquals(1, made)
        assertNull(got)
        queued.removeFirst()()
        assertEquals("thumb-${shown.id.toHex()}", got?.value, "the tile's thumbnail loads before the second one is made")
        assertEquals(1, made)
        queued.removeFirst()()
        assertEquals(2, made)
        // The third item already has a picture: its task only looks (P14.7), and makes nothing.
        while (queued.isNotEmpty()) queued.removeFirst()()
        assertEquals(2, made)
        assertTrue(m.items.all { vault.hasThumbnailPicture(it.id) })
    }

    @Test
    fun aGalleryThatWentAwayStopsMakingThumbnails() {
        repeat(3) { add(it.toLong() + 1, 1, thumb = false) }
        inline = false
        var made = 0
        val m = model { _, _ -> made++; false }
        m.start()
        queued.removeFirst()()
        m.dispose() // Settings opened
        while (queued.isNotEmpty()) queued.removeFirst()()
        assertEquals(1, made)
    }

    @Test
    fun anItemWhoseThumbnailCannotBeMadeIsNotTriedAgainWhileTheVaultIsOpen() {
        val broken = add(1, 1, thumb = false)
        val fine = add(2, 2, thumb = false)
        val tried = mutableListOf<ObjectId>()
        val make = { v: UnlockedVaultV2, item: ItemV2 ->
            tried += item.id
            if (item.id == broken.id) throw IllegalStateException("will not decode")
            v.setThumbnail(item.id, thumbBytes)
            true
        }
        model(make).start()
        assertEquals(setOf(broken.id, fine.id), tried.toSet())
        assertEquals(setOf(broken.id), noThumbnail)

        tried.clear()
        model(make).start() // the gallery came back from Settings
        assertTrue(tried.isEmpty(), "not decrypted again")
    }

    @Test
    fun newestFirstByCaptureDateFallingBackToTheDateAdded() {
        val old = add(createdAt = 1_000, addedAt = 9_000)
        val adopted = add(createdAt = 0, addedAt = 5_000) // a repair took it back in: no capture date
        val newest = add(createdAt = 8_000, addedAt = 2_000)
        assertEquals(listOf(newest.id, adopted.id, old.id), model().items.map { it.id })
    }

    @Test
    fun missingThumbnailsAreMadeAfterTheUnlockAndTheGridRefreshes() {
        val a = add(1, 1, thumb = false)
        add(2, 2, thumb = true)
        val m = model()
        assertFalse(vault.hasThumbnailPicture(a.id), "a placeholder (P14.7: every v2 item has a thumbnail container)")
        m.start()
        assertTrue(m.items.all { vault.hasThumbnailPicture(it.id) }, "filled in")
    }

    @Test
    fun aLockStopsMakingThumbnailsAtTheNextItem() {
        repeat(3) { add(it.toLong() + 1, 1, thumb = false) }
        var made = 0
        val m = model { v, item -> made++; v.lock(); runCatching { v.setThumbnail(item.id, thumbBytes) }; false }
        m.start()
        assertEquals(1, made)
        assertTrue(noThumbnail.isEmpty(), "a lock is not a thumbnail that cannot be made")
    }

    @Test
    fun aTileGetsItsLeaseAndACancelledLoadClosesItsOwn() {
        val item = add(1, 1)
        inline = false
        val m = model()
        var got: ThumbnailLease<String>? = null
        m.requestThumbnail(item.id) { got = it }
        queued.removeFirst()()
        assertEquals("thumb-${item.id.toHex()}", got!!.value)

        // Cancelled before the load ran: nothing is ever leased.
        val before = source.leased
        m.requestThumbnail(item.id) { error("cancelled") }()
        queued.removeFirst()()
        assertEquals(before, source.leased)

        // Cancelled after the load, before the tile got it: the lease goes back.
        mainInline = false
        val cancel = m.requestThumbnail(item.id) { error("cancelled") }
        queued.removeFirst()()
        cancel()
        mainQueue.removeFirst()()
        assertEquals(1, source.closed, "the late lease went back")
    }

    @Test
    fun selectedItemsAreDeletedAndTheSelectionClears() {
        val a = add(1, 1)
        val b = add(2, 2)
        val c = add(3, 3)
        val m = model()
        m.toggle(a.id)
        m.toggle(c.id)
        m.toggle(c.id)
        m.toggle(b.id)
        assertEquals(setOf(a.id, b.id), m.selection)
        m.deleteSelected()
        assertEquals(listOf(c.id), m.items.map { it.id })
        assertEquals(listOf(c.id), vault.items.map { it.id }, "gone from the vault, not just the screen")
        assertEquals(setOf(a.id, b.id), vault.recentlyDeleted.map { it.id }.toSet(), "kept in Recently deleted")
        assertTrue(m.selection.isEmpty())
        assertEquals(0, m.deleteFailures)
    }

    @Test
    fun deleteIsOneCommitDatedByTheClockAndTheBlobStaysReadable() {
        val a = add(1, 1)
        val b = add(2, 2)
        add(3, 3)
        clock = 7_777L
        val generation = vault.manifest.generation
        val m = model()
        var ok = false
        m.delete(listOf(a.id, b.id)) { ok = it }
        assertTrue(ok)
        assertEquals(generation + 1, vault.manifest.generation, "one commit for the whole batch")
        assertTrue(vault.recentlyDeleted.all { it.deletedAt == 7_777L })
        assertEquals(0, m.deleteFailures)
        assertTrue(AppVaults.readAll(vault, vault.recentlyDeleted.first { it.id == a.id }).isNotEmpty(), "still readable")
        assertEquals(listOf(a.id, b.id).toSet(), m.lastDeleted.toSet())
    }

    @Test
    fun undoBringsBackExactlyTheLastBatch() {
        val a = add(1, 1)
        val b = add(2, 2)
        val c = add(3, 3)
        val m = model()
        m.delete(listOf(a.id))
        m.delete(listOf(b.id, c.id))
        assertEquals(setOf(b.id, c.id), m.lastDeleted.toSet(), "replaced by the next delete")
        m.undoLastDelete()
        assertEquals(setOf(b.id, c.id), m.items.map { it.id }.toSet())
        assertEquals(listOf(a.id), vault.recentlyDeleted.map { it.id }, "the first delete is not undone")
        assertTrue(m.lastDeleted.isEmpty())
    }

    @Test
    fun aDeleteThatFailsKeepsTheEarlierUndo() {
        val a = add(1, 1)
        val b = add(2, 2)
        val m = model()
        m.delete(listOf(a.id))
        vault.deleteForGood(b.id) // gone behind the grid's back: moving it fails
        var ok: Boolean? = null
        m.delete(listOf(b.id)) { ok = it }
        assertEquals(false, ok)
        assertEquals(1, m.deleteFailures)
        assertEquals(listOf(a.id), m.lastDeleted, "the first delete can still be undone")
        m.undoLastDelete()
        assertEquals(listOf(a.id), m.items.map { it.id })
    }

    @Test
    fun theUndoBarClearsAndALockedVaultUndoesNothing() {
        val a = add(1, 1)
        val m = model()
        m.delete(listOf(a.id))
        m.clearUndo()
        assertTrue(m.lastDeleted.isEmpty())
        m.undoLastDelete()
        assertEquals(1, vault.recentlyDeleted.size, "nothing to undo after the bar timed out")

        add(2, 2)
        m.delete(listOf(vault.items.first().id))
        assertTrue(m.lastDeleted.isNotEmpty())
        vault.close()
        m.undoLastDelete() // must not throw, and forgets the batch
        assertTrue(m.lastDeleted.isEmpty())
    }

    @Test
    fun theGalleryKnowsHowManyItemsAreInRecentlyDeleted() {
        val a = add(1, 1)
        add(2, 2)
        val m = model()
        assertEquals(0, m.deletedCount)
        m.delete(listOf(a.id))
        assertEquals(1, m.deletedCount)
        vault.restore(listOf(a.id))
        m.refresh()
        assertEquals(0, m.deletedCount)
    }

    @Test
    fun aDeleteDoneElsewhereCanOfferTheUndoBar() {
        val a = add(1, 1)
        val m = model()
        vault.moveToRecentlyDeleted(listOf(a.id), 5_000L) // a note deleted in its own editor, say
        m.offerUndo(listOf(a.id))
        assertEquals(listOf(a.id), m.lastDeleted)
        m.undoLastDelete()
        assertEquals(listOf(a.id), m.items.map { it.id })
    }

    @Test
    fun disposeWipesTheGridsThumbnailsAndMemoryPressureClearsThem() {
        val m = model()
        m.trimMemory()
        assertEquals(1, source.clears)
        m.dispose()
        assertEquals(1, source.closes)
    }

    @Test
    fun videoBadges() {
        assertEquals("0:42", duration(42_000))
        assertEquals("12:05", duration(725_000))
        assertEquals("1:02:03", duration(3_723_000))
        assertEquals("Video", duration(0))
    }

    // ---- Notes and the viewer (P16.3) ------------------------------------------------

    private fun item(i: ItemV2) = vault.manifest.items.single { it.id == i.id }

    @Test
    fun setNoteCleansAndCommits() {
        val p1 = add(1_000, 1)
        model().setNote(p1.id, "  pier \n")
        assertEquals("pier", item(p1).caption)
    }

    @Test
    fun blankNoteRemovesIt() {
        val p1 = add(1_000, 1)
        vault.setCaption(p1.id, "pier")
        model().setNote(p1.id, " \n ")
        assertEquals("", item(p1).caption)
    }

    @Test
    fun unchangedNoteCommitsNothing() {
        val p1 = add(1_000, 1)
        vault.setCaption(p1.id, "pier")
        val gen = vault.manifest.generation
        var ok = false
        model().setNote(p1.id, "pier ") { ok = it }
        assertTrue(ok)
        assertEquals(gen, vault.manifest.generation)
    }

    @Test
    fun gridItemCarriesNewNote() {
        val p1 = add(1_000, 1)
        val m = model()
        m.setNote(p1.id, "pier")
        assertEquals("pier", m.items.single { it.id == p1.id }.caption)
    }

    @Test
    fun noteMenuLabelFollowsNote() {
        val p1 = add(1_000, 1)
        assertEquals("Add note", noteMenuLabel(p1))
        vault.setCaption(p1.id, "x")
        assertEquals("Edit note", noteMenuLabel(item(p1)))
    }

    // ---- Renaming (P21.24) -----------------------------------------------------------

    @Test
    fun setNameCleansAndCommits() {
        val p1 = add(1_000, 1)
        val m = model()
        m.setName(p1.id, "  Beach‮.jpg ")
        assertEquals("Beach.jpg", item(p1).originalName)
        assertEquals("Beach.jpg", m.items.single { it.id == p1.id }.originalName)
    }

    @Test
    fun blankNameRemovesIt() {
        val p1 = add(1_000, 1)
        vault.renameItem(p1.id, "Beach.jpg")
        model().setName(p1.id, " ")
        assertEquals("", item(p1).originalName)
    }

    @Test
    fun unchangedNameCommitsNothing() {
        val p1 = add(1_000, 1)
        vault.renameItem(p1.id, "Beach.jpg")
        val gen = vault.manifest.generation
        var ok = false
        model().setName(p1.id, "Beach.jpg") { ok = it }
        assertTrue(ok)
        assertEquals(gen, vault.manifest.generation)
    }

    @Test
    fun searchFindsTheNewName() {
        val p1 = add(1_000, 1)
        add(2_000, 2)
        val m = model()
        m.setName(p1.id, "Beach.jpg")
        m.setSearch(listOf("beach"))
        assertEquals(listOf(p1.id), m.items.map { it.id })
    }

    /** Review Focus 3: un-starring the photo on screen under the Favourites chip. */
    @Test
    fun unstarringCurrentUnderFavouritesMovesOn() {
        val a = add(3_000, 1); val b = add(2_000, 2); val c = add(1_000, 3)
        vault.setFavourite(listOf(a.id, b.id, c.id), true)
        val m = model()
        m.setFavouritesOnly(true)
        val v = ViewerModel<String>({ m.items }, 1, { PhotoResult.Failed }, { it() }, { it() })
        m.setFavourite(listOf(m.items[1].id), false)
        v.show(v.index)
        assertEquals(2, m.items.size)
        assertEquals(1, v.index)
        m.setFavourite(m.items.map { it.id }, false)
        v.show(v.index)
        assertNull(v.current)
    }

    /** Albums rework, Review Focus 2: moving the photo on screen out of the main grid. */
    @Test
    fun movingCurrentFromMainGridMovesOn() {
        val a = add(3_000, 1); val b = add(2_000, 2); val c = add(1_000, 3)
        val album = vault.createAlbum("X", 10)
        val m = model()
        val v = ViewerModel<String>({ m.items }, 1, { PhotoResult.Failed }, { it() }, { it() })
        assertEquals(listOf(a.id, b.id, c.id), m.items.map { it.id })
        m.addToAlbum(album.id, listOf(m.items[1].id))
        v.show(v.index)
        assertEquals(2, m.items.size)
        assertEquals(1, v.index)
        assertEquals(c.id, v.current?.id, "the viewer moves to the neighbouring photo")
        m.addToAlbum(album.id, m.items.map { it.id })
        v.show(v.index)
        assertNull(v.current)
    }

    private class FakeSource : ThumbnailSource<String> {
        var closed = 0
        var leased = 0
        var clears = 0
        var closes = 0
        override fun lease(id: ObjectId): ThumbnailLease<String> = also { leased++ }.let { object : ThumbnailLease<String> {
            override val value = "thumb-${id.toHex()}"
            override fun close() {
                closed++
            }
        } }
        override fun clear() {
            clears++
        }
        override fun close() {
            closes++
        }
    }
}
