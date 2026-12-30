package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.engine.v2.ItemOnlyInBackupException
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.OpenedItemV2
import com.cairnlabs.core.engine.v2.TestDrive
import com.cairnlabs.core.engine.v2.TestFolder
import com.cairnlabs.core.engine.v2.TestSource
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.VaultSyncOutcome
import com.cairnlabs.core.engine.v2.awayItems
import com.cairnlabs.core.engine.v2.isArriving
import com.cairnlabs.core.engine.v2.listedItems
import com.cairnlabs.core.engine.v2.openWhileArriving
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SharedDisk
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.io.hostDirectorySync
import com.cairnlabs.core.media.DecryptingReader
import com.cairnlabs.core.sync.SyncNames
import java.nio.file.Files
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val ACCOUNT = "a@example.com"
private const val TREE = "content://tree/1"
private const val GB = 1024L * 1024 * 1024
private const val PIECE = ContainerV2.CHUNK_SIZE
private const val SEALED = ContainerV2.SEALED_CHUNK_BYTES

/**
 * docs/HANDOFF_STEP_6.md: a video that is only in a backup is watched while it comes. The fetch and the player run on threads of their own, as on a phone;
 * [Player] reads as Media3 does: one thread, interrupted by a jump. The switch is on here only.
 */
class PlayWhileDownloadingTest {

    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private val noBackup = MemoryFileSystem()
    private val states = AutoBackupStateStore(noBackup)
    private val bundles = BackupSetStore(noBackup)
    private val sets = BackupSets(bundles, clock = now, folderNow = { states.read().folder?.treeUri }, driveNow = { states.read().drive?.deleting == false })
    private val folders = HashMap<String, TestFolder>()
    private fun folder(hex: String) = folders.getOrPut(hex) { TestFolder() }
    private val holds = FolderHolds(sets, states) { _, id -> folder(ObjectId.of(id).toHex()) }

    private val drive = TestDrive()

    @Volatile
    private var net = PhoneConditions(connected = true, unmetered = true, batteryLow = false)
    private val sync = DeviceSync(sets, states, { _, _, _ -> drive }, { SyncDevice("A", SyncDevice.ANDROID, 0, 0) }, now, null, network = { net })

    private val disk = SharedDisk()
    private var seeds = 1
    private val contents = HashMap<ObjectId, ByteArray>()

    /** Everything that is asked of Drive since the video was freed: the calls, and each part's place and length. */
    private val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val asked = java.util.Collections.synchronizedList(mutableListOf<Pair<Long, Int>>())

    /** How many parts Drive may still give; each waits for its turn. */
    private val parts = Semaphore(0)

    /** Another thing that happens before a request. Throws for a failure. */
    @Volatile
    private var onRequest: (call: String) -> Unit = {}

    /** What the way does to the part from a place in the file. */
    @Volatile
    private var onTheWay: (at: Long, bytes: ByteArray) -> Unit = { _, _ -> }

    /** Of the phone's clock, for how long a request took. */
    private val clock = AtomicLong()

    private val pool = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
    private val mainThread = Any()
    private var cloud: CloudOpen? = null

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @AfterTest
    fun tearDown() {
        parts.release(100_000)
        onMain { cloud?.close() }
        pool.shutdownNow()
    }

    private fun <R> onMain(block: () -> R): R = synchronized(mainThread, block)

    private fun UnlockedVaultV2.add(size: Int, kind: Long = ItemV2.MEDIA_VIDEO): ItemV2 {
        // No pattern that comes again: a piece in another's place would be seen.
        val bytes = Random(seeds++).nextBytes(size)
        return addItem(NewItemV2(kind, "video/mp4", 1, ms, width = 1920, height = 1080, durationMs = 60_000, originalName = "a.mp4"), TestVaultsV2.source(bytes), TestVaultsV2.content(300))
            .also { contents[it.id] = bytes }
    }

    /** A vault with videos of [sizes], all on Drive and the first only there. */
    private fun away(vararg sizes: Int, on: VaultFileSystem = disk): Pair<UnlockedVaultV2, ItemV2> {
        val v = TestVaultsV2.create(on)
        v.syncClock = now
        sets.afterUnlock(v)
        sizes.forEach { v.add(it) }
        states.update { it.copy(drive = DriveDestinationState(ACCOUNT, qualityAsked = true)) }
        sets.startSet(v)
        assertIs<VaultSyncOutcome.Synced>(sync.run(v))
        val a = v.manifest.items[0]
        ms += 1000
        assertEquals(setOf(a.id), sync.takeOffPhone(v, listOf(a.id)).freed)
        listen()
        return v to a
    }

    private fun listen() {
        drive.before = { call, _ ->
            calls += call
            if (call == "readRange") assertTrue(parts.tryAcquire(30, TimeUnit.SECONDS), "nobody let the part through")
            onRequest(call)
        }
        drive.gives = { _, bytes ->
            val at = drive.parts.last().second
            asked += at to bytes.size
            onTheWay(at, bytes)
        }
    }

    private fun cloudOf(v: UnlockedVaultV2, arriving: (String) -> FileSource? = { null }): CloudOpen =
        assertNotNull(
            CloudOpen.of(
                v, sync, holds, states, worker = { pool.execute(it) }, main = { task -> onMain(task) }, arriving = arriving, on = true,
                waits = PlayWaits(look = 5, first = 5, most = 20), clock = clock::get,
            ),
        ).also { cloud = it }

    private fun CloudOpen.now(): CloudState? = onMain { state }

