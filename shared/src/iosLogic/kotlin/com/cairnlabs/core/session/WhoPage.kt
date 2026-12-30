package com.cairnlabs.core.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartPeople
import com.cairnlabs.core.gallery.CorrectionAsk
import com.cairnlabs.core.gallery.CorrectionCalls
import com.cairnlabs.core.gallery.CorrectionText
import com.cairnlabs.core.gallery.Corrections
import com.cairnlabs.core.gallery.HiddenText
import com.cairnlabs.core.gallery.InPhoto
import com.cairnlabs.core.smart.face.FaceRef
import com.cairnlabs.core.smart.face.PersonShown
import com.cairnlabs.core.ui.showsPeople

/** A person or a face to tap: [key] is what to give back, [name] the words under it, [face] whether it has a picture. */
class IosWhoPerson internal constructor(val key: String, val name: String, val face: Boolean)

/** A face marked on the photo: its box in fractions of the upright picture, and the words in the list. */
class IosWhoFace internal constructor(
    val index: Int,
    val key: String,
    val label: String,
    val name: String,
    val left: Double,
    val top: Double,
    val width: Double,
    val height: Double,
)

/** Which sheet is asked. */
enum class IosWhoSheet { CLOSED, CATEGORY, PERSON, SOMEONE, WHO }

/**
 * "Who is this?", and the People and Categories of the open photo's Details, for the iPhone's viewer: Android's
 * [Corrections] behind plain values. [show] names the photo on screen. Everything held is the open area's own and goes
 * inside the lock ([addLockListener]); [close] lets go of it. Main thread.
 */
