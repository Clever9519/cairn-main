package com.cairnlabs.core.sync

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.BackupV2
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.SetKeysV2
import com.cairnlabs.core.format.v2.SyncChange
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.format.v2.SyncRevoke
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.RandomAccessSource
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A v2 set on a store in memory, with phones syncing through it (§26.1, §26.6, §26.7, §26.9, §26.11). */
class SetSyncTest {

    /** A set folder in memory. [reads] counts whole-file reads, [writes] every write by name. */
    private class MemoryStore : SyncStore {
        val files = LinkedHashMap<String, ByteArray>()
        var reads = 0
        val writes = mutableListOf<String>()
        override fun list(): Map<String, Long> = files.mapValues { it.value.size.toLong() }
        override fun read(name: String): ByteArray { reads++; return files.getValue(name).copyOf() }
        override fun readRange(name: String, from: Long, toInclusive: Long): ByteArray {
            val f = files.getValue(name)
            return f.copyOfRange(from.toInt(), minOf(f.size, toInclusive.toInt() + 1))
        }
        /** The connection drops right after the write of a name this matches. */
        var dropAfter: (String) -> Boolean = { false }
        override fun write(name: String, bytes: ByteArray) {
            writes += name
            files[name] = bytes.copyOf()
            if (dropAfter(name)) { dropAfter = { false }; error("no network") }
        }
        override fun upload(name: String, source: RandomAccessSource) {
            writes += name
            val b = ByteArray(source.size.toInt())
            source.readFully(0, b, 0, b.size)
            files[name] = b
        }
        override fun delete(name: String) { files.remove(name) }
    }

