package com.cairnlabs.core.session

import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.gallery.GalleryModel

/**
 * Info's note and name of item [id], each only if it changed (null: it did not). The grid's model takes one change at a
 * time and drops one asked for while it is busy, so the name is saved after the note, and each waits, asking again
 * through [later], until the model is free. A lock lets go of what still waits ([OpenDetails] has saved it first). [failed]:
 * a save did not work; an item that is gone from the vault needs none. [ended]: nothing of it waits any more. Main thread.
 */
internal fun saveInfo(
    model: GalleryModel<*>,
    vault: UnlockedVaultV2,
    id: ObjectId,
    note: String?,
    name: String?,
    later: (() -> Unit) -> Unit,
    addLockListener: (() -> Unit) -> () -> Unit,
    failed: () -> Unit = {},
    ended: () -> Unit = {},
) {
    var noteLeft = note
    var nameLeft = name
    var release: (() -> Unit)? = null
    fun end() {
        noteLeft = null
        nameLeft = null
        release?.invoke()
        release = null
        ended()
    }
    release = addLockListener { end() }
    fun next() {
        val nextNote = noteLeft
        val nextName = nameLeft
        if (vault.isLocked || (nextNote == null && nextName == null) || vault.items.none { it.id == id }) return end()
        if (model.albumBusy) return later { next() }
        val done = { ok: Boolean ->
            if (!ok && !vault.isLocked) failed()
            next()
        }
        if (nextNote != null) {
            noteLeft = null
            model.setNote(id, nextNote, done)
        } else if (nextName != null) {
            nameLeft = null
            model.setName(id, nextName, done)
        }
    }
    next()
}
