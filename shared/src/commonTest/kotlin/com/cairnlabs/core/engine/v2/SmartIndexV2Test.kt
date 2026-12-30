package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.hardware
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartEntry
import com.cairnlabs.core.format.v2.SmartPlace
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.format.v2.SmartShardCodec
import com.cairnlabs.core.format.v2.SyncState
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.FileSink
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** §27: smart index shards in the engine, and what every other rule must do about them. */
class SmartIndexV2Test {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    // Shard mechanics on a kind with no switch: text is kept only while text reading is on (§27.1), tested apart.
    private val text = 9L // a kind no switch holds back (§27.1: kept as it is)
    private val now = 1_800_000_000_000L

    private fun UnlockedVaultV2.addPhoto(seed: Int): ItemV2 = addItem(photo(), source(content(3_000, seed)), null)
    private fun words(item: ItemV2, s: String) = SmartEntry(item.id, s.encodeToByteArray())
    private fun UnlockedVaultV2.found(model: String = "m1"): Map<ObjectId, String> =
        smartEntries(text, model, now).mapValues { it.value.decodeToString() }
    private val UnlockedVaultV2.shards get() = manifest.smart?.shards.orEmpty()

    /** `files/` and `thumbs/` hold what [v] names, items and shards, and nothing else. */
    private fun assertTidy(fs: MemoryFileSystem, v: UnlockedVaultV2, where: String = "") {
        assertEquals((v.manifest.items.map { it.id } + v.shards.map { it.id }).map { "${it.toHex()}.blob" }.sorted(), fs.list("vault/files"), "$where files/")
        assertEquals((v.manifest.items.map { it.thumbId } + v.shards.map { it.thumbId }).map { "${it.toHex()}.thumb" }.sorted(), fs.list("vault/thumbs"), "$where thumbs/")
    }

