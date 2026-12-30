package com.cairnlabs.core.find

import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.AlbumNames
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.ui.GalleryWords

/**
 * What the Photos tab's viewer and actions work on while they stand over Search's results: [keys] wherever they are, in an
 * album or not. The grid's [model] shows by default only photos in no album and cuts its selection to those at every
 * refresh (people or a backup found meanwhile), so what is listed and what is chosen are kept here, and the grid's rule
 * "what is added was in no album" is not relied on. Empty over the grid itself. Goes with the lock ([clear]). Main thread.
 */
class IphoneListed(
    private val vault: UnlockedVaultV2,
    private val model: GalleryModel<*>,
    /** An action did not work, and why. */
    private val failed: (String?) -> Unit,
) {
    private var keys: List<String> = emptyList()
    private var place: Set<String> = emptySet()
    private var chosen: List<String> = emptyList()
    private var albumKey: String? = null

    private val index = IphoneItemIndex(vault)
    private var made: List<ItemV2> = emptyList()
    private var madeFor = NEVER
    private var madeIn: Set<ObjectId>? = null

    /** Edited copies saved from the viewer: a person's photos do not have them until everyone is worked out again. */
    private var copies: Set<String> = emptySet()

    val active: Boolean get() = keys.isNotEmpty()

    /**
     * Those of [keys] that are still in the vault, in their order: one list for each state of the vault. Over a search held
     * to a person or a category ([GalleryModel.openSmart]) one that is taken out of it leaves, as in their album.
     */
    val items: List<ItemV2>
        get() {
            if (keys.isEmpty() || vault.isLocked) return emptyList()
            val now = vault.manifest.generation
            val held = model.openSmart?.photos
            if (now != madeFor || held !== madeIn) {
                made = keys.mapNotNull(index::get).filter { held == null || it.id in held || it.id.toHex() in copies }
                madeFor = now
                madeIn = held
            }
            return made
        }

    /** The one listed under [key]; null if it is not listed or is gone. */
    fun item(key: String): ItemV2? = if (key in place) index.get(key) else null

    /** The viewer opens over [keys]. [album]: the key of the album the search is held to. */
    fun show(keys: List<String>, album: String? = null) {
        list(keys)
        chosen = emptyList()
        copies = emptySet()
        albumKey = album
    }

    /** [keys] are chosen, for Add to Album. */
    fun choose(keys: List<String>) {
        show(keys)
        chosen = keys
    }

    private fun list(now: List<String>) {
        keys = now
        place = now.toHashSet()
        made = emptyList()
        madeFor = NEVER
    }

    private val chosenItems: List<ItemV2> get() = chosen.mapNotNull(::item)

    val chosenKeys: List<String> get() = chosenItems.map { it.id.toHex() }

    private fun picked(itemKey: String): List<ItemV2> = if (itemKey.isNotEmpty()) listOfNotNull(item(itemKey)) else chosenItems

    /** What is chosen, or the item [itemKey] when it is not empty, goes into [album]. */
    fun addToAlbum(album: ObjectId, itemKey: String) {
        val all = picked(itemKey)
        if (all.isEmpty() || model.albumBusy) return failed(GalleryWords.CHANGE_FAILED)
        // The model's Undo takes out all it was given, so it gets only those that were not in the album.
        val new = all.filter { album !in it.albumIds }.map { it.id }
        if (new.isEmpty()) return
        model.addToAlbum(album, new) { ok -> if (!ok) failed(model.albumError) }
    }

    /** As [GalleryModel.createAlbum], with what is chosen or [itemKey] in it. Why the name cannot be used, or null. */
    fun createAlbum(name: String, withSelection: Boolean, itemKey: String): String? {
        val asked = withSelection || itemKey.isNotEmpty()
        val ids = if (asked) picked(itemKey).map { it.id } else emptyList()
        // What was chosen has gone meanwhile: said, rather than an empty album.
        if (model.albumBusy || (asked && ids.isEmpty())) {
            failed(GalleryWords.CHANGE_FAILED)
            return null
        }
        return model.createAlbum(name, ids) { made -> if (made == null) failed(model.albumError) }?.let(AlbumNames::message)
    }

    private val album: ObjectId?
        get() = albumKey?.takeIf { !vault.isLocked }?.let { key -> vault.manifest.albums.firstOrNull { !it.forFiles && it.id.toHex() == key }?.id }

    /** The search is held to an album: the viewer can take a photo out of it. */
    val inAlbum: Boolean get() = album != null

    /** Item [itemKey] leaves the album the search is held to, and the viewer moves on, as in the album itself. */
    fun removeFromAlbum(itemKey: String) {
        val from = album ?: return
        val id = item(itemKey)?.id ?: return
        model.removeFromAlbum(from, listOf(id)) { ok ->
            if (ok) {
                list(keys - itemKey)
                model.refresh()
            } else {
                failed(model.albumError)
            }
        }
    }

    /**
     * An edit of [old] was saved as the new item [new]: it stands beside it. After a Replace [old] is gone, so [new] has its
     * place, and the viewer stands on it. Before the grid is read again.
     */
    fun edited(old: String, new: String) {
        val at = keys.indexOf(old)
        if (at < 0 || new in place) return
        copies = copies + new
        list(keys.toMutableList().apply { add(at + 1, new) })
    }

    fun clear() {
        list(emptyList())
        madeIn = null
        chosen = emptyList()
        copies = emptySet()
        albumKey = null
        index.clear()
    }

    private companion object {
        const val NEVER = -1L
    }
}
