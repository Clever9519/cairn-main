package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.io.WaitGate
import com.cairnlabs.core.sync.SyncNames
import kotlin.concurrent.Volatile

/*
 * docs/HANDOFF_STEP_6.md: a video that is only in a backup plays while its file still comes. The sealed file is filled in `tmp/`, chunk by
 * chunk (§6.3), in the order in which the player needs them. A chunk counts as here only once it opened with the vault's key, in
 * memory; the player's own read opens it again. What is on the disk is the backup's sealed bytes and nothing else.
 */

/** One backup's file of one name, any part of it. A part of another length is a failure of the way to it. */
internal class BackupParts(val size: Long, private val onClose: () -> Unit = {}, private val read: (from: Long, toInclusive: Long) -> ByteArray) : AutoCloseable {
    fun part(from: Long, until: Long): ByteArray =
        read(from, until - 1).also { if (it.size.toLong() != until - from) throw DestinationException(Problem.FAILED) }

    override fun close() = onClose()

    companion object {
        fun of(file: FileSource) = BackupParts(file.size, file::close) { from, to -> ByteArray((to - from + 1).toInt()).also { file.readFully(from, it, 0, it.size) } }
    }
}

/** A read of a piece that is not here and does not come now. */
internal class PieceNotComingException : Exception("this part of the video is not on this phone")

/**
 * The file of [piece] while it arrives: sealed, at one path in `tmp/`, as long as it will be, with the chunks that came at their places.
 *
 * One thread fetches ([receive], then [finish]); any number of players read ([openToRead]) and wait for what is not here yet. A wait ends when
 * the chunk is here, when it turns out damaged, when nothing more comes for now ([giveUp]), at [end], when its reader closes (a lock closes all),
 * and when its thread is interrupted.
 */