    private class Bytes(private val b: ByteArray) : FileSource {
        override val size: Long get() = b.size.toLong()
        override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
            b.copyInto(into, offset, position.toInt(), position.toInt() + length)
        }
        override fun close() {}
    }

    private class MemoryPieces : LocalPieces {
        val files = HashMap<String, ByteArray>()
        override fun has(name: String) = name in files
        override fun open(name: String): FileSource? = files[name]?.let { Bytes(it) }
        override fun receive(name: String, size: Long, read: (Long, Long) -> ByteArray) {
            // In two halves, as Drive ranges would come.
            val half = size / 2
            files[name] = if (size < 2) read(0, size - 1) else read(0, half - 1) + read(half, size - 1)
        }
    }

    private val vaultId = ByteArray(16) { (it + 1).toByte() }
    private val setId = ObjectId.of(ByteArray(16) { (it + 50).toByte() })
    private val area = 0
    private val t0 = 1_765_000_000_000L
    private var ms = t0
    private lateinit var vmk: SecretBytes
    private lateinit var syncKey: SecretBytes
    private lateinit var infoKey: SecretBytes
    private lateinit var indexKey: SecretBytes
    private lateinit var keys: SyncKeys
    private lateinit var store: MemoryStore
    private var nextId = 1

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vmk = SecretBytes.random(32)
        syncKey = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.SYNC)
        infoKey = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.BACKUP_INFO)
        indexKey = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.INDEX)
        keys = SyncKeys(syncKey, infoKey, vaultId, area)
        store = MemoryStore()
    }

    @AfterTest
    fun tearDown() = listOf(syncKey, infoKey, indexKey, vmk).forEach { it.close() }

    private fun oid(): ObjectId { val n = nextId++; return ObjectId.of(ByteArray(16) { i -> if (i < 12) 0x22 else ((n shr ((15 - i) * 8)) and 0xFF).toByte() }) }

    private val slot by lazy {
        BackupV2.makeBackupSlot(RecoveryPhrase.fromEntropy(ByteArray(16) { 7 }), vmk, area, VaultCrypto.OPSLIMIT_MIN, VaultCrypto.MEMLIMIT_MIN)
    }

    private inner class Phone(val name: String) {
        val pieces = MemoryPieces()
        var manifest = ManifestV2(1, emptyList(), backupSlot = slot)
        var engine = SetSync(store, keys, pieces, now = { ms })
        val device = SyncDevice(name, 1, 0, 0)
        var lastPull: PullResult? = null
        val me: ObjectId get() = manifest.sync!!.deviceId

        fun attach() { manifest = manifest.copy(generation = manifest.generation + 1, sync = engine.attach(manifest, setId, device)) }

        fun photo(caption: String = ""): ItemV2 {
            val item = ItemV2(
                id = oid(), thumbId = oid(), mediaType = ItemV2.MEDIA_PHOTO, mimeType = "image/jpeg",
                plaintextSize = 100, createdAt = t0, addedAt = t0, caption = caption,
            )
            pieces.files[SyncNames.blob(item.id)] = ByteArray(300) { (it * 7 + nextId).toByte() }
            pieces.files[SyncNames.thumb(item.thumbId)] = ByteArray(40) { (it + nextId).toByte() }
            return item
        }

        fun commit(items: List<ItemV2>) {
            ms += 1000
            val st = manifest.sync!!
            val old = SetSync.sharedOf(manifest)
            val clock = Hlc.next(st.clock, ms)
            val r = SyncMerge.record(old, items, manifest.albums, manifest.areaSettings, clock, ms)
            val pending = if (r.ops.isEmpty()) st.pending else SyncChange(st.pending?.ops.orEmpty() + r.ops)
            manifest = manifest.copy(
                generation = manifest.generation + 1, items = r.shared.items, albums = r.shared.albums, areaSettings = r.shared.settings,
                sync = st.copy(clock = clock, meta = r.shared.meta, pending = pending, removals = st.removals + SetSync.removalsFor(r.ops, old)),
            )
        }

        fun edit(id: ObjectId, f: (ItemV2) -> ItemV2) = commit(manifest.items.map { if (it.id == id) f(it) else it })

        /** pull, the caller's commit, push, the caller's commit. */
        fun sync(head: (() -> HeadToWrite)? = null): PushResult? {
            ms += 1000
            val p = engine.pull(manifest)
            lastPull = p
            if (p !is PullResult.Merged) return null
            manifest = manifest.copy(
                generation = manifest.generation + 1, items = p.shared.items, albums = p.shared.albums, areaSettings = p.shared.settings, sync = p.state,
            )
            val r = engine.push(manifest, device, head)
            manifest = manifest.copy(generation = manifest.generation + 1, sync = r.state)
            return r
        }

        fun captions() = manifest.items.associate { it.id to it.caption }
    }

    private fun pair(): Pair<Phone, Phone> {
        val a = Phone("A"); a.attach()
        val b = Phone("B"); b.attach()
        return a to b
    }

    @Test
    fun namesRoundTrip() {
        val d = oid()
        assertEquals(SyncNames.Log(d, 255), SyncNames.parse(SyncNames.log(d, 255)))
        assertEquals("d/${d.toHex()}/log/00000000000000ff", SyncNames.log(d, 255))
        assertEquals(SyncNames.Info(d), SyncNames.parse(SyncNames.info(d)))
        assertEquals(SyncNames.Revoke(d, setId), SyncNames.parse(SyncNames.revoke(d, setId)))
        assertEquals(SyncNames.Piece(d, true), SyncNames.parse(SyncNames.thumb(d)))
        assertEquals(SyncNames.Other, SyncNames.parse("d/${d.toHex()}/log/0000000000000000"))
        assertEquals(SyncNames.Other, SyncNames.parse("head.new"))
        // The v1 copier deletes only names of this form (§24.2), so no record name is ever one.
        assertFalse(SyncNames.PIECE.matches(SyncNames.snap(d)))
    }

    @Test
    fun attachWritesKeysInfoAndSnapshotOnce() {
        val (a, b) = pair()
        assertNotNull(store.files[SetKeysV2.NAME])
        assertEquals(1, store.writes.count { it == SetKeysV2.NAME })
        assertTrue(SyncNames.info(a.me) in store.files && SyncNames.snap(a.me) in store.files)
        assertTrue(SyncNames.info(b.me) in store.files)
        // The 12 words open the keys file: the set can be joined with no head.
        SetKeysV2.open(store.files.getValue(SetKeysV2.NAME), RecoveryPhrase.fromEntropy(ByteArray(16) { 7 })).use {
            assertEquals(setId, it.record.setId)
        }
    }

    @Test
    fun twoPhonesSettleOnTheSameVault() {
        val (a, b) = pair()
        val p1 = a.photo("one"); val p2 = a.photo("two")
        a.commit(listOf(p1, p2))
        val pushed = a.sync()!!
        assertEquals(4, pushed.uploaded)
        assertTrue(pushed.wroteChange)

        b.sync()
        assertEquals(a.captions(), b.captions())
        // B now holds the ciphertext byte for byte, with nothing re-encrypted.
        assertTrue(b.pieces.files.getValue(SyncNames.blob(p1.id)).contentEquals(a.pieces.files.getValue(SyncNames.blob(p1.id))))

        b.edit(p1.id) { it.copy(caption = "edited on B") }
        val p3 = b.photo("three")
        b.commit(b.manifest.items + p3)
        val bPush = b.sync()!!
        assertEquals(2, bPush.uploaded) // only p3's: p1 and p2 are there already
        a.sync()
        assertEquals("edited on B", a.captions()[p1.id])
        assertEquals(a.captions(), b.captions())
        assertTrue(SyncNames.blob(p3.id) in a.pieces.files)
    }

    @Test
    fun aThirdPhoneJoinsLaterAndCatchesUp() {
        val (a, b) = pair()
        a.commit(listOf(a.photo("a1")))
        a.sync()
        b.sync()
        b.commit(b.manifest.items + b.photo("b1"))
        b.sync()
        val c = Phone("C"); c.attach()
        c.sync()
        assertEquals(setOf("a1", "b1"), c.captions().values.toSet())
        val merged = assertIs<PullResult.Merged>(c.lastPull)
        assertEquals(3, merged.devices.size)
        assertTrue(merged.missing.isEmpty())
    }

    @Test
    fun aRunThatStoppedBeforeItsCommitWritesNoDuplicate() {
        val (a, b) = pair()
        a.commit(listOf(a.photo("x")))
        val before = a.manifest
        a.sync()
        val written = store.writes.count { it == SyncNames.log(a.me, 1) }
        assertEquals(1, written)
        // The phone died before committing push's state: it still holds pending and next_n 1.
        a.manifest = before.copy(generation = a.manifest.generation + 1)
        a.commit(a.manifest.items + a.photo("y"))
        a.sync()
        assertEquals(1, store.writes.count { it == SyncNames.log(a.me, 1) })
        assertTrue(SyncNames.log(a.me, 2) in store.files)
        val second = DeviceRecordV1.openChange(store.files.getValue(SyncNames.log(a.me, 2)), syncKey, vaultId, area, a.me, 2)
        assertEquals(1, second.ops.size) // only y's put: x's was already out in log 1
        assertEquals(3, a.manifest.sync!!.nextN)
        b.sync()
        assertEquals(setOf("x", "y"), b.captions().values.toSet())
    }

    @Test
    fun aPurgedPieceGoesOnlyOnceEveryPhoneMergedThePurge() {
        val (a, b) = pair()
        val p = a.photo("gone")
        // Six items, so one purge stays under the mass-delete guard's 20%.
        val kept = List(5) { a.photo("kept$it") }
        val keep = kept.first()
        a.commit(listOf(p) + kept)
        a.sync(); b.sync()
        a.commit(kept)
        val r1 = a.sync()!!
        assertEquals(0, r1.removed)
        assertTrue(SyncNames.blob(p.id) in store.files) // B has not merged the purge yet
        assertEquals(2, a.manifest.sync!!.removals.size)
        b.sync()
        assertFalse(b.captions().containsKey(p.id))
        val r2 = a.sync()!!
        assertEquals(2, r2.removed)
        assertFalse(SyncNames.blob(p.id) in store.files)
        assertFalse(SyncNames.thumb(p.thumbId) in store.files)
        assertTrue(SyncNames.blob(keep.id) in store.files)
        assertTrue(a.manifest.sync!!.removals.isEmpty())
    }

    @Test
    fun aPurgeHeldByTheGuardLosesNoPieceAndKeptStays() {
        val (a, b) = pair()
        val p = a.photo("only")
        a.commit(listOf(p))
        a.sync(); b.sync()
        a.commit(emptyList())
        a.sync()
        b.sync()
        // One of one is over 20%: B holds the purge for its owner, and keeps the item meanwhile.
        assertNotNull(b.manifest.sync!!.heldDeletes)
        assertTrue(b.captions().containsKey(p.id))
        a.sync(); b.sync(); a.sync() // B's seen does not say that it read the purge, so A removes nothing (§26.9)
        assertTrue(SyncNames.blob(p.id) in store.files && SyncNames.thumb(p.thumbId) in store.files)
        // B's owner keeps it: B writes its own put, then its seen. Its file is gone from B by now (§8.4), so nothing could go up again.
        b.pieces.files.remove(SyncNames.blob(p.id))
        a.pieces.files.clear()
        val st = b.manifest.sync!!
        val clock = Hlc.next(st.clock, ms)
        val ops = SyncMerge.keepOps(st.heldDeletes!!, SetSync.sharedOf(b.manifest), clock)
        b.manifest = b.manifest.copy(sync = st.copy(heldDeletes = null, clock = clock, pending = SyncChange(ops)))
        store.writes.clear()
        b.engine.push(b.manifest, b.device).let { b.manifest = b.manifest.copy(sync = it.state) }
        assertEquals(listOf(SyncNames.log(b.me, 1), SyncNames.seen(b.me)), store.writes.filter { it != SyncNames.info(b.me) })
        a.sync()
        assertTrue(SyncNames.blob(p.id) in store.files, "wanted again")
        assertTrue(a.captions().containsKey(p.id))
        assertTrue(SyncNames.blob(p.id) in a.pieces.files)
    }

    /** Two phones with [n] items each has, and A having deleted the first for good: its files may go once B has read that. */
    private fun oneDeleted(n: Int = 6): Triple<Phone, Phone, ItemV2> {
        val (a, b) = pair()
        val items = List(n) { a.photo("$it") }
        a.commit(items)
        a.sync(); b.sync(); a.sync()
        a.commit(items.drop(1))
        a.sync(); b.sync()
        return Triple(a, b, items.first())
    }

    /**
     * §26.9, a `seen` read too late: B read the delete and then changed the item, which brings it back, after A's pull and
     * before A reads B's `seen`. By a change record, or, as its log was already gone, by the snapshot alone.
     */
    @Test
    fun nothingIsRemovedWhileThereIsARecordThisPhoneHasNotRead() {
        for (snapshotOnly in listOf(false, true)) {
            store = MemoryStore()
            val (a, b, p) = oneDeleted()
            ms += 1000
            val pulled = assertIs<PullResult.Merged>(a.engine.pull(a.manifest))
            a.manifest = a.manifest.copy(items = pulled.shared.items, sync = pulled.state)
            // B's: the item as a whole again. Its files are still on the set, and nowhere else.
            a.pieces.files.clear()
            b.commit(b.manifest.items + p)
            assertTrue(b.manifest.sync!!.pending!!.ops.isNotEmpty())
            b.sync()
            if (snapshotOnly) {
                val log = SyncNames.log(b.me, b.manifest.sync!!.nextN - 1)
                store.files[SyncNames.snap(b.me)] = DeviceRecordV1.sealSnapshot(
                    b.manifest, b.manifest.sync!!.meta, syncKey, vaultId, area, b.me, b.manifest.sync!!.nextN - 1,
                )
                store.files.remove(log)
            }
            assertEquals(0, a.engine.push(a.manifest, a.device).removed, "snapshot only: $snapshotOnly")
            assertTrue(SyncNames.blob(p.id) in store.files && SyncNames.thumb(p.thumbId) in store.files)
            a.sync()
            assertTrue(p.id in a.captions())
            assertTrue(SyncNames.blob(p.id) in store.files)
        }
    }

    /** §26.2: nobody even seals a head for a set of version 3. */
    @Test
    fun aHeadIsNeverAskedForInASetWithoutOne() {
        val (a, _) = pair()
        a.commit(listOf(a.photo("x")))
        repeat(2) { a.sync { error("a head was asked for") } }
        assertFalse(BackupSetV1.HEAD in store.files)
        assertEquals(3, store.files.getValue(SetKeysV2.NAME)[4].toInt())
    }

    /** §26.9: a phone whose `info` does not open still has a say, until it is removed from the set. */
    @Test
    fun aPhoneWhoseInfoDoesNotOpenHoldsTheRemovalUp() {
        val (a, b, p) = oneDeleted()
        val seen = store.files.getValue(SyncNames.seen(b.me))
        for (damage in listOf<() -> Unit>(
            { store.files[SyncNames.info(b.me)] = ByteArray(4200) },
            { store.files.remove(SyncNames.info(b.me)) },
            { store.files[SyncNames.seen(b.me)] = ByteArray(200) },
        )) {
            damage()
            repeat(2) { assertEquals(0, a.sync()!!.removed) }
            assertTrue(SyncNames.blob(p.id) in store.files)
        }
        store.files[SyncNames.seen(b.me)] = seen
        a.manifest = a.manifest.copy(sync = a.engine.revoke(a.manifest.sync!!, b.me, b.manifest.sync!!.nextN - 1, SyncRevoke.REMOVED))
        assertEquals(2, a.sync()!!.removed)
    }

    @Test
    fun aRevokedPhoneStops() {
        val (a, b) = pair()
        a.commit(listOf(a.photo("before")))
        a.sync(); b.sync()
        a.manifest = a.manifest.copy(sync = a.engine.revoke(a.manifest.sync!!, b.me, b.manifest.sync!!.nextN - 1, SyncRevoke.REMOVED))
        val r = b.engine.pull(b.manifest)
        assertIs<PullResult.Revoked>(r)
        // The hint alone is found first; it names the revoking phone but proves nothing.
        assertFalse(r.proven)
        assertEquals(a.me, r.by)
        store.files.remove(SyncNames.revoked(b.me))
        val proven = assertIs<PullResult.Revoked>(b.engine.pull(b.manifest))
        assertTrue(proven.proven)
    }

    @Test
    fun changesOfARevokedPhoneAfterItsMarkAreIgnored() {
        val (a, b) = pair()
        b.commit(listOf(b.photo("b-before")))
        b.sync()
        a.sync()
        a.manifest = a.manifest.copy(sync = a.engine.revoke(a.manifest.sync!!, b.me, 1, SyncRevoke.REPLACED_BY_RESTORE))
        // B, an old phone still running, writes again without reading.
        store.files.remove(SyncNames.revoked(b.me))
        store.files.remove(SyncNames.revoke(a.me, b.me))
        b.commit(b.manifest.items + b.photo("b-after"))
        b.sync()
        a.sync()
        assertEquals(setOf("b-before"), a.captions().values.toSet())
    }

    private fun remove(by: Phone, target: Phone, afterN: Long) {
        by.manifest = by.manifest.copy(sync = by.engine.revoke(by.manifest.sync!!, target.me, afterN, SyncRevoke.REMOVED))
    }

    /** §26.7: A merged a change of C's that no longer counts, since B removed C without having read it. Only A can still tell it. */
    @Test
    fun whatAPhoneMergedOfARemovedOneIsToldToTheOthers() {
        val (a, b) = pair()
        val item = a.photo("one")
        a.commit(listOf(item))
        a.sync(); b.sync()
        val c = Phone("C"); c.attach()
        c.sync(); b.sync()
        c.edit(item.id) { it.copy(caption = "two") }
        c.sync(); a.sync()
        remove(b, c, afterN = 0)
        assertTrue(a.sync()!!.wroteSnapshot)
        b.sync()
        assertEquals("two", b.captions()[item.id])
        assertFalse(a.sync()!!.wroteSnapshot, "once")
    }

    /**
     * §26.9: A deleted a photo for good, C put it back, B merged both, and A, which had not read C's change, removed C. A must not
     * take the photo's files while B's `seen` says that B knows more of C than A does.
     */
    @Test
    fun noPieceGoesWhileAnotherPhoneKnowsMoreOfARemovedOne() {
        val (a, b) = pair()
        val items = List(6) { a.photo("$it") }
        a.commit(items)
        a.sync(); b.sync()
        val c = Phone("C"); c.attach()
        c.sync(); b.sync(); a.sync()
        a.commit(items.drop(1))
        a.sync(); c.sync()
        c.commit(c.manifest.items + items[0])
        c.sync(); b.sync()
        assertTrue(items[0].id in b.captions())
        remove(a, c, afterN = 0)
        assertEquals(0, a.sync()!!.removed)
        b.sync(); a.sync()
        assertTrue(items[0].id in a.captions())
        assertTrue(SyncNames.blob(items[0].id) in store.files && SyncNames.thumb(items[0].thumbId) in store.files)
    }

    /**
     * §26.9: A deleted a photo and B, which has read that, put it back. Deleted a second time, by A itself after a sync that stopped
     * half-way or by a third phone, its files stay until B has read that delete too: the first one says nothing of it.
     */
    @Test
    fun aSecondDeleteWaitsForEveryPhoneAnew() {
        for (byAnother in listOf(false, true)) {
            store = MemoryStore()
            val (a, b, p) = oneDeleted()
            val c = Phone("C"); c.attach()
            c.sync(); b.sync()
            b.commit(b.manifest.items + p)
            b.sync()
            if (byAnother) {
                c.sync()
                c.commit(c.manifest.items.filter { it.id != p.id })
                c.sync()
            } else {
                ms += 1000
                val pulled = assertIs<PullResult.Merged>(a.engine.pull(a.manifest))
                a.manifest = a.manifest.copy(items = pulled.shared.items, sync = pulled.state)
                a.commit(a.manifest.items.filter { it.id != p.id })
                c.sync()
            }
            a.sync()
            assertTrue(SyncNames.blob(p.id) in store.files, "by another: $byAnother")
            b.sync(); c.sync(); a.sync(); c.sync()
            assertTrue(p.id !in b.captions())
            assertFalse(SyncNames.blob(p.id) in store.files || SyncNames.thumb(p.thumbId) in store.files, "by another: $byAnother")
        }
    }

    /**
     * §26.7: B was removed while this phone was on another account. On this one B still looks like a phone of the set, and only the owner's "Keep it removed" removes it here too.
     * (Owner's yes to the change of this test, 2026-12-27: before, a sync removed it here by itself.)
     */
    @Test
    fun aRemovalMadeOnAnotherAccountHoldsHereTooOnceTheOwnerSaysSo() {
        val (a, b) = pair()
        a.commit(listOf(a.photo("one")))
        a.sync(); b.sync(); a.sync()
        val first = store
        store = MemoryStore()
        a.engine = SetSync(store, keys, a.pieces, now = { ms })
        a.sync()
        remove(a, b, afterN = 0)
        store = first
        a.engine = SetSync(store, keys, a.pieces, now = { ms })
        assertFalse(SyncNames.revoked(b.me) in store.files)
        assertEquals(listOf(b.me), assertIs<PullResult.Merged>(a.engine.pull(a.manifest)).askAbout.map { it.id })
        a.sync()
        assertFalse(SyncNames.revoked(b.me) in store.files || SyncNames.revoke(a.me, b.me) in store.files, "nobody was asked")
        assertIs<PullResult.Merged>(b.engine.pull(b.manifest))
        remove(a, b, afterN = a.manifest.sync!!.revokedAfter(b.me)!!)
        a.sync()
        assertTrue(SyncNames.revoked(b.me) in store.files && SyncNames.revoke(a.me, b.me) in store.files)
        assertIs<PullResult.Revoked>(b.engine.pull(b.manifest))
        assertEquals(emptyList(), assertIs<PullResult.Merged>(a.engine.pull(a.manifest)).askAbout)
    }

    @Test
    fun aDamagedChangeStopsReadingThatPhone() {
        val (a, b) = pair()
        a.commit(listOf(a.photo("1"))); a.sync()
        a.commit(a.manifest.items + a.photo("2")); a.sync()
        val log1 = SyncNames.log(a.me, 1)
        store.files[log1] = store.files.getValue(log1).also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        b.sync()
        assertTrue(b.captions().isEmpty()) // log 2 waits behind the damaged log 1
        assertEquals(0L, b.manifest.sync!!.seenFrom(a.me))
    }

    /** §26.8: Recently deleted is emptied only after a sync that read all the others have there. */
    @Test
    fun aSyncSaysWhetherItReadAllThatTheOthersHaveThere() {
        fun Phone.heardAll(): Boolean = assertIs<PullResult.Merged>(engine.pull(manifest)).heardAll
        fun without(name: String, spoil: Boolean, block: () -> Unit) {
            val good = store.files.getValue(name)
            if (spoil) store.files[name] = good.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() } else store.files.remove(name)
            block()
            store.files[name] = good
        }
        val (a, b) = pair()
        assertTrue(b.heardAll(), "A has written nothing yet")
        a.sync()
        b.sync()
        for (n in 1..3) { a.commit(a.manifest.items + a.photo("$n")); assertTrue(n > 1 || b.heardAll(), "A has more to send, which nobody can read"); a.sync() }
        val (first, second, third) = (1L..3L).map { SyncNames.log(a.me, it) }
        assertTrue(b.heardAll())
        without(third, spoil = false) { assertTrue(b.heardAll(), "A is only behind") }
        without(third, spoil = true) { assertFalse(b.heardAll(), "the last one is damaged") }
        without(first, spoil = true) { assertFalse(b.heardAll()) }
        without(second, spoil = false) { assertFalse(b.heardAll(), "one is missing before the last") }
        without(SyncNames.snap(a.me), spoil = true) {
            assertFalse(b.heardAll(), "it may hold what no record has any more")
            val c = Phone("C"); c.attach()
            assertFalse(c.heardAll(), "C has nothing of A")
            store.files.remove(SyncNames.info(c.me))
        }
        b.sync()
        assertTrue(b.heardAll())
        // A phone that was removed keeps nobody waiting.
        remove(b, a, afterN = 3)
        without(third, spoil = true) { assertTrue(b.heardAll()) }
    }

    @Test
    fun aSnapshotReplacesOldLogsAndANewPhoneReadsIt() {
        val a = Phone("A"); a.attach()
        repeat(SetSync.SNAP_EVERY) { i ->
            a.commit(a.manifest.items + a.photo("p$i"))
            a.sync()
        }
        val logs = store.files.keys.count { (SyncNames.parse(it) as? SyncNames.Log)?.device == a.me }
        assertEquals(1, logs, "the newest stays, for a run that stops before its commit")
        val c = Phone("C"); c.attach()
        c.sync()
        assertEquals(SetSync.SNAP_EVERY, c.captions().size)
        assertEquals(SetSync.SNAP_EVERY.toLong(), c.manifest.sync!!.seenFrom(a.me))
        store.reads = 0
        a.commit(a.manifest.items + a.photo("after"))
        a.sync()
        c.sync()
        assertEquals(SetSync.SNAP_EVERY + 1, c.captions().size)
    }

    @Test
    fun aSnapshotRunThatStoppedBeforeItsCommitLosesNoLaterEdit() {
        val (a, b) = pair()
        repeat(SetSync.SNAP_EVERY - 1) { i -> a.commit(a.manifest.items + a.photo("p$i")); a.sync() }
        a.commit(a.manifest.items + a.photo("last"))
        val before = a.manifest
        a.sync() // writes the last log and the snapshot
        b.sync()
        a.manifest = before.copy(generation = a.manifest.generation + 1) // stopped before its commit
        a.commit(a.manifest.items + a.photo("later"))
        a.sync()
        b.sync()
        assertTrue("later" in b.captions().values, "a number another phone has read is never used again")
        assertEquals(SetSync.SNAP_EVERY + 1, b.captions().size)
    }

    /** P35.14: two runs in a row stopped before their commit, the second one after its snapshot. */
    @Test
    fun twoStoppedRunsNeverLeadToANumberUsedTwice() {
        val (a, b) = pair()
        repeat(SetSync.SNAP_EVERY - 2) { i -> a.commit(a.manifest.items + a.photo("p$i")); a.sync() }
        a.commit(a.manifest.items + a.photo("first"))
        var before = a.manifest
        a.sync()
        a.manifest = before
        a.commit(a.manifest.items + a.photo("second"))
        before = a.manifest
        assertTrue(a.sync()!!.wroteSnapshot)
        b.sync()
        a.manifest = before
        a.commit(a.manifest.items + a.photo("third"))
        a.sync()
        b.sync()
        assertTrue(b.captions().values.containsAll(listOf("first", "second", "third")))
    }

    /** P35.14: changes that went to another Google account are missing here; the other phone must not stop at the gap. */
    @Test
    fun changesSentToAnotherAccountReachTheFirstOnReturning() {
        val (a, b) = pair()
        val item = a.photo("one")
        a.commit(a.manifest.items + item)
        a.sync()
        b.sync()
        val first = store
        store = MemoryStore()
        a.engine = SetSync(store, keys, a.pieces, now = { ms })
        for (caption in listOf("two", "three")) {
            a.edit(item.id) { it.copy(caption = caption) }
            a.sync()
        }
        store = first
        a.engine = SetSync(store, keys, a.pieces, now = { ms })
        assertTrue(a.sync()!!.wroteSnapshot)
        b.sync()
        assertEquals("three", b.captions()[item.id])
        assertFalse(a.sync()!!.wroteSnapshot, "once")
        a.edit(item.id) { it.copy(caption = "four") }
        a.sync()
        b.sync()
        assertEquals("four", b.captions()[item.id])
    }

    /** The same, with the run on returning stopped right after any of its records: the next one finishes the job. */
    @Test
    fun aStoppedRunOnReturningDoesNotHideTheGap() {
        for (kind in listOf("snap", "log/")) {
            store = MemoryStore()
            val (a, b) = pair()
            val item = a.photo("one")
            a.commit(a.manifest.items + item)
            a.sync()
            b.sync()
            val first = store
            store = MemoryStore()
            a.engine = SetSync(store, keys, a.pieces, now = { ms })
            for (caption in listOf("two", "three")) {
                a.edit(item.id) { it.copy(caption = caption) }
                a.sync()
            }
            store = first
            a.engine = SetSync(store, keys, a.pieces, now = { ms })
            a.edit(item.id) { it.copy(caption = "four") }
            var dropped = false
            first.dropAfter = { name -> (kind in name).also { if (it) dropped = true } }
            assertFails { a.sync() }
            assertTrue(dropped, kind)
            a.sync()
            b.sync()
            assertEquals("four", b.captions()[item.id], kind)
        }
    }

    @Test
    fun theLowestPhoneKeepsTheV1HeadAndAnOlderAppsHeadStopsUploads() {
        // A set of a build before 2026-12-25 (§26.2).
        store.files[SyncNames.KEYS] = SetKeysV2.write(ManifestV2(1, emptyList(), backupSlot = slot), infoKey, vaultId, setId.toByteArray(), ms)
        val (a, b) = pair()
        val keeper = if (Hlc.compareIds(a.me, b.me) < 0) a else b
        val other = if (keeper === a) b else a
        keeper.commit(listOf(keeper.photo("k")))
        fun head(gen: Long) = HeadToWrite(
            BackupSetV1.writeHead(keeper.manifest, area, indexKey, infoKey, vaultId, setId.toByteArray(), gen, ms), gen,
        )
        keeper.sync { head(3) }
        assertEquals(3L, BackupSetV1.headGenerationOf(store.files.getValue(SyncNames.HEAD), infoKey, vaultId))
        // The other phone is not the keeper: it is never asked for a head.
        other.sync { error("not the keeper") }
        assertNull(assertIs<PullResult.Merged>(other.lastPull).oldAppHead)

        // An older app on a third phone writes the v1 head with a higher generation.
        store.files[SyncNames.HEAD] = BackupSetV1.writeHead(keeper.manifest, area, indexKey, infoKey, vaultId, setId.toByteArray(), 4, ms)
        other.commit(other.manifest.items + other.photo("o"))
        val r = other.sync()!!
        assertEquals(4L, assertIs<PullResult.Merged>(other.lastPull).oldAppHead)
        assertTrue(r.stopped)
        assertFalse(SyncNames.log(other.me, 1) in store.files)
    }
}
