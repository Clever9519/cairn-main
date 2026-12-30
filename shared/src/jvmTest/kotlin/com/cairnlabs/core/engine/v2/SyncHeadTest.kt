package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.BackupReminder
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.OpenedBackupSet
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.sync.Hlc
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * P35.28, §26.11: a sync with nothing new does not write the v1 head again, and the head an older app reads is never behind
 * what the phone that keeps it holds, once a sync of that phone reported success.
 */
class SyncHeadTest {

    private class Store(val files: LinkedHashMap<String, ByteArray> = LinkedHashMap()) : SyncStore {
        val writes = mutableListOf<String>()
        var calls = 0

        /** The connection goes at this call, from 1: before it did anything, or ([lost]) after, its answer lost. */
        var failAt = 0
        var lost = false

        private fun <R> call(block: () -> R): R {
            calls++
            if (calls != failAt) return block()
            if (lost) block()
            throw DestinationException(Problem.UNREACHABLE)
        }

        override fun list(): Map<String, Long> = call { files.mapValues { it.value.size.toLong() } }
        override fun read(name: String): ByteArray = call { files.getValue(name).copyOf() }
        override fun readRange(name: String, from: Long, toInclusive: Long): ByteArray =
            call { files.getValue(name).let { it.copyOfRange(from.toInt(), minOf(it.size, toInclusive.toInt() + 1)) } }
        override fun write(name: String, bytes: ByteArray) = call { writes += name; files[name] = bytes.copyOf() }
        override fun upload(name: String, source: RandomAccessSource) =
            call { writes += name; files[name] = ByteArray(source.size.toInt()).also { source.readFully(0, it, 0, it.size) } }
        override fun delete(name: String) { call { files.remove(name) } }

        fun copy() = Store(LinkedHashMap(files))
    }

    private var store = Store()
    private val setId = ObjectId.of(ByteArray(16) { (it + 50).toByte() })
    private var ms = 1_765_000_000_000L

    /** How far the phones' time goes on before each sync. 0: it stands still, so every clock is one counter step from the last. */
    private var tick = 1000L
    private val now = { ms }
    private val maker = PhotoJpegMaker { _, _, _, _, _ -> EditedPhoto(TestVaultsV2.content(700, seed = 8), null, 2048, 1536) }

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun device(name: String) = SyncDevice(name, SyncDevice.ANDROID, 0, 0)
    private val UnlockedVaultV2.me get() = manifest.sync!!.deviceId

    private fun sync(v: UnlockedVaultV2, name: String = "A"): VaultSyncOutcome.Synced {
        ms += tick
        return assertIs<VaultSyncOutcome.Synced>(v.syncWithSet(store, device(name), now))
    }

    private fun open(fs: MemoryFileSystem) = TestVaultsV2.open(fs).also { it.syncClock = now }

    private fun attached(fs: MemoryFileSystem = MemoryFileSystem()): UnlockedVaultV2 = TestVaultsV2.create(fs).also {
        it.syncClock = now
        it.attachToSet(store, setId, now)
        // Only a set of a build before 2026-12-25 still has a head (§26.2).
        store.files[SyncNames.KEYS] = TestVaultsV2.oldKeys(it, setId, ms)
    }

