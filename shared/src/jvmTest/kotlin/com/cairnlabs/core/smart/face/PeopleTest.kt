package com.cairnlabs.core.smart.face

import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.FaceAnchor
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartPeople
import com.cairnlabs.core.format.v2.SmartPerson
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Grouping faces into people, names on groups, and search by name (§27.9, faces 2026-12-25). */
class PeopleTest {
    private fun id(n: Int) = ObjectId.of(ByteArray(16) { i -> when (i) { 0 -> n.toByte(); 1 -> (n shr 8).toByte(); else -> (i * 7).toByte() } })

    private fun ref(item: Int, index: Int, v: FloatArray, score: Int = 95, size: Int = 10_000) =
        FaceRef(id(item), index, 0, 0, size, size, score, v)

    /** [people] people, [each] photos of each: a random direction per person plus noise, as real faces cluster. */
    private fun synthetic(people: Int, each: Int, noise: Float, seed: Int = 7): List<FaceRef> {
        val r = Random(seed)
        val centres = List(people) { FaceData.normalise(FloatArray(FaceData.DIM) { r.nextFloat() * 2 - 1 }) }
        return (0 until people).flatMap { p ->
            (0 until each).map { k ->
                val v = FaceData.normalise(FloatArray(FaceData.DIM) { centres[p][it] + (r.nextFloat() * 2 - 1) * noise })
                ref(p * 100 + k, 0, v)
            }
        }
    }

    @kotlin.test.BeforeTest
    @AfterTest
    fun clearSearch() {
        com.cairnlabs.core.crypto.VaultCrypto.initialize()
        ItemSearch.otherWords = emptyList()
        ItemSearch.meaning = null
        ItemSearch.noteText = null
        ItemSearch.pictureWords = null
    }

    @Test
    fun syntheticPeopleGroupApartAndSinglesAreNotShown() {
        // Noise 0.06 per number keeps one person's photos at about 0.6 to 0.7 cosine, people near 0.
        val faces = synthetic(people = 5, each = 6, noise = 0.06f) + ref(999, 0, FaceData.normalise(FloatArray(FaceData.DIM) { if (it == 3) 1f else 0f }))
        val groups = FaceGrouping.group(faces)
        val shown = PeopleNames.resolve(groups, emptyList())
        assertEquals(5, shown.size, "five people; the stranger alone is not a group")
        for (p in shown) assertEquals(6, p.faces.size)
        // Each group is one person's: photos 100 × p + k.
        val byPerson = shown.map { s -> s.faces.map { f -> faces.indexOf(f) / 6 }.toSet() }
        assertTrue(byPerson.all { it.size == 1 } && byPerson.flatten().toSet().size == 5)
    }

    @Test
    fun lowScoresAndTooDifferentFacesStayOut() {
        val v = FaceData.normalise(FloatArray(FaceData.DIM) { 1f })
        val w = FaceData.normalise(FloatArray(FaceData.DIM) { if (it % 2 == 0) 1f else -1f })
        val groups = FaceGrouping.group(listOf(ref(1, 0, v), ref(2, 0, v.copyOf(), score = 89), ref(3, 0, w)))
        assertEquals(2, groups.size, "the 0.89 face is not grouped")
        assertTrue(groups.all { it.size == 1 })
        assertTrue(PeopleNames.resolve(groups, emptyList()).isEmpty())
    }

