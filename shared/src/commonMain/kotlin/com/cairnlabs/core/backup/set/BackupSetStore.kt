package com.cairnlabs.core.backup.set

import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.engine.v2.NotesAtLock
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.io.VaultFileSystem

/**
 * Keeps the [SealedBundle] in `noBackupFilesDir/backupset/sealed` (P10.6, plan
 * decision 3). [noBackup] is rooted at `noBackupFilesDir`, so the bundle is in
 * no Android backup (rule 7). It holds only ciphertext and ids (rule 6), so it
 * is not swept at launch or lock.
 *
 * Written as every other app-state file is: a temp file, fsync, rename, fsync
 * of the directory (spec §9's rule). A crash leaves the old bundle or the new
 * one, never part of either; a leftover `sealed.tmp` is ignored by [read] and
 * replaced by the next [write].
 */
class BackupSetStore(private val noBackup: VaultFileSystem) {

    /** The bundle, or null if there is none or it is damaged. */
    fun read(): SealedBundle? {
        val bytes = runCatching { if (noBackup.exists(PATH)) noBackup.readBytes(PATH) else null }.getOrNull() ?: return null
        return SealedBundle.decode(bytes)
    }

    /** Replaces the bundle with [bundle], durably. */
    fun write(bundle: SealedBundle) {
        val bytes = bundle.encode()
        if (!noBackup.isDirectory(DIR)) {
            noBackup.createDirectories(DIR)
            noBackup.syncDirectory(ROOT)
        }
        noBackup.writeDurably(TMP, bytes)
        noBackup.rename(TMP, PATH)
        noBackup.syncDirectory(DIR)
    }

    /** P35.16: deletes the bundle alone, and the outbox of the vault it was for; the state file beside it stays, and what is wanted: a decoy never wants any. */
    fun forgetBundle(): Unit = outboxLock.exclusive {
        outboxChanges++
        for (path in listOf(PATH, TMP, OUTBOX, OUTBOX_TMP, HOLD, REPAIRED, REPAIRED_TMP) + BESIDE) noBackup.delete(path)
        if (noBackup.isDirectory(DIR)) noBackup.syncDirectory(DIR)
    }.also { LockedLists(noBackup).forget() }

    /** Deletes `backupset/` and everything in it: duress unlock and auto-wipe (plan decision 8). First the lists: a job that is fetching some makes no new folder for them. */
    fun forget() {
        runCatching { LockedLists(noBackup).forget() } // whatever it could not delete goes with the folder
        outboxLock.exclusive {
            outboxChanges++
            noBackup.deleteRecursively(DIR)
            noBackup.syncDirectory(ROOT)
        }
    }

    // ---- After a repair without the index ([BackupSets.folderNow]) ------------------------------------------------------

    /**
     * What a run to a folder must leave there although the bundle does not name it. [waiting]: the bundle is still the one from
     * before the repair, and everything stays; else the pieces of [names], which only that one named, or whose items a repair left out ([BackupSets.keepInFolder]). The names are those of sealed files.
     */
    class Repaired(val waiting: Boolean, val names: Set<String>) {
        fun leaves(name: String): Boolean = waiting || name in names
    }

    /** That of the set [setId]; null if there is none. One that cannot be read holds everything back. */
    fun repaired(setId: ByteArray): Repaired? {
        if (!runCatching { noBackup.exists(REPAIRED) }.getOrDefault(true)) return null
        val lines = runCatching { noBackup.readBytes(REPAIRED).decodeToString().lines() }.getOrDefault(emptyList())
        val first = lines.firstOrNull().orEmpty().split(' ')
        if (first.size != 2 || first[1] !in listOf(WAITING, ENDED)) return Repaired(waiting = true, emptySet())
        if (first[0] != BackupSetV1.folderName(setId)) return null
        return Repaired(first[1] == WAITING, lines.drop(1).filterTo(HashSet()) { PIECE_NAME.matches(it) })
    }

