package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.v2.OpenedBackupV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P19.1: each area keeps its own 12 words sealed in its index, and whether the owner saved them (spec §8.3 fields 16, 17). */
class RecoveryWordsTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun words(p: RecoveryPhrase) = p.words().joinToString(" ")

    private val expected by lazy { AppVaults.phrase().use { words(it) } }

    private fun create(fs: MemoryFileSystem, notSaved: Boolean) = AppVaults.phrase().use {
        VaultStoreV2(fs).create(AppVaults.pattern, it, AppVaults.hardware, AppVaults.PARAMETERS, AppVaults.PARAMETERS, wordsNotSaved = notSaved)
    }

    @Test
    fun aNewVaultKeepsItsWordsAndTheyOpenItsRecoverySlot() {
        val fs = MemoryFileSystem()
        create(fs, notSaved = false).use { v ->
            assertTrue(v.wordsKept)
            assertTrue(v.wordsSaved)
            v.recoveryWords()!!.use { assertEquals(expected, words(it)) }
        }
        // Read back from disk after a lock, and they still open the vault's recovery slot.
        AppVaults.open(fs).use { v -> v.recoveryWords()!!.use { p -> VaultStoreV2(fs).unlockWithPhrase(p).close() } }
    }

    @Test
    fun skippedWordsAreKeptMarkedNotSavedUntilMarked() {
        val fs = MemoryFileSystem()
        create(fs, notSaved = true).use { v ->
            assertFalse(v.wordsSaved)
            v.recoveryWords()!!.use { assertEquals(expected, words(it)) }
            val generation = v.manifest.generation
            v.markWordsSaved()
            assertTrue(v.wordsSaved)
            assertEquals(generation + 1, v.manifest.generation, "one commit")
            v.markWordsSaved()
            assertEquals(generation + 1, v.manifest.generation, "and only once")
        }
        AppVaults.open(fs).use { assertTrue(it.wordsSaved, "kept across a lock") }
    }

    @Test
    fun anOlderVaultKeepsNoWordsAndCountsAsSaved() {
        val fs = MemoryFileSystem()
        AppVaults.create(fs).use { v ->
            // As a vault made before P19.1: the index without either field.
            v.commitIndex(v.manifest.copy(generation = v.manifest.generation + 1, recoveryEntropy = null, wordsNotSaved = false))
        }
        AppVaults.open(fs).use { v ->
            assertFalse(v.wordsKept)
            assertTrue(v.wordsSaved)
            assertNull(v.recoveryWords())
        }
    }

    @Test
    fun aBackupNeverHoldsTheWordsAndARestoreKeepsTheTypedOnesAsSaved() {
        val fs = MemoryFileSystem()
        val sink = MemorySink()
        create(fs, notSaved = true).use { v ->
            v.addItem(AppVaults.photo(), AppVaults.source(AppVaults.content(500)), null)
            v.markWordsSaved() // P19.5: no backup before
            v.exportBackup(sink, createdAt = 1)
        }
        val backup = sink.toByteArray()
        AppVaults.phrase().use { p ->
            OpenedBackupV2.open(MemorySource(backup), p).use { o ->
                assertNull(o.manifest.recoveryEntropy, "§15.3: a backup's index never holds the words")
                assertFalse(o.manifest.wordsNotSaved)
            }
        }
        val restored = AppVaults.phrase().use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromBackup(MemorySource(backup), p, AppVaults.pattern, AppVaults.hardware, AppVaults.PARAMETERS)
        }
        restored.use { v ->
            assertTrue(v.wordsSaved, "the words were typed to restore")
            v.recoveryWords()!!.use { assertEquals(expected, words(it)) }
        }
    }

    @Test
    fun aRepairWithTheWordsKeepsThemAsSaved() {
        val fs = MemoryFileSystem()
        create(fs, notSaved = true).close()
        val repaired = AppVaults.phrase().use { p ->
            VaultStoreV2(fs).repairWithPhrase(p, "1234".encodeToByteArray(), AppVaults.hardware, now = 1).vault
        }
        repaired.use { v ->
            assertTrue(v.wordsSaved)
            v.recoveryWords()!!.use { assertEquals(expected, words(it)) }
        }
    }

    @Test
    fun aDecoyKeepsItsOwnWordsAndItsOwnFlag() {
        val fs = MemoryFileSystem()
        val decoyPin = "58392047".encodeToByteArray()
        val decoyPhrase = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 3 + 11).toByte() })
        val decoyWords = words(decoyPhrase)
        AppVaults.create(fs).use { v ->
            decoyPhrase.use { p -> v.setUpDecoy(decoyPin, p, AppVaults.hardware, wordsNotSaved = true) }
            assertTrue(v.wordsSaved, "the parent's own flag is untouched")
            v.recoveryWords()!!.use { assertEquals(expected, words(it), "the parent keeps its own words") }
        }
        VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).use { d ->
            assertFalse(d.wordsSaved)
            assertNotNull(d.recoveryWords()).use { assertEquals(decoyWords, words(it)) }
        }
    }

    // ---- P19.5: no backup of any kind until the words are saved -----------------------

    @Test
    fun noBackupFileAndNoBackupSetUntilTheWordsAreSaved() {
        val fs = MemoryFileSystem()
        val sets = com.cairnlabs.core.backup.set.BackupSets(com.cairnlabs.core.backup.set.BackupSetStore(MemoryFileSystem()), clock = { 1L })
        create(fs, notSaved = true).use { v ->
            v.addItem(AppVaults.photo(), AppVaults.source(AppVaults.content(500)), null)
            kotlin.test.assertFailsWith<WordsNotSavedException> { v.exportBackup(MemorySink(), createdAt = 1) }
            kotlin.test.assertFailsWith<WordsNotSavedException> { sets.startSet(v) }
            v.markWordsSaved()
            val sink = MemorySink()
            v.exportBackup(sink, createdAt = 1)
            assertTrue(sink.toByteArray().isNotEmpty(), "once saved, the backup file is made")
            sets.startSet(v)
        }
    }

    @Test
    fun anOlderVaultBacksUpAsBefore() {
        val fs = MemoryFileSystem()
        AppVaults.create(fs).use { v ->
            v.commitIndex(v.manifest.copy(generation = v.manifest.generation + 1, recoveryEntropy = null, wordsNotSaved = false))
            v.exportBackup(MemorySink(), createdAt = 1)
        }
    }
}