    private fun waitFor(what: String, seconds: Int = 20, so: () -> Boolean) {
        val until = System.nanoTime() + seconds * 1_000_000_000L
        while (!so()) {
            assertTrue(System.nanoTime() < until, "waited for: $what; it is ${onMain { cloud?.state }}")
            Thread.sleep(2)
        }
    }

    private fun CloudOpen.play(a: ItemV2, first: Int = 1) {
        parts.release(first)
        onMain { openToPlay(a) }
        waitFor("the first piece") { now() is CloudState.Playing || now() is CloudState.Shown }
    }

    /** One video in the player, as `ExoVideoEngine` reads it. */
    private inner class Player(v: UnlockedVaultV2, item: ItemV2) {
        private var opened: OpenedItemV2? = v.openWhileArriving(item.id)
        val whileArriving = opened != null
        private val content = contents.getValue(item.id)
        private var reader = DecryptingReader(opened ?: v.openItem(item.id))

        private var closed = false

        /** As `SharedReader.get`: one at a time with [close], and nothing opens after it. */
        private val get = {
            synchronized(this) {
                check(!closed) { "closed" }
                if (opened?.isClosed == true) {
                    opened = v.openWhileArriving(item.id)
                    reader = DecryptingReader(opened ?: v.openItem(item.id))
                }
                reader
            }
        }

        /** Reads on another thread, and compares each byte with the video's. */
        fun reads(from: Int, length: Int): Future<*> = pool.submit {
            val into = ByteArray(10_000)
            var at = from
            while (at < minOf(from + length, content.size)) {
                val n = get().readAt(at.toLong(), into, 0, minOf(into.size, from + length - at))
                assertTrue(n > 0)
                assertContentEquals(content.copyOfRange(at, at + n), into.copyOf(n), "at $at")
                at += n
            }
        }

        fun has(from: Int, length: Int) { reads(from, length).get(20, TimeUnit.SECONDS) }
        fun all() = has(0, content.size)

        /** The order of `SharedReader.close`. */
        fun close() = synchronized(this) { closed = true; opened?.close(); reader.close() }
    }

    private fun Future<*>.waits() {
        Thread.sleep(60)
        assertFalse(isDone, "it did not wait")
    }

    private fun Future<*>.done() { get(20, TimeUnit.SECONDS) }

    /** Ends with a failure, soon. */
    private fun Future<*>.fails(): Throwable = assertNotNull(assertFailsWith<ExecutionException> { get(5, TimeUnit.SECONDS) }.cause)

    private fun tmp(on: VaultFileSystem = disk) = on.list("vault/tmp")
    private fun name(a: ItemV2) = SyncNames.blob(a.id)
    private fun total(a: ItemV2) = ContainerV2.containerSize(ItemKind.BLOB, a.plaintextSize)
    private fun placeOf(piece: Int) = ContainerV2.HEADER_BYTES + piece.toLong() * SEALED

    private fun assertStillAway(v: UnlockedVaultV2, a: ItemV2) = assertTrue(a.id in v.manifest.listedItems() && a.id in v.awayItems() && !v.hasContainer(a.id))

    // ---- An ordinary video ---------------------------------------------------------------------------------

    @Test
    fun aVideoOnThePhonePlaysAsBefore() {
        val (v, a) = away(300_000, 700_000)
        val b = v.manifest.items[1]
        assertNull(v.openWhileArriving(b.id))
        assertFalse(v.isArriving(b.id))
        val c = cloudOf(v)
        c.play(a)
        val player = Player(v, b)
        assertFalse(player.whileArriving)
        player.has(600_000, 100_000)
        player.has(0, 200_000)
        player.all()
        player.close()
        // Asked to play one that is here: nothing is fetched, and the file here is what plays.
        calls.clear()
        onMain { c.openToPlay(b) }
        waitFor("kept") { c.now() is CloudState.Kept }
        assertFalse(v.isArriving(b.id))
        Player(v, b).run { assertFalse(whileArriving); all(); close() }
        assertTrue("readRange" !in calls)
        assertEquals(emptyList(), tmp())
        v.lock()
    }

    // ---- Slow internet ----------------------------------------------------------------------------------------

    @Test
    fun onSlowInternetItPlaysWhatIsHereAndWaitsForTheRest() {
        val (v, a) = away(3_000_000)
        val c = cloudOf(v)
        c.play(a)
        val state = assertIs<CloudState.Playing>(c.now())
        assertEquals(total(a), state.total)
        assertNull(state.why)
        val player = Player(v, a)
        assertTrue(player.whileArriving)
        player.has(0, 2 * PIECE)
        assertEquals(1, asked.size, "two pieces are enough to begin")
        val next = player.reads(2 * PIECE, 5 * PIECE)
        var let = 1
        while (!next.isDone) {
            next.waits()
            assertIs<CloudState.Playing>(c.now())
            parts.release()
            let++
            waitFor("part $let") { asked.size >= let }
            Thread.sleep(40)
        }
        next.done()
        assertIs<CloudState.Playing>(c.now(), "it is not whole yet")
        parts.release(1000)
        waitFor("all of it") { c.now() is CloudState.Shown }
        player.all()
        player.close()
        // Every byte came once, and nothing was listed.
        assertEquals(total(a), asked.sumOf { it.second.toLong() })
        assertFalse("list" in calls)
        assertContentEquals(contents.getValue(a.id), TestVaultsV2.readAll(v, a))
        assertStillAway(v, a)
        onMain { c.close() }
        waitFor("the file is gone") { tmp().isEmpty() }
        v.lock()
    }