    /** Durably. One that says nothing any more is deleted. */
    fun writeRepaired(setId: ByteArray, now: Repaired) {
        if (!now.waiting && now.names.isEmpty()) {
            if (noBackup.exists(REPAIRED)) noBackup.delete(REPAIRED)
        } else {
            val lines = listOf("${BackupSetV1.folderName(setId)} ${if (now.waiting) WAITING else ENDED}") + now.names.sorted()
            noBackup.writeDurably(REPAIRED_TMP, lines.joinToString("\n").encodeToByteArray())
            noBackup.rename(REPAIRED_TMP, REPAIRED)
        }
        noBackup.syncDirectory(DIR)
    }

    // ---- The outbox (P35.21). The app and the backup job have stores of their own, so one lock for the process. --------

    /** The outbox, or null if there is none or it is damaged. */
    fun readOutbox(): Outbox? = outboxLock.exclusive { readOutboxHoldingLock() }

    /**
     * Keeps [next], made at a lock, for the job. False, and nothing is written, if
     * - the bundle is gone or of another set: the area was let go of meanwhile,
     * - the last sync saw an older app writing to the set ([holdOutbox]), or
     * - the job sent a record of the same number since [next] was made from the outbox before it, or a later one is there
     *   (sealed while the vault was open, P35.26). What [next] holds then waits for the next seal or sync.
     */
    fun keepOutbox(next: Outbox): Boolean = outboxLock.exclusive {
        if (noBackup.exists(HOLD) || read()?.setId?.contentEquals(next.setId.toByteArray()) != true) return@exclusive false
        val there = readOutboxHoldingLock()
        if (there != null && there.sameRunAs(next) && (there.n > next.n || there.sent && there.n == next.n)) return@exclusive false
        writeOutboxHoldingLock(next)
        true
    }

    /** [sent]'s record is on Drive. Does nothing if the outbox is another one by now, or gone. */
    fun markSent(sent: Outbox): Unit = outboxLock.exclusive {
        if (readOutboxHoldingLock()?.isSameAs(sent) == true) writeOutboxHoldingLock(sent.asSent())
    }

    /**
     * After a sync that committed [nextN] as the index's next number: what the outbox held is settled, unless a lock
     * right behind that commit already made the next one. [oldApp]: the sync saw an older app writing to the set, so no
     * outbox is kept until a sync sees none (§26.11: new phones stop uploading then).
     */
    fun settleOutbox(nextN: Long, oldApp: Boolean): Unit = outboxLock.exclusive {
        val there = noBackup.exists(OUTBOX)
        if (there && (oldApp || (readOutboxHoldingLock()?.committedN ?: 0L) < nextN)) deleteOutboxHoldingLock()
        val held = noBackup.exists(HOLD)
        if (oldApp && !held && noBackup.isDirectory(DIR)) noBackup.writeDurably(HOLD, ByteArray(0))
        if (!oldApp && held) noBackup.delete(HOLD)
    }

    /**
     * Step 2, part B, at the opening: the index took in what the job sent, and [nextN] is its next number now. As [settleOutbox], but it says
     * nothing of an older app: what the last look at the set found stays.
     */
    fun settleSent(nextN: Long): Unit = outboxLock.exclusive {
        if (noBackup.exists(OUTBOX) && (readOutboxHoldingLock()?.committedN ?: 0L) < nextN) deleteOutboxHoldingLock()
    }

    /** P35.26: Drive backup was turned off, or goes to another account; the bundle may stay, for the folder. Step 2: what was fetched from there goes too. */
    fun forgetOutbox() {
        outboxLock.exclusive {
            if (noBackup.exists(OUTBOX)) deleteOutboxHoldingLock()
            dropHoldingLock(BESIDE + WANTED_BOTH)
        }
        LockedLists(noBackup).forget()
    }

    // ---- Step 2, part B: what goes with the outbox ([LockedNotes]). Same lock, same rules: a file, or none. -----------------------------

    fun readNotes(): LockedNotes? = outboxLock.exclusive { bytesHoldingLock(NOTES)?.let(LockedNotes::decode) }

    fun readRemove(): LockedRemove? = outboxLock.exclusive { bytesHoldingLock(REMOVE)?.let(LockedRemove::decode) }

