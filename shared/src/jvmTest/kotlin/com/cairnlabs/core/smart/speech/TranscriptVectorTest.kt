package com.cairnlabs.core.smart.speech

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.ManifestV2Codec
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.format.v2.SmartState
import com.cairnlabs.core.format.v2.SmartWords
import com.cairnlabs.core.format.v2.carriesSmart
import com.cairnlabs.core.format.v2.textForBackup
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * §27.2.4 and §27.1 field 9's test vectors (`testvectors/smart-speech/`): a recording's transcript as a shard keeps it,
 * and the plain Manifest a backup of an area with speech to text on carries. Run with `VAULT_REGENERATE_VECTORS=1` to
 * write them.
 */
class TranscriptVectorTest {
    @kotlin.test.BeforeTest
    fun setUp() = com.cairnlabs.core.crypto.VaultCrypto.initialize()

    private val dir = File(File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")), "smart-speech")

    private fun segments() = listOf(
        TranscriptSegment("Remember to call the bank.".encodeToByteArray(), 0, 30_000),
        TranscriptSegment("Café at 2,30 on Friday.".encodeToByteArray(), 30_000, 41_250),
    )

    private fun id(b: Int) = ObjectId.of(ByteArray(16) { (b * 16 + it).toByte() })

    /** The vector is frozen with the first model id; the app's own is `r2` since 2026-12-25 (the layout is the same). */
    private fun manifest() = ManifestV2(
        generation = 7,
        items = listOf(ItemV2(id(1), id(2), ItemV2.MEDIA_AUDIO, "audio/aac", 494_000, 1_766_000_000_000, 1_766_000_100_000, durationMs = 41_250)),
        smart = SmartState(shards = listOf(SmartShard(id(3), id(4), SmartShard.KIND_TRANSCRIPTS, "whisper-base.en-int8-r1", 0, 1)), speechOn = true),
    )

    @Test
    fun transcriptDataMatchesTheVector() {
        val file = File(dir, "transcript-data.bin")
        val made = TranscriptData.encode(segments())
        if (System.getenv("VAULT_REGENERATE_VECTORS") == "1") file.writeBytes(made)
        assertContentEquals(file.readBytes(), made)
        val back = TranscriptData.decode(file.readBytes())
        assertEquals(segments().map { it.text.decodeToString() to (it.startMs to it.endMs) }, back.map { it.text.decodeToString() to (it.startMs to it.endMs) })
    }

    @Test
    fun manifestMatchesTheVector() {
        val file = File(dir, "manifest-speech-on.bin")
        val made = ManifestV2Codec.encode(manifest())
        if (System.getenv("VAULT_REGENERATE_VECTORS") == "1") file.writeBytes(made)
        assertContentEquals(file.readBytes(), made)
        val back = ManifestV2Codec.decode(file.readBytes())
        assertEquals(9, file.readBytes()[1].toInt(), "schema_version 9")
        assertTrue(back.smart!!.speechOn)
        assertEquals(listOf(SmartShard.KIND_TRANSCRIPTS), back.smart!!.shards.map { it.kind })
    }

    @Test
    fun theReaderDropsBadSegmentsAndKeepsTheRest() {
        val good = TranscriptSegment("ok".encodeToByteArray(), 1000, 2000)
        // The writer leaves out what the reader would drop: empty, too long, ending before it starts, out of order.
        val written = TranscriptData.encode(
            listOf(
                TranscriptSegment(ByteArray(0), 0, 10),
                good,
                TranscriptSegment(ByteArray(TranscriptData.MAX_TEXT_BYTES + 1) { 'a'.code.toByte() }, 2000, 3000),
                TranscriptSegment("back".encodeToByteArray(), 3000, 2500),
                TranscriptSegment("earlier".encodeToByteArray(), 500, 600),
                TranscriptSegment("next".encodeToByteArray(), 2000, 2500),
            ),
        )
        assertEquals(listOf("ok", "next"), TranscriptData.decode(written).map { it.text.decodeToString() })
        // Hand-made protobuf with a bad segment between two good ones: field 1, length, then text, start, end.
        fun seg(text: String, start: Int, end: Int): ByteArray {
            val t = text.encodeToByteArray()
            val body = byteArrayOf(0x0A, t.size.toByte()) + t + byteArrayOf(0x10, start.toByte(), 0x18, end.toByte())
            return byteArrayOf(0x0A, body.size.toByte()) + body
        }
        val raw = seg("a", 1, 2) + seg("", 3, 4) + seg("b", 9, 5) + seg("c", 10, 20)
        assertEquals(listOf("a", "c"), TranscriptData.decode(raw).map { it.text.decodeToString() })
        assertTrue(TranscriptData.decode(byteArrayOf(0x0A, 0x7F, 1)).isEmpty(), "does not parse: nothing")
        assertEquals(0, TranscriptData.encode(emptyList()).size, "nothing said: empty data")
    }

    @Test
    fun theSwitchAndTheTranscriptsGoInEveryBackupAndDriveRecord() {
        val m = manifest().smart!!
        val kept = assertNotNull(m.textForBackup())
        assertTrue(kept.speechOn && kept.shards.single().kind == SmartShard.KIND_TRANSCRIPTS)
        assertTrue(kept.carriesSmart)
        assertTrue(SmartShard.KIND_TRANSCRIPTS in SmartShard.CARRIED)
        // A Drive device's words record carries field 9 and the shard.
        val back = assertNotNull(SmartWords.decode(SmartWords.encode(kept)))
        assertTrue(back.speechOn)
        assertEquals(kept.shards, back.shards)
        // Off: nothing of it is carried.
        assertEquals(null, m.copy(speechOn = false).textForBackup()?.shards?.takeIf { it.isNotEmpty() })
        assertEquals("1:05", transcriptTime(65_400))
        assertEquals("1:02:05", transcriptTime(3_725_000))
    }
}
