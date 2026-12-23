package com.cairnlabs.core.quality

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.NormRect
import com.cairnlabs.core.engine.v2.PhotoJpegMaker
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import kotlin.math.roundToInt

/** One level on the compare screen: its Drive size and a close-up as it would look. */
data class QualitySample<T>(
    val quality: PhotoQuality,
    /** Bytes this photo would take on Drive at this level; null while it is worked out. */
    val bytes: Long? = null,
    val width: Int = 0,
    val height: Int = 0,
    /** The centre of the photo at this level, decoded; null while loading or when it failed. */
    val closeUp: T? = null,
    /** A copy at this level would not be smaller, so the photo goes as it is. */
    val keepsOriginal: Boolean = false,
    val failed: Boolean = false,
)

/**
 * P34.6: "Compare Drive quality" on a photo. Shows the same centre region of
 * [item] as Original, High quality and Saver, with what each would take on
 * Drive, so the owner can choose with their own photo.
 *
 * Each level is made the way its Drive copy would be ([PhotoQuality]): the
 * whole photo once, for its size, then only the centre at that level's
 * resolution, for the close-up. Every JPEG is wiped as soon as it is read.
 * Work runs on [worker]; results come back on [main]. Nothing is saved.
 */
class QualityCompareModel<T>(
    private val vault: UnlockedVaultV2,
    val item: ItemV2,
    private val maker: PhotoJpegMaker,
    private val decode: (ByteArray) -> T?,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    /** The level the set uses now, shown as chosen. */
    val current: PhotoQuality,
) {
    var samples by mutableStateOf(PhotoQuality.entries.map { QualitySample<T>(it) })
        private set

    var shown by mutableStateOf(current)

    private var closed = false

    init {
        worker {
            for (q in PhotoQuality.entries) {
                if (closed) return@worker
                val sample = runCatching { make(q) }.getOrElse { QualitySample(q, failed = true) }
                main { if (!closed) samples = samples.map { if (it.quality == q) sample else it } }
            }
        }
    }

    /** The screen went: nothing more is posted, and the close-ups are let go. */
    fun close() {
        closed = true
        samples = PhotoQuality.entries.map { QualitySample(it) }
    }

    private fun make(q: PhotoQuality): QualitySample<T> {
        val w = item.width.toInt()
        val h = item.height.toInt()
        val long = maxOf(w, h)
        val edge = q.longEdgeFor(w, h)
        // Its size on Drive, from the whole photo made as the copy would be.
        var bytes = item.plaintextSize
        var outW = w
        var outH = h
        var keeps = q == PhotoQuality.ORIGINAL || !PhotoQuality.copies(item.mimeType)
        if (!keeps) {
            val whole = maker.jpeg(vault, item, NormRect.FULL, edge, q.jpegQuality)
            try {
                if (whole.jpeg.size.toLong() < item.plaintextSize) {
                    bytes = whole.jpeg.size.toLong()
                    outW = whole.width
                    outH = whole.height
                } else {
                    keeps = true
                }
            } finally {
                VaultCrypto.wipe(whole.jpeg)
                whole.thumbnail?.let { VaultCrypto.wipe(it) }
            }
        }
        if (closed) return QualitySample(q)
        // The close-up: the same centre region, at the resolution this level keeps.
        val shownLevel = if (keeps) PhotoQuality.ORIGINAL else q
        val levelEdge = if (shownLevel == PhotoQuality.ORIGINAL) null else edge
        val cropEdge = when {
            levelEdge != null -> (levelEdge * CLOSE_UP).roundToInt().coerceAtLeast(1)
            long > 0 -> (long * CLOSE_UP).roundToInt().coerceAtLeast(1)
            else -> null
        }
        val part = maker.jpeg(vault, item, CENTRE, cropEdge, if (shownLevel == PhotoQuality.ORIGINAL) ORIGINAL_PREVIEW_QUALITY else q.jpegQuality)
        val image = try {
            decode(part.jpeg)
        } finally {
            VaultCrypto.wipe(part.jpeg)
            part.thumbnail?.let { VaultCrypto.wipe(it) }
        }
        return QualitySample(q, bytes, outW, outH, image, keepsOriginal = keeps && q != PhotoQuality.ORIGINAL, failed = image == null)
    }

    companion object {
        /** The close-up is the middle 30% of the photo on each side. */
        const val CLOSE_UP = 0.3f
        val CENTRE = NormRect(0.35f, 0.35f, 0.65f, 0.65f)
        /** The original's close-up is re-encoded near losslessly; its size on Drive is the stored file's. */
        const val ORIGINAL_PREVIEW_QUALITY = 97
    }
}
