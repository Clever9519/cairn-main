package com.cairnlabs.core.backup.drive

import com.cairnlabs.core.backup.set.ArraySource
import com.cairnlabs.core.backup.set.BackupSetSource
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.PIECE_NAME
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.sync.SyncNames

/**
 * One backup set on a Google account, as the "Choose a backup" list shows it
 * (P10.9 decision 3). **Only Drive's own metadata** (Review Focus 4): nothing
 * sealed is read before the 12 words.
 *
 * @property hex the set folder's name, the set id in lower-case hex (§24.2).
 * @property folderId Drive's id for that folder.
 * @property lastUploadAt when the set last changed ([lastUploadOf]), in ms since the epoch; 0 if Drive's text could not be read.
 * @property bytes the total size of the folder's files.
 */
data class DriveSetSummary(val hex: String, val folderId: String, val lastUploadAt: Long, val bytes: Long)

/** A set a phone can restore from: one with `keys` (§26.2; since version 3 it has no head), or an older app's, with a `head` only. */
internal fun isSet(files: List<DriveFile>): Boolean = files.any { it.name == SyncNames.KEYS || it.name == BackupSetV1.HEAD }

/**
 * When a set's [files] last changed, 0 if it is none ([isSet]). A v1 set: its newest head. A v2 set (one with `keys`, §26): its
 * newest file, whichever phone wrote it (P35.15). Only one phone of a set writes the head, so going by that showed a set
 * another phone had just backed up to as older than a set nobody used.
 */
internal fun lastUploadOf(files: List<DriveFile>): Long {
    val whole = if (files.any { it.name == SyncNames.KEYS }) files else files.filter { it.name == BackupSetV1.HEAD }
    return whole.maxOfOrNull { parseDriveTime(it.modifiedTime) } ?: 0L
}

/**
 * The backup sets on one Google account (P10.9): [list] finds them and [open]
 * reads one for a restore. One request at a time, through [client] and so
 * through the gate (rule 3).
 *
 * A downloaded piece is ciphertext. It is kept in [temp] at
 * `[tempDir]/drive-piece`, one at a time (rule 6); [close] deletes it. The
 * restore's temp folder is also deleted on success and on dispose, and swept
 * at every launch.
 *
 * Not thread safe: the restore uses it from its one worker.
 *
 * @param sleep waits this many ms between tries of a range.
 */
