package com.cairnlabs.core.backup.set

import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.hexOf
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.sync.SetSync
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore

/**
 * docs/DESIGN_CLOUD_2.md, part B: what a job without keys fetched from the Drive set while the vault was locked, for the next opening to
 * merge without a request. All of it lies in `noBackupFilesDir/backupset/`, beside the outbox, and goes with it: with Drive off, at a
 * duress unlock and an auto-wipe ([BackupSetStore.forget], [BackupSetStore.forgetOutbox]), and at a change of account.
 *
 * ```
 * lists/   the last whole fetch: the sealed records, and `listing`, what was on the set and when (written last)
 * next/    a fetch under way. A cut-off one leaves `lists/` as it was
 * thumbs/  sealed previews and small files, by their names on Drive, until the opening puts them into the vault
 * read     which records this phone has merged: plain device ids and numbers, so that the job leaves those out
 * known    when the set was last looked at, and the names of the files that no job fetches by itself
 * ```
 *
 * **`known` is what keeps a file that the owner freed from coming back.** A job without keys sees a small file on the set that is not on this
 * phone, and cannot tell a new note of another phone from one that left this phone on purpose. So only what is new since the last look comes
 * by itself: every sync of the open vault and every look leave the names of all small files that they saw ([knows], [Fetch.settled]), but
 * for those that a look wanted and did not get. Without that file nothing is new. Previews always come, but for those of items that this
 * phone let go of ([leaveOut]).
 *
 * **One rename makes a fetch the new `lists/`.** Its `listing` is written once everything else is on the disk, so a folder with one that
 * reads is whole; stopped after that, the next look finishes the change. A `listing` that does not read, or a record whose bytes are not
 * the ones that were written, counts as no list at all, never as a damaged record: the next run fetches it again.
 *
 * The records and pieces are sealed as they are on Drive. `listing` and `read` are plain (§18): names, sizes, times, Drive's own ids and
 * SHA-256, and in place of the account a hash of it. No key and no plaintext of the vault is ever here, and nothing here opens a connection.
 *
 * The app and the job have one each, so what changes the folder takes turns within the process. The job stops when the vault opens;
 * should it be late all the same, a reader finds a record's bytes changed and has no list this time.
 */
class LockedLists(private val noBackup: VaultFileSystem) {

    /** One file of the set as Drive listed it. [driveId] and [modified] ([SyncStore.mark]) say whether it is still the same one, which nobody can tell without an id; [sha256]: as [SyncStore.fingerprint]. */
    class Entry(val name: String, val size: Long, val sha256: String?, val driveId: String, val modified: String) {
        internal fun isSameFile(other: Entry) = driveId.isNotEmpty() && name == other.name && size == other.size && driveId == other.driveId && modified == other.modified
    }

    /** An [entry], and the BLAKE2b of the bytes that were kept of it; null for one whose bytes are not here. */
    internal class Row(val entry: Entry, val kept: ByteArray?)

    /** The last whole fetch, for the set and the account that were asked for. [at]: right before the set was listed, in ms. */
    inner class Whole internal constructor(val at: Long, private val rows: Map<String, Row>) {
        /** Everything on the set then, name to size, as [SyncStore.list] has it. */
        val names: Map<String, Long> = rows.mapValues { it.value.entry.size }

        fun sha256(name: String): String? = rows[name]?.entry?.sha256

        /**
         * The set as it was then, for a pull of the phone [me] that has merged [read]: every record it may ask for is read now. Null if
         * one of them is not here, or not as it was written: then there is no list to merge. **It opens no connection**: whatever else is
         * asked of it fails as a lost network does, and it cannot be written to.
         */
        fun asStore(me: ObjectId, read: Map<ObjectId, Long>): SyncStore? {
            val records = HashMap<String, ByteArray>()
            for (name in SetSync.recordsToRead(names.keys, me, read)) records[name] = turn.exclusive { bytesOf(LISTS, rows.getValue(name)) } ?: return null
            return Reading(names, records, ::sha256)
        }
    }

