package com.cairnlabs.core.smart.photo

import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.photoSearchOn
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.scan.ScanArgb
import com.cairnlabs.core.smart.ModelNotLoaded
import com.cairnlabs.core.smart.SmartFile
import com.cairnlabs.core.smart.SmartLook
import com.cairnlabs.core.smart.SmartModel
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Photo search (Owner 2026-12-24): TinyCLIP's two encoders, an image and a few words each turned into 512 numbers whose
 * closeness says how well the words describe the picture. Kept per photo as §27.2.3's `data`; the words typed are
 * encoded only on the phone and only while searching. Both calls throw [ModelNotLoaded] when their encoder would not open.
 */
interface ClipModels : AutoCloseable {
    /** One picture, [IMAGE_SIDE] square, as CHW floats normalised as CLIP expects: its unit vector of [DIM]. */
    fun image(pixels: FloatArray): FloatArray

    /** Token rows from [ClipTokenizer.encode], [ClipTokenizer.CONTEXT] each: one unit vector of [DIM] for each. */
    fun text(tokens: List<IntArray>): List<FloatArray>

    /** Lets go of the image encoder only, which only reading uses; a search may be using the other one. Any thread. */
    fun closeImage() {}

    override fun close() {}

    companion object {
        const val DIM = 512
        const val IMAGE_SIDE = 224
    }
}

/** §27.2.3: `u8 version 1 ‖ f32 scale (little-endian) ‖ 512 × i8`, each number `i8 × scale / 127`. */
object PhotoVector {
    const val VERSION: Byte = 1
    const val BYTES = 1 + 4 + ClipModels.DIM

    fun encode(v: FloatArray): ByteArray {
        require(v.size == ClipModels.DIM)
        var max = 0f
        for (x in v) max = maxOf(max, kotlin.math.abs(x))
        val out = ByteArray(BYTES)
        out[0] = VERSION
        VaultCrypto.u32(max.toRawBits().toLong() and 0xFFFFFFFFL).copyInto(out, 1)
        if (max > 0f) for (i in v.indices) out[5 + i] = (v[i] / max * 127f).roundToInt().coerceIn(-127, 127).toByte()
        return out
    }

    /** The unit vector in [data], or null for data that is not version 1. */
    fun decode(data: ByteArray): FloatArray? {
        if (data.size != BYTES || data[0] != VERSION) return null
        val scale = Float.fromBits(VaultCrypto.readU32(data, 1).toInt())
        if (!scale.isFinite() || scale < 0f) return null
        val v = FloatArray(ClipModels.DIM) { data[5 + it] * scale / 127f }
        return normalise(v)
    }

    fun normalise(v: FloatArray): FloatArray {
        var s = 0f
        for (x in v) s += x * x
        val n = sqrt(s)
        if (n > 0f) for (i in v.indices) v[i] /= n
        return v
    }

    fun dot(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }
}

/**
 * How a description is matched to photos (stricter since 2026-12-26). A photo's score says how much closer it is to the
 * words than to descriptions in general: its closeness to [direction], the query's vector less the average of a few plain
 * descriptions. Unlike the share of a softmax used before, it does not run into a ceiling, so the best photos come first,
 * and it is one product a photo, however large the vault. Two cuts ([Cut]): a floor, so a search with no right photo finds
 * little or nothing, and a share of the best photo's score, so weak photos go once there are good ones. Both look at each
 * photo by itself or against the best one, never at how many photos there are, so one photo is judged as 20,000 are.
 *
 * Measured 2026-12-26 with this model on COCO val2017 photos, right and wrong by COCO's labels and captions. The numbers
 * were chosen on 1,500 photos, then checked once on 1,000 others with 85 searches: right among those shown 44% before,
 * 79% now; wrong photos per search 29 before, 3 now; right ones found 74% before, 52% now (63% with the less likely
 * ones). Of 25 searches with no right photo: 41 shown per search before, 3 now. By eye, many "wrong" ones are right photos
 * nobody labelled. Fifty or 275 more plain descriptions, more phrasings of the words, and an adjustment by the vault's own
 * photos were tried and gave no clear gain.
 */
object Meaning {
    /** [floor]: the least score. [share]: the least part of the best photo's score. A photo needs both. */
    class Cut(val floor: Float, val share: Float)

    /** The best matches of a search. */
    val BEST = Cut(0.14f, 0.6f)

