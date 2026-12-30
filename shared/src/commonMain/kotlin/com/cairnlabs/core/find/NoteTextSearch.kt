package com.cairnlabs.core.find

import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.notes.NoteReader

/**
 * Smart search over the whole text of notes, journal entries and records (Owner 2026-12-24: search every section), not
 * only their title and preview. Read when a search asks, on a worker thread, and kept nowhere: nothing to read again
 * after a restore and nothing that can go stale. A note that does not open is left out.
 */
object NoteTextSearch {
    /** The notes in [items] whose whole text holds every one of [terms]. */
    fun find(vault: UnlockedVaultV2, items: List<ItemV2>, terms: List<String>): Set<ObjectId> {
        if (terms.isEmpty()) return emptySet()
        val out = HashSet<ObjectId>()
        for (item in items) {
            if (item.mediaType != ItemV2.MEDIA_NOTE || vault.isLocked) continue
            val note = runCatching { NoteReader.read(vault, item) }.getOrNull() ?: continue
            val text = buildString {
                append(note.title).append('\n').append(note.body)
                for (c in note.checklist) append('\n').append(c.text)
                for ((k, v) in note.fields) append('\n').append(k).append(' ').append(v)
            }.lowercase()
            if (terms.all { it in text }) out += item.id
        }
        return out
    }
}