    /** `real-faces.bin`: §27.2.5 data for twelve test pictures, made with the real models by a script outside the repo. */
    private fun realFaces(): List<List<FoundFace>> {
        val dir = File(File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")), "smart-faces")
        val b = ByteBuffer.wrap(File(dir, "real-faces.bin").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        return List(b.int) { ByteArray(b.int).also { b.get(it) }.let(FaceData::decode) }
    }

    @Test
    fun realFacesGroupAsThePeopleTheyAre() {
        val pictures = realFaces()
        // Grace Hopper in eight edits, the astronaut and her mirror, one man, three pedestrians.
        assertEquals(listOf(1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 3), pictures.map { it.size })
        val faces = pictures.flatMapIndexed { n, list -> list.mapIndexed { i, f -> FaceRef(id(n), i, f.x, f.y, f.w, f.h, f.score, f.vector) } }
        val shown = PeopleNames.resolve(FaceGrouping.group(faces), emptyList())
        assertEquals(listOf((0..7).map(::id).toSet(), setOf(id(8), id(9))), shown.map { it.photos })
        // Different people stay far below the threshold; the same face in edits far above it.
        val grace = faces.take(8)
        val others = faces.drop(8)
        assertTrue(grace.all { a -> grace.all { b -> FaceData.dot(a.vector, b.vector) > 0.85f } })
        assertTrue(grace.all { a -> others.all { b -> FaceData.dot(a.vector, b.vector) < 0.3f } })
    }

    @Test
    fun namesFollowTheirFacesAndJoinGroups() {
        val faces = synthetic(people = 3, each = 4, noise = 0.06f)
        val groups = FaceGrouping.group(faces)
        val first = PeopleNames.resolve(groups, emptyList())
        assertEquals(3, first.size)
        val a = first[0]
        val people = assertNotNull(PeopleNames.withName(emptyList(), a, "  Mum  "))
        assertEquals("Mum", people.single().name)
        assertEquals(a.faces.size, people.single().anchors.size)
        // Grouped again, the group holding Mum's faces is Mum, and shows first.
        val named = PeopleNames.resolve(FaceGrouping.group(faces.shuffled(Random(3))), people)
        assertEquals("Mum", named.first().name)
        assertEquals(a.photos, named.first().photos)
        // Renaming keeps one person.
        val renamed = assertNotNull(PeopleNames.withName(people, named.first(), "Amma"))
        assertEquals(listOf("Amma"), renamed.map { it.name })
        // Giving another group the same name joins them under it.
        val b = named.first { it.name == null }
        val joined = assertNotNull(PeopleNames.withName(renamed, b, "amma"))
        assertEquals(1, joined.size)
        val both = PeopleNames.resolve(groups, joined).first()
        assertEquals("amma", both.name)
        assertEquals(a.photos + b.photos, both.photos)
        assertNull(PeopleNames.withName(joined, b, "   "), "no empty name")
    }

    @Test
    fun aGroupWithFacesOfTwoPeopleTakesTheOneWithMore() {
        val faces = synthetic(people = 1, each = 5, noise = 0.05f)
        val groups = FaceGrouping.group(faces)
        val people = listOf(
            SmartPerson("Few", listOf(faces[0].anchor)),
            SmartPerson("Most", listOf(faces[1].anchor, faces[2].anchor)),
        )
        // Since 2026-12-26 (corrections by hand) a face the owner gave to someone stays theirs in any group.
        assertEquals(listOf("Most" to 4, "Few" to 1), PeopleNames.resolve(groups, people).map { it.name to it.faces.size })
    }

    @Test
    fun hidingAndShowingAgain() {
        val faces = synthetic(people = 2, each = 3, noise = 0.05f)
        val shown = PeopleNames.resolve(FaceGrouping.group(faces), emptyList())
        val hid = assertNotNull(PeopleNames.withHidden(emptyList(), shown[0], hidden = true))
        assertEquals(listOf(""), hid.map { it.name })
        val after = PeopleNames.resolve(FaceGrouping.group(faces), hid)
        assertEquals(1, after.count { it.hidden })
        assertEquals(emptyList(), PeopleNames.withHidden(hid, after.first { it.hidden }, hidden = false), "an unnamed person shown again is forgotten")
        val named = PeopleNames.withName(emptyList(), shown[1], "Ben")!!
        val hiddenBen = PeopleNames.withHidden(named, PeopleNames.resolve(FaceGrouping.group(faces), named).first { it.name == "Ben" }, true)!!
        assertTrue(hiddenBen.single().hidden && hiddenBen.single().name == "Ben")
    }

    @Test
    fun atMostTwoHundredPeople() {
        val full = (1..SmartPeople.MAX).map { SmartPerson("P$it", listOf(FaceAnchor(id(1000 + it), 0))) }
        val one = PeopleNames.resolve(FaceGrouping.group(synthetic(1, 3, 0.05f, seed = 11)), full).single()
        assertNull(PeopleNames.withName(full, one, "New"))
        assertNull(PeopleNames.withHidden(full, one, true))
        assertNotNull(PeopleNames.withName(full, one, "p1"), "joining an existing name still works")
    }

    @Test
    fun aNameFindsTheirPhotosInSearch() {
        val faces = synthetic(people = 2, each = 3, noise = 0.05f)
        val shown = PeopleNames.resolve(FaceGrouping.group(faces), emptyList())
        val people = PeopleNames.withName(emptyList(), shown[0], "Aunt Mary")!!
        val words = PeopleWords()
        words.load(PeopleNames.resolve(FaceGrouping.group(faces), people))
        ItemSearch.otherWords = listOf(words)
        fun photo(id: ObjectId) = ItemV2(id, id(500), ItemV2.MEDIA_PHOTO, "image/jpeg", 1, 1, 1)
        val hers = shown[0].photos.map(::photo)
        val others = shown[1].photos.map(::photo)
        assertTrue(hers.all { ItemSearch.matches(it, ItemSearch.terms("mary")) })
        assertTrue(hers.all { ItemSearch.matches(it, ItemSearch.terms("Aunt Mary")) })
        assertTrue(others.none { ItemSearch.matches(it, ItemSearch.terms("mary")) })
        // Hidden people are not found by name.
        val hidden = PeopleNames.withHidden(people, PeopleNames.resolve(FaceGrouping.group(faces), people).first { it.name != null }, true)!!
        words.load(PeopleNames.resolve(FaceGrouping.group(faces), hidden))
        assertFalse(hers.any { ItemSearch.matches(it, ItemSearch.terms("mary")) })
        words.wipe()
        assertTrue(words.isEmpty)
    }

    private fun entries(list: List<FaceRef>) =
        list.associate { it.itemId to FaceData.encode(listOf(FoundFace(it.x, it.y, it.w, it.h, it.score, it.vector.copyOf()))) }

    @Test
    fun theIndexGroupsAgainOnlyWhenFreshAndFacesChanged() {
        // Review fix 2026-12-25: not every 100 faces while reading; only when the People page opens or reading ends.
        val index = FaceIndex()
        val faces = synthetic(people = 2, each = 3, noise = 0.05f)
        index.load(entries(faces.take(3)))
        assertEquals(1, index.people(emptyList(), fresh = false).size, "none grouped yet: grouped once")
        index.load(entries(faces))
        assertEquals(1, index.people(emptyList(), fresh = false).size, "while reading: the last groups stay")
        assertEquals(2, index.people(emptyList(), fresh = true).size, "fresh: grouped again")
        index.wipe()
        assertEquals(0, index.count)
        assertTrue(index.people(emptyList(), fresh = true).isEmpty())
    }

    /** Another feature's results were saved: the same faces are read again, and nobody is grouped again for it. */
    @Test
    fun theSameFacesAgainChangeNothing() {
        val index = FaceIndex()
        val faces = synthetic(people = 2, each = 3, noise = 0.05f)
        index.load(entries(emptyList()))
        assertTrue(index.people(emptyList(), fresh = false).isEmpty())
        index.load(entries(faces))
        val first = index.people(emptyList(), fresh = false)
        assertEquals(2, first.size, "none to group before, so they are grouped now")
        index.load(entries(faces))
        val again = index.people(emptyList(), fresh = true)
        assertTrue(first.zip(again).all { (a, b) -> a.faces.zip(b.faces).all { (x, y) -> x === y } }, "the same groups")
        assertTrue(again.all { p -> p.faces.all { f -> f.vector.any { it != 0f } } })
    }

    /** Photos deleted since the faces were loaded: not counted, no cover of theirs, and a group left too small goes. */
    @Test
    fun deletedPhotosLeaveTheGroupsAtOnce() {
        val index = FaceIndex()
        val faces = synthetic(people = 2, each = 3, noise = 0.05f)
        index.load(entries(faces))
        val all = index.people(emptyList(), fresh = true)
        assertEquals(listOf(3, 3), all.map { it.photos.size })
        val gone = all[0].cover!!.itemId
        val left = index.people(emptyList(), fresh = false) { it != gone }
        assertEquals(listOf(3, 2), left.map { it.photos.size })
        assertTrue(left.none { p -> p.cover!!.itemId == gone || p.faces.any { it.itemId == gone } })
        val two = all[0].photos.take(2).toSet()
        assertEquals(1, index.people(emptyList(), fresh = false) { it !in two }.size, "one face alone is no one")
        // Named, the same single face stays theirs, and an anchor that grouping left out goes with its photo.
        val named = PeopleNames.withName(emptyList(), all[0], "Mum")!!
        assertEquals(1, index.people(named, fresh = false) { it !in two }.first { it.name == "Mum" }.photos.size)
        val weak = ref(700, 0, faces[0].vector.copyOf(), score = 40)
        index.load(entries(faces + weak))
        val kept = listOf(SmartPerson("Ann", listOf(weak.anchor)))
        assertEquals(setOf(weak.itemId), index.people(kept, fresh = true).first { it.name == "Ann" }.photos)
        assertTrue(index.people(kept, fresh = false) { it != weak.itemId }.none { it.name == "Ann" })
        assertEquals(all.map { it.photos }.toSet(), index.people(emptyList(), fresh = false).map { it.photos }.toSet(), "back from Recently deleted")
    }

    @Test
    fun theLockNeverWaitsForGroupingAndNothingItMadeIsKept() {
        val inside = java.util.concurrent.CountDownLatch(1)
        val goOn = java.util.concurrent.CountDownLatch(1)
        var sawCancel = false
        var seen: List<FaceRef> = emptyList()
        val index = FaceIndex { faces, cancelled ->
            seen = faces
            inside.countDown()
            goOn.await()
            sawCancel = cancelled()
            FaceGrouping.groupUnless(faces, cancelled = cancelled)
        }
        index.load(entries(synthetic(people = 2, each = 3, noise = 0.05f)))
        var result: List<PersonShown>? = null
        val worker = Thread { result = index.people(emptyList(), fresh = true) }
        worker.start()
        assertTrue(inside.await(5, java.util.concurrent.TimeUnit.SECONDS))
        // Grouping is running and holds nothing: the lock's wipe returns at once, and zero-fills its vectors too.
        val t0 = System.nanoTime()
        index.wipe()
        assertTrue(System.nanoTime() - t0 < 1_000_000_000L, "wipe did not wait")
        assertTrue(seen.isNotEmpty() && seen.all { f -> f.vector.all { it == 0f } })
        goOn.countDown()
        worker.join(5_000)
        assertTrue(sawCancel, "grouping was told to stop")
        assertEquals(emptyList(), result)
        assertTrue(index.people(emptyList(), fresh = false).isEmpty(), "nothing kept from before the wipe")
    }

    @Test
    fun groupingStopsWhenAskedAndCapsItsGroups() {
        var asked = 0
        assertNull(FaceGrouping.groupUnless(synthetic(people = 3, each = 3, noise = 0.05f)) { ++asked > 1 })
        // Every face its own person: past the cap, the rest stay alone and are compared with nothing.
        val strangers = (0 until 9).map { n -> ref(n, 0, FaceData.normalise(FloatArray(FaceData.DIM) { if (it == n) 1f else 0f })) }
        val again = strangers.take(1).map { ref(50, 0, it.vector.copyOf()) }
        val groups = FaceGrouping.group(strangers + again, maxGroups = 4)
        assertEquals(9, groups.size)
        assertEquals(2, groups.first().size, "the best four still take faces")
        assertTrue(groups.drop(1).all { it.size == 1 })
        assertEquals(2_000, FaceGrouping.MAX_GROUPS)
    }

    @Test
    fun aNaNVectorJoinsNoOne() {
        val faces = synthetic(people = 2, each = 3, noise = 0.05f)
        val nan = ref(77, 0, FloatArray(FaceData.DIM) { Float.NaN })
        val zero = ref(78, 0, FloatArray(FaceData.DIM))
        val groups = FaceGrouping.group(listOf(nan, zero) + faces)
        assertEquals(listOf(3, 3), groups.map { it.size })
        assertTrue(groups.flatten().none { it === nan || it === zero })
        // Hostile data: a scale that is NaN, infinite, 0, negative or over 1.01, or a vector of zeros, gives no face.
        val good = FaceData.encode(listOf(FoundFace(0, 0, 100, 100, 95, faces[0].vector.copyOf())))
        assertEquals(1, FaceData.decode(good).size)
        val scaleAt = 2 + 8 + 1
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, 0f, -0.5f, 1.02f, -0f)) {
            val data = good.copyOf()
            val bits = bad.toRawBits()
            for (i in 0 until 4) data[scaleAt + i] = (bits ushr (8 * i)).toByte()
            assertTrue(FaceData.decode(data).isEmpty(), "scale $bad")
        }
        val zeros = good.copyOf().also { d -> for (i in scaleAt + 4 until d.size) d[i] = 0 }
        assertTrue(FaceData.decode(zeros).isEmpty(), "a vector of zeros")
        // The writer's own scales are in range: the largest component of a unit vector.
        val max = FaceData.decode(good).single().vector.maxOf { kotlin.math.abs(it) }
        assertTrue(max > 0f && max <= FaceData.MAX_SCALE)
    }

