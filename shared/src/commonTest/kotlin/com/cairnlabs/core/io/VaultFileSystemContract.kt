package com.cairnlabs.core.io

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What every [VaultFileSystem] must do. Run against the in-memory one here,
 * against `java.io` on the desktop (jvmTest), and against real app-private
 * storage on the device (androidDeviceTest), so the engine's in-memory tests
 * mean the same thing on a phone.
 */
internal abstract class VaultFileSystemContract {

    abstract fun newFileSystem(): VaultFileSystem

    @Test
    fun durableWriteThenReadBack() {
        val fs = newFileSystem()
        fs.createDirectories("a/b")
        fs.writeDurably("a/b/f", byteArrayOf(1, 2, 3))
        assertTrue(fs.exists("a/b/f"))
        assertFalse(fs.isDirectory("a/b/f"))
        assertTrue(fs.isDirectory("a/b"))
        assertEquals(3, fs.size("a/b/f"))
        assertContentEquals(byteArrayOf(1, 2, 3), fs.readBytes("a/b/f"))
    }

    @Test
    fun sinkAppendsPatchesAndTruncatesOnReopen() {
        val fs = newFileSystem()
        fs.createDirectories("d")
        fs.openWrite("d/f").use { sink ->
            sink.write(byteArrayOf(1, 2, 3, 4), 0, 4)
            sink.write(byteArrayOf(9, 5, 6, 9), 1, 2)
            sink.writeAt(1, byteArrayOf(7))
            assertFailsWith<IllegalArgumentException> { sink.writeAt(5, byteArrayOf(0, 0)) }
            sink.sync()
        }
        assertContentEquals(byteArrayOf(1, 7, 3, 4, 5, 6), fs.readBytes("d/f"))
        fs.openWrite("d/f").use { it.write(byteArrayOf(8), 0, 1) }
        assertContentEquals(byteArrayOf(8), fs.readBytes("d/f"))
    }

    /** Step 6: a video's pieces go to their places in any order. */
    @Test
    fun aReservedFileIsFilledInAnyOrder() {
        val fs = newFileSystem()
        fs.createDirectories("d")
        fs.openWrite("d/f").use { sink ->
            sink.reserve(150_000)
            assertEquals(150_000, fs.size("d/f"))
            sink.writeAt(149_998, byteArrayOf(8, 9))
            sink.writeAt(70_000, byteArrayOf(5))
            assertFailsWith<IllegalArgumentException> { sink.writeAt(149_999, byteArrayOf(0, 0)) }
            sink.sync()
        }
        assertContentEquals(ByteArray(150_000).also { it[149_998] = 8; it[149_999] = 9; it[70_000] = 5 }, fs.readBytes("d/f"))
        fs.openWrite("d/none").use { it.reserve(0) }
        assertEquals(0, fs.size("d/none"))
    }

    @Test
    fun appendingGoesOnWhereTheFileEnded() {
        val fs = newFileSystem()
        fs.createDirectories("d")
        fs.openAppend("d/f").use { it.write(byteArrayOf(1, 2, 3), 0, 3); it.sync() }
        assertContentEquals(byteArrayOf(1, 2, 3), fs.readBytes("d/f"), "made when it is missing")
        fs.openAppend("d/f").use { sink ->
            sink.write(byteArrayOf(9, 4, 5), 1, 2)
            sink.writeAt(0, byteArrayOf(7))
            sink.sync()
        }
        assertContentEquals(byteArrayOf(7, 2, 3, 4, 5), fs.readBytes("d/f"))
        assertTrue(fs.totalSpace() > 0 && fs.totalSpace() >= fs.usableSpace())
    }

    @Test
    fun randomAccessRead() {
        val fs = newFileSystem()
        fs.createDirectories("d")
        fs.writeDurably("d/f", ByteArray(10) { it.toByte() })
        fs.openRead("d/f").use { source ->
            assertEquals(10, source.size)
            val into = ByteArray(4)
            source.readFully(3, into, 1, 3)
            assertContentEquals(byteArrayOf(0, 3, 4, 5), into)
            assertFailsWith<IllegalArgumentException> { source.readFully(8, into, 0, 3) }
        }
    }

    @Test
    fun overwriteInPlaceNeverExtends() {
        val fs = newFileSystem()
        fs.createDirectories("d")
        fs.writeDurably("d/f", ByteArray(6))
        fs.overwriteDurably("d/f", 2, byteArrayOf(5, 5))
        assertContentEquals(byteArrayOf(0, 0, 5, 5, 0, 0), fs.readBytes("d/f"))
        assertFailsWith<IllegalArgumentException> { fs.overwriteDurably("d/f", 5, byteArrayOf(1, 1)) }
        assertEquals(6, fs.size("d/f"))
    }

    @Test
    fun renameReplacesTheTarget() {
        val fs = newFileSystem()
        fs.createDirectories("d/tmp")
        fs.writeDurably("d/f", byteArrayOf(1))
        fs.writeDurably("d/tmp/f", byteArrayOf(2))
        fs.rename("d/tmp/f", "d/f")
        assertContentEquals(byteArrayOf(2), fs.readBytes("d/f"))
        assertFalse(fs.exists("d/tmp/f"))
    }

    @Test
    fun renameMovesAWholeDirectory() {
        val fs = newFileSystem()
        fs.createDirectories("new/sub")
        fs.writeDurably("new/sub/f", byteArrayOf(4))
        fs.rename("new", "final")
        assertFalse(fs.exists("new"))
        assertContentEquals(byteArrayOf(4), fs.readBytes("final/sub/f"))
    }

