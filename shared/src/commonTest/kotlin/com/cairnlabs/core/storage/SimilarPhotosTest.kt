package com.cairnlabs.core.storage

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The rules of [SimilarPhotos] on made-up pictures. They prove the rules, not that the distances suit real photos. */
class SimilarPhotosTest {

    private var made = 0
    private val pictures = HashMap<ObjectId, () -> LumaPicture?>()
    private val given = ArrayList<LumaPicture>()

    private fun item(
        at: Long = 0, w: Long = 4000, h: Long = 3000, type: Long = ItemV2.MEDIA_PHOTO, mime: String = "image/jpeg",
        source: Long = ItemV2.SOURCE_IMPORT, deletedAt: Long = 0, picture: () -> LumaPicture? = { scene(1) },
    ): ItemV2 {
        val id = ObjectId.of(ByteArray(16) { if (it == 15) (made + 1).toByte() else 0 })
        made++
        pictures[id] = picture
        return ItemV2(id, id, type, mime, 10, createdAt = at, addedAt = made.toLong(), width = w, height = h, source = source, deletedAt = deletedAt)
    }

    /** A picture of 9 x 8 random blocks; the same [seed] is the same scene. */
    private fun scene(seed: Int, side: Int = 144, noise: Int = 0, lighter: Int = 0): LumaPicture {
        val r = Random(seed)
        val cells = IntArray(72) { 40 + r.nextInt(150) }
        val grain = Random(seed * 31 + noise)
        return LumaPicture(side, side, ByteArray(side * side) {
            val cell = cells[(it / side) * 8 / side * 9 + (it % side) * 9 / side]
            (cell + lighter + if (noise == 0) 0 else grain.nextInt(-noise, noise + 1)).coerceIn(0, 255).toByte()
        })
    }

    /** A picture whose print is exactly [bits]: each cell steps up or down from the one before it. */
    private fun printed(bits: Long): LumaPicture = LumaPicture(9, 8, ByteArray(72)).also { p ->
        for (row in 0 until 8) {
            var v = 128
            for (column in 0 until 9) {
                p.luma[row * 9 + column] = v.toByte()
                if (column < 8) v += if ((bits ushr (63 - (row * 8 + column))) and 1L == 1L) -10 else 10
            }
        }
    }

    private fun flip(bits: Long, n: Int): Long = (0 until n).fold(bits) { b, i -> b xor (1L shl (i * 7)) }

    private fun find(vararg items: ItemV2, stopped: () -> Boolean = { false }) = SimilarPhotos.find(
        items.toList(), read = { pictures.getValue(it.id)()?.also(given::add) }, stopped = stopped,
    ).map { group -> group.map { it.id } }

    private val base = 0x5A5A_3C3C_0FF0_6699L

    @Test
    fun aPrintIsTheOnePictured() {
        assertEquals(base, SimilarPhotos.print(printed(base)))
        assertEquals(flip(base, 6), SimilarPhotos.print(printed(flip(base, 6))))
    }

    @Test
    fun theSameSceneMatchesAcrossSizeGrainAndLight() {
        val a = item(at = 1_000) { scene(1) }
        val b = item(at = 2_000) { scene(1, side = 300, noise = 12) }
        val c = item(at = 3_000) { scene(1, lighter = 20) }
        val other = item(at = 4_000) { scene(2) }
        assertEquals(listOf(listOf(a.id, b.id, c.id)), find(other, c, b, a), "oldest first, the other scene left out")
    }

    @Test
    fun sixBitsWithinFiveMinutesAndNotSeven() {
        val a = item(at = 1_000) { printed(base) }
        assertEquals(1, find(a, item(at = 1_000 + SimilarPhotos.NEAR_MS) { printed(flip(base, 6)) }).size)
        assertTrue(find(a, item(at = 1_000 + SimilarPhotos.NEAR_MS) { printed(flip(base, 7)) }).isEmpty())
        assertTrue(find(a, item(at = 1_001 + SimilarPhotos.NEAR_MS) { printed(flip(base, 6)) }).isEmpty(), "too long after")
        assertTrue(find(item { printed(base) }, item { printed(flip(base, 6)) }).isEmpty(), "no capture date is not 'near'")
    }

