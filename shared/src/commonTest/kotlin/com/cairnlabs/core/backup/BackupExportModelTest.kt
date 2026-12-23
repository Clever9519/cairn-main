package com.cairnlabs.core.backup

import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.FakeHardwareSecret
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.AppVaults.content
import com.cairnlabs.core.engine.v2.AppVaults.photo
import com.cairnlabs.core.engine.v2.AppVaults.readAll
import com.cairnlabs.core.engine.v2.AppVaults.source
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.restoreFromBackup
import com.cairnlabs.core.engine.verifyBackup
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P10.1: backup export through its view model, with a fake document in place
 * of the system file picker's and a real vault in memory
 * (docs/OVERNIGHT_PLAN.md decisions 3 and 4).
 */
class BackupExportModelTest {

    private val fs = MemoryFileSystem()
    private lateinit var vault: UnlockedVaultV2
    private val contents = listOf(content(150_000), content(40_000, seed = 2))

    private val events = mutableListOf<String>()
    private val lockedOutcomes = mutableListOf<String>()
    private val suggested = mutableListOf<String>()
    private val work = ArrayDeque<() -> Unit>()
    private var deferWork = false

    /** What the "picker" returns; null is a cancel. */
    private var picked: FakeDocument? = FakeDocument()

    /** A document in memory, with the ways a provider can misbehave. */
    private inner class FakeDocument(
        val readable: Boolean = true,
        val deletable: Boolean = true,
    ) : BackupDocument {
        val sink = MemorySink()
        var deleted = false
        var deleteCalls = 0
        var synced = false
        var closed = false

        /** Runs before each write, with the bytes written so far. */
        var beforeWrite: (Long) -> Unit = {}

        /** Runs before each read of the read-back check. */
        var beforeRead: () -> Unit = {}

        /** Flips a byte in what is read back, as storage that lost something would. */
        var corruptOnRead = false

        /** What it is called while it is written, and once it is whole. */
        var partName = "backup-2026-11-13.vault"
        var wholeName = "backup-2026-11-13.vault"
        override val name get() = if (synced) wholeName else partName

        override fun openForWriting(): BackupSink = object : BackupSink {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                beforeWrite(sink.size.toLong())
                sink.write(bytes, offset, length)
            }

            override fun sync() { synced = true }
            override fun close() { closed = true }
        }

        override fun openForReading(): FileSource? {
            if (!readable) return null
            val bytes = sink.toByteArray()
            if (corruptOnRead) bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 1).toByte()
            val memory = MemorySource(bytes)
            return object : FileSource {
                override val size: Long get() = memory.size
                override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
                    beforeRead()
                    memory.readFully(position, into, offset, length)
                }

