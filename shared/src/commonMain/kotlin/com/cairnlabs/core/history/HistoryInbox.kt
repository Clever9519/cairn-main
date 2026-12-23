package com.cairnlabs.core.history

import com.cairnlabs.core.engine.v2.InboxCapture
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSource

/**
 * The locked half of Unlock history (P17.5, plan E4 and E5; spec §23): a wrong guess is sealed into the inbox as a
 * 16-byte event (`media_type` 4, `source` 7, `application/x-vault-event`) **with no key**. It lands in the vault
 * `inbox.pub` names, whose next unlock folds it in (§14.4) and [UnlockHistory.afterUnlock] merges it.
 */
object HistoryInbox {

    /** No note is written when the phone has less than this left (P17.5 fix round I2): the next guess's own write must still fit. */
    const val SPARE_BYTES: Long = 64L * 1024 * 1024

    /** No note is written while this many are already waiting in `inbox/`: the history keeps only 500 entries (I2). */
    const val MAX_WAITING = HistoryCodec.MAX_EVENTS

    /**
     * Whether something may be sealed into the inbox now (P17.5 fix round I2, and the intruder photo's too, P17.4): not
     * with [freeBytes] saying under [SPARE_BYTES] is left, nor with [MAX_WAITING] or more blobs already waiting in
     * `inbox/` (listed by name, nothing read). An unknown free size is allowed. A failure to look says no.
     */
    fun hasRoom(writer: InboxWriterV2, freeBytes: () -> Long? = { null }): Boolean = try {
        val free = freeBytes()
        !(free != null && free < SPARE_BYTES) && writer.waitingBlobs() < MAX_WAITING
    } catch (_: Throwable) {
        false
    }

    /**
     * Writes a wrong-guess event through [writer]: only `vault.hdr` and `inbox.pub` are read (§14.2), and `inbox/` is
     * listed by name. **Skipped** (returning false) when [hasRoom] says no. Every failure is swallowed (a missing or wrong
     * `inbox.pub`, a full disk, a killed write): history is a note beside the guess, never a part of it. Returns whether
     * the event was sealed, for the tests.
     *
     * @param photoAtMs the capture time of the intruder photo this guess started (P17.4), or 0 for none: it is kept in
     * the event's reserved bytes, and the history page finds the photo by it (a photo of `source` 7 with that `created_at`).
     */
    fun recordWrongGuess(writer: InboxWriterV2, nowMs: Long, freeBytes: () -> Long? = { null }, photoAtMs: Long = 0L): Boolean {
        val at = nowMs.coerceAtLeast(0)
        val link = if (photoAtMs in 1 until (1L shl 48)) photoAtMs else 0L
        val event = HistoryCodec.encodeEvent(HistoryEvent(HistoryKind.WRONG_GUESS, at, reserved = link))
        return try {
            if (!hasRoom(writer, freeBytes)) return false
            var served = false
            val content = ByteSource { into ->
                if (served) {
                    -1
                } else {
                    served = true
                    event.copyInto(into)
                    event.size
                }
            }
            writer.save(
                InboxCapture(mediaType = ItemV2.MEDIA_FILE, mimeType = ItemV2.MIME_EVENT, source = ItemV2.SOURCE_INBOX, createdAt = at),
                content,
                thumbnail = null,
            )
            true
        } catch (_: Throwable) {
            false
        } finally {
            event.fill(0)
        }
    }
}
