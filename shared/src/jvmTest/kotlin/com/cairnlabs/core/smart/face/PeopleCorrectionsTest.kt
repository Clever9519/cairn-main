package com.cairnlabs.core.smart.face

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.FaceAnchor
import com.cairnlabs.core.format.v2.SmartPeople
import com.cairnlabs.core.format.v2.SmartPerson
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Who is in a photo once the owner has corrected it (§27.9; docs/SMART_CORRECTIONS_SPEC.md, Owner 2026-12-26). */
class PeopleCorrectionsTest {
    @kotlin.test.BeforeTest
    fun setUp() = com.cairnlabs.core.crypto.VaultCrypto.initialize()

    private fun id(n: Int) = ObjectId.of(ByteArray(16) { i -> when (i) { 0 -> n.toByte(); 1 -> (n shr 8).toByte(); else -> 3 } })
    private val random = Random(5)
    private val centres = List(3) { FaceData.normalise(FloatArray(FaceData.DIM) { random.nextFloat() * 2 - 1 }) }

    /** A face near [person]'s, alone in photo [photo]. */
    private fun face(person: Int, photo: Int, score: Int = 95) =
        FaceRef(id(photo), 0, 0, 0, 9000, 9000, score, FaceData.normalise(FloatArray(FaceData.DIM) { centres[person][it] + (random.nextFloat() * 2 - 1) * 0.05f }))

    /** Photos 0 to 7 look like one person to the app. */
    private val eight = (0..7).map { face(0, it) }
    private fun resolve(people: List<SmartPerson>, faces: List<FaceRef> = eight, weak: List<FaceRef> = emptyList(), isShown: (ObjectId) -> Boolean = { true }) =
        PeopleNames.resolve(FaceGrouping.group(faces), people, weak, isShown = isShown)
    private fun List<PersonShown>.named(name: String) = first { it.name == name }
    private fun PersonShown.numbers() = photos.map { p -> (0..999).first { id(it) == p } }.toSet()

    private val anna = PeopleNames.withName(emptyList(), resolve(emptyList()).single(), "Anna")!!

    @Test
    fun aFaceTakenOutIsNeverPutBackWithThatPerson() {
        val out = assertNotNull(PeopleCorrections.takeOut(anna, resolve(anna).single(), setOf(id(1), id(2))))
        assertEquals(setOf(0, 3, 4, 5, 6, 7), resolve(out).named("Anna").numbers())
        // The two together are somebody not named yet; one alone is nobody.
        assertEquals(setOf(1, 2), resolve(out).single { it.name == null }.numbers())
        val one = PeopleCorrections.takeOut(anna, resolve(anna).single(), setOf(id(1)))!!
        assertEquals(listOf<String?>("Anna"), resolve(one).map { it.name })
        // Also once more photos of her came, in another order.
        val more = (eight + (20..30).map { face(0, it) }).shuffled(random)
        assertFalse(resolve(out, more).named("Anna").numbers().any { it == 1 || it == 2 })
    }

    @Test
    fun theOnesTakenOutCanBeNamedAndGrow() {
        val out = PeopleCorrections.takeOut(anna, resolve(anna).single(), (0..2).map(::id).toSet())!!
        val both = assertNotNull(PeopleNames.withName(out, resolve(out).single { it.name == null }, "Bella"))
        val shown = resolve(both)
        assertEquals(setOf(0, 1, 2), shown.named("Bella").numbers())
        assertEquals(setOf(3, 4, 5, 6, 7), shown.named("Anna").numbers())
        // A new photo in the group is the one with more faces': Bella's three were taken out of Anna, so they say nothing.
        assertEquals(setOf(3, 4, 5, 6, 7, 40), resolve(both, eight + face(0, 40)).named("Anna").numbers())
        // The names joined again: she has every photo, and nothing of hers is taken out.
        val joined = PeopleNames.withName(both, shown.named("Bella"), "anna")!!
        assertEquals(emptyList(), joined.single().notFaces)
        assertEquals((0..7).toSet(), resolve(joined).single().numbers())
    }

