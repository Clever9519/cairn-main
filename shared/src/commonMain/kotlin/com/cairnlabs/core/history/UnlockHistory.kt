package com.cairnlabs.core.history

import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.ByteSource

/** The history item could not be read just now (an I/O error, a container that did not open): the merge leaves everything as it is. */
class HistoryUnreadableException(cause: Throwable? = null) : Exception("The unlock history could not be read.", cause)

/**
 * Unlock history (P17.5, plan E4 and E5; spec §23). Two halves, joined by the inbox:
 *
 * - **Locked:** [HistoryInbox.recordWrongGuess] seals a 16-byte event into the inbox with no key (`media_type` 4,
 *   `source` 7, `application/x-vault-event`). It lands in the vault `inbox.pub` names, whose next unlock folds it in (§14.4).
 * - **Unlocked:** [afterUnlock] (once per unlocked vault instance), after the fold-in, makes the one hidden history
 *   item of the area (`application/x-vault-history`, replaced each time) from the events folded in, the history already
 *   there and this unlock, caps it at [HistoryCodec.MAX_EVENTS], and deletes the event items **for good** (not
 *   Recently deleted), in the same index commit, so they never pile up. A parent also adds the folded wrong guesses to
 *   each decoy's history (review I1), so whoever is made to open a decoy sees the same guesses the real vault sees.
 *
 * Both item types are hidden by [ItemV2.isHistoryItem]. Nothing here uses a library, a key outside the engine, or
 * a vault byte the spec has not already got.
 */
object UnlockHistory {

    /**
     * The pass after an unlock's fold-in (P17.5 fix round, review C1): records **one** unlock per unlocked vault
     * instance, however often it is called (the gallery composes again after Settings, Storage and the rest). The
     * time is the one [UnlockedVaultV2.armUnlockNote] took at hand-over, or [fallbackMs] if none was armed. A merge
     * that could not read the history is not counted as done: the next call tries again, with nothing changed.
     * Returns whether anything was written. Worker thread.
     */
    fun afterUnlock(vault: UnlockedVaultV2, fallbackMs: Long, recordUnlock: Boolean): Boolean {
        if (vault.isLocked) return false
        val armed = vault.unlockNoteAt()
        // Already recorded: the merge ran for this unlock. (Events cannot arrive while it is open.)
        if (armed == 0L && vault.unlockNoteTaken()) return false
        val at = if (armed > 0L) armed else fallbackMs
        val wrote = try {
            mergeAtUnlock(vault, at, recordUnlock)
        } catch (_: HistoryUnreadableException) {
            return false
        }
        vault.unlockNoteDone()
        return wrote
    }

    /**
     * The merge described above. @param recordUnlock the setting is on: this unlock is added. With it off, events
     * that are still waiting (a setting file read as damaged, say) are folded into the history all the same and
     * deleted, so they never sit hidden for good; nothing else is written.
     * @return whether anything was written.
     * @throws HistoryUnreadableException when the history item exists but could not be read: nothing was changed, the
     * event items are kept for the next unlock (review M2). A history that reads but is malformed counts as empty.
     */
    fun mergeAtUnlock(vault: UnlockedVaultV2, nowMs: Long, recordUnlock: Boolean): Boolean {
        val all = vault.manifest.items
        val events = all.filter { it.isHistoryItem && it.mimeType == ItemV2.MIME_EVENT }
        val histories = all.filter { it.isHistoryItem && it.mimeType == ItemV2.MIME_HISTORY }
        if (!recordUnlock && events.isEmpty()) return false

        val held = histories.flatMap { readHistory(vault, it) }
        // An entry dated after now (a clock set ahead) is placed at now (review M1).
        val folded = events.mapNotNull { readEvent(vault, it) }.map { if (it.atMs > nowMs) it.copy(atMs = nowMs) else it }
        val wrong = folded.filter { it.kind == HistoryKind.WRONG_GUESS }
        val added = if (recordUnlock) folded + HistoryEvent(HistoryKind.UNLOCK, nowMs.coerceAtLeast(0)) else folded

        // A parent first adds the guesses to its decoys' histories: a crash after this and before the commit below
        // runs the merge again, and the decoys' dedupe counts each entry once.
        // A decoy holds no intruder photo, so its copy of an entry has no link (P17.4).
        if (wrong.isNotEmpty()) mirrorIntoDecoys(vault, wrong.map { it.copy(reserved = 0) }, nowMs)

        val item = NewItemV2(
            mediaType = ItemV2.MEDIA_FILE, mimeType = ItemV2.MIME_HISTORY,
            createdAt = nowMs, addedAt = nowMs, source = ItemV2.SOURCE_INBOX,
        )
        val bytes = HistoryCodec.encodeHistory(HistoryCodec.merge(held, added))
        // One index commit: the new history in, the old history and the event items out (review M5).
        vault.replaceItemDeleting(
            histories.firstOrNull()?.id, item, bytesSource(bytes), null,
            alsoDelete = events.map { it.id } + histories.drop(1).map { it.id },
        )
        return true
    }

