@file:OptIn(ExperimentalSerializationApi::class)

package com.cairnlabs.core.format.v2

import com.cairnlabs.core.format.ObjectId
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** §27.8 fields 3 and 4, §27.9 fields 4 and 5 (approved by Owner 2026-12-26): what the owner corrects by hand. */
class SmartCorrectionsFormatTest {
    private fun id(n: Int) = ObjectId.of(ByteArray(16) { i -> when (i) { 0 -> n.toByte(); 1 -> (n shr 8).toByte(); else -> 9 } })
    private fun round(s: SmartState) = assertNotNull(SmartWords.decode(SmartWords.encode(s)))

    private val category = SmartCategory("Pets", "dog\ncat", added = listOf(id(1), id(2)), removed = listOf(id(3)))
    private val person = SmartPerson("Anna", listOf(FaceAnchor(id(1), 0)), notFaces = listOf(FaceAnchor(id(2), 1), FaceAnchor(id(2), 0)), also = listOf(id(4), id(3)))
    private val state = SmartState(photoSearchOn = true, categories = listOf(category), categoriesChosen = true, facesOn = true, people = listOf(person))

    @Test
    fun theyRoundTripInTheirOrder() {
        assertEquals(state, round(state))
        val m = ManifestV2(generation = 3, items = emptyList(), smart = state)
        val back = ManifestV2Codec.decode(ManifestV2Codec.encode(m))
        assertEquals(state, back.smart)
        // Someone with only photos added by hand is kept.
        val only = person.copy(anchors = emptyList(), notFaces = emptyList())
        assertEquals(listOf(only), round(SmartState(facesOn = true, people = listOf(only))).people)
    }

    @Test
    fun aManifestWithoutThemIsWrittenAsBefore() {
        // The first two fields of a category and the first three of a person, by hand, as an older app writes them.
        val plain = SmartState(categories = listOf(SmartCategory("A", "b")), people = listOf(SmartPerson("C", listOf(FaceAnchor(id(1), 2)))))
        val anchor = byteArrayOf(0x0A, 16) + id(1).toByteArray() + byteArrayOf(0x10, 2)
        val want = byteArrayOf(0x3A, 6, 0x0A, 1, 'A'.code.toByte(), 0x12, 1, 'b'.code.toByte()) +
            byteArrayOf(0x5A, (3 + 2 + anchor.size).toByte(), 0x0A, 1, 'C'.code.toByte(), 0x12, anchor.size.toByte()) + anchor
        assertContentEquals(want, SmartWords.encode(plain))
    }

    @Serializable
    private class OldCategory(@ProtoNumber(1) val name: String = "", @ProtoNumber(2) val words: String = "")

    @Serializable
    private class OldAnchor(@ProtoNumber(1) val itemId: ByteArray? = null, @ProtoNumber(2) val face: Long = 0)

    @Serializable
    private class OldPerson(@ProtoNumber(1) val name: String = "", @ProtoNumber(2) val anchors: List<OldAnchor> = emptyList(), @ProtoNumber(3) val hidden: Boolean = false)

    @Serializable
    private class OldState(@ProtoNumber(7) val categories: List<OldCategory> = emptyList(), @ProtoNumber(8) val chosen: Boolean = false, @ProtoNumber(11) val people: List<OldPerson> = emptyList())

    @Test
    fun aReaderFromBeforeSkipsThem() {
        val old = ProtoBuf.decodeFromByteArray(OldState.serializer(), SmartWords.encode(state))
        assertEquals("Pets" to "dog\ncat", old.categories.single().let { it.name to it.words })
        assertEquals("Anna" to 1, old.people.single().let { it.name to it.anchors.size })
    }

    @Test
    fun aBadIdIsDroppedAndNeverTheCategoryOrThePerson() {
        val wire = SmartWire.State(
            categories = listOf(SmartWire.Category("Pets", "", listOf(ByteArray(15), id(1).toByteArray(), id(1).toByteArray()), listOf(id(1).toByteArray(), ByteArray(0), id(2).toByteArray()))),
            categoriesChosen = true,
            people = listOf(
                SmartWire.Person(
                    "Anna", listOf(SmartWire.Anchor(id(1).toByteArray(), 0)), false,
                    listOf(SmartWire.Anchor(ByteArray(3), 0), SmartWire.Anchor(id(1).toByteArray(), 0), SmartWire.Anchor(id(1).toByteArray(), 20), SmartWire.Anchor(id(1).toByteArray(), 19)),
                    listOf(ByteArray(17), id(5).toByteArray(), id(5).toByteArray()),
                ),
            ),
        )
        val back = assertNotNull(SmartWire.stateOf(wire, Long.MAX_VALUE, emptySet()))
        assertEquals(SmartCategory("Pets", "", listOf(id(1)), listOf(id(2))), back.categories.single(), "each id once; one in both lists was put in")
        assertEquals(SmartPerson("Anna", listOf(FaceAnchor(id(1), 0)), false, listOf(FaceAnchor(id(1), 19)), listOf(id(5))), back.people.single(), "a face that is hers is not taken out")
    }

