package com.cairnlabs.core.smart.photo

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.scan.ScanArgb
import com.cairnlabs.core.smart.ModelNotLoaded
import com.cairnlabs.core.smart.SmartFile
import com.cairnlabs.core.smart.SmartLook
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Photo search (§27.2.3) against `testvectors/smart-photo/`: open_clip's own tokens for six strings, and TinyCLIP's
 * vectors for nine test pictures (torchvision's gallery and COCO samples), ten background and four query phrasings, as
 * the int8 encoders this build ships gave them on a PC; and 200 real photos (COCO val2017, numbers only) with 20 searches.
 */
class PhotoSearchTest {
    private val dir = File(File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")), "smart-photo")
    private val repo = dir.parentFile.parentFile

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun floats(name: String): List<FloatArray> {
        val b = ByteBuffer.wrap(File(dir, name).readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return List(b.remaining() / ClipModels.DIM) { FloatArray(ClipModels.DIM).also { a -> b.get(a) } }
    }

    private val tokenizer by lazy {
        val gz = File(repo, "testvectors/smart-models/clip_bpe.txt.gz")
        ClipTokenizer(GZIPInputStream(gz.inputStream()).bufferedReader().readLines().drop(1))
    }

    /** Encoders that open lazily, as Android's do: the image one only for reading, the text one only for a search. */
    private class Clip(private val bad: () -> Boolean = { false }) : ClipModels {
        var image = false
        var text = false
        var opened = 0
        override fun image(pixels: FloatArray): FloatArray {
            if (!image) {
                opened++
                if (bad()) throw ModelNotLoaded()
                image = true
            }
            return FloatArray(ClipModels.DIM) { 1f }
        }
        override fun text(tokens: List<IntArray>): List<FloatArray> {
            text = true
            return tokens.map { PhotoVector.normalise(FloatArray(ClipModels.DIM) { 1f }) }
        }
        override fun closeImage() { image = false }
        override fun close() { image = false; text = false }
    }

    private val photo = SmartFile(ItemV2.MEDIA_PHOTO, "image/jpeg", 5) { error("not opened here") }

    @Test
    fun onlyTheImageHalfRestsAndSearchGoesOnWhileAndAfterReading() {
        val clip = Clip()
        val model = PhotoSearchModel({ clip }, { _, _ -> ScanArgb(IntArray(64 * 64) { -1 }, 64, 64) })
        val vectors = PhotoVectors()
        val search = MeaningSearch({ clip }, { tokenizer }, vectors)
        val data = assertIs<SmartLook.Found>(model.look(photo) { true }).data
        vectors.load(mapOf(ObjectId.of(ByteArray(16)) to data))
        assertNotNull(search.search("dog"))
        assertTrue(clip.image && clip.text)
        model.rest()
        assertTrue(!clip.image && clip.text, "the text half is search's")
        assertNotNull(search.search("a red car"))
        assertIs<SmartLook.Found>(model.look(photo) { true })
        assertTrue(clip.image, "opened again")
        assertEquals(2, clip.opened)
        model.close()
        assertTrue(!clip.image && !clip.text, "the lock closes both")
        assertNotNull(search.search("a boat"), "and a search opens its half again")
    }

    @Test
    fun aFailedLoadIsNoModelOnceAndABadPhotoIsNot() {
        var bad = true
        val clip = Clip { bad }
        var decodes = 0
        val model = PhotoSearchModel({ clip }, { _, _ -> decodes++; ScanArgb(IntArray(64 * 64) { -1 }, 64, 64) })
        assertEquals(SmartLook.NoModel, model.look(photo) { true })
        assertEquals(SmartLook.NoModel, model.look(photo) { true })
        assertEquals(1 to 1, clip.opened to decodes, "neither opened nor decoded again")
        bad = false
        model.close()
        assertIs<SmartLook.Found>(model.look(photo) { true }, "after the lock, tried again (F2)")
        assertEquals(SmartLook.Unreadable, PhotoSearchModel({ Clip() }, { _, _ -> null }).look(photo) { true })
        assertEquals(SmartLook.Stopped, model.look(photo) { false })
        var given = false
        val none = PhotoSearchModel({ if (given) Clip() else null }, { _, _ -> ScanArgb(IntArray(64 * 64), 64, 64) })
        assertEquals(SmartLook.NoModel, none.look(photo) { true })
        given = true
        assertEquals(SmartLook.NoModel, none.look(photo) { true })
        none.close()
        assertIs<SmartLook.Found>(none.look(photo) { true })
    }

    @Test
    fun tokensMatchOpenClip() {
        for (line in File(dir, "tokens.txt").readLines().filter { it.isNotBlank() }) {
            val (text, ids) = line.split('\t')
            val want = ids.split(' ').map { it.toInt() }
            val got = tokenizer.encode(text)
            assertEquals(ClipTokenizer.CONTEXT, got.size)
            assertEquals(want, got.take(want.size), text)
            assertTrue(got.drop(want.size).all { it == 0 })
        }
    }

    private fun id(i: Int) = ObjectId.of(ByteArray(16).also { it[0] = i.toByte(); it[1] = (i shr 8).toByte() })
    private fun ObjectId.number() = toByteArray().let { (it[0].toInt() and 0xFF) or ((it[1].toInt() and 0xFF) shl 8) }
    private fun List<Pair<ObjectId, Float>>.numbers() = map { it.first.number() }

    /** What a search for [words] gives over [vectors] when the text model gives [query] for them. */
    private fun search(vectors: PhotoVectors, words: String, query: FloatArray): MeaningMatches {
        val bg = floats("background.f32")
        val fake = object : ClipModels {
            override fun image(pixels: FloatArray) = error("no reading here")
            override fun text(tokens: List<IntArray>) = tokens.map { t ->
                val i = Meaning.BACKGROUND.indexOfFirst { tokenizer.encode(it).contentEquals(t) }
                if (i >= 0) bg[i].copyOf() else query.copyOf()
            }
        }
        return MeaningSearch({ fake }, { tokenizer }, vectors).search(words)!!
    }

    @Test
    fun aDescriptionFindsItsPhotosAndNoOthers() {
        val names = listOf("astronaut", "coco1", "coco2", "dog1", "dog2", "tower", "person1", "pottery", "hopper")
        val images = floats("images.f32")
        val (dog, person, tower, beach) = floats("queries.f32")
        val vectors = PhotoVectors()
        // Through the stored form, as a phone keeps them.
        vectors.load(images.mapIndexed { i, v -> id(i) to PhotoVector.encode(v) }.toMap())
        fun found(words: String, q: FloatArray) = search(vectors, words, q).best.numbers().map { names[it] }.toSet()
        assertEquals(setOf("coco2", "dog1", "dog2"), found("dog", dog))
        assertEquals(setOf("tower"), found("tower", tower))
        val people = found("person", person)
        assertTrue(people.containsAll(setOf("person1", "astronaut", "hopper")), "people: $people")
        assertTrue("dog1" !in people)
        assertEquals(emptySet(), found("beach", beach), "no beach among them")
        assertEquals(emptyList(), search(vectors, "beach", beach).lessLikely, "nothing good enough: nothing less likely either")
    }

    /** The committed COCO photos: vectors, and each search with its vector, its right photos and those not judged. */
    private class CocoSearch(val words: String, val query: FloatArray, val right: Set<Int>, val unsure: Set<Int>)

    private fun cocoPhotos(): List<ByteArray> = File(dir, "coco-photos.bin").readBytes().asList().chunked(PhotoVector.BYTES) { it.toByteArray() }

    private fun cocoSearches(): List<CocoSearch> {
        val queries = File(dir, "coco-queries.bin").readBytes().asList().chunked(PhotoVector.BYTES) { PhotoVector.decode(it.toByteArray())!! }
        val lines = File(dir, "coco-labels.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") && !it.startsWith("photos\t") }
        assertEquals(queries.size, lines.size)
        fun numbers(s: String) = s.split(' ').filter { it.isNotEmpty() }.map { it.toInt() }.toSet()
        return lines.zip(queries) { line, q -> line.split('\t').let { CocoSearch(it[0], q, numbers(it[1]), numbers(it[2])) } }
    }

    private fun vectorsOf(photos: Map<Int, ByteArray>) = PhotoVectors().apply { load(photos.mapKeys { id(it.key) }) }

    @Test
    fun realPhotosAreFoundWithFewWrongOnes() {
        val all = cocoPhotos()
        val vectors = vectorsOf(all.withIndex().associate { it.index to it.value })
        val (some, none) = cocoSearches().partition { it.right.isNotEmpty() }
        assertEquals(14 to 6, some.size to none.size)
        var right = 0; var wrong = 0; var lessRight = 0; var firstRight = 0
        for (s in some) {
            val m = search(vectors, s.words, s.query)
            val best = m.best.numbers()
            right += best.count { it in s.right }
            wrong += best.count { it !in s.right && it !in s.unsure }
            lessRight += m.lessLikely.numbers().count { it in s.right }
            if (best.first() in s.right) firstRight++
            for (list in listOf(m.best, m.lessLikely)) assertEquals(list.map { it.second }.sortedDescending(), list.map { it.second }, "${s.words}: best first")
            assertTrue(m.lessLikely.all { it.second <= m.best.last().second }, s.words)
            assertTrue(best.intersect(m.lessLikely.numbers().toSet()).isEmpty(), s.words)
        }
        // The rule before 2026-12-26 gave 137 right and 67 wrong here; this one 134 and 15 (counts may move by one or two
        // with rounding, not by more).
        assertTrue(right >= 130, "right: $right")
        assertTrue(wrong <= 17, "wrong: $wrong")
        assertTrue(lessRight >= 20, "right among the less likely: $lessRight")
        assertTrue(firstRight >= 13, "searches whose first photo is right: $firstRight")
        // Searches with no right photo: 76 photos shown before.
        val shown = none.associate { it.words to search(vectors, it.words, it.query).let { m -> m.best.size to m.lessLikely.size } }
        assertTrue(shown.values.sumOf { it.first } <= 2, "shown for nothing: $shown")
        assertTrue(shown.values.all { it.first > 0 || it.second == 0 }, "less likely ones only after good ones: $shown")
    }

    @Test
    fun peopleAreStillFound() {
        val vectors = vectorsOf(cocoPhotos().withIndex().associate { it.index to it.value })
        val searches = cocoSearches().associateBy { it.words }
        // Of 93 photos with a person the rule before found 40, of 21 with a woman 11, of 6 with a baby 2.
        for ((words, least) in listOf("person" to 48, "woman" to 9, "baby" to 2)) {
            val s = searches.getValue(words)
            val found = search(vectors, words, s.query).best.numbers().count { it in s.right }
            assertTrue(found >= least, "$words: $found of ${s.right.size}")
        }
        assertTrue(listOf("person", "a man", "the women", "people").all(Meaning::isPeople))
        assertTrue(listOf("man in a suit", "baby", "dog", "", "a").none(Meaning::isPeople))
    }

    @Test
    fun aVaultOfOneToFivePhotosIsSearchedTheSameWay() {
        val all = cocoPhotos()
        val searches = cocoSearches().associateBy { it.words }
        val dog = searches.getValue("dog")
        val full = search(vectorsOf(all.withIndex().associate { it.index to it.value }), "dog", dog.query)
        val best = full.best.numbers().first { it in dog.right }
        val others = all.indices.filter { it !in dog.right && it !in dog.unsure }.take(4)
        for (n in 0..4) {
            val m = search(vectorsOf((others.take(n) + best).associateWith { all[it] }), "dog", dog.query)
            assertEquals(listOf(best), m.best.numbers(), "among ${n + 1}")
            assertEquals(full.best.first { it.first.number() == best }.second, m.best.single().second, "a photo's score is its own")
            if (n > 0) assertEquals(emptyList(), search(vectorsOf(others.take(n).associateWith { all[it] }), "dog", dog.query).best, "$n without a dog")
        }
        val empty = search(PhotoVectors(), "dog", dog.query)
        assertTrue(empty.best.isEmpty() && empty.lessLikely.isEmpty())
    }

    @Test
    fun theTwoTiersFollowTheFloorAndTheBestPhoto() {
        fun split(vararg scores: Float) = Meaning.split(scores.mapIndexed { i, s -> id(i) to s }, Meaning.Cut(0.14f, 0.6f), Meaning.Cut(0.10f, 0.5f))
        // Best 0.30: the best tier from 0.18, the less likely from 0.15.
        split(0.17f, 0.30f, 0.14f, 0.19f, 0.16f, -0.2f).let {
            assertEquals(listOf(1, 3), it.best.numbers())
            assertEquals(listOf(0, 4), it.lessLikely.numbers())
        }
        // Best 0.15: the floors decide.
        split(0.15f, 0.13f, 0.09f).let { assertEquals(listOf(0) to listOf(1), it.best.numbers() to it.lessLikely.numbers()) }
        split(0.13f, 0.12f).let { assertTrue(it.best.isEmpty() && it.lessLikely.isEmpty(), "nothing good enough") }
        split().let { assertTrue(it.best.isEmpty() && it.lessLikely.isEmpty()) }
        assertEquals(emptyList(), Meaning.split(listOf(id(0) to 0.3f, id(1) to 0.16f), Meaning.CATEGORY, null).lessLikely)
    }

    @Test
    fun hitsKeepTheOrderAndMatchOnlyTheBest() {
        val hits = MeaningHits(listOf("dog"), listOf(id(3), id(1)), listOf(id(2)))
        assertEquals(listOf(id(3), id(1)), hits.best)
        assertEquals(setOf(id(1), id(3)), hits.ids)
        assertEquals(listOf(id(2)), hits.lessLikely)
        fun photo(i: Int) = ItemV2(id(i), id(i + 100), ItemV2.MEDIA_PHOTO, "image/jpeg", 1, 1, 1, 1, 1)
        val old = com.cairnlabs.core.find.ItemSearch.meaning
        try {
            com.cairnlabs.core.find.ItemSearch.meaning = hits
            assertEquals(listOf(true, false, true), listOf(1, 2, 3).map { com.cairnlabs.core.find.ItemSearch.matches(photo(it), listOf("dog")) })
        } finally {
            com.cairnlabs.core.find.ItemSearch.meaning = old
        }
    }

    @Test
    fun aCategoryTakesWhatAnyOfItsPhrasingsFinds() {
        val all = cocoPhotos()
        val searches = cocoSearches().associateBy { it.words }
        val vectors = vectorsOf(all.withIndex().associate { it.index to it.value })
        val bg = floats("background.f32")
        val known = Meaning.BACKGROUND.zip(bg).toMap() + listOf("dog", "cat").associate { Meaning.prompt(it) to searches.getValue(it).query }
        val fake = object : ClipModels {
            override fun image(pixels: FloatArray) = error("no reading here")
            override fun text(tokens: List<IntArray>) = tokens.map { t -> known.entries.first { tokenizer.encode(it.key).contentEquals(t) }.value.copyOf() }
        }
        val (pets, dogs, cats) = MeaningSearch({ fake }, { tokenizer }, vectors).categories(
            listOf("Pets" to "dog\nCat", "Dogs" to "dog", "Cats" to "cat").map { com.cairnlabs.core.format.v2.SmartCategory(it.first, it.second) },
        )!!.map { c -> c.second.map { it.number() } }
        assertEquals((dogs + cats).toSet(), pets.toSet())
        assertEquals(pets.size, pets.toSet().size, "a photo once")
        val right = searches.getValue("dog").right + searches.getValue("cat").right
        assertTrue(pets.count { it in right } >= right.size * 6 / 10, "most of the ${right.size} pets are in: ${pets.count { it in right }}")
        assertTrue(pets.first() in right)
    }

    @Test
    fun theStoredFormKeepsTheVector() {
        val v = floats("images.f32")[3]
        val back = PhotoVector.decode(PhotoVector.encode(v))!!
        assertTrue(PhotoVector.dot(v, back) > 0.999f)
        assertEquals(PhotoVector.BYTES, PhotoVector.encode(v).size)
        assertNull(PhotoVector.decode(ByteArray(PhotoVector.BYTES)), "version 0 is no vector")
    }

    @Test
    fun aPictureIsPreparedAsClipExpects() {
        // A white 448 × 224 picture: every value is (1 - mean) / std for its channel.
        val out = ClipImage.prepare(ScanArgb(IntArray(448 * 224) { -1 }, 448, 224))
        assertEquals(3 * 224 * 224, out.size)
        assertEquals((1f - 0.48145466f) / 0.26862954f, out[0], 1e-4f)
        assertEquals((1f - 0.40821073f) / 0.27577711f, out.last(), 1e-4f)
    }

    @Test
    fun meaningSearchUsesTheModelsForQueriesAndCategories() {
        val bg = floats("background.f32")
        val (dog) = floats("queries.f32")
        val images = floats("images.f32")
        var queries = 0
        val fake = object : ClipModels {
            override fun image(pixels: FloatArray) = FloatArray(ClipModels.DIM)
            override fun text(tokens: List<IntArray>): List<FloatArray> = tokens.map { t ->
                // Background phrasings first, as MeaningSearch asks for them; any other is "dog".
                val i = Meaning.BACKGROUND.indexOfFirst { tokenizer.encode(it).contentEquals(t) }
                if (i >= 0) bg[i].copyOf() else { queries++; dog.copyOf() }
            }
        }
        val vectors = PhotoVectors().apply { load(images.mapIndexed { i, v -> ObjectId.of(ByteArray(16) { i.toByte() }) to PhotoVector.encode(v) }.toMap()) }
        val search = MeaningSearch({ fake }, { tokenizer }, vectors)
        assertEquals(setOf(2, 3, 4), search.search("dog")!!.best.map { it.first.toByteArray()[0].toInt() }.toSet())
        val cats = search.categories(listOf(com.cairnlabs.core.format.v2.SmartCategory("Pets", "dog\ncat")))!!
        assertEquals(3, cats.single().second.size)
        // What the owner corrected beats the app, in the category and in a search by its own name only (Owner 2026-12-26).
        fun number(id: ObjectId) = id.toByteArray()[0].toInt()
        val corrected = com.cairnlabs.core.format.v2.SmartCategory("Dogs", "dog", added = listOf(ObjectId.of(ByteArray(16) { 9 }), ObjectId.of(ByteArray(16) { 0 })), removed = listOf(ObjectId.of(ByteArray(16) { 3 })))
        assertEquals(setOf(0, 2, 4), search.categories(listOf(corrected)) { number(it) != 9 }!!.single().second.also { assertEquals(0, number(it.first()), "put in by hand: first") }.map(::number).toSet())
        val byName = search.search("dogs", listOf(corrected)) { number(it) != 9 }!!
        assertEquals(setOf(0, 2, 4), byName.best.map { number(it.first) }.toSet())
        assertTrue(byName.lessLikely.none { number(it.first) in setOf(0, 3) })
        assertEquals(setOf(2, 3, 4), search.search("dog", listOf(corrected))!!.best.map { number(it.first) }.toSet(), "other words search as before")
        // Nothing found by the app: only what was put in.
        assertEquals(listOf(0), CategoryPhotos.corrected(corrected, MeaningMatches.NONE) { number(it) != 9 }.best.map { number(it.first) })
        // A photo deleted since the vectors were loaded is not counted, whether the owner corrected the category or not.
        for (c in listOf(com.cairnlabs.core.format.v2.SmartCategory("Pets", "dog"), corrected)) {
            assertTrue(search.categories(listOf(c)) { number(it) !in setOf(2, 9) }!!.single().second.none { number(it) in setOf(2, 9) })
        }
        assertEquals(setOf(3, 4), search.search("dog", emptyList()) { number(it) != 2 }!!.best.map { number(it.first) }.toSet())
        // A search already encoded is not encoded again; after the lock's wipe it is, and the results are the same.
        val before = queries
        search.search("dog")
        assertEquals(before, queries)
        search.wipe()
        assertEquals(setOf(2, 3, 4), search.search("dog")!!.best.map { it.first.toByteArray()[0].toInt() }.toSet())
        assertEquals(before + 1, queries)
        assertNull(MeaningSearch({ null }, { tokenizer }, vectors).search("dog"))
    }
}
