package com.cairnlabs.core.smart.text

import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** `java.util.zip` (the platform's zlib). Every buffer that held output and is let go is zero-filled. */
internal actual fun pdfInflate(data: ByteArray, from: Int, to: Int, maxOut: Int): ByteArray? {
    if (from < 0 || to > data.size || to <= from || maxOut <= 0) return null
    val inflater = Inflater()
    var out = ByteArray(minOf(maxOut, maxOf(1024, (to - from) * 4)))
    var n = 0
    try {
        inflater.setInput(data, from, to - from)
        while (!inflater.finished() && n < maxOut) {
            if (n == out.size) {
                val bigger = out.copyOf(minOf(maxOut, out.size * 2))
                out.fill(0)
                out = bigger
            }
            val got = try {
                inflater.inflate(out, n, out.size - n)
            } catch (e: DataFormatException) {
                break
            }
            if (got == 0) break // needs more input, a dictionary, or is done
            n += got
        }
    } finally {
        inflater.end()
    }
    if (n == 0) {
        out.fill(0)
        return null
    }
    if (n == out.size) return out
    return out.copyOf(n).also { out.fill(0) }
}
