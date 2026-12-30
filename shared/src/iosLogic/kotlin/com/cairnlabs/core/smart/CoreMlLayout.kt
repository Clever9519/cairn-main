package com.cairnlabs.core.smart

/**
 * Reading Core ML's outputs on iPhone (2026-12-25) in plain Kotlin, so it is tested on the PC: the models give float16
 * (the export scripts in `tools/` use FLOAT16 precision), and Core ML may lay an array out with strides of its own (a padded
 * last row on the Neural Engine). Everything is read in C order, as ONNX Runtime gives it on Android.
 */
object CoreMlLayout {
    /** An IEEE 754 half-precision number (its 16 bits in the low half of [bits]) as a float. */
    fun halfToFloat(bits: Int): Float {
        val h = bits and 0xFFFF
        val sign = (h ushr 15) and 1
        val exp = (h ushr 10) and 0x1F
        val mant = h and 0x3FF
        val out = when {
            exp == 0 && mant == 0 -> sign shl 31
            exp == 0 -> {
                // Subnormal: shift it up until it is normal.
                var m = mant
                var e = -14
                while (m and 0x400 == 0) {
                    m = m shl 1
                    e--
                }
                (sign shl 31) or ((e + 127) shl 23) or ((m and 0x3FF) shl 13)
            }
            exp == 0x1F -> (sign shl 31) or (0xFF shl 23) or (mant shl 13)
            else -> (sign shl 31) or ((exp - 15 + 127) shl 23) or (mant shl 13)
        }
        return Float.fromBits(out)
    }

    /** How many elements from the first to the last of an array of [shape] laid out by [strides] (in elements). */
    fun span(shape: IntArray, strides: IntArray): Long {
        require(shape.size == strides.size) { "shape and strides differ" }
        if (shape.any { it <= 0 }) return 0
        var last = 0L
        for (d in shape.indices) last += (shape[d] - 1).toLong() * strides[d]
        return last + 1
    }

    /**
     * The strides, in elements, of an array of [shape] that lies in a pixel buffer of [width] by [height] pixels, one element
     * each and [rowElements] from one row to the next; null when that buffer does not hold such an array. As Apple says of
     * `MLMultiArray(pixelBuffer:shape:)`: the last dimension is the width, the others multiplied are the height.
     */
    fun pixelStrides(shape: IntArray, width: Int, height: Int, rowElements: Int): IntArray? {
        if (shape.isEmpty() || shape.any { it <= 0 } || width != shape.last() || rowElements < width) return null
        if (count(shape) != width.toLong() * height || rowElements.toLong() * height > Int.MAX_VALUE) return null
        val out = IntArray(shape.size)
        out[shape.lastIndex] = 1
        var step = rowElements
        for (d in shape.lastIndex - 1 downTo 0) {
            out[d] = step
            step *= shape[d]
        }
        return out
    }

    /** The count of an array of [shape]. */
    fun count(shape: IntArray): Long = shape.fold(1L) { n, s -> n * s }

    /**
     * Every element of an array of [shape] laid out by [strides] into [into], in C order: [read] is given each one's
     * place in elements from the start.
     */
    inline fun cOrder(shape: IntArray, strides: IntArray, into: FloatArray, read: (Int) -> Float) {
        require(shape.size == strides.size && shape.isNotEmpty()) { "shape and strides differ" }
        require(count(shape) == into.size.toLong()) { "wrong size" }
        val dims = shape.size
        val last = dims - 1
        val index = IntArray(dims)
        var out = 0
        var base = 0
        val rows = into.size / shape[last]
        for (r in 0 until rows) {
            val step = strides[last]
            var at = base
            for (i in 0 until shape[last]) {
                into[out++] = read(at)
                at += step
            }
            // The next row: count the index up from the last but one place, like an odometer.
            var d = last - 1
            while (d >= 0) {
                index[d]++
                base += strides[d]
                if (index[d] < shape[d]) break
                base -= index[d] * strides[d]
                index[d] = 0
                d--
            }
        }
    }
}

/**
 * What kind of sound an item holds, as Apple's AudioFile wants the hint (its four-letter type id), for speech to text
 * on iPhone: the vault's own recordings are AAC in ADTS frames, found by their first header; other files by the type
 * they were added with. 0: no hint, AudioFile looks for itself.
 */
object IosSoundKind {
    const val ADTS = 0x61647473 // 'adts', kAudioFileAAC_ADTSType
    const val MP3 = 0x4D504733 // 'MPG3', kAudioFileMP3Type
    const val M4A = 0x6D346166 // 'm4af', kAudioFileM4AType
    const val WAVE = 0x57415645 // 'WAVE', kAudioFileWAVEType
    const val FLAC = 0x666C6163 // 'flac', kAudioFileFLACType
    const val CAF = 0x63616666 // 'caff', kAudioFileCAFType

    fun hint(first: ByteArray, firstLength: Int, mimeType: String): Int {
        val header = com.cairnlabs.core.audio.Adts.HEADER_BYTES
        if (firstLength >= header && com.cairnlabs.core.audio.Adts.frameLength(first) >= header) return ADTS
        return when (mimeType.substringBefore(';').trim().lowercase()) {
            "audio/aac", "audio/aac-adts", "audio/x-aac" -> ADTS
            "audio/mpeg", "audio/mp3" -> MP3
            "audio/mp4", "audio/m4a", "audio/x-m4a" -> M4A
            "audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave" -> WAVE
            "audio/flac", "audio/x-flac" -> FLAC
            "audio/x-caf" -> CAF
            else -> 0
        }
    }
}
