package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2Codec
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.quality.PhotoQuality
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
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.SmartEntry
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse

/** §27.7 (Owner 2026-12-24, "backup is meant on all channels"): Drive carries each phone's words; a join takes them. */
class DriveWordsTest {

    private class MemoryStore : SyncStore {
        val files = LinkedHashMap<String, ByteArray>()
        override fun list(): Map<String, Long> = files.mapValues { it.value.size.toLong() }
        override fun read(name: String): ByteArray = files.getValue(name).copyOf()
        override fun readRange(name: String, from: Long, toInclusive: Long): ByteArray =
            files.getValue(name).let { it.copyOfRange(from.toInt(), minOf(it.size, toInclusive.toInt() + 1)) }
        override fun write(name: String, bytes: ByteArray) { files[name] = bytes.copyOf() }
        override fun upload(name: String, source: RandomAccessSource) {
            files[name] = ByteArray(source.size.toInt()).also { source.readFully(0, it, 0, it.size) }
        }
        override fun delete(name: String) { files.remove(name) }
    }

    private val store = MemoryStore()
    private val setId = ObjectId.of(ByteArray(16) { (it + 70).toByte() })
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private val text = com.cairnlabs.core.format.v2.SmartShard.KIND_TEXT

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun device(name: String) = SyncDevice(name, SyncDevice.ANDROID, 0, 0)

    private fun UnlockedVaultV2.sync(name: String) {
        ms += 1000
        syncClock = now
        // As the app does when it makes the reading loop, before any sync.
        if (smartShards.current == null) knowSmartModels(mapOf(text to "m1"))
        assertIs<VaultSyncOutcome.Synced>(syncWithSet(store, device(name), now))
    }

    private fun attached(fs: MemoryFileSystem): UnlockedVaultV2 = TestVaultsV2.create(fs).also {
        it.syncClock = now
        it.attachToSet(store, setId, now)
    }

