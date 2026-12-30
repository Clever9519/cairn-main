@file:OptIn(ExperimentalSerializationApi::class)

package com.cairnlabs.core.smart.speech

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.v2.SmartShardCodec
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber

/** One piece of what was said: its text (UTF-8, the caller's to wipe) and where it lies in the recording. */
class TranscriptSegment(val text: ByteArray, val startMs: Long, val endMs: Long) {
    fun wipe() = VaultCrypto.wipe(text)
}

/**
 * What a transcript shard (§27.1 kind 4) says of one recording: its `data` (§27.2.4). A protobuf `Transcript` with no
 * version of its own, since the shard's model id fixes it: 1 `segments` repeated `Segment`, in order, each 1 `text`
 * bytes (UTF-8, 1 to [MAX_TEXT_BYTES]), 2 `start_ms` uint32, 3 `end_ms` uint32.
 *
 * The writer keeps whole segments in order while they fit in [SmartShardCodec.MAX_ENTRY_BYTES], at most [MAX_SEGMENTS].
 * The reader takes at most [MAX_SEGMENTS] and drops a segment whose text is empty or too long, or that ends before it
 * starts or starts before the one before it; `data` that does not parse reads as nothing said.
 */
object TranscriptData {
    const val MAX_SEGMENTS = 2000
    const val MAX_TEXT_BYTES = 1024
    private const val UINT32_MAX = 0xFFFF_FFFFL

    private val protoBuf = ProtoBuf { encodeDefaults = false }

    @Serializable
    private class WireSegment(
        @ProtoNumber(1) val text: ByteArray? = null,
        @ProtoNumber(2) val startMs: Long = 0,
        @ProtoNumber(3) val endMs: Long = 0,
    )

    @Serializable
    private class WireTranscript(@ProtoNumber(1) val segments: List<WireSegment> = emptyList())

    /** [segments] as `data`; empty when there are none (nothing was said). The caller wipes the result. */
    fun encode(segments: List<TranscriptSegment>): ByteArray {
        val kept = ArrayList<WireSegment>()
        var size = 0
        var last = 0L
        for (s in segments) {
            if (kept.size >= MAX_SEGMENTS) break
            if (!good(s.text.size, s.startMs, s.endMs, last)) continue
            val cost = cost(s)
            if (size + cost > SmartShardCodec.MAX_ENTRY_BYTES) break
            kept += WireSegment(s.text, s.startMs, s.endMs)
            size += cost
            last = s.startMs
        }
        if (kept.isEmpty()) return ByteArray(0)
        return protoBuf.encodeToByteArray(WireTranscript.serializer(), WireTranscript(kept))
    }

    /** A segment costs its text, two numbers of up to five bytes and the field headers. */
    private fun cost(s: TranscriptSegment) = s.text.size + 2 * 5 + 8

    /** Whether [encode] keeps all of [segments]. */
    fun fits(segments: List<TranscriptSegment>): Boolean =
        segments.size <= MAX_SEGMENTS && segments.sumOf(::cost) <= SmartShardCodec.MAX_ENTRY_BYTES

    /** The segments in [data]; none if it does not parse. Each text is the caller's to wipe. */
    fun decode(data: ByteArray): List<TranscriptSegment> {
        if (data.isEmpty() || data.size > SmartShardCodec.MAX_ENTRY_BYTES) return emptyList()
        val wire = try {
            protoBuf.decodeFromByteArray(WireTranscript.serializer(), data)
        } catch (_: Exception) {
            return emptyList()
        }
        val out = ArrayList<TranscriptSegment>()
        var last = 0L
        for (w in wire.segments) {
            val text = w.text ?: continue
            if (out.size < MAX_SEGMENTS && good(text.size, w.startMs, w.endMs, last)) {
                out += TranscriptSegment(text, w.startMs, w.endMs)
                last = w.startMs
            } else {
                VaultCrypto.wipe(text)
            }
        }
        return out
    }

    private fun good(bytes: Int, start: Long, end: Long, last: Long) =
        bytes in 1..MAX_TEXT_BYTES && start in 0..UINT32_MAX && end in start..UINT32_MAX && start >= last
}

/** One segment as "Show text" shows it: a String, made only while the vault is open and the screen is shown. */
class TranscriptLine(val startMs: Long, val endMs: Long, val text: String)

/** What "Show text" shows for a recording: its lines, and whether it has been read at all. */
class TranscriptShown(val lines: List<TranscriptLine>, val read: Boolean)

/** "1:05" or "1:02:05", for a line's start. */
fun transcriptTime(ms: Long): String {
    val s = ms / 1000
    val h = s / 3600
    val m = (s / 60) % 60
    val sec = (s % 60).toString().padStart(2, '0')
    return if (h > 0) "$h:${m.toString().padStart(2, '0')}:$sec" else "$m:$sec"
}
