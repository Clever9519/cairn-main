package com.cairnlabs.core.session

import com.cairnlabs.core.IosAppHost
import com.cairnlabs.core.backup.auto.PendingUploads
import com.cairnlabs.core.engine.v2.CorrectionUndo
import com.cairnlabs.core.engine.v2.Corrected
import com.cairnlabs.core.engine.v2.HiddenJoin
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.facesOn
import com.cairnlabs.core.engine.v2.photoSearchOn
import com.cairnlabs.core.engine.v2.smartCategories
import com.cairnlabs.core.engine.v2.smartPeople
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.CorrectionCalls
import com.cairnlabs.core.gallery.Corrections
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.OpenAlbum
import com.cairnlabs.core.smart.face.FaceInPhoto
import com.cairnlabs.core.smart.face.PersonShown
import platform.UIKit.UIImage

/** The picture of a face for [key]; [IosCancel.cancel] erases it, as a lock does. */
fun IosWho.picture(key: String, onReady: (UIImage?) -> Unit): IosCancel {
    val release = face(key) { onReady(it as? UIImage) }
    return IosCancel { release() }
}

/**
 * "Who is this?" for the viewer of [model]'s grid, on the host's correction calls, as `VaultApp`'s `correctionCalls`.
 * Every call is on [vault], so a decoy shows only its own.
 */
internal fun newSwiftWho(
    host: IosAppHost,
    vault: UnlockedVaultV2,
    model: GalleryModel<UIImage>,
    /** The photo or video of a key, wherever the viewer stands: the grid alone does not have those in albums. */
    itemFor: (String) -> ItemV2?,
    /** "See photos" of a person: opens their album. */
    see: (OpenAlbum.Smart) -> Unit,
    /** The corrections of this grid (`IosCorrections.all`): the viewer's notice and Undo then stay when it closes. */
    shared: Corrections? = null,
    /**
     * For Details' "Kept", Android's own model of what is not backed up yet (it holds nothing for a decoy). Null until
     * the host hands one out: no line.
     */
    uploads: PendingUploads? = null,
): IosWho {
    val calls = object : CorrectionCalls {
        override val open: OpenAlbum? get() = model.open
        override fun show(open: OpenAlbum.Smart) = model.showCorrected(open)
        override val photoSearchOn: Boolean get() = !vault.isLocked && vault.photoSearchOn
        override val facesOn: Boolean get() = !vault.isLocked && host.facesAvailable && vault.facesOn
        override val categories: List<String> get() = if (vault.isLocked) emptyList() else vault.smartCategories.map { it.name }
        override fun categoriesOf(photo: ObjectId): List<String> = model.categoriesOf(photo)
        override val peopleKept: Int get() = if (vault.isLocked) 0 else vault.smartPeople.size
        override fun removeFromCategory(category: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) =
            host.removeFromCategory(vault, category, photos, onDone)
        override fun addToCategory(category: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) =
            host.addToCategory(vault, category, photos, onDone)
        override fun notThisPerson(person: PersonShown, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) =
            host.notThisPerson(vault, person, photos, onDone)
        override fun addToPerson(person: PersonShown, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) =
            host.addToPerson(vault, person, photos, onDone)
        override fun addToNewPerson(name: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) =
            host.addToNewPerson(vault, name, photos, onDone)
        override fun addToNewCategory(name: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) =
            host.addToNewCategory(vault, name, photos, onDone)
        override fun nameFace(who: FaceInPhoto, name: String, onDone: (Corrected) -> Unit) = host.nameFace(vault, who, name, onDone)
        override fun renamePerson(person: PersonShown, name: String, onDone: (Corrected) -> Unit) =
            host.renamePerson(vault, person, name, onDone)
        override fun choosePersonThumb(person: PersonShown, item: ObjectId?, onDone: (Corrected) -> Unit) =
            host.choosePersonThumb(vault, person, item, onDone)
        override fun chooseCategoryThumb(category: String, item: ObjectId?, onDone: (Corrected) -> Unit) =
            host.chooseCategoryThumb(vault, category, item, onDone)
        override fun people(onDone: (List<PersonShown>?) -> Unit) = host.people(vault, fresh = false, onDone = onDone)
        override fun facesIn(photo: ObjectId, onDone: (List<FaceInPhoto>?) -> Unit) = host.facesIn(vault, photo, onDone)
        override fun undo(undo: CorrectionUndo, onDone: (Boolean) -> Unit) = host.undoCorrection(vault, undo, onDone)
        override fun agree(ask: HiddenJoin, onDone: (Corrected) -> Unit) = host.agreeToJoin(vault, ask, onDone)
        override fun changed() {
            model.clearSelection()
            model.clearUndo()
            model.clearMoveUndo()
            model.refresh()
        }
    }
    return IosWho(
        calls,
        itemFor = { key -> if (vault.isLocked) null else itemFor(key) },
        see = { person -> see(OpenAlbum.Person(person)) },
        crop = { face, onReady -> host.swiftFaceCrop(vault, face) { image -> onReady(image) } },
        // One listener for both, so that closing the page lets go of the model of what is not backed up too.
        addLockListener = { listener ->
            host.addLockListener {
                uploads?.locked()
                listener()
            }
        },
        shared = shared,
        kept = { item ->
            com.cairnlabs.core.ui.keptLine(uploads?.where, waiting = item.id in uploads?.items.orEmpty(), away = model.cloud.isInCloud(item.id))
        },
        lookKept = { uploads?.look() },
        canTurnOn = { host.facesAvailable || host.photoSearchAvailable },
    )
}
