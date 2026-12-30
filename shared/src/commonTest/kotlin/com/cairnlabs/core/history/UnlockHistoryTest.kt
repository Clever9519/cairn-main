package com.cairnlabs.core.history

import com.cairnlabs.core.backup.BackupReminder
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.InboxCapture
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.NoVaultReads
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.files.FilesLibrary
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.ThumbnailSource
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.protection.ProtectionModel
import com.cairnlabs.core.storage.StorageModel
import com.cairnlabs.core.ui.settingsOutline
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P17.5 (plan E4, E5; spec §23): a wrong guess is sealed into the inbox with no key, folded in at the next unlock,
 * merged into the area's one hidden history item with that unlock, and the small items deleted for good; both item
 * types show nowhere.
 */
class UnlockHistoryTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val t0 = 1_763_700_000_000
    private val unlockedAt = 1_763_800_000_000

    private fun lockedVault(): MemoryFileSystem = MemoryFileSystem().also { AppVaults.create(it).close() }

    /** [n] wrong guesses written while locked, one second apart from [from]. */
    private fun guesses(fs: MemoryFileSystem, n: Int, from: Long = t0) {
        for (i in 0 until n) assertTrue(HistoryInbox.recordWrongGuess(InboxWriterV2(fs), from + i * 1_000L))
    }

    /** [n] events sealed straight through the writer, past the queue's cap (as an older build, or many guesses, would leave them). */
    private fun rawGuesses(fs: MemoryFileSystem, n: Int, from: Long = t0) {
        for (i in 0 until n) {
            val event = HistoryCodec.encodeEvent(HistoryEvent(HistoryKind.WRONG_GUESS, from + i * 1_000L))
            InboxWriterV2(fs).save(InboxCapture(ItemV2.MEDIA_FILE, ItemV2.MIME_EVENT, ItemV2.SOURCE_INBOX, from + i * 1_000L), AppVaults.source(event), null)
        }
    }

    private fun waitingEvents(v: UnlockedVaultV2) = v.manifest.items.filter { it.mimeType == ItemV2.MIME_EVENT }
    private fun historyItems(v: UnlockedVaultV2) = v.manifest.items.filter { it.mimeType == ItemV2.MIME_HISTORY }

    // ---- The locked side --------------------------------------------------------------------------

    @Test
    fun aWrongGuessIsSealedIntoTheInboxWithNoKeyAndReadsNoVaultFile() {
        val fs = lockedVault()
        val guarded = NoVaultReads(fs)
        assertTrue(HistoryInbox.recordWrongGuess(InboxWriterV2(guarded), t0))
        assertTrue(guarded.touched.isEmpty(), "the locked side read ${guarded.touched}")
        assertEquals(2, fs.list("vault/inbox").size, "a thumbnail (the placeholder) and the event")
        assertTrue(fs.list("vault/inbox").none { it.endsWith(".tmp") })

        AppVaults.open(fs).use { v ->
            val event = v.manifest.items.single()
            assertEquals(ItemV2.MEDIA_FILE, event.mediaType)
            assertEquals(ItemV2.SOURCE_INBOX, event.source)
            assertEquals(ItemV2.MIME_EVENT, event.mimeType)
            assertEquals(16L, event.plaintextSize)
            assertEquals(t0, event.createdAt)
            assertEquals(HistoryEvent(HistoryKind.WRONG_GUESS, t0), HistoryCodec.decodeEvent(AppVaults.readAll(v, event)))
            assertEquals(0, v.foldedIn, "a wrong guess is not added while locked (E7, review M9)")
            assertTrue(fs.list("vault/inbox").isEmpty())
        }
    }

    @Test
    fun aWrongGuessWithTheInboxUnavailableWritesNothingAndSaysSoQuietly() {
        val fs = lockedVault()
        fs.delete("vault/inbox.pub")
        assertFalse(HistoryInbox.recordWrongGuess(InboxWriterV2(fs), t0), "swallowed: it returns false, it does not throw")
        assertTrue(fs.list("vault/inbox").isEmpty())
        assertFalse(HistoryInbox.recordWrongGuess(InboxWriterV2(MemoryFileSystem()), t0), "no vault at all")
    }

    // ---- The merge at unlock ------------------------------------------------------------------------

    @Test
    fun tenWrongGuessesThenAnUnlockGiveElevenEntriesAndNoEventItemsLeft() {
        val fs = lockedVault()
        guesses(fs, 10)
        AppVaults.open(fs).use { v ->
            assertEquals(10, waitingEvents(v).size, "the fold-in took them in as hidden items")
            assertTrue(UnlockHistory.mergeAtUnlock(v, unlockedAt, recordUnlock = true))

            val read = UnlockHistory.read(v)
            assertEquals(11, read.size)
            assertEquals(HistoryEvent(HistoryKind.UNLOCK, unlockedAt), read.first(), "newest first")
            assertEquals((0 until 10).map { t0 + (9 - it) * 1_000L }, read.drop(1).map { it.atMs })
            assertTrue(read.drop(1).all { it.kind == HistoryKind.WRONG_GUESS })

            assertTrue(waitingEvents(v).isEmpty(), "the event items are gone")
            val history = historyItems(v).single()
            assertEquals(ItemV2.MEDIA_FILE, history.mediaType)
            assertEquals(ItemV2.SOURCE_INBOX, history.source)
            assertEquals(1, v.manifest.items.size, "only the one hidden history item remains")
            assertEquals(0L, history.deletedAt, "deleted for good, not into Recently deleted")
            assertTrue(v.recentlyDeleted.isEmpty())
            assertEquals(1, fs.list("vault/files").size, "their containers are destroyed")
            assertEquals(1, fs.list("vault/thumbs").size)
            assertTrue(fs.list("vault/inbox").isEmpty())
            assertTrue(fs.list("vault/tmp").isEmpty())
        }
    }

    @Test
    fun theHistoryIsReplacedAtEachUnlockAndStaysOneItem() {
        val fs = lockedVault()
        guesses(fs, 2)
        AppVaults.open(fs).use { UnlockHistory.mergeAtUnlock(it, unlockedAt, true) }
        guesses(fs, 3, from = unlockedAt + 10_000)
        AppVaults.open(fs).use { v ->
            val first = historyItems(v).single().id
            UnlockHistory.mergeAtUnlock(v, unlockedAt + 100_000, true)
            val history = historyItems(v).single()
            assertTrue(history.id != first, "replaced")
            assertEquals(2 + 1 + 3 + 1, UnlockHistory.read(v).size)
            assertEquals(1, v.manifest.items.size)
            assertEquals(1, fs.list("vault/files").size, "the old history's container is gone")
        }
    }

    @Test
    fun theFiveHundredCapHoldsAndTheOldestGoFirst() {
        val fs = lockedVault()
        rawGuesses(fs, 505)
        AppVaults.open(fs).use { v ->
            assertEquals(505, waitingEvents(v).size)
            UnlockHistory.mergeAtUnlock(v, unlockedAt, true)
            val read = UnlockHistory.read(v)
            assertEquals(500, read.size)
            assertEquals(unlockedAt, read.first().atMs, "this unlock is the newest")
            assertEquals(t0 + 6 * 1_000L, read.last().atMs, "the six oldest guesses are gone")
            assertEquals(1, v.manifest.items.size)
            assertEquals(3 + 500 * 16L, historyItems(v).single().plaintextSize)
        }
    }

    @Test
    fun withTheSwitchOffWaitingEventsAreStillFoldedIntoTheHistoryButNoUnlockIsAdded() {
        val fs = lockedVault()
        AppVaults.open(fs).use { assertFalse(UnlockHistory.mergeAtUnlock(it, unlockedAt, recordUnlock = false), "nothing waiting, nothing written") }
        guesses(fs, 2)
        AppVaults.open(fs).use { v ->
            val generation = v.manifest.generation
            assertTrue(UnlockHistory.mergeAtUnlock(v, unlockedAt, recordUnlock = false))
            assertEquals(listOf(t0 + 1_000, t0), UnlockHistory.read(v).map { it.atMs })
            assertTrue(UnlockHistory.read(v).none { it.kind == HistoryKind.UNLOCK })
            assertTrue(waitingEvents(v).isEmpty(), "they never sit hidden for good")
            assertTrue(v.manifest.generation > generation)
        }
        AppVaults.open(fs).use { v ->
            val generation = v.manifest.generation
            assertFalse(UnlockHistory.mergeAtUnlock(v, unlockedAt, recordUnlock = false), "off, and nothing waiting: no commit")
            assertEquals(generation, v.manifest.generation)
        }
    }

    @Test
    fun aMergeCutShortByACrashIsRunAgainWithoutCountingAnythingTwice() {
        val fs = lockedVault()
        guesses(fs, 3)
        AppVaults.open(fs).use { v ->
            // What a crash after the history was written and before the event items were deleted leaves.
            val events = waitingEvents(v).map { HistoryCodec.decodeEvent(AppVaults.readAll(v, it))!! }
            val cutShort = HistoryCodec.encodeHistory(events + HistoryEvent(HistoryKind.UNLOCK, unlockedAt))
            v.addItem(
                NewItemV2(ItemV2.MEDIA_FILE, ItemV2.MIME_HISTORY, createdAt = unlockedAt, addedAt = unlockedAt, source = ItemV2.SOURCE_INBOX),
                AppVaults.source(cutShort), null,
            )
            assertEquals(3, waitingEvents(v).size)
            UnlockHistory.mergeAtUnlock(v, unlockedAt + 50_000, true)
            val read = UnlockHistory.read(v)
            assertEquals(3 + 1 + 1, read.size, "three guesses, the earlier unlock and this one: each once")
            assertEquals(1, historyItems(v).size)
            assertTrue(waitingEvents(v).isEmpty())
        }
    }

    @Test
    fun aBadHistoryItemReadsAsEmptyAndIsReplaced() {
        val fs = lockedVault()
        AppVaults.open(fs).use { v ->
            v.addItem(
                NewItemV2(ItemV2.MEDIA_FILE, ItemV2.MIME_HISTORY, createdAt = 1, addedAt = 1, source = ItemV2.SOURCE_INBOX),
                AppVaults.source(ByteArray(40) { 7 }), null,
            )
            assertEquals(emptyList(), UnlockHistory.read(v))
            UnlockHistory.mergeAtUnlock(v, unlockedAt, true)
            assertEquals(listOf(HistoryEvent(HistoryKind.UNLOCK, unlockedAt)), UnlockHistory.read(v))
            assertEquals(1, historyItems(v).size)
        }
    }

    @Test
    fun aMalformedWaitingEventIsDroppedAndDeleted() {
        val fs = lockedVault()
        val bad = InboxCapture(ItemV2.MEDIA_FILE, ItemV2.MIME_EVENT, ItemV2.SOURCE_INBOX, t0)
        InboxWriterV2(fs).save(bad, AppVaults.source(ByteArray(16) { 9 }), null)
        guesses(fs, 1)
        AppVaults.open(fs).use { v ->
            UnlockHistory.mergeAtUnlock(v, unlockedAt, true)
            assertEquals(listOf(HistoryKind.UNLOCK, HistoryKind.WRONG_GUESS), UnlockHistory.read(v).map { it.kind })
            assertTrue(waitingEvents(v).isEmpty())
        }
    }

    @Test
    fun clearHistoryDeletesTheHistoryItemForGood() {
        val fs = lockedVault()
        guesses(fs, 2)
        AppVaults.open(fs).use { v ->
            UnlockHistory.mergeAtUnlock(v, unlockedAt, true)
            assertEquals(3, UnlockHistory.read(v).size)
            assertTrue(UnlockHistory.clear(v))
            assertTrue(v.manifest.items.isEmpty())
            assertEquals(emptyList(), UnlockHistory.read(v))
            assertTrue(fs.list("vault/files").isEmpty())
            assertFalse(UnlockHistory.clear(v), "nothing left to clear")
        }
    }

    // ---- Hidden everywhere --------------------------------------------------------------------------

    private fun thumbs() = object : ThumbnailSource<String> {
        override fun lease(id: ObjectId): ThumbnailLease<String>? = null
        override fun clear() {}
        override fun close() {}
    }

    @Test
    fun theHiddenTypesShowInNoListOrCount() {
        val fs = lockedVault()
        val now = unlockedAt
        // A real photo and a real PDF, then history of both kinds.
        AppVaults.open(fs).use { v ->
            v.addItem(AppVaults.photo(addedAt = 1_000), AppVaults.source(AppVaults.content(500)), null)
            v.addItem(
                NewItemV2(ItemV2.MEDIA_FILE, "application/pdf", createdAt = 5, addedAt = 2_000, originalName = "Lease.pdf", source = ItemV2.SOURCE_IMPORT),
                AppVaults.source(AppVaults.content(300, seed = 3)), null,
            )
        }
        val before = AppVaults.open(fs).use { v ->
            val m = StorageModel(v, fs, { it() }, { it() }, now = { now }).also { it.load() }
            m.report!!
        }
        guesses(fs, 3)
        AppVaults.open(fs).use { v ->
            UnlockHistory.mergeAtUnlock(v, now, true)
        }
        guesses(fs, 2, from = t0 + 50_000) // events that wait beside the history are hidden too
        AppVaults.open(fs).use { v ->
            assertEquals(1, historyItems(v).size)
            assertEquals(2, waitingEvents(v).size)
            assertEquals(5, v.manifest.items.size)

            assertEquals(2, v.items.size, "items leaves them out")
            assertTrue(v.items.none { it.isHistoryItem })
            assertTrue(v.recentlyDeleted.isEmpty())

            val files = FilesLibrary(v, { now }).also { it.refresh() }
            assertEquals(1, files.total, "Files lists the PDF only")
            assertEquals(listOf("Lease.pdf"), files.rows.map { it.item.originalName })

            val gallery = GalleryModel(v, thumbs(), { it() }, { it() }, { _, _ -> false }, now = { now })
            assertEquals(1, gallery.items.size, "Photos shows the photo only")
            assertEquals(1, gallery.inScope)
            assertEquals(0, gallery.deletedCount, "Recently deleted's count")

            val storage = StorageModel(v, fs, { it() }, { it() }, now = { now }).also { it.load() }.report!!
            assertEquals(before.photos, storage.photos)
            assertEquals(before.files, storage.files)
            assertEquals(0, storage.others, "nothing is an unnamed other item")
            assertEquals(before.otherBytes, storage.otherBytes)
            assertEquals(0, storage.recentlyDeleted)
            assertEquals(before.thumbnailBytes, storage.thumbnailBytes, "Storage shows nothing new")
            assertEquals(before.onDisk, storage.onDisk, "not even the phone-space line")
        }
    }

    @Test
    fun historyChangesNeverTriggerTheBackupReminder() {
        val fs = lockedVault()
        val lastBackup = 1_700_000_000_000
        val later = lastBackup + 40L * 86_400_000
        AppVaults.open(fs).use { v ->
            v.addItem(AppVaults.photo(addedAt = lastBackup - 1_000), AppVaults.source(AppVaults.content(200)), null)
            BackupReminder.turnOnByDefault(v)
        }
        guesses(fs, 2, from = later - 5_000)
        AppVaults.open(fs).use { v ->
            UnlockHistory.mergeAtUnlock(v, later - 1_000, true)
            val days = v.manifest.areaSettings!!.backupReminderDays
            assertTrue(historyItems(v).single().addedAt > lastBackup, "the history is newer than the last backup")
            assertFalse(BackupReminder.due(lastBackup, days, v.items, later), "but it is not an item the reminder counts")
            v.addItem(AppVaults.photo(addedAt = later - 500), AppVaults.source(AppVaults.content(100, seed = 2)), null)
            assertTrue(BackupReminder.due(lastBackup, days, v.items, later), "a real new photo still does")
        }
    }

    @Test
    fun theAddedWhileLockedCardCountsPhotosAndNotWrongGuesses() {
        val fs = lockedVault()
        val photo = InboxCapture(ItemV2.MEDIA_PHOTO, "image/jpeg", ItemV2.SOURCE_VAULT_CAMERA, t0, 40, 30)
        InboxWriterV2(fs).save(photo, AppVaults.source(AppVaults.content(100)), null)
        guesses(fs, 3)
        InboxWriterV2(fs).save(photo.copy(createdAt = t0 + 1), AppVaults.source(AppVaults.content(100, seed = 4)), null)
        AppVaults.open(fs).use { v ->
            assertEquals(5, v.manifest.items.size)
            assertEquals(2, v.foldedIn, "two items were added while locked; the three guesses are hidden")
        }
    }

    @Test
    fun aFileOfTheUsersWithThatMimeTypeButNotMadeByTheInboxIsNotHidden() {
        val fs = lockedVault()
        AppVaults.open(fs).use { v ->
            val mine = v.addItem(
                NewItemV2(ItemV2.MEDIA_FILE, ItemV2.MIME_HISTORY, createdAt = 1, addedAt = 1, originalName = "x.bin", source = ItemV2.SOURCE_SHARE_IN),
                AppVaults.source(AppVaults.content(10)), null,
            )
            assertFalse(mine.isHistoryItem)
            assertEquals(listOf(mine.id), v.items.map { it.id })
            assertFalse(UnlockHistory.clear(v), "and Clear history leaves it alone")
            assertEquals(1, v.manifest.items.size)
        }
    }

    // ---- Every area behaves the same ------------------------------------------------------------------

    private val decoyPin = "58392047".encodeToByteArray()

    private fun withDecoy(): MemoryFileSystem {
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.create(fs).use { v ->
            RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 5 + 3).toByte() }).use { p -> v.setUpDecoy(decoyPin, p, AppVaults.hardware) }
        }
        return fs
    }

    @Test
    fun aDecoyKeepsItsOwnHistoryExactlyLikeAFirstVault() {
        val firstFs = lockedVault()
        guesses(firstFs, 2)
        val first = AppVaults.open(firstFs).use { v ->
            UnlockHistory.mergeAtUnlock(v, unlockedAt, true)
            UnlockHistory.read(v).map { it.kind }
        }

        val fs = withDecoy()
        // The decoy is unlocked last, so inbox.pub is its key: the wrong guesses that follow are sealed to the decoy.
        VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).close()
        guesses(fs, 2)
        VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).use { d ->
            assertEquals(2, waitingEvents(d).size)
            UnlockHistory.mergeAtUnlock(d, unlockedAt, true)
            assertEquals(first, UnlockHistory.read(d).map { it.kind }, "the same entries, the same way")
            assertEquals(1, d.manifest.items.size)
            assertTrue(d.items.isEmpty())
        }
        // The parent, opened later, has none of the decoy's own history: it was merged into the decoy's.
        AppVaults.open(fs).use { p ->
            assertTrue(p.manifest.items.none { it.isHistoryItem }, "nothing was left in the inbox for the parent")
        }
    }

    @Test
    fun aParentAddsTheWrongGuessesItFoldsInToItsDecoysHistoryToo() {
        val fs = withDecoy()
        VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).close() // the decoy is the area opened last
        guesses(fs, 2)
        AppVaults.open(fs).use { p ->
            val before = p.manifest.generation
            assertTrue(UnlockHistory.mergeAtUnlock(p, unlockedAt, true))
            assertEquals(3, UnlockHistory.read(p).size, "the parent: two guesses and its unlock")
            assertTrue(p.items.isEmpty(), "and its lists show nothing new")
            assertEquals(before + 1, p.manifest.generation, "review M5: the new history in and the events out, one index commit")
        }
        // Whoever is forced into the decoy sees the same two guesses, and never the parent's unlock (review I1).
        VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).use { d ->
            val read = UnlockHistory.read(d)
            assertEquals(listOf(HistoryKind.WRONG_GUESS, HistoryKind.WRONG_GUESS), read.map { it.kind })
            assertEquals(listOf(t0 + 1_000, t0), read.map { it.atMs })
            assertEquals(1, d.manifest.items.size)
            assertTrue(d.items.isEmpty())
            UnlockHistory.mergeAtUnlock(d, unlockedAt + 1, true)
            assertEquals(3, UnlockHistory.read(d).size, "its own unlock joins them")
        }
    }

    @Test
    fun aMirrorRunAgainAfterACrashCountsEachEntryOnceInBothHistories() {
        val fs = withDecoy()
        VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).close()
        guesses(fs, 2)
        AppVaults.open(fs).use { UnlockHistory.mergeAtUnlock(it, unlockedAt, true) }
        // As if the parent's commit had been lost after the decoy was written: the same two guesses are folded in again.
        VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).close()
        guesses(fs, 2)
        AppVaults.open(fs).use { p ->
            UnlockHistory.mergeAtUnlock(p, unlockedAt + 10, true)
            assertEquals(2 + 1 + 1, UnlockHistory.read(p).size, "two guesses once, two unlocks")
        }
        VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).use { d ->
            assertEquals(2, UnlockHistory.read(d).size, "the decoy's entries are not doubled")
            assertEquals(1, d.manifest.items.size)
        }
    }

    // ---- Review C1: once per unlocked vault instance ------------------------------------------------------

    @Test
    fun theGalleryComposingAgainNeverRecordsAnotherUnlock() {
        val fs = lockedVault()
        guesses(fs, 2)
        AppVaults.open(fs).use { v ->
            v.armUnlockNote(unlockedAt)
            assertTrue(UnlockHistory.afterUnlock(v, fallbackMs = unlockedAt + 999_000, recordUnlock = true))
            val generation = v.manifest.generation
            val history = historyItems(v).single().id
            // Settings, Storage, Recently deleted, Backup and back to Photos: the pass runs again each time.
            repeat(5) { assertFalse(UnlockHistory.afterUnlock(v, unlockedAt + 1_000_000L * (it + 1), true)) }
            assertEquals(generation, v.manifest.generation, "not a single index commit")
            assertEquals(history, historyItems(v).single().id)
            val read = UnlockHistory.read(v)
            assertEquals(3, read.size)
            assertEquals(1, read.count { it.kind == HistoryKind.UNLOCK })
            assertEquals(unlockedAt, read.first().atMs, "the time taken at hand-over, not when Photos drew")
        }
        // The next unlocked instance records its own, once.
        AppVaults.open(fs).use { v ->
            assertTrue(UnlockHistory.afterUnlock(v, unlockedAt + 5_000, true))
            assertFalse(UnlockHistory.afterUnlock(v, unlockedAt + 6_000, true))
            assertEquals(2, UnlockHistory.read(v).count { it.kind == HistoryKind.UNLOCK })
        }
    }

    @Test
    fun theFirstArmedTimeWinsAndTheSwitchOffRecordsNoUnlockButStillMerges() {
        val fs = lockedVault()
        guesses(fs, 1)
        AppVaults.open(fs).use { v ->
            v.armUnlockNote(7_000)
            v.armUnlockNote(9_000)
            assertEquals(7_000, v.unlockNoteAt())
            assertTrue(UnlockHistory.afterUnlock(v, 1, recordUnlock = false), "the waiting guess is merged")
            assertTrue(UnlockHistory.read(v).none { it.kind == HistoryKind.UNLOCK })
            assertFalse(UnlockHistory.afterUnlock(v, 1, recordUnlock = true), "and the unlock is done: turning the switch on now adds nothing")
        }
    }

    // ---- Review M2: a failed read never overwrites the history -----------------------------------------------

    @Test
    fun aHistoryThatCannotBeReadIsNeverOverwrittenAndTheEventsWaitForNextTime() {
        val fs = lockedVault()
        guesses(fs, 2)
        val id = AppVaults.open(fs).use { v ->
            UnlockHistory.afterUnlock(v, unlockedAt, true)
            historyItems(v).single().id
        }
        guesses(fs, 2, from = unlockedAt + 10_000)
        // The history's container is damaged (an I/O error would look the same to the merge).
        val path = "vault/files/${id.toHex()}.blob"
        assertTrue(fs.exists(path))
        fs.overwriteDurably(path, 0, ByteArray(700))
        AppVaults.open(fs).use { v ->
            assertEquals(2, waitingEvents(v).size)
            val generation = v.manifest.generation
            assertFailsWith<HistoryUnreadableException> { UnlockHistory.mergeAtUnlock(v, unlockedAt + 20_000, true) }
            assertFalse(UnlockHistory.afterUnlock(v, unlockedAt + 20_000, true), "skipped, and not counted as done")
            assertEquals(generation, v.manifest.generation, "nothing was written")
            assertEquals(id, historyItems(v).single().id, "the history item is still there")
            assertEquals(2, waitingEvents(v).size, "the events are kept for next time")
            assertFalse(v.unlockNoteTaken())
        }
    }

    // ---- Review I2: a floor on free space and a cap on what waits ---------------------------------------------

    @Test
    fun noNoteIsWrittenWithUnder64MiBFreeNorWith500AlreadyWaiting() {
        val fs = lockedVault()
        assertFalse(HistoryInbox.recordWrongGuess(InboxWriterV2(fs), t0, freeBytes = { HistoryInbox.SPARE_BYTES - 1 }), "too little room")
        assertTrue(fs.list("vault/inbox").isEmpty(), "and nothing was written")
        assertTrue(HistoryInbox.recordWrongGuess(InboxWriterV2(fs), t0, freeBytes = { HistoryInbox.SPARE_BYTES }), "exactly the spare is enough")
        assertTrue(HistoryInbox.recordWrongGuess(InboxWriterV2(fs), t0 + 1, freeBytes = { null }), "unknown room: written")
        assertEquals(64L * 1024 * 1024, HistoryInbox.SPARE_BYTES)

        rawGuesses(fs, 498, from = t0 + 10)
        assertEquals(500, InboxWriterV2(fs).waitingBlobs())
        assertFalse(HistoryInbox.recordWrongGuess(InboxWriterV2(fs), t0 + 99_999), "500 are waiting: the 501st is not noted")
        assertEquals(500, InboxWriterV2(fs).waitingBlobs())
        AppVaults.open(fs).use { v ->
            assertEquals(500, waitingEvents(v).size)
            UnlockHistory.afterUnlock(v, unlockedAt, true)
            assertEquals(500, UnlockHistory.read(v).size, "500 notes and the unlock: the latest 500")
        }
        assertTrue(HistoryInbox.recordWrongGuess(InboxWriterV2(fs), unlockedAt + 5), "after the unlock the queue is empty again")
    }

    // ---- Review M1 end to end ---------------------------------------------------------------------------------

    @Test
    fun aGuessDatedInTheFutureIsPlacedAtTheUnlockNotAboveIt() {
        val fs = lockedVault()
        HistoryInbox.recordWrongGuess(InboxWriterV2(fs), 4_070_908_800_000) // the year 2099
        AppVaults.open(fs).use { v ->
            UnlockHistory.afterUnlock(v, unlockedAt, true)
            assertEquals(listOf(unlockedAt, unlockedAt), UnlockHistory.read(v).map { it.atMs })
        }
    }

    @Test
    fun theSettingsRowIsLastInProtectionInEveryAreaAndTheSameWords() {
        fun rowsOf(v: UnlockedVaultV2, history: Boolean = true) = settingsOutline(
            fingerprintShown = true, storage = true, backup = true, autoBackup = true, reminder = true,
            coercion = ProtectionModel.of(v.manifest), unlockHistory = history,
        )
        val first = AppVaults.create(MemoryFileSystem()).use { rowsOf(it) }
        val fs = withDecoy()
        val decoy = VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).use { rowsOf(it) }
        val parent = VaultStoreV2(fs).unlock(AppVaults.pattern, AppVaults.hardware).use { rowsOf(it) }
        for ((name, rows) in listOf("first vault" to first, "decoy" to decoy, "parent" to parent)) {
            // P26.4: it follows Photo after wrong tries, under "If someone guesses" on Unlock and lock.
            assertEquals(rows.indexOf(com.cairnlabs.core.intruder.IntruderPhoto.ROW_TITLE) + 1, rows.indexOf(HistoryText.ROW_TITLE), name)
            assertTrue(rows.indexOf(HistoryText.ROW_TITLE) > rows.indexOf(com.cairnlabs.core.ui.VaultGroup.LOCK.title), name)
            assertTrue(rows.indexOf(HistoryText.ROW_TITLE) < rows.indexOf(com.cairnlabs.core.ui.VaultGroup.PRIVACY.title), name)
        }
        assertEquals(first, decoy)
        assertEquals(first, parent)
        assertFalse(HistoryText.ROW_TITLE in AppVaults.create(MemoryFileSystem()).use { rowsOf(it, history = false) })
        assertTrue(HistoryText.ROW_TITLE !in settingsOutline(true, true, true, true, true, coercion = null))
    }

    // ---- The page's model ---------------------------------------------------------------------------

    @Test
    fun theModelListsNewestFirstClearsAndIsSilentWhileLocked() {
        val fs = lockedVault()
        guesses(fs, 2)
        val v = AppVaults.open(fs)
        UnlockHistory.mergeAtUnlock(v, unlockedAt, true)
        val model = UnlockHistoryModel(v, { it() }, { it() })
        assertNull(model.events, "nothing until read")
        model.load()
        assertEquals(listOf(HistoryKind.UNLOCK, HistoryKind.WRONG_GUESS, HistoryKind.WRONG_GUESS), assertNotNull(model.events).map { it.kind })
        model.clear()
        assertEquals(emptyList(), model.events)
        assertEquals(HistoryText.CLEARED, model.message)
        assertFalse(model.clearing)
        assertTrue(v.manifest.items.isEmpty())

        val lockedModel = UnlockHistoryModel(v, { it() }, { it() })
        v.lock()
        lockedModel.load()
        assertNull(lockedModel.events, "a locked vault lists nothing")
        lockedModel.clear()
        assertEquals(HistoryText.COULD_NOT_CLEAR, lockedModel.message)
        v.close()
    }

    @Test
    fun theWordsAreTheSameEverywhereAndShortOnWhatItDoesNotDo() {
        assertEquals("Unlock history", HistoryText.ROW_TITLE)
        assertEquals("Wrong pattern or PIN", HistoryText.kindLabel(HistoryKind.WRONG_GUESS))
        assertEquals("Unlocked", HistoryText.kindLabel(HistoryKind.UNLOCK))
        assertEquals("1 entry", HistoryText.count(1))
        assertEquals("12 entries", HistoryText.count(12))
        assertTrue(HistoryText.LIMITS.any { "Fingerprint" in it }, "fingerprint misses are not noted, and the page says so")
        assertTrue(HistoryText.LIMITS.none { "decoy" in it || "vault opened last" in it }, "the page does not explain which vault a guess lands in (review I1)")
        assertTrue(HistoryText.LIMITS.any { "no mark" in it })
        assertTrue(HistoryText.rowDetail(true).startsWith("On"))
        assertTrue(HistoryText.rowDetail(false).startsWith("Off"))
    }
}
