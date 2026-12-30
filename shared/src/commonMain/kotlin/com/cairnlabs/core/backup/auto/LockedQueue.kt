package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.PhoneRoom
import com.cairnlabs.core.backup.set.ArrivingFiles
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.sync.SyncStore

/** How [ArrivingFiles.fetch] ended for one file. A failure of the network throws, and what came of the file stays. */
internal enum class Fetched {
    /** All of it is here, as long as Drive has it, and with Drive's own SHA-256 where it gives one. */
    HERE,

    /** What came is not what Drive has: it is gone again. */
    WRONG,

    /** The files were let go of meanwhile. */
    OVER,
}

/** So much of a large file is asked for at once, as everywhere. */
private const val PART_BYTES = 4L * 1024 * 1024

/**
 * docs/DESIGN_CLOUD_2.md, part C: [name], [size] bytes long on Drive, into `vault/arriving/`: it goes on where it was cut off. [goOn] runs before every request and
 * once more before what it brought is written, and throws to end it. [store] has just listed or found the file. Needs no key.
 */
internal fun ArrivingFiles.fetch(store: SyncStore, name: String, size: Long, since: Long, goOn: () -> Unit, progress: (got: Long) -> Unit = {}): Fetched {
    var at = size(name)
    if (at > size) {
        drop(name)
        at = 0L
    }
    while (at < size) {
        goOn()
        val part = store.readRange(name, at, minOf(size, at + PART_BYTES) - 1)
        if (part.isEmpty() || at + part.size > size) throw DestinationException(Problem.FAILED)
        goOn()
        if (!append(name, at, part, since)) return Fetched.OVER
        at += part.size
        progress(at)
    }
    val sha = store.fingerprint(name) ?: return Fetched.HERE // the open vault opens it whole all the same
    if (isWhole(name, sha, goOn)) return Fetched.HERE
    drop(name)
    return Fetched.WRONG
}

/**
 * docs/DESIGN_CLOUD_2.md, part C: what is still wanted of the set, fetched by the job after the app was closed, **without any key**: the job's half of
 * [DownloadQueue], after the rest of its look ([LockedFetch]) and by its rules. The previews and small files among them went into `thumbs/` with the others by then;
 * these are the large ones, in the order of [com.cairnlabs.core.backup.set.Wanted]. The next opening looks at each and moves it into the vault.
 *
 * It stops at the first file that would leave less than a tenth of the phone free ([PhoneRoom]), and never makes room.
 */
class LockedQueue(
    private val bundles: BackupSetStore,
    private val arriving: ArrivingFiles,
    private val free: () -> Long,
    private val total: () -> Long,
) {
    /** From before the job asked whether Drive is still on. */
    internal fun moment(): Long = arriving.moment()

    /** What is wanted of the set [setId] on [account], in its order. */
    internal fun wanted(setId: ObjectId, account: String): List<String> = bundles.readWanted()?.takeIf { it.isOf(setId, account) }?.names.orEmpty()

    /** Whether [bytes] more leave a tenth of the phone free. */
    internal fun hasRoomFor(bytes: Long): Boolean = PhoneRoom.fits(free(), total(), bytes)

    /** [names] wait here for the next opening. */
    internal fun came(setId: ObjectId, account: String, names: Set<String>) {
        if (names.isNotEmpty()) bundles.changeWanted(setId, account) { all -> all.filter { it !in names } }
    }

    /**
     * [onDrive]: the listing that [store] just made. [holds]: whether the vault has a file. [smallUpTo]: previews, and files up to this size, are not brought here.
     * Throws as [store] and [goOn] do; what came by then counts.
     */
    internal fun run(store: SyncStore, setId: ObjectId, account: String, onDrive: Map<String, Long>, holds: (String) -> Boolean, smallUpTo: Long, since: Long, goOn: () -> Unit) {
        // What the set does not have cannot come, and no job is queued for it again. The list of the vault still says where it was.
        came(setId, account, wanted(setId, account).filterTo(HashSet()) { it !in onDrive })
        var failed = 0
        for (name in wanted(setId, account)) {
            val size = onDrive[name] ?: continue
            if (name.endsWith(".thumb") || size <= smallUpTo) continue
            if (holds(name)) {
                came(setId, account, setOf(name))
                continue
            }
            goOn()
            val left = size - minOf(size, arriving.size(name))
            if (left > 0L && !hasRoomFor(left)) return
            val end = try {
                arriving.fetch(store, name, size, since, goOn)
            } catch (e: DestinationException) {
                if (e.problem != Problem.FAILED || ++failed >= GIVES_UP_AFTER) throw e
                continue
            }
            when (end) {
                Fetched.HERE -> { failed = 0; came(setId, account, setOf(name)) }
                Fetched.WRONG -> if (++failed >= GIVES_UP_AFTER) return // still wanted: the next run asks again
                Fetched.OVER -> return
            }
        }
    }

    private companion object {
        /** So many files in a row that Drive does not give: it is not the files. */
        const val GIVES_UP_AFTER = 3
    }
}

/** Step 2, part C, on `vaultIo` after a lock: files of the backup are still wanted, and Drive backup is on, so a job has to go on with them. */
fun downloadsWait(states: AutoBackupStateStore, bundles: BackupSetStore, cloudItems: Boolean = CLOUD_ITEMS): Boolean = cloudItems && states.driveIsOn() && bundles.hasWanted()
