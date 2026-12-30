package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.seededRandom
import com.cairnlabs.core.format.Commit
import com.cairnlabs.core.format.VaultStateRecord
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Padmé, the slot table, slots, the header and the anchor of format v2. */
class V2PrimitivesTest {

    private val vaultId = ByteArray(16) { (it + 1).toByte() }
    private val salt = ByteArray(16) { (it + 50).toByte() }
    private val ops = VaultCrypto.OPSLIMIT_MIN
    private val mem = VaultCrypto.MEMLIMIT_MIN

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun key(fill: Int) = SecretBytes.of(ByteArray(32) { (it + fill).toByte() })

    // ---- Padmé (§8.3) -----------------------------------------------------

    @Test
    fun padmeMatchesTheSpecTable() {
        val table = mapOf(
            300L to 65_536L, 65_536L to 65_536L, 65_537L to 67_584L, 180_000L to 180_224L,
            480_000L to 483_328L, 3_000_000L to 3_014_656L, 200_000_000L to 201_326_592L,
            2_000_000_000L to 2_013_265_920L,
        )
        for ((t, p) in table) assertEquals(p, V2.paddedItemLength(t), "true length $t")
    }

    @Test
    fun padmeEdges() {
        assertEquals(0, V2.padme(0))
        assertEquals(1, V2.padme(1))
        for (k in 1..40) assertEquals(1L shl k, V2.padme(1L shl k), "a power of two is its own class (2^$k)")
        // Never smaller, and within Padmé's bound of about 12%.
        for (l in listOf(3L, 1000, 65_537, 1 shl 20, 123_456_789)) {
            val p = V2.padme(l)
            assertTrue(p >= l && p <= l + l / 8 + 1, "padme($l) = $p")
            assertEquals(p, V2.padme(p), "padme is idempotent")
        }
        assertEquals(524_288L, V2.indexRecordLength(1))
        assertEquals(0L, V2.indexRecordLength(600_000) % 4096)
    }

    // ---- The slot table (§6.2) ------------------------------------------

    @Test
    fun theSlotTableIsFixed() {
        assertEquals(listOf(0, 1, 3), SlotTable.row(0))
        assertEquals(listOf(4, 5, 6), SlotTable.row(1))
        assertEquals(listOf(7, 8, 9), SlotTable.row(2))
        assertNull(SlotTable.placeOf(2), "slot 2 is the fingerprint's")
        for (i in 10..15) assertNull(SlotTable.placeOf(i))
        assertEquals(1 to SlotRole.DURESS, SlotTable.placeOf(6))
    }

    // ---- Slots (§6.1, §6.2) ---------------------------------------------

    @Test
    fun aSlotOpensWithItsKeyAndCarriesAreaAndFlag() {
        val vmk = key(9)
        val slot = SlotsV2.sealA(key(1), SlotPayload(SecretBytes.of(vmk.copyToUnmanagedByteArray()), 2, duress = true), V2.slotAd(vaultId, 9, salt, ops, mem))
        assertEquals(128, slot.size)
        assertTrue(SlotsV2.isIntact(slot))
        val opened = assertNotNull(SlotsV2.openA(key(1), slot, V2.slotAd(vaultId, 9, salt, ops, mem)))
        assertEquals(2, opened.area)
        assertTrue(opened.duress)
        assertTrue(opened.vmk.contentEquals(vmk))
        assertNull(SlotsV2.openA(key(2), slot, V2.slotAd(vaultId, 9, salt, ops, mem)), "another key")
        assertNull(SlotsV2.openA(key(1), slot, V2.slotAd(vaultId, 8, salt, ops, mem)), "another index")
        assertTrue(SlotsV2.isIntact(SlotsV2.random()), "an unused slot has a valid CRC too")
    }

    /** Every caller hands over a copy of the vault's key made for this slot: a new PIN, a new decoy, a new vault. */
    @Test
    fun sealingASlotWipesTheKeyItWasGiven() {
        val payload = SlotPayload(key(9), 1, duress = false)
        SlotsV2.sealA(key(1), payload, V2.slotAd(vaultId, 4, salt, ops, mem))
        assertTrue(payload.vmk.isClosed)
    }

    @Test
    fun aDamagedSlotIsNotTriedAndIsReported() {
        val table = ByteArray(2048)
        for (i in 0 until 16) SlotsV2.random().copyInto(table, i * 128)
        val ad = V2.slotAd(vaultId, 4, salt, ops, mem)
        SlotsV2.sealA(key(1), SlotPayload(key(9), 1, false), ad).copyInto(table, 4 * 128)
        table[4 * 128 + 100] = (table[4 * 128 + 100].toInt() xor 1).toByte()
        SlotsV2.tryAll(key(1), table, vaultId, salt, ops, mem, SlotsV2.Path.UNLOCK).use { r ->
            assertTrue(r.opened.isEmpty())
            assertEquals(listOf(4), r.damaged)
        }
    }

