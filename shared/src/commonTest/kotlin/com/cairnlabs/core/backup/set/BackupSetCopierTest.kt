package com.cairnlabs.core.backup.set

import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.RandomAccessSource
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P10.6f: copying a sealed set to a destination (plan decisions 4 and 5, review focus 4). */
class BackupSetCopierTest {

    private val random = Random(616)

    /** Records every call in order; fails the [failOnPutNumber]th `put` (1-based) or every `putHead` with [problem]. */
    private class FakeDestination(
        val map: MutableMap<String, ByteArray>,
        private val failOnPutNumber: Int? = null,
        private val failOnPutHead: Boolean = false,
        private val problem: Problem = Problem.FAILED,
    ) : BackupDestination {
        val calls = mutableListOf<String>()
        private var puts = 0

        override fun list(): Set<String> {
            calls += "list"
            return map.keys.toSet()
        }

        override fun put(name: String, piece: RandomAccessSource) {
            calls += "put $name"
            puts++
            if (puts == failOnPutNumber) throw DestinationException(problem)
            map[name] = bytesOf(piece)
        }

        override fun putHead(head: RandomAccessSource) {
            calls += "putHead"
            if (failOnPutHead) throw DestinationException(problem)
            map[BackupSetV1.HEAD] = bytesOf(head)
        }

        override fun delete(name: String) {
            calls += "delete $name"
            map.remove(name)
        }

        fun puts() = calls.filter { it.startsWith("put ") }
        fun deletes() = calls.filter { it.startsWith("delete ") }
        fun headPuts() = calls.count { it == "putHead" }

        private fun bytesOf(source: RandomAccessSource) =
            ByteArray(source.size.toInt()).also { source.readFully(0, it, 0, it.size) }
    }

    /** The pieces on the phone, opened as [FileSource]s that count their closes. */
    private class LocalPieces {
        val files = mutableMapOf<String, ByteArray>()
        var opened = 0
        var closed = 0

