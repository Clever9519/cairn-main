package com.cairnlabs.core.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.AppHost
import com.cairnlabs.core.engine.v2.Corrected
import com.cairnlabs.core.engine.v2.CorrectionUndo
import com.cairnlabs.core.engine.v2.HiddenJoin
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.facesOn
import com.cairnlabs.core.engine.v2.photoSearchOn
import com.cairnlabs.core.engine.v2.smartCategories
import com.cairnlabs.core.engine.v2.smartPeople
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartCategories
import com.cairnlabs.core.format.v2.SmartPeople
import com.cairnlabs.core.gallery.CorrectionCalls
import com.cairnlabs.core.gallery.CorrectionText
import com.cairnlabs.core.gallery.Corrections
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.GalleryOrder
import com.cairnlabs.core.gallery.HiddenAsk
import com.cairnlabs.core.gallery.HiddenText
import com.cairnlabs.core.gallery.OpenAlbum
import com.cairnlabs.core.smart.face.FaceInPhoto
import com.cairnlabs.core.smart.face.FaceRef
import com.cairnlabs.core.smart.face.HiddenQuestion
import com.cairnlabs.core.smart.face.PersonShown
import com.cairnlabs.core.ui.IphoneSmartWords
import com.cairnlabs.core.ui.duration
import com.cairnlabs.core.ui.iphoneCase

/*
 * The owner's corrections of people and categories, for the SwiftUI pages: the shared [Corrections] over the Photos grid,
 * as plain values and plain functions. A key is an item's id as hex, or a person's as the People page has it.
 */

/** Before someone hidden is joined with another, or shown again: Android's words. The title is a sentence with a name in it, so its letters stay. */
class IosHiddenAsk internal constructor(q: HiddenQuestion) {
    val title: String = HiddenText.title(q)
    val text: String = HiddenText.text(q)
    val yesTitle: String = iphoneCase(HiddenText.yes(q))
    val noTitle: String = HiddenText.CANCEL
}

/** Someone with a name, to choose. */
class IosPersonChoice internal constructor(val key: String, val name: String)

/** A photo or video that can be shown for the open person or category. */
class IosThumbChoice internal constructor(
    val key: String,
    /** "Photo" or "Video", for VoiceOver before its date. */
    val label: String,
    /** "0:24" for a video whose length is known, else null. */
    val durationText: String?,
    val isVideo: Boolean,
    /** It is shown for them now. */
    val chosen: Boolean,
    /** As the grid's: when it was taken (or added), ms since the epoch. */
    val dateMillis: Long,
)

/**
 * [people] by the key Swift has for each, in their order: the face drawn for them, and no name. Two people may be drawn by
 * the same photo (added whole, or chosen as their thumbnail), so one that repeats is numbered: a key is one person's only.
 */
internal fun keyedPeople(people: List<PersonShown>): Map<String, PersonShown> {
    val keyed = LinkedHashMap<String, PersonShown>()
    for (p in people) {
        val face = p.picture?.let { "${it.itemId.toHex()}#${it.index}" } ?: "nobody"
        var key = face
        var n = 2
        while (key in keyed) key = "$face+${n++}"
        keyed[key] = p
    }
    return keyed
}

/**
 * Corrections over the Photos grid of one open vault: photos taken out of the open person or category, put into one (there
 * already or new), and the thumbnail chosen for it. (Who is in one photo: the viewer's `IosWho`.) Each answers with one message and its Undo, or with
 * the question about someone hidden. Names, ids and faces go inside the lock ([close]). Main thread.
 */
