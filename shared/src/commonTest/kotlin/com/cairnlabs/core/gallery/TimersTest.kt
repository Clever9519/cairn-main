package com.cairnlabs.core.gallery

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ItemNotFoundException
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.setDuressSecret
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.NotePayload
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.unlockNotice
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P18.9a: the rules of auto-delete timers, the sweep, and what it must never do. */
class TimersTest {

    private val day = Timers.DAY_MS
    private val now = 1_800_000_000_000L
    private val duressPin = "1111".encodeToByteArray()
    private val decoyPin = "3333".encodeToByteArray()

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun photo(v: UnlockedVaultV2, seed: Int): ItemV2 =
        v.addItem(TestVaultsV2.photo(addedAt = seed.toLong()), TestVaultsV2.source(TestVaultsV2.content(60, seed)), null)

    private fun item(deleteAfter: Long, deletedAt: Long = 0, mime: String = "image/jpeg", mediaType: Long = ItemV2.MEDIA_PHOTO, source: Long = 0) =
        ItemV2(ObjectId.random(), ObjectId.random(), mediaType, mime, 10, createdAt = 1, addedAt = 1, deletedAt = deletedAt, deleteAfter = deleteAfter, source = source)

    private fun ids(items: List<ItemV2>) = items.map { it.id }.toSet()

    // ---- due, at the edges ----

    @Test
    fun anItemIsDueFromTheMomentItsTimerReachesTheClock() {
        val t = now + day
        val a = item(t)
        assertFalse(a.isTimerDue(t - 1), "one millisecond before")
        assertTrue(a.isTimerDue(t), "exactly at the time")
        assertTrue(a.isTimerDue(t + 1), "after it")
        assertEquals(listOf(a), Timers.due(listOf(a, item(0), item(t + 1)), t))
    }

    @Test
    fun noTimerAndANegativeValueAreNotDue() {
        assertFalse(item(0).isTimerDue(now))
        assertFalse(item(-5).isTimerDue(now), "a negative time is no timer")
        assertFalse(item(-5).hasTimer)
        assertTrue(Timers.due(listOf(item(0), item(-5)), Long.MAX_VALUE).isEmpty())
    }

    @Test
    fun anItemInRecentlyDeletedIsNotDueAndAHistoryItemNeverHasATimer() {
        assertFalse(item(now - 1, deletedAt = now - day).isTimerDue(now), "its own 30 days apply there")
        val history = item(now - 1, mime = ItemV2.MIME_HISTORY, mediaType = ItemV2.MEDIA_FILE, source = ItemV2.SOURCE_INBOX)
        assertTrue(history.isHistoryItem)
        assertFalse(history.hasTimer)
        assertFalse(history.isTimerDue(now))
    }