        fun open(name: String): FileSource? {
            val bytes = files[name] ?: return null
            opened++
            return object : FileSource {
                override val size = bytes.size.toLong()
                override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
                    bytes.copyInto(into, offset, position.toInt(), position.toInt() + length)
                }
                override fun close() {
                    closed++
                }
            }
        }
    }

    private fun hexName(suffix: String) =
        random.nextBytes(16).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') } + suffix

    private fun newPieces(count: Int, local: LocalPieces) = List(count) { i ->
        val name = hexName(if (i % 2 == 0) ".blob" else ".thumb")
        val bytes = random.nextBytes(20 + random.nextInt(80))
        local.files[name] = bytes
        Piece(name, bytes.size.toLong())
    }

    private fun bundle(generation: Long, pieces: List<Piece>) =
        SealedBundle(random.nextBytes(16), generation, random.nextBytes(300), pieces)

    /** A destination already holding an earlier head (generation 1) and [pieces]. */
    private fun holding(pieces: List<Piece>, local: LocalPieces): MutableMap<String, ByteArray> {
        val map = mutableMapOf<String, ByteArray>(BackupSetV1.HEAD to random.nextBytes(300))
        for (p in pieces) map[p.name] = local.files.getValue(p.name)
        return map
    }

    private val never = { false }

    /** P35.14: another phone's sync put `keys` there while this copy ran: its pieces stay. */
    @Test
    fun aSetThatBecameV2DuringTheCopyLosesNoPiece() {
        val local = LocalPieces()
        val mine = newPieces(2, local)
        val other = LocalPieces()
        val dest = FakeDestination(holding(newPieces(2, other), other))
        val result = BackupSetCopier({ name -> dest.map["keys"] = ByteArray(318); local.open(name) })
            .copy(dest, bundle(2, mine), headGenerationThere = 0, stop = never)
        assertTrue(result is CopyResult.Held)
        assertTrue(dest.deletes().isEmpty())
    }

    /** P35.16: another phone makes the set during a long pieces-only copy: it ends there, and what that phone put is not sent again. */
    @Test
    fun aPiecesOnlyCopyLooksAgainForAnotherPhone() {
        val local = LocalPieces()
        val pieces = newPieces(30, local)
        for (keys in listOf(true, false)) {
            val dest = FakeDestination(mutableMapOf())
            var n = 0
            val result = BackupSetCopier({ name ->
                if (++n == 5) if (keys) dest.map["keys"] = ByteArray(318) else dest.map[pieces[20].name] = ByteArray(1)
                local.open(name)
            }).copy(dest, bundle(2, pieces), headGenerationThere = 0, stop = never, piecesOnly = true)
            assertEquals(if (keys) CopyResult.Held(10, 0) else CopyResult.PiecesOnly(29, 0), result)
            assertEquals(0, dest.headPuts())
            assertTrue(dest.deletes().isEmpty())
            assertEquals(dest.puts().toSet().size, dest.puts().size)
        }
    }

    @Test
    fun aFirstCopyPutsTheHeadFirstThenEveryPiece() {
        val local = LocalPieces()
        val pieces = newPieces(4, local)
        val b = bundle(1, pieces)
        val dest = FakeDestination(mutableMapOf())

        val result = BackupSetCopier(local::open).copy(dest, b, headGenerationThere = 0, stop = never)

        assertEquals(CopyResult.Done(copied = 4, deleted = 0, skipped = 0, headGeneration = 1), result)
        assertEquals(listOf("list", "putHead") + pieces.map { "put ${it.name}" }, dest.calls)
        assertContentEquals(b.head, dest.map[BackupSetV1.HEAD])
        for (p in pieces) assertContentEquals(local.files[p.name], dest.map[p.name])
        assertEquals(local.opened, local.closed)
    }

    @Test
    fun aV2SetIsNeverCopiedByTheStrayRule() {
        val local = LocalPieces()
        val mine = newPieces(2, local)
        val other = LocalPieces()
        val anotherPhones = newPieces(2, other)
        val dest = FakeDestination(holding(anotherPhones, other).also { it["keys"] = ByteArray(318) })

        val result = BackupSetCopier(local::open).copy(dest, bundle(2, mine), headGenerationThere = 0, stop = never)

        assertEquals(CopyResult.Held(0, 0), result)
        assertEquals(listOf("list"), dest.calls)
        for (p in anotherPhones) assertTrue(p.name in dest.map)
    }

    @Test
    fun aLaterCopyPutsOnlyNewPiecesThenTheHead() {
        val local = LocalPieces()
        val old = newPieces(4, local)
        val added = newPieces(2, local)
        val dest = FakeDestination(holding(old, local))
        val progress = mutableListOf<Pair<Int, Int>>()

        val result = BackupSetCopier(local::open).copy(
            dest, bundle(2, old + added), headGenerationThere = 1, stop = never,
            onProgress = { done, total -> progress += done to total },
        )

        assertEquals(CopyResult.Done(copied = 2, deleted = 0, skipped = 0, headGeneration = 2), result)
        assertEquals(listOf("list") + added.map { "put ${it.name}" } + "putHead", dest.calls)
        // P29.4: the two new pieces are one item, a .blob and the .thumb after it.
        assertEquals(listOf(0 to 1, 1 to 1), progress)
    }

    /** §27.7: text shards go to a folder after the items, count for no item, and leave with the switch as strays. */
    @Test
    fun shardPiecesGoToAFolderButNotToASharedSet() {
        val local = LocalPieces()
        val items = newPieces(2, local)
        val shard = hexName(".blob").also { local.files[it] = random.nextBytes(50) }.let { Piece(it, 50) }
        val withShard = SealedBundle(random.nextBytes(16), 2, random.nextBytes(300), items + shard, 1)
        val dest = FakeDestination(holding(emptyList(), local))
        val progress = mutableListOf<Pair<Int, Int>>()
        BackupSetCopier(local::open).copy(dest, withShard, headGenerationThere = 1, stop = never) { d, t -> progress += d to t }
        assertTrue("put ${shard.name}" in dest.puts())
        assertEquals(1 to 1, progress.last(), "one item; the shard is none")

        val off = SealedBundle(withShard.setId, 3, random.nextBytes(300), items)
        val after = BackupSetCopier(local::open).copy(dest, off, headGenerationThere = 2, stop = never)
        assertEquals(listOf("delete ${shard.name}"), dest.deletes(), "off: the shard goes as a stray")
        assertTrue(after is CopyResult.Done)

        val shared = FakeDestination(mutableMapOf())
        BackupSetCopier(local::open).copy(shared, withShard, headGenerationThere = 0, stop = never, piecesOnly = true)
        assertTrue(shared.puts().none { shard.name in it }, "a shared set gets no shard from this copier")
    }

    @Test
    fun progressCountsItemsNotPieces() {
        val local = LocalPieces()
        val photos = newPieces(6, local) // three items: blob, thumb each
        val dest = FakeDestination(mutableMapOf())
        val progress = mutableListOf<Pair<Int, Int>>()

        BackupSetCopier(local::open).copy(dest, bundle(1, photos), headGenerationThere = 0, stop = never) { done, total ->
            progress += done to total
        }

        assertEquals(listOf(0 to 3, 1 to 3, 1 to 3, 2 to 3, 2 to 3, 3 to 3), progress)
    }

    @Test
    fun anItemWithOnlyItsThumbMissingIsOneItem() {
        val local = LocalPieces()
        val photo = newPieces(2, local)
        val map = holding(listOf(photo[0]), local) // the .blob is there, the .thumb is not
        val progress = mutableListOf<Pair<Int, Int>>()

        BackupSetCopier(local::open).copy(FakeDestination(map), bundle(2, photo), headGenerationThere = 1, stop = never) { done, total ->
            progress += done to total
        }

        assertEquals(listOf(1 to 1), progress)
    }

    @Test
    fun aSkippedPieceStillAdvancesTheItems() {
        val local = LocalPieces()
        val photo = newPieces(2, local)
        local.files.remove(photo[1].name) // its thumb is gone from the phone
        val progress = mutableListOf<Pair<Int, Int>>()

        val result = BackupSetCopier(local::open).copy(FakeDestination(mutableMapOf()), bundle(1, photo), headGenerationThere = 0, stop = never) { done, total ->
            progress += done to total
        }

        assertEquals(1, (result as CopyResult.Done).skipped)
        assertEquals(listOf(0 to 1, 1 to 1), progress)
    }

    @Test
    fun itemIndexesPairEachBlobWithTheThumbAfterIt() {
        val names = listOf("a.blob", "x.thumb", "b.blob", "c.blob", "y.thumb", "z.thumb").map { Piece(it, 1) }
        val items = BackupSetCopier { null }.itemIndexes(names)
        assertEquals(mapOf("a.blob" to 0, "x.thumb" to 0, "b.blob" to 1, "c.blob" to 2, "y.thumb" to 2, "z.thumb" to 3), items)
    }

    @Test
    fun strayPiecesAreDeletedAfterTheHeadAndOthersAreKept() {
        val local = LocalPieces()
        val kept = newPieces(3, local)
        val stray = newPieces(1, local).single()
        val map = holding(kept + stray, local)
        val upperCase = hexName(".blob").uppercase().replace(".BLOB", ".blob")
        map["notes.txt"] = byteArrayOf(1)
        map[upperCase] = byteArrayOf(2)
        map[BackupSetV1.HEAD_NEW] = byteArrayOf(3)
        val dest = FakeDestination(map)

        val result = BackupSetCopier(local::open).copy(dest, bundle(2, kept), headGenerationThere = 1, stop = never)

        assertEquals(CopyResult.Done(copied = 0, deleted = 1, skipped = 0, headGeneration = 2), result)
        assertEquals(listOf("list", "putHead", "list", "delete ${stray.name}"), dest.calls)
        assertEquals(setOf(BackupSetV1.HEAD, BackupSetV1.HEAD_NEW, "notes.txt", upperCase) + kept.map { it.name }, map.keys)
    }

    @Test
    fun aFailureBeforeTheHeadDeletesNothing() {
        val local = LocalPieces()
        val old = newPieces(4, local)
        val added = newPieces(2, local)
        val map = holding(old, local)
        val oldHead = map.getValue(BackupSetV1.HEAD)
        // Generation 2 no longer names the first old piece: a stray once the new head is there.
        val b = bundle(2, old.drop(1) + added)
        val copier = BackupSetCopier(local::open)

        val dest = FakeDestination(map, failOnPutHead = true, problem = Problem.FULL)
        val failed = copier.copy(dest, b, headGenerationThere = 1, stop = never)

        assertEquals(CopyResult.Failed(Problem.FULL, 2), failed)
        assertTrue(dest.deletes().isEmpty())
        for (p in old) assertContentEquals(local.files[p.name], map[p.name])
        assertContentEquals(oldHead, map[BackupSetV1.HEAD])

        val again = FakeDestination(map)
        val done = copier.copy(again, b, headGenerationThere = 1, stop = never)

        assertEquals(CopyResult.Done(copied = 0, deleted = 1, skipped = 0, headGeneration = 2), done)
        assertEquals(listOf("list", "putHead", "list", "delete ${old[0].name}"), again.calls)
        assertContentEquals(b.head, map[BackupSetV1.HEAD])
    }

    @Test
    fun aFailedPutReturnsFailedWithWhatWasCopied() {
        val local = LocalPieces()
        val old = newPieces(2, local)
        val added = newPieces(3, local)
        val map = holding(old, local)
        val dest = FakeDestination(map, failOnPutNumber = 2, problem = Problem.UNREACHABLE)

        val result = BackupSetCopier(local::open).copy(dest, bundle(2, added), headGenerationThere = 1, stop = never)

        assertEquals(CopyResult.Failed(Problem.UNREACHABLE, 1), result)
        assertEquals(0, dest.headPuts())
        assertTrue(dest.deletes().isEmpty())
        for (p in old) assertTrue(p.name in map)
        assertEquals(local.opened, local.closed)
    }

    @Test
    fun stopBetweenPiecesReturnsStopped() {
        val local = LocalPieces()
        val old = newPieces(2, local)
        val added = newPieces(3, local)
        // The destination already has an earlier head, so no head is put before the pieces.
        val dest = FakeDestination(holding(old, local))
        val stop = { dest.puts().isNotEmpty() }

        val result = BackupSetCopier(local::open).copy(dest, bundle(2, added), headGenerationThere = 1, stop = stop)

        assertEquals(CopyResult.Stopped(1), result)
        assertEquals(listOf("list", "put ${added[0].name}"), dest.calls)
        assertEquals(local.opened, local.closed)
    }

    @Test
    fun aLocalPieceGoneOrResizedIsSkipped() {
        val local = LocalPieces()
        val pieces = newPieces(4, local)
        local.files.remove(pieces[1].name)
        val resized = pieces[2]
        local.files[resized.name] = local.files.getValue(resized.name) + byteArrayOf(0)
        val dest = FakeDestination(mutableMapOf())

        val result = BackupSetCopier(local::open).copy(dest, bundle(1, pieces), headGenerationThere = 0, stop = never)

        assertEquals(CopyResult.Done(copied = 2, deleted = 0, skipped = 2, headGeneration = 1), result)
        assertEquals(listOf("list", "putHead", "put ${pieces[0].name}", "put ${pieces[3].name}"), dest.calls)
        assertEquals(3, local.opened)
        assertEquals(local.opened, local.closed)
    }

    @Test
    fun aDestinationHeadNewerThanTheBundleFailsBeforeAnything() {
        val local = LocalPieces()
        val old = newPieces(4, local)
        val map = holding(old, local)
        val before = map.toMap()
        val dest = FakeDestination(map)
        // The bundle no longer names old[0] and adds a piece: either would change the destination.
        val b = bundle(2, old.drop(1) + newPieces(1, local))

        val result = BackupSetCopier(local::open).copy(dest, b, headGenerationThere = 3, stop = never)

        assertEquals(CopyResult.Failed(Problem.FAILED, 0), result)
        assertEquals(emptyList(), dest.calls, "nothing listed, put or deleted")
        assertEquals(before, map)
        assertEquals(0, local.opened)
    }

    @Test
    fun nothingNewIsANoOp() {
        val local = LocalPieces()
        val pieces = newPieces(4, local)
        val dest = FakeDestination(holding(pieces, local))

        val result = BackupSetCopier(local::open).copy(dest, bundle(3, pieces), headGenerationThere = 3, stop = never)

        assertEquals(CopyResult.Done(copied = 0, deleted = 0, skipped = 0, headGeneration = 3), result)
        assertEquals(listOf("list"), dest.calls)
        assertEquals(0, local.opened)
    }

    /**
     * K1 (P12.3c): the destination holds a note as W (its head, generation 1). The phone sealed it as X at a lock,
     * then the owner unlocked and edited it to Y before the run, so X is gone. The run's list (generation 2) names
     * X and not W.
     */
    private class K1(test: BackupSetCopierTest) {
        val local = LocalPieces()
        val others = test.newPieces(2, local)
        val w = test.newPieces(2, local)
        val x = test.newPieces(2, local)
        val added = test.newPieces(2, local)
        val map = test.holding(others + w, local)
        val oldHead: ByteArray = map.getValue(BackupSetV1.HEAD)
        val dest = FakeDestination(map)
        val list = test.bundle(2, others + x + added)

        init {
            // W is gone from the phone since the edit before the seal; X since the edit after it.
            for (p in w + x) local.files.remove(p.name)
        }
    }

    @Test
    fun k1APieceGoneWhileTheVaultIsAheadHoldsTheLastRestorePoint() {
        val k = K1(this)
        var asked = 0

        val result = BackupSetCopier(k.local::open).copy(
            k.dest, k.list, headGenerationThere = 0, stop = never, bundleIsBehind = { asked++; true },
        )

        assertEquals(CopyResult.Held(copied = 2, skipped = 2), result)
        assertEquals(1, asked)
        assertEquals(0, k.dest.headPuts(), "the head is not moved")
        assertEquals(emptyList(), k.dest.deletes(), "W is not deleted")
        assertContentEquals(k.oldHead, k.map[BackupSetV1.HEAD])
        for (p in k.others + k.w + k.added) assertTrue(p.name in k.map, "the old restore point, whole, and the new pieces as extras")
        assertEquals(k.local.opened, k.local.closed)
    }

    @Test
    fun k1APieceGoneWithTheVaultNotAheadMovesOnAsBefore() {
        val k = K1(this)

        val result = BackupSetCopier(k.local::open).copy(
            k.dest, k.list, headGenerationThere = 0, stop = never, bundleIsBehind = { false },
        )

        // A list sealed from the vault as it is now: X is really gone, so the backup must not stall on it.
        assertEquals(CopyResult.Done(copied = 2, deleted = 2, skipped = 2, headGeneration = 2), result)
        assertEquals(1, k.dest.headPuts())
        assertEquals(k.w.map { "delete ${it.name}" }, k.dest.deletes())
    }

    @Test
    fun k1NothingSkippedNeverAsksAndMovesOn() {
        val local = LocalPieces()
        val old = newPieces(2, local)
        val added = newPieces(2, local)
        val dest = FakeDestination(holding(old, local))

        val result = BackupSetCopier(local::open).copy(
            dest, bundle(2, old + added), headGenerationThere = 1, stop = never,
            bundleIsBehind = { error("asked with nothing skipped") },
        )

        assertEquals(CopyResult.Done(copied = 2, deleted = 0, skipped = 0, headGeneration = 2), result)
    }

    @Test
    fun k1AHeldRunsNextListMovesTheHeadAndThenDeletesW() {
        val k = K1(this)
        BackupSetCopier(k.local::open).copy(k.dest, k.list, headGenerationThere = 0, stop = never, bundleIsBehind = { true })

        // The lock that ends the session seals the vault as it is now: Y in place of X.
        val y = newPieces(2, k.local)
        val next = bundle(3, k.others + y + k.added)
        val result = BackupSetCopier(k.local::open).copy(k.dest, next, headGenerationThere = 0, stop = never, bundleIsBehind = { false })

        assertEquals(CopyResult.Done(copied = 2, deleted = 2, skipped = 0, headGeneration = 3), result)
        assertContentEquals(next.head, k.map[BackupSetV1.HEAD])
        for (p in k.others + y + k.added) assertTrue(p.name in k.map)
        for (p in k.w) assertFalse(p.name in k.map, "W goes only once Y is there")
    }
}