    /** The less likely ones, after the best; shown only on request. */
    val LESS_LIKELY = Cut(0.10f, 0.5f)

    /**
     * A category's photos. A little wider than [BEST], which cost broad categories (food, buildings, water) many right
     * photos. On the 1,500 photos, the app's six: right among those shown 76% before, 88% now; wrong ones per category 24
     * before, 9 now; right ones found 62% before, 64% now. All 21 with the suggestions: 62% and 77%, 22 and 7, 58% and 50%.
     */
    val CATEGORY = Cut(0.12f, 0.55f)

    /**
     * For [PEOPLE_WORDS]: a person is in many photos that are mostly about something else (a street, a game), which score
     * low for "person" though they are right, so the cuts are wider. Children and "man in a suit" do not need it. Found
     * among the 1,500: person 46% before, 61% now; people 17% and 18%; man 42% and 42%; woman 44% and 40%, with no more
     * wrong ones but for person (0 and 11 of 456).
     */
    val PEOPLE_BEST = Cut(0.085f, 0.35f)
    val PEOPLE_LESS_LIKELY = Cut(0.05f, 0.25f)
    private val PEOPLE_WORDS = setOf("person", "people", "human", "man", "men", "woman", "women")
    private val ARTICLE = Regex("^(a|an|the) ")

    /** What descriptions are like in general, each phrased as the queries are. */
    val BACKGROUND = listOf(
        "a photo of an object", "a photo of a place", "a photo of an animal", "a photo of a thing", "a photo of a room",
        "a photo of text", "a photo of a person", "a photo of food", "a photo of a building", "a photo of nature",
    )

    /** The query phrasing: what was typed, as CLIP was trained to read it. */
    fun prompt(words: String): String = "a photo of $words"

    /** Whether [words] (trimmed, lower case) are only a plain word for people. */
    fun isPeople(words: String): Boolean = words.replace(ARTICLE, "") in PEOPLE_WORDS

    /** [query]'s own part: less the average of [background] (all unit vectors), as a unit vector. A photo's score is its product with it. */
    fun direction(query: FloatArray, background: List<FloatArray>): FloatArray {
        val out = query.copyOf()
        for (b in background) for (i in out.indices) out[i] -= b[i] / background.size
        return PhotoVector.normalise(out)
    }

    /** Splits [scored] photos into the best and the less likely. No photo good enough for [best]: both empty. */
    fun split(scored: List<Pair<ObjectId, Float>>, best: Cut, lessLikely: Cut?): MeaningMatches {
        val sorted = scored.sortedByDescending { it.second }
        val top = sorted.firstOrNull()?.second ?: return MeaningMatches.NONE
        if (top < best.floor) return MeaningMatches.NONE
        fun Cut.takes(score: Float) = score >= floor && score >= share * top
        val (good, rest) = sorted.partition { best.takes(it.second) }
        return MeaningMatches(good, if (lessLikely == null) emptyList() else rest.filter { lessLikely.takes(it.second) })
    }
}

/** Photos with their scores ([Meaning]), each list best first; no photo is in both, and [lessLikely] is empty when [best] is. */
class MeaningMatches(val best: List<Pair<ObjectId, Float>>, val lessLikely: List<Pair<ObjectId, Float>>) {
    companion object {
        val NONE = MeaningMatches(emptyList(), emptyList())
    }
}

/** The id of photo search's model and its preparation; a change reads every photo again (§27.3). */
const val PHOTO_MODEL_ID = "tinyclip-vit40m32-t19m-laion400m-int8-r1"

/**
 * Photo search's model (§27.1 kind 2) while the owner has it on. [pixels] gives a photo's pixels with its longest side at
 * most the side asked, decoded in the sandbox, or null when it cannot be read now. [loadModels] gives the encoders, each
 * opened on first use; null: they cannot run on this phone now. Only the image half is let go of at [rest]: the text half
 * is shared with search, which may be using it on another thread.
 */