    fun readSnap(): LockedSnap? = outboxLock.exclusive { bytesHoldingLock(SNAP)?.let(LockedSnap::decode) }

    /**
     * After [keepOutbox] at a lock, by the area whose bundle is here. False when all of it was forgotten meanwhile. While an older app writes to the set (§26.11) nothing of it
     * is to go, but a job still has to know whose set to look at.
     */
    internal fun keepNotes(made: NotesAtLock): Boolean = outboxLock.exclusive {
        // First: the old names are of another moment.
        dropHoldingLock(listOf(REMOVE))
        if (!noBackup.isDirectory(DIR)) return@exclusive false
        val held = noBackup.exists(HOLD)
        replaceHoldingLock(NOTES, (if (held) made.notes.onlyWhatWent() else made.notes).encode())
        if (!held) made.remove?.let { replaceHoldingLock(REMOVE, it.encode()) }
        true
    }.also { kept -> if (kept) LockedLists(noBackup).leaveOut(made.notes.setId, made.notes.tag, made.purged) }

    /** By the area whose bundle is here. Not while an older app writes to the set. */
    fun keepSnap(snap: LockedSnap): Unit = outboxLock.exclusive { if (noBackup.isDirectory(DIR) && !noBackup.exists(HOLD)) replaceHoldingLock(SNAP, snap.encode()) }

    /** A bundle is here, whole or not. */
    fun hasBundle(): Boolean = noBackup.exists(PATH)

    /**
     * The vault is open: what the last lock left is not to go any more, but for a snapshot, which stays as true as it was. What went is kept, since
     * it says what is on Drive. The answer is all that was there; null, and nothing is left, if it is of another set.
     */
    fun takeBackNotes(setId: ByteArray): LockedNotes? = outboxLock.exclusive {
        dropHoldingLock(listOf(REMOVE))
        val notes = bytesHoldingLock(NOTES)?.let(LockedNotes::decode)?.takeIf { it.setId.toByteArray().contentEquals(setId) }
        if (notes == null) dropHoldingLock(listOf(NOTES)) else if (notes.waits) replaceHoldingLock(NOTES, notes.onlyWhatWent().encode())
        notes
    }

    /** The job's word on [notes], or on what it became since then by the same job; nothing if a lock or an unlock has made it another. */
    fun changeNotes(notes: LockedNotes, change: (LockedNotes) -> LockedNotes): LockedNotes = outboxLock.exclusive {
        val next = change(notes)
        if (bytesHoldingLock(NOTES)?.contentEquals(notes.encode()) == true) replaceHoldingLock(NOTES, next.encode())
        next
    }

    fun dropSnap(): Unit = outboxLock.exclusive { dropHoldingLock(listOf(SNAP)) }

    // ---- Step 2, part C: what is to be fetched ([Wanted]). No sync says or does that, so it stays beside one. ---------------------------

    /** Null: nothing is wanted, or it cannot be read. */
    fun readWanted(): Wanted? = outboxLock.exclusive { wantedHoldingLock() }

    /** Without reading it whole, for a lock: whether anything is to be fetched. */
    fun hasWanted(): Boolean = runCatching { noBackup.exists(WANTED) }.getOrDefault(false)

    /** Before there is a vault, and so before there is a bundle: a restore that is about to be done. One that names nothing is none. */
    fun writeWanted(next: Wanted): Unit = outboxLock.exclusive {
        if (!noBackup.isDirectory(DIR)) {
            noBackup.createDirectories(DIR)
            noBackup.syncDirectory(ROOT)
        }
        writeWantedHoldingLock(next)
    }

    /**
     * What is wanted of the set [setId] on [account] is what [change] makes of it, given the names so far, none for another set or account. The app and the
     * job both change it, so neither writes what it read before. False when the set was let go of meanwhile: this never makes the folder.
     */
    fun changeWanted(setId: ObjectId, account: String, change: (List<String>) -> List<String>): Boolean = outboxLock.exclusive {
        if (!noBackup.isDirectory(DIR)) return@exclusive false
        val before = wantedHoldingLock()?.takeIf { it.isOf(setId, account) }?.names.orEmpty()
        val next = change(before)
        if (next != before || next.isEmpty()) writeWantedHoldingLock(Wanted(setId, LockedLists.tagOf(account), next))
        true
    }

