package com.cairnlabs.core.backup.drive

import com.cairnlabs.core.backup.auto.PendingUpload
import com.cairnlabs.core.backup.set.BackupSetCopier
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.CopyResult
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.backup.set.SealedBundle
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.RestoredFromSet
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.restoreFromSet
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P10.9c: finding the backup sets on a Google account, and reading one for a restore. */
class DriveSetsTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private class Tokens : DriveTokens {
        override fun get() = TOKEN
        override fun refresh(old: String) = TOKEN
    }

    private val mib = 1024 * 1024
    private val fake = FakeDrive().also { it.validToken = TOKEN }
    private val client = DriveClient(DriveHttp(fake) { true }, Tokens(), { }, { 0.5 })
    private val temp = MemoryFileSystem()
    private val waits = mutableListOf<Long>()
    private val sets = DriveSets(client, temp, "restore", { waits += it })

    private val bodies = listOf(content(150_000, 1), content(400, 2), content(9_000, 3))
    private val thumbs = listOf(content(2_000, 4), content(300, 5), content(700, 6))
    private val newPin = "5555".encodeToByteArray()

    /** A set made by [BackupSets.startSet] and copied to Drive by [BackupSetCopier], as a Drive run does. */
    private class OnDrive(val bundle: SealedBundle, val hex: String, val folderId: String)

    private fun setOnDrive(): OnDrive {
        val vaultFs = MemoryFileSystem()
        val bundle = TestVaultsV2.create(vaultFs).use { v ->
            for (i in bodies.indices) v.addItem(photo(1_700_000_000_000L + i), source(bodies[i]), thumbs[i])
            BackupSets(BackupSetStore(MemoryFileSystem()), clock = { 77 }).startSet(v)
        }
        fun local(name: String): FileSource? =
            listOf("vault/files/$name", "vault/thumbs/$name").firstOrNull(vaultFs::exists)?.let(vaultFs::openRead)
        val hex = BackupSetV1.folderName(bundle.setId)
        var pending: PendingUpload? = null
        val destination = DriveDestination(client, hex, { pending }, { pending = it }, { false })
        val result = BackupSetCopier(::local).copy(destination, bundle, headGenerationThere = 0, stop = { false })
        assertTrue(result is CopyResult.Done)
        return OnDrive(bundle, hex, assertNotNull(client.findFolder(hex)))
    }

    private fun restore(on: DriveSetSummary): RestoredFromSet =
        TestVaultsV2.phrase().use { p -> VaultStoreV2(MemoryFileSystem()).restoreFromSet(sets.open(on), p, newPin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS) }

    private fun pieceIds(on: OnDrive): List<String> =
        client.list(on.folderId).filter { it.name != BackupSetV1.HEAD }.map { it.id }

    /** A set folder holding a head and one big piece of patterned bytes, put straight on Drive. */
    private fun bigPiece(size: Int): Triple<DriveSetSummary, String, ByteArray> {
        val hex = "00112233445566778899aabbccddeeff"
        val folder = fake.seedFolder(hex)
        fake.seed(folder, BackupSetV1.HEAD, ByteArray(10))
        val bytes = ByteArray(size) { (it % 251).toByte() }
        fake.seed(folder, PIECE, bytes)
        return Triple(sets.list().single(), PIECE, bytes)
    }

    private fun FileSource.all(): ByteArray = use { ByteArray(it.size.toInt()).also { b -> it.readFully(0, b, 0, b.size) } }

    @Test
    fun listsOnlyHexFoldersWithAHead() {
        val on = setOnDrive()
        fake.seedFolder("not-a-set")
        fake.seedFolder("00112233445566778899AABBCCDDEEFF") // upper case is not a set name
        fake.seedFolder("00112233445566778899aabbccddee") // too short
        val noHead = fake.seedFolder("ffeeddccbbaa99887766554433221100")
        fake.seed(noHead, PIECE, ByteArray(5))
        fake.seed("appDataFolder", "0123456789abcdef0123456789abcdef", ByteArray(3)) // a file, not a folder
        val found = sets.list()
        assertEquals(listOf(on.hex), found.map { it.hex })
        assertEquals(on.folderId, found.single().folderId)
    }

    @Test
    fun summariesAreNewestFirst() {
        val older = setOnDrive()
        val newer = setOnDrive()
        // Drive's own times: the first set uploaded last.
        fake.setModified(fake.idsOf(older.folderId, BackupSetV1.HEAD).single(), "2026-11-18T09:14:03.123Z")
        fake.setModified(fake.idsOf(newer.folderId, BackupSetV1.HEAD).single(), "2026-11-10T08:00:00Z")
        val found = sets.list()
        assertEquals(listOf(older.hex, newer.hex), found.map { it.hex })
        assertEquals(1_794_993_243_123L, found[0].lastUploadAt)
        // A head time Drive gave in a form not understood is 0, so it sorts last and shows "unknown".
        fake.setModified(fake.idsOf(older.folderId, BackupSetV1.HEAD).single(), "yesterday")
        assertEquals(listOf(newer.hex, older.hex), sets.list().map { it.hex })
        assertEquals(0L, sets.list().last().lastUploadAt)
    }

    /** §26.2: a set made since version 3 has `keys` and no head, on every list there is. */
    @Test
    fun aSetWithKeysAndNoHeadIsListedAndDated() {
        val v1 = setOnDrive()
        val hex = "00112233445566778899aabbccddeeff"
        val folder = fake.seedFolder(hex)
        fake.seed(folder, "keys", ByteArray(318))
        fake.seed(folder, PIECE, ByteArray(5))
        for (file in client.list(v1.folderId) + client.list(folder)) fake.setModified(file.id, "2026-12-19T08:00:00Z")
        fake.setModified(fake.idsOf(folder, PIECE).single(), "2026-12-19T15:00:00Z")
        for (list in listOf(sets.list(), ClientDriveBackups(client).list())) {
            assertEquals(listOf(hex, v1.hex), list.map { it.hex })
            assertEquals(parseDriveTime("2026-12-19T15:00:00Z"), list[0].lastUploadAt)
        }
        assertEquals(emptyList(), sets.open(sets.list().first()).heads())
    }

    /** P35.15, seen on two phones: the phone that backed up last is not the one that keeps the head. */
    @Test
    fun aSharedSetIsAsNewAsAnyPhonesLastUpload() {
        val unused = setOnDrive()
        val shared = setOnDrive()
        for (file in client.list(unused.folderId) + client.list(shared.folderId)) fake.setModified(file.id, "2026-12-19T08:00:00Z")
        fake.setModified(fake.idsOf(unused.folderId, BackupSetV1.HEAD).single(), "2026-12-19T12:00:00Z")
        fake.setModified(fake.seed(shared.folderId, "keys", ByteArray(9)), "2026-12-18T08:00:00Z")
        fake.setModified(fake.seed(shared.folderId, "d/${"ab".repeat(16)}/log/0000000000000001", ByteArray(9)), "2026-12-19T15:00:00Z")
        for (list in listOf(sets.list(), ClientDriveBackups(client).list())) {
            assertEquals(listOf(shared.hex, unused.hex), list.map { it.hex })
            assertEquals(parseDriveTime("2026-12-19T15:00:00Z"), list[0].lastUploadAt)
        }
    }

    /** Review Focus 4: nothing sealed is read to list the sets. */
    @Test
    fun summariesComeFromDriveMetadataOnly() {
        val on = setOnDrive()
        fake.sent.clear()
        val summary = sets.list().single()
        assertEquals(0, fake.downloads, "no file's content is downloaded")
        assertTrue(fake.sent.all { it.method == "GET" && it.query["alt"] == null }, "listings only")
        val files = client.list(on.folderId)
        assertEquals(files.sumOf { it.size }, summary.bytes, "the size is the sum of Drive's sizes")
        assertEquals(on.bundle.head.size.toLong() + on.bundle.pieces.sumOf { it.size }, summary.bytes)
        val head = files.single { it.name == BackupSetV1.HEAD }
        assertEquals(parseDriveTime(head.modifiedTime), summary.lastUploadAt, "the time is the head file's modifiedTime")
        assertEquals(on.hex, summary.hex)
    }

    @Test
    fun aSetFromDriveRestoresEveryItem() {
        setOnDrive()
        val r = restore(sets.list().single())
        r.vault.use { v ->
            assertEquals(3, r.restored)
            assertEquals(0, r.leftOut)
            for ((i, item) in v.manifest.items.withIndex()) {
                assertContentEquals(bodies[i], TestVaultsV2.readAll(v, item), "item $i")
                assertContentEquals(thumbs[i], v.readThumbnail(item.id), "thumbnail $i")
            }
        }
    }

    @Test
    fun aMissingPieceIsLeftOut() {
        val on = setOnDrive()
        val blob = on.bundle.pieces.first { it.name.endsWith(".blob") }.name
        fake.remove(fake.idsOf(on.folderId, blob).single())
        val r = restore(sets.list().single())
        r.vault.use {
            assertEquals(2, r.restored)
            assertEquals(1, r.leftOut)
        }
        assertNull(sets.open(sets.list().single()).openPiece(blob))
    }

    /** Review Focus 3: the restore reads each piece twice and Drive is asked once. */
    @Test
    fun theSecondPassReusesTheDownload() {
        val on = setOnDrive()
        val summary = sets.list().single()
        restore(summary).vault.close()
        val pieces = pieceIds(on)
        assertEquals(6, pieces.size)
        for (id in pieces) assertEquals(1, fake.downloadLog.count { it.first == id }, "one download for $id")
        val head = fake.idsOf(on.folderId, BackupSetV1.HEAD).single()
        assertEquals(1, fake.downloadLog.count { it.first == head }, "the head once")
        assertEquals(7, fake.downloads)
        // Asking the same piece again straight after reuses the file; another piece replaces it.
        val source = sets.open(summary)
        val names = on.bundle.pieces.map { it.name }
        source.openPiece(names[0])!!.close()
        source.openPiece(names[0])!!.close()
        assertEquals(8, fake.downloads)
        source.openPiece(names[1])!!.close()
        assertEquals(9, fake.downloads)
    }

    @Test
    fun aBigPieceDownloadsInRanges() {
        val (summary, name, bytes) = bigPiece(20 * mib)
        val got = sets.open(summary).openPiece(name)!!.all()
        assertContentEquals(bytes, got)
        assertEquals(
            listOf("bytes=0-${8 * mib - 1}", "bytes=${8 * mib}-${16 * mib - 1}", "bytes=${16 * mib}-${20 * mib - 1}"),
            fake.downloadLog.map { it.second },
        )
    }

    @Test
    fun aBrokenRangeResumes() {
        val (summary, name, bytes) = bigPiece(20 * mib)
        fake.dropDownloads += 2 // the second range gets no answer once
        val got = sets.open(summary).openPiece(name)!!.all()
        assertContentEquals(bytes, got)
        val r2 = "bytes=${8 * mib}-${16 * mib - 1}"
        assertEquals(listOf("bytes=0-${8 * mib - 1}", r2, r2, "bytes=${16 * mib}-${20 * mib - 1}"), fake.downloadLog.map { it.second })
        assertEquals(listOf(1000L), waits)
    }

    /** Review Focus 2: a download that keeps failing is UNREACHABLE, not a missing piece. */
    @Test
    fun aDownloadThatFailsThrowsUnreachable() {
        val (summary, name, _) = bigPiece(3 * mib)
        fake.dropDownloads += setOf(1, 2, 3, 4)
        val source = sets.open(summary)
        val e = assertFailsWith<DestinationException> { source.openPiece(name) }
        assertEquals(Problem.UNREACHABLE, e.problem)
        assertEquals(listOf(1000L, 2000L, 4000L), waits, "three more tries, after 1, 2 and 4 s")
        assertEquals(4, fake.downloads)
        assertFalse(temp.exists("restore/drive-piece"), "a half-downloaded piece is not kept")
        // Signed out is thrown at once, without retrying.
        val signedOut = DriveSets(
            DriveClient(DriveHttp(fake) { true }, object : DriveTokens {
                override fun get(): String = throw DestinationException(Problem.SIGNED_OUT)
                override fun refresh(old: String): String = throw DestinationException(Problem.SIGNED_OUT)
            }, { }, { 0.5 }),
            temp, "restore", { waits += it },
        )
        waits.clear()
        assertEquals(Problem.SIGNED_OUT, assertFailsWith<DestinationException> { signedOut.list() }.problem)
        assertEquals(emptyList(), waits)

        // And through a whole restore, it stops the restore instead of leaving the item out.
        setOnDrive()
        val real = sets.list().first { it.hex != summary.hex }
        fake.offline = true
        assertEquals(Problem.UNREACHABLE, assertFailsWith<DestinationException> { restore(real) }.problem)
    }

    @Test
    fun anotherSetsPieceOfTheSameNameIsNotReused() {
        val (summary, name, bytes) = bigPiece(1000)
        val other = fake.seedFolder("ffeeddccbbaa99887766554433221100")
        fake.seed(other, BackupSetV1.HEAD, ByteArray(10))
        fake.seed(other, name, ByteArray(1000) { 7 })
        val second = sets.list().single { it.hex != summary.hex }
        assertContentEquals(bytes, sets.open(summary).openPiece(name)!!.all())
        assertContentEquals(ByteArray(1000) { 7 }, sets.open(second).openPiece(name)!!.all(), "the other set's own bytes")
    }

    @Test
    fun closeDeletesThePiece() {
        val (summary, name, _) = bigPiece(1000)
        sets.open(summary).openPiece(name)!!.close()
        assertTrue(temp.exists("restore/drive-piece"), "kept for the second pass")
        sets.close()
        assertFalse(temp.exists("restore/drive-piece"))
        sets.close() // twice is fine
    }

    @Test
    fun duplicateHeadsAreAllTried() {
        val on = setOnDrive()
        // A newer head file that is damaged (a byte flipped): the restore passes over it to the older one.
        val damaged = on.bundle.head.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        fake.seed(on.folderId, BackupSetV1.HEAD, damaged)
        val summary = sets.list().single()
        assertEquals(2, sets.open(summary).heads().size)
        assertContentEquals(damaged, sets.open(summary).heads().first().let { h -> ByteArray(h.size.toInt()).also { h.readFully(0, it, 0, it.size) } }, "newest first")
        val r = restore(summary)
        r.vault.use { assertEquals(3, r.restored) }
    }

    @Test
    fun parseDriveTimeCases() {
        assertEquals(1_794_993_243_123L, parseDriveTime("2026-11-18T09:14:03.123Z"))
        assertEquals(1_794_993_243_000L, parseDriveTime("2026-11-18T09:14:03Z"))
        assertEquals(1_794_993_243_100L, parseDriveTime("2026-11-18T09:14:03.1Z"))
        assertEquals(1_794_993_243_123L, parseDriveTime("2026-11-18T09:14:03.123456789Z"))
        assertEquals(1_709_164_800_000L, parseDriveTime("2024-02-29T00:00:00Z"), "a leap day")
        assertEquals(1000L, parseDriveTime("1970-01-01T00:00:01Z"))
        for (bad in listOf(
            "", "2026-11-18", "2026-11-18T09:14:03", "2026-11-18T09:14:03+00:00", "2026-11-18t09:14:03z",
            "2026-02-29T00:00:00Z", "2026-13-01T00:00:00Z", "2026-11-31T00:00:00Z", "2026-11-18T24:00:00Z",
            "2026-11-18T09:60:00Z", "2026-11-18T09:14:03.Z", "2026-11-18T09:14:03.1234567890Z", " 2026-11-18T09:14:03Z",
        )) {
            assertEquals(0L, parseDriveTime(bad), bad)
        }
    }

    private companion object {
        const val PIECE = "0123456789abcdef0123456789abcdef.blob"
        const val TOKEN = "tok-restore-1090"
    }
}
