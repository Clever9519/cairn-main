package com.cairnlabs.core.smart.face

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.FaceAnchor
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.ManifestV2Codec
import com.cairnlabs.core.format.v2.SmartPeople
import com.cairnlabs.core.format.v2.SmartPerson
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.format.v2.SmartState
import com.cairnlabs.core.format.v2.SmartWords
import com.cairnlabs.core.format.v2.carriesSmart
import com.cairnlabs.core.format.v2.textForBackup
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * §27.2.5, §27.9 and §27.1 fields 10 and 11's test vectors (`testvectors/smart-faces/`): a photo's faces as a shard keeps
 * them, and the plain Manifest a backup of an area with face grouping on carries, with two people. Run with
 * `VAULT_REGENERATE_VECTORS=1` to write them. Also every reader limit.
 */
class FaceDataVectorTest {
    @kotlin.test.BeforeTest
    fun setUp() = com.cairnlabs.core.crypto.VaultCrypto.initialize()

    private val dir = File(File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")), "smart-faces")

    private fun unit(f: (Int) -> Float) = FaceData.normalise(FloatArray(FaceData.DIM) { f(it) })

    /** Given smaller first: the writer puts the larger first. */
    private fun faces() = listOf(
        FoundFace(40000, 5000, 8000, 9000, 91, unit { cos(it * 0.37f) }),
        FoundFace(1000, 2000, 30000, 36000, 97, unit { sin(it * 0.1f) }),
    )

    private fun id(b: Int) = ObjectId.of(ByteArray(16) { (b * 16 + it).toByte() })

    private fun manifest() = ManifestV2(
        generation = 7,
        items = listOf(ItemV2(id(1), id(2), ItemV2.MEDIA_PHOTO, "image/jpeg", 2_400_000, 1_766_000_000_000, 1_766_000_100_000, width = 4000, height = 3000)),
        smart = SmartState(
            shards = listOf(SmartShard(id(3), id(4), SmartShard.KIND_FACES, FACE_MODEL_ID, 0, 1)),
            facesOn = true,
            people = listOf(SmartPerson("Grace", listOf(FaceAnchor(id(1), 0))), SmartPerson("", listOf(FaceAnchor(id(1), 1)), hidden = true)),
        ),
    )

    @Test
    fun faceDataMatchesTheVector() {
        val file = File(dir, "face-data.bin")
        val made = FaceData.encode(faces())
        if (System.getenv("VAULT_REGENERATE_VECTORS") == "1") file.writeBytes(made)
        assertContentEquals(file.readBytes(), made)
        assertEquals(2 + 2 * FaceData.FACE_BYTES, made.size)
        val back = FaceData.decode(file.readBytes())
        assertEquals(listOf(97, 91), back.map { it.score }, "largest first")
        assertEquals(listOf(1000, 2000, 30000, 36000), back[0].let { listOf(it.x, it.y, it.w, it.h) })
        val want = faces()[1].vector
        assertTrue(FaceData.dot(back[0].vector, want) > 0.9999f, "8-bit numbers keep the vector")
        assertTrue(abs(FaceData.dot(back[0].vector, back[0].vector) - 1f) < 1e-5f)
    }

    @Test
    fun manifestMatchesTheVector() {
        val file = File(dir, "manifest-faces-on.bin")
        val made = ManifestV2Codec.encode(manifest())
        if (System.getenv("VAULT_REGENERATE_VECTORS") == "1") file.writeBytes(made)
        assertContentEquals(file.readBytes(), made)
        assertEquals(9, file.readBytes()[1].toInt(), "schema_version 9")
        val back = ManifestV2Codec.decode(file.readBytes()).smart!!
        assertTrue(back.facesOn)
        assertEquals(manifest().smart!!.people, back.people)
        assertEquals(listOf(SmartShard.KIND_FACES), back.shards.map { it.kind })
    }

    @Test
    fun theFaceReaderKeepsOnlyWholeData() {
        val good = FaceData.encode(faces())
        assertTrue(FaceData.decode(ByteArray(0)).isEmpty(), "empty: looked, no face")
        assertEquals(0, FaceData.encode(emptyList()).size)
        assertTrue(FaceData.decode(good.copyOf().also { it[0] = 2 }).isEmpty(), "another version")
        assertTrue(FaceData.decode(good.copyOf(good.size - 1)).isEmpty(), "a length that does not match")
        assertTrue(FaceData.decode(good.copyOf().also { it[1] = 21 }).isEmpty(), "over 20")
        // A box leaving the picture, or a score over 100, drops that face only.
        val bad = good.copyOf()
        bad[2] = 0xFF.toByte(); bad[3] = 0xFF.toByte()
        assertEquals(listOf(91), FaceData.decode(bad).map { it.score })
        val loud = good.copyOf().also { it[2 + 8] = 101 }
        assertEquals(listOf(91), FaceData.decode(loud).map { it.score })
        // The writer keeps the 20 largest.
        val many = (1..25).map { FoundFace(0, 0, it * 100, it * 100, 95, unit { k -> (k % 7).toFloat() }) }
        val kept = FaceData.decode(FaceData.encode(many))
        assertEquals(20, kept.size)
        assertEquals(2500, kept.first().w)
        assertEquals(600, kept.last().w)
    }

    @Test
    fun theReaderDropsPeopleThatBreakALimit() {
        val a = FaceAnchor(id(1), 0)
        fun round(people: List<SmartPerson>) = assertNotNull(SmartWords.decode(SmartWords.encode(SmartState(facesOn = true, people = people)))).people
        assertEquals(listOf("Ok"), round(listOf(SmartPerson("Ok", listOf(a)), SmartPerson("x".repeat(41), listOf(a)))).map { it.name }, "a name over 40")
        assertEquals(emptyList(), round(listOf(SmartPerson("Many", (0..20).map { FaceAnchor(id(it % 15 + 1), it % 20) }))), "over 20 faces")
        assertEquals(emptyList(), round(listOf(SmartPerson("", listOf(a)))), "neither named nor hidden")
        assertEquals(listOf(""), round(listOf(SmartPerson("", listOf(a), hidden = true))).map { it.name }, "hidden with no name")
        assertEquals(emptyList(), round(listOf(SmartPerson("Gone", listOf(FaceAnchor(id(1), 20))))), "a face past 20, so no face left")
        assertEquals(SmartPeople.MAX, round((1..250).map { SmartPerson("P$it", listOf(FaceAnchor(id(1), it % 20))) }).size, "at most 200")
    }

    @Test
    fun theSwitchTheFacesAndThePeopleGoInEveryBackupAndDriveRecord() {
        val m = manifest().smart!!
        val kept = assertNotNull(m.textForBackup())
        assertTrue(kept.facesOn && kept.shards.single().kind == SmartShard.KIND_FACES && kept.people.size == 2)
        assertTrue(kept.carriesSmart)
        assertTrue(SmartShard.KIND_FACES in SmartShard.CARRIED)
        val back = assertNotNull(SmartWords.decode(SmartWords.encode(kept)))
        assertTrue(back.facesOn)
        assertEquals(kept.shards, back.shards)
        assertEquals(kept.people, back.people)
        // Off: neither the faces nor the names are carried.
        val off = m.copy(facesOn = false).textForBackup()
        assertTrue(off == null || (off.shards.isEmpty() && off.people.isEmpty()))
    }
}
