package com.cairnlabs.core.smart.face

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * One face in a photo (§27.2.5): its box over 0 to 65535 of the picture after its EXIF turn, the finder's [score]
 * (0 to 100), and its face vector as a unit vector of [FaceData.DIM]. [wipe] zero-fills the vector.
 */
class FoundFace(val x: Int, val y: Int, val w: Int, val h: Int, val score: Int, val vector: FloatArray) {
    val area: Long get() = w.toLong() * h

    fun wipe() = vector.fill(0f)
}

/**
 * §27.2.5's `data`: `u8 version 1 ‖ u8 count ‖ per face: 4 × u16 box (x, y, w, h) ‖ u8 score ‖ f32 scale ‖ 512 × i8`,
 * little-endian, at most [MAX_FACES] faces, largest first; each vector component is `i8 × scale / 127` (as §27.2.3).
 * Empty data: the model looked and found no face.
 */
object FaceData {
    const val VERSION: Byte = 1
    const val MAX_FACES = 20
    const val DIM = 512
    const val BOX_MAX = 65535
    const val FACE_BYTES = 8 + 1 + 4 + DIM

    /** [faces] as `data`: the valid ones, largest first, at most [MAX_FACES]; empty when none. The caller wipes the result. */
    fun encode(faces: List<FoundFace>): ByteArray {
        val kept = faces.filter(::valid).sortedByDescending { it.area }.take(MAX_FACES)
        if (kept.isEmpty()) return ByteArray(0)
        val out = ByteArray(2 + kept.size * FACE_BYTES)
        out[0] = VERSION
        out[1] = kept.size.toByte()
        var at = 2
        for (f in kept) {
            for (v in intArrayOf(f.x, f.y, f.w, f.h)) {
                out[at++] = (v and 0xFF).toByte()
                out[at++] = (v ushr 8).toByte()
            }
            out[at++] = f.score.toByte()
            var max = 0f
            for (x in f.vector) max = maxOf(max, abs(x))
            val bits = max.toRawBits()
            for (i in 0 until 4) out[at++] = (bits ushr (8 * i)).toByte()
            for (x in f.vector) out[at++] = if (max > 0f) (x / max * 127f).roundToInt().coerceIn(-127, 127).toByte() else 0
        }
        return out
    }

    /**
     * The faces in [data], each vector made unit again. Empty for empty data, another version, a count over [MAX_FACES]
     * or a length that does not match; a face with a box that leaves the picture or is empty, a score over 100, a scale
     * outside (0, [MAX_SCALE]], or a vector that is not [usable] once made unit is dropped, so hostile data never gives a
     * NaN that would join every group. [data] stays the caller's to wipe.
     */
    fun decode(data: ByteArray): List<FoundFace> {
        if (data.size < 2 || data[0] != VERSION) return emptyList()
        val count = data[1].toInt() and 0xFF
        if (count == 0 || count > MAX_FACES || data.size != 2 + count * FACE_BYTES) return emptyList()
        val out = ArrayList<FoundFace>(count)
        var at = 2
        repeat(count) {
            fun u16(): Int = (data[at++].toInt() and 0xFF) or ((data[at++].toInt() and 0xFF) shl 8)
            val x = u16(); val y = u16(); val w = u16(); val h = u16()
            val score = data[at++].toInt() and 0xFF
            var bits = 0
            for (i in 0 until 4) bits = bits or ((data[at++].toInt() and 0xFF) shl (8 * i))
            val scale = Float.fromBits(bits)
            val scaleOk = scale > 0f && scale <= MAX_SCALE
            val v = FloatArray(DIM) { if (scaleOk) data[at + it] * scale / 127f else 0f }
            at += DIM
            val face = FoundFace(x, y, w, h, score, normalise(v))
            if (scaleOk && usable(face.vector) && valid(face)) out += face else face.wipe()
        }
        return out
    }

    private fun valid(f: FoundFace) = f.vector.size == DIM && f.w > 0 && f.h > 0 && f.x >= 0 && f.y >= 0 &&
        f.x + f.w <= BOX_MAX && f.y + f.h <= BOX_MAX && f.score in 0..100

    /**
     * The largest scale a reader takes: [encode] writes the largest component of a unit vector, at most 1, and 1.01 leaves
     * room for rounding. A scale of 0 (a vector of zeros) says nothing about a face.
     */
    const val MAX_SCALE = 1.01f

    /** [v] is [DIM] finite numbers that are not all 0: a face vector a comparison can use. */
    fun usable(v: FloatArray): Boolean {
        if (v.size != DIM) return false
        var any = false
        for (x in v) {
            if (!x.isFinite()) return false
            if (x != 0f) any = true
        }
        return any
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