    /** Adds [wrong] to the history of every decoy of [vault] (and theirs): one index commit each, deduped. Never throws except for a lock. */
    private fun mirrorIntoDecoys(vault: UnlockedVaultV2, wrong: List<HistoryEvent>, nowMs: Long) {
        vault.forEachDecoy { decoy ->
            try {
                val histories = decoy.manifest.items.filter { it.isHistoryItem && it.mimeType == ItemV2.MIME_HISTORY }
                val held = histories.flatMap { readHistory(decoy, it) }
                val merged = HistoryCodec.merge(held, wrong)
                // Nothing to write when every entry is there already (a merge run again after a crash).
                if (merged.toSet() != held.toSet() || histories.size > 1) {
                    val item = NewItemV2(
                        mediaType = ItemV2.MEDIA_FILE, mimeType = ItemV2.MIME_HISTORY,
                        createdAt = nowMs, addedAt = nowMs, source = ItemV2.SOURCE_INBOX,
                    )
                    decoy.replaceItemDeleting(
                        histories.firstOrNull()?.id, item, bytesSource(HistoryCodec.encodeHistory(merged)), null,
                        alsoDelete = histories.drop(1).map { it.id },
                    )
                }
                // The decoy's own decoy, if it has one, is shown the same.
                mirrorIntoDecoys(decoy, wrong, nowMs)
            } catch (e: com.cairnlabs.core.engine.VaultLockedException) {
                throw e
            } catch (_: Exception) {
                // A decoy whose history cannot be read or written is left as it is.
            }
        }
    }

    /** What the history page lists: every entry of this area's history, as stored (newest first). Empty for none or a bad item. */
    fun read(vault: UnlockedVaultV2): List<HistoryEvent> =
        vault.manifest.items
            .filter { it.isHistoryItem && it.mimeType == ItemV2.MIME_HISTORY }
            .flatMap { runCatching { readHistory(vault, it) }.getOrDefault(emptyList()) }
            .take(HistoryCodec.MAX_EVENTS)

    /**
     * The intruder photos [events] link to (P17.4): for each wrong guess whose reserved bytes hold a capture time, the
     * photo in [vault] of `source` 7 with that `created_at` (a photo type, not in Recently deleted). **Matched by those
     * two fields and nothing else, as the page is drawn**, so a photo that reaches the vault at a later unlock than
     * its entry still links up, and one that was deleted or never taken simply shows nothing. Only a manifest is read.
     */
    fun linkedPhotos(vault: UnlockedVaultV2, events: List<HistoryEvent>): Map<HistoryEvent, ItemV2> {
        val wanted = events.filter { it.kind == HistoryKind.WRONG_GUESS && it.reserved != 0L }
        if (wanted.isEmpty()) return emptyMap()
        val byTime = HashMap<Long, ItemV2>()
        for (item in vault.items) {
            if (item.source == ItemV2.SOURCE_INBOX && item.mediaType == ItemV2.MEDIA_PHOTO && item.createdAt !in byTime) byTime[item.createdAt] = item
        }
        val out = LinkedHashMap<HistoryEvent, ItemV2>()
        for (e in wanted) byTime[e.reserved]?.let { out[e] = it }
        return out
    }

    /** "Clear history": deletes the history item for good, and any event item still waiting. Returns whether anything went. */
    fun clear(vault: UnlockedVaultV2): Boolean {
        val ids = vault.manifest.items.filter { it.isHistoryItem }.map { it.id }
        if (ids.isEmpty()) return false
        vault.deleteForGood(ids)
        return true
    }

    /** A malformed history reads as empty; one that cannot be read at all throws [HistoryUnreadableException]. */
    private fun readHistory(vault: UnlockedVaultV2, item: ItemV2): List<HistoryEvent> {
        if (item.plaintextSize > MAX_ITEM_BYTES) return emptyList()
        val bytes = readAll(vault, item.id, item.plaintextSize.toInt()) ?: throw HistoryUnreadableException()
        return try {
            HistoryCodec.decodeHistory(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    /** An event that cannot be read or is not one is dropped. */
    private fun readEvent(vault: UnlockedVaultV2, item: ItemV2): HistoryEvent? {
        if (item.plaintextSize != HistoryCodec.EVENT_BYTES.toLong()) return null
        val bytes = readAll(vault, item.id, HistoryCodec.EVENT_BYTES) ?: return null
        return try {
            HistoryCodec.decodeEvent(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    /** The item's bytes, or null when it cannot be read (an I/O error, damage, a wrong size). A lock is rethrown. */
    private fun readAll(vault: UnlockedVaultV2, id: ObjectId, size: Int): ByteArray? {
        val out = ByteArray(size)
        return try {
            var at = 0
            vault.readItem(id, ByteSink { b, o, l ->
                check(at + l <= out.size) { "more than the index says" }
                b.copyInto(out, at, o, o + l)
                at += l
            })
            if (at == size) out else null.also { out.fill(0) }
        } catch (e: com.cairnlabs.core.engine.VaultLockedException) {
            out.fill(0)
            throw e
        } catch (_: Exception) {
            out.fill(0)
            null
        }
    }

    private fun bytesSource(bytes: ByteArray): ByteSource {
        var at = 0
        return ByteSource { into ->
            if (at >= bytes.size) {
                -1
            } else {
                val n = minOf(into.size, bytes.size - at)
                bytes.copyInto(into, 0, at, at + n)
                at += n
                n
            }
        }
    }

    /** A history is at most 3 + 16 * 500 bytes; anything much larger is not one. */
    private const val MAX_ITEM_BYTES = (HistoryCodec.HEADER_BYTES + HistoryCodec.EVENT_BYTES * HistoryCodec.MAX_EVENTS).toLong()
}
