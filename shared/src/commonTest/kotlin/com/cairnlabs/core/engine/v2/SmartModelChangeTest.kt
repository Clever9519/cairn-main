package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.FaceAnchor
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartEntry
import com.cairnlabs.core.format.v2.SmartPerson
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.format.v2.SmartShardCodec
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.FileSink
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.smart.face.FaceData
import com.cairnlabs.core.smart.face.FoundFace
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** §27.3 (2026-12-25): the app reads with a new model. What the old one found stays for an item whose file is not here. */
class SmartModelChangeTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val text = SmartShard.KIND_TEXT
    private val vectors = SmartShard.KIND_IMAGE_VECTORS
    private val now = 1_800_000_000_000L

    private fun words(id: ObjectId, s: String) = SmartEntry(id, s.encodeToByteArray())
    private val UnlockedVaultV2.shards get() = manifest.smart?.shards.orEmpty()
    private fun UnlockedVaultV2.found(model: String, kind: Long = text) = smartEntries(kind, model, now).mapValues { it.value.decodeToString() }
    private fun fileOf(id: ObjectId) = "vault/files/${id.toHex()}.blob"

    private fun assertTidy(fs: MemoryFileSystem, v: UnlockedVaultV2, gone: Set<ObjectId>) {
        v.sweepOrphans()
        val ids = v.manifest.items.map { it.id }.filter { it !in gone } + v.shards.map { it.id }
        assertEquals(ids.map { "${it.toHex()}.blob" }.sorted(), fs.list("vault/files"))
        assertEquals((v.manifest.items.map { it.thumbId } + v.shards.map { it.thumbId }).map { "${it.toHex()}.thumb" }.sorted(), fs.list("vault/thumbs"))
    }

    /** Photos a, b and c, all read by m1; the files of a and b are not on this phone. */
    private fun twoAway(fs: MemoryFileSystem, vararg kinds: Long = longArrayOf(text)): List<ObjectId> {
        val ids = TestVaultsV2.create(fs).use { v ->
            val items = List(3) { v.addItem(photo(it + 1L), source(content(900, it)), null).id }
            v.setTextReadingOn(true)
            v.setPhotoSearchOn(true)
            for (k in kinds) v.addSmartEntries(k, "m1", listOf(words(items[0], "alpha"), words(items[1], "beta"), words(items[2], "gamma")))
            items
        }
        ids.take(2).forEach { fs.delete(fileOf(it)) }
        return ids
    }

    @Test
    fun theOldEntryStaysWhileTheFileIsNotHereAndGoesOnceTheNewModelHasOne() {
        val fs = MemoryFileSystem()
        val (a, b, c) = twoAway(fs)
        TestVaultsV2.open(fs).use { v ->
            val generation = v.manifest.generation
            val whole = v.shards.single()
            v.dropStaleSmartShards(mapOf(text to "m2"))
            assertEquals(generation + 1, v.manifest.generation, "one commit")
            assertNotEquals(whole.id, v.shards.single().id, "never changed in place")
            assertEquals(setOf(a, b), v.smartIndexed(text, "m1"), "c's file is here, so it is read again")
            assertEquals(emptySet(), v.smartIndexed(text, "m2"), "an old entry is not the new model's")
            assertEquals(mapOf(a to "alpha", b to "beta"), v.found("m2"), "and is still found")
            assertContentEquals("alpha".encodeToByteArray(), v.smartEntry(text, "m2", a, now))
            assertTidy(fs, v, setOf(a, b))
            v.dropStaleSmartShards(mapOf(text to "m2"))
            assertEquals(generation + 1, v.manifest.generation, "nothing more to do")

            // Another phone's new entry for a: it counts at once, and the old one goes at the next run.
            v.addSmartEntries(text, "m2", listOf(words(a, "ALPHA"), words(c, "GAMMA")))
            assertEquals(mapOf(a to "ALPHA", b to "beta", c to "GAMMA"), v.found("m2"))
            assertContentEquals("ALPHA".encodeToByteArray(), v.smartEntry(text, "m2", a, now))
            v.dropStaleSmartShards(mapOf(text to "m2"))
            assertEquals(setOf(b), v.smartIndexed(text, "m1"))
            assertEquals(listOf(0L, 0L), v.shards.map { it.part }, "each model counts its own parts")
            assertTidy(fs, v, setOf(a, b))
        }
        // b's file comes, as after a join or a restore: read again like any other.
        fs.writeDurably(fileOf(b), ByteArray(10))
        TestVaultsV2.open(fs).use { v ->
            v.dropStaleSmartShards(mapOf(text to "m2"))
            assertEquals(listOf("m2"), v.shards.map { it.modelId })
        }
    }

    @Test
    fun vectorsAreKeptButNeverComparedWithAnotherModels() {
        val fs = MemoryFileSystem()
        val (a, b, _) = twoAway(fs, vectors)
        TestVaultsV2.open(fs).use { v ->
            v.dropStaleSmartShards(mapOf(vectors to "m2"))
            assertEquals(setOf(a, b), v.smartIndexed(vectors, "m1"))
            assertEquals(emptyMap(), v.found("m2", vectors))
            assertNull(v.smartEntry(vectors, "m2", a, now))
        }
    }

    @Test
    fun turningItOffAndDeletingTakeOldEntriesToo() {
        val fs = MemoryFileSystem()
        val (a, b, c) = twoAway(fs)
        TestVaultsV2.open(fs).use { v ->
            v.dropStaleSmartShards(mapOf(text to "m2"))
            v.addSmartEntries(text, "m2", listOf(words(c, "GAMMA")))
            val generation = v.manifest.generation
            v.deleteForGood(a)
            assertEquals(generation + 1, v.manifest.generation)
            assertEquals(setOf(b), v.smartIndexed(text, "m1"))
            v.setTextReadingOn(false)
            assertEquals(setOf(b), v.smartIndexed(text, "m1"), "kept while off")
            v.deleteSmartResults(text)
            assertEquals(emptyList(), v.shards)
            assertTidy(fs, v, setOf(b))
        }
    }

    @Test
    fun aBadShardOfTheOldModelGoesAndAnotherKindStays() {
        val fs = MemoryFileSystem()
        val (a, _, _) = twoAway(fs)
        TestVaultsV2.open(fs).use { v ->
            v.addSmartEntries(99, "later", listOf(words(a, "x")))
            fs.overwriteDurably(fileOf(v.shards.first { it.kind == text }.id), 700, ByteArray(40) { 1 })
        }
        TestVaultsV2.open(fs).use { v ->
            v.dropStaleSmartShards(mapOf(text to "m2"))
            assertEquals(listOf(99L), v.shards.map { it.kind })
        }
    }

    @Test
    fun severalPartsAreRewrittenEachOnItsOwn() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val ids = List(20) { v.addItem(photo(), source(content(60 + it)), null).id }
            val big = ByteArray(SmartShardCodec.MAX_ENTRY_BYTES) { 7 }
            v.setTextReadingOn(true)
            v.addSmartEntries(text, "m1", ids.map { SmartEntry(it, big) })
            assertEquals(listOf(0L, 1L), v.shards.map { it.part })
            // One photo of each part is away; then one of part 0 only.
            fs.delete(fileOf(ids[0]))
            fs.delete(fileOf(ids[19]))
            v.dropStaleSmartShards(mapOf(text to "m2"))
            assertEquals(listOf(0L to 1L, 1L to 1L), v.shards.map { it.part to it.itemCount })
            assertEquals(setOf(ids[0], ids[19]), v.smartIndexed(text, "m1"))
            fs.writeDurably(fileOf(ids[0]), ByteArray(1))
            v.dropStaleSmartShards(mapOf(text to "m2"))
            assertEquals(listOf(1L), v.shards.map { it.part })
            // More of the old model's results, from another phone: after the part it has.
            v.addSmartEntries(text, "m1", listOf(SmartEntry(ids[1], big)))
            assertEquals(listOf(1L to 2L), v.shards.map { it.part to it.itemCount })
        }
    }

    /** Refuses to write a new container, as a full phone does, once [full]. */
    private class FullPhone(private val inner: VaultFileSystem) : VaultFileSystem by inner {
        var full = false
        override fun openWrite(path: String): FileSink = if (full) throw IllegalArgumentException("no space left") else inner.openWrite(path)
    }

    @Test
    fun aFullPhoneLosesNothingAndIsNotStopped() {
        val disk = MemoryFileSystem()
        val (a, b, c) = twoAway(disk)
        val fs = FullPhone(disk)
        TestVaultsV2.open(fs).use { v ->
            fs.full = true
            v.dropStaleSmartShards(mapOf(text to "m2"))
            assertEquals(setOf(a, b, c), v.smartIndexed(text, "m1"), "whole, until there is space")
            fs.full = false
            v.dropStaleSmartShards(mapOf(text to "m2"))
            assertEquals(setOf(a, b), v.smartIndexed(text, "m1"))
        }
    }

    @Test
    fun aCrashAtAnyStepKeepsWhatCannotBeReadAgain() {
        val before = MemoryFileSystem()
        val (a, b, _) = twoAway(before)
        val counter = CrashingFileSystem(before.copy())
        TestVaultsV2.open(counter).use { it.dropStaleSmartShards(mapOf(text to "m2")) }
        for (step in 1..counter.steps) {
            val disk = before.copy()
            assertFailsWith<SimulatedCrash> { TestVaultsV2.open(CrashingFileSystem(disk, step)).use { it.dropStaleSmartShards(mapOf(text to "m2")) } }
            VaultStoreV2(disk).launchSweep()
            TestVaultsV2.open(disk).use { v ->
                assertTrue(v.found("m2").let { it[a] == "alpha" && it[b] == "beta" }, "step $step")
                assertTidy(disk, v, setOf(a, b))
            }
        }
    }

    @Test
    fun facesOfTheOldModelNeverMatchAPersonByTheirPlace() {
        // §27.9: a person from another phone comes only with faces this app's model has read here; an old model's order of
        // the faces is not the new one's.
        val kind = SmartShard.KIND_FACES
        val data = { seed: Int -> FaceData.encode(listOf(FoundFace(1000, 1000, 9000, 9000, 95, FaceData.normalise(FloatArray(512) { (it * seed % 7) - 3f })))) }
        fun person(name: String, item: ItemV2) = SmartPerson(name, listOf(FaceAnchor(item.id, 0)))
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val (x, y) = List(2) { v.addItem(photo(), source(content(900, it)), null) }
            v.setFacesOn(true)
            v.addSmartEntries(kind, "f1", listOf(SmartEntry(x.id, data(1)), SmartEntry(y.id, data(2))))
            fs.delete(fileOf(y.id))
            v.setSmartPeople(listOf(person("Ann", x)))
            v.dropStaleSmartShards(mapOf(kind to "f2"))
            assertEquals(setOf(x.id, y.id), v.smartIndexed(kind, "f1"), "y's file is not here; x's face is Ann's, so its place is still needed (2026-12-26)")
            v.addOthersPeople(listOf(person("Bo", y)))
            assertEquals(listOf("Ann"), v.smartPeople.map { it.name })
            v.addSmartEntries(kind, "f2", listOf(SmartEntry(y.id, data(2))))
            v.addOthersPeople(listOf(person("Bo", y)))
            assertEquals(listOf("Ann", "Bo"), v.smartPeople.map { it.name })
        }
    }
}
