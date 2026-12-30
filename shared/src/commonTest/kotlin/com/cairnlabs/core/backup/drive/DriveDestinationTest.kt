package com.cairnlabs.core.backup.drive

import com.cairnlabs.core.backup.auto.AutoBackupState
import com.cairnlabs.core.backup.auto.AutoBackupStateStore
import com.cairnlabs.core.backup.auto.BackupRun
import com.cairnlabs.core.backup.auto.DestinationKind
import com.cairnlabs.core.backup.auto.DriveDestinationState
import com.cairnlabs.core.backup.auto.FolderDestinationState
import com.cairnlabs.core.backup.auto.PendingUpload
import com.cairnlabs.core.backup.auto.RunOutcome
import com.cairnlabs.core.backup.set.BackupDestination
import com.cairnlabs.core.backup.set.BackupSetCopier
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.CopyResult
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.FolderHeadSwap
import com.cairnlabs.core.backup.set.FolderOps
import com.cairnlabs.core.backup.set.Piece
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.backup.set.SealedBundle
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.RandomAccessSource
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P10.8e: [DriveDestination] over an in-memory Drive, on its own, under
 * [BackupSetCopier], and under [BackupRun] (two destinations, one head
 * uploaded only when it changed).
 */
class DriveDestinationTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val mib = 1024 * 1024
    private val random = Random(1085)

    private class Tokens : DriveTokens {
        override fun get() = TOKEN
        override fun refresh(old: String) = TOKEN
    }

    private val fake = FakeDrive().also { it.validToken = TOKEN }
    private val client = DriveClient(DriveHttp(fake) { true }, Tokens(), { }, { 0.5 })

    /** What the state keeps as the pending upload; a run's destination reads and writes it. */
    private var pending: PendingUpload? = null

    private fun destination(setHex: String, stop: () -> Boolean = { false }) =
        DriveDestination(client, setHex, { pending }, { pending = it }, stop)

    private fun bytesOf(source: RandomAccessSource) = ByteArray(source.size.toInt()).also { source.readFully(0, it, 0, it.size) }

    private fun memory(bytes: ByteArray): FileSource = object : FileSource {
        override val size = bytes.size.toLong()
        override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
            bytes.copyInto(into, offset, position.toInt(), position.toInt() + length)
        }
        override fun close() {}
    }

    /** Bytes made on the fly, so a 20 MiB piece costs nothing until it is read. */
    private class Pattern(override val size: Long) : FileSource {
        override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
            for (i in 0 until length) into[offset + i] = ((position + i) % 251).toByte()
        }
        override fun close() {}
    }

    private fun folderOf(setHex: String): String = assertNotNull(client.findFolder(setHex))

    private fun namesOf(folder: String) = client.list(folder).map { it.name }

    private fun writes() = fake.sent.count { it.method in setOf("POST", "PUT", "PATCH", "DELETE") }

    // ---- a real sealed set ----

    private val bodies = listOf(content(150_000, 1), content(400, 2), content(9_000, 3))
    private val thumbs = listOf(content(2_000, 4), content(300, 5), content(700, 6))

    @Test
    fun aSetCopiedToDriveListsEveryPiece() {
        val vaultFs = MemoryFileSystem()
        val bundle = TestVaultsV2.create(vaultFs).use { v ->
            for (i in bodies.indices) v.addItem(photo(1_700_000_000_000L + i), source(bodies[i]), thumbs[i])
            BackupSets(BackupSetStore(MemoryFileSystem()), clock = { 77 }).startSet(v)
        }
        fun local(name: String): FileSource? =
            listOf("vault/files/$name", "vault/thumbs/$name").firstOrNull(vaultFs::exists)?.let(vaultFs::openRead)
        val hex = BackupSetV1.folderName(bundle.setId)

        val result = BackupSetCopier(::local).copy(destination(hex), bundle, headGenerationThere = 0, stop = { false })

        assertEquals(CopyResult.Done(copied = 6, deleted = 0, skipped = 0, headGeneration = 1), result)
        val again = destination(hex)
        assertEquals(setOf(BackupSetV1.HEAD) + bundle.pieces.map { it.name }, again.list())
        val folder = folderOf(hex)
        for (file in client.list(folder)) {
            val expected = if (file.name == BackupSetV1.HEAD) bundle.head else local(file.name)!!.use { bytesOf(it) }
            assertContentEquals(expected, fake.bytesOf(file.id), file.name)
        }
        assertTrue(again.holdsHead(bundle.head))
        // Nothing disguised, nothing named by the app: the folder is the set id in hex.
        assertEquals(hex, BackupSetV1.folderName(bundle.setId))
    }

    // ---- duplicates ----

    @Test
    fun duplicatesAreCleanedUp() {
        val hex = "00112233445566778899aabbccddeeff"
        val dest = destination(hex)
        assertEquals(emptySet(), dest.list(), "an empty folder is made")
        val folder = folderOf(hex)
        val piece = "0123456789abcdef0123456789abcdef.blob"
        val olderPiece = fake.seed(folder, piece, byteArrayOf(1))
        val newerPiece = fake.seed(folder, piece, byteArrayOf(2))
        val other = fake.seed(folder, "fedcba9876543210fedcba9876543210.thumb", byteArrayOf(3))
        val olderHead = fake.seed(folder, "head", byteArrayOf(4))
        val newerHead = fake.seed(folder, "head", byteArrayOf(5, 5))

        assertEquals(setOf(piece, "fedcba9876543210fedcba9876543210.thumb", "head"), dest.list())

        assertFalse(fake.exists(olderPiece), "the older duplicate piece is deleted")
        assertTrue(fake.exists(newerPiece))
        assertTrue(fake.exists(other))
        assertTrue(fake.exists(olderHead) && fake.exists(newerHead), "list leaves heads to putHead")
        assertFalse(dest.holdsHead(byteArrayOf(5, 5)), "two heads: never held")

        // putHead updates the newest head and deletes the rest.
        val head = random.nextBytes(40)
        dest.putHead(memory(head))
        assertFalse(fake.exists(olderHead))
        assertTrue(fake.exists(newerHead))
        assertContentEquals(head, fake.bytesOf(newerHead))
        assertEquals(1, namesOf(folder).count { it == "head" })
        assertTrue(dest.holdsHead(head))
    }

    /** P35.29: the run after every lock asks this, and a synced set's list is half a megabyte. */
    @Test
    fun theHeadOfASyncedSetIsNotDownloadedToCompareIt() {
        val hex = "00112233445566778899aabbccddeeff"
        val dest = destination(hex)
        dest.list()
        val folder = folderOf(hex)
        val head = random.nextBytes(40)
        val id = fake.seed(folder, "head", head)
        fun reads() = fake.sent.count { it.method == "GET" && id in it.url }
        assertTrue(dest.holdsHead(head))
        assertEquals(1, reads(), "a set without keys is compared byte for byte")

        fake.seed(folder, "keys", byteArrayOf(1))
        assertFalse(dest.holdsHead(head))
        assertEquals(1, reads(), "not downloaded again")
        val before = writes()
        assertEquals(CopyResult.Held(0, 0), BackupSetCopier({ null }).copy(dest, smallBundle(head, 1), headGenerationThere = 0, stop = { false }))
        assertEquals(before, writes(), "and nothing is written to the set")
    }

    /** §26.2: another phone took the set over while this run copied; a head put now would let an older app in again. */
    @Test
    fun noNewHeadGoesIntoASetThatGotItsKeysMeanwhile() {
        val hex = "00112233445566778899aabbccddeeff"
        for (taken in listOf(false, true)) {
            val dest = destination(hex)
            dest.list()
            val folder = folderOf(hex)
            val blob = "0123456789abcdef0123456789abcdef.blob"
            val head = fake.seed(folder, "head", byteArrayOf(4))
            val bundle = bundleOf(byteArrayOf(5), 2, blob to 3L)
            val r = BackupSetCopier({
                if (taken) fake.seed(folder, "keys", byteArrayOf(1))
                memory(byteArrayOf(1, 2, 3))
            }).copy(dest, bundle, headGenerationThere = 1, stop = { false })
            assertEquals(if (taken) CopyResult.Held(1, 0) else CopyResult.Done(1, 0, 0, 2), r)
            assertContentEquals(byteArrayOf(if (taken) 4 else 5), fake.bytesOf(head))
            dest.deleteSet()
        }
    }

    @Test
    fun aNameItDoesNotKnowIsListedAgainBeforeItIsDeleted() {
        val hex = "00112233445566778899aabbccddeeff"
        val dest = destination(hex)
        dest.list()
        val folder = folderOf(hex)
        val name = "0123456789abcdef0123456789abcdef.blob"
        val id = fake.seed(folder, name, byteArrayOf(1)) // put there after the listing

        dest.delete(name)

        assertFalse(fake.exists(id))
        dest.delete(name) // already gone: done
        dest.delete("ffffffffffffffffffffffffffffffff.thumb") // never there: done
    }

    @Test
    fun putReplacesAnyFileOfThatNameOnlyOnceTheNewOneIsWhole() {
        val hex = "00112233445566778899aabbccddeeff"
        val dest = destination(hex)
        dest.list()
        val folder = folderOf(hex)
        val name = "0123456789abcdef0123456789abcdef.blob"
        val old = fake.seed(folder, name, byteArrayOf(1))
        dest.list()
        dest.put(name, memory(byteArrayOf(9, 9, 9)))
        assertFalse(fake.exists(old))
        val files = client.list(folder)
        assertEquals(listOf(name), files.map { it.name })
        assertContentEquals(byteArrayOf(9, 9, 9), fake.bytesOf(files.single().id))
    }

    @Test
    fun deleteSetDeletesTheWholeFolder() {
        val hex = "00112233445566778899aabbccddeeff"
        val dest = destination(hex)
        dest.list()
        val folder = folderOf(hex)

        dest.deleteSet()

        assertFalse(fake.exists(folder))
        assertNull(client.findFolder(hex))
        destination(hex).deleteSet() // none left: done
    }

    @Test
    fun deleteSetRemovesEveryFolderWithTheName() {
        val hex = "00112233445566778899aabbccddeeff"
        val first = fake.seedFolder(hex)
        val second = fake.seedFolder(hex)
        val other = fake.seedFolder("ffeeddccbbaa99887766554433221100")
        fake.newestFirst = true
        val dest = destination(hex)
        dest.list() // picks the oldest

        dest.deleteSet()

        assertFalse(fake.exists(first))
        assertFalse(fake.exists(second))
        assertTrue(fake.exists(other), "a folder of another name stays")
        assertEquals(emptyList(), client.findFolders(hex))
    }

    @Test
    fun theFolderIsNotMadeJustToAskAboutTheHead() {
        val dest = destination("00112233445566778899aabbccddeeff")
        assertFalse(dest.holdsHead(byteArrayOf(1)))
        assertEquals(0, writes(), "holdsHead creates nothing")
        assertNull(client.findFolder("00112233445566778899aabbccddeeff"))
    }

    @Test
    fun aDriveFailureIsADestinationException() {
        fake.offline = true
        assertEquals(Problem.UNREACHABLE, assertFailsWith<DestinationException> { destination("aa").list() }.problem)
    }

    // ---- through BackupRun ----

    private val noBackup = MemoryFileSystem()
    private val bundles = BackupSetStore(noBackup)
    private val states = AutoBackupStateStore(noBackup)
    private var clock = 7_000L

    private val blob1 = "0123456789abcdef0123456789abcdef.blob"
    private val thumb1 = "0123456789abcdef0123456789abcdef.thumb"
    private val local = mutableMapOf<String, () -> FileSource>()

    private fun bundleOf(head: ByteArray, generation: Long, vararg pieces: Pair<String, Long>, setId: ByteArray = SET_ID) =
        SealedBundle(setId, generation, head, pieces.map { Piece(it.first, it.second) })

    private fun smallBundle(head: ByteArray, generation: Long): SealedBundle {
        local[blob1] = { memory(ByteArray(30) { 1 }) }
        local[thumb1] = { memory(ByteArray(10) { 2 }) }
        return bundleOf(head, generation, blob1 to 30L, thumb1 to 10L)
    }

    private fun driveRun() = BackupRun(
        DestinationKind.DRIVE,
        bundles,
        states,
        open = { state, setId, stop ->
            state.drive?.let {
                DriveDestination(
                    client,
                    BackupSetV1.folderName(setId),
                    { states.read().drive?.pending },
                    { p -> states.update { s -> s.copy(drive = s.drive?.copy(pending = p)) } },
                    stop,
                )
            }
        },
        pieces = { name -> local[name]?.invoke() },
        now = { clock },
    )

    private fun driveOnly() = states.write(AutoBackupState(drive = DriveDestinationState("a@example.com")))

    @Test
    fun anUnchangedHeadIsNotUploadedAgain() {
        val head = random.nextBytes(200)
        bundles.write(smallBundle(head, 3))
        driveOnly()

        assertEquals(RunOutcome.DONE, driveRun().run({ false }) { _, _ -> })
        val folder = folderOf(BackupSetV1.folderName(SET_ID))
        val headId = client.list(folder).single { it.name == "head" }.id
        assertContentEquals(head, fake.bytesOf(headId))
        assertEquals(1, fake.requests("PUT").count { it.contentRange?.endsWith("/200") == true }, "the first run uploads the head once")

        fake.sent.clear()
        clock += 1000
        assertEquals(RunOutcome.DONE, driveRun().run({ false }) { _, _ -> })

        assertEquals(0, writes(), "a second run with the same bundle sends no upload, no delete and no folder")
        assertTrue(fake.requests("POST").isEmpty() && fake.requests("PUT").isEmpty() && fake.requests("PATCH").isEmpty())
        assertEquals(7_000L + 1000, states.read().drive?.lastSuccessAt)
    }

    @Test
    fun aChangedHeadOfTheSameSizeIsUploaded() {
        val head = random.nextBytes(200)
        bundles.write(smallBundle(head, 3))
        driveOnly()
        assertEquals(RunOutcome.DONE, driveRun().run({ false }) { _, _ -> })
        val folder = folderOf(BackupSetV1.folderName(SET_ID))
        val headId = client.list(folder).single { it.name == "head" }.id

        val changed = head.copyOf().also { it[199] = (it[199] + 1).toByte() }
        bundles.write(smallBundle(changed, 4))
        fake.sent.clear()
        assertEquals(RunOutcome.DONE, driveRun().run({ false }) { _, _ -> })

        assertContentEquals(changed, fake.bytesOf(headId), "the same file, new content")
        assertEquals(1, fake.requests("PATCH").size)
        assertEquals(listOf("head"), client.list(folder).map { it.name }.filter { it == "head" })
        assertEquals(0, fake.requests("POST", "/upload").size, "no new file")
    }

    @Test
    fun aChangedHeadOfAnotherSizeCostsNoDownload() {
        val head = random.nextBytes(200)
        bundles.write(smallBundle(head, 3))
        driveOnly()
        driveRun().run({ false }) { _, _ -> }

        bundles.write(smallBundle(random.nextBytes(201), 4))
        fake.sent.clear()
        assertEquals(RunOutcome.DONE, driveRun().run({ false }) { _, _ -> })

        assertTrue(fake.sent.none { it.method == "GET" && it.query["alt"] == "media" }, "the size check comes first")
    }

    /** A set's folder in memory, with the real [FolderHeadSwap]: what a folder destination does, counted. */
    private class MemoryFolderDestination : BackupDestination, FolderOps {
        val files = mutableMapOf<String, ByteArray>()
        var headWrites = 0

        override fun list(): Set<String> = files.keys.toSet()
        override fun put(name: String, piece: RandomAccessSource) = writeSynced(name, piece)
        override fun putHead(head: RandomAccessSource) = FolderHeadSwap.replace(this, head)
        override fun delete(name: String) {
            files.remove(name)
        }
        override fun holdsHead(head: ByteArray) = FolderHeadSwap.holds(this, head)
        override fun exists(name: String) = name in files
        override fun open(name: String): FileSource {
            val bytes = files.getValue(name)
            return object : FileSource {
                override val size = bytes.size.toLong()
                override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
                    bytes.copyInto(into, offset, position.toInt(), position.toInt() + length)
                }
                override fun close() {}
            }
        }
        override fun writeSynced(name: String, source: RandomAccessSource) {
            if (name == BackupSetV1.HEAD_NEW) headWrites++
            files[name] = ByteArray(source.size.toInt()).also { source.readFully(0, it, 0, it.size) }
        }
        override fun rename(from: String, to: String) {
            files[to] = files.remove(from)!!
        }
    }

    @Test
    fun anUnchangedHeadIsNotWrittenAgainToAFolder() {
        val folderState = FolderDestinationState("content://tree/one", "One")
        states.write(AutoBackupState(folder = folderState))
        val dest = MemoryFolderDestination()
        fun run() = BackupRun(
            DestinationKind.FOLDER, bundles, states,
            open = { s, _, _ -> if (s.folder == null) null else dest },
            pieces = { name -> local[name]?.invoke() },
            now = { clock },
        ).run({ false }) { _, _ -> }

        val head = random.nextBytes(200)
        bundles.write(smallBundle(head, 3))
        assertEquals(RunOutcome.DONE, run())
        assertEquals(1, dest.headWrites)
        assertContentEquals(head, dest.files["head"])

        assertEquals(RunOutcome.DONE, run())
        assertEquals(1, dest.headWrites, "the same bundle writes no head")

        val changed = head.copyOf().also { it[0] = (it[0] + 1).toByte() }
        bundles.write(smallBundle(changed, 4))
        assertEquals(RunOutcome.DONE, run())
        assertEquals(2, dest.headWrites, "a changed head of the same size is written")
        assertContentEquals(changed, dest.files["head"])
        assertEquals(setOf("head", blob1, thumb1), dest.files.keys)
    }

    /** P35.18: Drive took the head but the answer was lost; a newer head of the same size must not be taken for it. */
    @Test
    fun aHeadWhoseAnswerWasLostIsNeverGoneOnFrom() {
        val hex = "ab".repeat(16)
        destination(hex).putHead(memory(ByteArray(100) { 1 }))
        for (kept in listOf(40, 100)) {
            fake.dropInPut = fake.contentPutsSoFar + 1 to kept
            assertFailsWith<DestinationException> { destination(hex).putHead(memory(ByteArray(100) { 2 })) }
            assertNull(pending)
            fake.offline = false
            val newer = ByteArray(100) { (3 + kept).toByte() }
            destination(hex).putHead(memory(newer))
            assertTrue(destination(hex).holdsHead(newer))
        }
    }

    @Test
    fun aStopMidPieceIsStoppedNotFailed() {
        val big = 20L * mib
        local[blob1] = { Pattern(big) }
        local[thumb1] = { memory(ByteArray(10) { 2 }) }
        val head = random.nextBytes(200)
        bundles.write(bundleOf(head, 3, blob1 to big, thumb1 to 10L))
        driveOnly()

        // The head is one PUT; the stop turns true once the piece's first chunk is in.
        val first = driveRun().run({ fake.requests("PUT").size >= 2 }) { _, _ -> }

        assertEquals(RunOutcome.STOPPED, first)
        val d = assertNotNull(states.read().drive)
        assertNull(d.lastProblem, "a stop is not a problem")
        assertEquals(7_000L, d.lastAttemptAt)
        assertEquals(0L, d.lastSuccessAt)
        val saved = assertNotNull(d.pending)
        assertEquals(blob1, saved.name)
        assertEquals(big, saved.total)
        val folder = folderOf(BackupSetV1.folderName(SET_ID))
        assertEquals(listOf("head"), namesOf(folder), "the half-sent piece is not listed")

        clock += 1000
        val second = driveRun().run({ false }) { _, _ -> }

        assertEquals(RunOutcome.DONE, second)
        assertNull(states.read().drive?.pending, "a finished upload clears it")
        assertEquals(1, fake.requests("PUT").count { it.contentRange?.startsWith("bytes 0-") == true && it.contentRange?.endsWith("/$big") == true }, "resumed, not restarted")
        val blob = client.list(folder).single { it.name == blob1 }
        assertContentEquals(Pattern(big).let { p -> ByteArray(big.toInt()).also { p.readFully(0, it, 0, it.size) } }, fake.bytesOf(blob.id))
        assertEquals(setOf("head", blob1, thumb1), namesOf(folder).toSet())
    }

    @Test
    fun aDeletingStateDeletesTheSetAndClearsDrive() {
        val hex = BackupSetV1.folderName(SET_ID)
        val dest = destination(hex)
        dest.list()
        val folder = folderOf(hex)
        fake.seed(folder, blob1, byteArrayOf(1))
        val folderState = FolderDestinationState("content://tree/one", "One")
        // No sealed set is needed to delete what is on Drive.
        states.write(
            AutoBackupState(
                folder = folderState,
                drive = DriveDestinationState("a@example.com", pending = PendingUpload("x", "https://u", 1), deleting = true, deletingSetHex = hex),
            ),
        )
        fake.sent.clear()

        assertEquals(RunOutcome.DONE, driveRun().run({ false }) { _, _ -> })

        assertFalse(fake.exists(folder))
        assertNull(client.findFolder(hex))
        val after = states.read()
        assertNull(after.drive, "Drive is let go of")
        assertEquals(folderState, after.folder)
        assertEquals(1, fake.requests("DELETE").size, "one DELETE on the folder")
    }

    @Test
    fun aDeletingStateThatCannotReachDriveKeepsDeleting() {
        val hex = BackupSetV1.folderName(SET_ID)
        states.write(AutoBackupState(drive = DriveDestinationState("a@example.com", deleting = true, deletingSetHex = hex)))
        fake.offline = true

        assertEquals(RunOutcome.FAILED, driveRun().run({ false }) { _, _ -> })

        val d = assertNotNull(states.read().drive)
        assertTrue(d.deleting)
        assertEquals(Problem.UNREACHABLE, d.lastProblem)
        assertEquals(7_000L, d.lastAttemptAt)

        fake.offline = false
        assertEquals(RunOutcome.DONE, driveRun().run({ false }) { _, _ -> })
        assertNull(states.read().drive)
    }

    private companion object {
        const val TOKEN = "tok-secret-1085"
        val SET_ID = byteArrayOf(0, 17, 34, 51, 68, 85, 102, 119, -120, -103, -86, -69, -52, -35, -18, -1)
    }
}
