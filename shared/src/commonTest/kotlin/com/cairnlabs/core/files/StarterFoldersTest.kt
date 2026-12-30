package com.cairnlabs.core.files

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P23.6: new vaults and new decoys start with IDs & cards and Health records. */
class StarterFoldersTest {

    private val now = 1_794_657_600_000L
    private val decoyPin = "4821".encodeToByteArray()

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun aNewVaultHasTheTwoFoldersIdsFirst() {
        val fs = MemoryFileSystem()
        AppVaults.phrase().use {
            VaultStoreV2(fs).create(AppVaults.pattern, it, AppVaults.hardware, AppVaults.PARAMETERS, AppVaults.PARAMETERS, starterFoldersAt = now)
        }.use { vault ->
            val library = FilesLibrary(vault, { now })
            assertEquals(listOf("IDs & cards", "Health records"), library.folders.map { it.folder.name })
            assertTrue(library.folders.all { it.folder.forFiles && it.count == 0 })
            assertTrue(StarterFolders.startersEmpty(library.folders))
            assertEquals(StarterFolder.IDS, StarterFolders.of(library.folders[0].folder))

            // A decoy made from it gets its own two, so it looks ordinary.
            AppVaults.phrase().use { p -> vault.setUpDecoy(decoyPin, p, AppVaults.hardware, starterFoldersAt = now) }
        }
        VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).use { decoy ->
            assertEquals(listOf("IDs & cards", "Health records"), FilesLibrary(decoy, { now }).folders.map { it.folder.name })
        }
    }

    @Test
    fun noneWithoutATimeAsInEveryTestVector() {
        AppVaults.create(MemoryFileSystem()).use { assertEquals(emptyList(), it.manifest.albums) }
    }

    @Test
    fun aRenamedStarterOrAnAlbumOfTheSameNameIsOrdinary() {
        assertNull(StarterFolders.of(Album(ObjectId.random(), "IDs", now, null, true)))
        assertNull(StarterFolders.of(Album(ObjectId.random(), "IDs & cards", now, null, false)))
        val health = Album(ObjectId.random(), "Health records", now, null, true)
        assertTrue(StarterFolders.startersEmpty(listOf(FolderRow(health, 0))), "P24.2: one deleted, the other empty: the tip stays")
        assertFalse(StarterFolders.startersEmpty(emptyList()), "no starter: no tip")
        assertFalse(StarterFolders.startersEmpty(listOf(FolderRow(Album(ObjectId.random(), "Travel", now, null, true), 0))), "an ordinary folder only: no tip")
        val ids = Album(ObjectId.random(), "IDs & cards", now, null, true)
        assertFalse(StarterFolders.startersEmpty(listOf(FolderRow(health, 1), FolderRow(ids, 0))), "something filed: no tip")
    }

    @Test
    fun theWordsOfTheStartersAndTheIdeas() {
        assertEquals(listOf("Aadhaar", "PAN card", "Passport", "Driving licence"), StarterFolder.IDS.examples)
        assertEquals(listOf("Prescriptions", "Lab reports", "Insurance card", "Vaccination record"), StarterFolder.HEALTH.examples)
        assertEquals(listOf("Home & vehicle", "Receipts & warranties", "Travel", "Family papers"), StarterFolders.IDEAS)
        assertTrue(StarterFolders.IDEAS.none { idea -> StarterFolder.entries.any { it.folderName == idea } }, "P24.2: no idea is a starter")
        // Every idea is a name the folder dialog accepts.
        for (idea in StarterFolders.IDEAS + StarterFolder.entries.map { it.folderName }) {
            assertNull(com.cairnlabs.core.gallery.AlbumNames.check(idea, emptyList()), idea)
        }
    }
}