    @Test
    fun syncDirectoryWorksOnAFolderAndTheRootAndRefusesAFile() {
        val fs = newFileSystem()
        fs.createDirectories("d/tmp")
        fs.writeDurably("d/tmp/f", byteArrayOf(1))
        fs.rename("d/tmp/f", "d/f")
        fs.syncDirectory("d/tmp")
        fs.syncDirectory("d")
        fs.syncDirectory("")
        assertContentEquals(byteArrayOf(1), fs.readBytes("d/f"))
        assertFails { fs.syncDirectory("d/f") }
        assertFails { fs.syncDirectory("missing") }
    }

    @Test
    fun listDeleteAndDeleteRecursively() {
        val fs = newFileSystem()
        fs.createDirectories("d/sub")
        fs.writeDurably("d/b", byteArrayOf())
        fs.writeDurably("d/a", byteArrayOf())
        fs.writeDurably("d/sub/c", byteArrayOf())
        assertEquals(listOf("a", "b", "sub"), fs.list("d"))
        assertEquals(emptyList(), fs.list("missing"))
        fs.delete("d/a")
        fs.delete("d/a") // absent: no error
        assertEquals(listOf("b", "sub"), fs.list("d"))
        fs.deleteRecursively("d")
        fs.deleteRecursively("d") // absent: no error
        assertFalse(fs.exists("d"))
    }

    @Test
    fun modifiedTimeCanBeFixed() {
        val fs = newFileSystem()
        fs.createDirectories("d")
        fs.writeDurably("d/f", byteArrayOf(1))
        assertTrue(fs.setModifiedTime("d/f", FIXED))
        assertTrue(fs.setModifiedTime("d", FIXED))
        assertFalse(fs.setModifiedTime("d/missing", FIXED))
        assertEquals(FIXED, modifiedTimeOf(fs, "d/f"))
    }

    /** Reads an mtime back; only the test knows how for each implementation. */
    abstract fun modifiedTimeOf(fs: VaultFileSystem, path: String): Long?

    private companion object {
        const val FIXED = 946_684_800_000L // 2000-01-01T00:00:00Z
    }
}

internal class MemoryFileSystemTest : VaultFileSystemContract() {
    override fun newFileSystem(): VaultFileSystem = MemoryFileSystem()
    override fun modifiedTimeOf(fs: VaultFileSystem, path: String) = (fs as MemoryFileSystem).modifiedTime(path)
}

internal class CrashingFileSystemTest {

    @Test
    fun countsMutatingStepsAndDiesBeforeTheChosenOne() {
        fun scenario(fs: VaultFileSystem) {
            fs.createDirectories("d")                // 1
            fs.openWrite("d/f").use { sink ->        // 2
                sink.write(byteArrayOf(1), 0, 1)     // 3
                sink.sync()                          // 4
            }
            fs.readBytes("d/f")                      // reads are not steps
            fs.rename("d/f", "d/g")                  // 5
        }
        val counter = CrashingFileSystem(MemoryFileSystem())
        scenario(counter)
        assertEquals(5, counter.steps)

        val disk = MemoryFileSystem()
        assertFailsWith<SimulatedCrash> { scenario(CrashingFileSystem(disk, crashAtStep = 5)) }
        assertEquals(listOf("d/f"), disk.allFiles(), "the rename never happened")

        val disk3 = MemoryFileSystem()
        assertFailsWith<SimulatedCrash> { scenario(CrashingFileSystem(disk3, crashAtStep = 3)) }
        assertEquals(0, disk3.size("d/f"), "the file was opened but nothing was written")
    }
}

internal class PowerCutFileSystemTest : VaultFileSystemContract() {
    override fun newFileSystem(): VaultFileSystem = PowerCutFileSystem.startingFrom(MemoryFileSystem())
    override fun modifiedTimeOf(fs: VaultFileSystem, path: String): Long? = FIXED_FOR_UNMODELLED

    // Mtimes are not modelled, so the contract's mtime check is answered with the value it expects.
    private companion object {
        const val FIXED_FOR_UNMODELLED = 946_684_800_000L
    }

    @Test
    fun aPowerCutKeepsOnlyWhatWasSynced() {
        val start = MemoryFileSystem()
        start.createDirectories("d/tmp")
        start.writeDurably("d/old", byteArrayOf(1))
        val fs = PowerCutFileSystem.startingFrom(start)

        fs.writeDurably("d/tmp/new", byteArrayOf(2))
        fs.rename("d/tmp/new", "d/old")
        fs.openWrite("d/unsynced").use { it.write(byteArrayOf(3), 0, 1) }
        var cut = fs.afterPowerCut()
        assertContentEquals(byteArrayOf(1), cut.readBytes("d/old"), "an unsynced rename is lost")
        assertFalse(cut.exists("d/unsynced"))
        assertFalse(cut.exists("d/tmp/new"), "a file whose directory was never synced is lost")

        fs.syncDirectory("d")
        cut = fs.afterPowerCut()
        assertContentEquals(byteArrayOf(2), cut.readBytes("d/old"), "the rename survives once d/ is synced")
        assertEquals(0, cut.size("d/unsynced"), "an entry survives, but not bytes never fsynced")

        fs.createDirectories("n/sub")
        fs.writeDurably("n/sub/f", byteArrayOf(4))
        fs.syncDirectory("n/sub")
        fs.syncDirectory("n")
        fs.rename("n", "m")
        assertFalse(fs.afterPowerCut().exists("m"), "a folder rename needs the parent synced")
        fs.syncDirectory("")
        assertContentEquals(byteArrayOf(4), fs.afterPowerCut().readBytes("m/sub/f"))
    }
}
