package com.cairnlabs.core.format

import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.crypto.KeySlots
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.crypto.closing
import com.cairnlabs.core.crypto.seededRandom
import com.cairnlabs.core.io.Crc32
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `vault.hdr` (§2), `vault.state` (§7) and `vault.attempts` (§8), byte for byte. */
class VaultFilesTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val random = seededRandom(42)

    private fun header() = VaultHeader(
        vaultId = random(16),
        unlockSalt = random(16),
        recoverySalt = random(16),
        unlockParameters = Argon2idParameters(5, 33_554_432),
        recoveryParameters = Argon2idParameters.DEFAULT,
        slotTable = random(KeySlots.TABLE_BYTES),
    )

    // ---- vault.hdr -------------------------------------------------------

    @Test
    fun headerLayoutMatchesSpec() {
        val h = header()
        val bytes = h.encode()
        assertEquals(1120, bytes.size)
        assertContentEquals(byteArrayOf(0x56, 0x4C, 0x54, 2, 2, 0, 0, 0), bytes.copyOf(8))
        assertEquals(1120, VaultCrypto.readU32(bytes, 8))
        assertContentEquals(byteArrayOf(1, 0, 8, 0, (128).toByte(), 0, 0, 0), bytes.copyOfRange(12, 20))
        assertContentEquals(h.vaultId, bytes.copyOfRange(20, 36))
        assertContentEquals(h.unlockSalt, bytes.copyOfRange(36, 52))
        assertContentEquals(h.recoverySalt, bytes.copyOfRange(52, 68))
        assertEquals(5, VaultCrypto.readU32(bytes, 68))
        assertEquals(33_554_432, VaultCrypto.readU64(bytes, 72))
        assertEquals(3, VaultCrypto.readU32(bytes, 80))
        assertEquals(67_108_864, VaultCrypto.readU64(bytes, 84))
        assertEquals(Crc32.of(bytes.copyOf(92) + bytes.copyOfRange(96, 1120)), VaultCrypto.readU32(bytes, 92), "header_crc32 covers every byte but itself")
        assertContentEquals(h.slotTable, bytes.copyOfRange(96, 1120))
    }

    @Test
    fun headerRoundTrips() {
        val h = header()
        val back = VaultHeader.decode(h.encode())
        assertContentEquals(h.encode(), back.encode())
        assertEquals(h.unlockParameters, back.unlockParameters)
        assertEquals(h.recoveryParameters, back.recoveryParameters)
    }

    /** Recomputes `header_crc32` after a test edits the header on purpose. */
    private fun fixCrc(bytes: ByteArray) {
        VaultCrypto.u32(Crc32.of(bytes.copyOf(92) + bytes.copyOfRange(96, bytes.size))).copyInto(bytes, 92)
    }

    /**
     * N-5: every byte of the header is covered, the slot table included, so a
     * flipped bit anywhere — a live slot, an unused one, the prefix — is
     * damage and never a wrong pattern.
     */
    @Test
    fun anyFlippedBitAnywhereInTheHeaderIsDamageNotAWrongPattern() {
        val good = header().encode()
        for (byte in 0 until 1120) {
            for (bit in 0 until 8) {
                val bad = good.copyOf()
                bad[byte] = (bad[byte].toInt() xor (1 shl bit)).toByte()
                val e = assertFailsWith<DamagedVaultException>("byte $byte bit $bit") { VaultHeader.decode(bad) }
                assertEquals(DamagedVaultException.Part.HEADER, e.part)
            }
        }
    }

    @Test
    fun parametersOutOfBoundsAreRefusedBeforeArgon2idEvenWithAGoodChecksum() {
        val cases = listOf(
            68 to VaultCrypto.u32(1),             // unlock ops below the floor
            68 to VaultCrypto.u32(65),            // unlock ops above the ceiling
            72 to VaultCrypto.u64(19_922_943),    // unlock mem below
            72 to VaultCrypto.u64(67_108_865),    // unlock mem above
            80 to VaultCrypto.u32(0xFFFF_FFFFL),  // recovery ops: the P3.5 hang
            84 to VaultCrypto.u64(1L shl 40),     // recovery mem: an OOM on sight
        )
        for ((offset, value) in cases) {
            val bytes = header().encode()
            value.copyInto(bytes, offset)
            fixCrc(bytes)
            val e = assertFailsWith<DamagedVaultException> { VaultHeader.decode(bytes) }
            assertEquals(DamagedVaultException.Reason.PARAMETERS_OUT_OF_BOUNDS, e.reason, "offset $offset")
        }
    }

    @Test
    fun headerStructuralFaults() {
        assertEquals(
            DamagedVaultException.Reason.TRUNCATED,
            assertFailsWith<DamagedVaultException> { VaultHeader.decode(ByteArray(95)) }.reason,
        )
        assertEquals(
            DamagedVaultException.Reason.BAD_LENGTH,
            assertFailsWith<DamagedVaultException> { VaultHeader.decode(header().encode().copyOf(1119)) }.reason,
        )
        val layout = header().encode()
        VaultCrypto.u16(7).copyInto(layout, 14)
        fixCrc(layout)
        assertEquals(
            DamagedVaultException.Reason.BAD_LAYOUT,
            assertFailsWith<DamagedVaultException> { VaultHeader.decode(layout) }.reason,
        )
    }

    @Test
    fun headerFromANewerAppIsRefusedWithAnUpdateMessage() {
        val bytes = header().encode()
        bytes[4] = 3
        fixCrc(bytes)
        assertEquals(3, assertFailsWith<UnsupportedFormatVersionException> { VaultHeader.decode(bytes) }.requiredVersion)
    }

    /** Option A of the second review: format 1 was never released, so it is refused, not read. */
    @Test
    fun aFormat1HeaderIsRefusedAsUnreleased() {
        val v1 = header().encode()
        v1[3] = 1
        v1[4] = 1
        VaultCrypto.u32(Crc32.of(v1, 0, 92)).copyInto(v1, 92) // format 1's prefix-only CRC
        val e = assertFailsWith<DamagedVaultException> { VaultHeader.decode(v1) }
        assertEquals(DamagedVaultException.Reason.UNRELEASED_VERSION, e.reason)
    }

    @Test
    fun aNewerWriterThatV2CanReadIsAccepted() {
        val bytes = header().encode()
        bytes[3] = 3 // written by format 3, still readable by 2 (min_reader_version 2)
        fixCrc(bytes)
        VaultHeader.decode(bytes)
    }

    // ---- The lenient read for a repair (§7.4) ------------------------------

    @Test
    fun salvageReturnsAnIntactHeaderAsIs() {
        val h = header()
        val s = VaultHeader.salvage(h.encode())
        assertTrue(s.intact)
        assertContentEquals(h.vaultId, s.vaultId)
        assertContentEquals(h.recoverySalt, s.recoverySalt)
        assertEquals(h.recoveryParameters, s.recoveryParameters)
        assertContentEquals(h.slotTable, s.slotTable)
    }

    @Test
    fun salvageReadsADamagedHeaderButStillEnforcesTheRecoveryBounds() {
        val h = header()
        val bytes = h.encode()
        bytes[0] = 0; bytes[3] = 0; bytes[9] = 9; bytes[14] = 3; bytes[200] = 1 // magic, version, length, layout, a slot
        val s = VaultHeader.salvage(bytes)
        assertTrue(!s.intact)
        assertContentEquals(h.vaultId, s.vaultId)
        assertContentEquals(h.recoverySalt, s.recoverySalt)
        assertEquals(h.recoveryParameters, s.recoveryParameters)

        VaultCrypto.u32(0xFFFF_FFFFL).copyInto(bytes, 80) // recovery opslimit: the P3.5 hang
        assertEquals(
            DamagedVaultException.Reason.PARAMETERS_OUT_OF_BOUNDS,
            assertFailsWith<DamagedVaultException> { VaultHeader.salvage(bytes) }.reason,
        )
        assertEquals(
            DamagedVaultException.Reason.BAD_LENGTH,
            assertFailsWith<DamagedVaultException> { VaultHeader.salvage(h.encode().copyOf(1000)) }.reason,
        )
    }

    @Test
    fun salvageNeverReadsANewerAppsHeader() {
        val bytes = header().encode()
        bytes[4] = 3
        fixCrc(bytes)
        assertFailsWith<UnsupportedFormatVersionException> { VaultHeader.salvage(bytes) }
    }

    @Test
    fun reservedBytesAreIgnoredOnRead() {
        val bytes = header().encode()
        bytes[5] = 9; bytes[6] = 9; bytes[7] = 9; bytes[18] = 9; bytes[19] = 9
        fixCrc(bytes)
        VaultHeader.decode(bytes)
    }

    // ---- vault.state -----------------------------------------------------

    private val vaultId = ByteArray(16) { 5 }
    private fun stateKey() = SecretBytes.of(ByteArray(32) { 11 })
    private fun hash(n: Int) = ByteArray(32) { n.toByte() }

    @Test
    fun stateRoundTripsWithAndWithoutPending() {
        stateKey().closing { key ->
            val plain = VaultStateRecord(Commit(4, hash(1), hash(2)), pending = null)
            val sealed = VaultStateCodec.seal(plain, key, vaultId)
            assertEquals(240, sealed.size)
            assertContentEquals(byteArrayOf(0x56, 0x53, 0x54, 1, 1, 0, 0, 0), sealed.copyOf(8))
            val back = VaultStateCodec.open(sealed, key, vaultId)
            assertEquals(4, back.committed.generation)
            assertTrue(back.committed.matches(hash(1), hash(2)))
            assertNull(back.pending)

            val withPending = VaultStateRecord(Commit(4, hash(1), hash(2)), Commit(5, hash(3), hash(2)))
            val back2 = VaultStateCodec.open(VaultStateCodec.seal(withPending, key, vaultId), key, vaultId)
            assertEquals(5, back2.pending!!.generation)
            assertTrue(back2.pending!!.matches(hash(3), hash(2)))
            assertTrue(!back2.pending!!.matches(hash(3), hash(9)), "both hashes must match")
        }
    }

    @Test
    fun stateIsBoundToItsVaultAndKeyAndEveryByte() {
        stateKey().closing { key ->
            val sealed = VaultStateCodec.seal(VaultStateRecord(Commit(1, hash(1), hash(2)), null), key, vaultId)
            assertFailsWith<VaultTamperedException> { VaultStateCodec.open(sealed, key, ByteArray(16) { 6 }) }
            SecretBytes.of(ByteArray(32) { 12 }).closing { other ->
                assertFailsWith<VaultTamperedException> { VaultStateCodec.open(sealed, other, vaultId) }
            }
            for (i in 8 until 240) {
                val bad = sealed.copyOf()
                bad[i] = (bad[i].toInt() xor 1).toByte()
                assertFailsWith<VaultTamperedException>("byte $i") { VaultStateCodec.open(bad, key, vaultId) }
            }
        }
    }

    @Test
    fun everyStateWriteUsesAFreshNonce() {
        stateKey().closing { key ->
            val record = VaultStateRecord(Commit(1, hash(1), hash(2)), null)
            val a = VaultStateCodec.seal(record, key, vaultId)
            val b = VaultStateCodec.seal(record, key, vaultId)
            assertTrue(!a.copyOfRange(8, 32).contentEquals(b.copyOfRange(8, 32)))
        }
    }

    // ---- vault.attempts --------------------------------------------------

    @Test
    fun attemptsRoundTripAndLayout() {
        val state = AttemptsState.Known(failedAttempts = 7, bootCount = 41, lockoutStartedAt = 86_400_123, lockoutMs = 300_000)
        val bytes = VaultAttemptsCodec.encode(state)
        assertEquals(32, bytes.size)
        assertContentEquals(byteArrayOf(0x56, 0x41, 0x54, 2, 2, 0, 0, 0), bytes.copyOf(8))
        assertEquals(7, VaultCrypto.readU32(bytes, 8))
        assertEquals(41, VaultCrypto.readU32(bytes, 12))
        assertEquals(86_400_123, VaultCrypto.readU64(bytes, 16))
        assertEquals(300_000, VaultCrypto.readU32(bytes, 24))
        assertEquals(Crc32.of(bytes, 0, 28), VaultCrypto.readU32(bytes, 28))
        assertEquals(state, VaultAttemptsCodec.decode(bytes))
        assertEquals(VaultAttemptsCodec.ZERO, VaultAttemptsCodec.decode(VaultAttemptsCodec.encode(VaultAttemptsCodec.ZERO)))
    }

    @Test
    fun attemptsFailClosedNeverZero() {
        val good = VaultAttemptsCodec.encode(AttemptsState.Known(3, bootCount = 2, lockoutStartedAt = 10, lockoutMs = 30_000))
        assertEquals(AttemptsState.Damaged, VaultAttemptsCodec.decode(null), "absent")
        assertEquals(AttemptsState.Damaged, VaultAttemptsCodec.decode(good.copyOf(31)), "short")
        assertEquals(AttemptsState.Damaged, VaultAttemptsCodec.decode(ByteArray(32)), "all zero")
        for (i in 0 until 32) {
            val bad = good.copyOf()
            bad[i] = (bad[i].toInt() xor 1).toByte()
            assertEquals(AttemptsState.Damaged, VaultAttemptsCodec.decode(bad), "byte $i")
        }
        val newer = good.copyOf()
        newer[4] = 3
        VaultCrypto.u32(Crc32.of(newer, 0, 28)).copyInto(newer, 28)
        assertEquals(AttemptsState.Damaged, VaultAttemptsCodec.decode(newer), "from a newer app")
    }

    /** Version 1 held a wall-clock `lockout_until` and was never released: it fails closed. */
    @Test
    fun aVersion1CounterFailsClosed() {
        val v1 = ByteArray(24)
        byteArrayOf(0x56, 0x41, 0x54, 1, 1).copyInto(v1)
        VaultCrypto.u32(Crc32.of(v1, 0, 20)).copyInto(v1, 20)
        assertEquals(AttemptsState.Damaged, VaultAttemptsCodec.decode(v1))
        val v1Sized32 = VaultAttemptsCodec.encode(VaultAttemptsCodec.ZERO)
        v1Sized32[3] = 1
        v1Sized32[4] = 1
        VaultCrypto.u32(Crc32.of(v1Sized32, 0, 28)).copyInto(v1Sized32, 28)
        assertEquals(AttemptsState.Damaged, VaultAttemptsCodec.decode(v1Sized32), "min_reader_version 1")
    }
}
