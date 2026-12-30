package com.cairnlabs.core.smart.colour

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.coloursOn
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.scan.ScanArgb
import com.cairnlabs.core.smart.SmartFile
import com.cairnlabs.core.smart.SmartLook
import com.cairnlabs.core.smart.SmartModel
import com.cairnlabs.core.crypto.UseGuard

/**
 * Colours in photos (Owner 2026-12-24, Smart features): no model, just counting. A photo's pixels, at most [SIDE] on its
 * longest side, are sorted into eleven named colours by hue, saturation and brightness, and the share of each is kept
 * (§27.2.2: `u8 version 1 ‖ 11 × u8 share`, each of 255). Search then finds "blue" or "red flowers".
 */
object Colours {
    const val VERSION: Byte = 1
    const val SIDE = 64
    const val DATA_BYTES = 12

    /** In the stored order. */
    val NAMES = listOf("red", "orange", "yellow", "green", "blue", "purple", "pink", "brown", "black", "white", "grey")
    private const val BLACK = 8
    private const val WHITE = 9
    private const val GREY = 10

    /** The words search takes for each colour: British and American spellings and a few common others. */
    private val WORDS: Map<String, Int> = run {
        val base = HashMap<String, Int>()
        NAMES.forEachIndexed { i, n -> base[n] = i }
        base["gray"] = GREY; base["violet"] = 5; base["golden"] = 2; base["gold"] = 2; base["navy"] = 4
        base["teal"] = 4; base["cyan"] = 4; base["maroon"] = 0; base["beige"] = 7; base["silver"] = GREY
        val all = HashMap(base)
        for ((k, v) in base) all[k + "s"] = v // "reds", "blues"
        all
    }

    /**
     * How much of a photo must be a colour for it to count: a fifth for a hue, more for black, white and grey, which most
     * photos hold some of.
     */
    fun threshold(index: Int): Int = when (index) {
        BLACK, WHITE, GREY -> 255 * 40 / 100
        else -> 255 * 18 / 100
    }

    /** The colour a folded search word names, or null. */
    fun indexOf(foldedWord: ByteArray): Int? = WORDS[foldedWord.decodeToString()]

    /** §27.2.2's `data` for [img]. Pixels with no colour (fully transparent) are not counted. */
    fun measure(img: ScanArgb): ByteArray {
        val counts = IntArray(NAMES.size)
        var total = 0
        val step = maxOf(1, maxOf(img.width, img.height) / SIDE)
        var y = 0
        while (y < img.height) {
            var x = 0
            while (x < img.width) {
                val p = img.px[y * img.width + x]
                if ((p ushr 24) != 0) {
                    counts[classify(p)]++
                    total++
                }
                x += step
            }
            y += step
        }
        val out = ByteArray(DATA_BYTES)
        out[0] = VERSION
        if (total > 0) for (i in counts.indices) out[1 + i] = ((counts[i] * 255L + total / 2) / total).toInt().coerceIn(0, 255).toByte()
        return out
    }

    /** One pixel's colour, by hue (degrees), saturation and value (each 0..1). */
    fun classify(argb: Int): Int {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val v = max / 255f
        val s = if (max == 0) 0f else (max - min) / max.toFloat()
        if (v < 0.18f) return BLACK
        if (s < 0.16f || (max - min) < 18) return if (v > 0.85f) WHITE else if (v < 0.30f) BLACK else GREY
        val d = (max - min).toFloat()
        var h = when (max) {
            r -> 60f * (((g - b) / d) % 6f)
            g -> 60f * (((b - r) / d) + 2f)
            else -> 60f * (((r - g) / d) + 4f)
        }
        if (h < 0) h += 360f
        // Brown is a dark or muted orange or red.
        if (h < 45f && (v < 0.55f || (s < 0.45f && v < 0.75f))) return 7
        return when {
            h < 15f || h >= 345f -> 0
            h < 40f -> 1
            h < 66f -> 2
            h < 165f -> 3
            h < 255f -> 4
            h < 290f -> 5
            else -> 6
        }
    }

    /** The share (0..255) of colour [index] in [data], or 0 for data that is not version 1. */
    fun share(data: ByteArray, index: Int): Int =
        if (data.size < DATA_BYTES || data[0] != VERSION) 0 else data[1 + index].toInt() and 0xFF
}

/** The id of [ColourModel]'s counting: changes whenever [Colours.classify] or [Colours.SIDE] does, so every photo is measured again. */
const val COLOUR_MODEL_ID = "colours-hsv-64-r1"

/**
 * Finds the colours in each photo (§27.1 kind 3) while the owner has colours on. [pixels] gives a photo's pixels with its
 * longest side at most [side], decoded in the sandbox, or null when it cannot be read now.
 */
class ColourModel(
    private val pixels: (SmartFile, Int) -> ScanArgb?,
    private val side: Int = Colours.SIDE,
) : SmartModel {
    override val kind: Long = SmartShard.KIND_COLOURS
    override val modelId: String = COLOUR_MODEL_ID

    override fun wants(item: ItemV2): Boolean = item.mediaType == ItemV2.MEDIA_PHOTO

    override fun isOn(vault: UnlockedVaultV2): Boolean = vault.coloursOn

    override fun look(file: SmartFile, keepGoing: () -> Boolean): SmartLook {
        val img = pixels(file, side) ?: return SmartLook.Unreadable
        return try {
            if (!keepGoing()) SmartLook.Stopped else SmartLook.Found(Colours.measure(img))
        } finally {
            img.wipe()
        }
    }
}

/**
 * The colours found in one open area's photos, for search: "blue" finds photos that are at least a fifth blue. Filled
 * from the colour shards after an unlock and each commit, wiped at the lock. Any thread.
 */
class ColourWords : com.cairnlabs.core.find.ColourFoundWords {
    private val guard = UseGuard()
    private var shares: Map<ObjectId, ByteArray> = emptyMap()

    /** Replaces everything with copies of [entries] (item id to a shard's `data`); leaves [entries] to the caller. */
    fun load(entries: Map<ObjectId, ByteArray>) {
        val next = entries.filterValues { it.size >= Colours.DATA_BYTES && it[0] == Colours.VERSION }.mapValues { it.value.copyOf() }
        val old = guard.exclusive { shares.also { shares = next } }
        old.values.forEach(VaultCrypto::wipe)
    }

    override fun has(item: ObjectId, foldedWord: ByteArray): Boolean {
        val index = Colours.indexOf(foldedWord) ?: return false
        return guard.exclusive { shares[item]?.let { Colours.share(it, index) >= Colours.threshold(index) } == true }
    }

    override val isEmpty: Boolean get() = guard.exclusive { shares.isEmpty() }

    fun wipe() = load(emptyMap())
}
