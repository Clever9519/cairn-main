package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.VaultAlreadyExistsException
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.hardware
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.format.v2.BackupV2
import com.cairnlabs.core.format.v2.OpenedBackupV2
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P14.5d: backup and restore (spec v2 §15). */
class BackupRestoreV2Test {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val a = content(150_000, 1)
    private val b = content(400, 2)

    private class Made(val backup: ByteArray, val vaultId: ByteArray, val ids: List<String>)

    /** An owner with two items, an album and a decoy; returns the owner's backup. */
    private fun made(): Made {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val x = v.addItem(photo(), source(a), content(2_000, 3))
            val y = v.addItem(TestVaultsV2.note(), source(b), null)
            v.setFavourite(x.id, true)
            v.addToAlbum(v.createAlbum("Été", 1).id, listOf(x.id))
            TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(TestVaultsV2.otherPin, p, hardware) }
        }
        return TestVaultsV2.open(fs).use { v ->
            val sink = MemorySink()
            v.exportBackup(sink, createdAt = 77)
            Made(sink.toByteArray(), v.vaultId, v.manifest.items.map { it.id.toHex() })
        }
    }

    @Test
    fun aBackupHoldsTheAreaWithoutItsDecoysKey() {
        val m = made()
        assertTrue(BackupV2.verify(MemorySource(m.backup)))
        TestVaultsV2.phrase().use { p ->
            OpenedBackupV2.open(MemorySource(m.backup), p).use { o ->
                assertEquals(2, o.manifest.items.size)
                assertTrue(o.manifest.children.isEmpty(), "§15.3: no children in a backup")
                assertEquals(77, o.createdAt)
                assertContentEquals(m.vaultId, o.vaultId)
            }
        }
    }

    @Test
    fun aRestoreMakesANewVaultWithEverythingButTheDecoy() {
        val m = made()
        val fs = MemoryFileSystem()
        val restored = TestVaultsV2.phrase().use { p ->
            VaultStoreV2(fs).restoreFromBackup(MemorySource(m.backup), p, "5555".encodeToByteArray(), hardware, TestVaultsV2.PARAMETERS)
        }
        restored.use { v ->
            assertFalse(v.vaultId.contentEquals(m.vaultId), "a fresh vault_id")
            assertEquals(m.ids, v.manifest.items.map { it.id.toHex() }, "the ids are kept")
            val (x, y) = v.manifest.items
            assertContentEquals(a, TestVaultsV2.readAll(v, x))
            assertContentEquals(content(2_000, 3), v.readThumbnail(x.id))
            assertContentEquals(b, TestVaultsV2.readAll(v, y))
            assertTrue(x.favourite)
            assertEquals("Été", v.manifest.albums.single().name)
            assertTrue(v.manifest.children.isEmpty())
            assertEquals((0..2).filter { it != v.area }, v.manifest.freeAreas)
        }
        TestVaultsV2.open(fs, "5555".encodeToByteArray()).close()
        assertFailsWith<WrongCredentialException> { TestVaultsV2.open(fs, TestVaultsV2.otherPin) }
        TestVaultsV2.phrase().use { p -> VaultStoreV2(fs).unlockWithPhrase(p).close() }
        assertEquals(fs.list("vault/files").size, fs.list("vault/thumbs").size)
    }


    /** P10.4 decision 4: a restore sets the date to the later of the backup's own date and its created_at. */
    private fun restoredLastBackup(vaultLastBackup: Long, createdAt: Long): Long {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v -> v.addItem(photo(), source(b), null) }
        val backup = TestVaultsV2.open(fs).use { v ->
            if (vaultLastBackup != 0L) v.setLastBackupAt(vaultLastBackup)
            MemorySink().also { v.exportBackup(it, createdAt) }.toByteArray()
        }
        return TestVaultsV2.phrase().use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromBackup(MemorySource(backup), p, TestVaultsV2.pin, hardware, TestVaultsV2.PARAMETERS)
        }.use { it.manifest.lastBackupAt }
    }

    @Test
    fun restoreTakesTheBackupsDate() {
        assertEquals(77L, restoredLastBackup(vaultLastBackup = 0, createdAt = 77), "never recorded: the backup's own date")
        assertEquals(77L, restoredLastBackup(vaultLastBackup = 7, createdAt = 77), "an older recorded date gives way")
        assertEquals(200L, restoredLastBackup(vaultLastBackup = 200, createdAt = 77), "a later recorded date is kept")
    }
    @Test
    fun aRestoreRefusesAWrongPhraseAnExistingVaultAndADamagedFile() {
        val m = made()
        TestVaultsV2.otherPhrase().use { p ->
            assertFailsWith<WrongCredentialException> { VaultStoreV2(MemoryFileSystem()).restoreFromBackup(MemorySource(m.backup), p, TestVaultsV2.pin, hardware, TestVaultsV2.PARAMETERS) }
        }
        val existing = MemoryFileSystem().also { TestVaultsV2.create(it).close() }
        TestVaultsV2.phrase().use { p ->
            assertFailsWith<VaultAlreadyExistsException> { VaultStoreV2(existing).restoreFromBackup(MemorySource(m.backup), p, TestVaultsV2.pin, hardware, TestVaultsV2.PARAMETERS) }
            val cut = m.backup.copyOf(m.backup.size - 1)
            assertFailsWith<com.cairnlabs.core.format.v2.DamagedV2Exception> { VaultStoreV2(MemoryFileSystem()).restoreFromBackup(MemorySource(cut), p, TestVaultsV2.pin, hardware, TestVaultsV2.PARAMETERS) }
        }
    }

    @Test
    fun aDecoyBacksItselfUpTheSameWay() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v -> TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(TestVaultsV2.otherPin, p, hardware) } }
        val backup = TestVaultsV2.open(fs, TestVaultsV2.otherPin).use { v ->
            v.addItem(photo(), source(a), null)
            MemorySink().also { v.exportBackup(it, 1) }.toByteArray()
        }
        TestVaultsV2.otherPhrase().use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromBackup(MemorySource(backup), p, TestVaultsV2.pin, hardware, TestVaultsV2.PARAMETERS).use { v ->
                assertContentEquals(a, TestVaultsV2.readAll(v, v.manifest.items.single()))
            }
        }
    }

    @Test
    fun aRestoreCutShortLeavesNoVaultOrAWholeOne() {
        val m = made()
        val op = { d: com.cairnlabs.core.io.VaultFileSystem ->
            TestVaultsV2.phrase().use { p -> VaultStoreV2(d).restoreFromBackup(MemorySource(m.backup), p, TestVaultsV2.pin, hardware, TestVaultsV2.PARAMETERS).close() }
        }
        val counter = CrashingFileSystem(MemoryFileSystem())
        op(counter)
        val outcomes = mutableSetOf<Boolean>()
        for (step in 1..counter.steps step 3) {
            val disk = MemoryFileSystem()
            assertFailsWith<SimulatedCrash> { op(CrashingFileSystem(disk, step)) }
            VaultStoreV2(disk).launchSweep()
            val exists = VaultStoreV2(disk).exists()
            outcomes += exists
            if (exists) TestVaultsV2.open(disk).use { v -> assertContentEquals(a, TestVaultsV2.readAll(v, v.manifest.items.first())) }
            else assertFalse(disk.exists("vault.new"))
        }
        assertTrue(false in outcomes)
    }

    // ---- P12.3c case 1.6: a restore's passed timers are moved inside the restore, so a kill cannot lose them ----

    private val day = RESTORE_TIMER_GRACE_MS
    private val now = 1_800_000_000_000L

    /** An owner with two items whose timers ran out long ago and one still running; returns its backup. */
    private fun withTimers(): ByteArray {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val past1 = v.addItem(photo(), source(a), null)
            val past2 = v.addItem(photo(), source(b), null)
            val future = v.addItem(photo(), source(content(300, 4)), null)
            v.setDeleteAfter(listOf(past1.id, past2.id), now - 90 * day)
            v.setDeleteAfter(listOf(future.id), now + 3 * day)
            val sink = MemorySink()
            v.exportBackup(sink, createdAt = 77)
            return sink.toByteArray()
        }
    }

    @Test
    fun aRestoreMovesPassedTimersADayAheadOnDisk() {
        val backup = withTimers()
        val fs = MemoryFileSystem()
        var moved = -1
        TestVaultsV2.phrase().use { p ->
            VaultStoreV2(fs).restoreFromBackup(
                MemorySource(backup), p, TestVaultsV2.pin, hardware, TestVaultsV2.PARAMETERS,
                postponeTimersAt = now, onTimersPostponed = { moved = it },
            ).close()
        }
        assertEquals(2, moved)
        // A plain unlock afterwards, with nothing held in memory: the sweep at that time deletes nothing.
        TestVaultsV2.open(fs).use { v ->
            assertEquals(listOf(now + day, now + day, now + 3 * day), v.manifest.items.map { it.deleteAfter })
            assertEquals(0, com.cairnlabs.core.gallery.Timers.sweep(v, now))
            assertEquals(3, v.items.size)
            assertEquals(2, com.cairnlabs.core.gallery.Timers.sweep(v, now + day), "a day later, without a Keep, they go")
        }
    }

    /**
     * P12.1b review: the time is read before the download, Argon2id and the build, so a timer due while they run is
     * moved too and counted; since the P12.3b review, one due after the restore's hour keeps its own time.
     */
    @Test
    fun aTimerDueDuringTheRestoreIsMovedAndCountedButOneDueLaterIsNot() {
        val fs = MemoryFileSystem()
        val backup = TestVaultsV2.create(fs).use { v ->
            val soon = v.addItem(photo(), source(a), null)
            val inTwoHours = v.addItem(photo(), source(b), null)
            val later = v.addItem(photo(), source(b), null)
            v.setDeleteAfter(listOf(soon.id), now + 60_000)
            v.setDeleteAfter(listOf(inTwoHours.id), now + 2 * 60 * 60_000)
            v.setDeleteAfter(listOf(later.id), now + 2 * day)
            MemorySink().also { v.exportBackup(it, createdAt = 77) }.toByteArray()
        }
        val into = MemoryFileSystem()
        var moved = -1
        TestVaultsV2.phrase().use { p ->
            VaultStoreV2(into).restoreFromBackup(
                MemorySource(backup), p, TestVaultsV2.pin, hardware, TestVaultsV2.PARAMETERS,
                postponeTimersAt = now, onTimersPostponed = { moved = it },
            ).close()
        }
        assertEquals(1, moved, "the one due while the restore runs")
        TestVaultsV2.open(into).use { v ->
            // P12.3b review: a timer due after the restore's hour keeps its own time; it is not pushed to a day.
            assertEquals(listOf(now + day, now + 2 * 60 * 60_000, now + 2 * day), v.manifest.items.map { it.deleteAfter })
            assertEquals(0, com.cairnlabs.core.gallery.Timers.sweep(v, now + 10 * 60_000), "a restore that took 10 minutes")
        }
    }

    @Test
    fun withoutATimeNothingIsMoved() {
        val fs = MemoryFileSystem()
        var moved = -1
        TestVaultsV2.phrase().use { p ->
            VaultStoreV2(fs).restoreFromBackup(
                MemorySource(withTimers()), p, TestVaultsV2.pin, hardware, TestVaultsV2.PARAMETERS, onTimersPostponed = { moved = it },
            ).close()
        }
        assertEquals(0, moved)
        TestVaultsV2.open(fs).use { v -> assertEquals(now - 90 * day, v.manifest.items.first().deleteAfter) }
    }

    @Test
    fun aRestoreKilledAtAnyStepNeverLetsTheNextUnlockDeleteAPassedTimer() {
        val backup = withTimers()
        val op = { d: com.cairnlabs.core.io.VaultFileSystem ->
            TestVaultsV2.phrase().use { p ->
                VaultStoreV2(d).restoreFromBackup(MemorySource(backup), p, TestVaultsV2.pin, hardware, TestVaultsV2.PARAMETERS, postponeTimersAt = now).close()
            }
        }
        val counter = CrashingFileSystem(MemoryFileSystem())
        op(counter)
        var whole = 0
        for (step in 1..counter.steps) {
            val disk = MemoryFileSystem()
            assertFailsWith<SimulatedCrash> { op(CrashingFileSystem(disk, step)) }
            VaultStoreV2(disk).launchSweep()
            if (!VaultStoreV2(disk).exists()) continue
            whole++
            TestVaultsV2.open(disk).use { v ->
                assertEquals(0, com.cairnlabs.core.gallery.Timers.sweep(v, now), "step $step: the first unlock's sweep deletes nothing")
                assertEquals(3, v.items.size)
            }
        }
        assertTrue(whole > 0, "some kills land after the rename")
    }

    @Test
    fun anyBackupReportsHowManyMoved() {
        val fs = MemoryFileSystem()
        val result = TestVaultsV2.phrase().use { p ->
            com.cairnlabs.core.engine.upgrade.AnyBackup.restore(
                VaultStoreV2(fs), MemorySource(withTimers()), p, TestVaultsV2.pin, hardware, TestVaultsV2.PARAMETERS,
                allowPartial = false, onProgress = { _, _ -> }, postponeTimersAt = now,
            )
        }
        result.vault.use { assertEquals(2, result.postponedTimers) }
        assertEquals(77L, result.backupCreatedAt, "P12.3b K8: the backup's own date, for the last page")
    }
}

