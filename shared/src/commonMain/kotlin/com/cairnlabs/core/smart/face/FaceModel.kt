package com.cairnlabs.core.smart.face

import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.facesOn
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.scan.ScanArgb
import com.cairnlabs.core.smart.ModelNotLoaded
import com.cairnlabs.core.smart.SmartFile
import com.cairnlabs.core.smart.SmartLook
import com.cairnlabs.core.smart.SmartModel
import kotlin.math.roundToInt

/**
 * The two face models (Owner 2026-12-25): YuNet finds faces, AuraFace turns each, aligned to 112 × 112, into 512
 * numbers whose closeness says how alike two faces are. Both run only on the phone, and throw [ModelNotLoaded] when their
 * file would not open.
 */
interface FaceModels : AutoCloseable {
    /** YuNet on one input from [YuNet.prepare]. */
    fun detect(input: FloatArray): YuNetOutputs

    /** AuraFace on one crop from [FaceAlign.crop]: its [FaceData.DIM] numbers, not yet made unit. */
    fun embed(face: FloatArray): FloatArray

    override fun close() {}
}

/**
 * The id of face grouping's models and preparation (§27.2.5): YuNet 2023mar and AuraFace v1 at half precision, the
 * picture at most 1280, faces from 0.8 and 40 pixels wide, ArcFace's alignment. A change reads every photo again (§27.3).
 */
const val FACE_MODEL_ID = "yunet2023mar-auraface1-fp16-r1"

/**
 * Face grouping's model (§27.1 kind 5) while the owner has it on. [pixels] gives a photo's pixels, upright, its longest
 * side at most the side asked, decoded in the sandbox, or null when it cannot be read now. [loadModels] gives both
 * models, each opened on first use, again after [rest]; null: they cannot run on this phone now.
 */
class FaceModel(
    private val loadModels: () -> FaceModels?,
    private val pixels: (SmartFile, Int) -> ScanArgb?,
) : SmartModel {
    override val kind: Long = SmartShard.KIND_FACES
    override val modelId: String = FACE_MODEL_ID
    private var models: FaceModels? = null
    private var failed = false

    override fun wants(item: ItemV2): Boolean = item.mediaType == ItemV2.MEDIA_PHOTO

    override fun isOn(vault: UnlockedVaultV2): Boolean = vault.facesOn

    override fun look(file: SmartFile, keepGoing: () -> Boolean): SmartLook {
        val m = models() ?: return SmartLook.NoModel
        val img = pixels(file, READ_SIDE) ?: return SmartLook.Unreadable
        val found = ArrayList<FoundFace>()
        try {
            val boxed = YuNet.prepare(img)
            val out = try { m.detect(boxed.input) } finally { boxed.input.fill(0f) }
            val detections = try { YuNet.decode(out) } finally { (out.cls + out.obj + out.bbox + out.kps).forEach { it.fill(0f) } }
            val faces = detections.mapNotNull { d -> place(d, boxed, img) }.sortedByDescending { it.second.area }.take(FaceData.MAX_FACES)
            for ((d, box) in faces) {
                if (!keepGoing()) return SmartLook.Stopped
                val lm = FloatArray(10) { k -> if (k % 2 == 0) d.landmarks[k] / boxed.scaleX else d.landmarks[k] / boxed.scaleY }
                val crop = FaceAlign.crop(img, FaceAlign.similarity(lm))
                val v = try { m.embed(crop) } finally { crop.fill(0f) }
                if (v.size != FaceData.DIM) { v.fill(0f); return SmartLook.Unreadable }
                found += FoundFace(box.x, box.y, box.w, box.h, box.score, FaceData.normalise(v))
            }
            return SmartLook.Found(FaceData.encode(found))
        } catch (_: ModelNotLoaded) {
            failed = true
            return SmartLook.NoModel
        } finally {
            img.wipe()
            found.forEach { it.wipe() }
        }
    }

    private class Box(val x: Int, val y: Int, val w: Int, val h: Int, val score: Int) {
        val area: Long get() = w.toLong() * h
    }

    /** [d]'s box in the picture over 0 to 65535, or null when it is under [MIN_FACE_PX] wide there. */
    private fun place(d: Detection, boxed: YuNet.Letterbox, img: ScanArgb): Pair<Detection, Box>? {
        val x0 = (d.x / boxed.scaleX).coerceIn(0f, img.width.toFloat())
        val x1 = ((d.x + d.w) / boxed.scaleX).coerceIn(0f, img.width.toFloat())
        val y0 = (d.y / boxed.scaleY).coerceIn(0f, img.height.toFloat())
        val y1 = ((d.y + d.h) / boxed.scaleY).coerceIn(0f, img.height.toFloat())
        if (x1 - x0 < MIN_FACE_PX) return null
        fun q(v: Float, side: Int) = (v / side * FaceData.BOX_MAX).roundToInt().coerceIn(0, FaceData.BOX_MAX)
        val qx = q(x0, img.width); val qy = q(y0, img.height)
        val qw = q(x1, img.width) - qx; val qh = q(y1, img.height) - qy
        if (qw <= 0 || qh <= 0) return null
        return d to Box(qx, qy, qw, qh, (d.score * 100).roundToInt().coerceIn(0, 100))
    }

    private fun models(): FaceModels? {
        if (failed) return null
        models?.let { return it }
        val loaded = runCatching { loadModels() }.getOrNull()
        if (loaded == null) failed = true else models = loaded
        return loaded
    }

    override fun close() {
        rest()
        // Models that would not load are tried again after the next unlock.
        failed = false
    }

    /**
     * No photo left to read in this run (review fix 2026-12-25): the sessions go, so about 260 MB of native memory
     * (AuraFace's weights and its working memory) is not held while idle; the next photo opens them again (a second or so).
     */
    override fun rest() {
        runCatching { models?.close() }
        models = null
    }

    companion object {
        /** The picture is decoded once, at most this long on its longest side. */
        const val READ_SIDE = 1280

        /** A face narrower than this in the decoded picture is left out: too small to tell people apart. */
        const val MIN_FACE_PX = 40f
    }
}

