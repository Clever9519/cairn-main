package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P14.5b: the locked inbox (spec v2 §14). */
class InboxV2Test {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val capture = InboxCapture(ItemV2.MEDIA_PHOTO, "image/jpeg", ItemV2.SOURCE_VAULT_CAMERA, 1_763_000_000_000, 800, 600)
    private val shared = InboxCapture(ItemV2.MEDIA_FILE, "text/plain", ItemV2.SOURCE_SHARE_IN, 5, originalName = "Café.txt")

    private fun locked(): MemoryFileSystem = MemoryFileSystem().also { TestVaultsV2.create(it).close() }

    @Test
    fun capturesSavedWhileLockedArriveAtTheNextUnlock() {
        val fs = locked()
        val photo = content(90_000, 4)
        val note = content(500, 5)
        InboxWriterV2(fs).save(capture, source(photo), content(2_000, 6))
        InboxWriterV2(fs).save(shared, source(note), null)
        assertEquals(4, fs.list("vault/inbox").size)
        assertTrue(fs.list("vault/files").isEmpty(), "nothing readable is written while locked")
        TestVaultsV2.open(fs).use { v ->
            assertEquals(2, v.manifest.items.size)
            val (p, n) = v.manifest.items.sortedBy { it.plaintextSize }.reversed()
            assertContentEquals(photo, TestVaultsV2.readAll(v, p))
            assertContentEquals(content(2_000, 6), v.readThumbnail(p.id))
            assertContentEquals(VaultCrypto.sha256(photo), p.captureSha256)
            assertEquals(ItemV2.SOURCE_VAULT_CAMERA, p.source)
            assertEquals(800L, p.width)
            assertEquals("Café.txt", n.originalName)
            assertEquals(0, v.readThumbnail(n.id).size)
            assertTrue(v.manifest.items.all { it.pendingFold == null })
        }
        assertTrue(fs.list("vault/inbox").isEmpty(), "inbox/ is empty after every unlock")
        assertEquals(fs.list("vault/files").size, fs.list("vault/thumbs").size)
        TestVaultsV2.open(fs).use { assertEquals(2, it.manifest.items.size) }
    }

    @Test
    fun withoutInboxPubNothingIsWritten() {
        val fs = locked()
        fs.delete("vault/inbox.pub")
        assertFailsWith<InboxUnavailableException> { InboxWriterV2(fs).save(capture, source(content(10)), null) }
        fs.writeDurably("vault/inbox.pub", ByteArray(31))
        assertFailsWith<InboxUnavailableException> { InboxWriterV2(fs).save(capture, source(content(10)), null) }
        assertTrue(fs.list("vault/inbox").isEmpty())
        assertTrue(fs.list("vault/tmp").isEmpty())
    }

    @Test
    fun aCaptureForAnotherAreaIsMovedNeverOpenedNeverDeleted() {
        val fs = locked()
        val stranger = SecretBytes.random(32).let { s -> AreaKeys.inboxPairOf(s).also { s.close() } }
        fs.writeDurably("vault/inbox.pub", stranger.publicKey)
        InboxWriterV2(fs).save(capture, source(content(1_000)), content(100))
        TestVaultsV2.open(fs).use { v ->
            assertTrue(v.manifest.items.isEmpty())
            assertEquals(0, v.sweepOrphans())
        }
        assertTrue(fs.list("vault/inbox").isEmpty())
        assertEquals(1, fs.list("vault/files").size, "moved to files/, where its own area will find it")
        assertEquals(1, fs.list("vault/thumbs").size)
        stranger.close()
    }

    @Test
    fun aThumbnailWhoseCaptureWasCutShortIsRemoved() {
        val fs = locked()
        // A crash after the thumbnail and before the blob: write one capture, then delete its blob.
        InboxWriterV2(fs).save(capture, source(content(1_000)), content(100))
        fs.delete("vault/inbox/" + fs.list("vault/inbox").single { it.endsWith(".blob") })
        TestVaultsV2.open(fs).use { assertTrue(it.manifest.items.isEmpty()) }
        assertTrue(fs.list("vault/thumbs").isEmpty() && fs.list("vault/inbox").isEmpty())
    }

    // ---- Crashes ---------------------------------------------------------------

    private fun crashEverywhere(before: MemoryFileSystem, op: (VaultFileSystem) -> Unit, check: (MemoryFileSystem, String) -> Unit) {
        val counter = CrashingFileSystem(before.copy())
        op(counter)
        for (step in 1..counter.steps) {
            val disk = before.copy()
            assertFailsWith<SimulatedCrash> { op(CrashingFileSystem(disk, step)) }
            check(disk, "crash before step $step of ${counter.steps}")
        }
        val done = before.copy()
        op(done)
        check(done, "no crash")
    }

    @Test
    fun aFoldCutShortAnywhereNeverLosesTheCapture() {
        val fs = locked()
        val photo = content(70_000, 8)
        InboxWriterV2(fs).save(capture, source(photo), content(300))
        crashEverywhere(fs, { d -> TestVaultsV2.open(d).close() }) { disk, where ->
            VaultStoreV2(disk).launchSweep()
            TestVaultsV2.open(disk).use { v ->
                val item = v.manifest.items.singleOrNull() ?: error("$where: the capture is lost")
                assertNull(item.pendingFold, where)
                assertContentEquals(photo, TestVaultsV2.readAll(v, item), where)
                assertContentEquals(content(300), v.readThumbnail(item.id), where)
                v.sweepOrphans()
            }
            assertTrue(disk.list("vault/inbox").isEmpty(), where)
            assertEquals(listOf(1, 1), listOf(disk.list("vault/files").size, disk.list("vault/thumbs").size), where)
        }
    }

    @Test
    fun aLockedSaveCutShortLeavesAWholeCaptureOrNone() {
        val fs = locked()
        val photo = content(70_000, 9)
        crashEverywhere(fs, { d -> InboxWriterV2(d).save(capture, source(photo), content(300)) }) { disk, where ->
            VaultStoreV2(disk).launchSweep()
            TestVaultsV2.open(disk).use { v ->
                v.manifest.items.singleOrNull()?.let { assertContentEquals(photo, TestVaultsV2.readAll(v, it), where) }
            }
            assertEquals(disk.list("vault/files").size, disk.list("vault/thumbs").size, "$where: no stray thumbnail")
        }
    }
}