class DriveSets(
    private val client: DriveClient,
    private val temp: VaultFileSystem,
    private val tempDir: String,
    private val sleep: (Long) -> Unit,
) : AutoCloseable {

    /** What [list] saw in each set folder, by folder id, so [open] does not list it again. */
    private val listings = HashMap<String, List<DriveFile>>()

    private val piecePath = if (tempDir.isEmpty()) PIECE_FILE else "$tempDir/$PIECE_FILE"

    /**
     * Every set on the account, newest first (decision 3): the folders in
     * appDataFolder whose names are exactly 32 lower-case hex characters and
     * that hold a `keys` or a `head` file. Drive allows two folders of one name (P10.8
     * decision 11); of those, the one uploaded to last is shown.
     */
    fun list(): List<DriveSetSummary> {
        val summaries = mutableListOf<DriveSetSummary>()
        for (folder in client.listSetFolders()) {
            if (!SET_NAME.matches(folder.name)) continue
            val files = client.list(folder.id)
            if (!isSet(files)) continue
            listings[folder.id] = files
            summaries += DriveSetSummary(folder.name, folder.id, lastUploadOf(files), files.sumOf { it.size })
        }
        return summaries
            .groupBy { it.hex }.values.map { same -> same.maxWith(compareBy<DriveSetSummary>({ it.lastUploadAt }, { it.folderId })) }
            .sortedWith(compareByDescending<DriveSetSummary> { it.lastUploadAt }.thenBy { it.hex })
    }

    /** The set [summary] names, for `restoreFromSet`. */
    fun open(summary: DriveSetSummary): BackupSetSource {
        val files = listings[summary.folderId] ?: client.list(summary.folderId).also { listings[summary.folderId] = it }
        return DriveSetSource(summary.hex, files)
    }

    /** Deletes the downloaded piece, if any. */
    override fun close() {
        current = null
        runCatching { temp.delete(piecePath) }
    }

    /** Drive's file id of the piece now in [piecePath], whole; null if none is. An id, not a name, so two sets never share it. */
    private var current: String? = null

    /**
     * P34.5: [summary]'s folder as a §26.1 store, for a join. Nothing to resume:
     * a join only downloads and writes small records.
     */
    fun syncStore(summary: DriveSetSummary): com.cairnlabs.core.sync.SyncStore =
        DriveSyncStore(client, summary.hex, resume = { null }, saveResume = { }, stop = { false }, knownFolderId = summary.folderId)

    private inner class DriveSetSource(hex: String, files: List<DriveFile>) : BackupSetSource {

        private val parsedId = ByteArray(16) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

        private val heads = files.filter { it.name == BackupSetV1.HEAD }.sortedWith(NEWEST_FIRST)

        /** The newest file of each piece name: a duplicate (P10.8 decision 11) is passed over. */
        private val pieces: Map<String, DriveFile> =
            files.filter { PIECE_NAME.matches(it.name) }.groupBy { it.name }.mapValues { (_, same) -> same.sortedWith(NEWEST_FIRST).first() }

        override val setId: ByteArray get() = parsedId.copyOf()

        /** Every `head` file, newest first, downloaded into memory: a damaged newest one leaves the older to try. None in a version 3 set. */
        override fun heads(): List<RandomAccessSource> = heads.map { ArraySource(withRetries { client.download(it.id) }) }

        /**
         * The piece [name], downloaded into [piecePath] in [RANGE] ranges, or
         * null when the set has no such file (the restore then leaves its item
         * out). The same name asked for again is not downloaded again; a
         * different one replaces it. A download that still fails after the
         * retries throws [DestinationException] (UNREACHABLE, or SIGNED_OUT from
         * the token): that is not a fault of the piece, so the restore stops.
         */
        override fun openPiece(name: String): FileSource? {
            require(PIECE_NAME.matches(name)) { "not a piece name" }
            val file = pieces[name] ?: return null
            if (current == file.id && temp.exists(piecePath)) return temp.openRead(piecePath)
            current = null
            temp.delete(piecePath)
            if (tempDir.isNotEmpty() && !temp.isDirectory(tempDir)) temp.createDirectories(tempDir)
            try {
                download(file)
            } catch (e: Throwable) {
                runCatching { temp.delete(piecePath) }
                throw e
            }
            current = file.id
            return temp.openRead(piecePath)
        }

        private fun download(file: DriveFile) {
            temp.openWrite(piecePath).use { sink ->
                var written = 0L
                while (written < file.size) {
                    val to = minOf(written + RANGE, file.size) - 1
                    val from = written
                    val bytes = withRetries { client.downloadRange(file.id, from, to) }
                    if (bytes.size.toLong() != to - from + 1) throw DestinationException(Problem.FAILED)
                    sink.write(bytes, 0, bytes.size)
                    written += bytes.size
                }
            }
        }
    }

    /**
     * [block], tried again after a network failure at most [TRIES] more times,
     * after 1, 2 and 4 s; the next try starts from the bytes already written.
     * Any other problem is thrown at once.
     */
    private fun <T> withRetries(block: () -> T): T {
        var tries = 0
        while (true) {
            try {
                return block()
            } catch (e: DestinationException) {
                if (e.problem != Problem.UNREACHABLE || tries == TRIES) throw e
                sleep(1000L shl tries)
                tries++
            }
        }
    }

    private fun newest(files: List<DriveFile>): DriveFile? = files.sortedWith(NEWEST_FIRST).firstOrNull()

    companion object {
        /** The one downloaded piece, under the restore's temp folder. */
        const val PIECE_FILE = "drive-piece"

        /** 8 MiB per range request (decision 4). */
        const val RANGE = 8L * 1024 * 1024

        /** Tries after the first, per range (decision 4). */
        const val TRIES = 3

        private val SET_NAME = Regex("^[0-9a-f]{32}$")

        private val NEWEST_FIRST = compareByDescending<DriveFile> { parseDriveTime(it.modifiedTime) }
            .thenByDescending { it.modifiedTime }
            .thenByDescending { it.id }
    }
}

/**
 * Drive's RFC 3339 UTC time (`2026-11-18T09:14:03.123Z`, the fraction
 * optional, 1 to 9 digits) in ms since the epoch; anything else is 0, which
 * the screen shows as "Last upload unknown".
 */
fun parseDriveTime(s: String): Long {
    val m = DRIVE_TIME.matchEntire(s) ?: return 0
    val (y, mo, d, h, mi, se) = m.destructured
    val year = y.toInt()
    val month = mo.toInt()
    val day = d.toInt()
    val hour = h.toInt()
    val minute = mi.toInt()
    val second = se.toInt()
    if (month !in 1..12 || day !in 1..daysIn(year, month) || hour > 23 || minute > 59 || second > 59) return 0
    val fraction = m.groupValues[7]
    val millis = if (fraction.isEmpty()) 0 else fraction.padEnd(3, '0').substring(0, 3).toInt()
    val days = daysFromCivil(year, month, day)
    return ((days * 24 + hour) * 60 + minute) * 60_000L + second * 1000L + millis
}

private val DRIVE_TIME = Regex("^(\\d{4})-(\\d{2})-(\\d{2})T(\\d{2}):(\\d{2}):(\\d{2})(?:\\.(\\d{1,9}))?Z$")

private fun daysIn(year: Int, month: Int): Int = when (month) {
    2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
    4, 6, 9, 11 -> 30
    else -> 31
}

/** Days from 1970-01-01 to the date (Howard Hinnant's days_from_civil). */
private fun daysFromCivil(year: Int, month: Int, day: Int): Long {
    val y = (if (month <= 2) year - 1 else year).toLong()
    val era = (if (y >= 0) y else y - 399) / 400
    val yoe = y - era * 400
    val mp = (month + 9) % 12
    val doy = (153 * mp + 2) / 5 + day - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    return era * 146097 + doe - 719468
}
