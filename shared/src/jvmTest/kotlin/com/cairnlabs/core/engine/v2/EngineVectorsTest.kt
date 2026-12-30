package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.v2.SampleV2
import com.cairnlabs.core.io.MemoryFileSystem
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The frozen vector `testvectors/v2/vault/` (spec v2 §20) opened through the
 * engine, not only the format layer: whatever P14.5 builds must open a vault
 * written to the frozen bytes.
 */
class EngineVectorsTest {

    private val root = File(File(System.getProperty("vault.testvectors")!!), "v2")

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    /** The vector's `vault/` folder, copied into memory. */
    internal fun disk(): MemoryFileSystem {
        val fs = MemoryFileSystem()
        val base = File(root, "vault")
        base.walkTopDown().forEach { f ->
            val rel = "vault/" + f.relativeTo(base).invariantSeparatorsPath
            if (f.isDirectory) fs.createDirectories(rel.trimEnd('/')) else fs.writeDurably(rel, f.readBytes())
        }
        fs.createDirectories("vault/tmp")
        return fs
    }

    private fun expected(name: String) = File(root, "expected/$name").readBytes()

    @Test
    fun theOwnersPinOpensAreaZeroWithEveryItem() {
        val fs = disk()
        VaultStoreV2(fs).unlock(SampleV2.OWNER_PIN.encodeToByteArray(), SampleV2.TestKeystore).use { v ->
            assertEquals(0, v.area)
            assertFalse(v.openedByDuress)
            assertEquals(10, v.manifest.items.size, "7 items, the finished fold and the two waiting captures")
            val names = listOf("photo-a.bin", "photo-b.bin", "video.bin", "note.bin", "recording.bin", "lease.pdf", "folded.bin")
            for ((item, name) in v.manifest.items.take(7).zip(names)) {
                assertContentEquals(expected(name), TestVaultsV2.readAll(v, item), name)
            }
            assertContentEquals(expected("photo-a.thumb.bin"), v.readThumbnail(v.manifest.items[0].id))
            assertEquals(0, v.readThumbnail(v.manifest.items[3].id).size)
        }
    }

    @Test
    fun theDecoyAndDuressPinsOpenAreaOneAndThePhrasesTheirOwn() {
        val fs = disk()
        VaultStoreV2(fs).unlock(SampleV2.DECOY_PIN.encodeToByteArray(), SampleV2.TestKeystore).use { v ->
            assertEquals(1, v.area)
            assertFalse(v.openedByDuress)
            // Unlocked first, the decoy takes in both captures sealed to its key, the one the owner's fold left
            // cut short included (V-1 (b), and the clarification on a capture another area took in).
            assertEquals(3, v.manifest.items.size)
            val bySize = v.manifest.items.associateBy { it.plaintextSize }
            assertContentEquals(expected("decoy-photo.bin"), TestVaultsV2.readAll(v, bySize.getValue(50_000)))
            assertContentEquals(expected("pending.bin"), TestVaultsV2.readAll(v, bySize.getValue(10_000)))
            assertContentEquals(expected("inbox-decoy.bin"), TestVaultsV2.readAll(v, bySize.getValue(15_000)))
        }
        // The owner then lets the cut-short capture go, and folds only its own: 7 + 1.
        VaultStoreV2(fs).unlock(SampleV2.OWNER_PIN.encodeToByteArray(), SampleV2.TestKeystore).use { v ->
            assertEquals(8, v.manifest.items.size)
            assertTrue(v.manifest.items.none { it.plaintextSize == 10_000L })
        }
        VaultStoreV2(fs).unlock(SampleV2.DECOY_PIN.encodeToByteArray(), SampleV2.TestKeystore).use { v ->
            assertContentEquals(expected("pending.bin"), TestVaultsV2.readAll(v, v.manifest.items.single { it.plaintextSize == 10_000L }))
        }
        val facts = mapOf(0 to "average artist walnut raw ladder crime quote exact beyond shrimp pen tide",
            1 to "surface catalog reopen sea size snow position essence split recycle lobster just")
        for ((area, words) in facts) {
            RecoveryPhrase.parse(words).use { p -> VaultStoreV2(fs).unlockWithPhrase(p).use { assertEquals(area, it.area) } }
        }
        // Last, the duress PIN: area 1 opens, and every other key is gone at once (§13 step 1).
        VaultStoreV2(fs).unlock(SampleV2.DURESS_PIN.encodeToByteArray(), SampleV2.TestKeystore).use { v ->
            assertEquals(1, v.area)
            assertTrue(v.openedByDuress)
        }
        RecoveryPhrase.parse(facts.getValue(0)).use { p ->
            kotlin.test.assertFailsWith<com.cairnlabs.core.engine.WrongCredentialException> { VaultStoreV2(fs).unlockWithPhrase(p) }
        }
        kotlin.test.assertFailsWith<com.cairnlabs.core.engine.WrongCredentialException> {
            VaultStoreV2(fs).unlock(SampleV2.OWNER_PIN.encodeToByteArray(), SampleV2.TestKeystore)
        }
    }