    @Test
    fun namingTheTakenOutOnesWithTheOldNamePutsThemBack() {
        val out = PeopleCorrections.takeOut(anna, resolve(anna).single(), setOf(id(1), id(2)))!!
        val back = PeopleNames.withName(out, resolve(out).single { it.name == null }, "Anna")!!
        assertEquals(emptyList(), back.single().notFaces)
        assertEquals((0..7).toSet(), resolve(back).single().numbers())
    }

    @Test
    fun whoIsThisMovesOnlyThatFace() {
        val bella = anna + SmartPerson("Bella", listOf(face(1, 50).anchor))
        val all = eight + (50..52).map { face(1, it) }
        val who = PeopleNames.facesIn(listOf(eight[3]), resolve(bella, all)).single()
        assertEquals("Anna", who.person?.name)
        val moved = assertNotNull(PeopleCorrections.nameFace(bella, who, " bella "))
        assertEquals(listOf("Anna", "Bella"), moved.map { it.name })
        assertEquals(setOf(3, 50, 51, 52), resolve(moved, all).named("Bella").numbers())
        assertEquals(setOf(0, 1, 2, 4, 5, 6, 7), resolve(moved, all).named("Anna").numbers())
        // And back, which clears it.
        val back = PeopleCorrections.nameFace(moved, PeopleNames.facesIn(listOf(eight[3]), resolve(moved, all)).single(), "Anna")!!
        assertEquals((0..7).toSet(), resolve(back, all).named("Anna").numbers())
        assertTrue(eight[3].anchor !in back.first { it.name == "Anna" }.notFaces)
        // The same answer again changes nothing.
        assertSame(back, PeopleCorrections.nameFace(back, PeopleNames.facesIn(listOf(eight[3]), resolve(back, all)).single(), "Anna"))
        // Only two of a group were anchors: one moved to another person leaves the rest where it was, also when that is even.
        val two = listOf(SmartPerson("Bella", listOf(face(1, 50).anchor)), SmartPerson("Anna", listOf(eight[0].anchor, eight[1].anchor)))
        val even = PeopleCorrections.nameFace(two, FaceInPhoto(eight[1], resolve(two, all).named("Anna")), "Bella")!!
        assertEquals(setOf(0, 2, 3, 4, 5, 6, 7), resolve(even, all).named("Anna").numbers())
    }

    @Test
    fun aFaceOfAGroupNobodyNamedNamesTheGroupAndAWeakFaceIsShown() {
        val named = PeopleCorrections.nameFace(emptyList(), FaceInPhoto(eight[5], resolve(emptyList()).single()), "Cy")!!
        assertEquals(eight[5].anchor, named.single().anchors.first())
        assertEquals((0..7).toSet(), resolve(named).single().numbers())
        // Too weak to be grouped, but the owner says who it is.
        val weak = face(2, 60, score = 82)
        val with = PeopleCorrections.nameFace(named, FaceInPhoto(weak, null), "Dee")!!
        assertEquals(setOf(60), resolve(with, weak = listOf(weak)).named("Dee").numbers())
        val index = FaceIndex()
        index.load((eight + weak).associate { it.itemId to FaceData.encode(listOf(FoundFace(it.x, it.y, it.w, it.h, it.score, it.vector.copyOf()))) })
        assertEquals(setOf(60), index.people(with, fresh = true).named("Dee").numbers())
        assertEquals(listOf(82), index.facesOf(id(60)).map { it.score })
        index.wipe()
        assertTrue(index.facesOf(id(60)).isEmpty())
    }