class PhotoSearchModel(
    private val loadModels: () -> ClipModels?,
    private val pixels: (SmartFile, Int) -> ScanArgb?,
) : SmartModel {
    override val kind: Long = SmartShard.KIND_IMAGE_VECTORS
    override val modelId: String = PHOTO_MODEL_ID
    private var models: ClipModels? = null
    private var failed = false

    override fun wants(item: ItemV2): Boolean = item.mediaType == ItemV2.MEDIA_PHOTO

    override fun isOn(vault: UnlockedVaultV2): Boolean = vault.photoSearchOn

    override fun look(file: SmartFile, keepGoing: () -> Boolean): SmartLook {
        val m = models() ?: return SmartLook.NoModel
        // A longest side of four times the crop keeps the shorter side at 224 for any shape up to 4:1.
        val img = pixels(file, ClipModels.IMAGE_SIDE * 4) ?: return SmartLook.Unreadable
        val input = try {
            ClipImage.prepare(img)
        } finally {
            img.wipe()
        }
        return try {
            if (!keepGoing()) SmartLook.Stopped else SmartLook.Found(PhotoVector.encode(m.image(input)))
        } catch (_: ModelNotLoaded) {
            failed = true
            SmartLook.NoModel
        } finally {
            input.fill(0f)
        }
    }

    private fun models(): ClipModels? {
        if (failed) return null
        models?.let { return it }
        val loaded = runCatching { loadModels() }.getOrNull()
        if (loaded == null) failed = true else models = loaded
        return loaded
    }

    override fun close() {
        runCatching { models?.close() }
        models = null
        // Encoders that would not load are tried again after the next unlock.
        failed = false
    }

    override fun rest() {
        runCatching { models?.closeImage() }
    }
}

/** CLIP's picture preparation: the shorter side to 224 (bilinear), the middle 224 square, normalised, channels first. */
object ClipImage {
    private val MEAN = floatArrayOf(0.48145466f, 0.4578275f, 0.40821073f)
    private val STD = floatArrayOf(0.26862954f, 0.26130258f, 0.27577711f)

    fun prepare(img: ScanArgb): FloatArray {
        val side = ClipModels.IMAGE_SIDE
        val scale = side.toFloat() / minOf(img.width, img.height)
        val w = maxOf(side, (img.width * scale).roundToInt())
        val h = maxOf(side, (img.height * scale).roundToInt())
        val left = (w - side) / 2
        val top = (h - side) / 2
        val out = FloatArray(3 * side * side)
        val plane = side * side
        for (y in 0 until side) {
            val sy = ((y + top + 0.5f) / scale - 0.5f).coerceIn(0f, img.height - 1f)
            val y0 = sy.toInt(); val y1 = minOf(y0 + 1, img.height - 1); val fy = sy - y0
            for (x in 0 until side) {
                val sx = ((x + left + 0.5f) / scale - 0.5f).coerceIn(0f, img.width - 1f)
                val x0 = sx.toInt(); val x1 = minOf(x0 + 1, img.width - 1); val fx = sx - x0
                val p00 = img.px[y0 * img.width + x0]; val p01 = img.px[y0 * img.width + x1]
                val p10 = img.px[y1 * img.width + x0]; val p11 = img.px[y1 * img.width + x1]
                for (c in 0 until 3) {
                    val shift = 16 - 8 * c
                    fun ch(p: Int) = ((p shr shift) and 0xFF).toFloat()
                    val v = (ch(p00) * (1 - fx) + ch(p01) * fx) * (1 - fy) + (ch(p10) * (1 - fx) + ch(p11) * fx) * fy
                    out[c * plane + y * side + x] = (v / 255f - MEAN[c]) / STD[c]
                }
            }
        }
        return out
    }
}

/**
 * The photo vectors of the open area, held for search and categories; filled after an unlock and each commit, wiped at
 * the lock. Any thread.
 */
class PhotoVectors {
    private val guard = UseGuard()
    private var vectors: Map<ObjectId, FloatArray> = emptyMap()

    fun load(entries: Map<ObjectId, ByteArray>) {
        val next = HashMap<ObjectId, FloatArray>(entries.size)
        for ((id, data) in entries) PhotoVector.decode(data)?.let { next[id] = it }
        val old = guard.exclusive { vectors.also { vectors = next } }
        old.values.forEach { it.fill(0f) }
    }

    val isEmpty: Boolean get() = guard.exclusive { vectors.isEmpty() }
    val count: Int get() = guard.exclusive { vectors.size }

    /** Every photo with its score for [direction] ([Meaning.direction]), in no order. */
    fun scores(direction: FloatArray): List<Pair<ObjectId, Float>> =
        guard.exclusive { vectors.entries.map { it.key to PhotoVector.dot(it.value, direction) } }

    fun wipe() = load(emptyMap())
}