    private class Reading(private val names: Map<String, Long>, private val records: Map<String, ByteArray>, private val sha256: (String) -> String?) : SyncStore {
        private fun notHere(): Nothing = throw DestinationException(Problem.UNREACHABLE)
        override fun list(): Map<String, Long> = names
        override fun read(name: String): ByteArray = (records[name] ?: notHere()).copyOf()
        override fun readRange(name: String, from: Long, toInclusive: Long): ByteArray {
            val bytes = records[name] ?: notHere()
            if (from < 0 || from > bytes.size) notHere()
            return bytes.copyOfRange(from.toInt(), minOf(bytes.size.toLong(), toInclusive + 1).toInt())
        }
        override fun fingerprint(name: String): String? = sha256(name)
        override fun write(name: String, bytes: ByteArray) = notHere()
        override fun upload(name: String, source: RandomAccessSource) = notHere()
        override fun delete(name: String) = notHere()
    }

    // ---- The opening ---------------------------------------------------------------------------

    /** The last whole fetch of the set [setId] on [account]; null if there is none, it is of another set or account, or it does not read. */
    fun read(setId: ObjectId, account: String): Whole? = turn.exclusive {
        settle()
        listingIn(LISTS)?.takeIf { it.isOf(setId, account) }?.let { Whole(it.at, it.rows) }
    }

    /** The names of the pieces that wait to be put into the vault. */
    fun pieces(): List<String> = turn.exclusive { runCatching { noBackup.list(THUMBS) }.getOrDefault(emptyList()).filter { PIECE_NAME.matches(it) } }

    /** The caller closes it. */
    fun openPiece(name: String): FileSource? = turn.exclusive {
        if (!PIECE_NAME.matches(name) || !noBackup.exists("$THUMBS/$name")) null else noBackup.openRead("$THUMBS/$name")
    }

    /** It is in the vault now, or of no use. */
    fun dropPiece(name: String): Unit = turn.exclusive { if (PIECE_NAME.matches(name)) noBackup.delete("$THUMBS/$name") }

    /** What came as [name] did not open: it goes, and the next look fetches it anew. */
    fun dropBadPiece(name: String): Unit = turn.exclusive {
        if (!PIECE_NAME.matches(name)) return@exclusive
        noBackup.delete("$THUMBS/$name")
        readKnown()?.takeIf { name in it.names }?.let { writeKnown(it.of, it.at, it.names - name) }
    }

    /**
     * The open vault has read the whole set [setId] on [account] itself, as it was at [at] (ms): of the small files there, [names], none is new to it.
     * What an earlier look still wanted, the sync brought.
     */
    fun knows(setId: ObjectId, account: String, at: Long, names: Collection<String>): Unit = turn.exclusive {
        writeKnown(headOf(setId, tagOf(account)), at, names.filterTo(HashSet()) { PIECE_NAME.matches(it) })
    }

    /** The items of [names] are gone from this phone, though the set still has their files: no job fetches those. [wanted]: some that the vault needs all the same. */
    fun leaveOut(setId: ObjectId, account: ByteArray, names: Collection<String>, wanted: Set<String> = emptySet()): Unit = turn.exclusive {
        val known = readKnown()?.takeIf { it.of == headOf(setId, account) } ?: return@exclusive
        val now = known.names.filterTo(HashSet()) { it !in wanted }
        names.filterTo(now) { PIECE_NAME.matches(it) && it !in wanted }
        if (now != known.names) writeKnown(known.of, known.at, now)
    }

    /** When the set was last looked at, by a job or by the open vault (ms); 0: never, as far as this file knows. */
    fun lookedAt(setId: ObjectId, account: String): Long = turn.exclusive { readKnown()?.takeIf { it.of == headOf(setId, tagOf(account)) }?.at ?: 0L }

    /** The open vault's marks: up to which change record it has merged each other phone. After every merge, a sync's too. */
    fun writeRead(setId: ObjectId, account: String, marks: Map<ObjectId, Long>): Unit = turn.exclusive {
        val lines = listOf("${setId.toHex()} ${hexOf(tagOf(account))}") + marks.map { (device, n) -> "${device.toHex()} $n" }.sorted()
        val bytes = lines.joinToString("\n").encodeToByteArray()
        if (noBackup.exists(READ) && runCatching { noBackup.readBytes(READ).contentEquals(bytes) }.getOrDefault(false)) return@exclusive
        makeFolder(DIR)
        noBackup.writeDurably(READ_TMP, bytes)
        noBackup.rename(READ_TMP, READ)
        noBackup.syncDirectory(DIR)
    }