internal class ArrivingCopy private constructor(
    private val vault: UnlockedVaultV2,
    val item: ObjectId,
    val piece: ObjectId,
    private val form: DriveCopy?,
    private val content: Long,
    private val path: String,
) {
    val total: Long = ContainerV2.containerSize(ItemKind.BLOB, content)
    private val count = ContainerV2.chunkCount(ContainerV2.paddedLength(ItemKind.BLOB, content)).toInt()
    private val sink = vault.fsForSync.openWrite(path)

    /** Holds all below, and only for moments: never while something is read, written, asked for or opened. */
    private val gate = WaitGate()
    private val here = BooleanArray(count)
    private var left = count
    private var bytesHere = 0L

    /** Came twice from the backup that is asked now, and did not open. */
    private val damaged = HashSet<Int>()

    /** No other backup is left that may have those: who waits for one is told. */
    private var damageIsFinal = false

    /** [receive] ended early, for another backup to give the damaged piece that the player waits for. */
    var cutShort = false
        private set

    /** Where a player read last. */
    private var wanted = 0
    private var headHere = false
    private var gaveUp = false
    private var over = false
    private var whole = false
    private var hurry = false
    private val readers = ArrayList<OpenedItemV2>()

    /** Opens what comes. An open item of the vault's, so a lock wipes its key. */
    @Volatile
    private var checker: OpenedItemV2? = null

    /** Durable, and [sink] closed. The fetching thread's. */
    private var written = false

    /** Nothing can be read from it, or added to it, any more. */
    val ended: Boolean get() = gate.hold { over }

    /** How many bytes of the file are here. */
    val got: Long get() = gate.hold { bytesHere }

    private fun from(chunk: Int): Long = ContainerV2.HEADER_BYTES + chunk.toLong() * ContainerV2.SEALED_CHUNK_BYTES
    private fun until(chunk: Int): Long = minOf(from(chunk) + ContainerV2.SEALED_CHUNK_BYTES, total)

    // ---- Fetching ------------------------------------------------------------------------------

    enum class Received { WHOLE, DAMAGED, NOT_THERE }

    /**
     * Fetches what is missing: always the first missing chunk from where the player reads, then those before. [arrived] is the start of the file, or
     * all of it, that the phone has already: used where it opens. [theirs] is asked for the backup's file once something is needed from it;
     * null: it has none. [started] is called once the head opened: from then on a player can read. [ask] runs before every part and may throw to end it.
     *
     * [elsewhere]: another backup is asked after this one. A player then waits for a damaged piece, and once it does, this ends ([cutShort]). [damageIsFinal]: no
     * other can help, so the player is told at once.
     *
     * What came stays when this throws, for the next call, which may be for another backup's file: the same piece is the same bytes everywhere.
     */
    fun receive(theirs: () -> BackupParts?, arrived: BackupParts?, now: () -> Long, started: () -> Unit, progress: (got: Long, total: Long) -> Unit, ask: () -> Unit,
        elsewhere: Boolean = false, damageIsFinal: Boolean = true): Received {
        gate.hold { damaged.clear(); gaveUp = false; this.damageIsFinal = damageIsFinal }
        cutShort = false
        var local = arrived
        var afar: BackupParts? = null
        var atOnce = FIRST_CHUNKS
        while (true) {
            vault.ensureUnlocked()
            ask()
            if (elsewhere && gate.hold { wanted in damaged }) {
                cutShort = true
                break
            }
            val first = gate.hold { nextMissing() } ?: break
            val near = local?.takeIf { until(first) <= it.size }
            val source = near ?: afar ?: (theirs() ?: return Received.NOT_THERE).also {
                if (it.size != total) return Received.DAMAGED
                afar = it
            }
            val most = if (near != null) LOCAL_CHUNKS else atOnce
            val n = gate.hold { (first until minOf(count, first + most)).takeWhile { missing(it) && until(it) <= source.size }.size }
            val headToo = checker == null
            val start = if (headToo) 0L else from(first)
            val asked = now()
            val part = source.part(start, until(first + n - 1))
            if (near == null && n == atOnce) atOnce = sized(atOnce, now() - asked)

            if (headToo) {
                if (!openHead(part)) {
                    if (near == null) return Received.DAMAGED
                    local = null
                    continue
                }
                started()
            }
            for (i in first until first + n) {
                val at = (from(i) - start).toInt()
                var sealed = part.copyOfRange(at, at + (until(i) - from(i)).toInt())
                if (!opens(i, sealed)) {
                    if (near != null) {
                        local = null
                        break
                    }
                    // The way may have spoiled it: once more, this one alone.
                    ask()
                    sealed = source.part(from(i), until(i))
                    if (!opens(i, sealed)) {
                        gate.hold { damaged += i; gate.wakeAll() }
                        continue
                    }
                }
                sink.writeAt(from(i), sealed)
                gate.hold {
                    here[i] = true
                    left--
                    bytesHere += sealed.size
                    gate.wakeAll()
                }
            }
            progress(got, total)
        }
        return if (gate.hold { left == 0 }) Received.WHOLE else Received.DAMAGED
    }

    private fun missing(chunk: Int) = !here[chunk] && chunk !in damaged

    private fun nextMissing(): Int? = (wanted until count).firstOrNull(::missing) ?: (0 until wanted).firstOrNull(::missing)

    /** A request cannot be ended on its way, so a jump waits for it: each should take about a second, however slow the internet is. */
    private fun sized(chunks: Int, tookMs: Long): Int = when {
        tookMs < 700 -> minOf(chunks * 2, MOST_CHUNKS)
        tookMs > 2_000 -> maxOf(chunks / 2, 1)
        else -> chunks
    }

    /** [part] begins with the head: it opens under this vault's key, as this piece, with the length that the index says. */
    private fun openHead(part: ByteArray): Boolean {
        val head = part.copyOf(ContainerV2.HEADER_BYTES)
        val alone = object : FileSource {
            override val size = total
            override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) { head.copyInto(into, offset, position.toInt(), position.toInt() + length) }
            override fun close() = Unit
        }
        val opened = try {
            vault.openArriving(alone, piece, content)
        } catch (e: VaultTamperedException) {
            return false
        }
        checker = opened
        sink.writeAt(0, head)
        gate.hold { headHere = true; bytesHere += head.size }
        return true
    }

    private fun opens(chunk: Int, sealed: ByteArray): Boolean = try {
        checkNotNull(checker).reader.opensAs(chunk, sealed)
    } catch (e: IllegalStateException) {
        // Its key was wiped: the vault locked, or the page closed.
        vault.ensureUnlocked()
        throw PieceNotComingException()
    }

    /** All of it came: made durable, opened once more from the disk, start to end, and an ordinary view copy from now on, which the caller holds. Null, and no file: the disk did not keep what was written. */
    fun finish(ask: () -> Unit): ViewCopy? {
        if (!written) {
            sink.sync()
            sink.close()
            written = true
        }
        if (!vault.fsForSync.openRead(path).use { vault.opensWhole(it, piece, content, ask) }) {
            discard()
            return null
        }
        if (!gate.hold { if (!over) whole = true; whole }) throw PieceNotComingException()
        checker?.close()
        return vault.viewCopies.put(ViewCopy(item, piece, form, path)).also { vault.viewCopies.arrivesNoMore(this) }
    }

    // ---- Waiting between two looks ----------------------------------------------------------------

    /** The fetching thread waits up to [millis], or until [hurry] or [end]. */
    fun rest(millis: Long) = gate.hold {
        if (!over && !hurry) gate.await(millis)
        hurry = false
    }

    /** The owner asks for it now. Any thread. */
    fun hurry() = gate.hold { hurry = true; gate.wakeAll() }

    /** Nothing more comes until the owner does something: who waits for a piece is told so. What is here can still be read. */
    fun giveUp() = gate.hold { gaveUp = true; gate.wakeAll() }

    // ---- Ending ------------------------------------------------------------------------------------

    /** Nobody looks at it any more. At once, on any thread; [discard] then takes the file away. */
    fun end() = gate.hold { over = true; gate.wakeAll() }

    /** [end], and the keys and the file go, unless it is a whole view copy by now. Not on the main thread. May be called twice, and while [receive] runs, which then throws. */
    fun discard() {
        end()
        if (gate.hold { whole }) return
        close()
        vault.viewCopies.arrivesNoMore(this)
        vault.viewCopies.drop(path)
    }

    /** The vault locked, and closed what was open; [ViewCopies] deletes the file. */
    fun endForLock() {
        end()
        runCatching { sink.close() }
    }

    private fun close() {
        for (reader in gate.hold { readers.toList() }) runCatching { reader.close() }
        runCatching { checker?.close() }
        runCatching { sink.close() }
    }

    // ---- Reading ----------------------------------------------------------------------------------

    /** For one player: reads as any item does, and waits for what is not here. Null before the head is here, and after the end. */
    fun openToRead(): OpenedItemV2? {
        if (!gate.hold { headHere && !over }) return null
        val opened = vault.openArriving(Waiting(vault.fsForSync.openRead(path)), piece, content) { closed -> gate.hold { readers.remove(closed) } }
        if (gate.hold { readers += opened; over }) {
            opened.close()
            return null
        }
        return opened
    }

    private inner class Waiting(private val file: FileSource) : FileSource {
        private var closed = false
        override val size: Long get() = total

        override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
            require(position >= 0 && length > 0 && position + length <= total) { "read past the end" }
            val last = chunkAt(position + length - 1)
            if (last != null) waitFor(chunkAt(position) ?: 0, last)
            file.readFully(position, into, offset, length)
        }

        /** Null: in the head, which is here. */
        private fun chunkAt(position: Long): Int? =
            if (position < ContainerV2.HEADER_BYTES) null else ((position - ContainerV2.HEADER_BYTES) / ContainerV2.SEALED_CHUNK_BYTES).toInt()

        private fun waitFor(first: Int, last: Int) = gate.hold {
            wanted = first
            while (true) {
                if (closed) throw PieceNotComingException()
                if ((first..last).all { here[it] }) break
                if (damageIsFinal && (first..last).any { it in damaged }) throw VaultTamperedException()
                if (over || gaveUp) throw PieceNotComingException()
                gate.await()
            }
        }

        /** Wakes its waiting read first, so that a lock never waits for the internet. */
        override fun close() {
            gate.hold { closed = true; gate.wakeAll() }
            file.close()
        }
    }

    companion object {
        /** In chunks of 64 KiB: a slow line shows its first picture sooner with little to wait for. */
        private const val FIRST_CHUNKS = 2
        private const val MOST_CHUNKS = 64
        private const val LOCAL_CHUNKS = 16

        fun begin(vault: UnlockedVaultV2, item: ObjectId, piece: ObjectId, form: DriveCopy?, content: Long): ArrivingCopy {
            val path = vault.viewCopies.newPath()
            var made: ArrivingCopy? = null
            try {
                made = ArrivingCopy(vault, item, piece, form, content, path)
                made.sink.reserve(made.total)
                vault.ensureUnlocked()
                return made
            } catch (e: Throwable) {
                runCatching { made?.sink?.close() }
                vault.viewCopies.drop(path)
                throw e
            }
        }
    }
}