/** The People page's round face pictures, cut in memory from a decoded photo (§27.2.5's box), or from its preview. */
object FaceCrop {
    /**
     * [square] in the item's preview, for a photo whose file is not on this phone. A preview is not the whole photo but
     * the square cut from its middle ([com.cairnlabs.core.media.ThumbnailFit]), here [side] across, so [face] is placed in
     * the photo of [width] × [height] first. Null when the photo's size is not known, or when the face is not wholly in
     * that square: then there is nothing to show.
     */
    fun squareInPreview(face: FaceRef, width: Long, height: Long, side: Int): FloatArray? {
        if (face.isWhole) return if (side > 0) floatArrayOf(0f, 0f, side.toFloat()) else null
        if (width <= 0 || height <= 0 || width > MAX_SIDE || height > MAX_SIDE || side <= 0) return null
        val w = width.toFloat(); val h = height.toFloat()
        val short = minOf(w, h)
        val left = (w - short) / 2; val top = (h - short) / 2
        val x0 = face.x.toFloat() / FaceData.BOX_MAX * w - left
        val y0 = face.y.toFloat() / FaceData.BOX_MAX * h - top
        val x1 = x0 + face.w.toFloat() / FaceData.BOX_MAX * w
        val y1 = y0 + face.h.toFloat() / FaceData.BOX_MAX * h
        // Half a preview pixel over the edge is rounding, not a face cut off.
        val slack = short / side / 2
        if (x0 < -slack || y0 < -slack || x1 > short + slack || y1 > short + slack) return null
        val box = square(face, width.toInt(), height.toInt())
        val scale = side / short
        // Inside the preview's square too, which is smaller than the photo [square] kept the box in.
        val room = maxOf(0f, short - box[2])
        return floatArrayOf((box[0] - left).coerceIn(0f, room) * scale, (box[1] - top).coerceIn(0f, room) * scale, maxOf(1f, box[2] * scale))
    }

    /** No picture the app opens is longer than this. */
    private const val MAX_SIDE = 1_000_000L

    /**
     * A square around [face]'s box, [MARGIN] times its longer side (the middle for [FaceRef.whole]), in a picture of
     * [width] × [height]: x, y, side. It stays inside the picture: near an edge it moves in, and it is never larger
     * than the shorter side, so the round picture has no empty strip.
     */
    fun square(face: FaceRef, width: Int, height: Int): FloatArray {
        if (face.isWhole) {
            val short = minOf(width, height)
            return floatArrayOf((width - short) / 2f, (height - short) / 2f, maxOf(1f, short.toFloat()))
        }
        val cx = (face.x + face.w / 2f) / FaceData.BOX_MAX * width
        val cy = (face.y + face.h / 2f) / FaceData.BOX_MAX * height
        val around = maxOf(face.w / FaceData.BOX_MAX.toFloat() * width, face.h / FaceData.BOX_MAX.toFloat() * height) * MARGIN
        val side = maxOf(1f, minOf(around, width.toFloat(), height.toFloat()))
        return floatArrayOf((cx - side / 2).coerceIn(0f, maxOf(0f, width - side)), (cy - side / 2).coerceIn(0f, maxOf(0f, height - side)), side)
    }

    /** [box] from [img] into [out] ([size] × [size] ARGB), bilinear; past the picture's edge the edge pixel goes on. */
    fun draw(img: ScanArgb, box: FloatArray, out: IntArray, size: Int) {
        val step = box[2] / size
        for (y in 0 until size) for (x in 0 until size) {
            val sx = box[0] + (x + 0.5f) * step - 0.5f
            val sy = box[1] + (y + 0.5f) * step - 0.5f
            val x0 = kotlin.math.floor(sx).toInt(); val y0 = kotlin.math.floor(sy).toInt()
            val fx = sx - x0; val fy = sy - y0
            var argb = 0xFF shl 24
            for (c in 0 until 3) {
                val shift = 16 - 8 * c
                // A box at the edge samples up to half a pixel outside: blending that with black drew a dark rim.
                fun ch(px: Int, py: Int): Float =
                    ((img.px[py.coerceIn(0, img.height - 1) * img.width + px.coerceIn(0, img.width - 1)] shr shift) and 0xFF).toFloat()
                val v = (ch(x0, y0) * (1 - fx) + ch(x0 + 1, y0) * fx) * (1 - fy) + (ch(x0, y0 + 1) * (1 - fx) + ch(x0 + 1, y0 + 1) * fx) * fy
                argb = argb or (v.roundToInt().coerceIn(0, 255) shl shift)
            }
            out[y * size + x] = argb
        }
    }

    const val MARGIN = 1.5f
}