    @Test
    fun aPhotoAddedWholeIsTheirsAndIsFoundByTheirNameWhileItIsShown() {
        val with = PeopleCorrections.addPhotos(anna, resolve(anna).single(), setOf(id(90), id(91)))!!
        val shown = resolve(with) { it != id(91) }.single()
        assertEquals((0..7).toSet() + 90, shown.numbers(), "91 is in Recently deleted")
        val words = PeopleWords()
        words.load(listOf(shown))
        assertTrue(words.has(id(90), "anna".encodeToByteArray()))
        assertFalse(words.has(id(91), "anna".encodeToByteArray()))
        // Somebody with nothing else has no face to show.
        val only = resolve(listOf(SmartPerson("Eve", emptyList(), also = listOf(id(95))))).named("Eve")
        assertNull(only.cover)
        assertEquals(setOf(95), only.numbers())
    }

    @Test
    fun aFaceThatHasToMakeRoomKeepsItsPhoto() {
        // Twenty faces mark her; the app does not group the next ones with her, so each is hers by the owner's word alone.
        var people = listOf(SmartPerson("Anna", (100 until 120).map { FaceAnchor(id(it), 0) }))
        for (n in 0 until 25) people = PeopleCorrections.nameFace(people, FaceInPhoto(face(1, 200 + n), null), "Anna")!!
        val p = people.single()
        assertEquals(SmartPeople.MAX_ANCHORS, p.anchors.size)
        assertEquals(FaceAnchor(id(224), 0), p.anchors.first())
        assertEquals(((100 until 120) + (200 until 225)).map(::id).toSet(), p.anchors.map { it.itemId }.toSet() + p.also)
    }

    @Test
    fun aPersonThePageShowedBeforeAChangeIsStillFound() {
        val page = resolve(anna).single()
        val renamed = listOf(anna.single().copy(name = "Ann"))
        assertSame(renamed.single(), PeopleCorrections.find(renamed, page.person), "by a face of hers")
        assertEquals(listOf("Ann"), PeopleCorrections.takeOut(renamed, page, setOf(id(0)))!!.map { it.name })
        // Renaming and hiding from an older page keep what was corrected meanwhile.
        val corrected = PeopleCorrections.takeOut(anna, page, setOf(id(0)))!!
        assertEquals(listOf(eight[0].anchor), PeopleNames.withHidden(corrected, resolve(corrected).named("Anna"), true)!!.single().notFaces)
        assertEquals(listOf(eight[0].anchor), PeopleNames.withName(corrected, resolve(corrected).named("Anna"), "Ann")!!.single().notFaces)
        assertNull(PeopleCorrections.find(emptyList(), page.person))
        // Two joined keep what was corrected in both.
        val a = SmartPerson("A", listOf(FaceAnchor(id(300), 0)), notFaces = listOf(FaceAnchor(id(301), 0)), also = listOf(id(302)))
        val b = SmartPerson("B", listOf(FaceAnchor(id(310), 0)), notFaces = listOf(FaceAnchor(id(311), 0), FaceAnchor(id(300), 0)), also = listOf(id(312)))
        val joined = PeopleNames.withName(listOf(a, b), PersonShown(emptyList(), a), "B")!!.single()
        assertEquals(setOf(301, 311).map { FaceAnchor(id(it), 0) }.toSet(), joined.notFaces.toSet())
        assertEquals(setOf(id(302), id(312)), joined.also.toSet())
    }

