package com.cairnlabs.core.history

/** What an entry of the unlock history records (P17.5, plan E5). The numbers are stored (spec §23). */
enum class HistoryKind(val code: Int) {
    /** A wrong pattern or PIN, written while locked through the inbox. */
    WRONG_GUESS(1),

    /** An unlock, written by the area that opened, straight into its own history. */
    UNLOCK(2),
    ;

    companion object {
        fun of(code: Int): HistoryKind? = entries.firstOrNull { it.code == code }
    }
}

/**
 * One entry of the unlock history (P17.5, plan E4 and E5).
 *
 * @property atMs when it happened, milliseconds since the epoch (not negative).
 * @property reserved the event's six reserved bytes as a 48-bit number: 0 for none. P17.4 keeps here the capture
 * time (`created_at`, milliseconds) of the intruder photo a wrong guess started, to link the two: the photo is the
 * one item of `source` 7 and a photo type with that `created_at` ([UnlockHistory.linkedPhotos]). Carried as it is
 * through the merge; a decoy's copy of an entry has it cleared (it holds no such photo).
 */
data class HistoryEvent(val kind: HistoryKind, val atMs: Long, val reserved: Long = 0) {
    init {
        require(atMs >= 0) { "an event's time is not negative" }
        require(reserved in 0 until (1L shl 48)) { "the reserved field is 48 bits" }
    }
}

/**
 * The bytes of the history items (spec §23, "Additions after the freeze"; no vault byte changes: both are the
 * plaintext of an ordinary kind 1 or kind 2 item). Integers are little-endian, as §0.
 *
 * **An event** (`application/x-vault-event`, 16 bytes): `version` 1 (1 byte), `kind` (1 byte: 1 wrong guess, 2 unlock),
 * `reserved` (6 bytes: 0, or the capture time of the intruder photo this guess started, P17.4), `time` (u64, milliseconds). Anything else is not an event.
 *
 * **The history** (`application/x-vault-history`): `version` 1 (1 byte), `count` (u16, at most 500), then `count`
 * events of 16 bytes each, newest first. The length is exactly `3 + 16 * count`. **A history that is not so reads
 * as empty**, and the next merge replaces it.
 */
object HistoryCodec {
    const val VERSION = 1
    const val EVENT_BYTES = 16
    const val HEADER_BYTES = 3

    /** The latest entries kept (plan E4). */
    const val MAX_EVENTS = 500

    fun encodeEvent(event: HistoryEvent): ByteArray {
        val out = ByteArray(EVENT_BYTES)
        out[0] = VERSION.toByte()
        out[1] = event.kind.code.toByte()
        for (i in 0 until 6) out[2 + i] = (event.reserved ushr (8 * i)).toByte()
        for (i in 0 until 8) out[8 + i] = (event.atMs ushr (8 * i)).toByte()
        return out
    }

    /** The event [bytes] hold, or null when they are not exactly one (wrong length, version, kind, or a negative time). */
    fun decodeEvent(bytes: ByteArray): HistoryEvent? = decodeEventAt(bytes, 0, bytes.size)

    private fun decodeEventAt(bytes: ByteArray, at: Int, size: Int): HistoryEvent? {
        if (size != EVENT_BYTES || at < 0 || at + EVENT_BYTES > bytes.size) return null
        if (bytes[at].toInt() != VERSION) return null
        val kind = HistoryKind.of(bytes[at + 1].toInt() and 0xFF) ?: return null
        var reserved = 0L
        for (i in 0 until 6) reserved = reserved or ((bytes[at + 2 + i].toLong() and 0xFF) shl (8 * i))
        var time = 0L
        for (i in 0 until 8) time = time or ((bytes[at + 8 + i].toLong() and 0xFF) shl (8 * i))
        if (time < 0) return null
        return HistoryEvent(kind, time, reserved)
    }

    /** [events] as given (the merge puts them newest first), at most [MAX_EVENTS]. */
    fun encodeHistory(events: List<HistoryEvent>): ByteArray {
        val kept = events.take(MAX_EVENTS)
        val out = ByteArray(HEADER_BYTES + EVENT_BYTES * kept.size)
        out[0] = VERSION.toByte()
        out[1] = kept.size.toByte()
        out[2] = (kept.size ushr 8).toByte()
        kept.forEachIndexed { i, e -> encodeEvent(e).copyInto(out, HEADER_BYTES + EVENT_BYTES * i) }
        return out
    }

    /** The events a history item holds, as stored; empty for anything that is not a sound history. */
    fun decodeHistory(bytes: ByteArray): List<HistoryEvent> {
        if (bytes.size < HEADER_BYTES || bytes[0].toInt() != VERSION) return emptyList()
        val count = (bytes[1].toInt() and 0xFF) or ((bytes[2].toInt() and 0xFF) shl 8)
        if (count > MAX_EVENTS || bytes.size != HEADER_BYTES + EVENT_BYTES * count) return emptyList()
        val out = ArrayList<HistoryEvent>(count)
        for (i in 0 until count) {
            out += decodeEventAt(bytes, HEADER_BYTES + EVENT_BYTES * i, EVENT_BYTES) ?: return emptyList()
        }
        return out
    }

    /**
     * What the merge at an unlock makes of the history already held ([existing], in its stored order) and the entries
     * the merge learned of now ([added]): **the new ones first**, newest first among themselves, then the held ones in
     * their stored order, an entry that is already there counted once (a merge cut short by a crash is run again), at
     * most [MAX_EVENTS]. Only the tail of what was already held is ever dropped, so a wrong clock (P17.5 review M1)
     * can misplace an entry but never push real ones out by itself.
     */
    fun merge(existing: List<HistoryEvent>, added: List<HistoryEvent>): List<HistoryEvent> {
        val fresh = newestFirst(added.distinct())
        val seen = fresh.toHashSet()
        return (fresh + existing.filter { seen.add(it) }).take(MAX_EVENTS)
    }

    /** Newest first; for the same time an unlock comes before the wrong guess that preceded it. Stable otherwise. */
    fun newestFirst(events: List<HistoryEvent>): List<HistoryEvent> =
        events.sortedWith(compareByDescending<HistoryEvent> { it.atMs }.thenByDescending { it.kind.code })
}
