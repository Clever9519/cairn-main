package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.BackupDestination
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Piece
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.backup.set.SealedBundle
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.RandomAccessSource
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P10.7f: the platform-free part of the background backup worker. */
class BackupRunTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val random = Random(1076)
    private val noBackup = MemoryFileSystem()
    private val bundles = BackupSetStore(noBackup)
    private val states = AutoBackupStateStore(noBackup)

    private val folder = FolderDestinationState(treeUri = "content://tree/one", label = "One")

    private val pieceNames = listOf(
        "0123456789abcdef0123456789abcdef.blob" to 7,
        "0123456789abcdef0123456789abcdef.thumb" to 3,
        "fedcba9876543210fedcba9876543210.blob" to 5,
        "fedcba9876543210fedcba9876543210.thumb" to 2,
    )
    private val local = pieceNames.associate { (n, size) -> n to random.nextBytes(size) }

    private val bundle = SealedBundle(
        setId = random.nextBytes(16),
        headGeneration = 4,
        head = random.nextBytes(200),
        pieces = pieceNames.map { (n, size) -> Piece(n, size.toLong()) },
    )

    private fun open(name: String): FileSource? {
        val bytes = local[name] ?: return null
        return object : FileSource {
            override val size = bytes.size.toLong()
            override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
                bytes.copyInto(into, offset, position.toInt(), position.toInt() + length)
            }
            override fun close() {}
        }
    }

    /** Takes every put into [map]; [onPut] runs before each, [failWith] makes every put fail. */
    private open class Dest(
        val map: MutableMap<String, ByteArray> = mutableMapOf(),
        val failWith: Problem? = null,
        val onPut: (String) -> Unit = {},
    ) : BackupDestination {
        override fun list(): Set<String> = map.keys.toSet()
        override fun put(name: String, piece: RandomAccessSource) {
            onPut(name)
            if (failWith != null) throw DestinationException(failWith)
            map[name] = ByteArray(piece.size.toInt()).also { piece.readFully(0, it, 0, it.size) }
        }
        override fun putHead(head: RandomAccessSource) {
            map["head"] = ByteArray(head.size.toInt()).also { head.readFully(0, it, 0, it.size) }
        }
        override fun delete(name: String) {
            map.remove(name)
        }
    }

    private var clock = 5_000L

    private fun run(dest: () -> BackupDestination = { Dest() }) =
        BackupRun(DestinationKind.FOLDER, bundles, states, { s, _, _ -> if (s.folder == null) null else dest() }, ::open) { clock }

    private fun runDrive(dest: () -> BackupDestination = { Dest() }) =
        BackupRun(DestinationKind.DRIVE, bundles, states, { s, _, _ -> if (s.drive == null) null else dest() }, ::open) { clock }

    private fun BackupRun.go(stop: () -> Boolean = { false }, onProgress: (Int, Int) -> Unit = { _, _ -> }) = run(stop, onProgress)

    private fun set(f: FolderDestinationState? = folder) {
        bundles.write(bundle)
        if (f != null) states.write(AutoBackupState(BackupInterval.DAILY, f))
    }

    @Test
    fun noBundleOrNoFolderIsNothing() {
        // Neither.
        assertEquals(RunOutcome.NOTHING, run().go())
        // A folder but no bundle.
        states.write(AutoBackupState(BackupInterval.DAILY, folder))
        assertEquals(RunOutcome.NOTHING, run().go())
        assertEquals(0L, states.read().folder?.lastAttemptAt, "nothing was attempted")
        // A bundle but no folder.
        states.delete()
        bundles.write(bundle)
        assertEquals(RunOutcome.NOTHING, run().go())
        assertFalse(noBackup.exists("backupset/state"), "no state is made")
    }

    private val sharing = AutoBackupState(drive = DriveDestinationState("a@example.com"), sharesSet = true)

    /**
     * P35.16: a set other phones may use, with no `keys` yet. The run puts pieces, so that a long first upload does not need the
     * vault open, but no head, deletes nothing, and calls nothing backed up.
     */
    @Test
    fun aDriveRunOnlyAddsPiecesToASharedSet() {
        bundles.write(bundle)
        val others = "99999999999999999999999999999999.blob"
        var asked = 0
        DriveTurn.onFirstCopy = { asked++ }
        try {
            for (head in listOf(null, byteArrayOf(9), bundle.head)) {
                val dest = Dest(mutableMapOf(others to byteArrayOf(1)).also { m -> head?.let { m["head"] = it } })
                states.write(sharing.copy(drive = sharing.drive!!.copy(lastProblem = Problem.UNREACHABLE, problemSince = 1)))
                var last = 0 to 0
                var seen: Pair<Int, Int>? = null
                asked = 0
                assertEquals(RunOutcome.PIECES, runDrive { dest }.go { done, total -> last = done to total; seen = RunProgress.copying(DestinationKind.DRIVE) })
                assertEquals(2 to 2, last)
                assertEquals(0 to 2, seen, "the page counts what a head or a record there names, and none names these yet")
                assertNull(RunProgress.copying(DestinationKind.DRIVE))
                assertEquals(local.keys + others, dest.map.keys - "head")
                assertTrue(dest.map["head"].contentEquals(head), "no head is put")
                val d = assertNotNull(states.read().drive)
                assertEquals(5_000L, d.lastAttemptAt)
                assertEquals(0L, d.lastSuccessAt, "tried, not backed up")
                assertEquals(DriveDestinationState("a").itemsThere, d.itemsThere)
                assertNull(d.lastProblem)
                assertTrue(states.read().sharesSet)
                assertEquals(1, asked, "an open vault finishes it")
            }
        } finally {
            DriveTurn.onFirstCopy = null
        }
        assertEquals(WorkAnswer.SUCCESS, workResultFor(RunOutcome.PIECES, startedFromApp = true))
    }

    /** P35.16: it goes on where it stopped, shows its failures, and ends as soon as another phone has made the set. */
    @Test
    fun aPiecesRunStopsFailsAndHoldsLikeAnyOther() {
        bundles.write(bundle)
        states.write(sharing)
        val sent = mutableListOf<String>()
        val dest = Dest(onPut = { sent += it })
        assertEquals(RunOutcome.STOPPED, runDrive { dest }.go(stop = { sent.size == 1 }))
        assertEquals(RunOutcome.PIECES, runDrive { dest }.go())
        assertEquals(pieceNames.map { it.first }, sent, "each piece once")

        assertEquals(RunOutcome.FAILED, runDrive { Dest(failWith = Problem.FULL) }.go())
        assertEquals(Problem.FULL, states.read().drive?.lastProblem)
        assertEquals(0L, states.read().drive?.lastSuccessAt)

        val ready = Dest(mutableMapOf("keys" to byteArrayOf(1)))
        assertEquals(RunOutcome.HELD, runDrive { ready }.go())
        assertEquals(setOf("keys"), ready.map.keys, "a set that has its phones is the sync's alone")
        val meanwhile = mutableMapOf<String, ByteArray>()
        assertEquals(RunOutcome.HELD, runDrive { Dest(meanwhile, onPut = { meanwhile["keys"] = byteArrayOf(1) }) }.go())
        assertFalse("head" in meanwhile)
    }

    /** P36.19: a file cut short on the phone does not go, so it is not counted, no more than one that is gone. */
    @Test
    fun aDamagedFileIsNotCounted() {
        bundles.write(bundle)
        states.write(AutoBackupState(drive = DriveDestinationState("a@example.com")))
        val bad = pieceNames.first { it.first.endsWith(".blob") }.first
        val dest = Dest()
        val short = object : FileSource {
            override val size = 1L
            override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) = Unit
            override fun close() {}
        }
        val run = BackupRun(DestinationKind.DRIVE, bundles, states, { _, _, _ -> dest }, { if (it == bad) short else open(it) }) { clock }
        assertEquals(RunOutcome.DONE, run.go())
        assertFalse(bad in dest.map)
        assertEquals(1, states.read().drive?.itemsThere)
    }

    @Test
    fun aDriveRunWithNoAccountCopiesNothing() {
        bundles.write(bundle)
        states.write(AutoBackupState(drive = DriveDestinationState("", lastProblem = Problem.SIGNED_OUT)))
        assertEquals(RunOutcome.NOTHING, runDrive { error("never opened") }.go())
        assertEquals(Problem.SIGNED_OUT, states.read().drive?.lastProblem)
        // The Drive backup of a phone that shares nothing goes on as before.
        states.write(AutoBackupState(drive = DriveDestinationState("a@example.com")))
        assertEquals(RunOutcome.DONE, runDrive { Dest() }.go())
    }

    @Test
    fun aDoneRunRecordsSuccessAndCounts() {
        set(folder.copy(lastProblem = Problem.UNREACHABLE))
        val dest = Dest()
        assertEquals(RunOutcome.DONE, run { dest }.go())
        val f = assertNotNull(states.read().folder)
        assertEquals(4L, f.headGenerationThere)
        assertEquals(2, f.itemsThere, "four pieces are two items")
        assertEquals(5_000L, f.lastSuccessAt)
        assertEquals(5_000L, f.lastAttemptAt)
        assertNull(f.lastProblem)
        assertEquals("content://tree/one", f.treeUri)
        assertTrue("head" in dest.map)
        assertEquals(4, dest.map.size - 1)
    }

    @Test
    fun aFailedRunRecordsTheProblem() {
        set(folder.copy(lastSuccessAt = 1_000L, headGenerationThere = 3, itemsThere = 9))
        assertEquals(RunOutcome.FAILED, run { Dest(failWith = Problem.FULL) }.go())
        val f = assertNotNull(states.read().folder)
        assertEquals(Problem.FULL, f.lastProblem)
        assertEquals(5_000L, f.lastAttemptAt)
        assertEquals(1_000L, f.lastSuccessAt, "an earlier success stays")
        assertEquals(3L, f.headGenerationThere)
        assertEquals(9, f.itemsThere)
    }

    @Test
    fun aDestinationThatThrowsSomethingElseIsAFailure() {
        set()
        val outcome = run { Dest(onPut = { throw IllegalStateException("secret path") }) }.go()
        assertEquals(RunOutcome.FAILED, outcome)
        assertEquals(Problem.FAILED, states.read().folder?.lastProblem)
    }

    @Test
    fun stoppedRetries() {
        set()
        var puts = 0
        val outcome = run { Dest(onPut = { puts++ }) }.go(stop = { puts >= 1 })
        assertEquals(RunOutcome.STOPPED, outcome)
        val f = assertNotNull(states.read().folder)
        assertEquals(5_000L, f.lastAttemptAt)
        assertEquals(0L, f.lastSuccessAt)
        assertNull(f.lastProblem)
    }

    @Test
    fun aSecondRunWhileOneHoldsTheLockDoesNothing() {
        set()
        lateinit var first: BackupRun
        var second: RunOutcome? = null
        var puts = 0
        first = run {
            Dest(onPut = {
                puts++
                if (puts == 1) second = first.go()
            })
        }
        assertEquals(RunOutcome.DONE, first.go())
        assertEquals(RunOutcome.BUSY, second)
        // The lock is let go afterwards: another run goes ahead.
        assertEquals(RunOutcome.DONE, first.go())
    }

    @Test
    fun theLockIsLetGoAfterAFailure() {
        set()
        assertEquals(RunOutcome.FAILED, run { Dest(failWith = Problem.FAILED) }.go())
        assertEquals(RunOutcome.DONE, run().go())
    }

    @Test
    fun aRunWhoseFolderWasTurnedOffMeanwhileWritesNothing() {
        set()
        val outcome = run { Dest(onPut = { states.delete() }) }.go()
        assertEquals(RunOutcome.DONE, outcome)
        assertFalse(noBackup.exists("backupset/state"), "a deleted state is not brought back")
    }

    @Test
    fun aRunWhoseFolderWasChosenAgainMeanwhileLeavesTheNewFolderAlone() {
        set()
        val newer = FolderDestinationState("content://tree/two", "Two")
        run { Dest(onPut = { states.write(AutoBackupState(BackupInterval.WEEKLY, newer)) }) }.go()
        assertEquals(AutoBackupState(BackupInterval.WEEKLY, newer), states.read())
    }

    @Test
    fun aRunWhoseBundleWasForgottenMeanwhileWritesNothing() {
        set()
        run { Dest(onPut = { bundles.forget() }) }.go()
        assertFalse(noBackup.exists("backupset/state"))
    }

    @Test
    fun theProgressIsSetDuringARunAndClearedAfter() {
        set()
        assertNull(RunProgress.copying(DestinationKind.FOLDER))
        val seen = mutableListOf<Pair<Int, Int>?>()
        val reported = mutableListOf<Pair<Int, Int>>()
        run { Dest(onPut = { seen += RunProgress.copying(DestinationKind.FOLDER) }) }.go(onProgress = { d, t -> reported += d to t })
        // P29.4: four pieces are two items, each a .blob and its .thumb.
        assertEquals(listOf(0 to 2, 1 to 2, 1 to 2, 2 to 2), reported)
        assertNull(RunProgress.copying(DestinationKind.FOLDER))
        // Nothing until the first piece is put, then the count after each piece.
        assertNull(seen.first())
        assertEquals(1 to 2, seen.last())
    }

    @Test
    fun theProgressIsClearedAfterAFailure() {
        set()
        run { Dest(onPut = { throw IllegalStateException() }) }.go()
        assertNull(RunProgress.copying(DestinationKind.FOLDER))
    }

    @Test
    fun anOlderFolderCopyGetsTheCurrentHeadBeforeStraysAreDeleted() {
        // The state remembers the current generation, but the folder holds an older head and a stray piece.
        set(folder.copy(headGenerationThere = 4))
        val stray = "99999999999999999999999999999999.blob"
        val oldHead = random.nextBytes(50)
        val dest = Dest(map = mutableMapOf("head" to oldHead, stray to random.nextBytes(9)))
        assertEquals(RunOutcome.DONE, run { dest }.go())
        assertTrue(bundle.head.contentEquals(dest.map["head"]), "the head is the current bundle's")
        assertFalse(stray in dest.map, "the stray is deleted only after the head")
    }

    @Test
    fun aRememberedNewerGenerationDoesNotFailTheRun() {
        set(folder.copy(headGenerationThere = 9))
        assertEquals(RunOutcome.DONE, run().go())
        assertEquals(4L, states.read().folder?.headGenerationThere)
    }

    @Test
    fun aFailureWhileStopIsTrueIsStoppedNotFailed() {
        set()
        var stopped = false
        // The destination fails the way Drive's client does after it saved a half-done upload.
        val outcome = run { Dest(onPut = { stopped = true; throw DestinationException(Problem.FAILED) }) }.go(stop = { stopped })
        assertEquals(RunOutcome.STOPPED, outcome)
        val f = assertNotNull(states.read().folder)
        assertNull(f.lastProblem, "a stop is not a problem")
        assertEquals(5_000L, f.lastAttemptAt)
    }

    @Test
    fun aDriveRunWithNoDriveIsNothing() {
        set() // a folder, no Drive
        assertEquals(RunOutcome.NOTHING, runDrive().go())
        assertEquals(AutoBackupState(BackupInterval.DAILY, folder), states.read(), "nothing is written")
    }

    @Test
    fun aFolderRunWithNoFolderIsNothing() {
        bundles.write(bundle)
        states.write(AutoBackupState(drive = DriveDestinationState("a@example.com")))
        assertEquals(RunOutcome.NOTHING, run().go())
    }

    @Test
    fun aDriveRunRecordsItsOutcomeOnTheDriveAndLeavesTheFolderAlone() {
        bundles.write(bundle)
        val drive = DriveDestinationState("a@example.com", pending = PendingUpload("x", "https://u", 9))
        states.write(AutoBackupState(BackupInterval.DAILY, folder, drive))
        val dest = Dest()
        assertEquals(RunOutcome.DONE, runDrive { dest }.go())
        val now = states.read()
        assertEquals(folder, now.folder)
        val d = assertNotNull(now.drive)
        assertEquals(2, d.itemsThere)
        assertEquals(5_000L, d.lastSuccessAt)
        assertNull(d.lastProblem)
        assertNull(d.pending, "a finished copy has nothing left to go on with")
        assertTrue(bundle.head.contentEquals(dest.map["head"]))

        assertEquals(RunOutcome.FAILED, runDrive { Dest(failWith = Problem.SIGNED_OUT) }.go())
        assertEquals(Problem.SIGNED_OUT, states.read().drive?.lastProblem)
        assertEquals(folder, states.read().folder)
    }

    @Test
    fun aDriveRunForAnotherAccountMeanwhileLeavesTheNewAccountAlone() {
        bundles.write(bundle)
        states.write(AutoBackupState(drive = DriveDestinationState("a@example.com")))
        val newer = AutoBackupState(drive = DriveDestinationState("b@example.com"))
        runDrive { Dest(onPut = { states.write(newer) }) }.go()
        assertEquals(newer, states.read())
    }

    @Test
    fun folderAndDriveRunsDoNotBlockEachOther() {
        bundles.write(bundle)
        states.write(AutoBackupState(BackupInterval.DAILY, folder, DriveDestinationState("a@example.com")))
        var folderOutcome: RunOutcome? = null
        var driveAgain: RunOutcome? = null
        lateinit var drive: BackupRun
        var puts = 0
        drive = runDrive {
            Dest(onPut = {
                puts++
                if (puts == 1) {
                    // The Drive run is blocked inside put: a folder run still goes ahead, a second Drive run does not.
                    folderOutcome = run().go()
                    driveAgain = drive.go()
                }
            })
        }
        assertEquals(RunOutcome.DONE, drive.go())
        assertEquals(RunOutcome.DONE, folderOutcome)
        assertEquals(RunOutcome.BUSY, driveAgain)
    }

    @Test
    fun theProgressIsKeptPerKind() {
        bundles.write(bundle)
        states.write(AutoBackupState(BackupInterval.DAILY, folder, DriveDestinationState("a@example.com")))
        val drive = mutableListOf<Pair<Int, Int>?>()
        val folderSeen = mutableListOf<Pair<Int, Int>?>()
        runDrive {
            Dest(onPut = {
                drive += RunProgress.copying(DestinationKind.DRIVE)
                folderSeen += RunProgress.copying(DestinationKind.FOLDER)
            })
        }.go()
        assertEquals(1 to 2, drive.last(), "the Drive run's own progress")
        assertTrue(folderSeen.all { it == null }, "a Drive run never shows as the folder's progress")
        assertNull(RunProgress.copying(DestinationKind.DRIVE))
        assertNull(RunProgress.copying(DestinationKind.FOLDER))
    }

    @Test
    fun aDestinationThatHoldsTheHeadIsNotAskedToPutItAgain() {
        set()
        val dest = object : Dest(map = mutableMapOf("head" to bundle.head.copyOf())) {
            override fun holdsHead(head: ByteArray) = head.contentEquals(map["head"])
            override fun putHead(head: RandomAccessSource) = error("the head is already there")
        }
        assertEquals(RunOutcome.DONE, run { dest }.go())
        assertEquals(4L, states.read().folder?.headGenerationThere)
    }

    @Test
    fun aHoldsHeadThatThrowsCountsAsFalse() {
        set()
        val dest = object : Dest() {
            override fun holdsHead(head: ByteArray): Boolean = throw DestinationException(Problem.UNREACHABLE)
        }
        assertEquals(RunOutcome.DONE, run { dest }.go())
        assertTrue(bundle.head.contentEquals(dest.map["head"]), "the head was put as usual")
    }

    @Test
    fun aFirstProblemSetsProblemSince() {
        set()
        assertEquals(RunOutcome.FAILED, run { Dest(failWith = Problem.UNREACHABLE) }.go())
        assertEquals(5_000L, states.read().folder?.problemSince)

        bundles.write(bundle)
        states.write(AutoBackupState(drive = DriveDestinationState("a@example.com")))
        clock = 6_000L
        assertEquals(RunOutcome.FAILED, runDrive { Dest(failWith = Problem.SIGNED_OUT) }.go())
        assertEquals(6_000L, states.read().drive?.problemSince)
    }

    @Test
    fun aLaterProblemKeepsIt() {
        set()
        run { Dest(failWith = Problem.UNREACHABLE) }.go()
        clock = 9_000L
        run { Dest(failWith = Problem.UNREACHABLE) }.go()
        assertEquals(5_000L, states.read().folder?.problemSince, "the same problem goes on")
        clock = 12_000L
        run { Dest(failWith = Problem.FULL) }.go()
        val f = assertNotNull(states.read().folder)
        assertEquals(Problem.FULL, f.lastProblem)
        assertEquals(5_000L, f.problemSince, "another kind of problem, still no success")

        // A problem written before P10.9 has no time; it starts counting at the next failure.
        states.write(AutoBackupState(drive = DriveDestinationState("a@example.com", lastProblem = Problem.FAILED)))
        runDrive { Dest(failWith = Problem.FAILED) }.go()
        assertEquals(12_000L, states.read().drive?.problemSince)
        clock = 20_000L
        runDrive { Dest(failWith = Problem.FAILED) }.go()
        assertEquals(12_000L, states.read().drive?.problemSince)
    }

    @Test
    fun successClearsIt() {
        set(folder.copy(lastProblem = Problem.FULL, problemSince = 1_000L))
        assertEquals(RunOutcome.DONE, run().go())
        val f = assertNotNull(states.read().folder)
        assertNull(f.lastProblem)
        assertEquals(0L, f.problemSince)

        states.write(AutoBackupState(drive = DriveDestinationState("a@example.com", lastProblem = Problem.FULL, problemSince = 1_000L)))
        assertEquals(RunOutcome.DONE, runDrive().go())
        assertEquals(0L, states.read().drive?.problemSince)
    }

    @Test
    fun stoppedLeavesIt() {
        set(folder.copy(lastProblem = Problem.UNREACHABLE, problemSince = 1_000L))
        var puts = 0
        assertEquals(RunOutcome.STOPPED, run { Dest(onPut = { puts++ }) }.go(stop = { puts >= 1 }))
        val f = assertNotNull(states.read().folder)
        assertEquals(Problem.UNREACHABLE, f.lastProblem)
        assertEquals(1_000L, f.problemSince)

        // And a stop with no problem before starts no clock.
        set(folder)
        puts = 0
        run { Dest(onPut = { puts++ }) }.go(stop = { puts >= 1 })
        assertEquals(0L, states.read().folder?.problemSince)
    }

    // ---- P10.9f: the set from before a restore ----

    private val oldHex = "00112233445566778899aabbccddeeff"
    private val fake = com.cairnlabs.core.backup.drive.FakeDrive()
    private val driveClient = com.cairnlabs.core.backup.drive.DriveClient(
        com.cairnlabs.core.backup.drive.DriveHttp(fake) { true },
        object : com.cairnlabs.core.backup.drive.DriveTokens {
            override fun get() = "tok"
            override fun refresh(old: String) = "tok"
        },
        { }, { 0.5 },
    )
    private val currentHex get() = com.cairnlabs.core.format.v2.BackupSetV1.folderName(bundle.setId)

    private fun realDrive() = com.cairnlabs.core.backup.drive.DriveDestination(driveClient, currentHex, { null }, { }, { false })

    /** The old set on Drive: two folders of its name (P10.8 decision 11), with files in them. */
    private fun oldSetOnDrive(): List<String> {
        val a = fake.seedFolder(oldHex)
        val b = fake.seedFolder(oldHex)
        fake.seed(a, "head", ByteArray(10))
        fake.seed(a, pieceNames[0].first, ByteArray(10))
        return listOf(a, b)
    }

    private fun stateWithOld(old: OldDriveSet, driveAccount: String = "a@example.com") {
        bundles.write(bundle)
        states.write(AutoBackupState(drive = DriveDestinationState(driveAccount), oldDriveSet = old))
    }

    @Test
    fun theRunRemovesTheOldSetBeforeCopying() {
        val old = oldSetOnDrive()
        stateWithOld(OldDriveSet("A@example.com", oldHex, removing = true))
        assertEquals(RunOutcome.DONE, runDrive { realDrive() }.go())
        assertTrue(old.none { fake.exists(it) }, "every folder of the old set's name is gone")
        assertNull(states.read().oldDriveSet, "and the state no longer names it")
        assertNotNull(driveClient.findFolder(currentHex), "the new set was copied")
        assertEquals(2, states.read().drive?.itemsThere)
        // The old folders went before anything was uploaded.
        val firstDelete = fake.sent.indexOfFirst { it.method == "DELETE" }
        val firstUpload = fake.sent.indexOfFirst { it.method == "POST" }
        assertTrue(firstDelete in 0 until firstUpload, "delete at $firstDelete, first upload at $firstUpload")

        // Not marked yet: nothing is removed.
        val again = oldSetOnDrive()
        states.update { it.copy(oldDriveSet = OldDriveSet("a@example.com", oldHex)) }
        runDrive { realDrive() }.go()
        assertTrue(again.all { fake.exists(it) })
        assertEquals(OldDriveSet("a@example.com", oldHex), states.read().oldDriveSet)
    }

    @Test
    fun aFailedRemovalTriesAgain() {
        val old = oldSetOnDrive()
        stateWithOld(OldDriveSet("a@example.com", oldHex, removing = true))
        fake.failNext(1, 403, "forbidden") // the old set's lookup is refused
        assertEquals(RunOutcome.DONE, runDrive { realDrive() }.go(), "the copy goes ahead")
        assertTrue(old.all { fake.exists(it) })
        assertEquals(OldDriveSet("a@example.com", oldHex, removing = true), states.read().oldDriveSet, "still marked")
        assertNull(states.read().drive?.lastProblem, "a failed removal is not the copy's problem")

        assertEquals(RunOutcome.DONE, runDrive { realDrive() }.go())
        assertTrue(old.none { fake.exists(it) }, "the next run removes it")
        assertNull(states.read().oldDriveSet)
    }

    /** Review Focus 5: never the set being copied, never on another account. */
    @Test
    fun theCurrentSetIsNeverRemoved() {
        stateWithOld(OldDriveSet("a@example.com", currentHex, removing = true))
        assertEquals(RunOutcome.DONE, runDrive { realDrive() }.go())
        val folder = assertNotNull(driveClient.findFolder(currentHex), "the current set is there")
        assertEquals(5, driveClient.list(folder).size, "the head and four pieces")
        assertNull(states.read().oldDriveSet, "a mark naming the current set is dropped")
        assertTrue(fake.sent.none { it.method == "DELETE" })
        // The destination refuses it too.
        kotlin.test.assertFailsWith<IllegalArgumentException> { realDrive().deleteSetNamed(currentHex) }
        kotlin.test.assertFailsWith<IllegalArgumentException> { realDrive().deleteSetNamed("not-hex") }

        // Another account: the old set stays and stays marked.
        val old = oldSetOnDrive()
        states.update { it.copy(oldDriveSet = OldDriveSet("b@example.com", oldHex, removing = true)) }
        runDrive { realDrive() }.go()
        assertTrue(old.all { fake.exists(it) })
        assertEquals(OldDriveSet("b@example.com", oldHex, removing = true), states.read().oldDriveSet)

        // A Drive copy being deleted never removes the old set either.
        states.update { it.copy(drive = it.drive!!.copy(deleting = true, deletingSetHex = currentHex), oldDriveSet = OldDriveSet("a@example.com", oldHex, removing = true)) }
        runDrive { realDrive() }.go()
        assertTrue(old.all { fake.exists(it) })
    }

    // ---- P35.13: who gives Google's access back after the copy is deleted ----

    private fun deletingDrive(revoke: Boolean) {
        stateWithOld(OldDriveSet("a@example.com", oldHex))
        assertEquals(RunOutcome.DONE, runDrive { realDrive() }.go(), "a copy to delete")
        states.update {
            it.copy(drive = it.drive!!.copy(deleting = true, deletingSetHex = currentHex, revokeAfterDelete = revoke), oldDriveSet = null)
        }
    }

    @Test
    fun theAccessIsGivenBackOnlyWhenNoOtherPhoneUsedTheSet() {
        deletingDrive(revoke = true)
        val alone = runDrive { realDrive() }
        assertEquals(RunOutcome.DONE, alone.go())
        assertEquals("a@example.com", alone.accountToRevoke)
        assertNull(states.read().drive)

        deletingDrive(revoke = false)
        val shared = runDrive { realDrive() }
        assertEquals(RunOutcome.DONE, shared.go())
        assertNull(shared.accountToRevoke)
        assertNull(states.read().drive)
    }

    @Test
    fun aDeleteOvertakenByAnEraseOrByDriveTurnedOnAgainGivesNothingBack() {
        deletingDrive(revoke = true)
        val erased = runDrive { states.delete(); realDrive() } // a duress unlock while the last request is out
        assertEquals(RunOutcome.DONE, erased.go())
        assertNull(erased.accountToRevoke)
        assertNull(states.read().drive)

        deletingDrive(revoke = true)
        val fresh = DriveDestinationState("a@example.com")
        val onAgain = runDrive { states.update { it.copy(drive = fresh) }; realDrive() }
        assertEquals(RunOutcome.DONE, onAgain.go())
        assertNull(onAgain.accountToRevoke)
        assertEquals(fresh, states.read().drive, "the new set-up is left alone")
    }

    // ---- P12.3c K1: a run whose list the vault has moved past keeps the last whole restore point ----

    private val gone = "11111111111111111111111111111111.blob"
    private val w = "22222222222222222222222222222222.blob"
    private val oldHead = byteArrayOf(9, 9, 9)

    /** The bundle plus one piece the phone no longer has (X, replaced by an edit); the folder holds W and an old head. */
    private fun k1(): Pair<SealedBundle, Dest> {
        val withGone = SealedBundle(bundle.setId, bundle.headGeneration, bundle.head, bundle.pieces + Piece(gone, 4))
        bundles.write(withGone)
        states.write(AutoBackupState(BackupInterval.DAILY, folder))
        return withGone to Dest(mutableMapOf("head" to oldHead, w to byteArrayOf(1, 2)))
    }

    private fun k1Run(dest: Dest, ahead: () -> Boolean) =
        BackupRun(DestinationKind.FOLDER, bundles, states, { _, _, _ -> dest }, ::open, openVaultIsAhead = ahead) { clock }

    @Test
    fun k1AHeldRunKeepsTheOldHeadAndWAndRecordsNoSuccess() {
        val (_, dest) = k1()
        assertEquals(RunOutcome.HELD, k1Run(dest) { true }.go())
        assertTrue(dest.map.getValue("head").contentEquals(oldHead), "the head is not moved")
        assertTrue(w in dest.map, "W, the only version the folder has, stays")
        assertEquals(4, pieceNames.count { (n, _) -> n in dest.map }, "the new pieces went as extras")
        val f = assertNotNull(states.read().folder)
        assertEquals(0L, f.lastSuccessAt, "never \"Backed up just now\"")
        assertEquals(5_000L, f.lastAttemptAt)
        assertNull(f.lastProblem, "and no problem either")
        assertEquals(WorkAnswer.SUCCESS, workResultFor(RunOutcome.HELD, startedFromApp = true), "the next lock queues the next run")
    }

    @Test
    fun k1ABundleSealedDuringTheRunHoldsItToo() {
        val (withGone, _) = k1()
        val newer = SealedBundle(withGone.setId, withGone.headGeneration + 1, random.nextBytes(200), bundle.pieces)
        val dest = object : Dest(mutableMapOf("head" to oldHead, w to byteArrayOf(1, 2)), onPut = { bundles.write(newer) }) {}
        assertEquals(RunOutcome.HELD, k1Run(dest) { false }.go(), "a lock sealed while the run copied: its list is out of date")
        assertTrue(w in dest.map)
    }

    @Test
    fun k1WithTheListUpToDateAGonePieceIsReallyGoneAndTheRunMovesOn() {
        val (_, dest) = k1()
        assertEquals(RunOutcome.DONE, k1Run(dest) { false }.go())
        assertTrue(dest.map.getValue("head").contentEquals(bundle.head))
        assertFalse(w in dest.map, "as before: the backup never stalls on a piece that is gone for good")
        assertEquals(5_000L, assertNotNull(states.read().folder).lastSuccessAt)
    }

    /** P35.11: the first whole copy asks the open vault to sync, so this phone is in the set at once; a failed one does not. */
    @Test
    fun aWholeDriveCopyAsksTheOpenVaultToSync() {
        var asked = 0
        DriveTurn.onFirstCopy = { asked++; DriveTurn.forSync { } }
        try {
            set()
            states.write(AutoBackupState(drive = DriveDestinationState("a@example.com")))
            assertEquals(RunOutcome.UNREACHED, runDrive { Dest(failWith = Problem.FAILED) }.go(), "an after-lock run tries again")
            assertEquals(0, asked)
            assertEquals(RunOutcome.DONE, runDrive().go())
            assertEquals(1, asked)
            DriveTurn.forSync { assertEquals(RunOutcome.BUSY, runDrive().go()) }
            assertEquals(1, asked, "a run that gave way asks nothing")
        } finally {
            DriveTurn.onFirstCopy = null
        }
    }

    /** P35.10: the keyless run deletes what its list does not name, so it never works beside the open vault's sync. */
    @Test
    fun aDriveRunGivesWayToASync() {
        DriveTurn.forSync {
            assertEquals(RunOutcome.BUSY, runDrive().run({ false }) { _, _ -> })
        }
        assertFalse(DriveTurn.taken)
        assertTrue(DriveTurn.forRun { true } == true)
    }
}