/**
 * §26.14, as [fetchToView], for a video that is watched meanwhile: [started] is given the copy that [openWhileArriving] reads, and the answer comes once it
 * is whole. [kept]: what an earlier look began; it goes on. What began stays when this throws or finds damage: the caller has it from [started], and
 * [ends][ArrivingCopy.discard] it. Not on the main thread.
 */
internal fun UnlockedVaultV2.fetchToPlay(
    id: ObjectId,
    kept: ArrivingCopy?,
    open: (name: String) -> BackupParts?,
    arrived: (name: String) -> FileSource?,
    now: () -> Long,
    started: (ArrivingCopy) -> Unit,
    progress: (got: Long, total: Long) -> Unit,
    ask: () -> Unit,
    elsewhere: Boolean = false,
    damageIsFinal: Boolean = true,
): FetchedToView {
    ensureUnlocked()
    val index = manifest
    val item = index.items.firstOrNull { it.id == id } ?: return FetchedToView.NotThere
    var found: FetchedToView = FetchedToView.NotThere
    lateinit var copy: ArrivingCopy
    for (form in index.formsOf(id)) {
        val piece = form?.id ?: id
        if (kept != null && kept.piece != piece) continue
        val name = SyncNames.blob(piece)
        val content = form?.plaintextSize ?: item.plaintextSize
        var began = kept != null
        val end = arrived(name).use { first ->
            // Without a start of it here, no file is made before the backup is known to have it.
            var theirs: BackupParts? = null
            try {
                if (kept == null && first == null) {
                    ask()
                    theirs = open(name)
                }
                when {
                    kept == null && first == null && theirs == null -> ArrivingCopy.Received.NOT_THERE
                    theirs != null && theirs.size != ContainerV2.containerSize(ItemKind.BLOB, content) -> ArrivingCopy.Received.DAMAGED
                    else -> {
                        copy = kept ?: ArrivingCopy.begin(this, id, piece, form, content)
                        try {
                            copy.receive(
                                theirs = { theirs ?: open(name).also { theirs = it } }, arrived = first?.let { BackupParts.of(it) }, now = now,
                                started = { viewCopies.arrives(copy); began = true; started(copy) }, progress = progress, ask = ask,
                                elsewhere = elsewhere, damageIsFinal = damageIsFinal,
                            )
                        } finally {
                            if (!began) copy.discard()
                        }
                    }
                }
            } finally {
                runCatching { theirs?.close() }
            }
        }
        when (end) {
            ArrivingCopy.Received.WHOLE -> return copy.finish(ask)?.let { FetchedToView.Ready(it) } ?: FetchedToView.Damaged
            ArrivingCopy.Received.DAMAGED -> found = FetchedToView.Damaged
            ArrivingCopy.Received.NOT_THERE -> {}
        }
        if (began) return found
    }
    return found
}

/**
 * For the player: [id]'s video while it still arrives, or null, as for every item whose file is here or is an ordinary view copy; [UnlockedVaultV2.openItem]
 * reads those. Only a player may ask: whoever else reads an item would wait for the internet.
 */
internal fun UnlockedVaultV2.openWhileArriving(id: ObjectId): OpenedItemV2? = arrivingCopy(id)?.openToRead()

internal fun UnlockedVaultV2.isArriving(id: ObjectId): Boolean = arrivingCopy(id) != null

/** How much of [id]'s file came so far; 0 when nothing of it arrives. Asks no disk: the main thread may. */
internal fun UnlockedVaultV2.bytesArrived(id: ObjectId): Long = viewCopies.arrivingOf(id)?.got ?: 0

private fun UnlockedVaultV2.arrivingCopy(id: ObjectId): ArrivingCopy? = viewCopies.arrivingOf(id)?.takeIf { !hasContainer(id) }
