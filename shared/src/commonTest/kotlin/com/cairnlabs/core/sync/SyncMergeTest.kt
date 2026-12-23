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

    /** One phone: its shared state, its clock and the change records it wrote. */
    private inner class Phone(val name: String) {
        var shared = empty()
        var clock = 0L
        val log = mutableListOf<SyncChange>()
        val seen = HashMap<Phone, Int>()
        var held: SyncChange? = null
        private var ms = 0L

        fun tick(): Long { ms += 1; clock = Hlc.next(clock, t0 + ms); return clock }

        fun commit(items: List<ItemV2> = shared.items, albums: List<Album> = shared.albums, settings: AreaSettings? = shared.settings, extra: (ObjectId) -> ItemMeta? = { null }) {
            val r = SyncMerge.record(shared, items, albums, settings, tick(), now, extra)
            shared = r.shared
            if (r.ops.isNotEmpty()) log += SyncChange(r.ops)
        }

        fun edit(id: ObjectId, f: (ItemV2) -> ItemV2) = commit(items = shared.items.map { if (it.id == id) f(it) else it })

        fun writeOwn(ops: List<SyncOp>) {
            if (ops.isEmpty()) return
            log += SyncChange(ops)
            shared = SyncMerge.applyChange(shared, SyncChange(ops), now, guard = false).shared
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
            shared = r.shared
            clock = maxOf(clock, r.highestClock)
            if (r.held != null) held = r.held
            if (r.revived.isNotEmpty()) writeOwn(SyncMerge.reviveOps(r.revived, shared, tick()))
        }
    }

    /** A form of the shared state that two phones agree on exactly when they hold the same vault. */
    private fun fingerprint(s: SyncShared): String = buildString {
        append(s.albums.sortedBy { it.id.toHex() }).append('\n')
        append(s.meta.albums).append('\n')
        for (m in s.meta.items.sortedBy { it.id.toHex() }) append(m.id.toHex().takeLast(4)).append(m.albumClocks.map { "${it.albumId.toHex().takeLast(3)}@${it.clock % 1_000_000}${if (it.removed) "x" else ""}" }).append(m.clocks.firstOrNull { it.field == ItemFields.ALBUM_IDS || it.field == ItemFields.ID }?.let { "f${it.field}:${it.clock % 1_000_000}" }).append('\n')
        for (i in s.items.sortedBy { it.id.toHex() }) {
            append(ManifestV2Codec.itemBytes(i.copy(albumIds = i.albumIds.sortedBy { it.toHex() })).joinToString(",")).append('\n')
        }
        for (a in s.albums.sortedBy { it.id.toHex() }) append(a).append('\n')
        append(s.settings?.let { listOf(it.camera?.toList(), it.gallerySort, it.galleryFilter, it.backupReminderDays) }).append('\n')
        val m = s.meta
        append(m.copyItemsSorted()).append('\n')
    }

    private fun SyncMeta.copyItemsSorted() = SyncMeta(items.sortedBy { it.id.toHex() }, purged, albums, settingsClocks, backupQuality, backupQualityClock)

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
        assertNotNull(r.meta.tombstone(oid(1)))
        val later = t0 + 5 + SyncMerge.TOMBSTONE_KEEP_MS + 1
        val again = SyncMerge.applyChange(r, SyncChange(emptyList()), later).shared
        assertNull(again.meta.tombstone(oid(1)))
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
