package com.cairnlabs.core.backup.set

import com.cairnlabs.core.crypto.UseGuard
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

    /** P35.16: deletes the bundle alone, and the outbox of the vault it was for; the state file beside it stays. */
    fun forgetBundle(): Unit = outboxLock.exclusive {
        outboxChanges++
        for (path in listOf(PATH, TMP, OUTBOX, OUTBOX_TMP, HOLD)) noBackup.delete(path)
        if (noBackup.isDirectory(DIR)) noBackup.syncDirectory(DIR)
    }

    /** Deletes `backupset/` and everything in it: duress unlock and auto-wipe (plan decision 8). */
    fun forget(): Unit = outboxLock.exclusive {
        outboxChanges++
        noBackup.deleteRecursively(DIR)
        noBackup.syncDirectory(ROOT)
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

    /** P35.26: Drive backup was turned off; the bundle may stay, for the folder. */
    fun forgetOutbox(): Unit = outboxLock.exclusive { if (noBackup.exists(OUTBOX)) deleteOutboxHoldingLock() }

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
        private const val ROOT = ""

        /** Held for a short file operation only, never with another lock taken inside it. */
        private val outboxLock = UseGuard()

        /** Grows, under [outboxLock], with every write and delete of an outbox: a job need not read it again before each file. */
        @kotlin.concurrent.Volatile
        var outboxChanges = 0L
            private set
    }
}
