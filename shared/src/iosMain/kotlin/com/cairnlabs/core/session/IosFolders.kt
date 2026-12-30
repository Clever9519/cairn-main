package com.cairnlabs.core.session

import com.cairnlabs.core.IosAppHost
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.RowAlbum
import com.cairnlabs.core.ui.PeopleText
import com.cairnlabs.core.ui.SmartText
import platform.UIKit.UIImage

/*
 * The People and Categories part of the albums row, on the shared `GalleryModel`: the two folders (`folders`, up to four
 * pictures each) and the card of each person and category (`row`), which opens as an album. "Where they show" and the
 * features' switches are the model's. Nothing is held here: after a lock every list is empty. SwiftUI draws none of it
 * yet (its look waits for Owner's yes).
 */

/** One person's or category's card: its [key] is handed back to [IosFolders.open] and [IosFolders.cover]. */
class IosSmartCard internal constructor(val key: String, val name: String, val count: Int, val countText: String, val coverKey: String?)

class IosFolders internal constructor(
    private val host: IosAppHost,
    private val vault: UnlockedVaultV2,
    private val model: GalleryModel<UIImage>,
) {
    val peopleTitle: String get() = PeopleText.TITLE
    val categoriesTitle: String get() = SmartText.CATEGORIES

    /** VoiceOver on a folder: "People, made by Smart Search". */
    fun spoken(title: String): String = "$title, ${com.cairnlabs.core.ui.IphoneSmartWords.MADE_BY}"

    private fun faces() = if (vault.isLocked) emptyList() else model.folders.people.mapNotNull { it.picture }

    /** The People folder's pictures, up to 4; none: no folder. A key says which face of which photo, and no name. */
    val peopleKeys: List<String> get() = faces().map { "${it.itemId.toHex()}#${it.index}" }

    /** The People folder's picture [key]: a face, cut in memory and erased when let go of and at the lock. */
    fun face(key: String, onReady: (UIImage?) -> Unit): IosCancel {
        val face = faces().firstOrNull { "${it.itemId.toHex()}#${it.index}" == key }
        if (face == null) {
            onReady(null)
            return IosCancel {}
        }
        val release = host.swiftFaceCrop(vault, face, onReady)
        return IosCancel { release() }
    }

    /** The Categories folder's pictures, as item keys, up to 4; none: no folder. */
    val categoryPictures: List<String>
        get() = if (vault.isLocked) emptyList() else model.folders.categories.map { it.id.toHex() }

    fun categoryPicture(itemKey: String, onReady: (UIImage?) -> Unit): IosCancel =
        lease(model, if (vault.isLocked) null else model.folders.categories.firstOrNull { it.id.toHex() == itemKey }?.id, onReady)

    private fun smart(person: Boolean): List<RowAlbum> =
        if (vault.isLocked) emptyList() else model.row.filter { it.smart && it.key.startsWith("category:") != person }

    private fun card(of: RowAlbum) =
        IosSmartCard(of.key, of.name, of.count, com.cairnlabs.core.ui.itemCount(of.count), of.cover?.id?.toHex())

    /** The named people, in the People page's order. */
    val people: List<IosSmartCard> get() = smart(person = true).map(::card)

    /** The categories with photos, in the owner's order. */
    val categories: List<IosSmartCard> get() = smart(person = false).map(::card)

    /** A card's cover: a photo of theirs, not a face. */
    fun cover(key: String, onReady: (UIImage?) -> Unit): IosCancel =
        lease(model, if (vault.isLocked) null else model.row.firstOrNull { it.key == key }?.cover?.id, onReady)

    /** Opens the card's person or category in the grid, as an album. */
    fun open(key: String) {
        if (vault.isLocked) return
        model.row.firstOrNull { it.key == key && it.smart }?.let { model.openAlbum(it) }
    }
}
