package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.TestVaults.content
import com.cairnlabs.core.engine.TestVaults.photo
import com.cairnlabs.core.engine.TestVaults.source
import com.cairnlabs.core.format.DamagedVaultException
import com.cairnlabs.core.format.ManifestItem
import com.cairnlabs.core.format.VaultAttemptsCodec
import com.cairnlabs.core.format.VaultHeader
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Repair with the recovery phrase, spec §7.4 (finding N-2). Every test ends
 * with [CrashChecks.recoverAndCheck] opening the repaired vault with the new
 * pattern: every listed item reads back intact, the orphan sweep leaves
 * exactly what the index names, and a second open needs no repair.
 */
class VaultRepairTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val newPattern = byteArrayOf(3, 4, 5, 8)
    private val now = 1_750_000_000_000

    private fun repair(fs: VaultFileSystem, drop: Boolean = false, phrase: () -> com.cairnlabs.core.crypto.RecoveryPhrase = TestVaults::phrase) =
        phrase().use { VaultStore(fs).repairWithRecoveryPhrase(it, newPattern, TestVaults.hardware, TestVaults.PARAMETERS, drop, now) }
            .also { it.vault.close() }

    private fun openNew(fs: VaultFileSystem) = VaultStore(fs).openWithPattern(newPattern, TestVaults.hardware)

    private fun flip(fs: MemoryFileSystem, path: String, offset: Int) =
        fs.writeDurably(path, fs.readBytes(path).also { it[offset] = (it[offset].toInt() xor 1).toByte() })

    private fun snapshot(fs: MemoryFileSystem) = fs.allFiles().associateWith { fs.readBytes(it).toList() }

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + content(70_000)
    private val mp4 = byteArrayOf(0, 0, 0, 0x18) + "ftypisom".encodeToByteArray() + content(5_000, seed = 9)
    private val thumb = content(600, seed = 4)

    /** A vault holding one photo with a thumbnail. */
    private fun vaultWithPhoto(): Pair<MemoryFileSystem, ManifestItem> {
        val fs = MemoryFileSystem()
        val item = TestVaults.create(fs).use { it.addItem(photo(), source(jpeg), thumb) }
        return fs to item
    }

    @Test
    fun aDamagedStateIsRepairedAndOnlyTheNewPatternOpens() {
        val (fs, item) = vaultWithPhoto()
        flip(fs, "vault/vault.state", 100)
        assertEquals(DamagedVaultException.Part.STATE, assertFailsWith<DamagedVaultException> { TestVaults.open(fs) }.part)
        VaultStore(fs).writeAttempts(com.cairnlabs.core.format.AttemptsState.Known(7))

        val result = repair(fs)
        assertEquals(emptyList(), result.adoptedItems)
        assertEquals(emptyList(), result.droppedItems)
        assertEquals(false, result.rebuiltIndex)

        CrashChecks.recoverAndCheck(fs, mapOf(item.id.toHex() to jpeg), mapOf(item.id.toHex() to thumb), "repaired", ::openNew)
        assertFailsWith<WrongCredentialException> { TestVaults.open(fs) }
        TestVaults.phrase().use { VaultStore(fs).openWithRecoveryPhrase(it).close() }
        assertEquals(VaultAttemptsCodec.ZERO, VaultStore(fs).readAttempts(), "the counter is reset")
    }

    @Test
    fun aMissingStateIsRepaired() {
        val (fs, item) = vaultWithPhoto()
        fs.delete("vault/vault.state")
        repair(fs)
        CrashChecks.recoverAndCheck(fs, mapOf(item.id.toHex() to jpeg), mapOf(item.id.toHex() to thumb), "repaired", ::openNew)
    }

    @Test
    fun aDamagedHeaderIsRepairedWhileTheRecoverySlotSurvives() {
        // Slot 0's sealed VMK, an unused slot, kdf_algorithm_id, a reserved byte.
        for (offset in listOf(96 + 30, 96 + 5 * 128 + 10, 13, 5)) {
            val (fs, item) = vaultWithPhoto()
            flip(fs, "vault/vault.hdr", offset)
            assertEquals(DamagedVaultException.Part.HEADER, assertFailsWith<DamagedVaultException> { TestVaults.open(fs) }.part)
            assertFailsWith<DamagedVaultException>("the plain recovery open refuses it too") {
                TestVaults.phrase().use { VaultStore(fs).openWithRecoveryPhrase(it) }
            }
            repair(fs)
            CrashChecks.recoverAndCheck(fs, mapOf(item.id.toHex() to jpeg), mapOf(item.id.toHex() to thumb), "offset $offset", ::openNew)
        }
    }

    @Test
    fun damageThatReachesTheRecoveryKeyCannotBeRepairedAndWritesNothing() {
        // recovery_salt, and the recovery slot's sealed VMK.
        for (offset in listOf(55, 96 + 128 + 30)) {
            val (fs, _) = vaultWithPhoto()
            flip(fs, "vault/vault.hdr", offset)
            val before = snapshot(fs)
            val e = assertFailsWith<VaultUnrepairableException>("offset $offset") { repair(fs) }
            assertEquals(VaultUnrepairableException.Reason.HEADER_TOO_DAMAGED, e.reason)
            assertEquals(before, snapshot(fs), "offset $offset: nothing written")
        }
    }

    @Test
    fun aWrongPhraseOnAnIntactHeaderIsAWrongCredentialAndWritesNothing() {
        val (fs, _) = vaultWithPhoto()
        flip(fs, "vault/vault.state", 100)
        val before = snapshot(fs)
        assertFailsWith<WrongCredentialException> { repair(fs, phrase = TestVaults::wrongPhrase) }
        assertEquals(before, snapshot(fs))
    }

    @Test
    fun outOfBoundsRecoveryParametersAreRefusedBeforeArgon2id() {
        val (fs, _) = vaultWithPhoto()
        val header = fs.readBytes("vault/vault.hdr")
        VaultCrypto.u64(1L shl 40).copyInto(header, 84) // an out-of-memory kill if it were used
        VaultCrypto.u32(VaultHeader.checksum(header)).copyInto(header, 92)
        fs.writeDurably("vault/vault.hdr", header)
        assertEquals(
            VaultUnrepairableException.Reason.PARAMETERS_OUT_OF_BOUNDS,
            assertFailsWith<VaultUnrepairableException> { repair(fs) }.reason,
        )
    }

    @Test
    fun aMissingHeaderCannotBeRepaired() {
        val (fs, _) = vaultWithPhoto()
        fs.delete("vault/vault.hdr")
        assertEquals(VaultUnrepairableException.Reason.HEADER_MISSING, assertFailsWith<VaultUnrepairableException> { repair(fs) }.reason)
    }

    @Test
    fun aDamagedIndexIsRebuiltFromTheItemFiles() {
        val fs = MemoryFileSystem()
        val (photoItem, videoItem) = TestVaults.create(fs).use { it.addItem(photo(), source(jpeg), thumb) to it.addItem(photo(), source(mp4), null) }
        flip(fs, "vault/manifest", 60)
        assertEquals(DamagedVaultException.Part.MANIFEST, assertFailsWith<DamagedVaultException> { TestVaults.open(fs) }.part)

        val result = repair(fs)
        assertTrue(result.rebuiltIndex)
        assertEquals(setOf(photoItem.id, videoItem.id), result.adoptedItems.toSet())
        val items = CrashChecks.recoverAndCheck(fs, mapOf(photoItem.id.toHex() to jpeg, videoItem.id.toHex() to mp4), where = "rebuilt", open = ::openNew)
        val byId = items.associateBy { it.id }
        assertEquals("image/jpeg", byId.getValue(photoItem.id).mimeType)
        assertEquals(ManifestItem.MEDIA_VIDEO, byId.getValue(videoItem.id).mediaType)
        assertEquals("video/mp4", byId.getValue(videoItem.id).mimeType)
        for (item in items) {
            assertEquals(0, item.createdAt, "the capture date is unknown")
            assertEquals(now, item.addedAt)
            assertNull(item.thumbId, "a thumbnail cannot be matched to its item without the index")
        }
    }

    @Test
    fun anOrphanedPdfIsAdoptedAsAFile() {
        val fs = MemoryFileSystem()
        val pdf = "%PDF-1.7\n".encodeToByteArray() + content(3_000, seed = 6)
        val item = TestVaults.create(fs).use { it.addItem(photo(), source(pdf), null) }
        flip(fs, "vault/manifest", 60)

        val result = repair(fs)
        assertEquals(listOf(item.id), result.adoptedItems)
        val items = CrashChecks.recoverAndCheck(fs, mapOf(item.id.toHex() to pdf), where = "pdf", open = ::openNew)
        val adopted = items.single()
        assertEquals(ManifestItem.MEDIA_FILE, adopted.mediaType)
        assertEquals("application/pdf", adopted.mimeType)
        assertEquals("", adopted.originalName)
    }

    @Test
    fun afterAnOlderIndexIsPutBackNewerItemsAreAdoptedAndMissingOnesNeedConsent() {
        val fs = MemoryFileSystem()
        val a = TestVaults.create(fs).use { it.addItem(photo(), source(jpeg), null) }
        val olderIndex = fs.readBytes("vault/manifest") // names A only
        val b = TestVaults.open(fs).use { vault ->
            vault.addItem(photo(), source(mp4), null).also { vault.deleteItem(a.id) }
        }
        fs.writeDurably("vault/manifest", olderIndex)
        assertFailsWith<RollbackDetectedException> { TestVaults.open(fs) }

        val before = snapshot(fs)
        assertEquals(listOf(a.id), assertFailsWith<RepairNeedsConsentException> { repair(fs) }.unreadable)
        assertEquals(before, snapshot(fs), "nothing written without consent")

        val result = repair(fs, drop = true)
        assertEquals(listOf(a.id), result.droppedItems)
        assertEquals(listOf(b.id), result.adoptedItems, "B was added after the older index, and is kept, not swept")
        CrashChecks.recoverAndCheck(fs, mapOf(b.id.toHex() to mp4), where = "after rollback", open = ::openNew)
    }

    @Test
    fun anItemWhoseKeyWasDestroyedOrAnUnreadableOrphanNeedsConsent() {
        val fs = MemoryFileSystem()
        val (a, b) = TestVaults.create(fs).use { it.addItem(photo(), source(jpeg), null) to it.addItem(photo(), source(mp4), null) }
        fs.overwriteDurably("vault/files/${a.id.toHex()}.blob", 80, ByteArray(48) { 1 }) // as a delete does (§9.1)
        val junk = com.cairnlabs.core.format.ObjectId.random()
        fs.writeDurably("vault/files/${junk.toHex()}.blob", ByteArray(500) { 2 })
        flip(fs, "vault/vault.state", 100)

        assertEquals(setOf(a.id, junk), assertFailsWith<RepairNeedsConsentException> { repair(fs) }.unreadable.toSet())
        val result = repair(fs, drop = true)
        assertEquals(setOf(a.id, junk), result.droppedItems.toSet())
        CrashChecks.recoverAndCheck(fs, mapOf(b.id.toHex() to mp4), where = "dropped", open = ::openNew)
    }

    @Test
    fun aDamagedThumbnailIsDroppedNotItsItem() {
        val (fs, item) = vaultWithPhoto()
        flip(fs, "vault/thumbs/${item.thumbId!!.toHex()}.thumb", 200)
        flip(fs, "vault/vault.state", 100)
        val result = repair(fs)
        assertEquals(listOf(item.id), result.itemsWithoutThumbnail)
        val items = CrashChecks.recoverAndCheck(fs, mapOf(item.id.toHex() to jpeg), where = "thumbnail", open = ::openNew)
        assertNull(items.single().thumbId)
    }

    @Test
    fun afterAnOlderHeaderIsPutBackTheOldPatternStopsWorking() {
        val (fs, item) = vaultWithPhoto()
        val olderHeader = fs.readBytes("vault/vault.hdr") // opens with TestVaults.pattern
        repair(fs) // a pattern reset: now only newPattern opens
        fs.writeDurably("vault/vault.hdr", olderHeader)
        assertFailsWith<RollbackDetectedException> { TestVaults.open(fs) }

        repair(fs)
        assertFailsWith<WrongCredentialException> { TestVaults.open(fs) }
        CrashChecks.recoverAndCheck(fs, mapOf(item.id.toHex() to jpeg), mapOf(item.id.toHex() to thumb), "after header rollback", ::openNew)
    }

    @Test
    fun onAHealthyVaultRepairIsAPatternReset() {
        val (fs, item) = vaultWithPhoto()
        val result = repair(fs)
        assertEquals(emptyList(), result.adoptedItems)
        assertEquals(emptyList(), result.itemsWithoutThumbnail)
        assertEquals(false, result.rebuiltIndex)
        CrashChecks.recoverAndCheck(fs, mapOf(item.id.toHex() to jpeg), mapOf(item.id.toHex() to thumb), "reset", ::openNew)
        assertContentEquals(jpeg, openNew(fs).use { TestVaults.readAll(it, it.manifest.items.single()) })
    }

    // ---- Crash safety (§7.4: re-runnable at any point) --------------------------

    @Test
    fun aCrashAtAnyStepOfARepairCanBeRepairedAgain() {
        val (before, item) = vaultWithPhoto()
        flip(before, "vault/vault.state", 100)
        val counter = CrashingFileSystem(before.copy())
        repair(counter)
        for (step in 1..counter.steps) {
            val disk = before.copy()
            assertFailsWith<SimulatedCrash>("step $step") { repair(CrashingFileSystem(disk, step)) }
            VaultStore(disk).launchSweep()
            repair(disk)
            CrashChecks.recoverAndCheck(disk, mapOf(item.id.toHex() to jpeg), mapOf(item.id.toHex() to thumb), "crash before step $step", ::openNew)
        }
    }

    @Test
    fun aPowerCutAtAnyStepOfARepairCanBeRepairedAgainAndAFinishedOneSurvives() {
        val (before, item) = vaultWithPhoto()
        flip(before, "vault/vault.state", 100)
        val counter = CrashingFileSystem(PowerCutFileSystem.startingFrom(before.copy()))
        repair(counter)
        for (step in 1..counter.steps) {
            val live = PowerCutFileSystem.startingFrom(before.copy())
            assertFailsWith<SimulatedCrash>("step $step") { repair(CrashingFileSystem(live, step)) }
            val disk = live.afterPowerCut()
            VaultStore(disk).launchSweep()
            repair(disk)
            CrashChecks.recoverAndCheck(disk, mapOf(item.id.toHex() to jpeg), mapOf(item.id.toHex() to thumb), "power cut before step $step", ::openNew)
        }
        val live = PowerCutFileSystem.startingFrom(before.copy())
        repair(live)
        CrashChecks.recoverAndCheck(live.afterPowerCut(), mapOf(item.id.toHex() to jpeg), mapOf(item.id.toHex() to thumb), "power cut after it returned", ::openNew)
    }
}