class IosWho internal constructor(
    base: CorrectionCalls,
    private val itemFor: (String) -> ItemV2?,
    /** "See photos" of a person. */
    private val see: (PersonShown) -> Unit,
    /** A round picture of a face (the host's `swiftFaceCrop`); the returned call erases it. */
    private val crop: (FaceRef, (Any?) -> Unit) -> (() -> Unit),
    addLockListener: (() -> Unit) -> () -> Unit,
    /** The grid's corrections, so that a notice and its Undo stay when the viewer closes; null: the viewer's own. */
    shared: Corrections? = null,
    /** Details' line "Kept", and asking again where the backup is. */
    private val kept: (ItemV2) -> String? = { null },
    private val lookKept: () -> Unit = {},
    /** This phone can do face grouping or photo search, so where both are off Info offers the way to turn one on. */
    private val canTurnOn: () -> Boolean = { false },
) {
    private var closed = false
    private var release: (() -> Unit)? = null

    private val calls: CorrectionCalls = object : CorrectionCalls by base {
        override fun changed() {
            base.changed()
            load()
        }
    }
    private val corrections = shared ?: Corrections(calls)
    private val own = shared == null

    private var item by mutableStateOf<ItemV2?>(null)
    private var inPhoto by mutableStateOf<InPhoto?>(null)
    private var reading by mutableStateOf(false)
    private var asked = 0

    /** The face pictures of what is on screen, by key. */
    private val faces = HashMap<String, FaceRef>()

    init {
        release = addLockListener { close() }
    }

    fun watched(): Any? {
        inPhoto
        categories
        keptLine
        reading
        corrections.asking
        corrections.picking
        corrections.hiddenAsk
        corrections.notice
        corrections.changes
        return null
    }

    // ---- The photo ------------------------------------------------------------------------

    /** The photo or video on screen. A question asked about another one is dropped; the notice and its Undo stay. */
    fun show(key: String) {
        if (closed) return
        val next = itemFor(key)
        if (next?.id == item?.id) {
            item = next
            return
        }
        corrections.close()
        item = next
        faces.clear()
        inPhoto = null
        load()
    }

    private fun load() {
        val now = item ?: return
        if (closed) return
        if (corrections.inDetails) lookKept()
        if (!corrections.inDetails || !showsPeople(calls.facesOn, now.mediaType)) {
            inPhoto = null
            reading = false
            return
        }
        val mine = ++asked
        reading = inPhoto == null
        corrections.whoIsIn(now.id) { found ->
            if (mine != asked || closed || item?.id != now.id) return@whoIsIn
            inPhoto = found
            reading = false
        }
    }

    /** The photo's Details are on screen: they show the notice, and a new face is "Marked as", not "Added to". */
    fun detailsUp(up: Boolean) {
        corrections.inDetails = up
        if (up) load()
    }

    val showsPeople: Boolean get() = !closed && item?.let { showsPeople(calls.facesOn, it.mediaType) } == true
    val showsCategories: Boolean get() = !closed && item != null && calls.photoSearchOn

    /** Who is in it is still being read. */
    val loading: Boolean get() = showsPeople && reading

    val peopleTitle: String get() = com.cairnlabs.core.ui.PeopleText.TITLE
    val categoriesTitle: String get() = com.cairnlabs.core.ui.SmartText.CATEGORIES

    /** The named people in it. */
    val people: List<IosWhoPerson>
        get() = inPhoto?.people.orEmpty().map { (person, face) ->
            val name = person.name.orEmpty()
            person(personKey(name), name, face?.face ?: person.picture)
        }

    /** "Add a name" for the faces nobody has named, or null when there is none. */
    val addName: IosWhoPerson?
        get() = inPhoto?.unnamed?.firstOrNull()?.let { person(faceKey(it.face), com.cairnlabs.core.ui.PeopleText.ADD_NAME, it.face) }

    /** The categories it is in now, as the grid has them worked out. */
    val categories: List<String>
        get() = item?.takeIf { !closed && calls.photoSearchOn }?.let { calls.categoriesOf(it.id) }.orEmpty()

    /** Android's "Kept" line; null where this vault has no backup of its own, a decoy too. */
    val keptLine: String? get() = item?.takeIf { !closed }?.let(kept)

    /** People and Categories are both off: Info says where to turn them on. */
    val offersTurnOn: Boolean get() = !closed && item != null && !calls.facesOn && !calls.photoSearchOn && canTurnOn()
    val offerTitle: String get() = com.cairnlabs.core.ui.iphoneCase(CorrectionText.OFFER)

    /** The iPhone's own words: the Vault's page has its own name. */
    val offerDetail: String get() = "Turn them on in Vault > Smart Search."

    /** "Who is this?" for this item: photos only, with face grouping on. */
    val canAskWho: Boolean get() = offers()?.whoIsThis == true
    val whoTitle: String get() = com.cairnlabs.core.ui.iphoneCase(CorrectionText.WHO)
    val addPersonName: String get() = "Add"
    val addCategoryName: String get() = com.cairnlabs.core.ui.iphoneCase(CorrectionText.ADD_TO_CATEGORY)

    /** "Not in Dogs" or "This Isn't Anna" for the category or person the viewer was opened from, or null. */
    val takeOutHereName: String?
        get() = offers()?.let { o -> o.notIn?.let(CorrectionText::notIn) ?: o.notPerson?.let { "${com.cairnlabs.core.ui.IphoneSmartWords.THIS_ISNT} $it" } }

    private fun offers() = item?.takeIf { !closed }?.let { corrections.offers(listOf(it), inViewer = true) }

    fun takeOutName(category: String): String = "Take out of $category"

    private fun person(key: String, name: String, face: FaceRef?): IosWhoPerson {
        if (face != null) faces[key] = face
        return IosWhoPerson(key, name, face != null)
    }

    private fun personKey(name: String) = "p:$name"
    private fun faceKey(face: FaceRef) = "f:${face.itemId.toHex()}#${face.index}"

    /**
     * The picture for a key of [IosWhoPerson] or [IosWhoFace] (a `UIImage` on iPhone, null if there is none). Call the
     * result when the view goes: it erases the picture. A lock erases every one.
     */
    fun face(key: String, onReady: (Any?) -> Unit): () -> Unit {
        val ref = if (closed) null else faces[key]
        if (ref == null) {
            onReady(null)
            return {}
        }
        return crop(ref, onReady)
    }

    // ---- What may be asked ----------------------------------------------------------------

    fun askWho() {
        val now = item ?: return
        if (!closed && calls.facesOn) corrections.askWho(now) { !closed && item?.id == now.id }
    }

    /** A named person in Details. */
    fun tapPerson(key: String) {
        val now = item ?: return
        val found = inPhoto ?: return
        val pair = found.people.firstOrNull { personKey(it.first.name.orEmpty()) == key } ?: return
        if (!closed) corrections.askSomeone(now, pair.first, pair.second, found.named)
    }

    /** "Add a name". True when several faces are marked on the photo, so Details makes way first. */
    fun tapAddName(): Boolean {
        val now = item ?: return false
        val found = inPhoto ?: return false
        if (closed || found.unnamed.isEmpty()) return false
        corrections.askUnnamed(now, found.unnamed, found.named)
        return found.unnamed.size > 1
    }

    /** "Add": the whole photo goes to someone who is not in it yet. */
    fun addPerson() {
        val now = item ?: return
        val found = inPhoto ?: return
        if (!closed) corrections.askAddPerson(now, found.named.filter { now.id !in it.photos })
    }

    fun addCategory() {
        val now = item ?: return
        if (!closed) corrections.askCategory(listOf(now), without = categories)
    }

    /** A category's cross. */
    fun takeOutOf(category: String) {
        val now = item ?: return
        if (!closed) corrections.takeOutOf(category, now)
    }

    fun takeOutHere() {
        val now = item ?: return
        if (!closed && takeOutHereName != null) corrections.takeOut(listOf(now))
    }

    /** As [takeOutHere], if the photo asked about, [key], is still the one shown. */
    fun takeOutHere(key: String) {
        if (item?.id?.toHex() == key) takeOutHere()
    }

    // ---- The sheet ------------------------------------------------------------------------

    val sheet: IosWhoSheet
        get() = when (corrections.asking) {
            is CorrectionAsk.Category -> IosWhoSheet.CATEGORY
            is CorrectionAsk.Person -> IosWhoSheet.PERSON
            is CorrectionAsk.Someone -> IosWhoSheet.SOMEONE
            is CorrectionAsk.Who -> IosWhoSheet.WHO
            null -> IosWhoSheet.CLOSED
        }

    val sheetTitle: String
        get() = when (val ask = corrections.asking) {
            is CorrectionAsk.Category -> com.cairnlabs.core.ui.iphoneCase(CorrectionText.ADD_TO_CATEGORY)
            is CorrectionAsk.Person -> com.cairnlabs.core.ui.iphoneCase(
                when {
                    !corrections.inDetails -> CorrectionText.ADD_TO_PERSON
                    ask.photos.any { it.mediaType == ItemV2.MEDIA_VIDEO } -> CorrectionText.ADD_PERSON_VIDEO
                    else -> CorrectionText.ADD_PERSON
                },
            )
            is CorrectionAsk.Someone -> ask.person.name.orEmpty()
            is CorrectionAsk.Who -> whoTitle
            null -> ""
        }

    /** Under the title of a person's sheet: how many of theirs there are. */
    val sheetDetail: String?
        get() = (corrections.asking as? CorrectionAsk.Someone)?.let {
            val n = it.person.photos.size
            if (n == 1) "1 item" else "$n items"
        }

    /** The face beside the title of a WHO or SOMEONE sheet. */
    val sheetFace: IosWhoPerson?
        get() = when (val ask = corrections.asking) {
            is CorrectionAsk.Who -> person(faceKey(ask.face.face), ask.face.name ?: CorrectionText.NOT_NAMED, ask.face.face)
            is CorrectionAsk.Someone -> person(personKey(ask.person.name.orEmpty()), ask.person.name.orEmpty(), ask.face?.face ?: ask.person.picture)
            else -> null
        }

    /** "Now: X" for a face that is someone's already, or null. */
    val sheetNow: String? get() = (corrections.asking as? CorrectionAsk.Who)?.face?.name?.let(CorrectionText::now)

    /** Who to choose from, in a PERSON or WHO sheet. */
    val sheetPeople: List<IosWhoPerson>
        get() = when (val ask = corrections.asking) {
            is CorrectionAsk.Person -> ask.people.map { person(personKey(it.name.orEmpty()), it.name.orEmpty(), it.picture) }
            is CorrectionAsk.Who -> {
                val others = ask.others
                ask.people.filter { it.name.orEmpty() in others }.map { person(personKey(it.name.orEmpty()), it.name.orEmpty(), it.picture) }
            }
            else -> emptyList()
        }

    /** The categories to choose from, in a CATEGORY sheet. */
    val sheetCategories: List<String> get() = (corrections.asking as? CorrectionAsk.Category)?.categories.orEmpty()

    val nameNewLabel: String get() = com.cairnlabs.core.ui.iphoneCase(CorrectionText.NEW_NAME)
    val categoryNewLabel: String get() = com.cairnlabs.core.ui.iphoneCase(CorrectionText.NEW_CATEGORY)
    val categoryHelp: String get() = CorrectionText.CATEGORY_HELP
    val nameHelp: String get() = com.cairnlabs.core.ui.PeopleText.NAME_HELP
    val maxName: Int get() = SmartPeople.MAX_NAME
    val maxCategoryName: Int get() = com.cairnlabs.core.format.v2.SmartCategories.MAX_NAME
    val seePhotosName: String get() = com.cairnlabs.core.ui.iphoneCase(CorrectionText.SEE_PHOTOS)
    val isntName: String? get() = (corrections.asking as? CorrectionAsk.Someone)?.person?.name?.let(CorrectionText::isnt)

    /** "Not sure", in the WHO sheet asked from a named face's "This isn't X"; else null. */
    val notSureName: String? get() = com.cairnlabs.core.ui.iphoneCase(CorrectionText.NOT_SURE).takeIf { (corrections.asking as? CorrectionAsk.Who)?.notSure != null }

    fun choosePerson(key: String) {
        val people = when (val ask = corrections.asking) {
            is CorrectionAsk.Person -> ask.people
            is CorrectionAsk.Who -> ask.people
            else -> return
        }
        val chosen = people.firstOrNull { personKey(it.name.orEmpty()) == key } ?: return
        if (closed) return
        if (corrections.asking is CorrectionAsk.Who) corrections.name(chosen.name.orEmpty()) else corrections.addToPerson(chosen)
    }

    /** "New name" typed. */
    fun typeName(name: String) {
        if (closed) return
        when (corrections.asking) {
            is CorrectionAsk.Person -> corrections.addToNewPerson(name)
            is CorrectionAsk.Who -> corrections.name(name)
            else -> {}
        }
    }

    /** A category tapped or typed. */
    fun chooseCategory(name: String) {
        if (!closed) corrections.addToCategory(name)
    }

    fun seePhotos() {
        val ask = corrections.asking as? CorrectionAsk.Someone ?: return
        if (closed) return
        corrections.dismissSheet()
        see(ask.person)
    }

    fun notSomeone() {
        if (!closed) corrections.notSomeone()
    }

    fun notSure() {
        if (!closed) corrections.notSure()
    }

    fun dismissSheet() = corrections.dismissSheet()

    // ---- Faces marked on the photo --------------------------------------------------------

    /** The faces to tap on the photo, when there are several; empty otherwise. */
    val marked: List<IosWhoFace>
        get() {
            val pick = corrections.picking ?: return emptyList()
            return pick.faces.mapIndexed { i, f ->
                val face = f.face
                faces[faceKey(face)] = face
                IosWhoFace(
                    i, faceKey(face), CorrectionText.face(i + 1, pick.faces.size), f.name ?: CorrectionText.NOT_NAMED,
                    face.x / 65535.0, face.y / 65535.0, face.w / 65535.0, face.h / 65535.0,
                )
            }
        }

    /** [face] as a picture to draw in the row. */
    fun tile(face: IosWhoFace): IosWhoPerson = IosWhoPerson(face.key, face.name, true)

    val tapFaceHelp: String get() = CorrectionText.TAP_FACE

    fun pickFace(index: Int) {
        val face = corrections.picking?.faces?.getOrNull(index) ?: return
        if (!closed) corrections.pick(face)
    }

    /** Back from the marked faces: they and the sheet go. */
    fun closeMarked() = corrections.close()

    // ---- The hidden question --------------------------------------------------------------

    val hiddenTitle: String? get() = corrections.hiddenAsk?.let { HiddenText.title(it.question) }
    val hiddenText: String get() = corrections.hiddenAsk?.let { HiddenText.text(it.question) }.orEmpty()
    val hiddenYes: String get() = corrections.hiddenAsk?.let { com.cairnlabs.core.ui.iphoneCase(HiddenText.yes(it.question)) }.orEmpty()
    val hiddenCancel: String get() = HiddenText.CANCEL

    fun agree() {
        if (!closed) corrections.agree()
    }

    fun cancelHidden() = corrections.cancelHidden()

    // ---- The notice -----------------------------------------------------------------------

    val notice: String? get() = corrections.notice?.text
    val canUndo: Boolean get() = corrections.notice?.undo != null

    fun undo() {
        if (!closed) corrections.undo()
    }

    fun dismissNotice() = corrections.dismiss()

    /** Something was saved or taken back, here or on the grid: Swift then asks [reload]. */
    val changes: Int get() = corrections.changes

    fun reload() = load()

    fun close() {
        if (closed) return
        closed = true
        release?.invoke()
        release = null
        asked++
        corrections.close()
        corrections.inDetails = false
        // The grid's notice stays, with its Undo; the viewer's own goes with it.
        if (own) corrections.dismiss()
        item = null
        faces.clear()
        inPhoto = null
    }
}