    private fun UnlockedVaultV2.add(seed: Int): ItemV2 =
        addItem(
            NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = ms, width = 4000, height = 3000, originalName = "IMG_$seed.jpg"),
            TestVaultsV2.source(TestVaultsV2.content(3_000, seed)), TestVaultsV2.content(300, seed + 100),
        )

    private fun join(fs: MemoryFileSystem, replace: Boolean): UnlockedVaultV2 = TestVaultsV2.phrase().use { p ->
        ms += 1000
        assertNotNull(JoinSource.fromKeys(store, setId, p)).use { source ->
            VaultStoreV2(fs).joinFromSet(
                store, source, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, device("B"), replace = replace, now = now,
            ).first.also { it.syncClock = now }
        }
    }

    private fun UnlockedVaultV2.shardNames() = manifest.smart?.shards.orEmpty().filter { it.kind == text }.map { SyncNames.blob(it.id) }

    @Test
    fun drivesTheWordsAndARestoreKeepsThem() {
        val ids: List<ObjectId>
        attached(MemoryFileSystem()).use { a ->
            val x = a.add(1)
            val y = a.add(2)
            ids = listOf(x.id, y.id)
            a.setTextReadingOn(true)
            a.addSmartEntries(text, "m1", listOf(SmartEntry(x.id, "RECEIPT 42".encodeToByteArray()), SmartEntry(y.id, ByteArray(0))))
            a.sync("A")
            val me = a.activeSync!!.deviceId
            assertTrue(SyncNames.words(me) in store.files)
            assertTrue(a.shardNames().all { it in store.files }, "the shard pieces are on Drive")
        }
        join(MemoryFileSystem(), replace = true).use { b ->
            assertTrue(b.textReadingOn)
            assertContentEquals("RECEIPT 42".encodeToByteArray(), b.smartEntry(text, "m1", ids[0], ms))
            assertEquals(ids.toSet(), b.smartIndexed(text, "m1"), "nothing to read again")
            assertTrue(b.shardNames().none { it in store.files }, "its own shards, under new ids, are not yet on Drive")
            assertEquals(0, b.sweepOrphans(), "the fetched shard file is gone")
        }
    }

    @Test
    fun drivesFollowTheSwitchAndNewWords() {
        attached(MemoryFileSystem()).use { a ->
            val x = a.add(1)
            val y = a.add(2)
            a.setTextReadingOn(true)
            a.addSmartEntries(text, "m1", listOf(SmartEntry(x.id, "ONE".encodeToByteArray())))
            a.sync("A")
            val first = a.shardNames().single()
            assertTrue(first in store.files)

            a.addSmartEntries(text, "m1", listOf(SmartEntry(y.id, "TWO".encodeToByteArray())))
            a.sync("A")
            val second = a.shardNames().single()
            assertTrue(second in store.files && first !in store.files, "the old shard piece goes, the new one is there")

            a.sync("A")
            assertTrue(second in store.files, "a sync with nothing new changes nothing")

            a.setTextReadingOn(false)
            a.sync("A")
            assertTrue(second !in store.files, "off: the words leave Drive")
            val me = a.activeSync!!.deviceId
            val (_, named) = DeviceRecordV1.openWords(store.files.getValue(SyncNames.words(me)), a.keys.syncKey, a.vaultId, a.area, me)
            assertFalse(named.textOn)
            assertTrue(named.shards.isEmpty())

            // On again: the same shard goes up again, with nothing read.
            a.setTextReadingOn(true)
            a.sync("A")
            assertTrue(second in store.files)
            assertEquals(second, a.shardNames().single())
        }
    }

    @Test
    fun withTextOffNoWordsRecordIsWritten() {
        attached(MemoryFileSystem()).use { a ->
            a.add(1)
            a.sync("A")
            assertTrue(store.files.keys.none { it.endsWith("/words") })
        }
        join(MemoryFileSystem(), replace = false).use { b -> assertFalse(b.textReadingOn) }
    }

    @Test
    fun aBadWordsRecordLosesOnlyTheWords() {
        attached(MemoryFileSystem()).use { a ->
            val x = a.add(1)
            a.setTextReadingOn(true)
            a.addSmartEntries(text, "m1", listOf(SmartEntry(x.id, "ONE".encodeToByteArray())))
            a.sync("A")
            val me = a.activeSync!!.deviceId
            store.files.getValue(SyncNames.words(me)).let { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        }
        join(MemoryFileSystem(), replace = true).use { b ->
            assertEquals(1, b.manifest.items.size)
            assertFalse(b.textReadingOn)
        }
    }

    @Test
    fun drivesTheColoursToo() {
        val colours = com.cairnlabs.core.format.v2.SmartShard.KIND_COLOURS
        val id: ObjectId
        attached(MemoryFileSystem()).use { a ->
            id = a.add(1).id
            a.setColoursOn(true)
            a.addSmartEntries(colours, "c1", listOf(SmartEntry(id, ByteArray(12) { 7 })))
            a.sync("A")
        }
        join(MemoryFileSystem(), replace = true).use { b ->
            assertTrue(b.coloursOn)
            assertFalse(b.textReadingOn)
            assertEquals(setOf(id), b.smartIndexed(colours, "c1"))
        }
    }

    @Test
    fun drivesTheTranscriptsTooAndASecondPhoneTakesNewOnes() {
        // §27.2.4 (2026-12-25): a recording turned into text on A is not read again on B, at the join or at a later sync.
        val kind = com.cairnlabs.core.format.v2.SmartShard.KIND_TRANSCRIPTS
        fun UnlockedVaultV2.record(seed: Int): ItemV2 = addItem(
            NewItemV2(ItemV2.MEDIA_AUDIO, "audio/aac", createdAt = 1, addedAt = ms, durationMs = 5_000, originalName = "Rec_$seed.aac"),
            TestVaultsV2.source(TestVaultsV2.content(3_000, seed)), null,
        )
        val a = attached(MemoryFileSystem())
        try {
            val x = a.record(1)
            a.setSpeechOn(true)
            a.addSmartEntries(kind, "w1", listOf(SmartEntry(x.id, "ONE".encodeToByteArray())))
            a.sync("A")
            join(MemoryFileSystem(), replace = false).use { b ->
                assertTrue(b.speechOn)
                assertFalse(b.textReadingOn)
                assertEquals(setOf(x.id), b.smartIndexed(kind, "w1"))
                b.sync("B")
                val y = a.record(2)
                a.addSmartEntries(kind, "w1", listOf(SmartEntry(y.id, "TWO".encodeToByteArray())))
                a.sync("A")
                b.sync("B")
                assertContentEquals("TWO".encodeToByteArray(), b.smartEntry(kind, "w1", y.id, ms))
            }
        } finally {
            a.close()
        }
    }

    @Test
    fun drivesTheFacesAndNamesAndASecondPhoneTakesNewOnes() {
        // §27.2.5, §27.9 (Owner 2026-12-25, "Yes, save in backups"): a photo's faces read on A are not read again on B,
        // and the people A named show on B; B's own names stay B's.
        val kind = com.cairnlabs.core.format.v2.SmartShard.KIND_FACES
        val f1 = com.cairnlabs.core.smart.face.FACE_MODEL_ID
        // Real §27.2.5 data, so the boxes a sync matches faces by (§27.9) can be read.
        fun faces(seed: Int) = com.cairnlabs.core.smart.face.FaceData.encode(listOf(
            com.cairnlabs.core.smart.face.FoundFace(1000, 1000, 9000, 9000, 95, com.cairnlabs.core.smart.face.FaceData.normalise(FloatArray(512) { (it * seed % 7) - 3f })),
        ))
        val face1 = faces(1); val face2 = faces(2); val face3 = faces(3)
        fun person(name: String, item: ItemV2) = com.cairnlabs.core.format.v2.SmartPerson(name, listOf(com.cairnlabs.core.format.v2.FaceAnchor(item.id, 0)))
        val a = attached(MemoryFileSystem())
        try {
            val x = a.add(1)
            a.setFacesOn(true)
            a.addSmartEntries(kind, f1, listOf(SmartEntry(x.id, face1.copyOf())))
            a.setSmartPeople(listOf(person("Ann", x)))
            a.sync("A")
            join(MemoryFileSystem(), replace = false).use { b ->
                assertTrue(b.facesOn)
                assertFalse(b.textReadingOn)
                assertEquals(setOf(x.id), b.smartIndexed(kind, f1))
                assertEquals(listOf("Ann"), b.smartPeople.map { it.name })
                b.sync("B")
                val y = a.add(2)
                val z = a.add(3)
                a.addSmartEntries(kind, f1, listOf(SmartEntry(y.id, face2.copyOf()), SmartEntry(z.id, face3.copyOf())))
                a.sync("A")
                b.sync("B")
                // B names y's face itself; then A names two more, so only z's name comes to B.
                b.setSmartPeople(b.smartPeople + person("Bob", y))
                a.setSmartPeople(listOf(person("Ann", x), person("Bo", y), person("Cy", z)))
                a.sync("A")
                b.sync("B")
                assertContentEquals(face2, b.smartEntry(kind, f1, y.id, ms))
                assertEquals(listOf("Ann", "Bob", "Cy"), b.smartPeople.map { it.name }.sorted())
                // Renamed on B: A's old name holds the same face, so it never comes back (§27.9, review fix 2026-12-25).
                b.setSmartPeople(b.smartPeople.map { if (it.name == "Cy") it.copy(name = "Cyrus") else it })
                a.sync("A")
                b.sync("B")
                assertEquals(listOf("Ann", "Bob", "Cyrus"), b.smartPeople.map { it.name }.sorted())
                // Off on B hides B's faces and names, and they leave its record; on again they are B's own, not A's.
                b.setFacesOn(false)
                assertTrue(b.smartPeople.isEmpty() && b.smartEntries(kind, f1, ms).isEmpty())
                b.sync("B")
                assertTrue(b.smartPeople.isEmpty(), "none while off")
                b.setFacesOn(true)
                b.sync("B")
                assertEquals(listOf("Ann", "Bob", "Cyrus"), b.smartPeople.map { it.name }.sorted())
            }
            assertEquals(3, a.smartPeople.size)
        } finally {
            a.close()
        }
    }

    @Test
    fun aJoinCopiesTheCorrectionsAndThenEachPhoneKeepsItsOwn() {
        // docs/SMART_CORRECTIONS_SPEC.md, "Two phones" (Owner 2026-12-26).
        fun anchor(item: ItemV2) = com.cairnlabs.core.format.v2.FaceAnchor(item.id, 0)
        fun UnlockedVaultV2.pets() = smartCategories.first { it.name == "Pets" }
        val a = attached(MemoryFileSystem())
        try {
            val x = a.add(1)
            val y = a.add(2)
            a.setFacesOn(true)
            a.setPhotoSearchOn(true)
            a.setSmartPeople(listOf(com.cairnlabs.core.format.v2.SmartPerson("Ann", listOf(anchor(x)), notFaces = listOf(anchor(y)))))
            a.addToCategory("Pets", listOf(x.id))
            fun UnlockedVaultV2.annsThumb(item: ItemV2?) = choosePersonThumb(com.cairnlabs.core.smart.face.PersonShown(emptyList(), smartPeople.single(), listOf(x.id, y.id)), item?.id)
            a.annsThumb(x)
            a.chooseCategoryThumb("Pets", x.id)
            a.sync("A")
            join(MemoryFileSystem(), replace = false).use { b ->
                assertEquals(x.id, b.smartPeople.single().thumb)
                assertEquals(a.smartPeople, b.smartPeople)
                assertEquals(listOf(x.id) to x.id, b.pets().let { it.added to it.thumb })
                // From here on each phone's choice is its own (Owner 2026-12-28).
                b.annsThumb(null)
                a.annsThumb(y)
                a.chooseCategoryThumb("Pets", y.id)
                b.sync("B")
                // Each corrects something else: neither takes the other's.
                b.removeFromCategory("Pets", listOf(x.id))
                a.addToCategory("Pets", listOf(y.id))
                a.addToPerson(com.cairnlabs.core.smart.face.PersonShown(emptyList(), a.smartPeople.single()), listOf(y.id))
                a.sync("A")
                b.sync("B")
                a.sync("A")
                assertEquals(listOf(x.id), b.pets().removed)
                assertEquals(emptyList(), b.pets().added)
                assertEquals(emptyList(), b.smartPeople.single().also)
                assertEquals(listOf(y.id, x.id), a.pets().added)
                assertEquals(listOf(y.id), a.smartPeople.single().also)
                assertEquals(listOf(y.id, y.id), listOf(a.smartPeople.single().thumb, a.pets().thumb))
                assertEquals(listOf(null, x.id), listOf(b.smartPeople.single().thumb, b.pets().thumb))
                // Off on A: its record holds neither its people nor what it corrected, so the next phone gets B's or none.
                a.setFacesOn(false)
                a.setPhotoSearchOn(false)
                a.sync("A")
                val own = com.cairnlabs.core.sync.SetSync.wordsOf(a.manifest)
                assertTrue(own.people.isEmpty() && own.categories.all { it.added.isEmpty() && it.removed.isEmpty() && it.thumb == null })
            }
        } finally {
            a.close()
        }
    }

    @Test
    fun aJoinedPhoneTakesWhatAnotherReadLaterAtItsNextSync() {
        // Owner 2026-12-24: "synced device has this info already": a photo read on A is not read again on B.
        val fsA = MemoryFileSystem()
        val a = attached(fsA)
        try {
            val x = a.add(1)
            a.setTextReadingOn(true)
            a.addSmartEntries(text, "m1", listOf(SmartEntry(x.id, "ONE".encodeToByteArray())))
            a.sync("A")
            join(MemoryFileSystem(), replace = false).use { b ->
                assertEquals(setOf(x.id), b.smartIndexed(text, "m1"))
                b.sync("B")
                // A takes a new photo and reads it; B gets the photo and its words at its next sync, without reading.
                val y = a.add(2)
                a.addSmartEntries(text, "m1", listOf(SmartEntry(y.id, "TWO".encodeToByteArray())))
                a.sync("A")
                b.sync("B")
                assertTrue(b.manifest.items.any { it.id == y.id }, "the photo came")
                assertContentEquals("TWO".encodeToByteArray(), b.smartEntry(text, "m1", y.id, ms))
                assertEquals(0, b.sweepOrphans(), "the fetched shard file is gone")
                // Nothing new: the next sync fetches nothing again.
                val taken = b.othersShardsTaken.size
                b.sync("B")
                assertEquals(taken, b.othersShardsTaken.size)
            }
        } finally {
            a.close()
        }
    }

    @Test
    fun aPhoneWithTheFeatureOffTakesNothingFromAnother() {
        val a = attached(MemoryFileSystem())
        try {
            a.add(1)
            a.sync("A")
            join(MemoryFileSystem(), replace = false).use { b ->
                val y = a.add(2)
                a.setTextReadingOn(true)
                a.addSmartEntries(text, "m1", listOf(SmartEntry(y.id, "TWO".encodeToByteArray())))
                a.sync("A")
                b.sync("B")
                assertFalse(b.textReadingOn, "the switch stays each phone's own")
                assertTrue(b.smartIndexed(text, "m1").isEmpty())
            }
        } finally {
            a.close()
        }
    }
}