    @Test
    fun twoBitsAtAnyTimeButOnlyInTheSameShape() {
        val a = item(at = 1_000) { printed(base) }
        val years = 100_000_000_000
        assertEquals(1, find(a, item(at = years, w = 2000, h = 1510) { printed(flip(base, 2)) }).size, "smaller, within 2%")
        assertTrue(find(a, item(at = years) { printed(flip(base, 3)) }).isEmpty())
        assertTrue(find(a, item(at = years, w = 3000, h = 3000) { printed(flip(base, 2)) }).isEmpty(), "another shape")
        assertTrue(find(a, item(at = years, w = 0, h = 0) { printed(base) }).isEmpty(), "a size not known")
    }

    @Test
    fun aSlowChangeNeverChainsIntoOneGroup() {
        // Each photo is 4 bits from the last; only those within 6 of a group's first photo join it.
        val items = (0 until 6).map { i -> item(at = 1_000L + i) { printed(flip(base, i * 4)) } }
        val groups = find(*items.toTypedArray())
        assertEquals(listOf(items.subList(0, 2).map { it.id }, items.subList(2, 4).map { it.id }, items.subList(4, 6).map { it.id }), groups)
        assertEquals(6, groups.flatten().toSet().size, "each photo in one group at most")
    }

    @Test
    fun flatPicturesSayNothing() {
        assertNull(SimilarPhotos.print(LumaPicture(90, 80, ByteArray(7200))), "black")
        assertNull(SimilarPhotos.print(LumaPicture(90, 80, ByteArray(7200) { (240 + it % 7).toByte() })), "a blank page")
        val spot = ByteArray(7200) { 200.toByte() }.also { a -> for (y in 0 until 10) for (x in 0 until 10) a[y * 90 + x] = 10 }
        assertNull(SimilarPhotos.print(LumaPicture(90, 80, spot)), "one dark corner on a blank page")
        assertNull(SimilarPhotos.print(LumaPicture(8, 8, ByteArray(64))), "too small")
        assertNotNull(SimilarPhotos.print(scene(1)))
        val black = { LumaPicture(90, 80, ByteArray(7200)) }
        assertTrue(find(item(at = 1, picture = black), item(at = 2, picture = black)).isEmpty())
    }

    @Test
    fun scansIntrudersVideosScreenshotsAndDeletedAreNeverRead() {
        val left = listOf(
            item(at = 1, source = ItemV2.SOURCE_SCANNER), item(at = 1, source = ItemV2.SOURCE_INBOX), item(at = 1, mime = "image/png"),
            item(at = 1, type = ItemV2.MEDIA_VIDEO, mime = "video/mp4"), item(at = 1, type = ItemV2.MEDIA_FILE), item(at = 1, deletedAt = 5),
        )
        for (one in left) assertFalse(SimilarPhotos.candidate(one))
        assertTrue(find(*left.toTypedArray()).isEmpty())
        assertTrue(given.isEmpty(), "not one thumbnail opened")
    }

    @Test
    fun everyPictureIsZeroedAlsoWhenStoppedOrFailing() {
        val a = item(at = 1) { scene(1) }
        val none = item(at = 2) { null }
        val b = item(at = 3) { scene(1) }
        assertEquals(listOf(listOf(a.id, b.id)), find(a, none, b), "one without a picture is passed over")
        assertEquals(2, given.size)
        var asked = 0
        assertTrue(find(a, none, b, stopped = { asked++ == 1 }).isEmpty(), "stopped: no half answer")
        assertEquals(3, given.size, "nothing read after the stop")
        assertFailsWith<IllegalStateException> { find(a, item(at = 4) { error("locked") }) }
        assertTrue(given.all { p -> p.luma.all { it == 0.toByte() } })
    }

    @Test
    fun progressCountsWhatIsLookedAt() {
        val seen = ArrayList<Pair<Int, Int>>()
        SimilarPhotos.find(listOf(item(at = 1), item(at = 2, mime = "image/png"), item(at = 3)), read = { scene(1) }, onProgress = { d, t -> seen += d to t })
        assertEquals(listOf(1 to 2, 2 to 2), seen)
    }

    @Test
    fun largestOnlyWhenOneStandsOut() {
        val small = item(w = 100, h = 100); val big = item(w = 4000, h = 3000); val alsoBig = item(w = 3000, h = 4000)
        assertEquals(big, SimilarPhotos.largest(listOf(small, big)))
        assertNull(SimilarPhotos.largest(listOf(small, big, alsoBig)))
        assertNull(SimilarPhotos.largest(emptyList()))
    }
}
