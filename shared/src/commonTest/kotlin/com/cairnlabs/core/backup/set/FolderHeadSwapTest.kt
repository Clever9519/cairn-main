package com.cairnlabs.core.backup.set

import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.RandomAccessSource
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** P10.6f: §24.6's four steps for replacing a folder's head. */
class FolderHeadSwapTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val random = Random(626)

    private class Crash : RuntimeException("cut off")

    /** A set's folder in memory. Records its calls, and throws [Crash] right after the call [crashAfter] names. */
    private class MemoryFolder(private val crashAfter: String? = null) : FolderOps {
        val files = mutableMapOf<String, ByteArray>()
        val calls = mutableListOf<String>()
        var opened = 0
        var closed = 0

        private fun record(call: String) {
            calls += call
            if (call == crashAfter) throw Crash()
        }

        override fun exists(name: String) = name in files

        override fun open(name: String): FileSource {
            val bytes = files.getValue(name)
            opened++
            return object : FileSource {
                override val size = bytes.size.toLong()
                override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
                    bytes.copyInto(into, offset, position.toInt(), position.toInt() + length)
                }
                override fun close() {
                    closed++
                }
            }
        }

        override fun writeSynced(name: String, source: RandomAccessSource) {
            files[name] = ByteArray(source.size.toInt()).also { source.readFully(0, it, 0, it.size) }
            record("write $name")
        }

        override fun delete(name: String) {
            files.remove(name)
            record("delete $name")
        }

        override fun rename(from: String, to: String) {
            files[to] = files.remove(from)!!
            record("rename $from $to")
        }

        fun source(name: String): RandomAccessSource? = files[name]?.let(::MemorySource)
    }

    /** Bytes whose §24.4 trailer verifies: the smallest head's size, then `"VBSEND" ‖ u64 total ‖ BLAKE2b-256`. */
    private fun wholeHead(): ByteArray {
        val total = BackupSetV1.MIN_HEAD_BYTES
        val body = random.nextBytes((total - 46).toInt()) + BackupSetV1.TRAILER_MAGIC + VaultCrypto.u64(total)
        return body + VaultCrypto.hash(body)
    }

    private val head = BackupSetV1.HEAD
    private val headNew = BackupSetV1.HEAD_NEW

    @Test
    fun aCleanFolderGetsAHead() {
        val folder = MemoryFolder()
        val new = wholeHead()

        FolderHeadSwap.replace(folder, MemorySource(new))

        assertEquals(setOf(head), folder.files.keys)
        assertContentEquals(new, folder.files[head])
        assertEquals(listOf("write $headNew", "rename $headNew $head"), folder.calls)
    }

    @Test
    fun anOldHeadIsReplaced() {
        val folder = MemoryFolder()
        folder.files[head] = wholeHead()
        folder.files["0123456789abcdef0123456789abcdef.blob"] = byteArrayOf(1)
        val new = wholeHead()

        FolderHeadSwap.replace(folder, MemorySource(new))

        assertEquals(setOf(head, "0123456789abcdef0123456789abcdef.blob"), folder.files.keys)
        assertContentEquals(new, folder.files[head])
        assertEquals(listOf("write $headNew", "delete $head", "rename $headNew $head"), folder.calls)
    }

    @Test
    fun aCompleteHeadNewFromACrashIsAdoptedFirst() {
        val folder = MemoryFolder()
        folder.files[head] = wholeHead()
        folder.files[headNew] = wholeHead()
        val new = wholeHead()

        FolderHeadSwap.replace(folder, MemorySource(new))

        assertEquals(
            listOf(
                "delete $head", "rename $headNew $head",
                "write $headNew", "delete $head", "rename $headNew $head",
            ),
            folder.calls,
        )
        assertEquals(setOf(head), folder.files.keys)
        assertContentEquals(new, folder.files[head])
        assertEquals(1, folder.opened)
        assertEquals(folder.opened, folder.closed)
    }

    @Test
    fun aCompleteHeadNewWithNoHeadIsAdoptedFirst() {
        val folder = MemoryFolder()
        folder.files[headNew] = wholeHead()
        val new = wholeHead()

        FolderHeadSwap.replace(folder, MemorySource(new))

        assertEquals(
            listOf("rename $headNew $head", "write $headNew", "delete $head", "rename $headNew $head"),
            folder.calls,
        )
        assertContentEquals(new, folder.files[head])
    }

    @Test
    fun aHalfWrittenHeadNewIsDeleted() {
        val folder = MemoryFolder()
        val old = wholeHead()
        folder.files[head] = old
        folder.files[headNew] = wholeHead().copyOf((BackupSetV1.MIN_HEAD_BYTES - 100).toInt())
        val new = wholeHead()

        FolderHeadSwap.replace(folder, MemorySource(new))

        assertEquals(
            listOf("delete $headNew", "write $headNew", "delete $head", "rename $headNew $head"),
            folder.calls,
        )
        assertEquals(setOf(head), folder.files.keys)
        assertContentEquals(new, folder.files[head])
        assertEquals(folder.opened, folder.closed)
    }

    @Test
    fun chooseHeadAfterEachStepPicksAWholeHead() {
        // Cut off right after step 2 (head.new written) and right after step 3 (head deleted).
        for (cut in listOf("write $headNew", "delete $head")) {
            val folder = MemoryFolder(crashAfter = cut)
            val old = wholeHead()
            folder.files[head] = old
            val new = wholeHead()

            assertFailsWith<Crash> { FolderHeadSwap.replace(folder, MemorySource(new)) }
            assertEquals(cut, folder.calls.last())

            val chosen = assertNotNull(BackupSetV1.chooseHead(folder.source(head), folder.source(headNew)), cut)
            assertTrue(BackupSetV1.verify(chosen), cut)
            val bytes = ByteArray(chosen.size.toInt()).also { chosen.readFully(0, it, 0, it.size) }
            assertContentEquals(new, bytes, cut)

            // The next run adopts that head.new first, then writes its own.
            val next = MemoryFolder()
            next.files.putAll(folder.files)
            val newer = wholeHead()
            FolderHeadSwap.replace(next, MemorySource(newer))
            assertEquals(setOf(head), next.files.keys)
            assertContentEquals(newer, next.files[head])
        }
    }

    @Test
    fun holdsIsTrueOnlyForAnEqualHeadWithNoHeadNew() {
        val folder = MemoryFolder()
        val current = wholeHead()
        assertFalse(FolderHeadSwap.holds(folder, current), "no head at all")

        folder.files[head] = current.copyOf()
        assertTrue(FolderHeadSwap.holds(folder, current))
        assertEquals(folder.opened, folder.closed)

        // The same size, one byte different.
        val other = current.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        assertFalse(FolderHeadSwap.holds(folder, other))
        // A different size.
        assertFalse(FolderHeadSwap.holds(folder, current.copyOf(current.size - 1)))
        assertEquals(folder.opened, folder.closed)

        // A head.new beside an equal head: a swap was cut off, so the folder does not hold it for sure.
        folder.files[headNew] = current.copyOf()
        assertFalse(FolderHeadSwap.holds(folder, current))
        assertEquals(emptyList(), folder.calls, "holds changes nothing")
    }
}