    @Test
    fun aPartIsAsLargeAsTheInternetIsFast() {
        val (v, a) = away(12_000_000)
        val c = cloudOf(v)
        parts.release(1000)
        val took = java.util.concurrent.atomic.AtomicInteger(100)
        onRequest = { if (it == "readRange") clock.addAndGet(took.get().toLong()) }
        onTheWay = { at, _ -> if (at > 9_000_000) took.set(5_000) }
        c.play(a)
        waitFor("whole") { c.now() is CloudState.Shown }
        val sizes = asked.map { (it.second + SEALED - 1) / SEALED }
        assertEquals(listOf(3, 4, 8, 16, 32, 64), sizes.take(6), "the first is two pieces and the head: $sizes")
        assertTrue(sizes.all { it <= 64 })
        v.lock()
    }

    // ---- Jumping ahead -------------------------------------------------------------------------------------------

    @Test
    fun aJumpIsFetchedFirst() {
        val (v, a) = away(6_000_000)
        val c = cloudOf(v)
        c.play(a)
        val player = Player(v, a)
        val waiting = player.reads(40 * PIECE, PIECE)
        waiting.waits()
        // The one that was asked for before the jump comes, then the place that was jumped to.
        parts.release(2)
        waiting.done()
        assertEquals(placeOf(40), asked[2].first)
        assertEquals(3, asked.size)
        // On from there, not back to the start.
        val on = player.reads(41 * PIECE, 6 * PIECE)
        parts.release(2)
        on.done()
        assertTrue(asked.drop(3).all { it.first >= placeOf(41) }, "$asked")
        // Back to what is here: nothing is waited for.
        player.has(0, 2 * PIECE)
        // The end first, as a video with its list there: then the start.
        val end = player.reads(contents.getValue(a.id).size - 100, 100)
        parts.release(3)
        end.done()
        // The gaps are filled last, and each byte came once.
        parts.release(1000)
        waitFor("whole") { c.now() is CloudState.Shown }
        assertEquals(total(a), asked.sumOf { it.second.toLong() })
        player.all()
        player.close()
        v.lock()
    }

    /** Media3 interrupts its loading thread to jump. What was read just before can be read again. */
    @Test
    fun aJumpEndsTheWaitBeforeItAtOnce() {
        val (v, a) = away(6_000_000)
        val c = cloudOf(v)
        c.play(a)
        val player = Player(v, a)
        repeat(3) {
            // The piece before it is in the reader's hand when the wait is ended.
            player.has(PIECE, 100)
            val stuck = player.reads(PIECE, 60 * PIECE)
            stuck.waits()
            stuck.cancel(true)
            player.has(PIECE + 50, 1_000)
            player.has(0, 2 * PIECE)
        }
        parts.release(1000)
        waitFor("whole") { c.now() is CloudState.Shown }
        player.all()
        player.close()
        v.lock()
    }

    // ---- Internet lost --------------------------------------------------------------------------------------------------

    @Test
    fun whenTheInternetGoesWhatCameStaysAndItGoesOnByItself() {
        val (v, a) = away(3_000_000)
        val c = cloudOf(v)
        c.play(a, first = 2)
        waitFor("two parts") { (c.now() as CloudState.Playing).got > 5 * PIECE }
        val player = Player(v, a)
        onRequest = { if (!net.connected) throw DestinationException(Problem.UNREACHABLE) }
        net = PhoneConditions(connected = false, unmetered = false, batteryLow = false)
        parts.release(1000)
        waitFor("it is said") { (c.now() as? CloudState.Playing)?.why == CloudReason.NoInternet }
        val here = asked.toList()
        val before = calls.size
        player.has(0, 5 * PIECE)
        val waiting = player.reads(5 * PIECE, 20 * PIECE)
        waiting.waits()
        assertEquals(before, calls.size, "nothing is asked for without internet")
        assertEquals(CloudReason.NoInternet, assertIs<CloudState.Playing>(c.now()).why)
        // Only mobile data comes back, which the owner did not allow.
        net = PhoneConditions(connected = true, unmetered = false, batteryLow = false)
        waitFor("no Wi-Fi") { (c.now() as? CloudState.Playing)?.why == CloudReason.WaitsForWifi(a.plaintextSize) }
        waiting.waits()
        assertEquals(before, calls.size)
        net = PhoneConditions(connected = true, unmetered = true, batteryLow = false)
        waiting.done()
        waitFor("whole") { c.now() is CloudState.Shown }
        player.all()
        player.close()
        val came = asked.drop(here.size)
        assertEquals(total(a), here.sumOf { it.second.toLong() } + came.sumOf { it.second.toLong() }, "nothing came twice")
        v.lock()
    }

