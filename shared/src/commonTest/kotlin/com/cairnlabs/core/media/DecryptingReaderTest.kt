package com.cairnlabs.core.media

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith

/** P4.6: random access to an item's plaintext, a chunk at a time. */
class DecryptingReaderTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val plain = AppVaults.content(150_000) // three chunks, the last partial

    private fun withReader(block: (DecryptingReader) -> Unit) {
        val fs = MemoryFileSystem()
        AppVaults.create(fs).use { vault ->
            val item = vault.addItem(AppVaults.photo(), AppVaults.source(plain), null)
            DecryptingReader(vault.openItem(item.id)).use(block)
        }
    }

    /** Reads [length] bytes at [position] the way a decoder does: in a loop until it has them. */
    private fun readFully(reader: DecryptingReader, position: Long, length: Int): ByteArray {
        val out = ByteArray(length)
        var done = 0
        while (done < length) {
            val n = reader.readAt(position + done, out, done, length - done)
            check(n > 0) { "unexpected end" }
            done += n
        }
        return out
    }

    @Test
    fun anyRangeReadsBackExactly() = withReader { reader ->
        assertEquals(150_000, reader.size)
        val random = Random(4)
        repeat(200) {
            val position = random.nextInt(0, 150_000)
            val length = random.nextInt(0, minOf(100_000, 150_000 - position) + 1)
            assertContentEquals(plain.copyOfRange(position, position + length), readFully(reader, position.toLong(), length), "at $position")
        }
    }

    @Test
    fun oneReadStopsAtTheEndOfAChunk() = withReader { reader ->
        val into = ByteArray(1000)
        assertEquals(36, reader.readAt(65_500, into, 0, 1000), "65,536 - 65,500")
        assertEquals(1000, reader.readAt(65_536, into, 0, 1000))
    }

    @Test
    fun theEndAndEmptyReads() = withReader { reader ->
        val into = ByteArray(10)
        assertEquals(-1, reader.readAt(150_000, into, 0, 10))
        assertEquals(-1, reader.readAt(200_000, into, 0, 10))
        assertEquals(0, reader.readAt(5, into, 0, 0))
        assertEquals(4, reader.readAt(149_996, into, 0, 10), "only what is left")
    }

    @Test
    fun closingStopsReadsAndLockingTheVaultStopsThemToo() {
        val fs = MemoryFileSystem()
        val vault = AppVaults.create(fs)
        val item = vault.addItem(AppVaults.photo(), AppVaults.source(plain), null)
        val reader = DecryptingReader(vault.openItem(item.id))
        reader.readAt(0, ByteArray(10), 0, 10)
        vault.lock()
        assertFails("the chunk it kept was wiped by the lock (P6.4)") { reader.readAt(5, ByteArray(10), 0, 10) }
        assertFails("the content key was wiped by the lock") { reader.readAt(70_000, ByteArray(10), 0, 10) }
        reader.close()
        assertFailsWith<IllegalStateException> { reader.readAt(0, ByteArray(10), 0, 10) }
        assertFailsWith<VaultLockedException> { vault.openItem(item.id) }
    }
}