    /** Phone check 2026-12-28: "New name" for a chosen photo left the person with a blank picture everywhere. */
    @Test
    fun someoneAddedByHandHasAPicture() {
        val alone = face(1, 20, score = 60)
        val two = listOf(face(1, 21), FaceRef(id(21), 1, 0, 0, 9000, 9000, 95, centres[2]))
        fun shown(also: List<Int>, others: List<SmartPerson> = emptyList(), not: List<FaceAnchor> = emptyList(), isShown: (ObjectId) -> Boolean = { true }) =
            PeopleNames.resolve(emptyList(), listOf(SmartPerson("Maya", emptyList(), notFaces = not, also = also.map(::id))) + others, facesOf = { ids -> (two + alone).filter { it.itemId in ids } }, isShown = isShown)
                .single { it.name == "Maya" }
        // The only face of a photo, a weak one too; it is a picture, not a face of theirs.
        val one = shown(listOf(21, 20))
        assertSame(alone, one.picture)
        assertNull(one.cover)
        assertTrue(one.faces.isEmpty())
        // Two faces, or none: nobody can say which, so the photo itself.
        for (photo in listOf(21, 22)) shown(listOf(photo)).picture!!.let {
            assertTrue(it.isWhole)
            assertEquals(id(photo), it.itemId)
        }
        // Never a face that is someone else's, one the owner said is not theirs, or one of a photo that is gone.
        assertTrue(shown(listOf(20), others = listOf(SmartPerson("Leo", listOf(alone.anchor)))).picture!!.isWhole)
        assertTrue(shown(listOf(20), not = listOf(alone.anchor)).picture!!.isWhole)
        assertEquals(id(22), shown(listOf(20, 22), isShown = { it != id(20) }).picture!!.itemId)
        // Also when it is another's by grouping alone, and she is hidden.
        val anna = SmartPerson("Anna", listOf(eight[0].anchor), hidden = true)
        val both = PeopleNames.resolve(listOf(eight), listOf(SmartPerson("Maya", emptyList(), also = listOf(id(5))), anna), facesOf = { ids -> eight.filter { it.itemId in ids } })
        assertTrue(both.single { it.name == "Maya" }.picture!!.isWhole)
        // A face of their own comes first.
        assertSame(eight[0], PersonShown(eight, null, listOf(id(20)), alone).picture)
    }

    /** "Choose thumbnail" (Owner 2026-12-28). */
    @Test
    fun theChosenPhotoIsDrawnByTheirFaceInItElseItsMiddle() {
        val alone = face(1, 20, score = 60)
        val two = listOf(face(1, 21), FaceRef(id(21), 1, 0, 0, 9000, 9000, 95, centres[2]))
        fun shown(thumb: Int?, others: List<SmartPerson> = emptyList(), isShown: (ObjectId) -> Boolean = { true }) = PeopleNames.resolve(
            listOf(eight), listOf(anna.single().copy(also = listOf(id(20), id(21), id(22)), thumb = thumb?.let(::id))) + others,
            facesOf = { ids -> (eight + alone + two).filter { it.itemId in ids } }, isShown = isShown,
        ).single { it.name == "Anna" }
        val best = shown(null).cover
        assertSame(best, shown(null).picture)
        assertSame(eight[5], shown(5).picture, "her face in it")
        assertSame(best, shown(5).cover, "the best face stays, for the key of someone's card")
        assertSame(alone, shown(20).picture, "added by hand, with one face that is nobody's")
        for (n in listOf(21, 22)) assertTrue(shown(n).picture!!.let { it.isWhole && it.itemId == id(n) }, "several faces, or none as in a video")
        assertTrue(shown(20, others = listOf(SmartPerson("Leo", listOf(alone.anchor)))).picture!!.isWhole, "someone else's face is never hers")
        // Not hers, or not shown now: the automatic one, without a commit; it is back with the photo.
        assertSame(best, shown(90).picture)
        assertSame(best, shown(5, isShown = { it != id(5) }).picture)
        assertSame(best, shown(22, isShown = { it != id(22) }).picture)
        // Gone from the grid before the people are worked out again.
        assertSame(best, shown(20).only { it != id(20) }.picture)
        assertSame(alone, shown(20).only { it != id(5) }.picture)
        // Someone with nothing but items added by hand.
        val maya = SmartPerson("Maya", emptyList(), also = listOf(id(22), id(20)), thumb = id(22))
        fun hers(p: SmartPerson) = PeopleNames.resolve(emptyList(), listOf(p), facesOf = { ids -> listOf(alone).filter { it.itemId in ids } }).single().picture!!
        assertEquals(true to id(22), hers(maya).let { it.isWhole to it.itemId })
        assertSame(alone, hers(maya.copy(thumb = null)))
        assertSame(alone, hers(maya.copy(thumb = id(20))))
    }
}