                override fun close() {}
            }
        }

        override fun delete(): Boolean {
            deleteCalls++
            if (deletable) deleted = true
            return deletable
        }
    }

    private val backupNow = 1_762_990_000_000

    private fun model() = BackupExportModel(
        vault = vault,
        chooseDocument = { name, onResult ->
            suggested += name
            onResult(picked)
        },
        worker = { task -> if (deferWork) work.addLast(task) else task() },
        main = { it() },
        suggestedName = { backupFileName(2026, 11, 13) },
        now = { backupNow },
        holdIdle = {
            events += "idle held"
            ({ events += "idle released" })
        },
        keepScreenOn = { on -> events += if (on) "screen kept on" else "screen free" },
        onLockedOutcome = { lockedOutcomes += it },
    )

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(fs)
        vault.addItem(photo(), source(contents[0]), content(3_000, seed = 7))
        vault.addItem(photo(), source(contents[1]), null)
    }

    @AfterTest
    fun tearDown() {
        if (!vault.isLocked) vault.close()
    }

    // ---- Saved -------------------------------------------------------------------------

    @Test
    fun anExportIsWrittenCheckedAndRestoresOnAnotherPhone() {
        val document = picked!!
        val m = model()
        m.start()

        assertEquals(listOf("backup-2026-11-13.vault"), suggested, "the picker opens with the default name")
        assertEquals(ExportStep.IDLE, m.step)
        assertEquals(ExportResult.SAVED_AND_CHECKED, m.result)
        assertNull(m.partialDeleted, "nothing to delete")
        assertEquals(1f, m.progress)
        assertTrue(document.synced && document.closed)
        assertFalse(document.deleted)
        assertEquals(document.sink.size.toLong(), m.savedBytes)
        assertEquals("backup-2026-11-13.vault", m.documentName)
        assertEquals(listOf("idle held", "screen kept on", "screen free", "idle released"), events)
        assertTrue(lockedOutcomes.isEmpty(), "the screen is there to say it")

        val backup = document.sink.toByteArray()
        assertTrue(verifyBackup(MemorySource(backup)))
        val other = MemoryFileSystem()
        val restored = AppVaults.phrase().use { phrase ->
            VaultStoreV2(other).restoreFromBackup(MemorySource(backup), phrase, byteArrayOf(1, 2, 3, 4), FakeHardwareSecret(ByteArray(32) { 5 }), AppVaults.PARAMETERS)
        }
        restored.use { v ->
            assertEquals(2, v.manifest.items.size)
            assertContentEquals(contents[0], readAll(v, v.manifest.items[0]))
            assertContentEquals(contents[1], readAll(v, v.manifest.items[1]))
        }
    }

    @Test
    fun theNameSaidIsTheOneTheFileHasInTheEnd() {
        // The day's second backup: the first one keeps its name, and must never be the one the owner is told to delete.
        val document = picked!!
        document.partName = "backup-2026-11-13 2.vault.part"
        document.wholeName = "backup-2026-11-13 2.vault"
        val m = model()
        m.start()
        assertEquals("backup-2026-11-13 2.vault", m.documentName)
    }

    @Test
    fun aPartThatCannotBeDeletedIsNamedAsItIs() {
        val document = FakeDocument(deletable = false).also { picked = it }
        document.partName = "backup-2026-11-13 2.vault.part"
        document.beforeWrite = { if (it > 50_000) error("the folder went away") }
        val m = model()
        m.start()
        assertEquals(ExportResult.FAILED, m.result)
        assertEquals(false, m.partialDeleted)
        assertTrue("delete \"backup-2026-11-13 2.vault.part\" yourself" in exportResultText(m.result!!, m.partialDeleted, m.documentName))
    }

    @Test
    fun cancellingThePickerDoesNothing() {
        picked = null
        val m = model()
        m.start()
        assertEquals(ExportStep.IDLE, m.step)
        assertNull(m.result)
        assertTrue(events.isEmpty(), "no hold was taken")
    }

    @Test
    fun aProviderThatCannotBeReadBackIsSavedNotChecked() {
        val document = FakeDocument(readable = false)
        picked = document
        val m = model()
        m.start()
        assertEquals(ExportResult.SAVED_NOT_CHECKED, m.result)
        assertNull(m.partialDeleted)
        assertFalse(document.deleted, "the backup is kept")
        assertEquals(0, document.deleteCalls)
        assertTrue(verifyBackup(MemorySource(document.sink.toByteArray())), "and it is in fact whole")
        assertTrue("not checked" in exportResultText(m.result!!, m.partialDeleted, m.documentName))
    }

    // ---- Stopped -----------------------------------------------------------------------

    @Test
    fun aLockMidExportStopsItDeletesTheFileAndSaysSoAfterTheNextUnlock() {
        val document = picked!!
        document.beforeWrite = { written -> if (written > 0) vault.lock() } // during the second write
        val m = model()
        m.start()

        assertEquals(ExportResult.LOCKED, m.result)
        assertTrue(document.deleted, "the unfinished document is deleted")
        assertEquals(true, m.partialDeleted)
        assertTrue(document.sink.size < 100_000, "it stopped at the next write, although copying needs no key: ${document.sink.size}")
        assertEquals(listOf("idle held", "screen kept on", "screen free", "idle released"), events)
        val said = lockedOutcomes.single()
        assertTrue("locked" in said && "was deleted" in said, said)
    }

    @Test
    fun aStoppedExportWhoseFileCannotBeDeletedSaysWhichFileToDelete() {
        val document = FakeDocument(deletable = false)
        picked = document
        document.beforeWrite = { written -> if (written > 20_000) vault.lock() }
        val m = model()
        m.start()

        assertEquals(ExportResult.LOCKED, m.result)
        assertEquals(false, m.partialDeleted)
        assertEquals(1, document.deleteCalls, "it was tried")
        val said = lockedOutcomes.single()
        assertTrue("could not be deleted" in said && "backup-2026-11-13.vault" in said && "not a backup" in said, said)
    }

    @Test
    fun stopEndsTheExportAtItsNextWriteAndDeletesTheFile() {
        val document = picked!!
        lateinit var m: BackupExportModel
        document.beforeWrite = { written -> if (written > 20_000) m.stop() }
        m = model()
        m.start()

        assertEquals(ExportResult.STOPPED, m.result)
        assertTrue(document.deleted)
        assertEquals(true, m.partialDeleted)
        assertTrue(lockedOutcomes.isEmpty(), "the vault is open: the page says it")
        assertFalse(vault.isLocked)
    }

    @Test
    fun aWriteThatFailsDeletesTheFile() {
        val document = picked!!
        document.beforeWrite = { written -> if (written > 20_000) throw IllegalStateException("the provider gave up") }
        val m = model()
        m.start()
        assertEquals(ExportResult.FAILED, m.result)
        assertTrue(document.deleted)
        assertEquals(true, m.partialDeleted)
        assertEquals("idle released", events.last())
    }

    // ---- The read-back check -----------------------------------------------------------

    @Test
    fun aBackupThatDoesNotReadBackWholeIsNotOneAndIsDeleted() {
        val document = picked!!
        document.corruptOnRead = true
        val m = model()
        m.start()
        assertEquals(ExportResult.NOT_VERIFIED, m.result)
        assertTrue(document.deleted)
        assertEquals(true, m.partialDeleted)
        assertTrue("not a backup you can rely on" in exportResultText(m.result!!, m.partialDeleted, m.documentName))
    }

    @Test
    fun aLockDuringTheCheckStopsTheCheckAndKeepsTheBackup() {
        val document = picked!!
        document.beforeRead = { vault.lock() }
        val m = model()
        m.start()
        assertEquals(ExportResult.SAVED_NOT_CHECKED, m.result)
        assertFalse(document.deleted, "it was written in full; only the check was cut short")
        assertNull(m.partialDeleted)
        assertTrue(verifyBackup(MemorySource(document.sink.toByteArray())))
        assertTrue("not checked" in lockedOutcomes.single())
    }

    @Test
    fun skippingTheCheckKeepsTheBackup() {
        val document = picked!!
        lateinit var m: BackupExportModel
        document.beforeRead = { m.stop() }
        m = model()
        m.start()
        assertEquals(ExportResult.SAVED_NOT_CHECKED, m.result)
        assertFalse(document.deleted)
    }

    // ---- The date recorded (P10.4) -----------------------------------------------------

    @Test
    fun savedAndCheckedRecordsTheBackupsOwnDate() {
        assertEquals(0L, vault.manifest.lastBackupAt)
        val m = model()
        m.start()
        assertEquals(ExportResult.SAVED_AND_CHECKED, m.result)
        assertEquals(backupNow, vault.manifest.lastBackupAt)
    }

    @Test
    fun savedNotCheckedRecordsTheDateToo() {
        picked = FakeDocument(readable = false)
        val m = model()
        m.start()
        assertEquals(ExportResult.SAVED_NOT_CHECKED, m.result)
        assertEquals(backupNow, vault.manifest.lastBackupAt)
    }

    @Test
    fun failedStoppedOrNotVerifiedRecordNothing() {
        val failing = FakeDocument().also { d -> d.beforeWrite = { written -> if (written > 20_000) throw IllegalStateException("gave up") } }
        picked = failing
        model().also { it.start(); assertEquals(ExportResult.FAILED, it.result) }
        assertEquals(0L, vault.manifest.lastBackupAt)

        val stopping = FakeDocument()
        picked = stopping
        lateinit var m: BackupExportModel
        stopping.beforeWrite = { written -> if (written > 20_000) m.stop() }
        m = model()
        m.start()
        assertEquals(ExportResult.STOPPED, m.result)
        assertEquals(0L, vault.manifest.lastBackupAt)

        picked = FakeDocument().also { it.corruptOnRead = true }
        model().also { it.start(); assertEquals(ExportResult.NOT_VERIFIED, it.result) }
        assertEquals(0L, vault.manifest.lastBackupAt)
    }

    @Test
    fun aLockDuringTheCheckRecordsNothingAndDoesNotThrow() { // Review Focus 3
        val document = picked!!
        document.beforeRead = { vault.lock() }
        val m = model()
        m.start()
        assertEquals(ExportResult.SAVED_NOT_CHECKED, m.result)
        AppVaults.open(fs).use { reopened -> assertEquals(0L, reopened.manifest.lastBackupAt) }
    }

    // ---- One at a time, and the words --------------------------------------------------

    @Test
    fun aSecondStartWhileOneRunsIsIgnored() {
        deferWork = true
        val m = model()
        m.start()
        assertEquals(ExportStep.WRITING, m.step)
        assertTrue(m.running)
        m.start()
        assertEquals(1, suggested.size, "the picker did not open again")
        deferWork = false
        while (work.isNotEmpty()) work.removeFirst()()
        assertEquals(ExportResult.SAVED_AND_CHECKED, m.result)
        m.dismiss()
        assertNull(m.result)
    }

    @Test
    fun aVaultAlreadyLockedWhenTheWorkerStartsWritesNothing() {
        deferWork = true
        val document = picked!!
        val m = model()
        m.start()
        vault.lock()
        while (work.isNotEmpty()) work.removeFirst()()
        assertEquals(ExportResult.LOCKED, m.result)
        assertEquals(0, document.sink.size)
        assertTrue(document.deleted, "the empty document the picker made is removed")
    }

    @Test
    fun theDefaultNameIsTheDateAndNothingElse() {
        assertEquals("backup-2026-11-13.vault", backupFileName(2026, 11, 13))
        assertEquals("backup-2027-01-05.vault", backupFileName(2027, 1, 5))
        assertFalse("vault-" in backupFileName(2026, 11, 13) || "Private" in backupFileName(2026, 11, 13), "no app name in it")
    }

    @Test
    fun everyResultSaysPlainlyWhatHappenedToTheFile() {
        assertEquals("Backup saved and checked.", exportResultText(ExportResult.SAVED_AND_CHECKED, null, "b.vault"))
        for (result in listOf(ExportResult.STOPPED, ExportResult.LOCKED, ExportResult.FAILED)) {
            assertTrue("was deleted" in exportResultText(result, true, "b.vault"), "$result")
            val kept = exportResultText(result, false, "b.vault")
            assertTrue("could not be deleted" in kept && "\"b.vault\"" in kept, "$result: $kept")
        }
        assertTrue("the unfinished file" in exportResultText(ExportResult.FAILED, false, ""), "a provider that gives no name")
        assertTrue("could not be deleted" in exportResultText(ExportResult.NOT_VERIFIED, false, "b.vault"))
    }
}