    /** A sync of the open vault read more than any fetch: `lists/`, a fetch under way and the pieces go. [writeRead] and [knows] stay. */
    fun empty(): Unit = turn.exclusive { drop(LISTS, NEXT, THUMBS) }

    /** Everything this class keeps. */
    fun forget(): Unit = turn.exclusive { drop(LISTS, NEXT, THUMBS, READ, READ_TMP, KNOWN, KNOWN_TMP) }

    // ---- The job -------------------------------------------------------------------------------

    /** Grows whenever lists go ([begin]). */
    fun moment(): Long = turn.exclusive { changes }

    /** What [writeRead] said for this set and account; empty when it is of another, or cannot be read: then everything is fetched. */
    fun readMarks(setId: ObjectId, account: String): Map<ObjectId, Long> = turn.exclusive { marksOf(setId, account) }

    /**
     * Starts a fetch: the set [setId] on [account] was listed as [files], each name once, right after [at] (ms). [me]: this phone in the set. What an
     * earlier fetch left half done goes; `lists/` stays until [Fetch.finish]. [since]: [moment] as it was before the caller asked whether Drive is on at all. If lists
     * were let go of after that, by a duress unlock say, this one makes no folder and keeps nothing.
     */
    fun begin(setId: ObjectId, account: String, me: ObjectId, at: Long, files: List<Entry>, since: Long? = null): Fetch = turn.exclusive {
        val rows = files.associateBy { it.name }
        require(rows.size == files.size) { "a name once" }
        if (since != null && since != changes) return@exclusive Fetch(setId, tagOf(account), at, rows, SetSync.recordsToRead(rows.keys, me, emptyMap()), born = -1)
        settle()
        val last = listingIn(LISTS)?.takeIf { it.isOf(setId, account) }?.rows.orEmpty()
        drop(NEXT)
        makeFolder(NEXT)
        val wanted = SetSync.recordsToRead(rows.keys, me, marksOf(setId, account))
        val fetch = Fetch(setId, tagOf(account), at, rows, wanted, changes)
        for (name in wanted) last[name]?.takeIf { it.entry.isSameFile(rows.getValue(name)) }?.let { old -> bytesOf(LISTS, old)?.let { fetch.keep(name, it) } }
        fetch
    }