class IosCorrections internal constructor(
    internal val host: AppHost,
    internal val vault: UnlockedVaultV2,
    internal val model: GalleryModel<*>,
    /** Something was saved or taken back, and the grid has been read again. */
    private val onChanged: () -> Unit = {},
) {
    private var closed = false
    private val live: Boolean get() = !closed && !vault.isLocked

    /** The rest of what [Corrections] can do, for the other iPhone pages in this module. */
    internal val all = Corrections(Calls())

    /** Those to choose from, once [loadPeople] has them. */
    private var choices by mutableStateOf<Map<String, PersonShown>?>(null)

    private val unlisten: () -> Unit = host.addLockListener { close() }

    fun watched(): Any? {
        all.notice; all.hiddenAsk; down; all.changes
        choices
        model.open
        return null
    }

    // ---- The message ----

    /** "Taken out of Nina", "Thumbnail changed" or what went wrong; null for none. */
    val noticeText: String? get() = if (live) all.notice?.text else null

    /** It can be taken back. */
    val noticeUndo: Boolean get() = live && all.notice?.undo != null

    fun undo() {
        if (live) all.undo()
    }

    fun dismissNotice() = all.dismiss()

    /** Photos shows an Undo of its own now (a move, a delete): this one's message goes, so there is never a second bar. */
    fun otherUndoShown() = all.dismiss()

    // ---- Someone hidden ----

    /** The question whose alert has gone, while its answer is still to come. */
    private var down by mutableStateOf<HiddenAsk?>(null)

    val hiddenAsk: IosHiddenAsk? get() = if (live) all.hiddenAsk?.takeIf { it !== down }?.let { IosHiddenAsk(it.question) } else null

    /** The alert went (it may go before its button's action runs). Nothing is changed without the yes. */
    fun dismissHidden() {
        down = all.hiddenAsk
    }

    fun answerHidden(yes: Boolean) = if (yes && live) all.agree() else all.cancelHidden()

    // ---- Taking out ----

    /** "Not in Dogs" or "This Isn't Nina" for the chosen photos, by what is open; null: neither can be done. A name's letters stay. */
    fun takeOutTitle(keys: List<String>): String? {
        if (!live) return null
        val offers = all.offers(items(keys), inViewer = false)
        return offers.notIn?.let(CorrectionText::notIn) ?: offers.notPerson?.let { "${IphoneSmartWords.THIS_ISNT} $it" }
    }

    fun takeOut(keys: List<String>) {
        if (takeOutTitle(keys) != null) all.takeOut(items(keys))
    }

    // ---- Adding ----

    fun addsToPerson(keys: List<String>): Boolean = live && all.offers(items(keys), inViewer = false).addToPerson

    fun addsToCategory(keys: List<String>): Boolean = live && all.offers(items(keys), inViewer = false).addToCategory

    /** Neither people nor categories are on here: the sheet says where to turn them on ([IphoneSmartWords.OFFER]). */
    val offersTurnOn: Boolean get() = live && (host.facesAvailable || host.photoSearchAvailable) && !all.facesOn && !all.photoSearchOn

    val categories: List<String> get() = if (live && all.photoSearchOn) all.categories else emptyList()

    /** Everyone with a name and not hidden; null while they are being read. */
    val people: List<IosPersonChoice>? get() = choices?.map(::choice)

    /** Asked once as the sheet opens; [people] then has them. Those of the last time stay until the new ones are here. */
    fun loadPeople() {
        if (!live) return
        if (!all.facesOn) choices = emptyMap() else all.whoToChoose { got ->
            if (live && (got != null || choices == null)) choices = keyedPeople(got.orEmpty())
        }
    }

    fun addToPerson(key: String, keys: List<String>) {
        if (live) all.addToPerson(choices?.get(key) ?: return, items(keys))
    }

    fun addToNewPerson(name: String, keys: List<String>) {
        if (live) all.addToNewPerson(name.replace('\n', ' '), items(keys))
    }

    /** One that is there, or a new one of that name. */
    fun addToCategory(name: String, keys: List<String>) {
        if (live) all.addToCategory(name.replace('\n', ' '), items(keys))
    }

    // ---- The open person or category ----

    /** "Rename" or "Add a Name" while a person is open; null otherwise (a category keeps its name, as on Android). */
    val renameTitle: String?
        get() = if (!live) null else (model.openSmart as? OpenAlbum.Person)?.let { if (it.shown.name == null) IphoneSmartWords.ADD_NAME else IphoneSmartWords.RENAME }

    /** The open person's name, for the field; asked as it appears. */
    fun openName(): String? = if (live) (model.openSmart as? OpenAlbum.Person)?.shown?.name else null

    val maxName: Int get() = SmartPeople.MAX_NAME
    val maxCategoryName: Int get() = SmartCategories.MAX_NAME

    fun rename(name: String) {
        if (live) all.rename(name.replace('\n', ' '))
    }

    /** The open category, or the open person who has a name, with something to choose. */
    val thumbOffered: Boolean
        get() = live && when (val open = model.openSmart) {
            is OpenAlbum.Category -> true
            is OpenAlbum.Person -> open.shown.name != null
            null -> false
        } && model.thumbChoices.isNotEmpty()

    /** "Tap a photo or video to show for Nina." */
    val thumbText: String get() = if (live) model.openSmart?.let { CorrectionText.tapForThumb(it.name) }.orEmpty() else ""

    /** What [thumbs] last held, so that a picture is found without a search through all items for each. */
    private var thumbIds: Map<String, ObjectId> = emptyMap()

    /** Theirs only, in the grid's order; nothing hidden or in Recently Deleted (the shared [GalleryModel.thumbChoices]). */
    val thumbs: List<IosThumbChoice>
        get() {
            val items = if (thumbOffered) model.thumbChoices else emptyList()
            val keyed = items.associateBy { it.id.toHex() }
            thumbIds = keyed.mapValues { it.value.id }
            val now = model.chosenThumb
            return keyed.map { (key, it) ->
                val video = it.mediaType == ItemV2.MEDIA_VIDEO
                IosThumbChoice(
                    key, if (video) "Video" else "Photo", if (video && it.durationMs > 0) duration(it.durationMs) else null, video, chosen = it.id == now, dateMillis = GalleryOrder.dateOf(it),
                )
            }
        }

    /** The owner chose one before: "Use the Automatic One" is offered. */
    val thumbChosen: Boolean get() = live && model.chosenThumb != null

    /** The photo or video to show for them; null: the automatic one. */
    fun chooseThumb(key: String?) {
        if (!thumbOffered) return
        val item = if (key == null) null else model.thumbChoices.firstOrNull { it.id.toHex() == key } ?: return
        all.chooseThumb(item)
    }

    /** Counts up when something was saved or taken back. */
    val changes: Int get() = all.changes

    /** The face to draw for a person of [people]. */
    internal fun pictureOf(key: String): FaceRef? = if (live) choices?.get(key)?.picture else null

    /** The photo or video of a key of [thumbs]. */
    internal fun thumbId(key: String): ObjectId? = if (live) thumbIds[key] else null

    private fun choice(p: Map.Entry<String, PersonShown>) = IosPersonChoice(p.key, p.value.name.orEmpty())

    private fun items(keys: List<String>): List<ItemV2> {
        if (!live || keys.isEmpty()) return emptyList()
        val byKey = vault.items.associateBy { it.id.toHex() }
        return keys.mapNotNull(byKey::get)
    }

    fun close() {
        if (closed) return
        closed = true
        unlisten()
        all.close()
        all.dismiss()
        choices = null
        thumbIds = emptyMap()
        down = null
    }

    /** The host's calls, as Android's `VaultApp` makes them. An answer that comes after [close] says nothing. */
    private inner class Calls : CorrectionCalls {
        private fun <T> ifLive(onDone: (T) -> Unit): (T) -> Unit = { if (live) onDone(it) }

        override val open: OpenAlbum? get() = model.open
        override fun show(open: OpenAlbum.Smart) = model.showCorrected(open)
        override val photoSearchOn: Boolean get() = !vault.isLocked && host.photoSearchAvailable && vault.photoSearchOn
        override val facesOn: Boolean get() = !vault.isLocked && host.facesAvailable && vault.facesOn
        override val categories: List<String> get() = vault.smartCategories.map { it.name }
        override fun categoriesOf(photo: ObjectId): List<String> = model.categoriesOf(photo)
        override val peopleKept: Int get() = vault.smartPeople.size
        override fun removeFromCategory(category: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = host.removeFromCategory(vault, category, photos, ifLive(onDone))
        override fun addToCategory(category: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = host.addToCategory(vault, category, photos, ifLive(onDone))
        override fun notThisPerson(person: PersonShown, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = host.notThisPerson(vault, person, photos, ifLive(onDone))
        override fun addToPerson(person: PersonShown, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = host.addToPerson(vault, person, photos, ifLive(onDone))
        override fun addToNewPerson(name: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = host.addToNewPerson(vault, name, photos, ifLive(onDone))
        override fun addToNewCategory(name: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = host.addToNewCategory(vault, name, photos, ifLive(onDone))
        override fun nameFace(who: FaceInPhoto, name: String, onDone: (Corrected) -> Unit) = host.nameFace(vault, who, name, ifLive(onDone))
        override fun renamePerson(person: PersonShown, name: String, onDone: (Corrected) -> Unit) = host.renamePerson(vault, person, name, ifLive(onDone))
        override fun choosePersonThumb(person: PersonShown, item: ObjectId?, onDone: (Corrected) -> Unit) = host.choosePersonThumb(vault, person, item, ifLive(onDone))
        override fun chooseCategoryThumb(category: String, item: ObjectId?, onDone: (Corrected) -> Unit) = host.chooseCategoryThumb(vault, category, item, ifLive(onDone))
        override fun people(onDone: (List<PersonShown>?) -> Unit) = host.people(vault, fresh = false, onDone = ifLive(onDone))
        override fun facesIn(photo: ObjectId, onDone: (List<FaceInPhoto>?) -> Unit) = host.facesIn(vault, photo, ifLive(onDone))
        override fun undo(undo: CorrectionUndo, onDone: (Boolean) -> Unit) = host.undoCorrection(vault, undo, ifLive(onDone))
        override fun agree(ask: HiddenJoin, onDone: (Corrected) -> Unit) = host.agreeToJoin(vault, ask, ifLive(onDone))
        override fun changed() {
            model.clearSelection()
            model.clearUndo()
            model.clearMoveUndo()
            model.refresh()
            onChanged()
        }
    }
}
