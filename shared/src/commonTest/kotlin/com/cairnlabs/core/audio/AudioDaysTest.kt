package com.cairnlabs.core.audio

import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.gallery.GalleryArrange
import com.cairnlabs.core.media.NotCleanedException
import com.cairnlabs.core.media.ShareCleaner
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** P18.1: the Audio tab's grouping and names, ADTS framing, and how recordings share and stay off the Photos tab. */
class AudioDaysTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun item(createdAt: Long, type: Long = ItemV2.MEDIA_AUDIO, id: Int = createdAt.toInt()) = ItemV2(
        id = ObjectId.of(ByteArray(16) { (id + it).toByte() }), thumbId = ObjectId.of(ByteArray(16) { 0x7f }), mediaType = type,
        mimeType = if (type == ItemV2.MEDIA_AUDIO) "audio/aac" else "image/jpeg", plaintextSize = 10,
        createdAt = createdAt, addedAt = createdAt, width = 0, height = 0, durationMs = 1_000,
        albumIds = emptyList(), modifiedOnImport = false,
    )

    // 2026-11-14 21:14 UTC.
    private val now = 1_794_690_840_000L
    private val day = 86_400_000L

    @Test
    fun aSoundFileAddedFromThePhoneKeepsItsOwnName() {
        assertEquals("Voice note.m4a", AudioDays.nameOf("  Voice note.m4a ", now, 0))
        assertEquals("Recording 14 Nov, 21:14", AudioDays.nameOf("", now, 0), "a recording has none")
        assertEquals("Recording 14 Nov, 21:14", AudioDays.nameOf("   ", now, 0))
    }

    @Test
    fun aTypedNameIsCleanedAndAnEmptyOneMeansTheAutomaticName() {
        assertEquals("", AudioDays.cleanName(""))
        assertEquals("", AudioDays.cleanName("   \n "))
        assertEquals("Anna's call", AudioDays.cleanName("  Anna's call "))
        assertEquals("ab", AudioDays.cleanName("a‮b\u0007"), "bidi and control characters go")
        assertEquals(255, AudioDays.cleanName("x".repeat(400)).length)
    }

    @Test
    fun theAutomaticNameIsTheDayAndTime() {
        assertEquals("Recording 14 Nov, 21:14", AudioDays.label(now, 0))
        // IST is 5 h 30 ahead: the same moment is the next morning there.
        assertEquals("Recording 15 Nov, 02:44", AudioDays.label(now, 19_800_000))
        assertEquals("Recording 1 Jan, 00:00", AudioDays.label(0, 0))
        assertEquals("Recording 31 Dec, 23:59", AudioDays.label(-60_000, 0))
    }

    @Test
    fun recordingsAreGroupedTodayYesterdayAndEarlierNewestFirst() {
        val items = listOf(
            item(now - 2 * day), item(now - 60_000), item(now - day), item(now - 30 * day), item(now - 1_000),
            item(now - 5_000, type = ItemV2.MEDIA_PHOTO),
        )
        val groups = AudioDays.group(AudioDays.recordings(items), now, { 0 })
        assertEquals(listOf("Today", "Yesterday", "Earlier"), groups.map { it.label })
        assertEquals(listOf(now - 1_000, now - 60_000), groups[0].items.map { it.createdAt })
        assertEquals(listOf(now - day), groups[1].items.map { it.createdAt })
        assertEquals(listOf(now - 2 * day, now - 30 * day), groups[2].items.map { it.createdAt })
    }

    @Test
    fun daysFollowThePhonesTimeZoneAndEmptyGroupsAreLeftOut() {
        // 21:14 UTC is already the 15th in IST (02:44).
        val ist = { _: Long -> 19_800_000 }
        val groups = AudioDays.group(listOf(item(now - 4_440_000)), now, ist) // 20:00 UTC = 01:30 IST on the 15th
        assertEquals(listOf("Today"), groups.map { it.label })
        val earlier = AudioDays.group(listOf(item(now - 21 * 3_600_000L)), now, ist) // 00:14 UTC on the 14th = 05:44 IST on the 14th
        assertEquals(listOf("Yesterday"), earlier.map { it.label })
        assertTrue(AudioDays.group(emptyList(), now, ist).isEmpty())
    }

    @Test
    fun durationsReadAsMinutesAndSeconds() {
        assertEquals("0:00", AudioDays.duration(0))
        assertEquals("0:05", AudioDays.duration(4_600))
        assertEquals("1:01", AudioDays.duration(61_250))
        assertEquals("1:02:05", AudioDays.duration(3_725_000))
    }

    @Test
    fun recordingsAreNeverOnThePhotosTab() {
        val photo = item(1, type = ItemV2.MEDIA_PHOTO)
        val video = item(2, type = ItemV2.MEDIA_VIDEO)
        val audio = item(3)
        assertEquals(listOf(photo, video), GalleryArrange.scope(listOf(photo, audio, video), null))
    }

    @Test
    fun waveformBarsTakeTheLoudestOfEachStretch() {
        val levels = FloatArray(160) { if (it == 7) 1f else 0.1f }
        val bars = WaveformBars.of(levels, 80)
        assertEquals(80, bars.size)
        assertEquals(1f, bars[3])
        assertEquals(0.1f, bars[0])
        // Fewer readings than bars: each reading is repeated, nothing breaks.
        assertEquals(listOf(0.2f, 0.2f, 0.9f, 0.9f), WaveformBars.of(floatArrayOf(0.2f, 0.9f), 4).toList())
        assertEquals(0f, WaveformBars.of(FloatArray(0), 4).sum())
    }

    @Test
    fun anAdtsHeaderStatesItsFrameLength() {
        val header = ByteArray(Adts.HEADER_BYTES)
        for (payload in listOf(0, 1, 371, 512, 8_184)) {
            Adts.header(payload, header)
            assertEquals(payload + 7, Adts.frameLength(header))
            assertEquals(0xFF.toByte(), header[0])
            // Profile LC (1 in ADTS), 48 kHz (index 3), mono.
            assertEquals(0x4C, header[2].toInt() and 0xFC)
        }
        assertFailsWith<IllegalArgumentException> { Adts.header(8_185, header) }
        assertEquals(-1, Adts.frameLength(ByteArray(7)))
    }

    private fun adtsStream(vararg payloads: Int): ByteArray {
        val out = ArrayList<Byte>()
        for ((i, n) in payloads.withIndex()) {
            val frame = ByteArray(n + 7) { (i * 31 + it).toByte() }
            Adts.header(n, frame)
            out += frame.toList()
        }
        return out.toByteArray()
    }

    @Test
    fun aRecordingIsSharedAsItIsOnlyIfItIsAllAdtsFrames() {
        assertEquals("audio/aac" to "aac", ShareCleaner.sharedType("audio/aac"))
        val stream = adtsStream(500, 380, 512, 1)
        val out = MemorySink()
        ShareCleaner.clean("audio/aac", MemorySource(stream), out)
        assertContentEquals(stream, out.toByteArray())

        for (bad in listOf(stream + byteArrayOf(1, 2, 3), byteArrayOf(0x49, 0x44, 0x33) + stream, stream.copyOf(stream.size - 1), ByteArray(0))) {
            assertFailsWith<NotCleanedException> { ShareCleaner.clean("audio/aac", MemorySource(bad), MemorySink()) }
        }
    }
}
