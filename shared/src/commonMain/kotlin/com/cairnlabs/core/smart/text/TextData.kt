@file:OptIn(ExperimentalSerializationApi::class)

package com.cairnlabs.core.smart.text

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.v2.SmartShardCodec
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.protobuf.ProtoPacked

/**
 * What a text shard (§27.1 kind 1) says of one picture: its `data` (§27.2.1). A protobuf with no version of its own, since
 * the shard's model id fixes the layout: repeated `Line` (field 1), each 1 `text` bytes (UTF-8), 2 `corners` packed
 * uint32 (eight numbers, x and y from 0 to 65535 clockwise from the line's top left), 3 `confidence` uint32 (0 to 100).
 *
 * The writer keeps whole lines in reading order while they fit in [SmartShardCodec.MAX_ENTRY_BYTES]. The reader takes
 * at most [MAX_LINES] lines of at most [MAX_LINE_BYTES] each; corners out of range or not eight are dropped with their
 * line; an entry that does not parse reads as no text.
 */
object TextData {
    const val MAX_LINES = 2000
    const val MAX_LINE_BYTES = 1024

    private val protoBuf = ProtoBuf { encodeDefaults = false }

    @Serializable
    private class WireLine(
        @ProtoNumber(1) val text: ByteArray? = null,
        @ProtoNumber(2) @ProtoPacked val corners: List<Int> = emptyList(),
        @ProtoNumber(3) val confidence: Int = 0,
    )

    @Serializable
    private class WireText(@ProtoNumber(1) val lines: List<WireLine> = emptyList())

    /** [lines] as `data`; empty when there are none (the model looked and found nothing). The caller wipes the result. */
    fun encode(lines: List<ReadLine>): ByteArray {
        if (lines.isEmpty()) return ByteArray(0)
        val kept = ArrayList<WireLine>()
        var size = 0
        for (line in lines) {
            if (line.text.isEmpty() || line.text.size > MAX_LINE_BYTES || kept.size >= MAX_LINES) continue
            // A line costs its text, eight corners of up to three bytes, the confidence and the field headers.
            val cost = line.text.size + 8 * 3 + 2 + 12
            if (size + cost > SmartShardCodec.MAX_ENTRY_BYTES) break
            kept += WireLine(line.text, line.corners.toList(), line.confidence)
            size += cost
        }
        return protoBuf.encodeToByteArray(WireText.serializer(), WireText(kept))
    }

    /** The lines in [data]; none if it does not parse. Each line's text is the caller's to wipe. */
    fun decode(data: ByteArray): List<ReadLine> {
        if (data.isEmpty() || data.size > SmartShardCodec.MAX_ENTRY_BYTES) return emptyList()
        val wire = try {
            protoBuf.decodeFromByteArray(WireText.serializer(), data)
        } catch (e: Exception) {
            return emptyList()
        }
        val out = ArrayList<ReadLine>()
        for (w in wire.lines) {
            val text = w.text ?: continue
            val ok = out.size < MAX_LINES && text.isNotEmpty() && text.size <= MAX_LINE_BYTES &&
                w.corners.size == 8 && w.corners.all { it in 0..65535 } && w.confidence in 0..100
            if (ok) out += ReadLine(text, w.corners.toIntArray(), w.confidence) else VaultCrypto.wipe(text)
        }
        return out
    }
}