    fun dropWanted(): Unit = outboxLock.exclusive { dropHoldingLock(WANTED_BOTH) }

    private fun wantedHoldingLock(): Wanted? = bytesHoldingLock(WANTED)?.let(Wanted::decode)

    private fun writeWantedHoldingLock(next: Wanted) = if (next.names.isEmpty()) dropHoldingLock(WANTED_BOTH) else replaceHoldingLock(WANTED, next.encode())

    /** A sync of the open vault said all this itself. Not what is wanted: that stays until it is here, or the owner stops it. */
    fun dropNotes(): Unit = outboxLock.exclusive { dropHoldingLock(BESIDE) }

    private fun bytesHoldingLock(path: String): ByteArray? = runCatching { if (noBackup.exists(path)) noBackup.readBytes(path) else null }.getOrNull()

    private fun replaceHoldingLock(path: String, bytes: ByteArray) {
        noBackup.writeDurably("$path.tmp", bytes)
        noBackup.rename("$path.tmp", path)
        noBackup.syncDirectory(DIR)
    }

    private fun dropHoldingLock(paths: List<String>) {
        val there = paths.filter { noBackup.exists(it) }
        if (there.isEmpty()) return
        for (path in there) noBackup.delete(path)
        noBackup.syncDirectory(DIR)
    }

    /**
     * P36.18: the outbox that is not sent yet is not to go after all, since the owner chose another size for the photos in
     * it. The records the job sent before it still count, so what is kept is that they are there. Returns what is left.
     */
    fun takeBackOutbox(): Outbox? = outboxLock.exclusive {
        val there = readOutboxHoldingLock() ?: return@exclusive null
        if (there.sent) return@exclusive there
        if (there.before == 0) {
            deleteOutboxHoldingLock()
            return@exclusive null
        }
        there.recordBefore().also(::writeOutboxHoldingLock)
    }

    private fun readOutboxHoldingLock(): Outbox? =
        runCatching { if (noBackup.exists(OUTBOX)) noBackup.readBytes(OUTBOX) else null }.getOrNull()?.let(Outbox::decode)

    private fun writeOutboxHoldingLock(outbox: Outbox) {
        outboxChanges++
        noBackup.writeDurably(OUTBOX_TMP, outbox.encode())
        noBackup.rename(OUTBOX_TMP, OUTBOX)
        noBackup.syncDirectory(DIR)
    }

    private fun deleteOutboxHoldingLock() {
        outboxChanges++
        noBackup.delete(OUTBOX)
        noBackup.syncDirectory(DIR)
    }

    companion object {
        const val DIR = "backupset"
        private const val PATH = "$DIR/sealed"
        private const val TMP = "$DIR/sealed.tmp"
        private const val OUTBOX = "$DIR/outbox"
        private const val OUTBOX_TMP = "$DIR/outbox.tmp"

        /** Empty: there, no outbox is kept ([settleOutbox]). */
        private const val HOLD = "$DIR/outbox.hold"
        private const val REPAIRED = "$DIR/repaired"
        private const val REPAIRED_TMP = "$DIR/repaired.tmp"
        private const val WAITING = "waiting"
        private const val ENDED = "ended"
        private const val NOTES = "$DIR/notes"
        private const val REMOVE = "$DIR/remove"
        private const val SNAP = "$DIR/snap"
        private val BESIDE = listOf(NOTES, REMOVE, SNAP).flatMap { listOf(it, "$it.tmp") }

        /** Not one of [BESIDE]: every sync drops those. */
        private const val WANTED = "$DIR/wanted"
        private val WANTED_BOTH = listOf(WANTED, "$WANTED.tmp")
        private const val ROOT = ""

        /** Held for a short file operation only, never with another lock taken inside it. */
        private val outboxLock = UseGuard()

        /** Grows, under [outboxLock], with every write and delete of an outbox: a job need not read it again before each file. */
        @kotlin.concurrent.Volatile
        var outboxChanges = 0L
            private set
    }
}