    /** Two photos, both with words, in one shard. */
    private fun twoWithWords(): MemoryFileSystem {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val a = v.addPhoto(1)
            val b = v.addPhoto(2)
            v.addSmartEntries(text, "m1", listOf(words(a, "alpha"), words(b, "beta")))
        }
        return fs
    }

    @Test
    fun wordsAreThereAtTheNextUnlockAndTheSweepKeepsThem() {
        val fs = twoWithWords()
        TestVaultsV2.open(fs).use { v ->
            assertEquals(0, v.sweepOrphans())
            assertEquals(setOf("alpha", "beta"), v.found().values.toSet())
            assertEquals(v.manifest.items.map { it.id }.toSet(), v.smartIndexed(text, "m1"))
            assertTidy(fs, v)
        }
    }

    @Test
    fun aSecondBatchReplacesTheOpenPart() {
        val fs = twoWithWords()
        TestVaultsV2.open(fs).use { v ->
            val first = v.shards.single()
            val c = v.addPhoto(3)
            assertEquals(1, v.addSmartEntries(text, "m1", listOf(words(c, "gamma"), words(v.manifest.items[0], "again"))), "one is already known")
            assertNotEquals(first.id, v.shards.single().id, "never changed in place")
            assertEquals(3, v.shards.single().itemCount)
            assertEquals(setOf("alpha", "beta", "gamma"), v.found().values.toSet())
            assertTidy(fs, v)
        }
    }

    @Test
    fun aFullPartIsLeftAndANewOneStarted() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val items = List(20) { v.addPhoto(it) }
            val big = ByteArray(SmartShardCodec.MAX_ENTRY_BYTES) { 7 }
            v.addSmartEntries(text, "m1", items.take(18).map { SmartEntry(it.id, big) })
            assertEquals(listOf(0L, 1L), v.shards.map { it.part })
            val first = v.shards[0]
            v.addSmartEntries(text, "m1", items.drop(18).map { SmartEntry(it.id, big) })
            assertEquals(first, v.shards[0])
            assertEquals(20, v.smartIndexed(text, "m1").size)
            assertTidy(fs, v)
        }
    }

    @Test
    fun aDeletedItemsWordsGoInTheSameCommit() {
        val fs = twoWithWords()
        TestVaultsV2.open(fs).use { v ->
            val (a, b) = v.manifest.items
            val generation = v.manifest.generation
            v.deleteForGood(a.id)
            assertEquals(generation + 1, v.manifest.generation)
            assertEquals(mapOf(b.id to "beta"), v.found())
            assertTidy(fs, v)
            v.deleteForGood(listOf(b.id))
            assertNull(v.manifest.smart, "nothing left to list")
            assertTidy(fs, v)
        }
    }

    @Test
    fun everyOtherWayOfLosingAnItemTakesItsWordsToo() {
        val ways = mapOf<String, (UnlockedVaultV2, ItemV2) -> Unit>(
            "edit" to { v, i -> v.replaceItem(i.id, photo(), source(content(50)), null) },
            "swap" to { v, i -> v.replaceItemDeleting(i.id, photo(), source(content(50)), null, emptyList()) },
            "timer" to { v, i -> v.setDeleteAfter(i.id, 5); v.deleteDue(10) },
            "expired" to { v, i -> v.moveToRecentlyDeleted(listOf(i.id), 1); v.purgeExpired(now) },
            "a merge" to { v, i -> v.change { v.commitIndex(v.manifest.copy(generation = v.manifest.generation + 1, items = v.manifest.items - i), recordSync = false) } },
        )
        for ((name, lose) in ways) {
            val fs = twoWithWords()
            TestVaultsV2.open(fs).use { v ->
                val gone = v.manifest.items[0]
                lose(v, gone)
                assertFalse(gone.id in v.smartIndexed(text, "m1"), name)
                assertEquals(listOf("beta"), v.found().values.toList(), name)
                v.sweepOrphans()
                assertTidy(fs, v, name)
            }
        }
    }

    @Test
    fun wordsFoundForAnItemDeletedMeanwhileAreNotKept() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val a = v.addPhoto(1)
            val late = words(a, "alpha")
            v.deleteForGood(a.id)
            assertEquals(0, v.addSmartEntries(text, "m1", listOf(late)))
            assertNull(v.manifest.smart)
            assertTidy(fs, v)
        }
    }

    @Test
    fun recentlyDeletedAndTimedOutItemsAreNotShownButKeepTheirWords() {
        val fs = twoWithWords()
        TestVaultsV2.open(fs).use { v ->
            val (a, b) = v.manifest.items
            v.moveToRecentlyDeleted(listOf(a.id), now)
            v.setDeleteAfter(b.id, now - 1)
            assertEquals(emptyMap(), v.found())
            v.restore(listOf(a.id))
            assertEquals(mapOf(a.id to "alpha"), v.found())
        }
    }

    /** Refuses to write a new container, as a full phone does, once [full]. */
    private class FullPhone(private val inner: VaultFileSystem) : VaultFileSystem by inner {
        var full = false
        override fun openWrite(path: String): FileSink = if (full) throw IllegalArgumentException("no space left") else inner.openWrite(path)
    }

    @Test
    fun aFullPhoneCanStillDelete() {
        val disk = twoWithWords()
        val fs = FullPhone(disk)
        TestVaultsV2.open(fs).use { v ->
            fs.full = true
            v.deleteForGood(v.manifest.items[0].id)
            assertEquals(1, v.manifest.items.size)
            assertEquals(emptyList(), v.shards, "dropped, to be built again")
            assertTidy(disk, v)
        }
    }

    @Test
    fun aDamagedShardNeverStopsAnythingAndIsBuiltAgain() {
        for (missing in listOf(false, true)) {
            val fs = twoWithWords()
            val path = TestVaultsV2.open(fs).use { v -> "vault/files/${v.shards.single().id.toHex()}.blob" }
            if (missing) fs.delete(path) else fs.overwriteDurably(path, 700, ByteArray(40) { 1 })
            TestVaultsV2.open(fs).use { v ->
                assertEquals(emptyMap(), v.found())
                assertEquals(emptySet(), v.smartIndexed(text, "m1"))
                v.addSmartEntries(text, "m1", listOf(words(v.manifest.items[0], "alpha")))
                assertEquals(listOf("alpha"), v.found().values.toList())
                assertEquals(1, v.shards.size)
                assertTidy(fs, v)
            }
        }
    }

    @Test
    fun anotherModelsShardsAreDroppedAndAnUnknownKindStays() {
        val fs = twoWithWords()
        TestVaultsV2.open(fs).use { v ->
            v.addSmartEntries(99, "later", listOf(words(v.manifest.items[0], "x")))
            v.dropStaleSmartShards(mapOf(text to "m1"))
            assertEquals(2, v.shards.size)
            v.dropStaleSmartShards(mapOf(text to "m2"))
            assertEquals(listOf(99L), v.shards.map { it.kind })
            v.deleteForGood(v.manifest.items[0].id)
            assertEquals(emptyList(), v.shards, "a purge reaches a kind the app does not know")
            assertTidy(fs, v)
        }
    }

    @Test
    fun aCaptureTakenWhileLockedComesInBesideTheShards() {
        val fs = twoWithWords()
        InboxWriterV2(fs).save(InboxCapture(ItemV2.MEDIA_PHOTO, "image/jpeg", ItemV2.SOURCE_VAULT_CAMERA, 5), source(content(900)), null)
        TestVaultsV2.open(fs).use { v ->
            assertEquals(3, v.manifest.items.size, "the capture, and no shard taken for one")
            assertEquals(setOf("alpha", "beta"), v.found().values.toSet())
            v.sweepOrphans()
            assertTidy(fs, v)
        }
    }

    // ---- Decoys and the duress erase ------------------------------------------------

    private fun withDecoy(): MemoryFileSystem {
        val fs = twoWithWords()
        TestVaultsV2.open(fs).use { v ->
            TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(TestVaultsV2.otherPin, p, hardware) }
            v.setDuressSecret("4646".encodeToByteArray(), hardware)
        }
        TestVaultsV2.open(fs, TestVaultsV2.otherPin).use { d ->
            d.addSmartEntries(text, "m1", listOf(words(d.addPhoto(9), "decoy")))
        }
        return fs
    }

    @Test
    fun aDecoyHasItsOwnWordsAndItsOwnSwitch() {
        val fs = withDecoy()
        TestVaultsV2.open(fs, TestVaultsV2.otherPin).use { d ->
            assertEquals(0, d.sweepOrphans(), "the owner's shards are another area's")
            assertEquals(listOf("decoy"), d.found().values.toList())
            d.setMemoriesOn(false)
        }
        TestVaultsV2.open(fs).use { v ->
            assertEquals(0, v.sweepOrphans())
            assertTrue(v.memoriesOn)
            assertEquals(setOf("alpha", "beta"), v.found().values.toSet())
            v.forEachDecoy { d -> assertFalse(d.memoriesOn) }
        }
    }

    /** §27.1 `hidden_places`: one place at a time, a commit only for a change, and each area its own. */
    @Test
    fun whereTheyShowIsSetOnePlaceAtATimeAndADecoyHasItsOwn() {
        val fs = withDecoy()
        TestVaultsV2.open(fs, TestVaultsV2.otherPin).use { d ->
            assertEquals(SmartPlace.entries.toSet(), d.smartPlaces, "all on at first")
            val before = d.manifest.generation
            d.setSmartPlace(SmartPlace.PEOPLE_IN_SEARCH, true)
            assertEquals(before, d.manifest.generation, "nothing changed, nothing written")
            d.setSmartPlace(SmartPlace.PEOPLE_IN_SEARCH, false)
            d.setSmartPlace(SmartPlace.CATEGORIES_IN_PHOTOS, false)
            d.setSmartPlace(SmartPlace.PEOPLE_IN_SEARCH, true)
            assertEquals(before + 3, d.manifest.generation)
            assertFalse(d.showsSmart(SmartPlace.CATEGORIES_IN_PHOTOS))
        }
        TestVaultsV2.open(fs).use { v ->
            assertEquals(SmartPlace.entries.toSet(), v.smartPlaces, "the owner's is not touched")
            v.forEachDecoy { d -> assertEquals(SmartPlace.entries.toSet() - SmartPlace.CATEGORIES_IN_PHOTOS, d.smartPlaces, "kept") }
            v.commitSmart { it.copy(hiddenPlaces = 0x100) }
            v.setSmartPlace(SmartPlace.PEOPLE_IN_PHOTOS, false)
            v.setSmartPlace(SmartPlace.PEOPLE_IN_PHOTOS, true)
            assertEquals(0x100, v.manifest.smart?.hiddenPlaces, "a newer version's bit stays")
        }
    }

    @Test
    fun theDuressEraseTakesTheOwnersShardsAndNeverListsTheDecoys() {
        val fs = withDecoy()
        val mine = TestVaultsV2.open(fs, TestVaultsV2.otherPin).use { it.shards.single() }
        // Damaged, so it opens under no key: it is still the decoy's own.
        fs.overwriteDurably("vault/files/${mine.id.toHex()}.blob", 48, ByteArray(560) { 3 })
        TestVaultsV2.open(fs, "4646".encodeToByteArray()).use { d ->
            d.continueDuressErase()
            d.eraseList().run(fs)
            assertTidy(fs, d)
        }
    }

    @Test
    fun removingTheDecoyTakesItsShards() {
        val fs = withDecoy()
        TestVaultsV2.open(fs).use { v ->
            v.deleteDecoy()
            assertTidy(fs, v)
        }
    }

    // ---- Repair (§10.4) ----------------------------------------------------------------

    private fun repair(fs: VaultFileSystem, block: (RepairResultV2) -> Unit) = TestVaultsV2.phrase().use { p ->
        val r = VaultStoreV2(fs).repairWithPhrase(p, TestVaultsV2.pin, hardware, now = now, dropUnreadable = true)
        r.vault.use { block(r) }
    }

    @Test
    fun aForgottenPinKeepsTheWords() {
        val fs = twoWithWords()
        TestVaultsV2.open(fs).use {
            it.setMemoriesOn(false)
            it.setSmartPlace(SmartPlace.PEOPLE_IN_PHOTOS, false)
        }
        repair(fs) { r ->
            assertEquals(emptyList(), r.adoptedItems)
            assertEquals(setOf("alpha", "beta"), r.vault.found().values.toSet())
            assertFalse(r.vault.memoriesOn)
            assertEquals(SmartPlace.entries.toSet() - SmartPlace.PEOPLE_IN_PHOTOS, r.vault.smartPlaces)
            assertTidy(fs, r.vault)
        }
    }

    @Test
    fun aRepairThatDropsAnItemDropsItsWords() {
        val fs = twoWithWords()
        val a = TestVaultsV2.open(fs).use { it.manifest.items[0] }
        fs.delete("vault/files/${a.id.toHex()}.blob")
        repair(fs) { r ->
            assertEquals(listOf(a.id), r.droppedItems)
            assertEquals(emptyMap(), r.vault.found())
            assertEquals(emptyList(), r.adoptedItems)
            r.vault.sweepOrphans()
            assertEquals(1, fs.list("vault/files").size)
        }
    }

    @Test
    fun aLostIndexNeverTurnsAShardIntoAFile() {
        val fs = twoWithWords()
        fs.delete("vault/index")
        repair(fs) { r ->
            assertEquals(2, r.adoptedItems.size, "the two photos and no shard")
            r.vault.sweepOrphans()
            assertTidy(fs, r.vault)
        }
    }

    // ---- Backups and sync (§15, §24, §26) ----------------------------------------------

    @Test
    fun aBackupHoldsNoShardAndNoSmartField() {
        val fs = twoWithWords()
        TestVaultsV2.open(fs).use { v ->
            v.setMemoriesOn(false)
            var bytes = ByteArray(0)
            v.exportBackup(ByteSink { b, o, l -> bytes += b.copyOfRange(o, o + l) }, now)
            TestVaultsV2.phrase().use { p ->
                com.cairnlabs.core.format.v2.OpenedBackupV2.open(com.cairnlabs.core.crypto.MemorySource(bytes), p).use { b ->
                    assertNull(b.manifest.smart)
                    assertEquals(7, b.manifest.schemaVersion)
                    assertEquals(2, b.manifest.items.size)
                }
            }
        }
    }

    @Test
    fun aSmartCommitIsNothingNewToBackUpOrSend() {
        val fs = twoWithWords()
        TestVaultsV2.open(fs).use { v ->
            v.setFavourite(v.manifest.items[0].id, true)
            val content = v.manifest.contentGeneration
            assertEquals(v.manifest.generation, content)
            v.setMemoriesOn(false)
            v.addSmartEntries(text, "m1", listOf(words(v.addPhoto(3), "x")))
            v.setMemoriesOn(true)
            assertEquals(content + 2, v.manifest.contentGeneration, "only the photo counts, commit 2 of the 4")
            assertEquals(content + 4, v.manifest.generation)
        }
        TestVaultsV2.open(fs).use { v ->
            assertEquals(v.manifest.generation - 2, v.manifest.contentGeneration, "and so at the next unlock")
            v.setFavourite(v.manifest.items[0].id, false)
            assertEquals(v.manifest.generation, v.manifest.contentGeneration)
        }
    }

    @Test
    fun aSmartCommitLeavesTheSyncStateAlone() {
        val fs = twoWithWords()
        TestVaultsV2.open(fs).use { v ->
            val sync = SyncState(deviceId = ObjectId.random(), setId = ObjectId.random(), nextN = 1, clock = 77)
            v.change { v.commitIndex(v.manifest.copy(generation = v.manifest.generation + 1, sync = sync), recordSync = false) }
            var told = 0
            v.onChangeToSend = { told++ }
            v.dropStaleSmartShards(mapOf(text to "m2"))
            v.setMemoriesOn(false)
            assertEquals(77, v.manifest.sync?.clock)
            assertNull(v.manifest.sync?.pending)
            assertEquals(0, told)
        }
    }

    @Test
    fun anOlderAppLosesOnlyTheShards() {
        val fs = twoWithWords()
        TestVaultsV2.open(fs).use { v ->
            // What an app without field 19 does: its index has no `smart`, so its sweep takes the files.
            v.change { v.replaceManifest(v.manifest.copy(smart = null)) }
            assertEquals(2, v.sweepOrphans())
        }
        TestVaultsV2.open(fs).use { v ->
            assertEquals(1, v.shards.size, "still listed, and gone")
            assertEquals(emptyMap(), v.found())
            assertEquals(2, v.manifest.items.size)
            v.dropStaleSmartShards(mapOf(text to "m1"))
            assertTidy(fs, v)
        }
    }

    // ---- A crash or an error at every step -----------------------------------------------

    private val operations = mapOf<String, (UnlockedVaultV2) -> Unit>(
        "add" to { v -> v.addSmartEntries(text, "m1", listOf(words(v.manifest.items[2], "gamma"))) },
        "delete" to { v -> v.deleteForGood(v.manifest.items[0].id) },
    )

    private fun threeTwoWithWords() = twoWithWords().also { fs -> TestVaultsV2.open(fs).use { it.addPhoto(3) } }

    private fun checkAfter(disk: MemoryFileSystem, where: String) {
        VaultStoreV2(disk).launchSweep()
        TestVaultsV2.open(disk).use { v ->
            v.sweepOrphans()
            assertTidy(disk, v, where)
            val ids = v.manifest.items.map { it.id }.toSet()
            assertTrue(ids.containsAll(v.smartIndexed(text, "m1")), where)
            assertEquals(ids.size.coerceAtMost(3), v.manifest.items.onEach { TestVaultsV2.readAll(v, it) }.size, where)
            assertTrue(v.found().size in 1..3, "$where: the words that were there")
        }
    }

    @Test
    fun aCrashAtAnyStepLeavesTheOldShardOrTheNew() {
        for ((name, operation) in operations) {
            val before = threeTwoWithWords()
            val counter = CrashingFileSystem(before.copy())
            TestVaultsV2.open(counter).use(operation)
            for (step in 1..counter.steps) {
                val disk = before.copy()
                assertFailsWith<SimulatedCrash> { TestVaultsV2.open(CrashingFileSystem(disk, step)).use(operation) }
                checkAfter(disk, "$name, step $step of ${counter.steps}")
            }
        }
    }

    @Test
    fun otherAreasNeverChange() {
        val fs = withDecoy()
        TestVaultsV2.open(fs).use { v ->
            val others = TestVaultsV2.othersSnapshot(fs, v.area)
            v.deleteForGood(v.manifest.items[0].id)
            v.addSmartEntries(text, "m1", listOf(words(v.addPhoto(4), "x")))
            assertEquals(others, TestVaultsV2.othersSnapshot(fs, v.area))
            assertContentEquals(IndexFileV2.parse(fs.readBytes("vault/index")).let { byteArrayOf(it.recordLength.toLong().countTrailingZeroBits().toByte()) }, byteArrayOf(19))
        }
    }
}
