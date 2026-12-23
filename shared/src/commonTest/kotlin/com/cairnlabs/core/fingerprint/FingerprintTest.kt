package com.cairnlabs.core.fingerprint

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.edit.PhotoEditSaver
import com.cairnlabs.core.engine.NewItem
import com.cairnlabs.core.engine.TestVaults
import com.cairnlabs.core.engine.upgrade.UpgradeV1
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ManifestItem
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P18.8: the capture fingerprint, written, checked and said honestly. */
class FingerprintTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val bigContent = AppVaults.content(300_000, seed = 4) // five chunks of 64 KiB
    private fun add(vault: UnlockedVaultV2, bytes: ByteArray = bigContent, item: NewItemV2 = AppVaults.photo(), thumb: ByteArray? = null): ItemV2 =
        vault.addItem(item, AppVaults.source(bytes), thumb)

    /** [item] as the index could hold it with another fingerprint: the same item, but a hash that is not the content's. */
    private fun withFingerprint(item: ItemV2, sha: ByteArray?): ItemV2 = ItemV2(
        id = item.id, thumbId = item.thumbId, mediaType = item.mediaType, mimeType = item.mimeType,
        plaintextSize = item.plaintextSize, createdAt = item.createdAt, addedAt = item.addedAt,
        modifiedOnImport = item.modifiedOnImport, captureSha256 = sha, source = item.source,
    )

    // ---- How it is written -----------------------------------------------------------------

    @Test
    fun theFingerprintIsSixtyFourLowerCaseHexCharactersInGroupsOfFourFourGroupsToALine() {
        val sha = ByteArray(32) { it.toByte() }
        assertEquals("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f", CaptureFingerprint.hex(sha))
        assertEquals(
            "0001 0203 0405 0607\n0809 0a0b 0c0d 0e0f\n1011 1213 1415 1617\n1819 1a1b 1c1d 1e1f",
            CaptureFingerprint.grouped(sha),
        )
        val high = ByteArray(32) { (0xF0 + it % 16).toByte() }
        assertEquals("f0f1f2f3f4f5f6f7f8f9fafbfcfdfeff".repeat(2), CaptureFingerprint.hex(high))
        // Every group is four characters, and the groups hold exactly the hex.
        val groups = CaptureFingerprint.grouped(high).split(' ', '\n')
        assertEquals(16, groups.size)
        assertTrue(groups.all { it.length == 4 })
        assertEquals(CaptureFingerprint.hex(high), groups.joinToString(""))
    }

    @Test
    fun theHexIsWhatAnIndependentSha256PrintsForTheStoredBytes() {
        AppVaults.create(MemoryFileSystem()).use { vault ->
            val item = add(vault)
            assertEquals(CaptureFingerprint.hex(VaultCrypto.sha256(bigContent)), CaptureFingerprint.hex(item.captureSha256!!))
            // The known SHA-256 of "abc" (FIPS 180-2), through the streaming hash the engine uses.
            val abc = VaultCrypto.streamingSha256().apply { update("abc".encodeToByteArray()) }.finish()
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", CaptureFingerprint.hex(abc))
        }
    }

    @Test
    fun theWordsAreTheOnesTheOwnerApproved() {
        assertEquals("Fingerprint (SHA-256)", CaptureFingerprint.TITLE)
        assertEquals(
            "This shows the file has not changed since it entered the vault. " +
                "It does not prove when or where it was made: with no internet, there is no outside timestamp.",
            CaptureFingerprint.HELP,
        )
        assertEquals("Not recorded (added before this version)", CaptureFingerprint.NOT_RECORDED)
        assertEquals("Unchanged since it entered the vault on 12 Mar 2026, 14:05.", CaptureFingerprint.unchangedLine("12 Mar 2026, 14:05"))
    }

    /** Flips every bit of one byte, so the file always changes (a fixed value would leave it alone one time in 256). */
    private fun flipByte(fs: MemoryFileSystem, path: String, at: Long) {
        val old = fs.readBytes(path)[at.toInt()]
        fs.overwriteDurably(path, at, byteArrayOf(old.toInt().inv().toByte()))
    }

    // ---- Check ------------------------------------------------------------------------------

    @Test
    fun checkPassesOnAnItemAndReportsProgressToTheEnd() {
        AppVaults.create(MemoryFileSystem()).use { vault ->
            val item = add(vault)
            val seen = ArrayList<Pair<Long, Long>>()
            val outcome = FingerprintCheck.run(vault, item, progress = { done, total -> seen += done to total })
            assertEquals(CheckOutcome.Unchanged, outcome)
            assertTrue(seen.size >= 5, "one report per chunk: ${seen.size}")
            assertTrue(seen.zipWithNext().all { (a, b) -> a.first < b.first }, "bytes only grow")
            assertEquals(bigContent.size.toLong() to bigContent.size.toLong(), seen.last())
        }
    }

    @Test
    fun checkPassesOnAnItemOfEveryWayItEntersTheVault() {
        AppVaults.create(MemoryFileSystem()).use { vault ->
            val added = add(vault)
            // A draft (a recording or a video written as it arrives).
            val draft = vault.beginItem()
            draft.write(bigContent, 0, 100_000)
            draft.write(bigContent, 100_000, bigContent.size - 100_000)
            val drafted = draft.commit(AppVaults.photo(), null)
            // An edited note's replace.
            val replaced = vault.replaceItem(added.id, AppVaults.photo(), AppVaults.source(AppVaults.content(70_000, seed = 8)), null)
            assertEquals(CheckOutcome.Unchanged, FingerprintCheck.run(vault, drafted))
            assertEquals(CheckOutcome.Unchanged, FingerprintCheck.run(vault, replaced))
            assertNotEquals(CaptureFingerprint.hex(added.captureSha256!!), CaptureFingerprint.hex(replaced.captureSha256!!))
        }
    }

    @Test
    fun checkOnAnEmptyItemAndAnItemOneChunkLongBothPass() {
        AppVaults.create(MemoryFileSystem()).use { vault ->
            assertEquals(CheckOutcome.Unchanged, FingerprintCheck.run(vault, add(vault, ByteArray(0))))
            assertEquals(CheckOutcome.Unchanged, FingerprintCheck.run(vault, add(vault, AppVaults.content(ContainerV2.CHUNK_SIZE))))
        }
    }

    @Test
    fun aFingerprintThatIsNotTheContentsIsChangedWhenTheContainerIsSound() {
        AppVaults.create(MemoryFileSystem()).use { vault ->
            val item = add(vault)
            val other = ByteArray(32) { 7 }
            assertEquals(CheckOutcome.Changed, FingerprintCheck.run(vault, withFingerprint(item, other)))
            assertEquals(CheckOutcome.Unchanged, FingerprintCheck.run(vault, item), "the real one still passes")
        }
    }

    @Test
    fun oneChangedByteInTheContainerIsDamagedNeverChanged() {
        val fs = MemoryFileSystem()
        AppVaults.create(fs).use { vault ->
            val item = add(vault)
            val path = vault.paths.blob(item.id)
            // A byte in the third chunk's ciphertext, the hash of that chunk would have differed: the AEAD fails first.
            flipByte(fs, path, ContainerV2.HEADER_BYTES + 2L * ContainerV2.SEALED_CHUNK_BYTES + 100)
            val seen = ArrayList<Long>()
            val outcome = FingerprintCheck.run(vault, item, progress = { done, _ -> seen += done })
            assertEquals(CheckOutcome.Damaged, outcome)
            assertEquals(2, seen.size, "the two sound chunks were read; the damaged one never reached the hash")
            // The words say damaged, and never that it changed.
            val line = CaptureFingerprint.lineFor(outcome, "12 Mar 2026")
            assertTrue(line.contains("damaged"), line)
            assertFalse(line.contains("changed", ignoreCase = true), line)
            assertFalse(line.contains("match", ignoreCase = true), line)
            assertNotEquals(CaptureFingerprint.lineFor(CheckOutcome.Changed, "x"), line)
        }
    }

    @Test
    fun damageInTheLastChunkInThePaddingAndInTheKeyRegionIsDamagedToo() {
        fun damagedAt(position: (Long) -> Long): CheckOutcome {
            val fs = MemoryFileSystem()
            return AppVaults.create(fs).use { vault ->
                val item = add(vault)
                val size = fs.size(vault.paths.blob(item.id))
                flipByte(fs, vault.paths.blob(item.id), position(size))
                FingerprintCheck.run(vault, item)
            }
        }
        assertEquals(CheckOutcome.Damaged, damagedAt { it - 20 }, "the very end: the padding's chunk is authenticated too")
        assertEquals(CheckOutcome.Damaged, damagedAt { ContainerV2.HEADER_BYTES + 10L })
        assertEquals(CheckOutcome.Damaged, damagedAt { ContainerV2.OFFSET_KEY_REGION.toLong() + 5 })
    }

    @Test
    fun aContainerCutShortOrMissingIsDamagedNeverChangedAndNeverTryAgain() {
        val fs = MemoryFileSystem()
        AppVaults.create(fs).use { vault ->
            val item = add(vault)
            val path = vault.paths.blob(item.id)
            val bytes = fs.readBytes(path)
            fs.writeDurably(path, bytes.copyOf(bytes.size - 5_000))
            val cut = FingerprintCheck.run(vault, item)
            assertEquals(CheckOutcome.Damaged, cut)
            fs.delete(path)
            val gone = FingerprintCheck.run(vault, item)
            assertEquals(CheckOutcome.Damaged, gone, "a file that is gone is damage, not Try again")
        }
    }

    @Test
    fun checkStopsWhenAskedAndReadsNoMoreChunks() {
        AppVaults.create(MemoryFileSystem()).use { vault ->
            val item = add(vault)
            var chunks = 0
            val outcome = FingerprintCheck.run(vault, item, progress = { _, _ -> chunks++ }, cancelled = { chunks >= 2 })
            assertEquals(CheckOutcome.Cancelled, outcome)
            assertEquals(2, chunks)
        }
    }

    @Test
    fun aLockedVaultIsSaidToBeLockedNotDamaged() {
        val vault = AppVaults.create(MemoryFileSystem())
        val item = add(vault)
        vault.lock()
        assertEquals(CheckOutcome.Locked, FingerprintCheck.run(vault, item))
    }

    @Test
    fun aLockInTheMiddleOfACheckIsLockedNotDamaged() {
        val vault = AppVaults.create(MemoryFileSystem())
        val item = add(vault)
        var chunks = 0
        val outcome = FingerprintCheck.run(vault, item, progress = { _, _ -> if (++chunks == 2) vault.lock() })
        assertEquals(CheckOutcome.Locked, outcome)
    }

    // ---- Where a fingerprint comes from -------------------------------------------------------

    @Test
    fun anEditedPhotoIsANewItemWithItsOwnCheckableFingerprint() {
        AppVaults.create(MemoryFileSystem()).use { vault ->
            val original = add(
                vault,
                item = NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 10, addedAt = 10, modifiedOnImport = true, source = ItemV2.SOURCE_VAULT_CAMERA),
            )
            val edited = PhotoEditSaver.save(vault, original, EditedPhoto(AppVaults.content(5_000, 9), AppVaults.content(300, 2), 300, 200), now = 99, replace = false)
            assertNotEquals(CaptureFingerprint.hex(original.captureSha256!!), CaptureFingerprint.hex(edited.captureSha256!!))
            assertContentEquals(VaultCrypto.sha256(AppVaults.content(5_000, 9)), edited.captureSha256)
            assertEquals(CheckOutcome.Unchanged, FingerprintCheck.run(vault, edited))
            assertEquals(CheckOutcome.Unchanged, FingerprintCheck.run(vault, original), "the original keeps its own")
            // A replace is the same: the new item is the edit.
            val replaced = PhotoEditSaver.save(vault, original, EditedPhoto(AppVaults.content(6_000, 3), null, 300, 200), now = 100, replace = true)
            assertEquals(CheckOutcome.Unchanged, FingerprintCheck.run(vault, replaced))
            // Nothing in the index says "edited": the edit's source is 0, "not recorded", as every note's is. Owner's question (DECISIONS).
            assertEquals(0L, edited.source)
        }
    }

    @Test
    fun noDetailsSheetSaysEditedBecauseNoFieldCanSayIt() {
        // Review C1: a "source 0 and location removed" rule also caught phone-camera photos. The words are gone.
        val words = listOf(CaptureFingerprint.HELP, CaptureFingerprint.NOT_RECORDED, CaptureFingerprint.CHANGED_LINE, CaptureFingerprint.DAMAGED_LINE, CaptureFingerprint.COPIED_LINE)
        assertTrue(words.none { it.contains("Edited", ignoreCase = true) })
    }

    @Test
    fun anItemUpgradedFromV1HasNoFingerprintAndSaysNotRecorded() {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).use { v ->
            v.addItem(TestVaults.photo(), TestVaults.source(TestVaults.content(50_000, 1)), TestVaults.content(2_000, 6))
            v.addItem(NewItem(ManifestItem.MEDIA_AUDIO, "audio/aac", 1, 4, durationMs = 9_000), TestVaults.source(TestVaults.content(9_000, 4)), null)
        }
        val v1 = TestVaults.open(fs)
        TestVaults.phrase().use { p -> UpgradeV1(fs).run(v1, TestVaults.pattern, p, TestVaults.hardware) }.use { v2 ->
            assertEquals(2, v2.manifest.items.size)
            for (item in v2.manifest.items) {
                assertNull(item.captureSha256)
                // No fingerprint: the sheet says "Not recorded".
                // Check has nothing to compare with, and says so without reading the item.
                assertEquals(CheckOutcome.NotRecorded, FingerprintCheck.run(v2, item))
                assertEquals("Not recorded (added before this version)", CaptureFingerprint.lineFor(CheckOutcome.NotRecorded, "x"))
            }
            // Items added after the upgrade have one.
            val fresh = add(v2)
            assertTrue(fresh.captureSha256 != null, "items added after the upgrade have one")
        }
    }

    @Test
    fun everyOutcomeHasItsOwnLineAndOnlyTheChangedOneSaysItDoesNotMatch() {
        val outcomes = listOf(
            CheckOutcome.Unchanged, CheckOutcome.Changed, CheckOutcome.Damaged, CheckOutcome.NotRecorded,
            CheckOutcome.Locked, CheckOutcome.Unreadable, CheckOutcome.Cancelled,
        )
        val lines = outcomes.map { CaptureFingerprint.lineFor(it, "1 Jan 2026") }
        assertEquals(outcomes.size, lines.toSet().size)
        assertTrue(lines.filter { it.contains("does not match") } == listOf(CaptureFingerprint.CHANGED_LINE))
    }
}