    /**
     * One fetch. **The order**: every name of [missing] is downloaded and given to [put]; then [finish]; then the previews and small files that
     * the vault lacks, with [putPiece]. After [empty] or [forget] nothing of it is kept any more.
     */
    inner class Fetch internal constructor(
        private val setId: ObjectId,
        private val tag: ByteArray,
        private val at: Long,
        private val files: Map<String, Entry>,
        private val wanted: Set<String>,
        private val born: Long,
    ) {
        private val kept = HashMap<String, ByteArray>()
        private var finished = false

        /** What still has to be downloaded. What Drive has as it was at the last whole fetch is here already. Of `head` only [SetSync.HEAD_BYTES_READ] bytes. */
        val missing: Set<String> get() = wanted.filterTo(LinkedHashSet()) { it !in kept }

        /** The whole of the record [name], as Drive gave it. */
        fun put(name: String, bytes: ByteArray): Unit = turn.exclusive {
            check(!finished && name in wanted) { "not asked for" }
            keep(name, bytes)
        }

        internal fun keep(name: String, bytes: ByteArray) {
            if (born != changes) return
            noBackup.writeDurably("$NEXT/${fileOf(name)}", bytes)
            kept[name] = VaultCrypto.hash(bytes)
        }

        /**
         * Everything is there: this is the last whole fetch from now on. False, and `lists/` stays as it was, if something is missing, if
         * the lists were emptied meanwhile, or if [mayStill] says no: the vault opened, or Drive is off or on another account.
         */
        fun finish(mayStill: () -> Boolean): Boolean = turn.exclusive {
            if (finished || missing.isNotEmpty() || born != changes || !mayStill()) return@exclusive false
            noBackup.syncDirectory(NEXT)
            noBackup.writeDurably("$NEXT/$LISTING_TMP", encode(Listing(setId.toByteArray(), tag, at, files.mapValues { Row(it.value, kept[it.key]) })))
            noBackup.rename("$NEXT/$LISTING_TMP", "$NEXT/$LISTING")
            noBackup.syncDirectory(NEXT)
            finished = true
            settle()
            true
        }

        /**
         * A preview or a small file of this set, whole, for the opening. False, and it is not kept, when it is not what Drive listed (its
         * length, and its SHA-256 where Drive gives one), or the lists were emptied meanwhile.
         */
        fun putPiece(name: String, bytes: ByteArray): Boolean = turn.exclusive {
            val listed = files[name] ?: return@exclusive false
            if (!PIECE_NAME.matches(name) || born != changes || listed.size != bytes.size.toLong()) return@exclusive false
            if (listed.sha256 != null && hexOf(VaultCrypto.streamingSha256().also { it.update(bytes) }.finish()) != listed.sha256) return@exclusive false
            makeFolder(THUMBS)
            noBackup.writeDurably("$THUMBS/$PIECE_TMP", bytes)
            noBackup.rename("$THUMBS/$PIECE_TMP", "$THUMBS/$name")
            noBackup.syncDirectory(THUMBS)
            true
        }

        /**
         * The previews, and the files of up to [smallUpTo] bytes that are new, which this phone may lack: neither waiting here already, nor known
         * from an earlier look. The caller leaves out what the vault holds. Previews first.
         */
        fun pieces(smallUpTo: Long): List<Entry> = turn.exclusive {
            if (born != changes) return@exclusive emptyList()
            val known = readKnown()?.takeIf { it.of == headOf(setId, tag) }
            files.values.filter { f ->
                PIECE_NAME.matches(f.name) && f.name !in known?.names.orEmpty() && !noBackup.exists("$THUMBS/${f.name}") &&
                    if (f.name.endsWith(PREVIEW)) f.size <= PREVIEW_AT_MOST else known != null && f.size <= smallUpTo
            }.sortedBy { !it.name.endsWith(PREVIEW) }
        }

        /** Those of [names] that are previews or files of up to [smallUpTo] bytes and do not wait here yet, in the order given, known from an earlier look or not. */
        fun named(names: List<String>, smallUpTo: Long): List<Entry> = turn.exclusive {
            if (born != changes) return@exclusive emptyList()
            names.mapNotNull { files[it] }.filter { f ->
                PIECE_NAME.matches(f.name) && f.size <= (if (f.name.endsWith(PREVIEW)) PREVIEW_AT_MOST else smallUpTo) && !noBackup.exists("$THUMBS/${f.name}")
            }
        }

        /** The look is over, whole or not: from now on no small file of this listing is new, but for [still], which it wanted and did not get. */
        fun settled(smallUpTo: Long, still: Set<String>): Unit = turn.exclusive {
            if (born != changes) return@exclusive
            val of = headOf(setId, tag)
            val before = readKnown()?.takeIf { it.of == of }?.names.orEmpty()
            val now = before.filterTo(HashSet()) { it in files }
            files.values.mapNotNullTo(now) { f -> f.name.takeIf { PIECE_NAME.matches(it) && !it.endsWith(PREVIEW) && f.size <= smallUpTo && it !in still } }
            writeKnown(of, at, now)
        }
    }

    /** `known`: its first line says of which set and account it is. */
    private class Known(val of: String, val at: Long, val names: Set<String>)

    private fun headOf(setId: ObjectId, tag: ByteArray) = "${setId.toHex()} ${hexOf(tag)}"

    /** Null also when it cannot be read. */
    private fun readKnown(): Known? {
        val lines = runCatching { if (noBackup.exists(KNOWN)) noBackup.readBytes(KNOWN).decodeToString().lines() else null }.getOrNull() ?: return null
        val at = lines.first().substringAfterLast(' ').toLongOrNull() ?: return null
        val names = lines.drop(1).toHashSet()
        return if (names.all { PIECE_NAME.matches(it) }) Known(lines.first().substringBeforeLast(' '), at, names) else null
    }

