package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.TestVaults.content
import com.cairnlabs.core.engine.TestVaults.photo
import com.cairnlabs.core.engine.TestVaults.source
import com.cairnlabs.core.format.BackupSpec
import com.cairnlabs.core.format.ItemSpec
import com.cairnlabs.core.format.Manifest
import com.cairnlabs.core.format.ManifestItem
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.buildBackup
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.PowerCutFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** P18.1: [ItemDraft], an item encrypted as it is made, and the manifest's schema 2. */
class ItemDraftTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val recording = content(200_000, seed = 5) // three full chunks and a tail
    private val waveform = content(1_500, seed = 6)

    private fun audio(durationMs: Long = 4_000) =
        NewItem(ManifestItem.MEDIA_AUDIO, "audio/aac", createdAt = 1_763_000_000_000, addedAt = 1_763_000_004_000, durationMs = durationMs)

    /** Writes [bytes] in uneven pieces, as an encoder hands out frames. */
    private fun ItemDraft.writeInPieces(bytes: ByteArray) {
        var at = 0
        var step = 1
        while (at < bytes.size) {
            val n = minOf(bytes.size - at, 37 + (step * 911) % 3_000)
            write(bytes, at, n)
            at += n
            step++
        }
    }

    @Test
    fun aDraftWrittenInPiecesCommitsAsAnAudioItem() {
        val fs = MemoryFileSystem()
        val item = TestVaults.create(fs).use { vault ->
            val draft = vault.beginItem()
            draft.writeInPieces(recording)
            assertEquals(recording.size.toLong(), draft.length)
            assertEquals(listOf("${draft.id.toHex()}.blob"), fs.list("vault/tmp"), "encrypted, in tmp/, until the commit")
            assertTrue(fs.list("vault/files").isEmpty())
            draft.commit(audio(), waveform)
        }
        assertEquals(ManifestItem.MEDIA_AUDIO, item.mediaType)
        assertEquals("audio/aac", item.mimeType)
        assertEquals(4_000L, item.durationMs)
        assertEquals(recording.size.toLong(), item.plaintextSize)
        TestVaults.open(fs).use { vault ->
            assertEquals(listOf(item), vault.manifest.items)
            assertEquals(Manifest.SCHEMA_VERSION, vault.manifest.schemaVersion)
            assertContentEquals(recording, TestVaults.readAll(vault, item))
            assertContentEquals(waveform, vault.readThumbnail(item.id))
        }
        assertTrue(fs.list("vault/tmp").isEmpty())
    }

    @Test
    fun theFileOnDiskNeverHoldsThePlaintext() {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).use { vault ->
            val draft = vault.beginItem()
            draft.writeInPieces(recording)
            val onDisk = fs.readBytes("vault/tmp/${draft.id.toHex()}.blob")
            assertTrue(!onDisk.toList().windowed(64, 4_096).any { window -> recording.toList().windowed(64, 4_096).contains(window) })
            draft.discard()
        }
    }

    @Test
    fun otherChangesGoOnWhileADraftIsOpen() {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).use { vault ->
            val draft = vault.beginItem()
            draft.write(recording, 0, 70_000)
            // No change lock is held: an import and a delete run meanwhile, on this same thread.
            val photoItem = vault.addItem(photo(), source(content(10_000)), null)
            vault.deleteItem(photoItem.id)
            val kept = vault.addItem(photo(), source(content(500)), null)
            draft.write(recording, 70_000, recording.size - 70_000)
            val audioItem = draft.commit(audio(), null)
            assertEquals(listOf(kept.id, audioItem.id), vault.manifest.items.map { it.id })
            assertContentEquals(recording, TestVaults.readAll(vault, audioItem))
        }
    }

    @Test
    fun aDiscardedDraftLeavesNothing() {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).use { vault ->
            val before = vault.manifest
            val draft = vault.beginItem()
            draft.writeInPieces(recording)
            draft.discard()
            draft.discard() // idempotent
            assertEquals(before, vault.manifest)
            assertTrue(fs.list("vault/tmp").isEmpty())
            assertTrue(fs.list("vault/files").isEmpty())
            assertFailsWith<VaultLockedException> { draft.write(recording, 0, 10) }
            assertFailsWith<VaultLockedException> { draft.commit(audio(), null) }
        }
    }

    @Test
    fun aLockWipesTheDraftAndDeletesItsFile() {
        val fs = MemoryFileSystem()
        val vault = TestVaults.create(fs)
        val draft = vault.beginItem()
        draft.write(recording, 0, 100_000)
        vault.lock()
        assertTrue(fs.list("vault/tmp").isEmpty(), "the half-written container is gone")
        assertFailsWith<VaultLockedException> { draft.write(recording, 0, 10) }
        assertFailsWith<VaultLockedException> { draft.commit(audio(), null) }
        assertFailsWith<VaultLockedException> { vault.beginItem() }
        TestVaults.open(fs).use { assertTrue(it.manifest.items.isEmpty()) }
    }

    @Test
    fun aLockFromAnotherThreadWaitsForAWriteThenStopsTheNext() {
        val fs = MemoryFileSystem()
        val vault = TestVaults.create(fs)
        val draft = vault.beginItem()
        val writer = com.cairnlabs.core.testing.TestThread {
            runCatching { while (true) draft.write(recording, 0, 4_096) }
        }
        com.cairnlabs.core.testing.testSleep(50)
        vault.lock()
        assertTrue(writer.join(5_000), "the writer stopped at the lock")
        assertTrue(fs.list("vault/tmp").isEmpty())
    }

    /** After a crash: no item, or the whole recording; nothing left in tmp/ or as an orphan. */
    private fun checkAfter(disk: VaultFileSystem, where: String, mustHaveIt: Boolean) {
        VaultStore(disk).launchSweep()
        TestVaults.open(disk).use { vault ->
            val items = vault.manifest.items
            assertTrue(items.size <= 1, "$where: at most the one item")
            if (mustHaveIt) assertEquals(1, items.size, "$where: a finished commit survives")
            items.singleOrNull()?.let { item ->
                assertEquals(ManifestItem.MEDIA_AUDIO, item.mediaType, where)
                assertContentEquals(recording, TestVaults.readAll(vault, item), "$where: content")
                assertContentEquals(waveform, vault.readThumbnail(item.id), "$where: thumbnail")
            }
            vault.sweepOrphans()
            assertEquals(items.map { "${it.id.toHex()}.blob" }, disk.list("vault/files"), "$where: files/")
            assertEquals(items.mapNotNull { it.thumbId?.toHex()?.plus(".thumb") }, disk.list("vault/thumbs"), "$where: thumbs/")
        }
        assertTrue(disk.list("vault/tmp").isEmpty(), "$where: tmp/")
    }

    private val record = { fs: VaultFileSystem ->
        TestVaults.open(fs).use { vault ->
            val draft = vault.beginItem()
            draft.writeInPieces(recording)
            draft.commit(audio(), waveform)
        }
        Unit
    }

    @Test
    fun aCrashAtAnyStepLeavesTheWholeRecordingOrNothing() {
        val before = MemoryFileSystem().also { TestVaults.create(it).close() }
        val counter = CrashingFileSystem(before.copy())
        record(counter)
        for (step in 1..counter.steps) {
            val disk = before.copy()
            assertFailsWith<SimulatedCrash> { record(CrashingFileSystem(disk, step)) }
            checkAfter(disk, "crash before step $step", mustHaveIt = false)
        }
    }

    @Test
    fun aPowerCutAtAnyStepLeavesTheWholeRecordingOrNothingAndAFinishedOneSurvives() {
        val before = MemoryFileSystem().also { TestVaults.create(it).close() }
        val counter = CrashingFileSystem(PowerCutFileSystem.startingFrom(before.copy()))
        record(counter)
        for (step in 1..counter.steps) {
            val live = PowerCutFileSystem.startingFrom(before.copy())
            assertFailsWith<SimulatedCrash> { record(CrashingFileSystem(live, step)) }
            checkAfter(live.afterPowerCut(), "power cut before step $step", mustHaveIt = false)
        }
        val live = PowerCutFileSystem.startingFrom(before.copy())
        record(live)
        checkAfter(live.afterPowerCut(), "power cut after it returned", mustHaveIt = true)
    }

    /** §6.3: a vault restored from a schema 1 backup moves up to the current schema at its next change, keeping its items. */
    @Test
    fun aSchema1VaultMovesUpAtItsNextChange() {
        val photoContent = content(20_000)
        val photoId = ObjectId.random()
        val backup = buildBackup(
            BackupSpec(
                vaultId = VaultCrypto.randomBytes(16),
                recoveryEntropy = ByteArray(16) { (it * 7 + 1).toByte() }, // TestVaults.phrase()
                recoverySalt = VaultCrypto.randomBytes(16),
                recoveryOpsLimit = TestVaults.PARAMETERS.opsLimit,
                recoveryMemLimit = TestVaults.PARAMETERS.memLimit,
                recoverySlotIndex = 1,
                createdAt = 1,
                generation = 1,
                items = listOf(ItemSpec(photoId, null, photoContent, null)),
                albums = emptyList(),
                schemaVersion = 1,
            ),
        ).bytes
        val fs = MemoryFileSystem()
        TestVaults.phrase().use { phrase ->
            VaultStore(fs).restoreFromBackup(MemorySource(backup), phrase, TestVaults.pattern, TestVaults.hardware, TestVaults.PARAMETERS, false)
        }.vault.use { vault ->
            val draft = vault.beginItem()
            draft.write(recording)
            draft.commit(audio(), null)
            assertEquals(Manifest.SCHEMA_VERSION, vault.manifest.schemaVersion)
            assertEquals(listOf(ManifestItem.MEDIA_PHOTO, ManifestItem.MEDIA_AUDIO), vault.manifest.items.map { it.mediaType })
        }
        TestVaults.open(fs).use { assertEquals(Manifest.SCHEMA_VERSION, it.manifest.schemaVersion) }
    }
}
