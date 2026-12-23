package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.Outbox
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore

/** How [OutboxRun.send] ended. */
enum class OutboxEnd {
    /** The record is on Drive, and every piece it needs. */
    SENT,

    /** The set is not one this phone syncs with yet (no `keys`, or this phone has no place in it). Nothing was sent. */
    NOT_OURS,

    /**
     * Only a sync can go on: another phone took this one's place, a file was edited or deleted since the lock, another
     * record has this number, or a record before it is missing. What went up stays; the sync finds it there.
     */
    WAITS,

    /** Asked to stop on the way. */
    STOPPED,
}

/**
 * P35.21: sends an [Outbox] to its Drive set (§26) without any key: the pieces its record needs, then the record. The
 * record goes last, so no phone hears of a photo that is not there, and **never over another**: a `log/<n>` is written
 * once. Deletes nothing and writes no other file of the set.
 *
 * Before every upload it asks whether another phone took this one's place (§26.7). One run at a time, and never beside
 * the open vault's sync ([DriveTurn]).
 *
 * @param pieces opens a piece on this phone by its name, or null if it is gone.
 * @param isCurrent whether the outbox is still the one on the phone, and Drive still on.
 */
class OutboxRun(
    private val store: SyncStore,
    private val pieces: (String) -> FileSource?,
    private val stop: () -> Boolean,
    private val isCurrent: () -> Boolean,
) {
    /** [onProgress] gets (done, total) of the items whose file is sent, first with 0 done, if there are any. Throws as [store] does. */
    fun send(box: Outbox, onProgress: (Int, Int) -> Unit = { _, _ -> }): OutboxEnd {
        if (stop()) return OutboxEnd.STOPPED
        val me = box.deviceId
        val there = store.list()
        if (SyncNames.KEYS !in there || SyncNames.info(me) !in there || SyncNames.snap(me) !in there) return OutboxEnd.NOT_OURS
        if (SyncNames.revoked(me) in there) return OutboxEnd.WAITS
        val name = SyncNames.log(me, box.n)
        // Written by a run whose end was not kept, or by a sync cut short before its commit: then it holds other changes.
        if (name in there) return if (store.read(name).contentEquals(box.record)) OutboxEnd.SENT else OutboxEnd.WAITS
        // A reader stops at the first record missing. The newest of this phone's is always kept (§26.1).
        if (box.n > 1 && SyncNames.log(me, box.n - 1) !in there) return OutboxEnd.WAITS

        val missing = box.pieces.filter { it !in there }
        val items = missing.count { it.endsWith(BLOB) }
        var done = 0
        if (items > 0) onProgress(0, items)
        for (piece in missing) {
            if (stop()) return OutboxEnd.STOPPED
            if (!isCurrent()) return OutboxEnd.WAITS
            if (store.isThere(SyncNames.revoked(me))) return OutboxEnd.WAITS
            // An unlock during that request: its sync must not wait for a whole file (P35.26).
            if (stop()) return OutboxEnd.STOPPED
            val source = pieces(piece) ?: return OutboxEnd.WAITS
            source.use { store.upload(piece, it) }
            if (piece.endsWith(BLOB)) onProgress(++done, items)
        }
        if (stop()) return OutboxEnd.STOPPED
        if (!isCurrent() || store.isThere(SyncNames.revoked(me))) return OutboxEnd.WAITS
        // Asked last, after that request: an unlock meanwhile leaves the record to its sync (P35.26).
        if (stop()) return OutboxEnd.STOPPED
        store.write(name, box.record)
        return OutboxEnd.SENT
    }

    private companion object {
        const val BLOB = ".blob"
    }
}
