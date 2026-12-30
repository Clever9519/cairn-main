package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** P14.7a: an item written as it is made (v1's P18.1 drafts, for v2). */
class ItemDraftV2Test {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val recording = NewItemV2(ItemV2.MEDIA_AUDIO, "audio/aac", 1, 1, durationMs = 9_000)

    private fun writeInPieces(draft: ItemDraftV2, bytes: ByteArray) {
        var at = 0
        for (piece in listOf(1, 65_535, 2, 100_000, 7, 70_000)) {
            draft.write(bytes, at, piece)
            at += piece
        }
        draft.write(bytes, at, bytes.size - at)
    }

    @Test
    fun aDraftCommitsAsAPaddedItem() {
        val fs = MemoryFileSystem()
        val bytes = content(300_000, 4)
        TestVaultsV2.create(fs).use { v ->
            val draft = v.beginItem()
            writeInPieces(draft, bytes)
            assertEquals(300_000L, draft.length)
            val item = draft.commit(recording, content(900, 5))
            assertEquals(300_000L, item.plaintextSize)
            assertEquals(ContainerV2.containerSize(ItemKind.BLOB, 300_000), fs.size("vault/files/${item.id.toHex()}.blob"))
            assertContentEquals(VaultCrypto.sha256(bytes), item.captureSha256)
            assertContentEquals(content(900, 5), v.readThumbnail(item.id))
        }
        TestVaultsV2.open(fs).use { v -> assertContentEquals(bytes, TestVaultsV2.readAll(v, v.manifest.items.single())) }
        assertTrue(fs.list("vault/tmp").isEmpty())
    }

    @Test
    fun aDiscardedDraftLeavesNothing() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val files = fs.list("vault/files").toSet()
            val draft = v.beginItem()
            draft.write(content(200_000))
            draft.discard()
            draft.discard()
            assertTrue(fs.list("vault/tmp").isEmpty())
            assertEquals(files, fs.list("vault/files").toSet())
            assertTrue(v.manifest.items.isEmpty())
            assertFailsWith<VaultLockedException> { draft.write(content(10)) }
        }
    }

    @Test
    fun lockingDiscardsAnOpenDraft() {
        val fs = MemoryFileSystem()
        val v = TestVaultsV2.create(fs)
        val draft = v.beginItem()
        draft.write(content(150_000))
        v.lock()
        assertTrue(fs.list("vault/tmp").isEmpty(), "nothing of the draft stays in tmp/")
        assertFailsWith<VaultLockedException> { draft.write(content(10)) }
        assertFailsWith<VaultLockedException> { draft.commit(recording, null) }
        assertFailsWith<VaultLockedException> { v.beginItem() }
        TestVaultsV2.open(fs).use { assertTrue(it.manifest.items.isEmpty()) }
    }

    @Test
    fun otherChangesGoOnWhileADraftIsOpen() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val draft = v.beginItem()
            draft.write(content(70_000))
            v.addItem(photo(), TestVaultsV2.source(content(5_000)), null)
            draft.write(content(70_000))
            draft.commit(recording, null)
            assertEquals(2, v.manifest.items.size)
        }
    }

    @Test
    fun aCrashAtEveryStepOfACommitLeavesTheItemOrNothing() {
        val before = MemoryFileSystem().also { TestVaultsV2.create(it).close() }
        val bytes = content(140_000, 9)
        val op = { fs: com.cairnlabs.core.io.VaultFileSystem ->
            TestVaultsV2.open(fs).use { v -> v.beginItem().apply { write(bytes) }.commit(recording, null) }
            Unit
        }
        val counter = CrashingFileSystem(before.copy())
        op(counter)
        for (step in 1..counter.steps) {
            val disk = before.copy()
            assertFailsWith<SimulatedCrash> { op(CrashingFileSystem(disk, step)) }
            VaultStoreV2(disk).launchSweep()
            TestVaultsV2.open(disk).use { v ->
                v.sweepOrphans()
                when (v.manifest.items.size) {
                    0 -> {}
                    1 -> assertContentEquals(bytes, TestVaultsV2.readAll(v, v.manifest.items.single()), "step $step")
                    else -> error("step $step: two items")
                }
                assertEquals(v.manifest.items.size, disk.list("vault/files").size, "step $step: no stray container")
                assertTrue(disk.list("vault/tmp").isEmpty(), "step $step")
            }
        }
    }
}
