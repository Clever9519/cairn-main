package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.FaceAnchor
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartCategory
import com.cairnlabs.core.format.v2.SmartEntry
import com.cairnlabs.core.format.v2.SmartPerson
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.format.v2.SmartState
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.smart.SmartFile
import com.cairnlabs.core.smart.SmartIndexer
import com.cairnlabs.core.smart.SmartLook
import com.cairnlabs.core.smart.SmartModel
import com.cairnlabs.core.sync.SetSync
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * §27.7, review F4, F5 and F10 (2026-12-25): what Smart features leave on a Drive set. A stop at any call leaves no shard
 * piece that nobody names, a removed phone's leftovers go only when nothing is lost with them, and no photo's file ever goes.
 */
class WordsOnTheSetTest {

    /** Fails once, at call [failAt] (counted from 1): before it does anything, or, with [landed], after it was done. */
    private class Store(val files: LinkedHashMap<String, ByteArray> = LinkedHashMap()) : SyncStore {
        var calls = 0
        var failAt = 0
        var landed = false
        val fetched = ArrayList<String>()
        var after: () -> Unit = {}
        var duringRange: (String) -> Unit = {}

        fun copy() = Store(LinkedHashMap(files))

        /** Whether the stop asked for came. From now on nothing fails and nothing is looked at. */
        fun endStops(): Boolean {
            val stopped = failAt in 1..calls
            failAt = 0
            after = {}
            return stopped
        }

        private fun <R> call(block: () -> R): R {
            val fails = ++calls == failAt
            if (fails && !landed) throw DestinationException(Problem.UNREACHABLE)
            val r = block()
            after()
            if (fails) throw DestinationException(Problem.UNREACHABLE)
            return r
        }

        override fun list(): Map<String, Long> = call { files.mapValues { it.value.size.toLong() } }
        override fun read(name: String): ByteArray = call { files.getValue(name).copyOf() }
        override fun readRange(name: String, from: Long, toInclusive: Long): ByteArray = call {
            fetched += name
            duringRange(name)
            files.getValue(name).let { it.copyOfRange(from.toInt(), minOf(it.size, toInclusive.toInt() + 1)) }
        }
        override fun write(name: String, bytes: ByteArray) = call { files[name] = bytes.copyOf() }
        override fun upload(name: String, source: RandomAccessSource) = call {
            files[name] = ByteArray(source.size.toInt()).also { source.readFully(0, it, 0, it.size) }
        }
        override fun delete(name: String) = call { files.remove(name); Unit }
    }

    private val setId = ObjectId.of(ByteArray(16) { (it + 90).toByte() })
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private val text = SmartShard.KIND_TEXT
    private val colours = SmartShard.KIND_COLOURS

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun device(name: String) = SyncDevice(name, SyncDevice.ANDROID, 0, 0)

    private fun UnlockedVaultV2.sync(store: SyncStore, name: String = "A") {
        ms += 1000
        syncClock = now
        assertIs<VaultSyncOutcome.Synced>(known().syncWithSet(store, device(name), now))
    }

    /** As the app does when it makes the reading loop, before any sync. */
    private fun UnlockedVaultV2.known() = apply { if (smartShards.current == null) knowSmartModels(mapOf(text to "m1", colours to "c1")) }

    private fun attached(store: SyncStore, fs: VaultFileSystem = MemoryFileSystem()): UnlockedVaultV2 = TestVaultsV2.create(fs).also {
        it.syncClock = now
        it.attachToSet(store, setId, now)
    }

