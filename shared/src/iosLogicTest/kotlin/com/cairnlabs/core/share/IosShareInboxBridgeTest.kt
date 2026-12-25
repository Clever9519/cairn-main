package com.cairnlabs.core.share

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.InboxCapture
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Build 23: the share extension and the Lock Screen camera save through the vault's locked inbox, from the App Group's
 * shared folder. What they seal there opens only after an unlock, in the vault, and nothing else crosses over.
 */
class IosShareInboxBridgeTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun vault(): MemoryFileSystem = MemoryFileSystem().also { fs -> TestVaultsV2.create(fs).use { } }

    private fun share(into: MemoryFileSystem, bytes: ByteArray = byteArrayOf(7, 8, 9)) {
        InboxWriterV2(into).save(
            InboxCapture(ItemV2.MEDIA_PHOTO, "image/jpeg", ItemV2.SOURCE_VAULT_CAMERA, 1_763_000_000_000, 800, 600),
            TestVaultsV2.source(bytes),
            null,
        )
    }

    @Test
    fun aSharedPhotoFoldsInAtTheNextUnlock() {
        val live = vault()
        val shared = MemoryFileSystem()
        val bridge = IosShareInboxBridge(live, shared)
        val before = TestVaultsV2.open(live).use { it.items.size }
        assertTrue(bridge.mirror())
        // Only the public header and the inbox key are in the shared folder.
        assertEquals(listOf("vault/inbox.pub", "vault/vault.hdr"), shared.allFiles())
        assertTrue(shared.isDirectory("vault/inbox") && shared.isDirectory("vault/tmp"))
        share(shared)
        assertEquals(1, bridge.collect())
        assertFalse(shared.allFiles().any { it.startsWith("vault/inbox/") && (it.endsWith(".blob") || it.endsWith(".thumb")) })
        TestVaultsV2.open(live).use { assertEquals(before + 1, it.items.size) }
    }

    @Test
    fun mirrorWritesOnlyWhenSomethingChangedAndForgetLeavesNothing() {
        val live = vault()
        val shared = MemoryFileSystem()
        val bridge = IosShareInboxBridge(live, shared)
        bridge.mirror()
        val first = shared.allFiles()
        bridge.mirror()
        assertEquals(first, shared.allFiles())
        bridge.forget()
        assertTrue(shared.allFiles().isEmpty())
        // No vault: nothing to mirror, and the folder stays empty.
        assertFalse(IosShareInboxBridge(MemoryFileSystem(), shared).mirror())
        assertTrue(shared.allFiles().isEmpty())
    }

    @Test
    fun itemsSealedToAnotherVaultAreRemovedNotMoved() {
        val old = vault()
        val shared = MemoryFileSystem()
        IosShareInboxBridge(old, shared).mirror()
        share(shared)
        // The vault was set up again: a new header and key.
        val fresh = vault()
        val before = TestVaultsV2.open(fresh).use { it.items.size }
        assertEquals(0, IosShareInboxBridge(fresh, shared).collect())
        assertFalse(shared.allFiles().any { it.endsWith(".blob") })
        TestVaultsV2.open(fresh).use { assertEquals(before, it.items.size) }
    }

    @Test
    fun halfWrittenSavesAndStrangeNamesNeverMove() {
        val live = vault()
        val shared = MemoryFileSystem()
        val bridge = IosShareInboxBridge(live, shared)
        bridge.mirror()
        shared.createDirectories("vault/tmp")
        shared.writeDurably("vault/tmp/00112233445566778899aabbccddeeff.blob", byteArrayOf(1))
        shared.createDirectories("vault/inbox")
        shared.writeDurably("vault/inbox/ABCDEF.blob", byteArrayOf(2))
        shared.writeDurably("vault/inbox/notes.txt", byteArrayOf(3))
        assertEquals(0, bridge.collect())
        assertFalse(live.allFiles().any { it.contains("notes.txt") || it.contains("ABCDEF") || it.contains("share-") })
        bridge.clearTmp()
        assertFalse(shared.allFiles().any { it.startsWith("vault/tmp/") })
    }
}