    /**
     * §14.4 on the frozen bytes: the owner finishes the fold cut short (from
     * `pending_fold`), folds the capture sealed to its own key and, as the
     * parent, the one sealed to the decoy's; `inbox/` is then empty.
     */
    @Test
    fun theOwnerFinishesTheFoldAndTakesInBothWaitingCaptures() {
        val fs = disk()
        VaultStoreV2(fs).unlock(SampleV2.OWNER_PIN.encodeToByteArray(), SampleV2.TestKeystore).use { v ->
            assertEquals(10, v.manifest.items.size)
            assertTrue(v.manifest.items.all { it.pendingFold == null })
            val bySize = v.manifest.items.associateBy { it.plaintextSize }
            assertContentEquals(expected("pending.bin"), TestVaultsV2.readAll(v, bySize.getValue(10_000)))
            assertContentEquals(expected("pending.thumb.bin"), v.readThumbnail(bySize.getValue(10_000).id))
            assertContentEquals(expected("inbox-own.bin"), TestVaultsV2.readAll(v, bySize.getValue(20_000)))
            val shared = bySize.getValue(15_000)
            assertContentEquals(expected("inbox-decoy.bin"), TestVaultsV2.readAll(v, shared))
            assertEquals("Notes from the call.txt", shared.originalName)
            assertContentEquals(expected("inbox-decoy.thumb.bin"), v.readThumbnail(shared.id))
        }
        assertTrue(fs.list("vault/inbox").isEmpty())
        // The decoy no longer sees the capture its parent took in (§14.4: what V-1 (b) leaves).
        VaultStoreV2(fs).unlock(SampleV2.DECOY_PIN.encodeToByteArray(), SampleV2.TestKeystore).use { assertEquals(1, it.manifest.items.size) }
        VaultStoreV2(fs).unlock(SampleV2.OWNER_PIN.encodeToByteArray(), SampleV2.TestKeystore).use { assertEquals(10, it.manifest.items.size) }
    }

    /** The restore vector the freeze left for P14.5 (spec §20): both frozen backups restored into new vaults. */
    @Test
    fun bothFrozenBackupsRestoreIntoNewVaults() {
        val owner = "average artist walnut raw ladder crime quote exact beyond shrimp pen tide"
        val decoy = "surface catalog reopen sea size snow position essence split recycle lobster just"
        RecoveryPhrase.parse(owner).use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromBackup(
                com.cairnlabs.core.crypto.MemorySource(File(root, "backup/sample.vault").readBytes()), p,
                "1234".encodeToByteArray(), SampleV2.TestKeystore, com.cairnlabs.core.crypto.Argon2idParameters.FLOOR,
            ).use { v ->
                assertEquals(7, v.manifest.items.size)
                assertTrue(v.manifest.children.isEmpty())
                val names = listOf("photo-a.bin", "photo-b.bin", "video.bin", "note.bin", "recording.bin", "lease.pdf", "folded.bin")
                for ((item, name) in v.manifest.items.zip(names)) assertContentEquals(expected(name), TestVaultsV2.readAll(v, item), name)
                assertEquals(listOf(SampleV2.ALBUM_NAME, SampleV2.FOLDER_NAME), v.manifest.albums.map { it.name }, "a backup carries folders as albums (P20.4)")
                assertTrue(v.manifest.albums.last().forFiles)
            }
        }
        RecoveryPhrase.parse(decoy).use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromBackup(
                com.cairnlabs.core.crypto.MemorySource(File(root, "decoy-backup/sample.vault").readBytes()), p,
                "1234".encodeToByteArray(), SampleV2.TestKeystore, com.cairnlabs.core.crypto.Argon2idParameters.FLOOR,
            ).use { v ->
                assertContentEquals(expected("decoy-photo.bin"), TestVaultsV2.readAll(v, v.manifest.items.single()))
                assertContentEquals(expected("decoy-photo.thumb.bin"), v.readThumbnail(v.manifest.items.single().id))
            }
        }
    }

    @Test
    fun anUnlockWritesTheOpenAreasKeyToInboxPub() {
        val fs = disk()
        val owners = fs.readBytes("vault/inbox.pub")
        VaultStoreV2(fs).unlock(SampleV2.DECOY_PIN.encodeToByteArray(), SampleV2.TestKeystore).close()
        assertFalse(owners.contentEquals(fs.readBytes("vault/inbox.pub")), "the decoy was unlocked last (V-1 (b))")
        VaultStoreV2(fs).unlock(SampleV2.OWNER_PIN.encodeToByteArray(), SampleV2.TestKeystore).close()
        assertContentEquals(owners, fs.readBytes("vault/inbox.pub"))
    }
}
