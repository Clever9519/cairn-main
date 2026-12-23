package com.cairnlabs.core.limits

import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.FolderSetSource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.InboxCapture
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.engine.v2.repairWithPhrase
import com.cairnlabs.core.engine.v2.restoreFromSet
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Phase 11 §4.2 and rule 2.1: nothing saved is ever held back. With 500 items and no Pro anywhere, restore, repair,
 * the locked inbox's fold-in and Recently deleted's Restore all keep every one. None of them takes an allowance.
 */
class NeverLimitedTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    /** 500 items, well past every limit. */
    private fun full(): MemoryFileSystem = MemoryFileSystem().also { fs ->
        TestVaultsV2.create(fs).use { v ->
            v.fill(ItemV2.MEDIA_PHOTO, 300)
            v.fill(ItemV2.MEDIA_VIDEO, 100)
            v.fill(ItemV2.MEDIA_FILE, 100)
        }
    }

    private fun assertAllThere(items: List<ItemV2>, extraPhotos: Int = 0) {
        val counts = MediaCounts.of(items)
        assertEquals(300 + extraPhotos, counts.photos.size)
        assertEquals(100, counts.videos.size)
        assertEquals(100, counts.files.size)
    }

    @Test
    fun recentlyDeletedRestoresAllOfThem() {
        TestVaultsV2.open(full()).use { v ->
            val ids = v.items.map { it.id }
            v.moveToRecentlyDeleted(ids, 5)
            assertEquals(100, freeAllowance(v).allowance(LimitKind.PHOTOS))
            v.restore(ids)
            assertAllThere(v.items)
            assertEquals(0, freeAllowance(v).allowance(LimitKind.PHOTOS))
        }
    }

    @Test
    fun aRestoreFromABackupBringsBackAllOfThem() {
        val fs = full()
        val sets = MemoryFileSystem()
        val folder = TestVaultsV2.open(fs).use { v ->
            val bundle = BackupSets(BackupSetStore(MemoryFileSystem()), clock = { 77 }).startSet(v)
            val folder = "sets/" + BackupSetV1.folderName(bundle.setId)
            sets.createDirectories(folder)
            sets.writeDurably("$folder/${BackupSetV1.HEAD}", bundle.head)
            for (piece in bundle.pieces) {
                val dir = if (piece.name.endsWith(".thumb")) "vault/thumbs" else "vault/files"
                sets.writeDurably("$folder/${piece.name}", fs.readBytes("$dir/${piece.name}"))
            }
            folder
        }
        val restored = TestVaultsV2.phrase().use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromSet(
                FolderSetSource(sets, folder), p, "5555".encodeToByteArray(), TestVaultsV2.hardware, TestVaultsV2.PARAMETERS,
            )
        }
        restored.vault.use { v ->
            assertEquals(500, restored.restored)
            assertEquals(0, restored.leftOut)
            assertAllThere(v.items)
        }
    }

    @Test
    fun repairKeepsAllOfThem() {
        val fs = full()
        TestVaultsV2.phrase().use { p -> VaultStoreV2(fs).repairWithPhrase(p, "7777".encodeToByteArray(), TestVaultsV2.hardware, now = 5) }
            .vault.use { assertAllThere(it.items) }
    }

    @Test
    fun whatWasCapturedWhileLockedFoldsInOverTheLimit() {
        val fs = full()
        InboxWriterV2(fs).save(
            InboxCapture(ItemV2.MEDIA_PHOTO, "image/jpeg", ItemV2.SOURCE_VAULT_CAMERA, 1_763_000_000_000, 800, 600),
            TestVaultsV2.source(byteArrayOf(1, 2, 3)),
            null,
        )
        TestVaultsV2.open(fs).use { assertAllThere(it.items, extraPhotos = 1) }
    }
}