    @Test
    fun aSlotMustBeInItsPlace() {
        fun table(index: Int, area: Int, duress: Boolean): ByteArray {
            val t = ByteArray(2048)
            for (i in 0 until 16) SlotsV2.random().copyInto(t, i * 128)
            SlotsV2.sealA(key(1), SlotPayload(key(9), area, duress), V2.slotAd(vaultId, index, salt, ops, mem)).copyInto(t, index * 128)
            return t
        }
        fun opens(index: Int, area: Int, duress: Boolean, path: SlotsV2.Path) =
            SlotsV2.tryAll(key(1), table(index, area, duress), vaultId, salt, ops, mem, path).use { it.opened.size == 1 }

        assertTrue(opens(4, 1, false, SlotsV2.Path.UNLOCK), "area 1's unlock place")
        assertFalse(opens(4, 0, false, SlotsV2.Path.UNLOCK), "area 0's VMK in area 1's row (V-7)")
        assertFalse(opens(4, 1, true, SlotsV2.Path.UNLOCK), "the duress flag outside the duress place")
        assertTrue(opens(6, 1, true, SlotsV2.Path.UNLOCK), "the duress place")
        assertTrue(opens(6, 1, false, SlotsV2.Path.UNLOCK), "a spent duress slot (§15)")
        assertTrue(opens(5, 1, false, SlotsV2.Path.RECOVERY))
        assertFalse(opens(5, 1, false, SlotsV2.Path.UNLOCK), "a recovery place on the unlock path")
        assertFalse(opens(12, 1, false, SlotsV2.Path.UNLOCK), "slots 10–15 are always random")
    }

    // ---- Header (§6.1) ----------------------------------------------------

    private fun header(): HeaderV2 {
        val t = ByteArray(2048)
        for (i in 0 until 16) SlotsV2.random(seededRandom(i)).copyInto(t, i * 128)
        return HeaderV2(vaultId, salt, salt.reversedArray(), Argon2idParameters.FLOOR, Argon2idParameters.FLOOR, t)
    }

    @Test
    fun theHeaderRoundTripsAt2144Bytes() {
        val bytes = header().encode()
        assertEquals(2144, bytes.size)
        assertEquals(3, bytes[3].toInt())
        val back = HeaderV2.decode(bytes)
        assertContentEquals(bytes, back.encode())
        assertContentEquals(bytes.copyOf(92), back.prefixForHash())
    }

    @Test
    fun theHeaderCrcCoversThePrefixOnly() {
        val bytes = header().encode()
        bytes[96 + 5] = (bytes[96 + 5].toInt() xor 1).toByte() // a slot byte
        HeaderV2.decode(bytes) // still a valid header: the slot's own CRC catches it
        val prefix = header().encode().also { it[40] = (it[40].toInt() xor 1).toByte() }
        assertEquals(DamagedV2Exception.Reason.BAD_CHECKSUM, assertFailsWith<DamagedV2Exception> { HeaderV2.decode(prefix) }.reason)
    }

    @Test
    fun theHeaderRefusesAV1HeaderANewerOneAndUnboundedParameters() {
        val v1 = header().encode().also { it[4] = 2 }.withPrefixCrc()
        assertEquals(DamagedV2Exception.Reason.BAD_VERSION, assertFailsWith<DamagedV2Exception> { HeaderV2.decode(v1) }.reason)
        val newer = header().encode().also { it[4] = 4 }.withPrefixCrc()
        assertFailsWith<UnsupportedFormatVersionException> { HeaderV2.decode(newer) }
        val hugeMemory = header().encode().also { VaultCrypto.u64(1L shl 40).copyInto(it, 72) }.withPrefixCrc()
        assertEquals(
            DamagedV2Exception.Reason.PARAMETERS_OUT_OF_BOUNDS,
            assertFailsWith<DamagedV2Exception> { HeaderV2.decode(hugeMemory) }.reason,
        )
    }

    private fun ByteArray.withPrefixCrc(): ByteArray = also {
        VaultCrypto.u32(com.cairnlabs.core.io.Crc32.of(it, 0, 92)).copyInto(it, 92)
    }

    // ---- Anchor (§12) -----------------------------------------------------

    @Test
    fun anAnchorRecordOpensOnlyAsItsOwnArea() {
        val c = Commit(3, ByteArray(32) { 1 }, ByteArray(32) { 2 })
        val sealed = AnchorV2.sealRecord(VaultStateRecord(c, null), 1, key(4), vaultId)
        val file = AnchorV2.write(null, mapOf(1 to sealed))
        assertEquals(776, file.size)
        val back = AnchorV2.openRecord(file, 1, key(4), vaultId)
        assertEquals(3, back.committed.generation)
        assertNull(back.pending)
        assertFailsWith<com.cairnlabs.core.crypto.VaultTamperedException> { AnchorV2.openRecord(file, 0, key(4), vaultId) }
        // Another area's write copies this record byte for byte.
        val other = AnchorV2.write(file, mapOf(2 to AnchorV2.sealRecord(VaultStateRecord(c, null), 2, key(5), vaultId)))
        assertContentEquals(file.copyOfRange(8 + 256, 8 + 512), other.copyOfRange(8 + 256, 8 + 512))
    }

    @Test
    fun theHeaderHashCoversTheAreasOwnRowOnly() {
        val h = header()
        val base = AnchorV2.headerHash(h, 1)
        for (i in 0 until 16) {
            val changed = AnchorV2.headerHash(h.withSlot(i, SlotsV2.random()), 1)
            assertEquals(i in listOf(4, 5, 6), !changed.contentEquals(base), "slot $i")
        }
    }

    @Test
    fun attemptsVersion3IsV1sBytesWithANewVersion() {
        val bytes = AttemptsV2.encode(5)
        assertEquals(32, bytes.size)
        assertEquals(3, bytes[3].toInt())
        assertEquals(5L, AttemptsV2.failedAttempts(bytes))
        val v1 = com.cairnlabs.core.format.VaultAttemptsCodec.encode(com.cairnlabs.core.format.AttemptsState.Known(5))
        assertNull(AttemptsV2.failedAttempts(v1), "a version 2 file is damaged here: fail closed")
        assertEquals(2 * 3600 * 1000L, AttemptsV2.FALL_MS)
    }
}
