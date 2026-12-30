package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.MalformedManifestException
import com.cairnlabs.core.format.ObjectId
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** §27.1 and §27.2: manifest schema 9 and a shard's plaintext. */
class SmartIndexFormatTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun id(n: Int) = ObjectId.of(ByteArray(16) { n.toByte() })
    private fun shard(id: Int, thumb: Int, part: Long = 0) = SmartShard(id(id), id(thumb), SmartShard.KIND_TEXT, "m1", part, 1)
    private val item = ItemV2(id(1), id(2), ItemV2.MEDIA_PHOTO, "image/jpeg", 5, 6, 7)
    private fun manifest(smart: SmartState?) = ManifestV2(9, listOf(item), smart = smart)
    private fun schemaOf(bytes: ByteArray): Int { assertEquals(0x08, bytes[0].toInt()); return bytes[1].toInt() }

    @Test
    fun anIndexWithoutSmartIsWrittenAsBefore() {
        val plain = ManifestV2Codec.encode(manifest(null))
        assertEquals(7, schemaOf(plain))
        assertContentEquals(plain, ManifestV2Codec.encode(manifest(SmartState())), "an empty Smart is not written")
    }

    @Test
    fun schemaNineRoundTripsAndIsNotCarriedOn() {
        val smart = SmartState(listOf(shard(3, 4), shard(5, 6, part = 1)), memoriesOff = true, contentGeneration = 4)
        val bytes = ManifestV2Codec.encode(manifest(smart))
        assertEquals(9, schemaOf(bytes))
        val back = ManifestV2Codec.decode(bytes)
        assertEquals(smart, back.smart)
        assertEquals(4, back.contentGeneration)
        assertContentEquals(bytes, ManifestV2Codec.encode(back))
        // What a backup and a snapshot hold: byte for byte the schema 7 index.
        assertContentEquals(ManifestV2Codec.encode(manifest(null)), ManifestV2Codec.encode(back.copy(smart = null)))
        assertContentEquals(ManifestV2Codec.encode(manifest(null)), ManifestV2Codec.encode(back.sharedPart()))
    }

    @Test
    fun withSyncTheNineFallsBackToEight() {
        val sync = SyncState(deviceId = id(8), setId = id(9), nextN = 1)
        val before = ManifestV2Codec.encode(ManifestV2(9, listOf(item), sync = sync))
        val with = ManifestV2Codec.encode(ManifestV2(9, listOf(item), sync = sync, smart = SmartState(memoriesOff = true)))
        assertEquals(8, schemaOf(before))
        assertEquals(9, schemaOf(with))
        assertContentEquals(before, ManifestV2Codec.encode(ManifestV2Codec.decode(with).copy(smart = null)))
    }

    @Test
    fun aBadShardEntryIsDroppedAndTheIndexStillOpens() {
        // Ids taken by an item, by a thumbnail and by an earlier shard: naming them would let a dropped shard destroy them.
        val smart = SmartState(listOf(shard(1, 10), shard(11, 2), shard(3, 4), shard(3, 12), shard(13, 4), shard(14, 14)))
        val back = ManifestV2Codec.decode(ManifestV2Codec.encode(manifest(smart)))
        assertEquals(listOf(shard(3, 4)), back.smart?.shards)
        assertEquals(1, back.items.size)
        // A shard message with a one-byte id.
        val short = SmartWire.State(listOf(SmartWire.Shard(id = byteArrayOf(1), thumbId = ByteArray(16)), SmartWire.Shard()))
        assertNull(SmartWire.stateOf(short, 9, emptySet()))
        assertNull(SmartWire.stateOf(SmartWire.State(listOf(SmartWire.Shard(ByteArray(16), -1, thumbId = ByteArray(16) { 1 }))), 9, emptySet()))
    }

    /** Field 12, `hidden_places` (Owner 2026-12-27). */
    @Test
    fun theHiddenPlacesRoundTripAndAreOnlyWrittenWhenThereAreSome() {
        fun round(s: SmartState) = ManifestV2Codec.decode(ManifestV2Codec.encode(manifest(s))).smart
        val hidden = SmartState(hiddenPlaces = SmartPlace.PEOPLE_IN_SEARCH.bit or SmartPlace.CATEGORIES_IN_PHOTOS.bit)
        assertFalse(hidden.isEmpty, "a Smart with only this is written")
        assertEquals(hidden, round(hidden))
        assertEquals(9, schemaOf(ManifestV2Codec.encode(manifest(hidden))))
        assertEquals(listOf(1L, 2L, 4L, 8L), SmartPlace.entries.map { it.bit })
        // The message itself: field 12, a varint.
        assertContentEquals(byteArrayOf(0x60, 6), SmartWords.encode(hidden))
        assertContentEquals(byteArrayOf(0x20, 1), SmartWords.encode(SmartState(textOn = true)), "absent while nothing is hidden")
        assertEquals(0, assertNotNull(SmartWords.decode(byteArrayOf(0x20, 1))).hiddenPlaces, "an index from before it: all shown")
        val newer = SmartState(hiddenPlaces = 0xFFFF_FFF1L)
        assertEquals(newer, round(newer), "a bit this version does not know stays")
    }

    @Test
    fun hiddenPlacesOutOfRangeReadAsNoneAndDamageNothing() {
        for (bad in listOf(-1L, 0x1_0000_0000L, Long.MIN_VALUE)) {
            assertNull(SmartWire.stateOf(SmartWire.State(hiddenPlaces = bad), 9, emptySet()))
            assertEquals(SmartState(textOn = true), SmartWire.stateOf(SmartWire.State(textOn = true, hiddenPlaces = bad), 9, emptySet()))
        }
    }

    @Test
    fun aBackupAndTheWordsRecordLeaveTheHiddenPlacesOut() {
        assertNull(SmartState(hiddenPlaces = 15).textForBackup())
        val kept = assertNotNull(SmartState(textOn = true, facesOn = true, memoriesOff = true, hiddenPlaces = 15).textForBackup())
        assertEquals(SmartState(textOn = true, facesOn = true), kept)
        assertEquals(kept, com.cairnlabs.core.sync.SetSync.wordsOf(manifest(SmartState(textOn = true, facesOn = true, hiddenPlaces = 15))))
    }

    @Test
    fun aContentGenerationFromTheFutureIsIgnored() {
        assertEquals(9, ManifestV2Codec.decode(ManifestV2Codec.encode(manifest(SmartState(memoriesOff = true, contentGeneration = 50)))).contentGeneration)
    }

    @Test
    fun aSnapshotWithASmartIndexIsRefused() {
        val bytes = SyncWire.encodeSnapshot(manifest(SmartState(listOf(shard(3, 4)))), SyncMeta())
        assertFailsWith<MalformedManifestException> { SyncWire.decodeSnapshot(bytes) }
    }

    private fun body(vararg entries: Pair<Int, ByteArray>) = SmartShardBody(1, "m1", 0, entries.map { SmartEntry(id(it.first), it.second) })

    @Test
    fun aShardBodyRoundTrips() {
        val bytes = SmartShardCodec.encode(body(1 to "hello".encodeToByteArray(), 2 to ByteArray(0)))
        assertEquals("\u0068\u0069\u0064\u0065\u006f\u0075\u0074\u002f\u0073\u006d\u0061\u0072\u0074\u002f\u0031\u0000", bytes.copyOf(16).decodeToString())
        val back = assertNotNull(SmartShardCodec.decode(bytes))
        assertEquals(listOf(id(1), id(2)), back.entries.map { it.itemId })
        assertEquals("hello", back.entries[0].data.decodeToString())
        assertEquals(0, back.entries[1].data.size, "looked at, nothing found")
        back.close()
        assertTrue(back.entries[0].data.all { it == 0.toByte() })
    }

    @Test
    fun aBadShardIsNullNeverAnError() {
        val good = SmartShardCodec.encode(body(1 to byteArrayOf(5)))
        val listed = SmartShard(id(3), id(4), 1, "m1", 0, 1)
        assertNotNull(SmartShardCodec.decode(good, listed))
        for (other in listOf(listed.copy(kind = 2), listed.copy(modelId = "m2"), listed.copy(part = 1), listed.copy(itemCount = 2))) {
            assertNull(SmartShardCodec.decode(good, other), "$other")
        }
        assertNull(SmartShardCodec.decode(ByteArray(0)))
        assertNull(SmartShardCodec.decode(good.copyOf(good.size - 1)))
        assertNull(SmartShardCodec.decode(byteArrayOf(0) + good))
        assertNull(SmartShardCodec.decode(good.copyOf(SmartShardCodec.MAX_BYTES + 1)))
        assertNull(SmartShardCodec.decode(SmartShardCodec.encode(body(1 to byteArrayOf(5), 1 to byteArrayOf(6)))), "one item twice")
        // Every cut and every flipped byte: a body or null, never a throw.
        for (n in good.indices) SmartShardCodec.decode(good.copyOf(n))
        for (n in good.indices) SmartShardCodec.decode(good.copyOf().also { it[n] = (it[n].toInt() xor 0x5A).toByte() })
    }

    @Test
    fun anEntryOverItsLimitIsRefused() {
        assertFailsWith<IllegalArgumentException> { SmartShardCodec.encode(body(1 to ByteArray(SmartShardCodec.MAX_ENTRY_BYTES + 1))) }
    }
}