    private fun UnlockedVaultV2.add(name: String = "IMG.jpg"): ItemV2 = addItem(
        NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = ms, width = 4000, height = 3000, originalName = name),
        TestVaultsV2.source(TestVaultsV2.content(2_000, seed = name.length)), TestVaultsV2.content(300),
    )

    private fun join(fs: MemoryFileSystem, name: String = "B"): UnlockedVaultV2 = TestVaultsV2.phrase().use { p ->
        assertNotNull(JoinSource.fromKeys(store, setId, p)).use { source ->
            VaultStoreV2(fs).joinFromSet(
                store, source, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, device(name), replace = false, now = now,
            ).first.also { it.syncClock = now }
        }
    }

    /** What a restore by an older app would show of [m]. */
    private fun shown(m: ManifestV2): List<Any?> = listOf(
        m.items.map { listOf(it.id, it.thumbId, it.originalName, it.caption, it.favourite, it.deletedAt, it.albumIds, it.plaintextSize) },
        m.albums.map { it.name }, m.areaSettings?.backupReminderDays, m.lastBackupAt, m.wordsNotSaved, m.freeAreas,
    )

    private fun generation(v: UnlockedVaultV2) =
        BackupSetV1.headGenerationOf(store.files.getValue(SyncNames.HEAD), v.keys.backupInfoKey, v.vaultId)

    private fun recorded(v: UnlockedVaultV2) =
        DeviceRecordV1.openInfo(store.files.getValue(SyncNames.info(v.me)), v.keys.syncKey, v.vaultId, v.area, v.me).second.headGeneration

    /** The head on Drive says what [keeper] holds, and [keeper]'s `info` names it. */
    private fun assertHeadIsTrue(keeper: UnlockedVaultV2, where: String = "") {
        TestVaultsV2.phrase().use { p ->
            OpenedBackupSet.open(MemorySource(store.files.getValue(SyncNames.HEAD)), p).use { head ->
                assertEquals(shown(keeper.manifest.withCopies(keeper.manifest.driveCopies())), shown(head.manifest), where)
                assertEquals(head.generation, recorded(keeper), where)
            }
        }
    }

    // ---- Nothing new ---------------------------------------------------------------------------

    @Test
    fun aSyncWithNothingNewWritesNothing() = attached().use { a ->
        a.add()
        sync(a)
        assertHeadIsTrue(a)
        val head = generation(a)
        store.writes.clear()
        repeat(3) { sync(a) }
        assertEquals(emptyList(), store.writes)

        // Once a day `info` says that this phone is still there, and goes on naming the head that stands.
        ms += 25L * 60 * 60 * 1000
        sync(a)
        assertEquals(listOf(SyncNames.info(a.me)), store.writes)
        assertEquals(head, generation(a))
        assertHeadIsTrue(a)
        store.writes.clear()
        sync(a)
        assertEquals(emptyList(), store.writes)

        // An older app's head is still seen.
        store.files[SyncNames.HEAD] = BackupSetV1.writeHead(
            a.manifest.withCopies(emptyMap()), a.area, a.keys.indexKey, a.keys.backupInfoKey, a.vaultId, setId.toByteArray(), head!! + 1, ms,
        )
        assertTrue(sync(a).oldAppSeen)
        assertTrue(sync(a).oldAppSeen)
        assertEquals(emptyList(), store.writes)
    }

    @Test
    fun aHeadThatIsGoneOrDamagedIsWrittenAgain() = attached().use { a ->
        a.add()
        sync(a); sync(a)
        for (spoil in listOf<() -> Unit>({ store.files.remove(SyncNames.HEAD) }, { store.files[SyncNames.HEAD] = ByteArray(900) })) {
            spoil()
            sync(a)
            assertHeadIsTrue(a)
        }
    }

    /** §26.6: one phone's wrong date, in the head's generation, must not reach another phone's clock, whichever keeps the head. */
    @Test
    fun aPhoneWithAWrongDateDoesNotSpoilTheOthers() {
        for (keeperIsWrong in listOf(true, false)) {
            store = Store()
            attached().use { a ->
                a.add()
                sync(a)
                join(MemoryFileSystem()).use { b ->
                    sync(b, "B"); sync(a)
                    val (keeper, other) = if (Hlc.compareIds(a.me, b.me) < 0) a to b else b to a
                    val (wrong, right) = if (keeperIsWrong) keeper to other else other to keeper
                    val today = ms
                    ms += 365L * 24 * 60 * 60 * 1000
                    wrong.add("WRONG.jpg")
                    sync(wrong, "wrong")
                    assertEquals(keeperIsWrong, Hlc.isTooFarAhead(assertNotNull(generation(a)), today), "the head names that date")
                    ms = today

                    sync(right, "right")
                    right.add("RIGHT.jpg")
                    repeat(2) { sync(right, "right") }
                    assertFalse(Hlc.isTooFarAhead(right.manifest.sync!!.clock, ms), "keeper wrong: $keeperIsWrong")
                    join(MemoryFileSystem(), "C").use { c ->
                        assertTrue(c.manifest.items.any { it.originalName == "RIGHT.jpg" }, "keeper wrong: $keeperIsWrong")
                    }
                    if (!keeperIsWrong) assertHeadIsTrue(right)
                }
            }
        }
    }

    /** The same, for the phone that takes over a head with that date in it: it writes its own, under its own clock. */
    @Test
    fun takingOverAHeadWithAWrongDateDoesNotSpoilTheClock() = attached().use { wrong ->
        wrong.add()
        sync(wrong)
        val today = ms
        ms += 365L * 24 * 60 * 60 * 1000
        wrong.add("WRONG.jpg")
        sync(wrong, "wrong")
        assertTrue(Hlc.isTooFarAhead(assertNotNull(generation(wrong)), today))
        ms = today
        var right = join(MemoryFileSystem())
        while (Hlc.compareIds(right.me, wrong.me) > 0) {
            right.lock()
            right = join(MemoryFileSystem())
        }
        right.use { b ->
            repeat(2) { sync(b, "right") }
            assertFalse(Hlc.isTooFarAhead(b.manifest.sync!!.clock, ms))
            assertHeadIsTrue(b)
            b.add("RIGHT.jpg")
            sync(b, "right")
            assertFalse(Hlc.isTooFarAhead(b.manifest.sync!!.clock, ms))
            assertHeadIsTrue(b)
        }
    }

    /** P35.27: a phone that joined by the 12 words accounts for both other areas too, and its decoy for one. */
    @Test
    fun aPhoneThatJoinedIsAMainVault() {
        attached().use { it.add(); sync(it) }
        val fs = MemoryFileSystem()
        join(fs).use { b ->
            b.settleAreasHeld()
            assertEquals(2, b.areasHeld)
            TestVaultsV2.otherPhrase().use { p -> b.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
            assertEquals(2, b.areasHeld)
            assertFalse(b.holdsADecoysAreas)
        }
        open(fs).use { it.settleAreasHeld(); assertEquals(2, it.areasHeld) }
        TestVaultsV2.open(fs, TestVaultsV2.otherPin).use { d ->
            d.settleAreasHeld()
            assertTrue(d.holdsADecoysAreas)
        }
    }

    @Test
    fun everyChangeWritesTheHead() {
        for (t in listOf(1000L, 0L)) {
            tick = t
            store = Store()
            attached().use { a ->
                val one = a.add()
                val two = a.add("IMG_2.jpg")
                sync(a)
                val changes = mapOf<String, () -> Unit>(
                    "a photo" to { a.add("IMG_33.jpg") },
                    "a caption" to { a.setCaption(one.id, "beach") },
                    "an album" to { a.addToAlbum(a.createAlbum("Trip", ms).id, listOf(one.id)) },
                    "a setting" to { a.setAreaSettings(BackupReminder.withDays(a.manifest.areaSettings, 7)) },
                    "the date of a backup file, which no record carries" to { a.setLastBackupAt(77) },
                    "a decoy, which no record carries" to { TestVaultsV2.otherPhrase().use { p -> a.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) } },
                    "the quality" to { assertTrue(a.setDriveQuality(PhotoQuality.SAVER, ms)) },
                    "the copies" to { a.add("IMG_4.heic"); assertTrue(a.makeDriveCopies(maker, now).changed > 0) },
                    "a delete" to { a.deleteForGood(two.id) },
                )
                for ((what, change) in changes) {
                    change()
                    store.writes.clear()
                    sync(a)
                    assertTrue(SyncNames.HEAD in store.writes, "$what, tick $t")
                    assertHeadIsTrue(a, "$what, tick $t")
                    sync(a) // removes what a purge freed
                    store.writes.clear()
                    sync(a)
                    assertEquals(emptyList(), store.writes, "after $what, tick $t")
                }
            }
        }
    }

    // ---- A sync cut short ------------------------------------------------------------------------

    /** A, the keeper, with [prepare]d work; its sync is cut at every call, the app killed, and the next one leaves a true head. */
    private fun cutEverywhere(what: String, prepare: (a: UnlockedVaultV2, b: UnlockedVaultV2) -> Unit) {
        for (t in listOf(1000L, 0L)) {
            tick = t
            store = Store()
            val fsA = MemoryFileSystem()
            val fsB = MemoryFileSystem()
            val first = attached(fsA)
            first.add()
            sync(first)
            val second = join(fsB)
            sync(second, "B")
            sync(first)
            // Whichever has the lower id keeps the head.
            val firstKeeps = Hlc.compareIds(first.me, second.me) < 0
            val (a, b) = if (firstKeeps) first to second else second to first
            val fs = if (firstKeeps) fsA else fsB
            sync(a); sync(b); sync(a)
            assertHeadIsTrue(a, what)
            prepare(a, b)
            a.lock(); b.lock()

            val start = store
            val time = ms
            store = start.copy()
            val whole = open(fs.copy()).use { v -> sync(v); store.calls }
            var cut = 0
            for (lost in listOf(false, true)) for (call in 1..whole) {
                store = start.copy().also { it.failAt = call; it.lost = lost }
                ms = time
                val disk = fs.copy()
                val where = "$what, cut at call $call of $whole, answer lost $lost, tick $t"
                open(disk).use { v ->
                    ms += tick
                    // A few reads may fail without ending the sync; it then says success, and the head must be true there too.
                    runCatching { v.syncWithSet(store, device("A"), now) }
                        .onSuccess { store.failAt = 0; assertIs<VaultSyncOutcome.Synced>(it); assertHeadIsTrue(v, "$where, went on") }
                        .onFailure { assertIs<DestinationException>(it, where); cut++ }
                }
                store.failAt = 0
                open(disk).use { v -> sync(v); assertHeadIsTrue(v, where); sync(v); assertHeadIsTrue(v, where) }
            }
            assertTrue(cut >= whole, "most cuts end the sync: $cut of ${2 * whole}")
            store = start
        }
    }

    @Test
    fun aMergeWhosePushNeverCameLeavesTheHeadDue() = cutEverywhere("another phone's change") { _, b ->
        b.setCaption(b.manifest.items.first().id, "from B")
        sync(b, "B")
    }

    /** The change is older than the keeper's last head, so merging it moves no clock by itself. */
    @Test
    fun aMergeOfAnOlderChangeLeavesTheHeadDueToo() = cutEverywhere("another phone's older change") { a, b ->
        b.setCaption(b.manifest.items.first().id, "from B, long ago")
        ms += 5_000
        a.add("IMG_2.jpg")
        a.add("IMG_3.jpg")
        sync(a)
        assertTrue(a.manifest.sync!!.clock > b.manifest.sync!!.clock)
        sync(b, "B")
    }

    @Test
    fun aHeadThatFailedAfterItsInfoIsWrittenNextTime() = cutEverywhere("its own change") { a, _ -> a.add("IMG_2.jpg") }

    @Test
    fun aLocalOnlyChangeIsNotLostInACut() = cutEverywhere("a backup's date") { a, _ -> a.setLastBackupAt(88) }

    /** As it is on a set an older build left: the head's generation was never the clock of the index. */
    @Test
    fun theFirstSyncAfterTheUpdateWritesTheHead() = cutEverywhere("an older build's clock") { a, _ ->
        a.change { a.commitIndex(a.manifest.copy(generation = a.manifest.generation + 1, sync = a.manifest.sync!!.let { it.copy(clock = it.clock - 1) }), recordSync = false) }
    }

    /** The merge is in and the push never came; then changes are made that write no record, one clock step each. */
    @Test
    fun noLaterClockMeetsAHeadThatWasNotItsOwn() {
        tick = 0
        val fs = MemoryFileSystem()
        val a = attached(fs)
        a.add()
        sync(a)
        for (n in 1..6) {
            // The head lands and its answer is lost, so the index never hears of it. The steps that follow must not land on it.
            a.setLastBackupAt(100L + n)
            store.calls = 0
            store.lost = true
            store.failAt = callOf(fs, SyncNames.HEAD)
            assertFailsWith<DestinationException> { a.syncWithSet(store, device("A"), now) }
            store.failAt = 0
            repeat(n - 1) { a.setLastBackupAt(1_000L * n + it) }
            sync(a)
            assertHeadIsTrue(a, "$n")
        }
        a.lock()
    }

    /** The number of the call in a sync of [fs]'s vault that writes [name]. */
    private fun callOf(fs: MemoryFileSystem, name: String): Int {
        val real = store
        store = real.copy()
        var at = 0
        open(fs.copy()).use { v ->
            val counting = object : SyncStore by store {
                override fun write(name0: String, bytes: ByteArray) { store.write(name0, bytes); if (name0 == name) at = store.calls }
            }
            v.syncWithSet(counting, device("A"), now)
        }
        store = real
        check(at > 0)
        return at
    }

    // ---- Who keeps it, and what it may not show -----------------------------------------------------

    @Test
    fun thePhoneThatTakesTheHeadOverWritesIt() {
        for (t in listOf(1000L, 0L)) {
            tick = t
            store = Store()
            // Its id is drawn. One in the top quarter, so that a lower one soon comes: a very low one took hundreds of phones.
            var first = attached()
            while (first.me.toByteArray()[0].toInt() and 0xFF < 0xC0) {
                first.lock()
                store = Store()
                first = attached()
            }
            first.add()
            sync(first)
            // Phones join until one has a lower id than all before it, and so took the head over.
            val phones = mutableListOf(first)
            var taken = 0
            while (taken < 1 || phones.size < 4) {
                val next = join(MemoryFileSystem(), "P${phones.size}")
                val keeper = phones.minWith { x, y -> Hlc.compareIds(x.me, y.me) }
                val lower = Hlc.compareIds(next.me, keeper.me) < 0
                phones += next
                store.writes.clear()
                sync(next, "new")
                assertEquals(lower, SyncNames.HEAD in store.writes)
                if (lower) { taken++; assertHeadIsTrue(next, "took over, tick $t") }
                for (p in phones) sync(p)
                store.writes.clear()
                for (p in phones) { sync(p); assertFalse(SyncNames.HEAD in store.writes) }
                assertHeadIsTrue(phones.minWith { x, y -> Hlc.compareIds(x.me, y.me) })
            }
            // The keeper leaves: the next lowest writes the head at its next sync, with nothing else new.
            val order = phones.sortedWith { x, y -> Hlc.compareIds(x.me, y.me) }
            val keeper = order[0]
            keeper.setCaption(keeper.manifest.items.first().id, "the last word")
            sync(keeper)
            for (p in order.drop(1)) sync(p)
            order[2].removeSyncDevice(store, keeper.me, keeper.manifest.sync!!.nextN - 1, now)
            store.writes.clear()
            sync(order[1])
            assertTrue(SyncNames.HEAD in store.writes)
            assertHeadIsTrue(order[1], "after the keeper left, tick $t")
            phones.forEach { it.lock() }
        }
    }

    @Test
    fun aFoldThatWaitedIsShownOnceItIsDone() {
        for (t in listOf(1000L, 0L)) {
            tick = t
            store = Store()
            attached().use { a ->
                a.add()
                val two = a.add("IMG_2.jpg")
                sync(a)
                a.setCaption(two.id, "new")
                a.change {
                    a.commitIndex(a.manifest.copy(generation = a.manifest.generation + 1, items = a.manifest.items.map {
                        if (it.id == two.id) it.copy(pendingFold = SecretBytes.of(ByteArray(ItemV2.PENDING_FOLD_BYTES) { 4 })) else it
                    }))
                }
                store.writes.clear()
                sync(a)
                assertFalse(SyncNames.HEAD in store.writes, "no head is made mid-fold")
                a.change {
                    a.commitIndex(a.manifest.copy(generation = a.manifest.generation + 1, items = a.manifest.items.map { it.copy(pendingFold = null) }))
                }
                sync(a)
                assertHeadIsTrue(a, "tick $t")
            }
        }
    }

    @Test
    fun heldDeletesTheOwnerLetsThroughReachTheHead() {
        tick = 0
        val x = attached()
        repeat(5) { x.add("IMG_$it.jpg") }
        sync(x)
        val y = join(MemoryFileSystem())
        sync(y); sync(x); sync(y); sync(x)
        val (a, b) = if (Hlc.compareIds(x.me, y.me) < 0) x to y else y to x
        b.deleteForGood(b.manifest.items.take(3).map { it.id })
        sync(b)
        assertEquals(3, sync(a).heldDeletes)
        assertHeadIsTrue(a, "held: still there")
        sync(a)
        a.decideHeldDeletes(keep = false, nowMs = ms)
        assertEquals(2, a.manifest.items.size)
        sync(a)
        assertHeadIsTrue(a, "let through")
        x.lock(); y.lock()
    }

    @Test
    fun whatARepairDroppedLeavesTheHead() {
        tick = 0
        val fs = MemoryFileSystem()
        attached(fs).use { a -> a.add(); a.add("IMG_2.jpg"); sync(a); sync(a) }
        val blob = fs.list("vault/files").first { it.endsWith(".blob") }
        fs.delete("vault/files/$blob")
        TestVaultsV2.phrase().use { p -> VaultStoreV2(fs).repairWithPhrase(p, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms, dropUnreadable = true, cloudItems = false) }.vault.use { v ->
            v.syncClock = now
            assertEquals(1, v.manifest.items.size)
            sync(v)
            assertHeadIsTrue(v)
        }
    }

    /** The same with the switch on: Drive should have the file, so nothing is asked and nothing is dropped, and the sync says where the photo is. */
    @Test
    fun withCloudItemsARepairKeepsWhatDriveHas() {
        tick = 0
        val fs = MemoryFileSystem()
        val x = attached(fs).use { a -> a.add().also { a.add("IMG_2.jpg"); a.setCaption(it.id, "Goa"); sync(a); sync(a) } }
        val name = SyncNames.blob(x.id)
        fs.delete("vault/files/$name")
        val r = TestVaultsV2.phrase().use { p -> VaultStoreV2(fs).repairWithPhrase(p, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms, cloudItems = true) }
        assertEquals(emptyList(), r.droppedItems)
        r.vault.use { v ->
            v.syncClock = now
            assertEquals(2, v.manifest.items.size)
            repeat(2) { assertIs<VaultSyncOutcome.Synced>(v.syncWithSet(store, device("A"), now, place = "a@example.com", cloudItems = true, smallFiles = 0)) }
            assertEquals("Goa", v.manifest.items.single { it.id == x.id }.caption)
            assertEquals(setOf(x.id), v.awayItems(), "on the list, and not here")
            assertTrue(name in store.files)
            assertHeadIsTrue(v)
        }
    }
}