    private fun writeKnown(of: String, at: Long, names: Set<String>) {
        makeFolder(DIR)
        noBackup.writeDurably(KNOWN_TMP, (listOf("$of $at") + names.sorted()).joinToString("\n").encodeToByteArray())
        noBackup.rename(KNOWN_TMP, KNOWN)
        noBackup.syncDirectory(DIR)
    }

    // ---- The folders. Only under [turn]. ---------------------------------------------------------

    private class Listing(val setId: ByteArray, val tag: ByteArray, val at: Long, val rows: Map<String, Row>) {
        fun isOf(set: ObjectId, account: String) = setId.contentEquals(set.toByteArray()) && tag.contentEquals(tagOf(account))
    }

    /** A `next/` with its `listing` is whole and newer: it takes the place of `lists/`, also when the process died on the way to that. */
    private fun settle() {
        if (!noBackup.isDirectory(NEXT) || listingIn(NEXT) == null) return
        if (noBackup.isDirectory(LISTS)) noBackup.deleteRecursively(LISTS)
        noBackup.rename(NEXT, LISTS)
        noBackup.syncDirectory(DIR)
    }

    private fun marksOf(setId: ObjectId, account: String): Map<ObjectId, Long> {
        val lines = runCatching { if (noBackup.exists(READ)) noBackup.readBytes(READ).decodeToString().lines() else null }.getOrNull() ?: return emptyMap()
        if (lines.first() != "${setId.toHex()} ${hexOf(tagOf(account))}") return emptyMap()
        val marks = HashMap<ObjectId, Long>()
        for (line in lines.drop(1)) {
            val m = MARK.matchEntire(line) ?: return emptyMap()
            marks[idOf(m.groupValues[1])] = m.groupValues[2].toLongOrNull() ?: return emptyMap()
        }
        return marks
    }

    private fun listingIn(folder: String): Listing? =
        runCatching { if (noBackup.exists("$folder/$LISTING")) noBackup.readBytes("$folder/$LISTING") else null }.getOrNull()?.let { bytes -> runCatching { parse(bytes) }.getOrNull() }

    /** The bytes kept of [row] in [folder], null if they are not here or not the ones that were written. */
    private fun bytesOf(folder: String, row: Row): ByteArray? {
        val kept = row.kept ?: return null
        val path = "$folder/${fileOf(row.entry.name)}"
        return runCatching { if (noBackup.exists(path)) noBackup.readBytes(path) else null }.getOrNull()?.takeIf { VaultCrypto.hash(it).contentEquals(kept) }
    }

    private fun drop(vararg paths: String) {
        changes++
        val there = paths.filter { noBackup.exists(it) }
        if (there.isEmpty()) return
        for (path in there) noBackup.deleteRecursively(path)
        if (noBackup.isDirectory(DIR)) noBackup.syncDirectory(DIR)
    }

    private fun makeFolder(path: String) {
        if (noBackup.isDirectory(path)) return
        noBackup.createDirectories(path)
        noBackup.syncDirectory(DIR)
    }