    @Test
    fun aClockSetBackNeverDeletesEarly() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = photo(v, 1)
            v.setDeleteAfter(listOf(a.id), now + 7 * day)
            assertEquals(0, Timers.sweep(v, now - 400 * day), "the clock went back a year")
            assertEquals(0, Timers.sweep(v, now), "today")
            assertEquals(0, Timers.sweep(v, now + 7 * day - 1), "a millisecond early")
            assertEquals(1, v.items.size)
        }
    }

    @Test
    fun aClockSetForwardDeletesWhichIsAccepted() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = photo(v, 1)
            v.setDeleteAfter(listOf(a.id), now + day)
            assertEquals(1, Timers.sweep(v, now + 2 * day))
            assertEquals(0, v.manifest.items.size)
        }
    }

    // ---- the choices ----

    @Test
    fun thePresetsAreOneSevenAndThirtyDaysFromNow() {
        assertEquals(now + day, Timers.after(Timers.Preset.DAY, now))
        assertEquals(now + 7 * day, Timers.after(Timers.Preset.WEEK, now))
        assertEquals(now + 30 * day, Timers.after(Timers.Preset.MONTH, now))
        assertEquals(listOf("1 day", "7 days", "30 days"), Timers.Preset.entries.map { it.label })
    }

    @Test
    fun aPickedDayStartsAtMidnightInThePhonesZone() {
        val day20000 = 20_000 // 2024-10-04
        assertEquals(20_000 * day, Timers.startOfDay(day20000, { 0 }))
        val ist = 19_800_000 // +5:30
        assertEquals(20_000 * day - ist, Timers.startOfDay(day20000, { ist }))
        val pst = -8 * 3_600_000 // -8:00
        assertEquals(20_000 * day + 8 * 3_600_000L, Timers.startOfDay(day20000, { pst }))
    }

    @Test
    fun onlyADayAfterTodayCanBePicked() {
        assertFalse(Timers.canPick(100, 100))
        assertFalse(Timers.canPick(99, 100))
        assertTrue(Timers.canPick(101, 100))
    }

    @Test
    fun aTimerReadsAsADateAndATimeInThePhonesZone() {
        // 2026-11-25 14:30 UTC, then in a zone 5:30 ahead.
        val at = 1_795_617_000_000L
        assertEquals("25 Nov 2026, 14:30", Timers.describe(at, 0))
        assertEquals("25 Nov 2026, 20:00", Timers.describe(at, 19_800_000))
        assertEquals("25 Nov 2026, 04:30", Timers.describe(at, -10 * 3_600_000))
    }

    @Test
    fun theTimerLineFollowsThePhonesTwelveHourSetting() {
        val utc: (Long) -> Int = { 0 }
        val day = 20_000
        val line = Timers.pickedLine(day, 0L, utc) { com.cairnlabs.core.ui.clockStamp(it, is24 = false) }
        assertTrue(line.endsWith(", 12:00 am."), line)
        assertTrue(Timers.pickedLine(day, 0L, utc).endsWith(", 00:00."))
    }

    // ---- the cards ----

    @Test
    fun theCardSaysHowManyAndOneSweepsLineReplacesTheLastOne() {
        assertEquals("1 item was deleted by its timer.", Timers.sweptText(1))
        assertEquals("2 items were deleted by their timers.", Timers.sweptText(2))
        assertEquals("3 items were deleted by their timers.", Timers.withSwept(null, 3))
        assertEquals("2 items were deleted by their timers.", Timers.withSwept("3 items were deleted by their timers.", 2))
        assertEquals("1 item was deleted by its timer.", Timers.withSwept(Timers.sweptText(14), 1))
    }

    @Test
    fun theCardComesTogetherWithTheOtherUnlockMessages() {
        val unlock = unlockNotice("Fingerprint unlock is off.", "A phone-camera photo was deleted.", "3 items were added while the vault was locked.")
        val all = Timers.withSwept(unlock, 2)
        assertEquals(
            listOf(
                "A phone-camera photo was deleted.",
                "Fingerprint unlock is off.",
                "3 items were added while the vault was locked.",
                "2 items were deleted by their timers.",
            ),
            all.split('\n'),
        )
        // A later sweep replaces only its own line.
        assertEquals(all.replace("2 items were deleted by their timers.", "1 item was deleted by its timer."), Timers.withSwept(all, 1))
    }

    // ---- the sweep ----

    @Test
    fun theSweepDeletesWhatIsDueForGoodAndLeavesTheRest() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val due = photo(v, 1)
            val later = photo(v, 2)
            val none = photo(v, 3)
            v.setDeleteAfter(listOf(due.id), now - 1)
            v.setDeleteAfter(listOf(later.id), now + day)
            assertEquals(3, fs.list("vault/files").size)
            assertEquals(1, Timers.sweep(v, now))
            assertEquals(setOf(later.id, none.id), ids(v.items))
            assertEquals(0, v.recentlyDeleted.size, "deleted for good, not into Recently deleted")
            assertEquals(2, fs.list("vault/files").size, "its container is gone")
            assertEquals(0, Timers.sweep(v, now), "nothing more is due")
        }
    }

    @Test
    fun aBatchIsOneIndexCommit() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val all = (1..6).map { photo(v, it) }
            v.setDeleteAfter(all.map { it.id }, now - 1)
            val generation = v.manifest.generation
            assertEquals(6, Timers.sweep(v, now))
            assertEquals(generation + 1, v.manifest.generation)
            assertEquals(0, v.manifest.items.size)
        }
    }

    @Test
    fun aTimerOnASelectionIsOneCommitAndKeepRemovesIt() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = photo(v, 1)
            val b = photo(v, 2)
            val c = photo(v, 3)
            val generation = v.manifest.generation
            assertEquals(2, v.setDeleteAfter(listOf(a.id, b.id), now + day))
            assertEquals(generation + 1, v.manifest.generation)
            assertEquals(listOf(now + day, now + day, 0L), listOf(a, b, c).map { x -> v.manifest.items.single { it.id == x.id }.deleteAfter })
            // The same again changes nothing and writes nothing.
            assertEquals(0, v.setDeleteAfter(listOf(a.id, b.id), now + day))
            assertEquals(generation + 1, v.manifest.generation)
            // Keep, for one of them.
            assertEquals(1, v.setDeleteAfter(listOf(a.id), 0))
            assertEquals(1, Timers.sweep(v, now + 10 * day), "only b was still set")
            assertEquals(setOf(a.id, c.id), ids(v.items))
        }
    }

    @Test
    fun aTimerOnAnUnknownIdThrowsAndWritesNothing() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = photo(v, 1)
            val generation = v.manifest.generation
            assertFailsWith<ItemNotFoundException> { v.setDeleteAfter(listOf(a.id, ObjectId.random()), now + day) }
            assertFailsWith<IllegalArgumentException> { v.setDeleteAfter(listOf(a.id), -1) }
            assertEquals(generation, v.manifest.generation)
            assertEquals(0L, v.manifest.items.single().deleteAfter)
        }
    }

    @Test
    fun aHiddenHistoryItemAndAnItemInRecentlyDeletedAreNeverGivenATimer() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val history = v.addItem(
                NewItemV2(ItemV2.MEDIA_FILE, ItemV2.MIME_HISTORY, createdAt = 1, addedAt = 1, source = ItemV2.SOURCE_INBOX),
                TestVaultsV2.source(TestVaultsV2.content(10)), null,
            )
            val gone = photo(v, 1)
            v.moveToRecentlyDeleted(listOf(gone.id), now)
            val live = photo(v, 2)
            assertEquals(1, v.setDeleteAfter(listOf(history.id, gone.id, live.id), now + day), "only the live photo")
            assertEquals(0L, v.manifest.items.single { it.id == history.id }.deleteAfter)
            assertEquals(0L, v.manifest.items.single { it.id == gone.id }.deleteAfter)
            assertEquals(now + day, v.manifest.items.single { it.id == live.id }.deleteAfter)
            // Even if the field were there (a backup made by something else), the sweep skips both.
            v.setDeleteAfter(history.id, now - 1)
            v.setDeleteAfter(gone.id, now - 1)
            assertEquals(0, Timers.sweep(v, now))
            assertEquals(3, v.manifest.items.size, "history and Recently deleted are still there")
        }
    }

    @Test
    fun deletingByHandEndsTheTimerSoARestoredItemIsNotSweptAtOnce() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = photo(v, 1)
            v.setDeleteAfter(listOf(a.id), now + day)
            v.moveToRecentlyDeleted(listOf(a.id), now)
            assertEquals(0L, v.manifest.items.single().deleteAfter)
            v.restore(listOf(a.id))
            assertEquals(0, Timers.sweep(v, now + 400 * day))
            assertEquals(1, v.items.size)
        }
    }

    @Test
    fun aNoteEditedWithATimerKeepsTheTimer() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val note = v.addItem(TestVaultsV2.note(), TestVaultsV2.source(TestVaultsV2.content(20)), null)
            v.setDeleteAfter(listOf(note.id), now + 7 * day)
            val edited = v.replaceItem(note.id, TestVaultsV2.note(), TestVaultsV2.source(TestVaultsV2.content(30, 2)), null)
            assertEquals(now + 7 * day, edited.deleteAfter)
            assertEquals(now + 7 * day, v.manifest.items.single().deleteAfter)
            assertEquals(1, Timers.sweep(v, now + 8 * day))
            assertEquals(0, v.manifest.items.size)
        }
    }

    // ---- never when it must not ----

    @Test
    fun nothingRunsWhileTheVaultIsLocked() {
        val fs = MemoryFileSystem()
        val v = TestVaultsV2.create(fs)
        val a = photo(v, 1)
        v.setDeleteAfter(listOf(a.id), now - 1)
        v.close()
        assertEquals(0, Timers.sweep(v, now), "a locked vault is left alone without an error")
        TestVaultsV2.open(fs).use { again -> assertEquals(1, again.items.size, "still there, and the timer with it") }
    }

    @Test
    fun aVaultWithADuressEraseDueIsSkipped() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(decoyPin, p, TestVaultsV2.hardware) }
            v.setDuressSecret(duressPin, TestVaultsV2.hardware)
        }
        TestVaultsV2.open(fs, decoyPin).use { v ->
            val a = photo(v, 1)
            v.setDeleteAfter(listOf(a.id), now - 1)
        }
        TestVaultsV2.open(fs, duressPin).use { v ->
            assertTrue(v.duressEraseDue)
            assertEquals(0, Timers.sweep(v, now), "the erase has its own turn first")
            assertEquals(1, v.manifest.items.size)
        }
        TestVaultsV2.open(fs, decoyPin).use { v ->
            assertFalse(v.duressEraseDue)
            assertEquals(1, Timers.sweep(v, now), "and a decoy opened with its own secret sweeps as any vault")
        }
    }

    // ---- crash safety ----

    @Test
    fun aCrashAtAnyStepOfTheBatchLeavesAllOfThemOrNoneAndNothingBroken() {
        fun build(): MemoryFileSystem {
            val fs = MemoryFileSystem()
            TestVaultsV2.create(fs).use { v ->
                val all = (1..3).map { photo(v, it) }
                v.setDeleteAfter(all.map { it.id }, now - 1)
                photo(v, 9)
            }
            return fs
        }

        // The engine call, not Timers.sweep: that one swallows a failure, and a crash must not be swallowed.
        fun sweep(fs: VaultFileSystem) = TestVaultsV2.open(fs).use { it.deleteDue(now) }

        val counter = CrashingFileSystem(build().copy())
        assertEquals(3, sweep(counter))
        val total = counter.steps
        assertTrue(total > 4)

        for (step in 1..total) {
            val disk = build()
            runCatching { sweep(CrashingFileSystem(disk, step)) }.let { r ->
                val e = r.exceptionOrNull()
                assertTrue(e == null || e is SimulatedCrash, "step $step: $e")
            }
            TestVaultsV2.open(disk).use { v ->
                val left = v.items.size
                // The index is committed once: the three timer items are all there (and still readable) or all gone.
                assertTrue(left == 4 || left == 1, "step $step: $left items")
                for (item in v.manifest.items) {
                    assertEquals(60, TestVaultsV2.readAll(v, item).size, "step $step: an item is named but its content is gone")
                }
                // The next sweep finishes whatever is left, and the unlock's orphan sweep (LockManager) removes what the
                // crash left unnamed (review M8): files/ and thumbs/ then hold only the survivor's two containers.
                v.deleteDue(now)
                assertEquals(1, v.items.size, "step $step")
                v.sweepOrphans()
                assertEquals(1, disk.list("vault/files").size, "step $step: files/")
                assertEquals(1, disk.list("vault/thumbs").size, "step $step: thumbs/")
            }
        }
    }

    // ---- links ----

    @Test
    fun anAttachmentDeletedByItsTimerLosesItsLink() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val keep = photo(v, 1)
            val timed = photo(v, 2)
            val entry = v.addItem(
                NewItemV2(
                    ItemV2.MEDIA_NOTE, "application/x-vault-note", createdAt = 1_795_000_000_000L, addedAt = 1_795_000_000_000L,
                    title = "Dock fall", noteKind = NoteKind.TEXT, linkedIds = listOf(keep.id, timed.id),
                ),
                TestVaultsV2.source(TestVaultsV2.content(20)), null,
            )
            v.setDeleteAfter(listOf(timed.id), now - 1)
            assertEquals(1, Timers.sweep(v, now))
            val after = v.manifest.items.single { it.id == entry.id }
            assertEquals(listOf(keep.id), after.linkedIds, "a deleted item's link is dropped, on any note (P18.10)")
        }
    }

    // ---- the menu's state ----

    private fun actions(v: UnlockedVaultV2, at: Long = now, zone: (Long) -> Int = { 0 }) =
        TimerActions(v, now = { at }, zoneOffsetMs = zone)

    @Test
    fun theMenuOffersDeleteAfterAndOnlyOffersKeepWhenATimerIsSet() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = photo(v, 1)
            val timers = actions(v)
            fun lines(items: List<ItemV2>) = timers.entries(items).filter { it.second != null }.map { it.first }
            assertEquals(listOf("Delete after…"), lines(listOf(a)))
            v.setDeleteAfter(listOf(a.id), now + day)
            assertEquals(listOf("Delete after…", "Keep"), lines(listOf(a)), "read fresh from the vault, not from the item given")
        }
    }

    @Test
    fun noMenuLinesForAHiddenHistoryItemOrOneInRecentlyDeletedOrOneGone() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val history = v.addItem(
                NewItemV2(ItemV2.MEDIA_FILE, ItemV2.MIME_HISTORY, createdAt = 1, addedAt = 1, source = ItemV2.SOURCE_INBOX),
                TestVaultsV2.source(TestVaultsV2.content(10)), null,
            )
            val trashed = photo(v, 1)
            v.moveToRecentlyDeleted(listOf(trashed.id), now)
            val timers = actions(v)
            assertTrue(timers.entries(listOf(history)).isEmpty())
            assertTrue(timers.entries(listOf(v.manifest.items.single { it.id == trashed.id })).isEmpty())
            assertTrue(timers.entries(listOf(item(0))).isEmpty(), "an id the vault does not have")
        }
    }

    @Test
    fun choosingAPresetSetsTheTimerOnTheWholeSelectionAndTellsTheLists() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = photo(v, 1)
            val b = photo(v, 2)
            val timers = actions(v)
            var changed = 0
            timers.onChanged = { changed++ }
            val before = timers.version
            timers.ask(listOf(a, b))
            assertEquals(listOf(a.id, b.id), timers.asking)
            timers.set(Timers.Preset.WEEK)
            assertNull(timers.asking)
            assertEquals(listOf(now + 7 * day, now + 7 * day), v.manifest.items.map { it.deleteAfter })
            assertEquals(1, changed)
            assertTrue(timers.version > before)
            assertEquals(now + 7 * day, timers.timerOf(a.id))
            // Keep on the selection.
            timers.keep(listOf(a, b))
            assertEquals(listOf(0L, 0L), v.manifest.items.map { it.deleteAfter })
            assertNull(timers.timerOf(a.id))
            assertEquals(2, changed)
        }
    }

    @Test
    fun cancellingChangesNothing() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = photo(v, 1)
            val timers = actions(v)
            timers.ask(listOf(a))
            timers.cancel()
            assertNull(timers.asking)
            assertEquals(0L, v.manifest.items.single().deleteAfter)
        }
    }

    @Test
    fun aPickedDaySetsTheTimerToThatDaysStartAndTodayOrEarlierIsRefused() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = photo(v, 1)
            val ist = 19_800_000
            val timers = actions(v, now, zone = { ist })
            val today = timers.today()
            timers.ask(listOf(a))
            assertFalse(timers.setDay(today), "today has started already")
            assertFalse(timers.setDay(today - 3))
            assertEquals(listOf(a.id), timers.asking, "the dialog stays open")
            assertTrue(timers.setDay(today + 5))
            val set = v.manifest.items.single().deleteAfter
            assertEquals((today + 5) * day - ist, set)
            assertTrue(set > now)
        }
    }

    @Test
    fun aFailedChangeIsSaidAndNothingIsHalfSet() {
        val v = TestVaultsV2.create(MemoryFileSystem())
        val a = photo(v, 1)
        val timers = actions(v)
        timers.ask(listOf(a))
        v.close()
        // Locked: nothing to ask for any more, so a late tap on a preset writes nothing and says so.
        timers.set(Timers.Preset.DAY)
        assertTrue(timers.failed)
        assertTrue(timers.entries(listOf(a)).isEmpty())
    }

    @Test
    fun theSweepNeverTouchesAKeyOrContentOfAnItemThatIsNotDue() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val keepA = photo(v, 1)
            val due = photo(v, 2)
            v.setDeleteAfter(listOf(keepA.id), now + 30 * day)
            v.setDeleteAfter(listOf(due.id), now)
            Timers.sweep(v, now)
            assertContentEquals(TestVaultsV2.content(60, 1), TestVaultsV2.readAll(v, v.manifest.items.single()))
        }
    }

    // ---- P18.9 fix round ----

    /** A worker that holds its tasks until the test runs them: the vault's worker busy with a long job. */
    private class BusyWorker {
        val queue = ArrayList<() -> Unit>()
        val run: (() -> Unit) -> Unit = { queue.add(it) }
        fun drain() {
            while (queue.isNotEmpty()) queue.removeAt(0)()
        }
    }

    private fun queued(v: UnlockedVaultV2, w: BusyWorker, at: Long = now) = TimerActions(v, worker = w.run, main = { it() }, now = { at })

    @Test
    fun aKeepTappedWhileTheWorkerIsBusyIsNotDroppedAndStillPreventsTheDelete() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = photo(v, 1)
            val b = photo(v, 2)
            v.setDeleteAfter(listOf(a.id), now + day)
            v.setDeleteAfter(listOf(b.id), now - 1) // due already
            val busy = BusyWorker()
            val timers = queued(v, busy)
            // A change for A is waiting, then Keep is tapped on B: both are queued, none refused.
            timers.ask(listOf(a))
            timers.set(Timers.Preset.MONTH)
            timers.keep(listOf(v.manifest.items.single { it.id == b.id }))
            assertEquals(2, busy.queue.size)
            assertFalse(timers.failed)
            // A sweep that runs before them (queued earlier): B is waiting for its Keep, so it stays.
            assertEquals(setOf(a.id, b.id), timers.protectedIds())
            assertEquals(0, Timers.sweepFor(v, now, timers, minute = false))
            assertEquals(2, v.items.size)
            busy.drain()
            assertEquals(emptySet(), timers.protectedIds(), "nothing waits any more")
            assertEquals(now + 30 * day, v.manifest.items.single { it.id == a.id }.deleteAfter)
            assertEquals(0L, v.manifest.items.single { it.id == b.id }.deleteAfter)
            // B has no timer now and A's is a month off: only A goes, a year on.
            assertEquals(1, Timers.sweepFor(v, now + 365 * day, timers, minute = false))
            assertEquals(setOf(b.id), ids(v.items))
        }
    }

    @Test
    fun changesToOneItemLandInTheOrderTheyWereMadeSoTheLastWins() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = photo(v, 1)
            val busy = BusyWorker()
            val timers = queued(v, busy)
            timers.ask(listOf(a))
            timers.set(Timers.Preset.WEEK)
            busy.drain()
            assertEquals(now + 7 * day, v.manifest.items.single().deleteAfter)
            // Two more while the worker is busy: a day, then Keep. Both are written, in order.
            timers.ask(listOf(a))
            timers.set(Timers.Preset.DAY)
            timers.keep(listOf(v.manifest.items.single()))
            assertEquals(2, busy.queue.size)
            assertEquals(setOf(a.id), timers.protectedIds())
            busy.drain()
            assertEquals(0L, v.manifest.items.single().deleteAfter, "the Keep came last")
            assertEquals(emptySet(), timers.protectedIds())
        }
    }

    @Test
    fun aFailedWriteIsSaidInTheOwnersWords() {
        val v = TestVaultsV2.create(MemoryFileSystem())
        val a = photo(v, 1)
        val busy = BusyWorker()
        val timers = queued(v, busy)
        timers.ask(listOf(a))
        timers.set(Timers.Preset.DAY)
        v.close()
        busy.drain()
        assertEquals("Couldn't change the timer. Try again.", timers.problem)
        timers.dismissProblem()
        assertNull(timers.problem)
    }

    @Test
    fun aKeepThatLostToADeleteSaysTheItemWasAlreadyDeleted() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = photo(v, 1)
            v.setDeleteAfter(listOf(a.id), now + day)
            val busy = BusyWorker()
            val timers = queued(v, busy)
            timers.keep(listOf(v.manifest.items.single()))
            v.deleteForGood(a.id)
            busy.drain()
            assertEquals(TimerActions.ALREADY_GONE, timers.problem)
        }
    }

    @Test
    fun theMinuteSweepWaitsWhileToldToHoldAndWhileTheDialogIsUp() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = photo(v, 1)
            v.setDeleteAfter(listOf(a.id), now - 1)
            val timers = actions(v)
            timers.holdSweep = { true }
            assertEquals(0, Timers.sweepFor(v, now, timers, minute = true), "held")
            assertEquals(1, v.items.size)
            timers.holdSweep = { false }
            timers.ask(listOf(v.manifest.items.single()))
            assertEquals(0, Timers.sweepFor(v, now, timers, minute = true), "the dialog is up")
            timers.cancel()
            // The sweep after an unlock never waits for a hold.
            timers.holdSweep = { true }
            assertEquals(1, Timers.sweepFor(v, now, timers, minute = false))
        }
    }

    @Test
    fun replacingThePhotoCarriesTheTimerAndACopyKeepsNone() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val original = photo(v, 1)
            v.setDeleteAfter(listOf(original.id), now + 7 * day)
            val edited = com.cairnlabs.core.edit.EditedPhoto(TestVaultsV2.content(500, 9), TestVaultsV2.content(40, 3), 10, 10)
            val generation = v.manifest.generation
            val replaced = com.cairnlabs.core.edit.PhotoEditSaver.save(v, original, edited, now = now, replace = true)
            assertEquals(now + 7 * day, replaced.deleteAfter)
            assertEquals(now + 7 * day, v.manifest.items.single { it.id == replaced.id }.deleteAfter)
            assertEquals(0L, v.manifest.items.single { it.id == original.id }.deleteAfter, "the original is in Recently deleted, its timer ended")
            assertTrue(v.manifest.generation > generation)
            val copy = com.cairnlabs.core.edit.PhotoEditSaver.save(v, replaced, edited, now = now, replace = false)
            assertEquals(0L, copy.deleteAfter)
            assertEquals(now + 7 * day, v.manifest.items.single { it.id == replaced.id }.deleteAfter, "the original keeps its own")
            assertEquals(1, Timers.sweep(v, now + 8 * day))
            assertEquals(setOf(copy.id), ids(v.items))
        }
    }

    @Test
    fun anUndoRightAfterADeleteBringsTheTimerBackButARestoreLaterDoesNot() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = photo(v, 1)
            val b = photo(v, 2)
            v.setDeleteAfter(listOf(a.id, b.id), now + day)
            v.moveToRecentlyDeleted(listOf(a.id, b.id), now)
            v.undoDelete(listOf(a.id), now + 1_000)
            assertEquals(now + day, v.manifest.items.single { it.id == a.id }.deleteAfter, "undone at once: the timer is back")
            v.restore(listOf(b.id))
            assertEquals(0L, v.manifest.items.single { it.id == b.id }.deleteAfter, "restored from Recently deleted: none")
            // An undo after the timer's time keeps the item, without a timer.
            v.moveToRecentlyDeleted(listOf(a.id), now + 2_000)
            v.undoDelete(listOf(a.id), now + 2 * day)
            assertEquals(0L, v.manifest.items.single { it.id == a.id }.deleteAfter)
            assertEquals(0, Timers.sweep(v, now + 400 * day))
        }
    }

    @Test
    fun theRestoreCardSaysHowManyAndHowToKeepThem() {
        assertEquals("1 item's timer had passed. It'll be deleted in 1 day unless you choose Keep.", Timers.postponedText(1))
        assertEquals("3 items' timers had passed. They'll be deleted in 1 day unless you choose Keep.", Timers.postponedText(3))
        val all = Timers.withPostponed(unlockNotice("Restored.", null, null), 3)
        assertEquals(listOf("Restored.", Timers.postponedText(3)), all.split('\n'))
    }

    @Test
    fun anAttachedItemIsWarnedAboutBeforeItsTimerIsSet() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val linked = photo(v, 1)
            val loose = photo(v, 2)
            v.addItem(
                NewItemV2(ItemV2.MEDIA_NOTE, "application/x-vault-note", 1, 1, title = "t", noteKind = NoteKind.RECORD, linkedIds = listOf(linked.id)),
                TestVaultsV2.source(TestVaultsV2.content(10)), null,
            )
            val timers = actions(v)
            assertEquals(1, timers.attachedCount(listOf(linked.id, loose.id)))
            assertEquals(0, timers.attachedCount(listOf(loose.id)))
            assertEquals("It will also be removed from the note it is attached to.", Timers.linkWarning(1))
            assertEquals("2 of these will also be removed from the notes they are attached to.", Timers.linkWarning(2))
            assertNull(Timers.linkWarning(0))
        }
    }

    @Test
    fun aPickedDayLineGivesTheExactTimeAndSaysWhenItIsSoon() {
        val today = com.cairnlabs.core.notes.JournalDays.dayOf(now, 0)
        val line = Timers.pickedLine(today + 5, now, { 0 })
        assertTrue(line.startsWith("Deleted for good on "), line)
        assertTrue(line.endsWith(", 00:00."), line)
        // Tomorrow's start, a minute away.
        val lateTonight = (today + 1) * day - 60_000
        assertTrue(Timers.pickedLine(today + 1, lateTonight, { 0 }).endsWith("That is less than an hour from now."))
    }

    @Test
    fun theGalleryUndoBarBringsTheTimerBack() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = photo(v, 1)
            v.setDeleteAfter(listOf(a.id), Long.MAX_VALUE / 4)
            val thumbs = object : ThumbnailSource<String> {
                override fun lease(id: ObjectId): com.cairnlabs.core.engine.ThumbnailLease<String>? = null
                override fun clear() {}
                override fun close() {}
            }
            val m = GalleryModel(v, thumbs, { it() }, { it() }, { _, _ -> false }, now = { now })
            m.delete(listOf(a.id))
            assertEquals(0L, v.manifest.items.single().deleteAfter)
            m.undoLastDelete()
            assertEquals(Long.MAX_VALUE / 4, v.manifest.items.single().deleteAfter)
            assertEquals(0L, v.manifest.items.single().deletedAt)
        }
    }
}