    @Test
    fun aDriveThatDoesNotAnswerIsAskedAgainWithPauses() {
        val (v, a) = away(1_000_000)
        val c = cloudOf(v)
        c.play(a)
        val player = Player(v, a)
        onRequest = { throw DestinationException(Problem.UNREACHABLE) }
        parts.release(1000)
        waitFor("it is said") { (c.now() as? CloudState.Playing)?.why == CloudReason.DriveNotAnswering }
        val waiting = player.reads(3 * PIECE, PIECE)
        waiting.waits()
        onRequest = {}
        waiting.done()
        waitFor("whole") { c.now() is CloudState.Shown }
        player.all()
        assertEquals(listOf(5L, 10L, 20L, 20L), (0..3).map { PlayWaits(look = 5, first = 5, most = 20).after(it) })
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L), (0..5).map { PlayWaits().after(it) })
        v.lock()
    }

    /** What the owner has to do something about does not keep the player waiting for ever, and what came is not fetched again. */
    @Test
    fun aSignInOnTheWayEndsTheWaitAndTheNextTryGoesOn() {
        val (v, a) = away(1_500_000)
        val c = cloudOf(v)
        c.play(a, first = 2)
        waitFor("two parts") { (c.now() as CloudState.Playing).got > 5 * PIECE }
        val player = Player(v, a)
        val waiting = player.reads(10 * PIECE, PIECE)
        onRequest = { throw DestinationException(Problem.SIGNED_OUT) }
        parts.release(1000)
        waiting.fails()
        waitFor("it is said") { (c.now() as? CloudState.Playing)?.why == CloudReason.SignIn(ACCOUNT) }
        player.has(0, 5 * PIECE)
        val calledBy = calls.size
        Thread.sleep(80)
        assertEquals(calledBy, calls.size, "it does not try by itself")
        onRequest = {}
        onMain { c.openToPlay(a) }
        waitFor("whole") { c.now() is CloudState.Shown }
        player.all()
        assertEquals(total(a), asked.sumOf { it.second.toLong() })
        // Drive turned off on the way: nothing is asked for from then on.
        player.close()
        v.lock()
    }

    @Test
    fun aDriveTurnedOffOnTheWayIsNotAskedAgain() {
        val (v, a) = away(1_500_000)
        val c = cloudOf(v)
        c.play(a)
        onRequest = { states.update { it.copy(drive = null) }; throw DestinationException(Problem.FAILED) }
        parts.release(1000)
        waitFor("it is said") { (c.now() as? CloudState.Playing)?.why == CloudReason.DriveOff }
        val before = calls.size
        Thread.sleep(80)
        assertEquals(before, calls.size)
        v.lock()
    }

    @Test
    fun anotherAccountOnTheWayIsNotAskedForIt() {
        val (v, a) = away(1_500_000)
        val c = cloudOf(v)
        c.play(a)
        waitFor("the second is asked for") { calls.count { it == "readRange" } == 2 }
        states.update { it.copy(drive = it.drive!!.copy(account = "b@example.com")) }
        parts.release(1000)
        waitFor("it is said") { (c.now() as? CloudState.Playing)?.why == CloudReason.OtherAccount(ACCOUNT) }
        assertEquals(2, calls.count { it == "readRange" })
        v.lock()
    }

    // ---- A damaged piece ------------------------------------------------------------------------------------------------------

    @Test
    fun aPieceSpoiledOnTheWayIsAskedForOnceMore() {
        val (v, a) = away(1_000_000)
        val c = cloudOf(v)
        var spoiled = 0
        onTheWay = { at, bytes -> if (placeOf(5) in at until at + bytes.size && spoiled++ == 0) bytes[(placeOf(5) - at).toInt() + 77]++ }
        parts.release(1000)
        c.play(a)
        waitFor("whole") { c.now() is CloudState.Shown }
        assertEquals(2, spoiled)
        assertEquals(1, asked.count { it == placeOf(5) to SEALED }, "that one alone")
        assertContentEquals(contents.getValue(a.id), TestVaultsV2.readAll(v, a))
        v.lock()
    }

    @Test
    fun aDamagedPieceNeverPlaysAndTheOthersDo() {
        val (v, a) = away(1_500_000, 1_500_000)
        val good = drive.files.getValue(name(a)).copyOf()
        val other = drive.files.getValue(name(v.manifest.items[1]))
        fun piece(of: ByteArray, i: Int) = of.copyOfRange(placeOf(i).toInt(), minOf(placeOf(i) + SEALED, of.size.toLong()).toInt())
        fun with(i: Int, bytes: ByteArray) = good.copyOf().also { bytes.copyInto(it, placeOf(i).toInt()) }
        val last = a.plaintextSize.toInt() / PIECE
        val cases = mapOf(
            "changed by one bit" to with(9, piece(good, 9).also { it[40_000] = (it[40_000].toInt() xor 1).toByte() }),
            "another piece of the same video" to with(9, piece(good, 10)),
            "an earlier piece again" to with(9, piece(good, 8)),
            "the same piece of another video" to with(9, piece(other, 9)),
            "zeros" to with(9, ByteArray(SEALED)),
        )
        for ((what, bytes) in cases) {
            drive.files[name(a)] = bytes
            val c = cloudOf(v)
            parts.release(1000)
            c.play(a)
            waitFor(what) { (c.now() as? CloudState.Playing)?.why == CloudReason.Damaged }
            val player = Player(v, a)
            assertIs<VaultTamperedException>(player.reads(9 * PIECE, 10).fails(), what)
            assertIs<VaultTamperedException>(player.reads(8 * PIECE, 3 * PIECE).fails(), what)
            player.has(0, 9 * PIECE)
            player.has(10 * PIECE, 100 * PIECE)
            // It never counts as whole: nothing else can open, keep or share it.
            assertFailsWith<ItemOnlyInBackupException> { v.openItem(a.id) }
            onMain { c.keep() }
            assertStillAway(v, a)
            player.close()
            onMain { c.close() }
            waitFor("$what: the file is gone") { tmp().isEmpty() }
        }
        assertTrue(last > 20)
        // Two swapped: neither plays.
        drive.files[name(a)] = with(9, piece(good, 10)).also { piece(good, 9).copyInto(it, placeOf(10).toInt()) }
        val c = cloudOf(v)
        c.play(a)
        waitFor("swapped") { (c.now() as? CloudState.Playing)?.why == CloudReason.Damaged }
        val player = Player(v, a)
        player.reads(9 * PIECE, 10).fails()
        player.reads(10 * PIECE, 10).fails()
        player.has(11 * PIECE, PIECE)
        player.close()
        v.lock()
    }

    @Test
    fun aFileThatIsCutOffOrHasAnotherHeadDoesNotStart() {
        val (v, a) = away(1_500_000, 1_500_000)
        val good = drive.files.getValue(name(a)).copyOf()
        val other = drive.files.getValue(name(v.manifest.items[1]))
        val cases = mapOf(
            "the last byte is missing" to good.copyOf(good.size - 1),
            "the last piece is missing" to good.copyOf(placeOf((good.size - ContainerV2.HEADER_BYTES - 1) / SEALED).toInt()),
            "a piece too many" to good + good.copyOfRange(placeOf(1).toInt(), placeOf(2).toInt()),
            "another video" to other.copyOf(),
            "a changed key" to good.copyOf().also { it[ContainerV2.OFFSET_KEY_REGION + 30]++ },
            "empty" to ByteArray(0),
        )
        parts.release(1000)
        for ((what, bytes) in cases) {
            drive.files[name(a)] = bytes
            val c = cloudOf(v)
            onMain { c.openToPlay(a) }
            waitFor(what) { c.now() is CloudState.Stopped }
            assertEquals(CloudReason.Damaged, (c.now() as CloudState.Stopped).why, what)
            assertFalse(v.isArriving(a.id), what)
            assertEquals(emptyList(), tmp(), what)
        }
        v.lock()
    }

    // ---- The lock ----------------------------------------------------------------------------------------------------------------

    @Test
    fun aLockWhilePlayingEndsEverythingAtOnce() {
        val (v, a) = away(3_000_000)
        val c = cloudOf(v)
        c.play(a)
        val player = Player(v, a)
        player.has(0, 2 * PIECE)
        val waiting = player.reads(2 * PIECE, PIECE)
        waiting.waits()
        waitFor("a part is on its way") { calls.count { it == "readRange" } == 2 }
        val wrote = java.util.Collections.synchronizedList(mutableListOf<String>())
        val began = System.nanoTime()
        onMain { v.lock() }
        assertTrue(System.nanoTime() - began < 2_000_000_000, "a lock never waits for the internet")
        assertEquals(emptyList(), tmp())
        waiting.fails()
        assertNull(c.now())
        // The piece that the player had in its hand is gone too.
        player.reads(0, 10).fails()
        player.reads(2 * PIECE - 10, 5).fails()
        // The part that was on its way comes: nothing is written, and nothing more is asked for.
        disk.written = { path, _, _ -> wrote += path }
        parts.release(1000)
        Thread.sleep(150)
        assertEquals(2, calls.count { it == "readRange" })
        assertEquals(emptyList(), wrote.toList())
        assertEquals(emptyList(), tmp())
        player.close()
        onMain { c.close() }
        sets.locked(v)
        TestVaultsV2.open(disk).use { assertStillAway(it, a) }
    }

    @Test
    fun aLockWhileItWaitsForInternetOrIsAlmostWholeLeavesNothing() {
        val (v, a) = away(1_000_000)
        val c = cloudOf(v)
        c.play(a)
        onRequest = { throw DestinationException(Problem.UNREACHABLE) }
        parts.release(1000)
        waitFor("it waits") { (c.now() as? CloudState.Playing)?.why != null }
        onMain { v.lock() }
        assertEquals(emptyList(), tmp())
        val before = calls.size
        Thread.sleep(80)
        assertTrue(calls.size <= before + 1)
        sets.locked(v)
        // At every part, also the last: the lock comes while it is on its way.
        onRequest = {}
        val name = name(a)
        var at = 1
        while (true) {
            val again = TestVaultsV2.open(disk).also { it.syncClock = now }
            sets.afterUnlock(again)
            val b = cloudOf(again)
            calls.clear()
            var done = false
            val stop = at
            onRequest = { if (it == "readRange" && calls.count { c -> c == "readRange" } == stop) { onMain { again.lock() }; done = true } }
            onMain { b.openToPlay(a) }
            waitFor("locked or whole") { done || b.now() is CloudState.Shown }
            val whole = !done
            if (whole) onMain { again.lock() }
            waitFor("nothing is left of $name, part $at") { tmp().isEmpty() }
            Thread.sleep(20)
            assertEquals(emptyList(), tmp())
            onMain { b.close() }
            sets.locked(again)
            if (whole) break
            at++
        }
        assertTrue(at > 3, "$at")
    }

    // ---- What is on the disk --------------------------------------------------------------------------------------------------------

    /** Only the backup's own sealed bytes, each at its place, under a name that says nothing; and a piece is written only once it opened. */
    @Test
    fun onlySealedPiecesReachTheDisk() {
        val (v, a) = away(1_500_000)
        val sealed = drive.files.getValue(name(a)).copyOf()
        val content = contents.getValue(a.id)
        val written = java.util.Collections.synchronizedList(mutableListOf<Triple<String, Long, ByteArray>>())
        disk.written = { path, at, bytes -> written += Triple(path, at, bytes) }
        var spoil = true
        onTheWay = { at, bytes -> if (spoil && placeOf(7) in at until at + bytes.size) { bytes[(placeOf(7) - at).toInt()]++; spoil = false } }
        parts.release(1000)
        val c = cloudOf(v)
        c.play(a)
        val player = Player(v, a)
        player.has(1_000_000, 100_000)
        player.all()
        waitFor("whole") { c.now() is CloudState.Shown }
        player.close()
        assertTrue(written.isNotEmpty())
        for ((path, at, bytes) in written) {
            assertTrue(path.matches(Regex("vault/tmp/view-[0-9a-f]{32}\\.blob")) && a.id.toHex() !in path, path)
            if (bytes.any { it != 0.toByte() }) assertContentEquals(sealed.copyOfRange(at.toInt(), at.toInt() + bytes.size), bytes, "at $at")
        }
        assertContentEquals(sealed, disk.readBytes("vault/tmp/" + tmp().single()))
        // The pieces of the video itself are nowhere, whatever the file.
        val clear = String(content, 500_000, 32, Charsets.ISO_8859_1)
        for (path in disk.copy().allFiles()) assertFalse(clear in String(disk.readBytes(path), Charsets.ISO_8859_1), path)
        v.lock()
        assertEquals(emptyList(), tmp())
    }

    @Test
    fun aProcessThatDiesLeavesNothingForLong() {
        val (v, a) = away(1_500_000)
        val c = cloudOf(v)
        c.play(a, first = 2)
        waitFor("two parts") { (c.now() as CloudState.Playing).got > 5 * PIECE }
        val died = disk.copy()
        assertEquals(1, tmp(died).size)
        VaultStoreV2(died).launchSweep()
        assertEquals(emptyList(), tmp(died))
        TestVaultsV2.open(died).use { assertStillAway(it, a) }
        v.lock()
    }

    // ---- Closing, keeping, and everybody else ------------------------------------------------------------------------------------------

    @Test
    fun closingThePageLetsThePlayerGoAndTakesTheFile() {
        val (v, a) = away(1_500_000)
        for (how in listOf<(CloudOpen) -> Unit>({ it.close() }, { it.cancel() })) {
            val c = cloudOf(v)
            c.play(a)
            val player = Player(v, a)
            val waiting = player.reads(10 * PIECE, PIECE)
            waiting.waits()
            onMain { how(c) }
            waiting.fails()
            parts.release(1000)
            waitFor("the file is gone") { tmp().isEmpty() }
            assertFalse(v.isArriving(a.id))
            Thread.sleep(50)
            assertEquals(emptyList(), tmp())
            player.close()
            parts.drainPermits()
        }
        assertIs<CloudState.Preview>(assertNotNull(cloud).now(), "cancelled, the preview stays")
        assertStillAway(v, a)
        v.lock()
    }

    /** Whoever else reads an item would hang on the internet: a share, a check, another app. They are told what they are told today. */
    @Test
    fun onlyThePlayerReadsWhatIsStillArriving() {
        val (v, a) = away(1_500_000)
        val c = cloudOf(v)
        c.play(a)
        assertTrue(v.isArriving(a.id))
        assertFailsWith<ItemOnlyInBackupException> { v.openItem(a.id) }
        assertFalse(v.hasContainer(a.id))
        assertStillAway(v, a)
        parts.release(1000)
        waitFor("whole") { c.now() is CloudState.Shown }
        assertFalse(v.isArriving(a.id), "from here on it is an ordinary view copy")
        v.openItem(a.id).close()
        v.lock()
    }

    @Test
    fun keepingItWhileItPlaysFetchesNothingTwice() {
        val (v, a) = away(1_500_000)
        val c = cloudOf(v)
        c.play(a)
        val player = Player(v, a)
        onMain { c.keep() }
        assertIs<CloudState.Playing>(c.now())
        parts.release(1000)
        waitFor("kept") { c.now() is CloudState.Kept }
        player.all()
        assertEquals(total(a), asked.sumOf { it.second.toLong() })
        assertTrue(v.hasContainer(a.id) && a.id !in v.manifest.listedItems())
        onMain { c.close() }
        player.all()
        player.close()
        assertEquals(emptyList(), tmp())
        v.lock()
        sets.locked(v)
        TestVaultsV2.open(disk).use { assertContentEquals(contents.getValue(a.id), TestVaultsV2.readAll(it, a)) }
    }

    @Test
    fun aPhotoIsOpenedAsBefore() {
        val v = TestVaultsV2.create(disk)
        v.syncClock = now
        sets.afterUnlock(v)
        val a = v.add(200_000, ItemV2.MEDIA_PHOTO)
        states.update { it.copy(drive = DriveDestinationState(ACCOUNT, qualityAsked = true)) }
        sets.startSet(v)
        assertIs<VaultSyncOutcome.Synced>(sync.run(v))
        ms += 1000
        assertEquals(setOf(a.id), sync.takeOffPhone(v, listOf(a.id)).freed)
        listen()
        parts.release(1000)
        val c = cloudOf(v)
        val seen = mutableListOf<CloudState?>()
        onRequest = { seen += c.now(); assertFalse(v.isArriving(a.id)) }
        onMain { c.openToPlay(a) }
        waitFor("shown") { c.now() is CloudState.Shown }
        assertTrue(seen.none { it is CloudState.Playing })
        v.lock()
    }

    // ---- Space, a folder, the queue ------------------------------------------------------------------------------------------------------

    @Test
    fun theRoomThatItHasAlreadyIsNotAskedForTwice() {
        val (v, a) = away(1_500_000)
        val c = cloudOf(v)
        disk.usable = total(a) + GB - 1
        onMain { c.openToPlay(a) }
        waitFor("no space") { c.now() is CloudState.Stopped }
        assertEquals(CloudReason.NoSpace(total(a) + GB, total(a) + GB - 1), (c.now() as CloudState.Stopped).why)
        assertEquals(0, calls.size)
        disk.usable = total(a) + GB
        c.play(a, first = 2)
        waitFor("two parts") { (c.now() as CloudState.Playing).got > 5 * PIECE }
        onRequest = { throw DestinationException(Problem.UNREACHABLE) }
        // As the disk shows it by now.
        disk.usable -= (c.now() as CloudState.Playing).got
        parts.release(1000)
        waitFor("it waits") { (c.now() as? CloudState.Playing)?.why != null }
        onRequest = {}
        waitFor("whole") { c.now() is CloudState.Shown }
        v.lock()
    }

    @Test
    fun aPieceThatIsDamagedInTheFolderComesFromDrive() {
        val (v, a) = away(1_500_000)
        val good = drive.files.getValue(name(a))
        folder(sets.setIdHex()!!).files[name(a)] = good.copyOf().also { it[placeOf(9).toInt() + 5]++ }
        states.update { it.copy(folder = FolderDestinationState(TREE, "Backups")) }
        val hold = v.manifest.backupOnly.single()
        v.change { v.commitIndex(v.manifest.copy(generation = v.manifest.generation + 1, backupOnly = listOf(hold, BackupHold(BackupHold.FOLDER, hold.setId, TREE, hold.items))), recordSync = false) }
        parts.release(1000)
        val c = cloudOf(v)
        onMain { c.openToPlay(a) }
        waitFor("whole") { c.now() is CloudState.Shown }
        assertEquals(listOf(placeOf(9) to SEALED), asked.toList(), "that piece alone")
        assertContentEquals(contents.getValue(a.id), TestVaultsV2.readAll(v, a))
        v.lock()
    }

    /** The player waits at the damaged piece, for the other backup to give it; the folder's other pieces come meanwhile, also while Drive cannot be asked. */
    @Test
    fun aPlayerAtAPieceThatIsDamagedInTheFolderWaitsForDrive() {
        for (offline in listOf(false, true)) {
            val at = if (offline) 1 else 0
            val (v, a) = if (at == 0) away(6_000_000).also { again = it } else assertNotNull(again)
            val good = drive.files.getValue(name(a))
            // The folder waits until the player does.
            val files = folder(sets.setIdHex()!!)
            files.files[name(a)] = good.copyOf().also { it[placeOf(30).toInt() + 5]++ }
            if (!offline) {
                states.update { it.copy(folder = FolderDestinationState(TREE, "Backups")) }
                val hold = v.manifest.backupOnly.single()
                v.change { v.commitIndex(v.manifest.copy(generation = v.manifest.generation + 1, backupOnly = listOf(hold, BackupHold(BackupHold.FOLDER, hold.setId, TREE, hold.items))), recordSync = false) }
            }
            net = PhoneConditions(connected = !offline, unmetered = !offline, batteryLow = false)
            asked.clear()
            parts.release(1000)
            val c = cloudOf(v)
            onMain { c.openToPlay(a) }
            waitFor("it starts") { v.isArriving(a.id) || c.now() is CloudState.Shown }
            if (v.isArriving(a.id)) {
                val player = Player(v, a)
                val waiting = player.reads(30 * PIECE - 10, PIECE + 20)
                if (offline) {
                    waitFor("the others came") { (c.now() as? CloudState.Playing)?.let { it.got == it.total - SEALED && it.why == CloudReason.NoInternet } == true }
                    waiting.waits()
                    // Another one: this one's reader is busy waiting.
                    Player(v, a).run { has(60 * PIECE, 100_000); close() }
                    net = PhoneConditions(connected = true, unmetered = true, batteryLow = false)
                }
                waiting.done()
                player.close()
            }
            waitFor("whole") { c.now() is CloudState.Shown }
            assertTrue(asked.any { (from, n) -> placeOf(30) in from until from + n })
            onMain { c.close() }
            waitFor("gone") { tmp().isEmpty() }
            if (offline) v.lock()
        }
    }

    private var again: Pair<UnlockedVaultV2, ItemV2>? = null

    /** The queue brought it while the internet was away for the player: it goes on from the phone's own file. */
    @Test
    fun aVideoThatComesAnotherWayGoesOnPlaying() {
        val (v, a) = away(1_500_000)
        val c = cloudOf(v)
        c.play(a)
        val player = Player(v, a)
        player.has(0, PIECE)
        onRequest = { throw DestinationException(Problem.UNREACHABLE) }
        parts.release(1000)
        waitFor("it waits") { (c.now() as? CloudState.Playing)?.why != null }
        disk.writeDurably("vault/files/${name(a)}", drive.files.getValue(name(a)))
        waitFor("kept") { c.now() is CloudState.Kept }
        player.all()
        player.close()
        waitFor("the part of it goes") { tmp().isEmpty() }
        v.lock()
    }

    /** Written well, read back wrong: nothing of it is shown as whole, and the next try begins anew. */
    @Test
    fun aDiskThatSpoilsTheFileIsNotBelieved() {
        val (v, a) = away(1_000_000)
        disk.onSync = { bytes -> if (bytes.size.toLong() == total(a)) bytes[placeOf(3).toInt() + 100]++ }
        parts.release(1000)
        val c = cloudOf(v)
        onMain { c.openToPlay(a) }
        waitFor("damaged") { c.now() is CloudState.Stopped }
        assertEquals(CloudReason.Damaged, (c.now() as CloudState.Stopped).why)
        assertEquals(emptyList(), tmp())
        disk.onSync = {}
        onMain { c.openToPlay(a) }
        waitFor("whole") { c.now() is CloudState.Shown }
        assertContentEquals(contents.getValue(a.id), TestVaultsV2.readAll(v, a))
        v.lock()
    }

    @Test
    fun itPlaysFromAFolderWithoutInternet() {
        val v = TestVaultsV2.create(disk)
        v.syncClock = now
        sets.afterUnlock(v)
        val a = v.add(1_500_000)
        states.update { it.copy(folder = FolderDestinationState(TREE, "Backups")) }
        sets.startSet(v)
        val run = BackupRun(DestinationKind.FOLDER, bundles, states, { s, id, _ -> s.folder?.let { folder(ObjectId.of(id).toHex()) } }, LocalPieces(disk)::open, { sets.bundleIsBehind() }) { ms }
        assertEquals(RunOutcome.DONE, run.run({ false }) { _, _ -> })
        val inFolder = folder(sets.setIdHex()!!).files
        val good = inFolder.getValue(name(a)).copyOf()
        assertEquals(setOf(a.id), holds.takeOffPhone(v, listOf(a.id)).freed)
        net = PhoneConditions(connected = false, unmetered = false, batteryLow = false)
        var c = cloudOf(v)
        onMain { c.openToPlay(a) }
        waitFor("whole") { c.now() is CloudState.Shown }
        assertContentEquals(contents.getValue(a.id), TestVaultsV2.readAll(v, a))
        onMain { c.close() }
        waitFor("gone") { tmp().isEmpty() }
        // Damaged there, and nowhere else.
        inFolder[name(a)] = good.copyOf().also { it[placeOf(9).toInt() + 5]++ }
        c = cloudOf(v)
        onMain { c.openToPlay(a) }
        waitFor("damaged") { (c.now() as? CloudState.Playing)?.why == CloudReason.Damaged }
        Player(v, a).run { has(0, 9 * PIECE); reads(9 * PIECE, 1).fails(); close() }
        onMain { c.close() }
        v.lock()
    }

    @Test
    fun whatTheQueueHasAlreadyIsUsed() {
        val (v, a) = away(3_000_000)
        val whole = drive.files.getValue(name(a)).copyOf()
        var arrived: ByteArray? = whole
        val c = cloudOf(v) { n -> if (n == name(a)) arrived?.let { TestSource(it) } else null }
        net = net.copy(unmetered = false)
        onMain { c.openToPlay(a) }
        waitFor("whole, without a request") { c.now() is CloudState.Shown }
        assertEquals(0, calls.size)
        assertContentEquals(contents.getValue(a.id), TestVaultsV2.readAll(v, a))
        onMain { c.close() }
        waitFor("gone") { tmp().isEmpty() }
        net = net.copy(unmetered = true)
        parts.release(1000)
        // A part of it, with a piece that does not open: that one, and what is missing, come from Drive.
        arrived = whole.copyOf(1_500_000).also { it[placeOf(4).toInt() + 9]++ }
        onMain { c.openToPlay(a) }
        waitFor("whole") { c.now() is CloudState.Shown }
        assertContentEquals(contents.getValue(a.id), TestVaultsV2.readAll(v, a))
        assertEquals(placeOf(4), asked.first().first)
        v.lock()
    }

    // ---- All of it at once --------------------------------------------------------------------------------------------------------------------

    /** Two players that jump about, an internet that comes and goes, and parts that are spoiled on the way: what is read is always the video, and it ends whole. */
    @Test
    fun whateverHappensWhatPlaysIsTheVideo() {
        val (v, a) = away(5_000_000)
        parts.release(100_000)
        for (seed in 1..12) {
            val random = Random(seed)
            asked.clear()
            var quiet = false
            onRequest = {
                Thread.sleep(random.nextLong(0, 4))
                if (!quiet && random.nextInt(4) == 0) throw DestinationException(if (random.nextBoolean()) Problem.UNREACHABLE else Problem.FAILED)
            }
            onTheWay = { _, bytes -> if (!quiet && random.nextInt(4) == 0) bytes[random.nextInt(bytes.size)]++ }
            val c = cloudOf(v)
            waitFor("seed $seed starts") {
                if (c.now().let { it == null || it is CloudState.Stopped }) onMain { c.openToPlay(a) }
                c.now() is CloudState.Playing || c.now() is CloudState.Shown
            }
            val players = List(2) { n ->
                pool.submit {
                    val mine = Random(seed * 100 + n)
                    val p = Player(v, a)
                    repeat(25) {
                        val read = p.reads(mine.nextInt(5_000_000), mine.nextInt(200_000))
                        if (mine.nextInt(3) == 0) {
                            Thread.sleep(mine.nextLong(0, 5))
                            read.cancel(true)
                        } else try {
                            read.get(20, TimeUnit.SECONDS)
                        } catch (e: ExecutionException) {
                            // Spoiled twice in a row: it says so, and never plays it.
                            assertIs<VaultTamperedException>(e.cause, "seed $seed: ${e.cause}")
                        }
                    }
                    p.close()
                }
            }
            players.forEach { it.get(60, TimeUnit.SECONDS) }
            quiet = true
            waitFor("seed $seed ends whole") {
                if ((c.now() as? CloudState.Playing)?.why != null) onMain { c.openToPlay(a) }
                c.now() is CloudState.Shown
            }
            assertContentEquals(contents.getValue(a.id), TestVaultsV2.readAll(v, a), "seed $seed")
            onMain { c.close() }
            waitFor("seed $seed: gone") { tmp().isEmpty() }
        }
        v.lock()
    }

    /** On real files, as on a phone. */
    @Test
    fun itWorksOnARealDisk() {
        val root = Files.createTempDirectory("play").toFile()
        try {
            val real = JavaVaultFileSystem(root, hostDirectorySync)
            val (v, a) = away(3_000_000, on = real)
            val c = cloudOf(v)
            c.play(a)
            val player = Player(v, a)
            val ahead = player.reads(30 * PIECE, PIECE)
            ahead.waits()
            parts.release(2)
            ahead.done()
            parts.release(1000)
            waitFor("whole") { c.now() is CloudState.Shown }
            player.all()
            player.close()
            onMain { c.keep() }
            waitFor("kept") { c.now() is CloudState.Kept }
            assertContentEquals(contents.getValue(a.id), TestVaultsV2.readAll(v, a))
            v.lock()
            assertEquals(emptyList(), tmp(real))
        } finally {
            root.deleteRecursively()
        }
    }
}
