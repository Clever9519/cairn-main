package com.cairnlabs.core.sync

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.FieldClock
import com.cairnlabs.core.format.v2.ItemFields
import com.cairnlabs.core.format.v2.ItemMeta
import com.cairnlabs.core.format.v2.SyncChange
import com.cairnlabs.core.format.v2.SyncMeta
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.Removal
import com.cairnlabs.core.format.v2.SyncMark
import com.cairnlabs.core.format.v2.SyncOp
import com.cairnlabs.core.format.v2.SyncState
import com.cairnlabs.core.quality.PhotoQuality
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** P34.6: a local commit of an attached area becomes pending ops; nothing else does. */
class LocalRecordTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val t0 = 1_765_000_000_000L
    private fun oid(b: Int) = ObjectId.of(ByteArray(16) { i -> if (i < 12) 0x33 else ((b shr ((15 - i) * 8)) and 0xFF).toByte() })
    private fun item(b: Int, caption: String = "") = ItemV2(
        id = oid(b), thumbId = oid(b + 100_000), mediaType = ItemV2.MEDIA_PHOTO, mimeType = "image/jpeg",
        plaintextSize = 1000L + b, createdAt = t0 - b, addedAt = t0, width = 400, height = 300, caption = caption,
    )
    private val state = SyncState(oid(900_001), oid(900_002), clock = Hlc.of(t0))
    private fun attached(vararg items: ItemV2) = ManifestV2(generation = 3, items = items.toList(), sync = state)

    @Test
    fun anAddACaptionAndADeleteBecomeOpsInOrder() {
        val old = attached(item(1), item(2))
        val next = old.copy(generation = 4, items = listOf(item(1, caption = "beach"), item(3)))
        val out = LocalRecord.apply(old, next, t0 + 5_000)
        val ops = out.sync!!.pending!!.ops
        assertEquals(setOf(SyncOp.SET_FIELDS, SyncOp.PUT_ITEM, SyncOp.PURGE), ops.map { it.kind }.toSet())
        assertTrue(out.sync!!.clock > state.clock)
        assertTrue(ops.all { it.clock == out.sync!!.clock })
        assertEquals(oid(2), ops.single { it.kind == SyncOp.PURGE }.itemId)
    }

    @Test
    fun aSecondCommitAddsToWhatIsPending() {
        val old = attached(item(1))
        val one = LocalRecord.apply(old, old.copy(generation = 4, items = listOf(item(1), item(2))), t0 + 1)
        val two = LocalRecord.apply(one, one.copy(generation = 5, items = one.items + item(3)), t0 + 2)
        assertEquals(2, two.sync!!.pending!!.ops.size)
        assertTrue(two.sync!!.clock > one.sync!!.clock)
    }

    @Test
    fun aCommitThatChangesNothingSyncedRecordsNothing() {
        val old = attached(item(1))
        val next = old.copy(generation = 4, lastBackupAt = t0)
        // P35.28: but the clock moves, since the v1 head shows that date too.
        val out = LocalRecord.apply(old, next, t0 + 1)
        assertNull(out.sync!!.pending)
        assertTrue(out.sync!!.clock > state.clock)
        assertEquals(state, out.sync!!.copy(clock = state.clock), "only the clock")
        assertSame(next.items, out.items)
        assertEquals(listOf<Any?>(next.generation, next.lastBackupAt, next.albums), listOf<Any?>(out.generation, out.lastBackupAt, out.albums))
    }

    @Test
    fun anAreaWithoutASetAndTheAttachingCommitRecordNothing() {
        val plain = ManifestV2(generation = 3, items = listOf(item(1)))
        val decoyNext = plain.copy(generation = 4, items = emptyList())
        assertNull(LocalRecord.apply(plain, decoyNext, t0).sync)
        val attaching = plain.copy(generation = 4, items = listOf(item(1), item(2)), sync = state)
        assertSame(attaching, LocalRecord.apply(plain, attaching, t0))
    }

    @Test
    fun aQualityChoiceIsOneOpForTheSet() {
        val m = attached(item(1))
        val out = LocalRecord.setQuality(m, SyncMeta.QUALITY_SAVER, t0 + 10)!!
        val s = out.sync!!
        assertEquals(SyncMeta.QUALITY_SAVER, s.meta.quality)
        assertEquals(s.clock, s.meta.backupQualityClock)
        val op = s.pending!!.ops.single()
        assertEquals(SyncOp.QUALITY, op.kind)
        assertEquals(SyncMeta.QUALITY_SAVER, op.quality)
        // The same level again records nothing; an area with no set has nothing to record.
        assertSame(out, LocalRecord.setQuality(out, SyncMeta.QUALITY_SAVER, t0 + 20))
        assertNull(LocalRecord.setQuality(ManifestV2(generation = 1, items = emptyList()), SyncMeta.QUALITY_HIGH, t0))
    }

    /** §26.8: what the 30 days or a timer took goes at the item's own last change, what the owner deletes at the time of it. */
    @Test
    fun whatGoesByItselfIsAsOldAsTheItemsLastChange() {
        val album = Album(oid(500), "Trip", t0, null)
        val m = LocalRecord.apply(attached(), attached(item(1), item(2), item(3)).copy(albums = listOf(album)), t0 + 1_000)
        val inAlbum = LocalRecord.apply(m, m.copy(items = m.items.map { if (it.id == oid(1)) it.copy(albumIds = listOf(album.id)) else it }), t0 + 2_000)
        val at = inAlbum.sync!!.clock
        val out = LocalRecord.apply(inAlbum, inAlbum.copy(items = emptyList()), t0 + 9_000, byItself = setOf(oid(1), oid(2))) { null }
        val purges = out.sync!!.pending!!.ops.filter { it.kind == SyncOp.PURGE }.associate { it.itemId!! to it.clock }
        assertEquals(mapOf(oid(1) to at, oid(2) to m.sync!!.clock, oid(3) to out.sync!!.clock), purges)
        assertTrue(out.sync!!.meta.items.isEmpty(), "gone from this index all the same")
        assertEquals(setOf(t0 + 9_000), out.sync!!.meta.purged.map { it.at }.toSet(), "and known from now on")
        // Deleted before there was a set, it has no clock: then as of the day it was deleted.
        val old = attached(item(1).copy(deletedAt = t0 - 7_000))
        val gone = LocalRecord.apply(old, old.copy(items = emptyList()), t0 + 9_000, byItself = setOf(oid(1))) { null }
        assertEquals(Hlc.of(t0 - 7_000), gone.sync!!.pending!!.ops.single().clock)
    }

    @Test
    fun aNewCopyWritesTheItemWholeAndDroppingItDoesToo() {
        val m = attached(item(1), item(2))
        val copy = DriveCopy(oid(500), SyncMeta.QUALITY_HIGH, 400, 400, 300)
        val one = LocalRecord.setCopies(m, mapOf(oid(1) to ItemMeta(oid(1), driveCopy = copy)), t0 + 10)
        assertEquals(copy, one.sync!!.meta.item(oid(1))!!.driveCopy)
        val put = one.sync!!.pending!!.ops.single()
        assertEquals(SyncOp.PUT_ITEM, put.kind)
        assertEquals(copy, put.meta!!.driveCopy)
        val two = LocalRecord.setCopies(one, mapOf(oid(1) to ItemMeta(oid(1), driveCopy = null)), t0 + 20)
        assertNull(two.sync!!.meta.item(oid(1))?.driveCopy)
        assertEquals(2, two.sync!!.pending!!.ops.size)
        // Nothing to change: the manifest as it was.
        assertSame(two, LocalRecord.setCopies(two, emptyMap(), t0 + 30))
    }

    private fun withHeld(vararg items: ItemV2): ManifestV2 {
        val purge = SyncOp.purge(oid(2), Hlc.of(t0 + 1_000))
        return ManifestV2(generation = 3, items = items.toList(), sync = state.copy(heldDeletes = SyncChange(listOf(purge))))
    }

    @Test
    fun keepingHeldDeletesSendsTheItemBackAndClearsThem() {
        val m = withHeld(item(1), item(2))
        val out = LocalRecord.keepHeld(m, t0 + 5_000)
        assertNull(out.sync!!.heldDeletes)
        assertEquals(2, out.items.size)
        val put = out.sync!!.pending!!.ops.single()
        assertEquals(SyncOp.PUT_ITEM, put.kind)
        assertEquals(oid(2), put.item!!.id)
        assertTrue(put.clock > Hlc.of(t0 + 1_000))
    }

    /** A second delete of the same item, small enough to be let through, came after the one that is held: "Keep" is about both. */
    @Test
    fun keepingTakesAnItemOutOfRecentlyDeletedHereToo() {
        val at = Hlc.of(t0 + 1_000)
        val held = SyncOp.setFields(item(2).copy(deletedAt = t0), listOf(ItemFields.DELETED_AT), at)
        val m = ManifestV2(generation = 3, items = listOf(item(1), item(2).copy(deletedAt = t0 + 2_000)), sync = state.copy(heldDeletes = SyncChange(listOf(held))))
        val out = LocalRecord.keepHeld(m, t0 + 5_000)
        assertEquals(listOf(0L, 0L), out.items.map { it.deletedAt })
        val op = out.sync!!.pending!!.ops.single()
        assertEquals(op.clock, out.sync!!.meta.item(oid(2))!!.clockOf(ItemFields.DELETED_AT), "the same clock as on every other phone")
    }

    private fun held(vararg ops: SyncOp) = state.copy(clock = Hlc.of(t0 + 3_000), heldDeletes = SyncChange(ops.toList()))
    private val date = SyncOp.setFields(item(2).copy(deletedAt = t0 + 1_000), listOf(ItemFields.DELETED_AT), Hlc.of(t0 + 1_000))

    /** Moved to Recently deleted, then deleted for good: "Keep" is one answer to both. An item that is in Recently deleted here stays there, on every phone at the same date. */
    @Test
    fun keepingBeatsADateAndThePurgeAfterIt() {
        val purge = SyncOp.purge(oid(2), Hlc.of(t0 + 2_000))
        for ((here, kept) in listOf(0L to 0L, t0 + 1_500 to t0 + 1_500, t0 + 500 to t0 + 1_000)) {
            val m = ManifestV2(generation = 3, items = listOf(item(1), item(2).copy(deletedAt = here)), sync = held(date, purge))
            val out = LocalRecord.keepHeld(m, t0 + 5_000)
            assertNull(out.sync!!.heldDeletes)
            assertEquals(listOf(0L, kept), out.items.map { it.deletedAt })
            val op = out.sync!!.pending!!.ops.single()
            assertEquals(SyncOp.PUT_ITEM to kept, op.kind to op.item!!.deletedAt)
            // On the phone that deleted it, and on one that has heard of the date only.
            val all = SyncShared(listOf(item(1), item(2)), emptyList(), null, SyncMeta())
            for (ops in listOf(listOf(date, purge), listOf(date))) {
                val there = SyncMerge.applyChange(all, SyncChange(ops), t0 + 4_000, guard = false).shared
                val after = SyncMerge.applyChange(there, SyncChange(listOf(op)), t0 + 6_000, guard = false).shared
                assertEquals(mapOf(oid(1) to 0L, oid(2) to kept), after.items.associate { it.id to it.deletedAt })
            }
        }
    }

    /** §26.8: the name of a photo's smaller copy, told while its delete waits, stands below the delete, and what the owner changed since stays later than it. */
    @Test
    fun whatIsSaidOfAPhotoThatIsAskedAboutGoesBelowItsDelete() {
        val copy = DriveCopy(oid(500), SyncMeta.QUALITY_HIGH, 400, 400, 300)
        val m = ManifestV2(generation = 3, items = listOf(item(1), item(2)), sync = held(date))
        val edited = LocalRecord.apply(m, m.copy(items = listOf(item(1), item(2).copy(caption = "mine"))), t0 + 4_000)
        for (order in listOf<PendingChanges?>(null, PendingChanges(0, PhotoQuality.HIGH), PendingChanges(1, PhotoQuality.HIGH))) {
            val out = LocalRecord.setCopies(edited, mapOf(oid(1) to ItemMeta(oid(1), driveCopy = copy.copy(id = oid(501))), oid(2) to ItemMeta(oid(2), driveCopy = copy)), t0 + 5_000) { order }
            assertEquals(copy, out.sync!!.meta.item(oid(2))!!.driveCopy)
            assertEquals(edited.sync!!.heldDeletes, out.sync!!.heldDeletes)
            val ops = out.sync!!.pending!!.ops
            val put = ops.single { it.kind == SyncOp.PUT_ITEM && it.targetItem == oid(2) }
            assertEquals(date.clock - Hlc.of(1) to copy, put.clock to put.meta!!.driveCopy)
            assertEquals(edited.sync!!.pending!!.ops.single(), ops.single { it.kind == SyncOp.SET_FIELDS }, "the owner's caption keeps its clock")
            assertTrue(ops.single { it.targetItem == oid(1) }.clock > Hlc.of(t0 + 4_000), "any other photo is told of as ever")
            // The other phone still has it in Recently deleted, with the caption.
            val all = SyncMerge.applyChange(SyncShared(listOf(item(1), item(2)), emptyList(), null, SyncMeta()), SyncChange(listOf(date)), t0 + 4_000, guard = false).shared
            val there = SyncMerge.applyChange(all, out.sync!!.pending!!, t0 + 6_000, guard = false).shared
            assertEquals(t0 + 1_000 to "mine", there.items.single { it.id == oid(2) }.let { it.deletedAt to it.caption })
            assertEquals(copy, there.meta.item(oid(2))!!.driveCopy)
            // Said again, there is nothing to say.
            assertSame(out, LocalRecord.setCopies(out, mapOf(oid(2) to ItemMeta(oid(2), driveCopy = copy)), t0 + 5_500) { order })
            // Another name, or none: the last one wins on every phone, whatever it reads first, and the date still stands.
            for (next in listOf(copy.copy(id = oid(1)), copy.copy(id = oid(900)), null)) {
                val sent = out.copy(sync = out.sync!!.copy(pending = null))
                val later = LocalRecord.setCopies(sent, mapOf(oid(2) to ItemMeta(oid(2), driveCopy = next)), t0 + 5_600) { order }
                assertEquals(next, later.sync!!.meta.item(oid(2))!!.driveCopy)
                assertTrue(later.sync!!.pending!!.ops.single().clock.let { it > put.clock && it < date.clock })
                for (both in listOf(listOf(out, later), listOf(later, out)).map { l -> l.map { it.sync!!.pending!! } }) {
                    val end = both.fold(all) { have, change -> SyncMerge.applyChange(have, change, t0 + 6_000, guard = false).shared }
                    assertEquals(next, end.meta.item(oid(2))!!.driveCopy)
                    assertEquals(t0 + 1_000, end.items.single { it.id == oid(2) }.deletedAt)
                }
            }
        }
    }

    /** The owner changed the photo since the purge, so nothing is left to ask: its copy is told of as ever, and takes the place of what waited. */
    @Test
    fun aPhotoThatOutlivesItsHeldPurgeIsToldOfAsEver() {
        val copy = DriveCopy(oid(500), SyncMeta.QUALITY_HIGH, 400, 400, 300)
        val purge = SyncOp.purge(oid(2), Hlc.of(t0 + 1_000))
        val m = ManifestV2(generation = 3, items = listOf(item(1), item(2)), sync = held(purge))
        val edited = LocalRecord.apply(m, m.copy(items = listOf(item(1), item(2).copy(caption = "mine"))), t0 + 4_000)
        val revived = LocalRecord.putAgain(edited, setOf(oid(2)), t0 + 4_500) { null }
        val out = LocalRecord.setCopies(revived, mapOf(oid(2) to ItemMeta(oid(2), driveCopy = copy)), t0 + 5_000) { PendingChanges(0, PhotoQuality.HIGH) }
        val put = out.sync!!.pending!!.ops.single()
        assertEquals(copy, put.meta!!.driveCopy)
        assertTrue(put.clock > Hlc.of(t0 + 4_000))
        // A held date is not outlived by a caption, only by a restore.
        val dated = LocalRecord.apply(m.copy(sync = held(date)), m.copy(items = listOf(item(1), item(2).copy(caption = "mine")), sync = held(date)), t0 + 4_000)
        assertTrue(LocalRecord.putAgain(dated, setOf(oid(2)), t0 + 4_500) { null }.sync!!.pending!!.ops.last().clock < date.clock)
    }

    /**
     * The owner put the photo in Recently deleted here too, after the other phone did, and this phone told of it whole. The other's date does nothing any more, so it must
     * not hold the next name below it: that would be this index's alone, and the others would go on with a name that is nowhere (random seed 183870980).
     */
    @Test
    fun aDateThatIsOvertakenHoldsNoNameBack() {
        val copy = DriveCopy(oid(500), SyncMeta.QUALITY_HIGH, 400, 400, 300)
        for (purge in listOf(null, Hlc.of(t0 + 1_500), Hlc.of(t0 + 9_000))) {
            val ops = listOfNotNull(date, purge?.let { SyncOp.purge(oid(2), it) })
            val m = ManifestV2(generation = 3, items = listOf(item(1), item(2)), sync = held(*ops.toTypedArray()))
            val binned = LocalRecord.apply(m, m.copy(items = listOf(item(1), item(2).copy(deletedAt = t0 + 4_000))), t0 + 4_000)
            val entry = SyncOp.putItem(binned.items.last(), binned.sync!!.meta.item(oid(2))!!.clockOf(ItemFields.DELETED_AT), ItemMeta(oid(2), driveCopy = copy))
            val meta = SyncMerge.applyChange(SyncShared(binned.items, emptyList(), null, binned.sync!!.meta), SyncChange(listOf(entry)), t0 + 4_500, guard = false).shared.meta
            val told = binned.copy(sync = binned.sync!!.copy(meta = meta, pending = null))
            val out = LocalRecord.setCopies(told, mapOf(oid(2) to ItemMeta(oid(2))), t0 + 5_000) { null }
            val put = out.sync!!.pending!!.ops.single()
            assertNull(out.sync!!.meta.item(oid(2))!!.driveCopy)
            assertTrue(put.clock > entry.clock, "above the last name, so that the others hear it")
            if (purge != null && purge > entry.clock) assertTrue(put.clock < purge, "the purge still waits for its answer")
            assertEquals(t0 + 4_000, put.item!!.deletedAt, "and it stays in Recently deleted")
            for (both in listOf(listOf(entry, put), listOf(put, entry))) {
                val end = both.fold(SyncShared(listOf(item(1)), emptyList(), null, SyncMeta())) { have, op -> SyncMerge.applyChange(have, SyncChange(listOf(op)), t0 + 6_000, guard = false).shared }
                assertNull(end.meta.item(oid(2))!!.driveCopy)
            }
        }
    }

    /** The other phone's own clock for the photo stands at or past the delete, as after a timer ran out: no name of this phone fits below, so it is kept here and told after "Keep". */
    @Test
    fun aNameWithNoRoomBelowTheDeleteIsToldAfterKeep() {
        val copy = DriveCopy(oid(500), SyncMeta.QUALITY_HIGH, 400, 400, 300)
        val was = ItemMeta(oid(2), clocks = listOf(FieldClock(ItemFields.ID, date.clock)))
        val m = ManifestV2(generation = 3, items = listOf(item(1), item(2)), sync = held(date).copy(meta = SyncMeta(items = listOf(was))))
        assertTrue(LocalRecord.namedInSilence(m).isEmpty(), "no copy, no name")
        val out = LocalRecord.setCopies(m, mapOf(oid(2) to ItemMeta(oid(2), driveCopy = copy)), t0 + 5_000) { null }
        assertEquals(was.copy(driveCopy = copy), out.sync!!.meta.item(oid(2)))
        assertEquals(setOf(oid(2)), LocalRecord.namedInSilence(out))
        val told = LocalRecord.tellCopies(LocalRecord.keepHeld(out, t0 + 6_000), LocalRecord.namedInSilence(out), t0 + 6_000) { null }
        assertEquals(copy, told.sync!!.pending!!.ops.last().meta!!.driveCopy)
        assertTrue(told.sync!!.pending!!.ops.last().clock > date.clock)
        // Also when the owner put the photo in Recently deleted here in between, so that the other phone's date did nothing any more.
        val binned = LocalRecord.apply(out, out.copy(items = listOf(item(1), item(2).copy(deletedAt = t0 + 5_500))), t0 + 5_500)
        assertEquals(setOf(oid(2)), LocalRecord.namedInSilence(binned))
    }

    @Test
    fun lettingADateAndThePurgesAfterItThroughRemovesEachFileOnce() {
        val copy = DriveCopy(oid(500), SyncMeta.QUALITY_HIGH, 400, 400, 300)
        val ops = arrayOf(date, SyncOp.purge(oid(2), Hlc.of(t0 + 1_500)), SyncOp.purge(oid(2), Hlc.of(t0 + 2_000)))
        val m = ManifestV2(generation = 3, items = listOf(item(1), item(2)), sync = held(*ops).copy(meta = SyncMeta(items = listOf(ItemMeta(oid(2), driveCopy = copy)))))
        val out = LocalRecord.applyHeld(m, t0 + 5_000)
        assertNull(out.sync!!.heldDeletes)
        assertEquals(listOf(oid(1)), out.items.map { it.id })
        assertEquals(ops.toList(), out.sync!!.pending!!.ops, "all are told, as they came")
        assertEquals(Hlc.of(t0 + 2_000), out.sync!!.meta.tombstone(oid(2))!!.clock)
        assertEquals(listOf(Removal(0, oid(2), thumb = false), Removal(0, oid(100_002), thumb = true), Removal(0, copy.id, thumb = false)), out.sync!!.removals)
    }

    /** §26.7: the deletes may be a removed phone's, past what counts of it for the others. Then only this phone can still tell them. */
    @Test
    fun lettingDeletesThroughTellsTheOthersOnceAPhoneWasRemoved() {
        val m = withHeld(item(1), item(2)).let { it.copy(sync = it.sync!!.copy(revoked = listOf(SyncMark(oid(77), 3)))) }
        val out = LocalRecord.applyHeld(m, t0 + 5_000)
        assertEquals(listOf(oid(1)), out.items.map { it.id })
        assertEquals(m.sync!!.heldDeletes!!.ops, out.sync!!.pending!!.ops)
    }

    /** The other phones let the item go and know nothing but its id; this phone changed it after the delete, so it stays. */
    @Test
    fun anItemChangedSinceComesBackWholeWhenTheHeldDeletesAreLetThrough() {
        val m = LocalRecord.apply(withHeld(item(1), item(2)), withHeld(item(1), item(2).copy(caption = "mine")), t0 + 2_000)
        val out = LocalRecord.applyHeld(m, t0 + 5_000)
        assertEquals(listOf(oid(1), oid(2)), out.items.map { it.id })
        val put = out.sync!!.pending!!.ops.last()
        assertEquals(SyncOp.PUT_ITEM to "mine", put.kind to put.item!!.caption)
        assertEquals(put.clock, out.sync!!.meta.item(oid(2))!!.clockOf(ItemFields.ID))
        assertTrue(out.sync!!.removals.isEmpty(), "its files stay on Drive")
    }

    /** The delete may have come on another account: then nobody on this one has heard of it. */
    @Test
    fun lettingHeldDeletesThroughRemovesTheItemAndTellsTheOthers() {
        val m = withHeld(item(1), item(2))
        val out = LocalRecord.applyHeld(m, t0 + 5_000)
        assertNull(out.sync!!.heldDeletes)
        assertEquals(listOf(oid(1)), out.items.map { it.id })
        assertEquals(m.sync!!.heldDeletes!!.ops, out.sync!!.pending!!.ops, "as they came, at their own clock")
        assertTrue(out.sync!!.meta.tombstone(oid(2)) != null)
        assertEquals(listOf(Removal(0, oid(2), thumb = false), Removal(0, oid(100_002), thumb = true)), out.sync!!.removals, "nobody else may be left to remove its files")
        // Nothing held: as it was.
        assertSame(out, LocalRecord.applyHeld(out, t0 + 6_000))
        assertSame(out, LocalRecord.keepHeld(out, t0 + 6_000))
    }
}
