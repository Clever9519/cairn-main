package com.cairnlabs.core.sync

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.AreaSettings
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.FieldClock
import com.cairnlabs.core.format.v2.ItemFields
import com.cairnlabs.core.format.v2.ItemMeta
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.ManifestV2Codec
import com.cairnlabs.core.format.v2.SyncChange
import com.cairnlabs.core.format.v2.SyncMeta
import com.cairnlabs.core.format.v2.SyncOp
import com.cairnlabs.core.format.v2.SyncSnapshot
import com.cairnlabs.core.format.v2.SyncWire
import com.cairnlabs.core.format.v2.Tombstone
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** §26.8 (P34.3): the merge, the mass-delete guard, and several phones settling on one vault. */
class SyncMergeTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val t0 = 1_765_000_000_000L
    private fun clock(ms: Long, n: Int = 0) = Hlc.of(t0 + ms, n)
    private val now = t0 + 10_000_000

    private fun oid(b: Int) = ObjectId.of(ByteArray(16) { i -> if (i < 12) 0x11 else ((b shr ((15 - i) * 8)) and 0xFF).toByte() })

    private fun item(b: Int, caption: String = "", albums: List<ObjectId> = emptyList()) = ItemV2(
        id = oid(b), thumbId = oid(b + 100_000), mediaType = ItemV2.MEDIA_PHOTO, mimeType = "image/jpeg",
        plaintextSize = 1000L + b, createdAt = t0 - b, addedAt = t0, width = 400, height = 300,
        albumIds = albums, caption = caption,
    )

    private fun empty() = SyncShared(emptyList(), emptyList(), null, SyncMeta())

    /**
     * One phone: its shared state, its clock and the change records it wrote. [old]: with the app of before 2026-12-26, which takes
     * the value of the latest clock for `deleted_at` as for any field, and tells nobody.
     */
    private inner class Phone(val name: String, val olderApps: Boolean = false, val old: Boolean = false) {
        /** What it told the others, which is nobody's action. */
        val told = mutableListOf<SyncOp>()
        var shared = empty()
        var clock = 0L
        val log = mutableListOf<SyncChange>()
        val seen = HashMap<Phone, Int>()
        var held: SyncChange? = null
        private var ms = 0L

        fun tick(): Long { ms += 1; clock = Hlc.next(clock, t0 + ms); return clock }

        fun commit(items: List<ItemV2> = shared.items, albums: List<Album> = shared.albums, settings: AreaSettings? = shared.settings, extra: (ObjectId) -> ItemMeta? = { null }) {
            clock = SyncMerge.clockOfEntries(items, SyncMerge.clockOfCommit(shared.items, items, tick()))
            val r = SyncMerge.record(shared, items, albums, settings, clock, now, extra)
            shared = r.shared
            if (r.ops.isNotEmpty()) log += SyncChange(r.ops)
        }

        /** The 30 days of [id] ran out here, or its timer. */
        fun lets(id: ObjectId) {
            val r = SyncMerge.record(shared, shared.items.filter { it.id != id }, shared.albums, shared.settings, tick(), now, byItself = setOf(id))
            shared = r.shared
            log += SyncChange(r.ops)
        }

        fun edit(id: ObjectId, f: (ItemV2) -> ItemV2) = commit(items = shared.items.map { if (it.id == id) f(it) else it })

        fun writeOwn(ops: List<SyncOp>) {
            if (ops.isEmpty()) return
            log += SyncChange(ops)
            shared = byClock(SyncMerge.applyChange(shared, SyncChange(ops), now, guard = false).shared)
        }

        private fun byClock(s: SyncShared): SyncShared {
            if (!old) return s
            val read = seen.flatMap { (p, n) -> p.log.take(n) } + log
            val last = HashMap<ObjectId, SyncOp>()
            for (op in read.flatMap { it.ops }) {
                if (op.kind != SyncOp.PUT_ITEM && ItemFields.DELETED_AT !in op.fields) continue
                val id = op.targetItem!!
                if (last[id].let { it == null || it.clock < op.clock }) last[id] = op
            }
            return SyncShared(
                items = s.items.map { it.copy(deletedAt = last.getValue(it.id).item!!.deletedAt) },
                albums = s.albums,
                settings = s.settings,
                meta = s.meta.copy(items = s.meta.items.map { m ->
                    val clocks = clocksOf(m) + (ItemFields.DELETED_AT to last.getValue(m.id).clock)
                    m.copy(clocks = listOf(FieldClock(ItemFields.ID, clocks.values.min())) + clocks.map { FieldClock(it.key, it.value) }.filter { it.clock > clocks.values.min() })
                }),
            )
        }

        /** Reads every other phone's new records as one merge, as a sync does. */
        fun sync(others: List<Phone>, guard: Boolean = false) {
            val batch = mutableListOf<SyncChange>()
            for (o in others) {
                if (o === this) continue
                val from = seen[o] ?: 0
                batch += o.log.subList(from, o.log.size)
                seen[o] = o.log.size
            }
            if (batch.isEmpty()) return
            val r = SyncMerge.applyChanges(shared, batch, now, guard)
            shared = byClock(r.shared)
            clock = maxOf(clock, r.highestClock)
            if (r.held != null) held = r.held
            if (r.revived.isNotEmpty()) {
                clock = SyncMerge.clockOfEntries(shared.items, tick())
                writeOwn(SyncMerge.reviveOps(r.revived, shared, clock))
            }
            if (old) return
            val tell = SyncMerge.tellOps(r.overruled, shared, olderApps, but = r.revived)
            clock = maxOf(clock, tell.maxOfOrNull { it.clock } ?: 0)
            told += tell
            writeOwn(tell)
        }
    }

    /** Every field's clock, the album list's and the Drive copy's included. */
    private fun clocksOf(m: ItemMeta): Map<Int, Long> = (ItemFields.MUTABLE + ItemFields.ALBUM_IDS + ItemFields.DRIVE_COPY_CLOCK)
        .associateWith { f -> m.clocks.firstOrNull { it.field == f }?.clock ?: m.clockOf(ItemFields.ID) }

    /** [clocksOf], with a repeated date's as of when it counts: a phone that was told of the date has that one, and it means the same. */
    private fun clocksThatCount(s: SyncShared, m: ItemMeta): Map<Int, Long> {
        val date = s.items.first { it.id == m.id }.deletedAt
        return clocksOf(m).mapValues { (f, c) -> if (f == ItemFields.DELETED_AT && date != 0L) minOf(c, maxOf(c.takeIf { date >= Hlc.msOf(it) } ?: 0L, Hlc.of(date))) else c }
    }

    /** A form of the shared state that two phones agree on exactly when they hold the same vault. */
    private fun fingerprint(s: SyncShared): String = buildString {
        append(s.albums.sortedBy { it.id.toHex() }).append('\n')
        append(s.meta.albums).append('\n')
        for (m in s.meta.items.sortedBy { it.id.toHex() }) append(m.id.toHex().takeLast(4)).append(m.albumClocks.map { "${it.albumId.toHex().takeLast(3)}@${it.clock % 1_000_000}${if (it.removed) "x" else ""}" }).append(clocksThatCount(s, m).mapValues { it.value % (1_000_000L shl 16) }).append(m.supersedes).append(m.driveCopy).append('\n')
        for (i in s.items.sortedBy { it.id.toHex() }) {
            append(ManifestV2Codec.itemBytes(i.copy(albumIds = i.albumIds.sortedBy { it.toHex() })).joinToString(",")).append('\n')
        }
        for (a in s.albums.sortedBy { it.id.toHex() }) append(a).append('\n')
        append(s.settings?.let { listOf(it.camera?.toList(), it.gallerySort, it.galleryFilter, it.backupReminderDays) }).append('\n')
        val m = s.meta
        append(m.copy(items = emptyList())).append('\n')
    }

    private fun syncAll(phones: List<Phone>) {
        repeat(2) { for (p in phones) p.sync(phones) }
    }

    @Test
    fun differentFieldsFromTwoPhonesBothLand() {
        val a = Phone("a"); val b = Phone("b")
        a.commit(items = listOf(item(1)))
        syncAll(listOf(a, b))
        a.edit(oid(1)) { it.copy(caption = "beach") }
        b.edit(oid(1)) { it.copy(favourite = true) }
        syncAll(listOf(a, b))
        val x = a.shared.items.single()
        assertEquals("beach", x.caption)
        assertTrue(x.favourite)
        assertEquals(fingerprint(a.shared), fingerprint(b.shared))
    }

    @Test
    fun theLaterEditOfOneFieldWins() {
        val a = Phone("a"); val b = Phone("b")
        a.commit(items = listOf(item(1)))
        syncAll(listOf(a, b))
        a.edit(oid(1)) { it.copy(caption = "first") }
        b.tick(); b.tick(); b.tick()
        b.edit(oid(1)) { it.copy(caption = "second") }
        syncAll(listOf(a, b))
        assertEquals("second", a.shared.items.single().caption)
        assertEquals("second", b.shared.items.single().caption)
    }

    @Test
    fun equalClocksSettleTheSameWayInEitherOrder() {
        val base = SyncMerge.record(empty(), listOf(item(1)), emptyList(), null, clock(1), now).shared
        val c = clock(5)
        val x = SyncChange(listOf(SyncOp.setFields(item(1, caption = "apple"), listOf(ItemFields.CAPTION), c)))
        val y = SyncChange(listOf(SyncOp.setFields(item(1, caption = "zebra"), listOf(ItemFields.CAPTION), c)))
        val one = SyncMerge.applyChange(SyncMerge.applyChange(base, x, now).shared, y, now).shared
        val two = SyncMerge.applyChange(SyncMerge.applyChange(base, y, now).shared, x, now).shared
        assertEquals("zebra", one.items.single().caption)
        assertEquals(fingerprint(one), fingerprint(two))
    }

    @Test
    fun aPurgeRemovesAnItemWithNoLaterChange() {
        val a = Phone("a"); val b = Phone("b")
        a.commit(items = listOf(item(1), item(2)))
        syncAll(listOf(a, b))
        a.commit(items = a.shared.items.filter { it.id != oid(1) })
        syncAll(listOf(a, b))
        assertEquals(listOf(oid(2)), b.shared.items.map { it.id })
        assertNotNull(b.shared.meta.tombstone(oid(1)))
    }

    @Test
    fun aLaterEditBringsAPurgedItemBackEverywhere() {
        val a = Phone("a"); val b = Phone("b"); val c = Phone("c")
        val all = listOf(a, b, c)
        a.commit(items = listOf(item(1)))
        syncAll(all)
        a.commit(items = emptyList())
        b.tick(); b.tick(); b.tick()
        b.edit(oid(1)) { it.copy(caption = "keep me") }
        syncAll(all)
        for (p in all) assertEquals("keep me", p.shared.items.singleOrNull()?.caption, p.name)
        assertEquals(fingerprint(a.shared), fingerprint(c.shared))
        assertEquals(fingerprint(a.shared), fingerprint(b.shared))
    }

    /** §26.8: the answer to a purge is given once. A second one, at a fresh clock, would undo what another phone did since and has not sent. */
    @Test
    fun aPurgeThatIsReadAgainHasHadItsAnswer() {
        fun one(from: SyncShared, vararg ops: SyncOp) = SyncMerge.applyChange(from, SyncChange(ops.toList()), now, guard = false)
        val changed = one(one(empty(), SyncOp.putItem(item(1), clock(0))).shared, SyncOp.setFields(item(1, caption = "mine"), listOf(ItemFields.CAPTION), clock(20))).shared
        val purge = SyncOp.purge(oid(1), clock(10))
        val first = one(changed, purge)
        assertEquals(listOf(oid(1)), first.revived)
        val told = one(first.shared, *SyncMerge.reviveOps(first.revived, first.shared, clock(30)).toTypedArray()).shared
        assertEquals(emptyList(), one(told, purge).revived)
        assertEquals("mine", one(told, purge).shared.items.single().caption)
        // Another purge, that the item outlived too, is another question.
        val later = one(told, SyncOp.setFields(item(1, caption = "again"), listOf(ItemFields.CAPTION), clock(50))).shared
        assertEquals(listOf(oid(1)), one(later, SyncOp.purge(oid(1), clock(40))).revived)

        // It came back out of the snapshot of a phone that never heard of the purge: nobody has written it whole since, so whoever hears of the purge again does.
        val gone = one(one(empty(), SyncOp.putItem(item(1), clock(0))).shared, purge).shared
        assertTrue(gone.items.isEmpty())
        val back = SyncMerge.applySnapshot(gone, SyncSnapshot(ManifestV2(generation = 1, items = changed.items), changed.meta), now, guard = false)
        assertEquals("mine", back.shared.items.single().caption)
        assertEquals(listOf(oid(1)), one(back.shared, purge).revived)
    }

    @Test
    fun anAlbumPairWithEqualClocksKeepsTheAlbum() {
        val album = Album(oid(500), "Trip", t0, null)
        val base = SyncMerge.record(empty(), listOf(item(1, albums = listOf(album.id))), listOf(album), null, clock(1), now).shared
        val c = clock(5)
        val add = SyncChange(listOf(SyncOp.albumAdd(oid(1), album.id, c)))
        val remove = SyncChange(listOf(SyncOp.albumRemove(oid(1), album.id, c)))
        val one = SyncMerge.applyChange(SyncMerge.applyChange(base, remove, now).shared, add, now).shared
        val two = SyncMerge.applyChange(SyncMerge.applyChange(base, add, now).shared, remove, now).shared
        assertEquals(listOf(album.id), one.items.single().albumIds)
        assertEquals(fingerprint(one), fingerprint(two))
    }

    @Test
    fun removingAnAlbumTakesItOffItsItemsAndALaterPutBringsItBack() {
        val a = Phone("a"); val b = Phone("b")
        val album = Album(oid(500), "Trip", t0, null)
        a.commit(items = listOf(item(1, albums = listOf(album.id))), albums = listOf(album))
        syncAll(listOf(a, b))
        assertEquals(listOf(album.id), b.shared.items.single().albumIds)
        a.commit(items = a.shared.items.map { it.copy(albumIds = emptyList()) }, albums = emptyList())
        syncAll(listOf(a, b))
        assertTrue(b.shared.albums.isEmpty())
        assertTrue(b.shared.items.single().albumIds.isEmpty())
        b.commit(albums = listOf(album.copy(name = "Trip again")))
        syncAll(listOf(a, b))
        assertEquals("Trip again", a.shared.albums.single().name)
        assertEquals(fingerprint(a.shared), fingerprint(b.shared))
    }

    @Test
    fun aMassDeleteIsHeldAndKeepingItUndoesItEverywhere() {
        val a = Phone("a"); val b = Phone("b")
        a.commit(items = (1..60).map { item(it) })
        syncAll(listOf(a, b))
        a.commit(items = a.shared.items.map { if (it.id.toHex() < oid(56).toHex()) it.copy(deletedAt = t0 + 5) else it })
        b.sync(listOf(a), guard = true)
        assertEquals(0, b.shared.items.count { it.deletedAt != 0L })
        val held = assertNotNull(b.held)
        assertEquals(55, held.ops.size)

        // Keep: b's own clears win on a too.
        b.writeOwn(SyncMerge.keepOps(held, b.shared, b.tick()))
        a.sync(listOf(b))
        assertEquals(0, a.shared.items.count { it.deletedAt != 0L })
    }

    @Test
    fun applyingAHeldDeleteDeletes() {
        val base = SyncMerge.record(empty(), (1..10).map { item(it) }, emptyList(), null, clock(1), now).shared
        val change = SyncChange((1..3).map { SyncOp.purge(oid(it), clock(5)) })
        val r = SyncMerge.applyChange(base, change, now)
        assertEquals(10, r.shared.items.size)
        val held = assertNotNull(r.held)
        val applied = SyncMerge.applyChange(r.shared, held, now, guard = false)
        assertEquals(7, applied.shared.items.size)
        assertEquals(3, applied.deleted)
    }

    @Test
    fun aSmallDeleteIsNotHeld() {
        val base = SyncMerge.record(empty(), (1..10).map { item(it) }, emptyList(), null, clock(1), now).shared
        val r = SyncMerge.applyChange(base, SyncChange(listOf(SyncOp.purge(oid(1), clock(5)))), now)
        assertNull(r.held)
        assertEquals(9, r.shared.items.size)
    }

    /** Ten photos, of which three were deleted elsewhere by [ops], so the owner is asked; then ten more, among which three are no longer many. */
    private fun asked(ops: List<SyncOp>): Pair<SyncShared, SyncChange> {
        val ten = SyncMerge.record(empty(), (1..10).map { item(it) }, emptyList(), null, clock(1), now).shared
        val r = SyncMerge.applyChange(ten, SyncChange(ops), now)
        val held = assertNotNull(r.held)
        assertEquals(ops, held.ops)
        return SyncMerge.record(r.shared, r.shared.items + (11..20).map { item(it) }, emptyList(), null, clock(6), now).shared to held
    }

    private fun readAgain(base: SyncShared, waiting: SyncChange?, vararg ops: SyncOp) = SyncMerge.applyAll(base, emptyList(), listOf(SyncChange(ops.toList())), now, waiting = waiting)

    @Test
    fun aDeleteThatWaitsForTheOwnerWaitsOnWhenItIsReadAgain() {
        val purges = (1..3).map { SyncOp.purge(oid(it), clock(5)) }.toTypedArray()
        val (base, held) = asked(purges.toList())
        assertEquals(17, readAgain(base, null, *purges).shared.items.size, "by the numbers alone it would go")

        val r = readAgain(base, held, *purges)
        assertEquals(base.items, r.shared.items)
        assertTrue(r.held == null && r.deleted == 0 && r.shared.meta.purged.isEmpty(), "nothing new to ask")
        // The same in a snapshot, of the phone that made it or of one that let it through.
        val theirs = SyncMerge.applyChange(base, SyncChange(purges.toList()), now, guard = false).shared
        val snapshot = SyncSnapshot(ManifestV2(generation = 1, items = theirs.items), theirs.meta)
        assertEquals(base.items.map { it.id }, SyncMerge.applyAll(base, listOf(snapshot), emptyList(), now, waiting = held).shared.items.map { it.id })

        val older = SyncOp.purge(oid(1), clock(4))
        val withOlder = readAgain(base, held, older)
        assertEquals(20, withOlder.shared.items.size)
        assertEquals(listOf(older), withOlder.held?.ops, "it waits with the others")
    }

    @Test
    fun whatWaitsForTheOwnerDoesNotCountForALaterDelete() {
        val purges = (1..3).map { SyncOp.purge(oid(it), clock(5)) }.toTypedArray()
        val (base, held) = asked(purges.toList())
        fun gone(r: SyncMerge.Result) = base.items.map { it.id }.toSet() - r.shared.items.map { it.id }.toSet()

        val few = readAgain(base, held, *purges, SyncOp.purge(oid(11), clock(7)), SyncOp.purge(oid(12), clock(7)))
        assertEquals(setOf(oid(11), oid(12)), gone(few), "two of twenty, though five were read")
        assertNull(few.held)

        val later = SyncOp.purge(oid(1), clock(7))
        val same = readAgain(base, held, *purges, later)
        assertEquals(emptySet(), gone(same), "deleted once more, later: the owner is still being asked")
        assertEquals(listOf(later), same.held?.ops, "it waits with the others")

        val many = (11..15).map { SyncOp.purge(oid(it), clock(7)) }
        val r = readAgain(base, held, *purges, *many.toTypedArray())
        assertEquals(emptySet(), gone(r))
        assertEquals(many, r.held?.ops, "only these are new")
    }

    @Test
    fun aHeldRecentlyDeletedWaitsOnToo() {
        val bins = (1..3).map { SyncOp.setFields(item(it).copy(deletedAt = t0 + 5), listOf(ItemFields.DELETED_AT), clock(5)) }.toTypedArray()
        val (base, held) = asked(bins.toList())
        assertEquals(3, readAgain(base, null, *bins).shared.items.count { it.deletedAt != 0L })
        assertEquals(base.items, readAgain(base, held, *bins).shared.items)

        // Written whole since, by a phone that had it in there: the date is the old one, the rest counts.
        val whole = readAgain(base, held, SyncOp.putItem(item(1, caption = "c").copy(deletedAt = t0 + 5), clock(9)))
        val one = whole.shared.items.single { it.id == oid(1) }
        assertTrue(one.deletedAt == 0L && one.caption == "c" && whole.held == null)

        // Its 30 days ran out where it was in there.
        val out = SyncOp.purge(oid(1), clock(5))
        val r = readAgain(base, held, out)
        assertEquals(20, r.shared.items.size)
        assertEquals(listOf(out), r.held?.ops)

        // Binned once more, later: that waits with it.
        val later = SyncOp.setFields(item(1).copy(deletedAt = t0 + 8), listOf(ItemFields.DELETED_AT), clock(8))
        val r2 = readAgain(base, held, *bins, later)
        assertEquals(base.items, r2.shared.items)
        assertEquals(listOf(later), r2.held?.ops)
    }

    private fun bin(b: Int, at: Long) = SyncOp.setFields(item(b).copy(deletedAt = t0 + at), listOf(ItemFields.DELETED_AT), clock(at))
    private fun restore(b: Int, at: Long) = SyncOp.setFields(item(b), listOf(ItemFields.DELETED_AT), clock(at))
    private fun after(base: SyncShared, ops: List<SyncOp>) = SyncMerge.applyChange(base, SyncChange(ops), now, guard = false).shared
    private fun SyncShared.inBin() = items.filter { it.deletedAt != 0L }.map { it.id }

    /** What the phone goes on asking about after [r], as a sync saves it. */
    private fun SyncChange.and(r: SyncMerge.Result) = SyncChange(ops + r.held?.ops.orEmpty())

    /** The other phone moved them to Recently deleted, and emptied it before the owner answered here. */
    @Test
    fun aPurgeOfWhatWaitsAsADateWaitsWithIt() {
        val bins = (1..3).map { bin(it, 5) }
        val purges = (1..3).map { SyncOp.purge(oid(it), clock(7)) }
        val (base, held) = asked(bins)
        assertEquals(17, readAgain(base, null, *purges.toTypedArray()).shared.items.size, "by the numbers alone they would go")

        val r = readAgain(base, held, *purges.toTypedArray())
        assertEquals(base.items, r.shared.items)
        assertTrue(r.deleted == 0 && r.revived.isEmpty() && r.shared.meta.purged.isEmpty())
        assertEquals(purges, r.held?.ops)
        val both = held.and(r)

        // Read again from the start of the set, or in a snapshot that has the tombstones and no such items: nothing new, however often.
        val theirs = after(base, bins + purges)
        assertEquals(17, theirs.items.size)
        fun snapshot() = SyncSnapshot(ManifestV2(generation = 1, items = theirs.items), theirs.meta)
        repeat(2) {
            val again = readAgain(r.shared, both, *(bins + purges).toTypedArray())
            assertEquals(base.items, again.shared.items)
            assertNull(again.held)
            val inSnapshot = SyncMerge.applyAll(r.shared, listOf(snapshot()), emptyList(), now, waiting = both)
            assertEquals(base.items.map { it.id }, inSnapshot.shared.items.map { it.id })
            assertNull(inSnapshot.held)
        }
        // The snapshot may be the first to say so. And one that says nothing of them takes nothing away.
        assertEquals(purges, SyncMerge.applyAll(base, listOf(snapshot()), emptyList(), now, waiting = held).held?.ops)
        val silent = SyncSnapshot(ManifestV2(generation = 1, items = theirs.items), theirs.meta.copy(purged = emptyList()))
        val quiet = SyncMerge.applyAll(r.shared, listOf(silent), emptyList(), now, waiting = both)
        assertTrue(quiet.held == null && quiet.shared.items.size == 20)
        // Both read in one merge, before anything waited.
        asked(bins + purges)

        // "Delete": the last one counts. "Keep": one op for each, and it wins over both on every phone.
        assertEquals((4..20).map { oid(it) }, after(r.shared, both.ops).items.map { it.id })
        val keep = SyncMerge.keepOps(both, r.shared, clock(9))
        assertEquals((1..3).map { SyncOp.PUT_ITEM to oid(it) }, keep.map { it.kind to it.targetItem })
        for (phone in listOf(r.shared, theirs, after(base, bins))) {
            val kept = after(phone, keep)
            assertEquals(20, kept.items.size)
            assertEquals(emptyList(), kept.inBin())
        }
    }

    /** Only the purge waited; then the owner moved the photos to Recently deleted here. "Keep" is about the purge and takes nothing out. */
    @Test
    fun keepingWhatTheOwnerMovedToRecentlyDeletedMeanwhileLeavesItThere() {
        val bins = (1..3).map { bin(it, 5) }
        val purges = (1..3).map { SyncOp.purge(oid(it), clock(7)) }
        val (base, held) = asked(purges)
        for (own in listOf(6L, 4L)) {
            val here = after(base, (1..3).map { bin(it, own) })
            assertEquals(3, here.inBin().size)
            // The set read again from its start tells the date as well, a later one than the owner's or an earlier one.
            val r = readAgain(here, held, *(bins + purges).toTypedArray())
            assertEquals(here.items, r.shared.items)
            val both = held.and(r)
            assertEquals(3, both.ops.count { it.kind == SyncOp.SET_FIELDS }, "the date waits too")
            val keep = SyncMerge.keepOps(both, r.shared, clock(9))
            for (phone in listOf(r.shared, base, after(base, bins), after(base, bins + purges))) {
                val kept = after(phone, keep)
                assertEquals(20, kept.items.size)
                assertEquals((1..3).associate { oid(it) to t0 + maxOf(own, 5) }, kept.items.filter { it.deletedAt != 0L }.associate { it.id to it.deletedAt })
            }
            assertEquals((4..20).map { oid(it) }, after(r.shared, both.ops).items.map { it.id }, "Delete")
        }
    }

    /** Emptied in rounds, each of them small. What the owner is not asked about goes on being judged by itself, and only that counts. */
    @Test
    fun smallRoundsOfWhatWaitsNeverGoThrough() {
        val (start, held) = asked((1..3).map { bin(it, 5) })
        var base = start
        var waiting = held
        for (i in 1..3) {
            val mine = SyncOp.purge(oid(i), clock(6L + i))
            val r = readAgain(base, waiting, mine, SyncOp.purge(oid(10 + i), clock(6L + i)))
            assertEquals(setOf(oid(10 + i)), base.items.map { it.id }.toSet() - r.shared.items.map { it.id }.toSet(), "round $i")
            assertEquals(1, r.deleted)
            assertEquals(listOf(mine), r.held?.ops)
            base = r.shared
            waiting = waiting.and(r)
        }
        assertEquals(6, waiting.ops.size)

        // 17 are left. Three of the others are not many, though with those that wait it would be six.
        val anew = (1..3).map { SyncOp.purge(oid(it), clock(12)) }
        val few = (14..16).map { SyncOp.purge(oid(it), clock(12)) }
        val r = readAgain(base, waiting, *(anew + few).toTypedArray())
        assertEquals((14..16).map { oid(it) }.toSet(), base.items.map { it.id }.toSet() - r.shared.items.map { it.id }.toSet())
        assertEquals(anew, r.held?.ops)
        // Four are.
        val many = (14..17).map { SyncOp.purge(oid(it), clock(12)) }
        val more = readAgain(base, waiting, *(anew + many).toTypedArray())
        assertEquals(17, more.shared.items.size)
        assertEquals(anew + many, more.held?.ops, "each once")
    }

    @Test
    fun oneTakenOutElsewhereAndDeletedAnewWaitsOn() {
        val bins = (1..3).map { bin(it, 5) }
        val (base, held) = asked(bins)
        val back = restore(1, 6)
        val anew = bin(1, 7)
        val between = readAgain(base, held, back)
        assertNull(between.held)
        // Not deleted again: it is still asked about, and "Delete" leaves it where the other phone put it.
        assertEquals(listOf(oid(2), oid(3)), after(between.shared, held.ops).inBin())

        for ((how, r) in listOf("one merge" to readAgain(base, held, back, anew), "two" to readAgain(between.shared, held, anew))) {
            assertEquals(emptyList(), r.shared.inBin(), how)
            assertEquals(listOf(anew), r.held?.ops, how)
            val all = held.and(r)
            assertEquals((1..3).map { oid(it) }, after(r.shared, all.ops).inBin(), "Delete, $how")
            val keep = SyncMerge.keepOps(all, r.shared, clock(9))
            assertEquals(3, keep.size)
            for (phone in listOf(r.shared, after(base, bins + back + anew))) assertEquals(emptyList(), after(phone, keep).inBin(), "Keep, $how")
        }
    }

    @Test
    fun oneBroughtBackElsewhereAndPurgedAnewWaitsOn() {
        val purges = (1..3).map { SyncOp.purge(oid(it), clock(5)) }
        val (base, held) = asked(purges)
        val back = SyncOp.putItem(item(1, caption = "back"), clock(6))
        val anew = SyncOp.purge(oid(1), clock(7))
        for (r in listOf(readAgain(base, held, back, anew), readAgain(readAgain(base, held, back).shared, held, anew))) {
            assertEquals(20, r.shared.items.size)
            assertEquals("back", r.shared.items.single { it.id == oid(1) }.caption)
            assertTrue(r.revived.isEmpty() && r.held?.ops == listOf(anew))
            val all = held.and(r)
            assertEquals((4..20).map { oid(it) }, after(r.shared, all.ops).items.map { it.id }, "Delete")
            val keep = SyncMerge.keepOps(all, r.shared, clock(9))
            for (phone in listOf(r.shared, after(base, purges + back + anew))) assertEquals(20, after(phone, keep).items.size, "Keep")
        }
    }

    /** The change made here wins over the delete that waits. Whether it wins over the next one too is for the clock to say, not whether the owner is asked. */
    @Test
    fun aHeldItemChangedHereSinceWaitsWhenItIsDeletedLaterStill() {
        val purges = (1..3).map { SyncOp.purge(oid(it), clock(5)) }.toTypedArray()
        val (base, held) = asked(purges.toList())
        val mine = SyncMerge.record(base, base.items.map { if (it.id == oid(1)) it.copy(caption = "mine") else it }, emptyList(), null, clock(8), now).shared
        for (alsoTheOld in listOf(false, true)) {
            fun read(purge: SyncOp) = readAgain(mine, held, *(if (alsoTheOld) purges else emptyArray()), purge)
            val before = read(SyncOp.purge(oid(1), clock(7)))
            assertEquals(20, before.shared.items.size)
            assertEquals(listOf(oid(1)), before.revived, "it wins over both, and is told at once")
            assertNull(before.held)

            for (at in listOf(8L, 9L)) {
                val newer = SyncOp.purge(oid(1), clock(at))
                val r = read(newer)
                assertEquals("mine", r.shared.items.single { it.id == oid(1) }.caption)
                assertEquals(20, r.shared.items.size)
                assertTrue(r.revived.isEmpty() && r.shared.meta.purged.isEmpty())
                assertEquals(listOf(newer), r.held?.ops)
                assertEquals((4..20).map { oid(it) }, after(r.shared, held.and(r).ops).items.map { it.id }, "Delete")
            }
        }
    }

    /** The same for Recently deleted: deleted and taken out again here while the owner is asked. */
    @Test
    fun aHeldItemTakenOutHereSinceWaitsWhenItIsBinnedLaterStill() {
        val (base, held) = asked((1..3).map { bin(it, 5) })
        val mine = after(base, listOf(bin(1, 6), restore(1, 8)))
        val before = readAgain(mine, held, bin(1, 7))
        assertTrue(before.shared.inBin().isEmpty() && before.held == null)
        val newer = bin(1, 9)
        val r = readAgain(mine, held, newer)
        assertEquals(emptyList(), r.shared.inBin())
        assertEquals(listOf(newer), r.held?.ops)
        assertEquals((1..3).map { oid(it) }, after(r.shared, held.and(r).ops).inBin(), "Delete")
    }

    /** As before: the change made here since wins over the delete, and is told, whatever the owner answers about the others. */
    @Test
    fun aHeldItemChangedHereSinceIsToldWhenTheDeleteIsReadAgain() {
        val purges = (1..3).map { SyncOp.purge(oid(it), clock(5)) }.toTypedArray()
        val (base, held) = asked(purges.toList())
        val mine = SyncMerge.record(base, base.items.map { if (it.id == oid(1)) it.copy(caption = "mine") else it }, emptyList(), null, clock(8), now).shared
        val r = readAgain(mine, held, *purges)
        assertEquals(20, r.shared.items.size)
        assertEquals(listOf(oid(1)), r.revived)
        assertNull(r.held)
    }

    @Test
    fun aClockFarAheadIsDropped() {
        val base = SyncMerge.record(empty(), listOf(item(1)), emptyList(), null, clock(1), now).shared
        val ahead = Hlc.of(now + 25L * 60 * 60 * 1000)
        val change = SyncChange(listOf(SyncOp.setFields(item(1, caption = "x"), listOf(ItemFields.CAPTION), ahead)))
        assertTrue(SyncMerge.isDamaged(change, now))
        val r = SyncMerge.applyChange(base, change, now)
        assertEquals("", r.shared.items.single().caption)
        assertEquals(1, r.dropped)
    }

    @Test
    fun tombstonesAreKept180Days() {
        val base = SyncMerge.record(empty(), listOf(item(1)), emptyList(), null, clock(1), now).shared
        val r = SyncMerge.applyChange(base, SyncChange(listOf(SyncOp.purge(oid(1), clock(5)))), now, guard = false).shared
        // From when this phone learned of it, not from its clock: that is weeks old when the 30 days ran out.
        assertEquals(now, assertNotNull(r.meta.tombstone(oid(1))).at)
        fun after(ms: Long) = SyncMerge.applyChange(r, SyncChange(emptyList()), now + ms).shared.meta.tombstone(oid(1))
        assertNotNull(after(SyncMerge.TOMBSTONE_KEEP_MS))
        assertNull(after(SyncMerge.TOMBSTONE_KEEP_MS + 1))
    }

    @Test
    fun whereTwoDisagreeWhenTheyLearnedOfAPurgeTheLaterCounts() {
        fun known(at: Long) = SyncMeta(purged = listOf(Tombstone(oid(1), clock(5), at)))
        fun read(mine: Long?, theirs: Long): Long {
            val base = SyncShared(emptyList(), emptyList(), null, mine?.let(::known) ?: SyncMeta())
            val r = SyncMerge.applySnapshot(base, SyncSnapshot(ManifestV2(1, emptyList()), known(theirs)), now).shared
            return r.meta.tombstone(oid(1))!!.at
        }
        assertEquals(now - 1000, read(now - 1000, now - 5000))
        assertEquals(now - 1000, read(now - 5000, now - 1000))
        assertEquals(now - 5000, read(null, now - 5000), "not from now: two phones would remind each other for ever")
        assertEquals(now, read(now - 1000, Long.MAX_VALUE), "a phone years ahead in time")
    }

    /** Nobody restores anything: a later change alone does not take the photo out of Recently deleted, and it goes in the end. */
    @Test
    fun aLaterChangeBringsItBackIntoRecentlyDeletedAndThenItGoes() {
        val a = Phone("a"); val b = Phone("b"); val c = Phone("c")
        val all = listOf(a, b, c)
        a.commit(items = listOf(item(1), item(2)))
        a.edit(oid(1)) { it.copy(deletedAt = t0 + 1) }
        syncAll(all)
        val date = a.shared.items.first { it.id == oid(1) }.deletedAt
        // Two phones made a smaller copy of it meanwhile, and nobody heard.
        repeat(5) { b.tick() }
        b.commit { if (it == oid(1)) ItemMeta(it, driveCopy = DriveCopy(oid(900), 2, 1000, 100, 100)) else null }
        repeat(9) { c.tick() }
        c.commit { if (it == oid(1)) ItemMeta(it, driveCopy = DriveCopy(oid(901), 2, 1000, 100, 100)) else null }
        a.lets(oid(1))
        assertTrue(a.shared.items.none { it.id == oid(1) })
        syncAll(all)
        for (p in all) assertEquals(date, p.shared.items.first { it.id == oid(1) }.deletedAt, "${p.name}: there again, with the old date")
        a.lets(oid(1))
        syncAll(all)
        val written = all.sumOf { it.log.size }
        repeat(2) { syncAll(all) }
        for (p in all) assertEquals(listOf(oid(2)), p.shared.items.map { it.id }, p.name)
        assertEquals(written, all.sumOf { it.log.size }, "and that is the end of it")
    }

    @Test
    fun whateverWasDoneSinceWinsOverWhatWentByItself() {
        for (change in listOf<(ItemV2) -> ItemV2>({ it.copy(deletedAt = 0) }, { it.copy(deletedAt = 0, caption = "kept") })) {
            val a = Phone("a"); val b = Phone("b"); val c = Phone("c")
            a.commit(items = listOf(item(1), item(2)))
            a.edit(oid(1)) { it.copy(deletedAt = t0 + 1) }
            syncAll(listOf(a, b, c))
            b.edit(oid(1), change)
            repeat(50) { a.tick() } // long after
            a.lets(oid(1))
            c.sync(listOf(a))
            assertTrue(c.shared.items.none { it.id == oid(1) })
            syncAll(listOf(a, b, c))
            syncAll(listOf(a, b, c))
            for (p in listOf(a, b, c)) assertEquals(0L, p.shared.items.first { it.id == oid(1) }.deletedAt, p.name)
            assertEquals(fingerprint(a.shared), fingerprint(b.shared))
            assertEquals(fingerprint(a.shared), fingerprint(c.shared))
        }
    }

    @Test
    fun clocksAreKeptCompactly() {
        val r = SyncMerge.record(empty(), listOf(item(1)), emptyList(), null, clock(1), now)
        val m = r.shared.meta.item(oid(1))!!
        assertEquals(listOf(FieldClock(ItemFields.ID, clock(1))), m.clocks)
        val r2 = SyncMerge.record(r.shared, listOf(item(1, caption = "c")), emptyList(), null, clock(2), now)
        assertEquals(listOf(FieldClock(ItemFields.ID, clock(1)), FieldClock(ItemFields.CAPTION, clock(2))), r2.shared.meta.item(oid(1))!!.clocks)
        assertEquals(listOf(SyncOp.SET_FIELDS), r2.ops.map { it.kind })
    }

    @Test
    fun recordWritesTheRightOps() {
        val album = Album(oid(500), "Trip", t0, null)
        val s = SyncMerge.record(empty(), listOf(item(1), item(2)), listOf(album), null, clock(1), now).shared
        val r = SyncMerge.record(
            s, listOf(item(1, albums = listOf(album.id)), item(3)), emptyList(), AreaSettings(gallerySort = 2), clock(2), now,
        )
        val kinds = r.ops.map { it.kind }.sorted()
        assertEquals(
            listOf(SyncOp.PUT_ITEM, SyncOp.PURGE, SyncOp.REMOVE_ALBUM, SyncOp.ALBUM_ADD, SyncOp.SETTINGS).sorted(),
            kinds,
        )
    }

    @Test
    fun aMidFoldItemIsNotSyncedUntilItsFoldIsDone() {
        val fold = com.cairnlabs.core.crypto.SecretBytes.of(ByteArray(ItemV2.PENDING_FOLD_BYTES))
        val s = SyncMerge.record(empty(), listOf(item(1)), emptyList(), null, clock(1), now).shared
        val r = SyncMerge.record(s, listOf(item(1), item(2).copy(pendingFold = fold)), emptyList(), null, clock(2), now)
        assertTrue(r.ops.isEmpty())
        val r2 = SyncMerge.record(r.shared, listOf(item(1), item(2)), emptyList(), null, clock(3), now)
        assertEquals(listOf(SyncOp.PUT_ITEM), r2.ops.map { it.kind })
        fold.close()
    }

    @Test
    fun aPhotoCopyAndTheQualityTravel() {
        val copy = DriveCopy(oid(900), SyncMeta.QUALITY_HIGH, 500, 400, 300)
        val a = Phone("a"); val b = Phone("b")
        a.commit(items = listOf(item(1))) { if (it == oid(1)) ItemMeta(it, driveCopy = copy) else null }
        a.writeOwn(listOf(SyncOp.quality(SyncMeta.QUALITY_SAVER, a.tick())))
        syncAll(listOf(a, b))
        assertEquals(copy, b.shared.meta.item(oid(1))?.driveCopy)
        assertEquals(SyncMeta.QUALITY_SAVER, b.shared.meta.quality)
    }

    @Test
    fun putItemMetaAndQualityRoundTripOnTheWire() {
        val copy = DriveCopy(oid(900), SyncMeta.QUALITY_SAVER, 500, 400, 300)
        val change = SyncChange(
            listOf(
                SyncOp.putItem(item(1), clock(1), ItemMeta(oid(1), supersedes = oid(2), driveCopy = copy)),
                SyncOp.quality(SyncMeta.QUALITY_HIGH, clock(2)),
            ),
        )
        val back = SyncWire.decodeChange(SyncWire.encodeChange(change))
        assertEquals(change, back)
        assertEquals(copy, back.ops[0].meta?.driveCopy)
        assertEquals(oid(2), back.ops[0].meta?.supersedes)
        assertEquals(SyncMeta.QUALITY_HIGH, back.ops[1].quality)
    }

    @Test
    fun aSnapshotGivesTheSameVaultAsTheRecords() {
        val a = Phone("a"); val b = Phone("b")
        val album = Album(oid(500), "Trip", t0, null)
        a.commit(items = (1..5).map { item(it, albums = listOf(album.id)) }, albums = listOf(album))
        b.sync(listOf(a))
        b.edit(oid(2)) { it.copy(caption = "two") }
        a.commit(items = a.shared.items.filter { it.id != oid(3) })
        syncAll(listOf(a, b))

        // c joins from a's snapshot alone.
        val m = ManifestV2(1, a.shared.items, a.shared.albums, a.shared.settings)
        val c = SyncMerge.applySnapshot(empty(), SyncSnapshot(m, a.shared.meta), now, guard = false).shared
        assertEquals(fingerprint(a.shared), fingerprint(c))
    }

    @Test
    fun readingFolderOrderDoesNotMatter() {
        val a = Phone("a"); val b = Phone("b"); val c = Phone("c"); val d = Phone("d")
        a.commit(items = listOf(item(1)))
        b.sync(listOf(a))
        b.edit(oid(1)) { it.copy(caption = "from b") }
        // d reads b before a, in one sync.
        d.sync(listOf(b, a))
        c.sync(listOf(a, b))
        assertEquals("from b", d.shared.items.single().caption)
        assertEquals(fingerprint(c.shared), fingerprint(d.shared))
    }

    /** B's snapshot has X binned at one clock and captioned at a later one; A's record restores it in between. */
    @Test
    fun aChangeOlderThanASnapshotsEntryStillCountsForAPhoneThatJoins() {
        val album = Album(oid(500), "Trip", t0, null)
        val a = Phone("a"); val b = Phone("b")
        a.commit(items = listOf(item(1), item(2)), albums = listOf(album))
        b.sync(listOf(a))
        b.edit(oid(1)) { it.copy(deletedAt = t0) }
        a.sync(listOf(b))
        val before = a.log.size
        a.edit(oid(1)) { it.copy(deletedAt = 0) }
        a.edit(oid(1)) { it.copy(albumIds = listOf(album.id)) }
        // At once with the entry's own clock, too: no order says which comes first.
        b.clock = maxOf(b.clock, a.clock)
        b.edit(oid(1)) { it.copy(caption = "later") }
        val snapshot = SyncSnapshot(ManifestV2(1, b.shared.items, b.shared.albums, b.shared.settings), b.shared.meta)
        val r = SyncMerge.applyAll(empty(), listOf(snapshot), a.log.drop(before), now)
        val x = r.shared.items.first { it.id == oid(1) }
        assertEquals(0L, x.deletedAt)
        assertEquals("later", x.caption)
        assertEquals(listOf(album.id), x.albumIds)
        assertEquals(0, r.dropped)
        assertEquals(0, r.deleted)
        b.sync(listOf(a))
        assertEquals(fingerprint(b.shared), fingerprint(r.shared))
    }

    /** What finds no item, before or after the rest of the merge, is still told of as dropped, but not when a purge explains it. */
    @Test
    fun aChangeOfAnItemThatNeverComesIsDropped() {
        val x = item(1)
        val change = SyncChange(listOf(SyncOp.setFields(x, listOf(ItemFields.CAPTION), clock(5)), SyncOp.albumAdd(x.id, oid(500), clock(6))))
        assertEquals(2, SyncMerge.applyChange(empty(), change, now).dropped)
        val purged = SyncMerge.applyAll(empty(), emptyList(), listOf(change, SyncChange(listOf(SyncOp.purge(x.id, clock(7))))), now)
        assertEquals(0, purged.dropped)
        assertTrue(purged.shared.items.isEmpty())
    }

    /** One as old as the oldest purge still remembered is for an item that was deleted and forgotten; any later one is still told of. */
    @Test
    fun aChangeOfAnItemWhosePurgeIsForgottenIsNotDropped() {
        val x = item(1)
        fun dropped(age: Long) = SyncMerge.applyChange(empty(), SyncChange(listOf(SyncOp.setFields(x, listOf(ItemFields.CAPTION), Hlc.of(now - age)))), now).dropped
        assertEquals(0, dropped(SyncMerge.TOMBSTONE_KEEP_MS + 1))
        assertEquals(1, dropped(SyncMerge.TOMBSTONE_KEEP_MS))
        assertEquals(1, dropped(0))
    }

    /** Whoever joins from snapshots and the records after them has the vault of those that read every record, in whatever order it reads. */
    @Test
    fun snapshotsAndLaterRecordsGiveTheVaultOfThoseWhoReadEveryRecord() {
        for (seed in 1..80) {
            val rnd = Random(seed)
            val phones = (1..3).map { Phone("p$it") }
            val albums = (0 until 2).map { Album(oid(700 + it), "A$it", t0, null) }
            phones[0].commit(items = (1..4).map { item(it) }, albums = albums)
            syncAll(phones)
            val snapshots = HashMap<Phone, Pair<SyncSnapshot, Int>>()
            fun snapshot(p: Phone) { snapshots[p] = SyncSnapshot(ManifestV2(1, p.shared.items, p.shared.albums, p.shared.settings), p.shared.meta) to p.log.size }
            phones.forEach(::snapshot)
            repeat(60) {
                val p = phones.random(rnd)
                p.clock = maxOf(p.clock, clock(it * 10L)) // the phones' dates are about right
                val id = p.shared.items.random(rnd).id
                when (rnd.nextInt(8)) {
                    0 -> p.edit(id) { i -> i.copy(caption = "c$it") }
                    1 -> p.edit(id) { i -> i.copy(favourite = !i.favourite) }
                    2 -> p.edit(id) { i -> i.copy(deletedAt = if (i.deletedAt == 0L) t0 + 1 else 0) }
                    3 -> albums.random(rnd).id.let { al -> p.edit(id) { i -> i.copy(albumIds = if (al in i.albumIds) i.albumIds - al else i.albumIds + al) } }
                    4 -> p.sync(phones.shuffled(rnd))
                    5 -> snapshot(p)
                    // One that the other phones' snapshots may not have yet.
                    else -> p.commit(items = p.shared.items + item(100 + it))
                }
            }
            val read = phones.map { p -> snapshots.getValue(p) to p.log.drop(snapshots.getValue(p).second) }
            val joined = List(3) {
                val order = read.shuffled(rnd)
                SyncMerge.applyAll(empty(), order.map { it.first.first }, order.flatMap { it.second }, now, guard = false)
            }
            repeat(3) { for (p in phones) p.sync(phones.shuffled(rnd)) }
            for (j in joined) {
                assertEquals(fingerprint(phones[0].shared), fingerprint(j.shared), "seed $seed")
                assertEquals(0, j.dropped, "seed $seed")
            }
        }
    }

    // ---- Recently deleted: a restore wins over the delete before it (approved by Owner 2026-12-26) ----

    private val hour = 60L * 60 * 1000

    /** The photo as every phone has it to begin with, and what one phone after another did, each at its clock. */
    private val added = SyncOp.putItem(item(1), clock(0))
    private fun binned(at: Long, n: Int = 0, date: Long = t0 + at) = SyncOp.setFields(item(1).copy(deletedAt = date), listOf(ItemFields.DELETED_AT), clock(at, n))
    private fun restored(at: Long, n: Int = 0) = SyncOp.setFields(item(1), listOf(ItemFields.DELETED_AT), clock(at, n))
    /** The whole entry again, for the name of its smaller copy: the date is what that phone knew. */
    private fun again(at: Long, date: Long, n: Int = 0, copy: Int = 900) =
        SyncOp.putItem(item(1).copy(deletedAt = date), clock(at, n), ItemMeta(oid(1), driveCopy = DriveCopy(oid(copy), 2, 1000, 100, 100)))

    private fun merged(vararg ops: SyncOp, from: SyncShared = empty()) = ops.fold(from) { s, op -> SyncMerge.applyChange(s, SyncChange(listOf(op)), now, guard = false).shared }
    private val SyncShared.date get() = items.single().deletedAt

    private fun <T> orders(all: List<T>): List<List<T>> = if (all.size < 2) listOf(all) else all.flatMap { x -> orders(all - x).map { listOf(x) + it } }

    /** [ops], after the photo was added, end the same in every order, one by one and as one merge; the date they end with. */
    private fun ends(vararg ops: SyncOp): Long {
        val all = orders(ops.toList()).flatMap { o -> listOf(merged(added, *o.toTypedArray()), SyncMerge.applyChange(empty(), SyncChange(listOf(added) + o), now, guard = false).shared) }
        for (s in all) assertEquals(fingerprint(all[0]), fingerprint(s))
        return all[0].date
    }

    @Test
    fun aRestoreWinsOverTheWholeEntryOfAPhoneThatHasNotHeardOfIt() {
        assertEquals(0, ends(binned(1000), restored(5000), again(9000, t0 + 1000)))
        assertEquals(0, ends(binned(1000), restored(5000), again(9000, t0 + 1000), again(9500, t0 + 1000, copy = 901)), "however often it is sent")
    }

    @Test
    fun theRestOfThatWholeEntryStillCounts() {
        val s = merged(added, binned(1000), restored(5000), again(9000, t0 + 1000))
        assertEquals(oid(900), s.meta.item(oid(1))?.driveCopy?.id)
        assertTrue(merged(SyncOp.purge(oid(1), clock(8000)), from = s).items.isNotEmpty(), "a purge between the two does not take it")
        assertTrue(merged(SyncOp.purge(oid(1), clock(9001)), from = s).items.isEmpty())
    }

    @Test
    fun aSecondDeleteAfterTheRestoreWins() {
        assertEquals(t0 + 7000, ends(binned(1000), restored(5000), binned(7000), again(9000, t0 + 1000)))
        assertEquals(t0 + 7000, ends(binned(1000), restored(5000), binned(7000), again(9000, t0 + 7000)), "sent whole by one that knows it")
    }

    @Test
    fun onAPhoneWhoseClocksOnlyCountUpTheOrderStaysToo() {
        assertEquals(0, ends(binned(1000), restored(1000, 1), again(9000, t0 + 1000)))
        assertEquals(t0 + 1000, ends(binned(1000), restored(1000, 1), binned(1000, 2)))
    }

    @Test
    fun aDeleteOfAPhoneHoursBehindCounts() {
        // Such a phone's own app gives the date of its clock; one of before gave the phone's time, and the two must not differ here.
        val old = binned(5000, 1, date = t0 - 3 * hour)
        assertEquals(t0 + 5000, ends(binned(1000), restored(5000), old))
        assertEquals(t0 + 5000, ends(old), "of a photo nobody ever restored")

        val known = merged(added, binned(1000), restored(5000))
        val r = SyncMerge.record(known, listOf(known.items.single().copy(deletedAt = t0 - 3 * hour)), emptyList(), null, Hlc.next(clock(5000), t0 - 3 * hour), t0 - 3 * hour)
        assertEquals(t0 + 5000, r.shared.date, "in this phone's own index")
        assertEquals(t0 + 5000, r.ops.single().item?.deletedAt)
        assertEquals(t0 + 5000, merged(*r.ops.toTypedArray(), from = known).date)
    }

    @Test
    fun aDeleteOnAPhoneWhoseClockWasOnceYearsAheadKeepsItsOwnDate() {
        val far = Hlc.of(now + 700L * 24 * hour)
        val r = SyncMerge.record(merged(added), listOf(item(1).copy(deletedAt = now)), emptyList(), null, far, now)
        assertEquals(now, r.shared.date, "or it would stay in Recently deleted for years")
    }

    @Test
    fun aPhotoBinnedBeforeSyncStaysThere() {
        val before = SyncShared(listOf(item(1)), emptyList(), null, SyncMeta())
        val binned = SyncShared(listOf(item(1).copy(deletedAt = t0 - 5000)), emptyList(), null, SyncMeta())
        for ((a, b) in listOf(before to binned, binned to before)) {
            val s = SyncMerge.applySnapshot(a, SyncSnapshot(ManifestV2(generation = 1, items = b.items), b.meta), now, guard = false).shared
            assertEquals(t0 - 5000, s.date, "a 0 with no clock is no restore")
        }
    }

    @Test
    fun aHeldOldDateDoesNotBecomeANewDelete() {
        // This phone has not heard of the delete, so the guard asks; the restore comes later.
        val stale = again(9000, t0 + 1000)
        val r = SyncMerge.applyChange(merged(added), SyncChange(listOf(stale)), now)
        assertEquals(0, r.shared.date)
        val held = assertNotNull(r.held)
        assertEquals(0, merged(*held.ops.toTypedArray(), restored(5000), from = r.shared).date)
        assertEquals(0, merged(restored(5000), *held.ops.toTypedArray(), from = r.shared).date)
        assertEquals(t0 + 1000, merged(*held.ops.toTypedArray(), from = r.shared).date, "let through, it does delete")
        assertEquals(0, merged(*SyncMerge.keepOps(held, r.shared, clock(9500)).toTypedArray(), stale, from = r.shared).date, "kept, it stays")
        val undated = SyncSnapshot(ManifestV2(generation = 1, items = listOf(item(1).copy(deletedAt = 5))), SyncMeta())
        assertNotNull(SyncMerge.applySnapshot(SyncShared(listOf(item(1)), emptyList(), null, SyncMeta()), undated, now).held, "from before sync, with no clock")
    }

    @Test
    fun aPhoneThatGoesByTheClockAloneIsTold() {
        val known = merged(added, binned(1000), restored(5000))
        for (r in listOf(
            SyncMerge.applyChange(known, SyncChange(listOf(again(9000, t0 + 1000))), now, guard = false),
            SyncMerge.applyChange(merged(added, binned(1000), again(9000, t0 + 1000)), SyncChange(listOf(restored(5000))), now, guard = false),
        )) {
            assertTrue(SyncMerge.tellOps(r.overruled, r.shared, olderApps = false).isEmpty(), "with the same app everywhere there is no need")
            val op = SyncMerge.tellOps(r.overruled, r.shared, olderApps = true).single()
            assertEquals(clock(9000) + 1, op.clock, "above the old date's, and not a moment later: a delete made since has to win")
            assertEquals(0, op.item?.deletedAt)
            assertEquals(0, merged(op, from = r.shared).date)
        }
        val deleted = SyncMerge.applyChange(known, SyncChange(listOf(again(9000, t0 + 1000), binned(9500))), now, guard = false)
        assertTrue(deleted.overruled.isEmpty(), "deleted again, there is nothing to tell")
        assertTrue(SyncMerge.applyChange(known, SyncChange(listOf(binned(900))), now, guard = false).overruled.isEmpty(), "an older clock loses everywhere")
    }

    /** A photo that was deleted for good and brought back since, so that all have its tombstone. */
    private val back = arrayOf(added, SyncOp.purge(oid(1), clock(10)), again(20, 0))

    private fun told(s: SyncShared, vararg ops: SyncOp, olderApps: Boolean = false): Pair<SyncShared, List<SyncOp>> {
        val r = SyncMerge.applyChange(s, SyncChange(ops.toList()), now, guard = false)
        return r.shared to SyncMerge.tellOps(r.overruled, r.shared, olderApps)
    }

    @Test
    fun aDateThatIsToldDoesNotUndoARestoreNobodyHeardOfYet() {
        for (older in listOf(false, true)) {
            val (b, ops) = told(merged(*back, binned(1000), restored(5000), binned(7000)), again(9000, t0 + 1000), olderApps = older)
            assertEquals(listOf(t0 + 7000 to clock(7000)), ops.map { it.item!!.deletedAt to it.clock }, "the delete as it was")
            assertEquals(0, merged(*ops.toTypedArray(), restored(8000), from = b).date)
            assertEquals(0, merged(restored(8000), *ops.toTypedArray(), from = b).date)
            // The phone that deleted it for good and had it back by the old date.
            val p = merged(added, SyncOp.purge(oid(1), clock(8500)), again(9000, t0 + 1000))
            assertEquals(t0 + 1000, p.date)
            assertEquals(t0 + 7000, merged(*ops.toTypedArray(), from = p).date, "it still comes to know the second delete")
            assertEquals(0, merged(*ops.toTypedArray(), restored(8000), from = p).date)
            // Read together with the purge, which has the later clock, it counts too.
            val together = SyncMerge.applyChange(merged(added, binned(1000)), SyncChange(ops + SyncOp.purge(oid(1), clock(8500)) + again(9000, t0 + 1000)), now, guard = false).shared
            assertEquals(t0 + 7000, together.date)
            // Said and heard, it is not said again.
            assertTrue(told(b, *ops.toTypedArray(), olderApps = older).second.isEmpty())
        }
    }

    @Test
    fun aDateKnownOnlyFromAWholeEntryIsToldAsOfTheDate() {
        val (b, ops) = told(merged(*back, again(8000, t0 + 7000)), again(9000, t0 + 1000))
        assertEquals(listOf(t0 + 7000 to clock(7000)), ops.map { it.item!!.deletedAt to it.clock })
        val p = merged(added, SyncOp.purge(oid(1), clock(8500)), again(9000, t0 + 1000), *ops.toTypedArray())
        assertEquals(b.date, p.date)
        assertEquals(clocksThatCount(b, b.meta.items.single()), clocksThatCount(p, p.meta.items.single()))
        for (s in listOf(b, p)) {
            assertEquals(0, merged(restored(7500), from = s).date, "a restore between the date and the clock wins on both")
            assertEquals(t0 + 7000, merged(restored(6500), from = s).date)
        }
    }

    @Test
    fun aRestoreThatIsToldDoesNotUndoADeleteNobodyHeardOfYet() {
        val (b, ops) = told(merged(*back, binned(1000), restored(5000)), again(9000, t0 + 1000))
        assertEquals(listOf(0L to clock(5000)), ops.map { it.item!!.deletedAt to it.clock })
        val p = merged(added, SyncOp.purge(oid(1), clock(8500)), again(9000, t0 + 1000))
        for (s in listOf(b, p)) {
            assertEquals(0, merged(*ops.toTypedArray(), from = s).date)
            assertEquals(t0 + 8000, merged(*ops.toTypedArray(), binned(8000), from = s).date)
            assertEquals(t0 + 8000, merged(binned(8000), *ops.toTypedArray(), from = s).date)
        }
        // An app that goes by the clock alone needs it above the old date: then the photo stays.
        val (c, late) = told(merged(*back, binned(1000), restored(5000)), again(9000, t0 + 1000), olderApps = true)
        assertEquals(clock(9000) + 1, late.single().clock)
        assertEquals(0, merged(*late.toTypedArray(), binned(8000), from = c).date)
        assertEquals(t0 + 9500, merged(*late.toTypedArray(), binned(9500), from = c).date)
    }

    @Test
    fun anOlderAppIsToldAlsoWhenTheOldDateHadLostBefore() {
        // The old date lost to the second delete, and only then comes the restore: by the clock alone the old date still leads.
        val (s, none) = told(merged(added, binned(1000), restored(5000), binned(7000)), again(9000, t0 + 1000), olderApps = true)
        assertTrue(none.isEmpty(), "both are dates")
        assertEquals(clock(9000) + 1, told(s, restored(8000), olderApps = true).second.single().clock)
    }

    @Test
    fun anOlderAppIsToldAgainWhenTheOldDateIsSentAtTheVeryClockOfTheFirstTelling() {
        // The phone with the old date is behind in time: its clocks only count up, so its next one is just above the last.
        val (s, first) = told(merged(added, binned(1000), restored(5000)), again(9000, t0 + 1000), olderApps = true)
        assertEquals(clock(9000, 1), first.single().clock)
        val (all, second) = told(merged(*first.toTypedArray(), from = s), again(9000, t0 + 1000, n = 1, copy = 901), olderApps = true)
        assertEquals(clock(9000, 2) to 0L, second.single().let { it.clock to it.item!!.deletedAt })
        assertEquals(0, all.date)
        assertTrue(told(merged(*second.toTypedArray(), from = all), *second.toTypedArray(), olderApps = true).second.isEmpty())
    }

    /** A deletes the photo for good, B keeps it, since it changed it later, and has not heard that C restored it before both. */
    @Test
    fun aRestoreThatThePurgeTookFromOnePhoneIsToldToIt() {
        val a = Phone("a"); val b = Phone("b"); val c = Phone("c")
        a.commit(items = listOf(item(1), item(2)))
        a.edit(oid(1)) { it.copy(deletedAt = t0 + 1) }
        syncAll(listOf(a, b, c))
        c.edit(oid(1)) { it.copy(deletedAt = 0) }
        repeat(5) { a.tick() }
        a.commit(items = listOf(item(2)))
        repeat(9) { b.tick() }
        b.edit(oid(1)) { it.copy(caption = "keep") }
        b.sync(listOf(a))
        assertTrue(b.shared.items.first { it.id == oid(1) }.deletedAt != 0L)
        a.sync(listOf(c))
        a.sync(listOf(b))
        syncAll(listOf(a, b, c))
        syncAll(listOf(a, b, c))
        for (p in listOf(a, b, c)) assertEquals(0, p.shared.items.first { it.id == oid(1) }.deletedAt, p.name)
        assertEquals(fingerprint(a.shared), fingerprint(b.shared))
        assertEquals(fingerprint(a.shared), fingerprint(c.shared))
    }

    @Test
    fun aWholeEntryInTheVeryMillisecondOfItsDeleteMovesOn() {
        val bin = listOf(item(1).copy(deletedAt = t0 + 1000))
        assertEquals(clock(1001), SyncMerge.clockOfEntries(bin, clock(1000, 7)))
        assertEquals(clock(1002), SyncMerge.clockOfEntries(bin, clock(1002)))
        assertEquals(clock(1000, 7), SyncMerge.clockOfEntries(listOf(item(1)), clock(1000, 7)))
    }

    /** Phones, readers of snapshots, and readers of both: any order, any grouping, and the same twice, end in the very same index. */
    @Test
    fun anyOrderAndAnyGroupingOfDeletesAndRestoresEndTheSame() {
        for (seed in 1..400) {
            val rnd = Random(seed)
            val ops = List(9) { i ->
                // Few times, many ties; every clock is one change's, but for its counter.
                val at = rnd.nextLong(5) * 1000
                val date = t0 + rnd.nextLong(5) * 1000 - if (rnd.nextInt(4) == 0) 3 * hour else 0
                when (rnd.nextInt(5)) {
                    0, 1 -> binned(at, 1 + i, date)
                    2 -> restored(at, 1 + i)
                    3 -> again(at, date, 1 + i, copy = 900 + i)
                    else -> again(at, 0, 1 + i, copy = 900 + i)
                }
            }
            fun one(from: SyncShared, some: List<SyncOp>) = SyncMerge.applyChange(from, SyncChange(some), now, guard = false).shared
            fun snap(s: SyncShared) = SyncSnapshot(ManifestV2(generation = 1, items = s.items, albums = s.albums, areaSettings = s.settings), s.meta)
            val base = one(empty(), listOf(added))
            val want = fingerprint(one(base, ops))
            repeat(12) {
                val mixed = ops.shuffled(rnd)
                // Groups, each read by a phone of its own, one by one or together; then the groups as snapshots, one into the other.
                val groups = List(3) { ArrayList<SyncOp>() }.also { g -> mixed.forEach { op -> g[rnd.nextInt(3)] += op } }
                val phones = groups.map { g -> if (rnd.nextBoolean()) one(base, g) else g.fold(base) { s, op -> one(s, listOf(op)) } }
                val left = phones.reduce { a, b -> SyncMerge.applySnapshot(a, snap(b), now, guard = false).shared }
                val right = phones.reduceRight { a, b -> SyncMerge.applySnapshot(a, snap(b), now, guard = false).shared }
                val all = SyncMerge.applyAll(phones[0], listOf(snap(phones[2]), snap(phones[1])), listOf(SyncChange(mixed)), now, guard = false).shared
                for (s in listOf(left, right, all, one(left, ops), SyncMerge.applySnapshot(left, snap(left), now, guard = false).shared)) {
                    assertEquals(want, fingerprint(s), "seed $seed: $ops")
                }
            }
        }
    }

    @Test
    fun phonesThatDeleteRestoreAndSendAgainSettle() = settle(olderApp = false)

    @Test
    fun withAnOlderAppAmongThemTheySettleToo() = settle(olderApp = true)

    /**
     * They end the same, and with the owner's last action: the delete or restore of the highest clock, where a 0 in a whole entry is
     * a restore too. For an older app a restore is told above the old date, so there a photo may stay though it was deleted; never the reverse,
     * but for one deleted for good after its restore, which only the older app kept.
     */
    private fun settle(olderApp: Boolean) {
        var stayed = 0
        var deleted = 0
        for (seed in 1..300) {
            val rnd = Random(seed)
            val phones = (1..3).map { Phone("p$it", olderApps = olderApp) } + if (olderApp) listOf(Phone("old", old = true)) else emptyList()
            phones[0].commit(items = (1..6).map { item(it) })
            syncAll(phones)
            var copy = 2000
            repeat(150) {
                val p = phones[rnd.nextInt(phones.size)]
                val i = p.shared.items.randomOrNull(rnd) ?: return@repeat
                when (rnd.nextInt(6)) {
                    0, 1 -> p.edit(i.id) { it.copy(deletedAt = if (it.deletedAt == 0L) t0 - rnd.nextLong(3) * hour + 1 else 0) }
                    2, 3 -> p.commit { id -> if (id == i.id) ItemMeta(id, driveCopy = DriveCopy(oid(copy++), 2, 1000, 100, 100)) else p.shared.meta.item(id) }
                    4 -> if (rnd.nextInt(6) == 0) p.commit(items = p.shared.items - i)
                    5 -> p.edit(i.id) { it.copy(caption = "c${rnd.nextInt(5)}") }
                }
                if (rnd.nextInt(3) == 0) phones[rnd.nextInt(phones.size)].sync(phones.shuffled(rnd))
            }
            repeat(4) { for (p in phones) p.sync(phones.shuffled(rnd)) }
            val written = phones.sumOf { it.log.size }
            for (p in phones) p.sync(phones.shuffled(rnd))
            fun story() = phones.joinToString("\n") { q -> q.name + q.log.flatMap { it.ops }.map { op -> op.targetItem!!.toHex().takeLast(1) + ":" + op.kind + op.fields + "@" + at(op.clock) + (op.item?.deletedAt?.let { "d" + (if (it == 0L) "0" else "${it - t0}") } ?: "") } }
            assertEquals(written, phones.sumOf { it.log.size }, "seed $seed: nothing is told again and again")
            for (p in phones) if (!p.old && fingerprint(phones[0].shared) != fingerprint(p.shared)) {
                throw AssertionError("seed $seed ${p.name}\n${dates(phones[0].shared)}\n${dates(p.shared)}\n${story()}")
            }
            val told = phones.flatMap { it.told }
            val actions = phones.flatMap { it.log }.flatMap { it.ops }.filter { op ->
                told.none { it === op } && (op.kind == SyncOp.PUT_ITEM && op.item!!.deletedAt == 0L || op.kind == SyncOp.SET_FIELDS && ItemFields.DELETED_AT in op.fields)
            }
            for (i in phones[0].shared.items) {
                val last = actions.filter { it.targetItem == i.id }.maxWith(compareBy({ it.clock }, { it.item!!.deletedAt == 0L }))
                val live = last.item!!.deletedAt == 0L
                if (live) stayed++ else deleted++
                val toldLater = olderApp && told.any { it.targetItem == i.id && it.item!!.deletedAt == 0L && it.clock > last.clock }
                val onlyThere = olderApp && phones.flatMap { it.log }.flatMap { it.ops }.any { it.kind == SyncOp.PURGE && it.targetItem == i.id && it.clock >= last.clock }
                if ((i.deletedAt == 0L) != live && !(toldLater && i.deletedAt == 0L) && !(onlyThere && live)) {
                    throw AssertionError("seed $seed: the last action on ${i.id.toHex().takeLast(1)} was at ${at(last.clock)}, ${if (live) "a restore" else "a delete"}\n${dates(phones[0].shared)}\n${story()}")
                }
                val old = phones.last()
                // Two phones in the very same tick, which the older app settles by the larger value.
                if (actions.count { it.targetItem == i.id && it.clock == last.clock } > 1 || phones.flatMap { it.log }.flatMap { it.ops }.any { it !== last && it.targetItem == i.id && it.clock == last.clock }) continue
                assertEquals(i.deletedAt == 0L, old.shared.items.first { it.id == i.id }.deletedAt == 0L, "seed $seed: the older app\n${dates(phones[0].shared)}\n${dates(old.shared)}\n${story()}")
            }
        }
        assertTrue(stayed > 300 && deleted > 300, "$stayed, $deleted")
    }

    private fun at(clock: Long) = "${Hlc.msOf(clock) - t0}.${clock and 0xFFFF}"

    /** By item: its date, the clock of that, and of its last whole entry. */
    private fun dates(s: SyncShared) = s.items.sortedBy { it.id.toHex() }.joinToString { i ->
        val m = s.meta.item(i.id)!!
        fun of(f: Int) = at(m.clocks.firstOrNull { it.field == f }?.clock ?: m.clockOf(ItemFields.ID))
        "${i.id.toHex().takeLast(1)}: ${if (i.deletedAt == 0L) "live" else "${i.deletedAt - t0}"} @${of(ItemFields.DELETED_AT)} whole @${of(ItemFields.ALBUM_IDS)}"
    }

    @Test
    fun manyPhonesSettleOnOneVault() {
        for (seed in 1..60) {
            val rnd = Random(seed)
            val phones = (1..(2 + seed % 3)).map { Phone("p$it") }
            var next = 1
            val albums = (0 until 3).map { Album(oid(700 + it), "A$it", t0, null) }
            phones[0].commit(items = (1..8).map { item(next++) }, albums = albums)
            syncAll(phones)
            repeat(200) {
                val p = phones[rnd.nextInt(phones.size)]
                val items = p.shared.items
                when (rnd.nextInt(9)) {
                    0 -> p.commit(items = items + item(1000 + next++))
                    1 -> if (items.isNotEmpty()) p.commit(items = items - items[rnd.nextInt(items.size)])
                    2, 3 -> if (items.isNotEmpty()) p.edit(items[rnd.nextInt(items.size)].id) { it.copy(caption = "c${rnd.nextInt(5)}") }
                    4 -> if (items.isNotEmpty()) p.edit(items[rnd.nextInt(items.size)].id) { it.copy(favourite = !it.favourite) }
                    5 -> if (items.isNotEmpty()) p.edit(items[rnd.nextInt(items.size)].id) { it.copy(deletedAt = if (it.deletedAt == 0L) t0 + 1 else 0) }
                    6 -> if (items.isNotEmpty() && p.shared.albums.isNotEmpty()) {
                        val al = p.shared.albums[rnd.nextInt(p.shared.albums.size)].id
                        p.edit(items[rnd.nextInt(items.size)].id) { if (al in it.albumIds) it.copy(albumIds = it.albumIds - al) else it.copy(albumIds = it.albumIds + al) }
                    }
                    7 -> {
                        val al = albums[rnd.nextInt(albums.size)]
                        if (p.shared.albums.any { it.id == al.id }) {
                            p.commit(items = items.map { it.copy(albumIds = it.albumIds - al.id) }, albums = p.shared.albums.filter { it.id != al.id })
                        } else {
                            p.commit(albums = p.shared.albums + al.copy(name = "back${rnd.nextInt(3)}"))
                        }
                    }
                    8 -> p.commit(settings = AreaSettings(gallerySort = rnd.nextLong(4)))
                }
                if (rnd.nextInt(4) == 0) {
                    val q = phones[rnd.nextInt(phones.size)]
                    q.sync(phones.shuffled(rnd))
                }
            }
            repeat(3) { for (p in phones) p.sync(phones.shuffled(rnd)) }
            val want = fingerprint(phones[0].shared)
            for (p in phones) assertEquals(want, fingerprint(p.shared), "seed $seed ${p.name}")
            assertFalse(phones[0].shared.items.any { it.pendingFold != null })
        }
    }
}
