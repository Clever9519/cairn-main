package com.cairnlabs.core.pro

import com.cairnlabs.core.io.Crc32
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P11.1b: the `pro` file (VAULT_FORMAT §17). */
class ProStoreTest {

    private val full = ProState(
        trialStartWall = 0x0102030405060708,
        trialUsedMs = 259_200_000,
        lastWall = 1_800_000_000_123,
        lastElapsed = 987_654,
        lastBoot = 0xFFFF_FFFF,
        playStatus = PlayStatus.OWNED,
        purchaseTokenHash = List(32) { (it + 1).toByte() },
        trialEndSeen = true,
        lastDayNoticeSeen = true,
    )

    @Test
    fun theLayoutIsTheOneInTheFormatDocument() {
        val bytes = ProStore.encode(full)
        assertEquals(80, bytes.size)
        assertContentEquals(byteArrayOf(0x56, 0x50, 0x52, 1, 2, 3, 0, 0), bytes.copyOfRange(0, 8))
        assertContentEquals(byteArrayOf(8, 7, 6, 5, 4, 3, 2, 1), bytes.copyOfRange(8, 16))
        assertContentEquals(byteArrayOf(-1, -1, -1, -1), bytes.copyOfRange(40, 44))
        assertContentEquals(ByteArray(32) { (it + 1).toByte() }, bytes.copyOfRange(44, 76))
        val crc = Crc32.of(bytes, 0, 76)
        assertContentEquals(ByteArray(4) { (crc ushr (8 * it)).toByte() }, bytes.copyOfRange(76, 80))
    }

    @Test
    fun whatIsWrittenIsRead() {
        val fs = MemoryFileSystem()
        val store = ProStore(fs)
        for (s in listOf(ProState(), full, full.copy(playStatus = PlayStatus.PENDING, trialEndSeen = false), full.copy(playStatus = PlayStatus.OWNED, purchaseTokenHash = null))) {
            store.write(s)
            assertEquals(s, store.read())
        }
        assertEquals(listOf("pro"), fs.allFiles(), "the temp file is renamed away")
    }

    @Test
    fun aMissingFileReadsAsNotStartedWithNoPurchase() {
        val s = ProStore(MemoryFileSystem()).read()
        assertEquals(ProState(), s)
        assertEquals(0, s.trialStartWall)
        assertEquals(PlayStatus.NONE, s.playStatus)
    }

    private fun reading(bytes: ByteArray) = ProStore(MemoryFileSystem().also { it.writeDurably("pro", bytes) }).read()

    @Test
    fun anyChangedBitOrWrongSizeReadsAsMissing() {
        val good = ProStore.encode(full)
        for (i in good.indices) {
            for (bit in 0 until 8) {
                val bad = good.copyOf().also { it[i] = (it[i].toInt() xor (1 shl bit)).toByte() }
                assertEquals(ProState(), reading(bad), "byte $i bit $bit")
            }
        }
        assertEquals(ProState(), reading(good.copyOf(79)))
        assertEquals(ProState(), reading(good.copyOf(81)))
        assertEquals(ProState(), reading(ByteArray(0)))
    }

    /** Damage the CRC does not catch, because it was written that way: still refused. */
    @Test
    fun soundCrcWithBadFieldsIsRefused() {
        fun patched(state: ProState, at: Int, value: Int): ByteArray {
            val bytes = ProStore.encode(state)
            bytes[at] = value.toByte()
            val crc = Crc32.of(bytes, 0, 76)
            for (i in 0 until 4) bytes[76 + i] = (crc ushr (8 * i)).toByte()
            return bytes
        }
        assertNull(ProStore.decode(patched(full, 3, 2)), "a newer version")
        assertNull(ProStore.decode(patched(full, 4, 3)), "an unknown answer")
        assertNull(ProStore.decode(patched(full, 4, 0xFF)))
        assertNull(ProStore.decode(patched(full, 5, 8)), "a reserved flag")
        assertNull(ProStore.decode(patched(full, 6, 1)))
        assertNull(ProStore.decode(patched(full, 7, 1)))
        assertNull(ProStore.decode(patched(full, 23, 0x80)), "a negative count")
        assertNull(ProStore.decode(patched(full, 4, 0)), "a hash with no purchase")
    }

    @Test
    fun noHashIsKeptWithoutAPurchase() {
        val s = full.copy(playStatus = PlayStatus.NONE)
        assertNull(ProStore.decode(ProStore.encode(s))!!.purchaseTokenHash)
    }

    @Test
    fun aWriteCutShortLeavesTheOldOrTheNew() {
        val before = MemoryFileSystem()
        ProStore(before).write(full)
        val next = full.copy(trialUsedMs = full.trialUsedMs + 1)
        val counter = CrashingFileSystem(before.copy())
        ProStore(counter).write(next)
        for (step in 1..counter.steps) {
            val disk = before.copy()
            runCatching { ProStore(CrashingFileSystem(disk, step)).write(next) }
            assertTrue(ProStore(disk).read() in listOf(full, next), "step $step")
        }
    }
}