    @Test
    fun otherPhonesPeopleComeOnlyWhereTheyUndoNothingHere() {
        val p = id(1); val q = id(2); val gone = id(3)
        // This phone's faces: p has two faces whose boxes overlap (one face, found twice), and one apart.
        val boxes = mapOf(
            p to listOf(intArrayOf(1000, 1000, 10000, 10000), intArrayOf(1500, 1500, 10000, 10000), intArrayOf(40000, 1000, 9000, 9000)),
            q to listOf(intArrayOf(5000, 5000, 9000, 9000)),
        )
        val here = setOf(p, q)
        fun person(name: String, vararg a: Pair<ObjectId, Int>) = SmartPerson(name, a.map { FaceAnchor(it.first, it.second) })
        assertTrue(PeopleFromOthers.iou(boxes[p]!![0], boxes[p]!![1]) >= PeopleFromOthers.SAME_FACE)
        assertEquals(0f, PeopleFromOthers.iou(boxes[p]!![0], boxes[p]!![2]))
        // No people here yet (a join): every new name comes, its anchors on items here.
        val joined = PeopleFromOthers.take(emptyList(), listOf(person("Ann", p to 0, gone to 0), person("ann", q to 0), person("", q to 0)), here) { boxes[it] }
        assertEquals(listOf("Ann"), joined.map { it.name })
        assertEquals(listOf(FaceAnchor(p, 0)), joined.single().anchors)
        // People here: one whose face this phone holds under another name (by place or by box) never comes back.
        val mine = listOf(person("Annie", p to 0))
        val others = listOf(
            person("Ann", p to 0),
            person("Anna", p to 1),
            person("Ben", p to 2, q to 0),
            person("Cy", gone to 0),
        )
        val taken = PeopleFromOthers.take(mine, others, here) { boxes[it] }
        assertEquals(listOf("Ben"), taken.map { it.name })
        // A face this phone has not read is not placed.
        assertTrue(PeopleFromOthers.take(mine, listOf(person("Dee", q to 0)), here) { if (it == q) null else boxes[it] }.isEmpty())
        // A joined person keeps their own anchors first, so another phone's copy of them stays out.
        val faces = synthetic(people = 1, each = 30, noise = 0.05f)
        val g = PeopleNames.resolve(FaceGrouping.group(faces), emptyList()).single()
        val old = SmartPerson("Old", g.faces.takeLast(5).map { it.anchor })
        val keep = SmartPerson("Keep", listOf(FaceAnchor(id(9999), 0)))
        val shown = PersonShown(g.faces, old)
        val joinedNames = assertNotNull(PeopleNames.withName(listOf(old, keep), shown, "keep"))
        assertTrue(old.anchors.all { it in joinedNames.single().anchors })
        // A chosen thumbnail comes only with the first people of a phone, and only one that is here.
        assertEquals(listOf(q, null), PeopleFromOthers.take(emptyList(), listOf(person("Ann", p to 0).copy(thumb = q), person("Bo", q to 0).copy(thumb = gone)), here) { boxes[it] }.map { it.thumb })
        assertEquals(listOf<ObjectId?>(null), PeopleFromOthers.take(mine, listOf(person("Ben", p to 2).copy(thumb = p)), here) { boxes[it] }.map { it.thumb })
        // Joined, that of the one whose name stays, else the other's.
        fun join(a: ObjectId?, b: ObjectId?) = assertNotNull(PeopleNames.withName(listOf(old.copy(thumb = a), keep.copy(thumb = b)), PersonShown(g.faces, old.copy(thumb = a)), "keep")).single().thumb
        assertEquals(listOf(q, p, null), listOf(join(p, q), join(p, null), join(null, null)))
    }
}
