package com.cairnlabs.core.smart.text

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import platform.posix.memset
import platform.zlib.ZLIB_VERSION
import platform.zlib.Z_NO_FLUSH
import platform.zlib.Z_OK
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit_
import platform.zlib.z_stream

/**
 * iOS's zlib (`platform.zlib`, the system's libz), as the JVM actual uses `java.util.zip`: a PDF's Flate stream, from
 * [from] to [to] of [data], at most [maxOut] bytes. Every output buffer it lets go is zero-filled. Null when nothing came.
 */
@OptIn(ExperimentalForeignApi::class)
internal actual fun pdfInflate(data: ByteArray, from: Int, to: Int, maxOut: Int): ByteArray? {
    if (from < 0 || to > data.size || to <= from || maxOut <= 0) return null
    var out = ByteArray(minOf(maxOut, maxOf(1024, (to - from) * 4)))
    var n = 0
    memScoped {
        val zs = alloc<z_stream>()
        memset(zs.ptr, 0, sizeOf<z_stream>().convert())
        if (inflateInit_(zs.ptr, ZLIB_VERSION, sizeOf<z_stream>().toInt()) != Z_OK) {
            out.fill(0)
            return null
        }
        try {
            data.usePinned { input ->
                zs.next_in = input.addressOf(from).reinterpret()
                zs.avail_in = (to - from).convert()
                while (n < maxOut) {
                    if (n == out.size) {
                        val bigger = out.copyOf(minOf(maxOut, out.size * 2))
                        out.fill(0)
                        out = bigger
                    }
                    val room = out.size - n
                    val rc = out.usePinned { o ->
                        zs.next_out = o.addressOf(n).reinterpret()
                        zs.avail_out = room.convert()
                        val r = inflate(zs.ptr, Z_NO_FLUSH)
                        n += room - zs.avail_out.toInt()
                        r
                    }
                    // Done, broken data, or no progress (needs more input or a dictionary): stop with what came.
                    if (rc != Z_OK) break
                    if (zs.avail_in.toInt() == 0 && n < out.size) break
                }
            }
        } finally {
            inflateEnd(zs.ptr)
        }
    }
    if (n == 0) {
        out.fill(0)
        return null
    }
    if (n == out.size) return out
    return out.copyOf(n).also { out.fill(0) }
}
