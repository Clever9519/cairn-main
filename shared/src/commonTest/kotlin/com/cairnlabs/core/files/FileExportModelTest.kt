package com.cairnlabs.core.files

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P16.5: one file exported, through the system "save as" picker, straight from the vault to where the owner chose. */
class FileExportModelTest {

    private lateinit var vault: UnlockedVaultV2
    private var holds = 0
    private val outcomes = ArrayList<ExportOutcome>()

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
    }

    @AfterTest
    fun tearDown() = vault.close()

    /** Where the picker's document would be: what was written, and whether it was closed. */
    private class Destination(private val beforeWrite: (Int) -> Unit = {}) : ByteSink, AutoCloseable {
        val bytes = ArrayList<Byte>()
        var writes = 0
        var closed = false

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            beforeWrite(writes++)
            for (i in offset until offset + length) this.bytes += bytes[i]
        }

        override fun close() {
            closed = true
        }
    }

    private fun file(bytes: ByteArray): ItemV2 =
        vault.addItem(
            NewItemV2(ItemV2.MEDIA_FILE, "application/pdf", createdAt = 1, addedAt = 1, originalName = "Lease.pdf"),
            AppVaults.source(bytes),
            null,
        )

    private fun model(open: (ItemV2) -> ByteSink?) = FileExportModel(
        vault, open, worker = { it() }, main = { it() },
        holdIdle = { holds++; ({ holds-- }) },
    )

    @Test
    fun exportStreamsTheWholeFile() {
        val bytes = AppVaults.content(300_000, seed = 3) // five chunks
        val item = file(bytes)
        val out = Destination()
        val opened = ArrayList<ItemV2>()
        val m = model { opened += it; out }
        m.export(item) { outcomes += it }
        assertEquals(listOf(item.id), opened.map { it.id })
        assertContentEquals(bytes, out.bytes.toByteArray())
        assertTrue(out.writes > 1, "streamed, not one buffer")
        assertTrue(out.closed)
        assertEquals(listOf(ExportOutcome.SAVED), outcomes)
        assertEquals(ExportOutcome.SAVED, m.outcome)
        assertEquals(1f, m.progress)
        assertFalse(m.running)
        assertEquals(0, holds, "the idle hold ends with the export")
    }

    @Test
    fun cancelledWritesNothing() {
        val item = file(AppVaults.content(300_000))
        // The picker was cancelled: there is nowhere to write.
        val m = model { null }
        m.export(item) { outcomes += it }
        assertEquals(listOf(ExportOutcome.CANCELLED), outcomes)
        assertFalse(m.running)
        assertEquals(0, holds)

        // Stopped by the owner after the first chunk: nothing more is written.
        lateinit var stopping: FileExportModel
        val out = Destination { writes -> if (writes == 0) stopping.cancel() }
        stopping = model { out }
        stopping.export(item) { outcomes += it }
        assertEquals(ExportOutcome.CANCELLED, outcomes.last())
        assertEquals(1, out.writes, "nothing after the stop")
        assertTrue(out.closed)
        assertFalse(stopping.running)
        assertEquals(0, holds)
    }

    @Test
    fun aLockStopsItAndSaysLocked() {
        val bytes = AppVaults.content(300_000)
        val item = file(bytes)
        val out = Destination { writes -> if (writes == 0) vault.lock() }
        val m = model { out }
        m.export(item) { outcomes += it }
        assertEquals(listOf(ExportOutcome.LOCKED), outcomes)
        assertEquals(1, out.writes, "nothing is written after the lock")
        assertTrue(out.bytes.size < bytes.size)
        assertTrue(out.closed)
        assertFalse(m.running)
        assertEquals(0, holds)

        // An export asked for after the lock does not start.
        val late = Destination()
        model { late }.export(item) { outcomes += it }
        assertEquals(ExportOutcome.LOCKED, outcomes.last())
        assertEquals(0, late.writes)
    }

    @Test
    fun aDestinationThatFailsSaysFailed() {
        val item = file(AppVaults.content(1_000))
        model { throw IllegalStateException("the provider went away") }.export(item) { outcomes += it }
        val broken = Destination { throw IllegalStateException("disk full") }
        model { broken }.export(item) { outcomes += it }
        assertEquals(listOf(ExportOutcome.FAILED, ExportOutcome.FAILED), outcomes)
        assertTrue(broken.closed)
        assertEquals(0, holds)
    }
}