    // ---- Fields 5 and 6, the chosen thumbnail (approved by Owner 2026-12-28) ----

    private val chosen = state.copy(categories = listOf(category.copy(thumb = id(2))), people = listOf(person.copy(thumb = id(4))))

    @Test
    fun aThumbnailRoundTripsAndAnOlderReaderSkipsIt() {
        assertEquals(chosen, round(chosen))
        assertEquals(chosen, ManifestV2Codec.decode(ManifestV2Codec.encode(ManifestV2(generation = 3, items = emptyList(), smart = chosen))).smart)
        assertEquals(SmartWords.encode(state).size + 2 * 18, SmartWords.encode(chosen).size, "18 bytes each")
        val old = ProtoBuf.decodeFromByteArray(OldState.serializer(), SmartWords.encode(chosen))
        assertEquals(listOf("Pets") to listOf("Anna"), old.categories.map { it.name } to old.people.map { it.name })
        // The whole field by hand: 5 of a category, 6 of a person, both bytes.
        val bare = SmartWords.encode(SmartState(categories = listOf(SmartCategory("A", thumb = id(1)))))
        assertContentEquals(byteArrayOf(0x3A, 21, 0x0A, 1, 'A'.code.toByte(), 0x2A, 16) + id(1).toByteArray(), bare)
        val someone = SmartWords.encode(SmartState(people = listOf(SmartPerson("A", emptyList(), also = listOf(id(1)), thumb = id(2)))))
        assertContentEquals(byteArrayOf(0x5A, 39, 0x0A, 1, 'A'.code.toByte(), 0x2A, 16) + id(1).toByteArray() + byteArrayOf(0x32, 16) + id(2).toByteArray(), someone)
    }

    @Test
    fun aBadThumbnailIsReadAsNoneAndCostsNothingElse() {
        for (bad in listOf(ByteArray(0), ByteArray(15), ByteArray(17))) {
            val wire = SmartWire.State(
                categories = listOf(SmartWire.Category("Pets", "", listOf(id(1).toByteArray()), thumb = bad)),
                people = listOf(SmartWire.Person("Anna", listOf(SmartWire.Anchor(id(1).toByteArray(), 0)), thumb = bad), SmartWire.Person("Bo", thumb = id(1).toByteArray())),
            )
            val back = assertNotNull(SmartWire.stateOf(wire, Long.MAX_VALUE, emptySet()))
            assertEquals(listOf(SmartCategory("Pets", added = listOf(id(1)))), back.categories)
            assertEquals(listOf(SmartPerson("Anna", listOf(FaceAnchor(id(1), 0)))), back.people, "and a thumbnail alone keeps nobody")
        }
    }

    @Test
    fun anItemThatGoesTakesTheThumbnailWithIt() {
        val only = SmartState(categories = listOf(SmartCategory("Pets", thumb = id(1))))
        assertTrue(only.namesItems, "a category with nothing but a thumbnail is looked at too")
        assertEquals(null, only.namingOnly { it != id(1) }.categories.single().thumb)
        assertEquals(id(1), only.namingOnly { it != id(2) }.categories.single().thumb)
        val anna = SmartPerson("Anna", listOf(FaceAnchor(id(1), 0)), thumb = id(2))
        assertEquals(anna.copy(thumb = null), anna.only { it != id(2) })
        assertEquals(null, anna.only { it != id(1) }, "the thumbnail does not keep her")
    }

    @Test
    fun aBackupCarriesAThumbnailWithItsFeatureOnly() {
        assertEquals(chosen, chosen.textForBackup())
        val off = assertNotNull(chosen.copy(photoSearchOn = false, facesOn = false).textForBackup())
        assertEquals(null, off.categories.single().thumb)
        assertTrue(off.people.isEmpty())
        assertEquals(id(2), assertNotNull(chosen.copy(facesOn = false).textForBackup()).categories.single().thumb)
    }

    @Test
    fun atMostFiveHundredInEachListAndNothingElseIsLost() {
        val ids = (1..620).map(::id)
        val back = round(
            SmartState(
                categories = listOf(SmartCategory("Pets", "", ids, ids.map { ObjectId.of(it.toByteArray().also { b -> b[5] = 1 }) })),
                categoriesChosen = true,
                people = listOf(SmartPerson("Anna", listOf(FaceAnchor(id(700), 0)), notFaces = ids.map { FaceAnchor(it, 1) }, also = ids)),
            ),
        )
        assertEquals(500, SmartCorrections.MAX)
        assertEquals(ids.take(500), back.categories.single().added)
        assertEquals(500, back.categories.single().removed.size)
        assertEquals(500, back.people.single().notFaces.size)
        assertEquals(ids.take(500), back.people.single().also)
    }

    @Test
    fun aBackupCarriesThemWithTheirFeatureOnly() {
        assertEquals(state, state.textForBackup())
        val off = assertNotNull(state.copy(photoSearchOn = false, facesOn = false).textForBackup())
        assertEquals(listOf(SmartCategory("Pets", "dog\ncat")), off.categories, "the categories go as before, what was corrected in them does not")
        assertTrue(off.people.isEmpty())
    }
}