    /**
     * `listing`: "VLST"(4) ‖ u8 version 1 ‖ set_id(16) ‖ BLAKE2b-256 of the account ‖ u64 at ‖ u32 count ‖ (text name ‖ u64 size ‖ u8 flags (1 sha,
     * 2 kept) ‖ [SHA-256] ‖ [BLAKE2b-256 of the kept bytes] ‖ text drive_id ‖ text modified)* ‖ BLAKE2b-256 of every preceding byte. A text is
     * u16 length ‖ UTF-8. App state, not a format that any other reader sees.
     */
    private fun encode(listing: Listing): ByteArray {
        val parts = ArrayList<ByteArray>(listing.rows.size * 6 + 6)
        fun text(s: String) = s.encodeToByteArray().let { parts += VaultCrypto.u16(it.size); parts += it }
        parts += MAGIC
        parts += byteArrayOf(VERSION)
        parts += listing.setId
        parts += listing.tag
        parts += VaultCrypto.u64(listing.at)
        parts += VaultCrypto.u32(listing.rows.size.toLong())
        for (row in listing.rows.values) {
            text(row.entry.name)
            parts += VaultCrypto.u64(row.entry.size)
            val sha = row.entry.sha256?.takeIf { SHA.matches(it) }
            parts += byteArrayOf(((if (sha != null) 1 else 0) or (if (row.kept != null) 2 else 0)).toByte())
            if (sha != null) parts += ByteArray(HASH) { sha.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            if (row.kept != null) parts += row.kept
            text(row.entry.driveId)
            text(row.entry.modified)
        }
        val out = ByteArray(parts.sumOf { it.size } + HASH)
        var to = 0
        for (part in parts) { part.copyInto(out, to); to += part.size }
        VaultCrypto.hash(out.copyOfRange(0, to)).copyInto(out, to)
        return out
    }

    /** Null, or a throw, for anything but one whole listing. */
    private fun parse(bytes: ByteArray): Listing? {
        val end = bytes.size - HASH
        if (end < MAGIC.size + 1 || !VaultCrypto.hash(bytes.copyOfRange(0, end)).contentEquals(bytes.copyOfRange(end, bytes.size))) return null
        var from = 0
        fun take(n: Int): ByteArray {
            require(n >= 0 && n <= end - from) { "past the end" }
            return bytes.copyOfRange(from, from + n).also { from += n }
        }
        fun text(): String = take(take(2).let { (it[0].toInt() and 0xFF) or ((it[1].toInt() and 0xFF) shl 8) }).decodeToString()
        if (!take(MAGIC.size).contentEquals(MAGIC) || take(1)[0] != VERSION) return null
        val setId = take(16)
        val tag = take(HASH)
        val at = VaultCrypto.readU64(take(8), 0)
        val count = VaultCrypto.readU32(take(4), 0)
        val rows = LinkedHashMap<String, Row>()
        for (i in 0 until count) {
            val name = text()
            val size = VaultCrypto.readU64(take(8), 0)
            val flags = take(1)[0].toInt()
            val sha = if (flags and 1 != 0) hexOf(take(HASH)) else null
            val kept = if (flags and 2 != 0) take(HASH) else null
            rows[name] = Row(Entry(name, size, sha, driveId = text(), modified = text()), kept)
        }
        return if (from == end) Listing(setId, tag, at, rows) else null
    }

    internal companion object {
        private const val DIR = BackupSetStore.DIR
        private const val LISTS = "$DIR/lists"
        private const val NEXT = "$DIR/next"
        private const val THUMBS = "$DIR/thumbs"
        private const val READ = "$DIR/read"
        private const val READ_TMP = "$DIR/read.tmp"
        private const val KNOWN = "$DIR/known"
        private const val KNOWN_TMP = "$DIR/known.tmp"

        /** No record's file is named so: those have a `_` or are `keys` or `head`. */
        private const val LISTING = "listing"
        private const val LISTING_TMP = "listing.tmp"
        private const val PIECE_TMP = "piece.tmp"

        private val MAGIC = "VLST".encodeToByteArray()
        private const val VERSION: Byte = 1
        private const val HASH = VaultCrypto.HASH_BYTES
        private val SHA = Regex("^[0-9a-f]{64}$")
        private val MARK = Regex("^([0-9a-f]{32}) ([0-9]{1,19})$")

        /** One folder and no more: `d/<id>/log/<n>` is `d_<id>_log_<n>`. Only names that [SetSync.recordsToRead] knows get here. */
        private fun fileOf(name: String) = name.replace('/', '_')

        private const val PREVIEW = ".thumb"

        /** A preview is 66 KB; whoever can write to the owner's Drive could name anything so. */
        private const val PREVIEW_AT_MOST = 1024L * 1024

        /** The account's email is compared as Google does, without regard to case. */
        fun tagOf(account: String) = VaultCrypto.hash("backupset/lists ".encodeToByteArray() + account.lowercase().encodeToByteArray())

        private fun idOf(hex: String) = ObjectId.of(ByteArray(16) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() })

        /** Held for short file work only, never with another lock taken inside it. */
        private val turn = UseGuard()

        /** Grows, under [turn], whenever lists go: a fetch that began before that keeps nothing more. */
        private var changes = 0L
    }
}