    private fun UnlockedVaultV2.add(seed: Int): ItemV2 = addItem(
        NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = ms, width = 40, height = 30, originalName = "IMG_$seed.jpg"),
        TestVaultsV2.source(TestVaultsV2.content(900 + seed, seed)), TestVaultsV2.content(300, seed + 100),
    )

    private fun join(store: SyncStore, fs: VaultFileSystem = MemoryFileSystem(), replace: Boolean = false): UnlockedVaultV2 = TestVaultsV2.phrase().use { p ->
        ms += 1000
        assertNotNull(JoinSource.fromKeys(store, setId, p)).use { source ->
            VaultStoreV2(fs).joinFromSet(
                store, source, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, device("J"), replace = replace, now = now,
            ).first.also { it.syncClock = now }
        }
    }

    private fun words(item: ItemV2, s: String) = SmartEntry(item.id, s.encodeToByteArray())
    private fun UnlockedVaultV2.read(item: ItemV2, s: String, model: String = "m1") = addSmartEntries(text, model, listOf(words(item, s)))
    private val UnlockedVaultV2.me get() = activeSync!!.deviceId
    private fun UnlockedVaultV2.found(model: String = "m1") = smartEntries(text, model, ms).entries.associate { it.key to it.value.decodeToString() }
    private fun UnlockedVaultV2.shardNames() = SetSync.wordsOf(manifest).shards.mapTo(HashSet()) { SyncNames.blob(it.id) }

    private fun UnlockedVaultV2.recordOf(store: Store, d: ObjectId): SmartState? =
        store.files[SyncNames.words(d)]?.let { b -> runCatching { DeviceRecordV1.openWords(b, keys.syncKey, vaultId, area, d).second }.getOrNull() }

    private fun UnlockedVaultV2.putRecord(store: Store, d: ObjectId, s: SmartState) {
        store.files[SyncNames.words(d)] = DeviceRecordV1.sealWords(s, keys.syncKey, vaultId, area, d, 1)
    }

    /** The pieces on the set that are no item's, and that no `words` record names. */
    private fun unnamed(store: Store, v: UnlockedVaultV2): Set<String> {
        val items = v.manifest.items.flatMapTo(HashSet()) { listOf(SyncNames.blob(it.id), SyncNames.thumb(it.thumbId)) }
        val named = store.files.keys.mapNotNull { (SyncNames.parse(it) as? SyncNames.Words)?.device }
            .flatMapTo(HashSet()) { d -> v.recordOf(store, d)?.shards.orEmpty().map { SyncNames.blob(it.id) } }
        return store.files.keys.filterTo(HashSet()) { SyncNames.PIECE.matches(it) && it !in items && it !in named }
    }

    private fun assertItemsThere(store: Store, v: UnlockedVaultV2, where: String) {
        for (i in v.manifest.items) assertTrue(SyncNames.blob(i.id) in store.files && SyncNames.thumb(i.thumbId) in store.files, "$where: a photo's piece went")
    }

    // ---- A stop at every call of a push -----------------------------------------------------------

    /** A phone whose first photo's words are on the set, made once and copied for each stop. */
    private class Start(val fs: MemoryFileSystem, val store: Store)

    private fun start(before: (UnlockedVaultV2) -> Unit): Start {
        val fs = MemoryFileSystem()
        val store = Store()
        attached(store, fs).use { a ->
            a.add(1)
            a.add(2)
            before(a)
            a.sync(store)
        }
        return Start(fs, store.copy())
    }

    /** [change] on a copy of [start], then a sync stopped at each call in turn, and one that is not. */
    private fun stopEverywhere(start: Start, change: (UnlockedVaultV2) -> Unit, keepsFirst: Boolean) {
        for (landed in listOf(false, true)) {
            var k = 0
            while (true) {
                k++
                val where = "stop at call $k, ${if (landed) "after" else "before"} it was done"
                val store = start.store.copy()
                val fs = start.fs.copy()
                val stopped = TestVaultsV2.open(fs).use { a ->
                    change(a)
                    store.failAt = k
                    store.landed = landed
                    store.after = { assertEquals(emptySet(), unnamed(store, a), "$where: at every moment") }
                    ms += 1000
                    a.syncClock = now
                    runCatching { a.known().syncWithSet(store, device("A"), now) }.exceptionOrNull()?.let { assertIs<DestinationException>(it, where) }
                    assertItemsThere(store, a, where)
                    store.endStops()
                }
                // What another phone finds at that moment: a photo that was read before is still read.
                if (keepsFirst) join(store.copy()).use { b -> assertEquals("ONE", b.found()[b.manifest.items[0].id], where) }
                // The app starts again and syncs to the end.
                TestVaultsV2.open(fs).use { a ->
                    a.sync(store)
                    assertEquals(emptySet(), unnamed(store, a), where)
                    assertItemsThere(store, a, where)
                    val shards = store.files.keys.filterTo(HashSet()) { n -> n.endsWith(".blob") && a.manifest.items.none { SyncNames.blob(it.id) == n } }
                    assertEquals(a.shardNames(), shards, "$where: this phone's shards, all of them and nothing else")
                    assertEquals(SetSync.wordsOf(a.manifest), a.recordOf(store, a.me) ?: SmartState(), where)
                    join(store.copy()).use { b ->
                        assertEquals(a.found(), b.found(), where)
                        assertEquals(a.smartIndexed(colours, "c1"), b.smartIndexed(colours, "c1"), where)
                    }
                }
                if (!stopped) break
            }
            assertTrue(k > 5, "the sync was really stopped at its calls")
        }
    }

    @Test
    fun aStopWhileTheFirstResultsGoUpLeavesNothingUnnamed() = stopEverywhere(
        start {},
        { a ->
            a.setTextReadingOn(true)
            a.setColoursOn(true)
            a.read(a.manifest.items[0], "ONE")
            a.addSmartEntries(colours, "c1", listOf(SmartEntry(a.manifest.items[1].id, ByteArray(12) { 1 })))
        },
        keepsFirst = false,
    )

    @Test
    fun aStopWhileNewResultsReplaceTheOldLeavesNothingUnnamedAndTheOldStayUntilThen() = stopEverywhere(
        start { a -> a.setTextReadingOn(true); a.read(a.manifest.items[0], "ONE") },
        { a -> a.read(a.manifest.items[1], "TWO") },
        keepsFirst = true,
    )

    @Test
    fun aStopWhileTheFeatureIsTurnedOffIsFinishedLater() = stopEverywhere(
        start { a ->
            a.setTextReadingOn(true)
            a.read(a.manifest.items[0], "ONE")
            a.setColoursOn(true)
        },
        { a ->
            a.setTextReadingOn(false)
            a.addSmartEntries(colours, "c1", listOf(SmartEntry(a.manifest.items[0].id, ByteArray(12) { 2 })))
        },
        keepsFirst = false,
    )

    @Test
    fun aStopThenMoreReadingLeavesNoPieceOfTheStoppedRun() {
        // The case of the review: the piece went up, then that shard was replaced here before the next sync.
        val start = start { a -> a.setTextReadingOn(true); a.read(a.manifest.items[0], "ONE") }
        for (k in 1..30) {
            val store = start.store.copy()
            TestVaultsV2.open(start.fs.copy()).use { a ->
                a.read(a.manifest.items[1], "TWO")
                store.failAt = k
                store.landed = true
                a.syncClock = now
                runCatching { a.known().syncWithSet(store, device("A"), now) }
                store.endStops()
                a.read(a.add(3), "THREE")
                a.sync(store)
                assertEquals(emptySet(), unnamed(store, a), "call $k")
                assertEquals(a.shardNames(), a.recordOf(store, a.me)!!.shards.mapTo(HashSet()) { SyncNames.blob(it.id) })
                assertEquals(1, a.shardNames().size)
            }
        }
    }

    @Test
    fun aShardReplacedHereWhileTheSyncRunsLeavesTheOldResultsOnTheSet() {
        val store = Store()
        attached(store).use { a ->
            val x = a.add(1)
            a.setTextReadingOn(true)
            a.read(x, "ONE")
            a.sync(store)
            val first = a.shardNames().single()
            a.read(a.add(2), "TWO")
            var done = false
            // Reading saves once more after the push took its look at the index: the shard it means to send is gone.
            store.after = { if (!done && store.files.keys.any { n -> n == SyncNames.blob(a.manifest.items[1].id) }) { done = true; a.read(a.add(3), "THREE") } }
            a.sync(store)
            store.after = {}
            assertTrue(done && first in store.files, "still there for the other phones")
            assertEquals(emptySet(), unnamed(store, a))
            a.sync(store)
            assertFalse(first in store.files)
            assertEquals(a.shardNames(), a.recordOf(store, a.me)!!.shards.mapTo(HashSet()) { SyncNames.blob(it.id) })
            assertEquals(emptySet(), unnamed(store, a))
        }
    }

    @Test
    fun aRecordThatDoesNotOpenIsWrittenAfresh() {
        val store = Store()
        attached(store).use { a ->
            a.setTextReadingOn(true)
            a.read(a.add(1), "ONE")
            a.sync(store)
            val name = SyncNames.words(a.me)
            store.files[name] = store.files.getValue(name).copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
            a.sync(store)
            assertEquals(SetSync.wordsOf(a.manifest), a.recordOf(store, a.me))
            // A set with nothing of this phone's (another Google account): everything goes up again.
            val other = Store()
            a.sync(other)
            assertTrue(other.files.keys.containsAll(a.shardNames()) && SyncNames.words(a.me) in other.files)
        }
    }

    @Test
    fun twoPhonesWithStopsInTurnEndWithEverythingAndNothingUnnamed() {
        val store = Store()
        attached(store).use { a ->
            a.setTextReadingOn(true)
            a.read(a.add(1), "P1")
            a.sync(store)
            join(store).use { b ->
                b.sync(store, "B")
                for (n in 2..14) {
                    val (v, name) = if (n % 2 == 0) a to "A" else b to "B"
                    v.read(v.add(n), "P$n")
                    store.failAt = store.calls + n
                    store.landed = n % 3 == 0
                    ms += 1000
                    v.syncClock = now
                    runCatching { v.known().syncWithSet(store, device(name), now) }
                    assertEquals(emptySet(), unnamed(store, v) - otherItems(a, b), "round $n")
                }
                store.failAt = 0
                repeat(2) { a.sync(store); b.sync(store, "B") }
                assertEquals((1..14).mapTo(HashSet()) { "P$it" }, a.found().values.toHashSet())
                assertEquals(a.found(), b.found())
                assertEquals(emptySet(), unnamed(store, a))
                assertItemsThere(store, a, "end")
            }
        }
    }

    private fun otherItems(vararg vaults: UnlockedVaultV2) =
        vaults.flatMapTo(HashSet()) { v -> v.manifest.items.flatMap { listOf(SyncNames.blob(it.id), SyncNames.thumb(it.thumbId)) } }

    // ---- A removed phone's leftovers ----------------------------------------------------------------

    /** A and B on one set, both with text on; B read photos A has not. Then A removes B. */
    private fun removed(store: Store, fsA: MemoryFileSystem = MemoryFileSystem(), aReads: Boolean = true, also: (a: UnlockedVaultV2, b: UnlockedVaultV2) -> Unit = { _, _ -> }, block: (a: UnlockedVaultV2, b: ObjectId) -> Unit) {
        attached(store, fsA).use { a ->
            val x = a.add(1)
            a.add(2)
            a.add(3)
            if (aReads) { a.setTextReadingOn(true); a.read(x, "ONE") }
            a.sync(store)
            val b = join(store).use { b ->
                b.setTextReadingOn(true)
                b.manifest.items.drop(1).forEachIndexed { i, item -> b.read(item, "B$i") }
                also(a, b)
                b.sync(store, "B")
                b.me
            }
            a.sync(store)
            a.removeSyncDevice(store, b, a.activeSync!!.seen.first { it.deviceId == b }.upto, now)
            block(a, b)
        }
    }

    private fun piecesOf(store: Store, a: UnlockedVaultV2, d: ObjectId) =
        a.recordOf(store, d)?.shards.orEmpty().map { SyncNames.blob(it.id) }.filter { it in store.files }

    @Test
    fun aRemovedPhonesResultsGoOnceThisPhoneHasThemOnTheSet() {
        val store = Store()
        removed(store) { a, b ->
            val pieces = piecesOf(store, a, b)
            assertTrue(pieces.isNotEmpty())
            a.sync(store)
            assertFalse(SyncNames.words(b) in store.files, "the record goes too")
            assertTrue(pieces.none { it in store.files })
            assertEquals(setOf("ONE", "B0", "B1"), a.found().values.toSet())
            assertEquals(emptySet(), unnamed(store, a))
            assertItemsThere(store, a, "cleared")
            join(store).use { c -> assertEquals(a.found(), c.found()) }
        }
    }

    @Test
    fun aStopAtAnyCallOfTheClearingLosesNothing() {
        val first = Store()
        val fs = MemoryFileSystem()
        var b: ObjectId? = null
        removed(first, fs) { _, d -> b = d }
        for (landed in listOf(false, true)) {
            var k = 0
            while (true) {
                k++
                val where = "call $k, landed $landed"
                val store = first.copy()
                val disk = fs.copy()
                val stopped = TestVaultsV2.open(disk).use { a ->
                    store.failAt = k
                    store.landed = landed
                    store.after = { assertEquals(emptySet(), unnamed(store, a), where) }
                    ms += 1000
                    a.syncClock = now
                    runCatching { a.known().syncWithSet(store, device("A"), now) }
                    assertItemsThere(store, a, where)
                    store.endStops()
                }
                // Whoever joins at that moment, and syncs once, has every result.
                store.copy().let { s -> join(s).use { c -> c.sync(s, "C"); assertEquals(setOf("ONE", "B0", "B1"), c.found().values.toSet(), where) } }
                TestVaultsV2.open(disk).use { a ->
                    repeat(2) { a.sync(store) }
                    assertEquals(emptySet(), unnamed(store, a), where)
                    assertFalse(SyncNames.words(b!!) in store.files, where)
                    assertEquals(setOf("ONE", "B0", "B1"), a.found().values.toSet(), where)
                    val shards = store.files.keys.filterTo(HashSet()) { n -> n.endsWith(".blob") && a.manifest.items.none { SyncNames.blob(it.id) == n } }
                    assertEquals(a.shardNames(), shards, where)
                    assertItemsThere(store, a, where)
                }
                if (!stopped) break
            }
            assertTrue(k > 5)
        }
    }

    @Test
    fun resultsNobodyElseHasStay() {
        // Text reading is off on this phone: the removed phone's words are the only ones, and a phone that joins needs them.
        val store = Store()
        removed(store, aReads = false) { a, b ->
            store.fetched.clear()
            repeat(3) { a.sync(store) }
            val pieces = piecesOf(store, a, b)
            assertEquals(a.recordOf(store, b)!!.shards.size, pieces.size)
            assertTrue(store.fetched.none { it in pieces }, "off here: known without fetching")
            join(store).use { c -> assertEquals(setOf("B0", "B1"), c.found().values.toSet()) }
        }
    }

    @Test
    fun resultsOfAPhotoThisPhoneDoesNotKnowStay() {
        // B's last photo came after what A counts of it, so A cannot tell whether another phone has it.
        val store = Store()
        attached(store).use { a ->
            a.setTextReadingOn(true)
            a.read(a.add(1), "ONE")
            a.sync(store)
            val b = join(store).use { b ->
                b.sync(store, "B")
                a.sync(store)
                a.removeSyncDevice(store, b.me, a.activeSync!!.seen.first { it.deviceId == b.me }.upto, now)
                // Its own notice of that is not read yet: it is in the middle of a sync.
                val hint = store.files.remove(SyncNames.revoked(b.me))!!
                val proof = store.files.remove(SyncNames.revoke(a.me, b.me))!!
                b.read(b.add(9), "LATE")
                b.sync(store, "B")
                store.files[SyncNames.revoked(b.me)] = hint
                store.files[SyncNames.revoke(a.me, b.me)] = proof
                b.me
            }
            store.fetched.clear()
            repeat(3) { a.sync(store) }
            assertEquals(1, a.manifest.items.size)
            val piece = piecesOf(store, a, b).single()
            assertEquals(1, store.fetched.count { it == piece }, "fetched once while the vault is open, not at every sync")
        }
    }

    @Test
    fun aPhotoDeletedForGoodHoldsNothingBack() {
        val store = Store()
        removed(store) { a, b ->
            a.deleteForGood(a.manifest.items[1].id)
            a.sync(store)
            assertFalse(SyncNames.words(b) in store.files)
            assertItemsThere(store, a, "one deleted")
            assertEquals(setOf("ONE", "B1"), a.found().values.toSet())
        }
    }

    @Test
    fun aPieceAnotherPhoneNamesStaysAndARecordThatCannotBeReadHoldsEverything() {
        val third = ObjectId.of(ByteArray(16) { 7 })
        for (unreadable in listOf(false, true)) {
            val store = Store()
            removed(store) { a, b ->
                val pieces = piecesOf(store, a, b)
                a.putRecord(store, third, a.recordOf(store, b)!!)
                if (unreadable) store.files[SyncNames.words(third)] = ByteArray(100)
                a.sync(store)
                assertTrue(pieces.all { it in store.files } && SyncNames.words(b) in store.files)
                store.files.remove(SyncNames.words(third))
                a.sync(store)
                assertTrue(pieces.none { it in store.files } && SyncNames.words(b) !in store.files)
            }
        }
    }

    @Test
    fun anItemsFileIsNeverTakenForAShard() {
        val store = Store()
        removed(store) { a, b ->
            // A record that names a photo's file, its thumbnail's id and a phone's own shard.
            val (x, y) = a.manifest.items
            val left = a.recordOf(store, b)!!
            fun shard(id: ObjectId) = left.shards[0].copy(id = id, thumbId = ObjectId.random())
            a.putRecord(store, b, left.copy(shards = left.shards + shard(x.id) + shard(y.id)))
            // And this phone's own record names one too, which it no longer keeps.
            val own = a.recordOf(store, a.me)!!
            a.putRecord(store, a.me, own.copy(shards = own.shards + shard(y.id)))
            repeat(3) { a.sync(store) }
            assertItemsThere(store, a, "named as shards")
            assertEquals(SetSync.wordsOf(a.manifest), a.recordOf(store, a.me))
        }
    }

    @Test
    fun aRecordThatNamesAPieceStillOnItsWayWaits() {
        val store = Store()
        removed(store) { a, b ->
            // The removed phone, still running, wrote which piece comes next; the piece is not there yet.
            val left = a.recordOf(store, b)!!
            val coming = left.shards[0].copy(id = ObjectId.random(), thumbId = ObjectId.random())
            a.putRecord(store, b, left.copy(shards = left.shards + coming))
            a.sync(store)
            assertTrue(SyncNames.words(b) in store.files, "so the piece will have a name")
            a.sync(store)
            assertFalse(SyncNames.words(b) in store.files, "it never came")
        }
    }

    @Test
    fun namesAndCategoriesOnlyTheRemovedPhoneHasStay() {
        val store = Store()
        removed(store, also = { _, b ->
            b.setFacesOn(true)
            b.setSmartPeople(listOf(SmartPerson("Ann", listOf(FaceAnchor(b.manifest.items[0].id, 0)))))
        }) { a, b ->
            repeat(3) { a.sync(store) }
            assertEquals(listOf("Ann"), a.recordOf(store, b)?.people?.map { it.name }, "faces are off here, so nobody else has the name")
            assertTrue(piecesOf(store, a, b).isEmpty())
            a.setFacesOn(true)
            repeat(2) { a.sync(store) }
            assertEquals(listOf("Ann"), a.smartPeople.map { it.name })
            assertFalse(SyncNames.words(b) in store.files)
        }
        val other = Store()
        removed(other, also = { _, b -> b.setSmartCategories(listOf(SmartCategory("Boats"))) }) { a, b ->
            repeat(3) { a.sync(other) }
            assertEquals(listOf("Boats"), a.recordOf(other, b)?.categories?.map { it.name })
        }
    }

    // ---- What is still to read, and a lock ------------------------------------------------------------

    @Test
    fun aPhotoInRecentlyDeletedFetchesNothingAndOneWithNoFileHereDoes() {
        val store = Store()
        val fsB = MemoryFileSystem()
        attached(store).use { a ->
            a.setTextReadingOn(true)
            a.read(a.add(1), "ONE")
            val y = a.add(2)
            a.sync(store)
            join(store, fsB).use { b ->
                b.sync(store, "B")
                b.moveToRecentlyDeleted(listOf(y.id), ms)
                a.read(y, "TWO")
                a.sync(store)
                // B's own delete is not on A yet when A sends its words, so only what is shown on B decides.
                val piece = a.shardNames().single()
                store.fetched.clear()
                b.sync(store, "B")
                assertFalse(piece in store.fetched, "nothing shown here is unread")
            }
            // A photo whose file is nowhere now: its words still come.
            val z = a.add(3)
            a.sync(store)
            TestVaultsV2.open(fsB).use { b ->
                b.sync(store, "B")
                a.sync(store)
                a.read(z, "THREE")
                a.sync(store)
                fsB.delete("vault/files/${SyncNames.blob(z.id)}")
                store.files.remove(SyncNames.blob(z.id))
                b.sync(store, "B")
                assertFalse(b.hasContainer(z.id))
                assertEquals("THREE", b.found()[z.id])
            }
        }
    }

    @Test
    fun anotherModelsResultsAreTakenOnlyForAPhotoWithNoFileHere() {
        val store = Store()
        val fsB = MemoryFileSystem()
        attached(store).use { a ->
            val x = a.add(1)
            val y = a.add(2)
            a.sync(store)
            join(store, fsB).use { b ->
                b.sync(store, "B")
                b.setTextReadingOn(true)
                b.dropStaleSmartShards(mapOf(text to "m2"))
                a.setTextReadingOn(true)
                a.addSmartEntries(text, "m1", listOf(words(x, "ONE"), words(y, "TWO")))
                a.sync(store)
                b.sync(store, "B")
                assertTrue(b.smartIndexed(text, "m1").isEmpty(), "both files are here: this app's model reads them")
                assertFalse(a.shardNames().single() in store.fetched)
            }
            TestVaultsV2.open(fsB).use { b ->
                b.dropStaleSmartShards(mapOf(text to "m2"))
                fsB.delete("vault/files/${SyncNames.blob(y.id)}")
                store.files.remove(SyncNames.blob(y.id))
                b.sync(store, "B")
                assertEquals(setOf(y.id), b.smartIndexed(text, "m1"))
                assertEquals(mapOf(y.id to "TWO"), b.found("m2"))
                // And a phone that joins gets both models' results, each under its own.
                b.addSmartEntries(text, "m2", listOf(words(x, "one again")))
                b.sync(store, "B")
                assertEquals(setOf("m1", "m2"), b.recordOf(store, b.me)!!.shards.map { it.modelId }.toSet())
            }
        }
    }

    /**
     * §27.2.4's new model id (2026-12-25): one phone still has the older app, both share a set. Each keeps its own model's
     * transcripts, and once both have read, no sync and no start changes anything on either phone or on the set.
     */
    @Test
    fun anOlderAndANewerAppSettleWithTheirOwnTranscripts() {
        val kind = SmartShard.KIND_TRANSCRIPTS
        val now2 = "whisper-base.en-int8-r2"
        val old = "whisper-base.en-int8-r1"
        fun UnlockedVaultV2.start(model: String) = dropStaleSmartShards(mapOf(kind to model))
        fun UnlockedVaultV2.hear(item: ItemV2, s: String, model: String) = addSmartEntries(kind, model, listOf(words(item, s)))
        fun UnlockedVaultV2.heard(model: String) = smartEntries(kind, model, ms).entries.associate { it.key to it.value.decodeToString() }
        val store = Store()
        attached(store).use { a ->
            val (x, y) = List(2) {
                a.addItem(NewItemV2(ItemV2.MEDIA_AUDIO, "audio/aac", 1, ms, durationMs = 9_000), TestVaultsV2.source(TestVaultsV2.content(900 + it, it)), null)
            }
            a.setSpeechOn(true)
            a.start(old)
            a.hear(x, "one", old)
            a.hear(y, "two", old)
            a.sync(store)
            join(store).use { b ->
                assertEquals(setOf(x.id, y.id), b.smartIndexed(kind, old), "the join brings the older app's")
                b.start(now2)
                b.sync(store, "B")
                b.start(now2)
                // Until a recording is read again its older text stays for one whose file is not here.
                assertTrue(b.smartIndexed(kind, now2).isEmpty())
                for (i in listOf(x, y)) if (b.hasContainer(i.id)) b.hear(i, "new ${i.durationMs}", now2) else assertNotNull(b.heard(now2)[i.id])
                repeat(2) { a.sync(store); a.start(old); b.sync(store, "B"); b.start(now2) }
                val files = store.files.mapValues { it.value.copyOf() }
                val shards = a.manifest.smart!!.shards to b.manifest.smart!!.shards
                store.fetched.clear()
                repeat(3) { a.sync(store); a.start(old); b.sync(store, "B"); b.start(now2) }
                assertEquals(shards, a.manifest.smart!!.shards to b.manifest.smart!!.shards, "nothing is taken or dropped again")
                assertEquals(files.filterKeys { it.endsWith(".blob") }.keys, store.files.filterKeys { it.endsWith(".blob") }.keys, "no piece comes or goes")
                assertTrue(store.fetched.none { it.endsWith(".blob") }, "and none is fetched")
                assertEquals(mapOf(x.id to "one", y.id to "two"), a.heard(old))
                assertEquals(setOf(x.id, y.id), b.heard(now2).keys)
                // The older app is updated: it takes nothing over (its files are here), reads once more, and it settles again.
                a.start(now2)
                assertTrue(a.smartIndexed(kind, old).isEmpty())
            }
        }
    }

    /** Tells of each file that comes into `files/`. */
    private class Watched(private val inner: VaultFileSystem, private val came: (String) -> Unit) : VaultFileSystem by inner {
        override fun rename(from: String, to: String) {
            inner.rename(from, to)
            if (to.startsWith("vault/files/")) came(to)
        }
    }

    @Test
    fun aLockWhileAnotherPhonesResultsComeWritesNothing() {
        val store = Store()
        val fsB = MemoryFileSystem()
        attached(store).use { a ->
            val x = a.add(1)
            a.sync(store)
            join(store, fsB).use { it.setTextReadingOn(true); it.sync(store, "B") }
            a.setTextReadingOn(true)
            a.read(x, "ONE")
            a.sync(store)
            val piece = a.shardNames().single()
            var locked = false
            val late = ArrayList<String>()
            val before = fsB.list("vault/files").toSet()
            val b = TestVaultsV2.open(Watched(fsB) { if (locked) late += it })
            store.duringRange = { if (it == piece) { b.close(); locked = true } }
            b.syncClock = now
            runCatching { b.known().syncWithSet(store, device("B"), now) }
            assertTrue(locked)
            assertEquals(emptyList(), late, "not even for a moment")
            assertEquals(before, fsB.list("vault/files").toSet())
            assertEquals(emptyList(), fsB.list("vault/tmp"))
            store.duringRange = {}
            TestVaultsV2.open(fsB).use { again ->
                again.sync(store, "B")
                assertContentEquals("ONE".encodeToByteArray(), again.smartEntry(text, "m1", x.id, ms))
            }
        }
    }

    // ---- This phone's own results, lost here -------------------------------------------------------------

    /** The reading loop's first step in an unlock. */
    private fun UnlockedVaultV2.run(model: String = "m1") = dropStaleSmartShards(mapOf(text to model, colours to "c1"))

    /** One phone, two photos with words on the set; the first photo's file is nowhere. Then the local shard is lost. */
    private var photoAway = ByteArray(0)

    private fun lostShard(corrupt: Boolean, block: (store: Store, fs: MemoryFileSystem, a: UnlockedVaultV2, x: ItemV2, piece: String) -> Unit) {
        val store = Store()
        val fs = MemoryFileSystem()
        val (x, piece) = attached(store, fs).use { a ->
            val x = a.add(1)
            a.setTextReadingOn(true)
            a.read(x, "ONE")
            a.read(a.add(2), "TWO")
            a.sync(store)
            x to a.shardNames().single()
        }
        val path = "vault/files/$piece"
        if (corrupt) fs.overwriteDurably(path, 700, ByteArray(40) { 1 }) else fs.delete(path)
        fs.delete("vault/files/${SyncNames.blob(x.id)}")
        photoAway = store.files.remove(SyncNames.blob(x.id))!!
        TestVaultsV2.open(fs).use { a -> block(store, fs, a, x, piece) }
    }

    @Test
    fun aDamagedOrMissingShardComesBackFromTheSet() {
        for (corrupt in listOf(true, false)) for (loopFirst in listOf(true, false)) lostShard(corrupt) { store, _, a, x, piece ->
            val where = "corrupt $corrupt, loop first $loopFirst"
            if (!loopFirst) {
                a.sync(store)
                assertTrue(piece in store.files, where)
            }
            a.run()
            assertEquals(emptyMap(), a.found(), where)
            a.sync(store)
            assertEquals(setOf("ONE", "TWO"), a.found().values.toSet(), where)
            assertEquals("ONE", a.found()[x.id])
            assertTrue(a.shardNames().single() in store.files && piece !in store.files, where)
            assertEquals(SetSync.wordsOf(a.manifest), a.recordOf(store, a.me), where)
            assertEquals(emptySet(), unnamed(store, a), where)
            // A phone that joins has it too (it takes a photo only with its file, so that is put back).
            store.files[SyncNames.blob(x.id)] = photoAway
            join(store).use { c -> assertEquals("ONE", c.found()[x.id], where) }
        }
    }

    @Test
    fun aPieceThatCouldNotBeFetchedBackStaysOnTheSetWithItsName() {
        for (corrupt in listOf(true, false)) lostShard(corrupt) { store, _, a, x, piece ->
            a.run()
            // Reading goes on: the photo that is here is read again, so the push has a new shard, and the old one looks replaced.
            a.read(a.manifest.items[1], "TWO again")
            store.duringRange = { if (it == piece) throw DestinationException(Problem.UNREACHABLE) }
            repeat(2) {
                a.sync(store)
                assertTrue(piece in store.files)
                assertTrue(a.recordOf(store, a.me)!!.shards.any { SyncNames.blob(it.id) == piece })
                assertEquals(emptySet(), unnamed(store, a))
            }
            store.duringRange = {}
            a.sync(store)
            assertEquals(mapOf(x.id to "ONE", a.manifest.items[1].id to "TWO again"), a.found())
            assertFalse(piece in store.files)
            assertEquals(SetSync.wordsOf(a.manifest), a.recordOf(store, a.me))
        }
    }

    @Test
    fun aStopAtAnyCallWhileItComesBackLosesNothing() = lostShard(corrupt = true) { first, fs, a0, x, _ ->
        a0.close()
        var k = 0
        while (true) {
            k++
            val store = first.copy()
            val disk = fs.copy()
            val stopped = TestVaultsV2.open(disk).use { a ->
                a.run()
                store.failAt = k
                store.after = { assertEquals(emptySet(), unnamed(store, a), "call $k") }
                ms += 1000
                a.syncClock = now
                runCatching { a.known().syncWithSet(store, device("A"), now) }
                store.endStops()
            }
            TestVaultsV2.open(disk).use { a ->
                a.sync(store)
                assertEquals("ONE", a.found()[x.id], "call $k")
                assertEquals(SetSync.wordsOf(a.manifest), a.recordOf(store, a.me), "call $k")
            }
            if (!stopped) break
        }
        assertTrue(k > 5)
    }

    @Test
    fun aPieceThatDoesNotOpenIsLetGoTheSecondTime() = lostShard(corrupt = true) { store, _, a, _, piece ->
        store.files[piece] = store.files.getValue(piece).copyOf().also { it[it.size - 20] = (it[it.size - 20].toInt() xor 1).toByte() }
        a.run()
        a.sync(store)
        assertTrue(piece in store.files)
        a.sync(store)
        assertFalse(piece in store.files)
        assertEquals(emptySet(), unnamed(store, a))
    }

    @Test
    fun aFeatureTurnedOffTakesItsLostPieceAway() = lostShard(corrupt = true) { store, _, a, _, piece ->
        a.run()
        a.setTextReadingOn(false)
        a.sync(store)
        assertFalse(piece in store.files)
        assertEquals(emptyList(), a.recordOf(store, a.me)?.shards.orEmpty())
        assertTrue(a.found().isEmpty())
    }

    @Test
    fun aReplacedShardIsNeverFetchedBackAlsoWhileOthersAreUnread() {
        val store = Store()
        val fs = MemoryFileSystem()
        attached(store, fs).use { a ->
            a.setTextReadingOn(true)
            val items = (1..6).map { a.add(it) }
            for (n in 0..3) {
                a.read(items[n], "P$n")
                a.sync(store)
                assertEquals(a.shardNames(), a.recordOf(store, a.me)!!.shards.mapTo(HashSet()) { SyncNames.blob(it.id) })
            }
        }
        // And over a new unlock.
        TestVaultsV2.open(fs).use { a ->
            a.run()
            a.read(a.manifest.items[4], "P4")
            a.sync(store)
            // The last one: everything is read now, so not even the own record is asked for more than the push does.
            a.read(a.manifest.items[5], "P5")
            a.sync(store)
        }
        assertEquals(emptyList(), store.fetched.filter { it.endsWith(".blob") })
    }

    // ---- Before the app's models are known ---------------------------------------------------------------

    @Test
    fun aSyncBeforeTheModelsAreKnownTakesNothingAndTheOneAfterDoes() {
        val store = Store()
        val fsB = MemoryFileSystem()
        attached(store).use { a ->
            val x = a.add(1)
            val y = a.add(2)
            a.sync(store)
            join(store, fsB).use { b -> b.sync(store, "B"); b.setTextReadingOn(true); b.setFacesOn(true) }
            a.setTextReadingOn(true)
            a.setFacesOn(true)
            a.addSmartEntries(text, "m1", listOf(words(x, "ONE"), words(y, "TWO")))
            a.setSmartPeople(listOf(SmartPerson("Ann", listOf(FaceAnchor(x.id, 0)))))
            a.sync(store)
            fsB.delete("vault/files/${SyncNames.blob(y.id)}")
            store.files.remove(SyncNames.blob(y.id))
            TestVaultsV2.open(fsB).use { b ->
                fun raw() { ms += 1000; b.syncClock = now; assertIs<VaultSyncOutcome.Synced>(b.syncWithSet(store, device("B"), now)) }
                store.fetched.clear()
                repeat(2) { raw() }
                assertFalse(a.shardNames().single() in store.fetched)
                assertTrue(b.smartIndexed(text, "m1").isEmpty() && b.smartPeople.isEmpty())
                // Making the loop is enough: it need not run, as on a hot phone.
                val queue = ArrayList<() -> Unit>()
                SmartIndexer(b, listOf(NoModel(text, "m2")), { queue += it }, now, mayRun = { false })
                raw()
                assertEquals(setOf(y.id), b.smartIndexed(text, "m1"), "only the photo this phone cannot read itself")
                assertEquals(listOf("Ann"), b.smartPeople.map { it.name })
                b.dropStaleSmartShards(mapOf(text to "m2"))
                store.fetched.clear()
                raw()
                assertEquals(setOf(y.id), b.smartIndexed(text, "m1"))
                assertFalse(a.shardNames().single() in store.fetched)
            }
        }
    }

    private class NoModel(override val kind: Long, override val modelId: String) : SmartModel {
        override fun isOn(vault: UnlockedVaultV2) = true
        override fun wants(item: ItemV2) = false
        override fun look(file: SmartFile, keepGoing: () -> Boolean): SmartLook = SmartLook.Stopped
    }

    @Test
    fun nothingOfARemovedPhoneGoesBeforeTheModelsAreKnown() {
        val store = Store()
        val fs = MemoryFileSystem()
        var b: ObjectId? = null
        removed(store, fs) { _, d -> b = d }
        TestVaultsV2.open(fs).use { a ->
            val before = piecesOf(store, a, b!!)
            ms += 1000
            a.syncClock = now
            assertIs<VaultSyncOutcome.Synced>(a.syncWithSet(store, device("A"), now))
            assertEquals(before, piecesOf(store, a, b!!))
            a.sync(store)
            assertFalse(SyncNames.words(b!!) in store.files)
        }
    }

    // ---- What a clean-up with nothing to do costs --------------------------------------------------------

    private fun callsOf(store: Store, a: UnlockedVaultV2): Int {
        val before = store.calls
        a.sync(store)
        return store.calls - before
    }

    @Test
    fun leftoversThatStayCostNoCallsFromTheSecondSyncOn() {
        val store = Store()
        attached(store).use { a ->
            a.setTextReadingOn(true)
            a.read(a.add(1), "ONE")
            a.sync(store)
            val b = join(store).use { b -> b.sync(store, "B"); b.setFacesOn(true); b.setSmartPeople(listOf(SmartPerson("Ann", listOf(FaceAnchor(b.manifest.items[0].id, 0))))); b.sync(store, "B"); b.me }
            repeat(2) { a.sync(store) }
            a.removeSyncDevice(store, b, a.activeSync!!.seen.first { it.deviceId == b }.upto, now)
            repeat(2) { a.sync(store) }
            val with = List(3) { callsOf(store, a) }
            // The same set, had that phone left nothing: only its small record is read, once a sync, as every phone's is.
            val left = store.files.remove(SyncNames.words(b))!!
            val without = callsOf(store, a)
            store.files[SyncNames.words(b)] = left
            assertEquals(List(3) { without + 1 }, with)
            a.sync(store)
            assertTrue(SyncNames.words(b) in store.files, "its name for a person stays")
            // Something new to decide on: looked at again, and gone.
            a.setFacesOn(true)
            repeat(2) { a.sync(store) }
            assertFalse(SyncNames.words(b) in store.files)
        }
    }

    @Test
    fun withEveryFeatureOffARemovedPhoneCostsNothing() {
        val store = Store()
        removed(store) { a, b ->
            a.setTextReadingOn(false)
            a.sync(store)
            store.fetched.clear()
            val off = callsOf(store, a)
            store.files.remove(SyncNames.words(b))
            assertEquals(callsOf(store, a), off, "as if it had left nothing")
        }
    }
}
