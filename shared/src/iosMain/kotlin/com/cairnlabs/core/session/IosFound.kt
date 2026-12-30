package com.cairnlabs.core.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.IosAppHost
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.find.IphoneItemIndex
import com.cairnlabs.core.find.IphoneNaming
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.ItemNotes
import com.cairnlabs.core.ui.detailFacts

/**
 * The tabs' actions on what Search found, wherever it is: favourite, name, note and facts; sharing, saving, auto-delete and
 * delete with Undo are [actions]'. (The viewer is the Photos tab's own, over the same keys.)
 * Main thread.
 */
class IosFound internal constructor(private val host: IosAppHost, private val vault: UnlockedVaultV2) {
    private var closed = false
    private val live: Boolean get() = !closed && !vault.isLocked
    private var version by mutableIntStateOf(0)

    private val audio = host.newAudioLibrary(vault)
    private val index = IphoneItemIndex(vault)

    val actions = IosItemActions(host, vault, nameOf = { IphoneNaming.shown(it, audio::label) }, noun = "item", onChanged = { version++ })

    fun watched(): Any? {
        actions.watched()
        version
        return null
    }

    private fun item(key: String): ItemV2? = if (live) index.get(key) else null

    fun favourite(key: String): Boolean {
        version
        return item(key)?.favourite == true
    }

    fun allFavourite(keys: List<String>): Boolean {
        version
        return keys.isNotEmpty() && keys.all { item(it)?.favourite == true }
    }

    private fun change(work: () -> Unit) {
        host.onWorker({ work() }) { result ->
            if (!live) return@onWorker
            if (result.isFailure) actions.say(com.cairnlabs.core.ui.GalleryWords.CHANGE_FAILED)
            version++
        }
    }

    fun setFavourite(keys: List<String>, on: Boolean) {
        val ids = keys.mapNotNull { item(it)?.id }
        if (ids.isNotEmpty()) change { vault.setFavourite(ids, on) }
    }

    /** Out of the album or folder the results are held to; the item stays in the vault. */
    fun removeFrom(placeKey: String, keys: List<String>) {
        val place = vault.manifest.albums.firstOrNull { it.id.toHex() == placeKey } ?: return
        val ids = keys.mapNotNull { item(it)?.id }
        if (ids.isNotEmpty()) change { vault.removeFromAlbum(place.id, ids) }
    }

    fun useAsCover(placeKey: String, key: String) {
        val album = vault.manifest.albums.firstOrNull { it.id.toHex() == placeKey && !it.forFiles } ?: return
        val item = item(key) ?: return
        change { vault.setAlbumCover(album.id, item.id) }
    }

    /** What it is called on screen: a recording's automatic name where it has none of its own. */
    fun name(key: String): String {
        version
        return item(key)?.let { IphoneNaming.shown(it, audio::label) }.orEmpty()
    }

    /** The name the owner gave it, for the rename field; empty for none. */
    fun givenName(key: String): String = item(key)?.originalName.orEmpty()

    fun isRecording(key: String): Boolean = item(key)?.mediaType == ItemV2.MEDIA_AUDIO

    /** The index only, as each tab renames ([IphoneNaming.renamed]). */
    fun saveName(key: String, text: String) {
        val item = item(key) ?: return
        val clean = IphoneNaming.renamed(item, text) ?: return
        if (clean != item.originalName) change { vault.renameItem(item.id, clean) }
    }

    /** Its Details are up: what is typed there is saved as the sheet closes, or first of all at a lock. Null: it is gone. */
    fun openDetails(key: String): TypedDetails? = item(key)?.let { found ->
        host.openDetails.openNote(vault, found.id, changed = { version++ }) { text -> saveNote(key, text) }
    }

    private fun saveNote(key: String, text: String) {
        val item = item(key) ?: return
        val clean = ItemNotes.clean(text, ItemNotes.limitFor(item.caption))
        // Compared on the worker, behind the saves before it.
        change { if (vault.items.any { it.id == item.id && it.caption != clean }) vault.setCaption(item.id, clean) }
    }

    fun facts(key: String): List<IosFact> {
        val item = item(key) ?: return emptyList()
        return detailFacts(item).filter { it.label != "Note" && it.label != "Name" }.map { IosFact(it.label, it.value) }
    }

    fun close() {
        if (closed) return
        closed = true
        index.clear()
        actions.close()
    }
}
