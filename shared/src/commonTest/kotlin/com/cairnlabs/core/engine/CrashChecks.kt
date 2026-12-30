package com.cairnlabs.core.engine

import com.cairnlabs.core.format.ManifestItem
import com.cairnlabs.core.io.VaultFileSystem
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * What must hold after a crash at any point (docs/VAULT_FORMAT.md §9): after
 * the launch sweep, the vault opens with the pattern, every item the manifest
 * names reads back intact, and once orphans are swept the disk holds exactly
 * what the manifest names and nothing in `tmp/`. Shared by the simulated
 * crash tests and the real process-kill test.
 */
internal object CrashChecks {

    /**
     * Opens [fs] after a crash and checks everything above. [expected] maps
     * each item id the manifest may name to its content, and
     * `thumbnails` likewise. Returns the manifest's items.
     */
    fun recoverAndCheck(
        fs: VaultFileSystem,
        expected: Map<String, ByteArray>,
        thumbnails: Map<String, ByteArray> = emptyMap(),
        where: String,
        open: (VaultFileSystem) -> UnlockedVault = TestVaults::open,
    ): List<ManifestItem> {
        val store = VaultStore(fs)
        store.launchSweep()
        val items = try {
            open(fs).use { vault ->
                for (item in vault.manifest.items) {
                    val want = expected[item.id.toHex()] ?: fail("$where: unexpected item in the manifest")
                    assertContentEquals(want, TestVaults.readAll(vault, item), "$where: content")
                    thumbnails[item.id.toHex()]?.let { assertContentEquals(it, vault.readThumbnail(item.id), "$where: thumbnail") }
                }
                vault.sweepOrphans()
                vault.manifest.items
            }
        } catch (e: Exception) {
            fail("$where: the vault did not open after the crash: $e")
        }
        assertEquals(
            items.map { "${it.id.toHex()}.blob" }.sorted(),
            fs.list("vault/files"),
            "$where: files/ holds exactly what the manifest names",
        )
        assertEquals(
            items.mapNotNull { it.thumbId?.let { t -> "${t.toHex()}.thumb" } }.sorted(),
            fs.list("vault/thumbs"),
            "$where: thumbs/ holds exactly what the manifest names",
        )
        assertTrue(fs.list("vault/tmp").isEmpty(), "$where: tmp/ is empty")
        // A second open must need no repair at all.
        open(fs).use { assertEquals(items, it.manifest.items, "$where: reopen") }
        return items
    }
}
