package com.cairnlabs.core.gallery

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.v2.CorrectionResult
import com.cairnlabs.core.engine.v2.CorrectionUndo
import com.cairnlabs.core.engine.v2.Corrected
import com.cairnlabs.core.engine.v2.HiddenJoin
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartCorrections
import com.cairnlabs.core.format.v2.SmartPeople
import com.cairnlabs.core.smart.face.FaceInPhoto
import com.cairnlabs.core.smart.face.HiddenQuestion
import com.cairnlabs.core.smart.face.PersonShown

/* The owner's corrections of a category or a person (docs/SMART_CORRECTIONS_SPEC.md): what is offered, and the notice after. */

internal object CorrectionText {
    const val ADD_TO_CATEGORY = "Add to category"
    const val ADD_TO_PERSON = "Add to person"
    const val WHO = "Who is this?"
    const val NOT_SAVED = "That could not be saved. Try again."
    const val NOT_UNDONE = "That could not be undone."
    const val NO_CATEGORIES = "No categories yet. Add one in Categories."
    const val NO_PEOPLE = "No one is named yet. Name someone in People first."
    const val TAP_FACE = "Tap a face, on the photo or below."
    const val NOT_NAMED = "Not named"

    fun notIn(category: String) = "Not in $category"
    fun notPerson(name: String) = "Not $name"

    // An open photo's Details in the new look (Owner 2026-12-27).
    const val ADD_PERSON = "Who is in this photo?"
    const val ADD_PERSON_VIDEO = "Who is in this video?"
    const val SEE_PHOTOS = "See photos"
    const val NOT_SURE = "Not sure"
    const val NEW_NAME = "New name"
    const val NEW_CATEGORY = "Add a category"
    const val CATEGORY_HELP = "Stays encrypted. Photos that fit the name are found too."
    fun isnt(name: String) = "This isn't $name"
    fun marked(name: String) = "Marked as $name"
    fun markedNot(name: String) = "Marked as not $name"

    // The ⋮ menu of a person's and a category's page (docs/PLAN_PEOPLE_CATEGORY_MENU.md, Owner 2026-12-28).
    const val THUMB_CHANGED = "Thumbnail changed"
    const val CHOOSE_THUMB = "Choose thumbnail"
    const val AUTOMATIC_THUMB = "Use the automatic one"
    fun tapForThumb(name: String) = "Tap a photo or video to show for $name."
    fun renamed(name: String) = "Renamed to $name"
    fun joined(name: String) = "Joined with $name"

    /** After [who] was given [name], on their own page or on the People page. */
    fun named(who: PersonShown, name: String, out: Corrected) = when {
        out.renamed?.joined == true -> joined(name)
        who.name == null -> marked(name)
        else -> renamed(name)
    }

    /** People and categories, where neither is switched on. */
    const val OFFER = "People and categories"
    const val OFFER_DETAIL = "Turn them on in Smart search"

    fun chosen(n: Int, videos: Boolean) = if (n == 1) (if (videos) "1 item" else "1 photo") else things(n, videos)
    private fun things(n: Int, videos: Boolean) = "$n ${if (videos) "items" else "photos"}"
    fun takenOut(n: Int, name: String, videos: Boolean = false) = if (n == 1) "Taken out of $name" else "${things(n, videos)} taken out of $name"
    fun added(n: Int, name: String, videos: Boolean = false) = if (n == 1) "Added to $name" else "${things(n, videos)} added to $name"

    // "Who is this?" on a face kept as theirs already (approved by Owner 2026-12-28).
    fun already(name: String) = "This face is already $name's. Nothing changed."
    fun shownAgain(name: String) = "$name is shown again."
    fun full(name: String) = "$name is full. It can hold ${SmartCorrections.MAX} changes."
    fun face(n: Int, of: Int) = "Face $n of $of"
    fun now(name: String) = "Now: $name"
}

/** The words of a [HiddenQuestion] (approved by Owner 2026-12-28). "This person" stands for someone hidden without a name. */
internal object HiddenText {
    const val CANCEL = "Cancel"

    fun title(q: HiddenQuestion) = if (q.kind == HiddenQuestion.Kind.BOTH) "Both are hidden" else "${q.hidden ?: "This person"} is hidden"

    fun text(q: HiddenQuestion): String {
        val hidden = q.hidden ?: "this person"
        return when (q.kind) {
            HiddenQuestion.Kind.JOIN -> "Joining them shows $hidden's photos again, together with ${q.other?.let { "$it's" } ?: "these"}."
            HiddenQuestion.Kind.PHOTOS -> "Adding to $hidden shows all of $hidden's photos again."
            HiddenQuestion.Kind.FACE -> "Giving this face to $hidden shows all of $hidden's photos again."
            HiddenQuestion.Kind.SHOW -> "This face is already $hidden's. Do you want to show all of $hidden's photos again?"
            HiddenQuestion.Kind.BOTH -> "They become one person, who stays hidden."
        }
    }

    fun yes(q: HiddenQuestion) = when (q.kind) {
        HiddenQuestion.Kind.JOIN -> "Join and show"
        HiddenQuestion.Kind.PHOTOS, HiddenQuestion.Kind.FACE -> "Add and show"
        HiddenQuestion.Kind.SHOW -> com.cairnlabs.core.ui.PeopleText.SHOW
        HiddenQuestion.Kind.BOTH -> "Join"
    }
}

/** What may be done to the chosen photos, or the one in the viewer. */
internal data class CorrectionOffers(
    /** The opened category they can be taken out of. */
    val notIn: String? = null,
    /** The opened, named person they can be taken out of. */
    val notPerson: String? = null,
    val addToCategory: Boolean = false,
    /** A selection: the whole photos go to a person. */
    val addToPerson: Boolean = false,
    /** One photo in the viewer: "Who is this?", or "Add to person" when it has no face. */
    val whoIsThis: Boolean = false,
)

/** A category takes what photo search shows, videos too, and so does a person, by hand only; "Who is this?" reads faces, so photos only. */
internal fun correctionOffers(open: OpenAlbum?, items: List<ItemV2>, inViewer: Boolean, photoSearchOn: Boolean, facesOn: Boolean): CorrectionOffers {
    if (items.isEmpty() || items.any { it.mediaType != ItemV2.MEDIA_PHOTO && it.mediaType != ItemV2.MEDIA_VIDEO }) return CorrectionOffers()
    val photos = items.all { it.mediaType == ItemV2.MEDIA_PHOTO }
    return CorrectionOffers(
        notIn = (open as? OpenAlbum.Category)?.name?.takeIf { photoSearchOn },
        notPerson = (open as? OpenAlbum.Person)?.shown?.name?.takeIf { facesOn },
        addToCategory = photoSearchOn,
        addToPerson = !inViewer && facesOn,
        whoIsThis = inViewer && facesOn && photos && items.size == 1,
    )
}

/** The host's calls on the open area; every answer comes on the main thread. */
internal interface CorrectionCalls {
    /** What the grid is open on now. */
    val open: OpenAlbum?

    /** The open category or person after a correction or its Undo, until it has been worked out again ([GalleryModel.showCorrected]). */
    fun show(open: OpenAlbum.Smart)
    val photoSearchOn: Boolean
    val facesOn: Boolean
    val categories: List<String>

    /** Those that [photo] is in now. */
    fun categoriesOf(photo: ObjectId): List<String>

    /** How many people are kept (named or hidden), for the message when no more fit. */
    val peopleKept: Int
    fun removeFromCategory(category: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit)
    fun addToCategory(category: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit)
    fun notThisPerson(person: PersonShown, photos: Set<ObjectId>, onDone: (Corrected) -> Unit)
    fun addToPerson(person: PersonShown, photos: Set<ObjectId>, onDone: (Corrected) -> Unit)
    fun addToNewPerson(name: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit)
    fun addToNewCategory(name: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit)
    fun nameFace(who: FaceInPhoto, name: String, onDone: (Corrected) -> Unit)
    fun renamePerson(person: PersonShown, name: String, onDone: (Corrected) -> Unit)
    fun choosePersonThumb(person: PersonShown, item: ObjectId?, onDone: (Corrected) -> Unit)
    fun chooseCategoryThumb(category: String, item: ObjectId?, onDone: (Corrected) -> Unit)
    fun people(onDone: (List<PersonShown>?) -> Unit)
    fun facesIn(photo: ObjectId, onDone: (List<FaceInPhoto>?) -> Unit)
    fun undo(undo: CorrectionUndo, onDone: (Boolean) -> Unit)

    /** The owner said yes to [ask], what one of the calls that give a name came back with. */
    fun agree(ask: HiddenJoin, onDone: (Corrected) -> Unit) = onDone(Corrected(CorrectionResult.NOT_SAVED))

    /** Something was saved or taken back: the grid is read again, and the selection ends. */
    fun changed()
}

/** The one message after a correction; [undo] null: nothing to take back. */
internal class CorrectionNotice(
    val text: String,
    val undo: CorrectionUndo? = null,
    /** The open category or person as it was, for Undo. */
    val before: OpenAlbum.Smart? = null,
)

/** A sheet that asks which category or who. */
internal sealed class CorrectionAsk {
    class Category(val photos: List<ItemV2>, val categories: List<String>) : CorrectionAsk()
    class Person(val photos: List<ItemV2>, val people: List<PersonShown>) : CorrectionAsk()
    /** A person in an open photo: their photos, or "This isn't Maya". [face]: theirs in it; null when the whole photo was added to them. */
    class Someone(val photo: ItemV2, val person: PersonShown, val face: FaceInPhoto?, val people: List<PersonShown>) : CorrectionAsk()

    /** [notSure]: asked from a photo's Details, where the face can also be nobody's for now. */
    class Who(val face: FaceInPhoto, val people: List<PersonShown>, val notSure: ItemV2? = null) : CorrectionAsk() {
        /** Everyone to choose from: not the one the face is shown as already. */
        val others: List<String> get() = people.map { it.name.orEmpty() }.filter { !it.equals(face.name, ignoreCase = true) }
    }
}

/**
 * Who is in one photo, for its Details: [people] (none who is hidden) with their face in it, if it has one, and the faces that
 * are nobody's with a name. [named]: everyone there is to choose from.
 */
internal class InPhoto(val people: List<Pair<PersonShown, FaceInPhoto?>>, val unnamed: List<FaceInPhoto>, val named: List<PersonShown>) {
    companion object {
        /** Named people stand first, in the People page's order. A hidden person's face is left out: it is not to be asked about. */
        fun of(photo: ObjectId, faces: List<FaceInPhoto>, people: List<PersonShown>): InPhoto {
            val named = people.filter { it.name != null && !it.hidden }
            return InPhoto(
                named.filter { photo in it.photos }.map { p -> p to faces.firstOrNull { it.name != null && it.name.equals(p.name, ignoreCase = true) } },
                faces.filter { it.name == null && it.person?.hidden != true },
                named,
            )
        }
    }
}

/** The faces of one photo, marked in the viewer for one to be tapped. */
internal class FacePick(val photo: ObjectId, val faces: List<FaceInPhoto>, val people: List<PersonShown>)

/** Asked before someone hidden is joined or shown again; [agree] is the yes. */
internal class HiddenAsk(val question: HiddenQuestion, val agree: () -> Unit)

/**
 * Corrections over the open area. One per gallery screen, in memory only: leaving the screen or locking drops the notice and
 * the sheets with it. Main thread.
 */
class Corrections internal constructor(private val calls: CorrectionCalls) {
    internal var notice by mutableStateOf<CorrectionNotice?>(null)
        private set
    internal var asking by mutableStateOf<CorrectionAsk?>(null)
        private set
    internal var picking by mutableStateOf<FacePick?>(null)
        private set

    /** Nothing is changed while this is asked, and never without its yes ([agree]). */
    internal var hiddenAsk by mutableStateOf<HiddenAsk?>(null)
        private set

    /** Raised when something was saved or taken back: an open photo's Details are read again. */
    internal var changes by mutableStateOf(0)
        private set

    /** An open photo's Details are up: they show the notice themselves, since the usual place is behind them. */
    internal var inDetails by mutableStateOf(false)

    /** An answer that comes after [close] opens nothing. */
    private var turn = 0

    /** How often the screen was left ([close]): a question that comes back after that is not asked on another one. */
    private var left = 0

    /** Corrections and Undos not answered yet, and the question that waits for them ([onceSaved]). */
    private var saving = 0
    private var waiting: (() -> Unit)? = null

    /**
     * Who is who is read on another worker than the one that saves, so asked right after an Undo it could still give the
     * people from before it: the sheet then left out the very person the face was to be given to. So [ask] runs once
     * everything is saved.
     */
    private fun onceSaved(ask: () -> Unit) {
        if (saving == 0) ask() else waiting = ask
    }

    internal fun agree() {
        val ask = hiddenAsk ?: return
        hiddenAsk = null
        ask.agree()
    }

    /** Cancel, or Back: nothing is changed. */
    internal fun cancelHidden() {
        hiddenAsk = null
    }

    /** What is asked or marked from before goes, since the people change; what is asked from now on waits. */
    private fun startSaving() {
        drop()
        notice = null
        saving++
    }

    private fun saved() {
        if (--saving > 0) return
        changes++
        val next = waiting
        waiting = null
        next?.invoke()
    }

    internal fun offers(items: List<ItemV2>, inViewer: Boolean) =
        correctionOffers(calls.open, items, inViewer, calls.photoSearchOn, calls.facesOn)

    internal fun facesIn(photo: ObjectId, onDone: (List<FaceInPhoto>?) -> Unit) = calls.facesIn(photo, onDone)

    /** "Not in Dogs" or "Not Anna", by what is opened. */
    internal fun takeOut(items: List<ItemV2>) {
        val ids = items.mapTo(LinkedHashSet()) { it.id }
        val videos = items.any { it.mediaType == ItemV2.MEDIA_VIDEO }
        when (val from = calls.open) {
            is OpenAlbum.Category -> apply(CorrectionText.takenOut(ids.size, from.name, videos), from.name, ids, people = false) {
                calls.removeFromCategory(from.name, ids, it)
            }
            is OpenAlbum.Person -> {
                val name = from.shown.name ?: return
                apply(CorrectionText.takenOut(ids.size, name, videos), name, ids, people = true) { calls.notThisPerson(from.shown, ids, it) }
            }
            is OpenAlbum.Own, null -> {}
        }
    }

    internal fun askCategory(items: List<ItemV2>, without: List<String> = emptyList()) {
        drop()
        notice = null
        asking = CorrectionAsk.Category(items, calls.categories - without.toSet())
    }

    internal val facesOn: Boolean get() = calls.facesOn
    internal val photoSearchOn: Boolean get() = calls.photoSearchOn
    internal fun categoriesOf(photo: ObjectId): List<String> = calls.categoriesOf(photo)

    /** A category's cross in Details, whatever page is open. */
    internal fun takeOutOf(category: String, item: ItemV2) {
        val ids = setOf(item.id)
        val here = (calls.open as? OpenAlbum.Category)?.name?.trim().equals(category.trim(), ignoreCase = true)
        apply(CorrectionText.takenOut(1, category), category, if (here) ids else emptySet(), people = false) { calls.removeFromCategory(category, ids, it) }
    }

    /** Who is in [photo]; null: it could not be read. Answers on the main thread; asked while something is being saved, [changes] asks again. */
    internal fun whoIsIn(photo: ObjectId, onDone: (InPhoto?) -> Unit) = calls.facesIn(photo) { faces ->
        if (faces == null) onDone(null) else calls.people { people -> onDone(people?.let { InPhoto.of(photo, faces, it) }) }
    }

    /** A named face in Details was tapped. */
    internal fun askSomeone(photo: ItemV2, person: PersonShown, face: FaceInPhoto?, people: List<PersonShown>) = ask(CorrectionAsk.Someone(photo, person, face, people))

    /** A face without a name: one is asked about at once, several are marked on the photo first. */
    internal fun askUnnamed(photo: ItemV2, faces: List<FaceInPhoto>, people: List<PersonShown>) {
        if (faces.size == 1) return ask(CorrectionAsk.Who(faces.single(), people))
        drop()
        notice = null
        picking = FacePick(photo.id, faces, people)
    }

    /** "Add" beside the people in Details: the whole photo goes to one of [people]. */
    internal fun askAddPerson(photo: ItemV2, people: List<PersonShown>) = ask(CorrectionAsk.Person(listOf(photo), people))

    private fun ask(what: CorrectionAsk) {
        drop()
        notice = null
        asking = what
    }

    /** "This isn't Maya": then who, or nobody for now. Someone without a face in it is taken out at once. */
    internal fun notSomeone() {
        val ask = asking as? CorrectionAsk.Someone ?: return
        if (ask.face != null) ask(CorrectionAsk.Who(ask.face, ask.people, ask.photo)) else notInPhoto(ask.person, ask.photo)
    }

    /** "Not sure" who it is instead. */
    internal fun notSure() {
        val ask = asking as? CorrectionAsk.Who ?: return
        val photo = ask.notSure ?: return
        notInPhoto(ask.face.person ?: return, photo)
    }

    private fun notInPhoto(person: PersonShown, photo: ItemV2) {
        val name = person.name ?: return
        drop()
        val here = (calls.open as? OpenAlbum.Person)?.shown?.name?.trim().equals(name.trim(), ignoreCase = true)
        val ids = setOf(photo.id)
        apply(CorrectionText.markedNot(name), name, if (here) ids else emptySet(), people = true) { calls.notThisPerson(person, ids, it) }
    }

    internal fun addToCategory(category: String) {
        addToCategory(category, (asking as? CorrectionAsk.Category)?.photos ?: return)
    }

    /** [items] go into [category]; one that is not there yet is made. */
    internal fun addToCategory(category: String, items: List<ItemV2>) {
        val name = category.trim().take(com.cairnlabs.core.format.v2.SmartCategories.MAX_NAME).trim()
        if (items.isEmpty() || name.isEmpty()) return
        val here = calls.categories.firstOrNull { it.trim().equals(name, ignoreCase = true) }
        drop()
        val ids = items.mapTo(LinkedHashSet()) { it.id }
        val videos = items.any { it.mediaType == ItemV2.MEDIA_VIDEO }
        apply(CorrectionText.added(ids.size, here ?: name, videos), here ?: name, emptySet(), people = false) {
            if (here != null) calls.addToCategory(here, ids, it) else calls.addToNewCategory(name, ids, it)
        }
    }

    /** "Add to person" for a selection. [still]: it is the selection yet; an answer that comes later opens nothing. */
    internal fun askPeople(items: List<ItemV2>, still: () -> Boolean = { true }) {
        drop()
        notice = null
        onceSaved { named(still) { asking = CorrectionAsk.Person(items, it) } }
    }

    internal fun addToPerson(person: PersonShown) {
        addToPerson(person, (asking as? CorrectionAsk.Person)?.photos ?: return)
    }

    internal fun addToPerson(person: PersonShown, items: List<ItemV2>) {
        val name = person.name ?: return
        drop()
        val ids = items.mapTo(LinkedHashSet()) { it.id }
        val videos = items.any { it.mediaType == ItemV2.MEDIA_VIDEO }
        apply(CorrectionText.added(ids.size, name, videos), name, emptySet(), people = true) { calls.addToPerson(person, ids, it) }
    }

    /** "New name": the asked photos go to someone who is not among the people yet. */
    internal fun addToNewPerson(name: String) = addToNewPerson(name, (asking as? CorrectionAsk.Person)?.photos.orEmpty())

    internal fun addToNewPerson(name: String, items: List<ItemV2>) {
        val clean = name.trim().take(SmartPeople.MAX_NAME).trim()
        if (items.isEmpty() || clean.isEmpty()) return
        drop()
        val ids = items.mapTo(LinkedHashSet()) { it.id }
        val videos = items.any { it.mediaType == ItemV2.MEDIA_VIDEO }
        apply(CorrectionText.added(ids.size, clean, videos), clean, emptySet(), people = true) { calls.addToNewPerson(clean, ids, it) }
    }

    /** Everyone with a name, for the one sheet of the choosing bar; null: they could not be read. */
    internal fun whoToChoose(onDone: (List<PersonShown>?) -> Unit) = onceSaved {
        calls.people { shown -> onDone(shown?.filter { it.name != null && !it.hidden }) }
    }

    internal val categories: List<String> get() = calls.categories

    /** "Who is this?" on [photo]: one face asks at once, several are marked first, none offers the whole photo. [still] as in [askPeople]. */
    internal fun askWho(photo: ItemV2, still: () -> Boolean = { true }) {
        drop()
        notice = null
        val asked = turn
        onceSaved {
            calls.facesIn(photo.id) { faces ->
                if (asked != turn || !still()) return@facesIn
                if (faces == null) {
                    notice = CorrectionNotice(CorrectionText.NOT_SAVED)
                } else {
                    named(still) { people ->
                        when (faces.size) {
                            0 -> asking = CorrectionAsk.Person(listOf(photo), people)
                            1 -> asking = CorrectionAsk.Who(faces.single(), people)
                            else -> picking = FacePick(photo.id, faces, people)
                        }
                    }
                }
            }
        }
    }

    internal fun pick(face: FaceInPhoto) {
        asking = CorrectionAsk.Who(face, picking?.people ?: return)
    }

    /** The face asked about is [name]'s. A face in a group nobody named names the whole group. */
    internal fun name(name: String) {
        val who = (asking as? CorrectionAsk.Who)?.face ?: return
        val clean = name.trim().take(SmartPeople.MAX_NAME)
        if (clean.isEmpty()) return
        drop()
        val marked = inDetails
        val done = { out: Corrected ->
            val already = out.already
            when {
                already != null -> if (already.shownAgain) CorrectionText.shownAgain(already.name) else CorrectionText.already(already.name)
                marked -> CorrectionText.marked(clean)
                else -> CorrectionText.added(1, clean)
            }
        }
        apply(done, clean, people = true, next = { open, _ -> open.without(emptySet()) }) { calls.nameFace(who, clean, it) }
    }

    /**
     * Rename, or Add a name, from the open person's ⋮: they are [name] from now on, one with whoever has it already. Their
     * page stays open. An empty name or the same one does nothing.
     */
    internal fun rename(name: String) {
        val who = (calls.open as? OpenAlbum.Person)?.shown ?: return
        val clean = name.trim().take(SmartPeople.MAX_NAME).trim()
        if (clean.isEmpty() || clean == who.name) return
        val done = { out: Corrected -> CorrectionText.named(who, clean, out) }
        val next = { open: OpenAlbum.Smart, out: Corrected -> out.renamed?.let { (open as? OpenAlbum.Person)?.renamed(it.person) } ?: open }
        apply(done, clean, people = true, newPerson = who.name == null, next) { calls.renamePerson(who, clean, it) }
    }

    /** "Choose thumbnail" of the open person or category: [item] is shown for them; null: the automatic one. Nothing for someone with no name. */
    internal fun chooseThumb(item: ItemV2?) {
        when (val of = calls.open) {
            is OpenAlbum.Category -> apply({ CorrectionText.THUMB_CHANGED }, of.name, people = false) { calls.chooseCategoryThumb(of.name, item?.id, it) }
            is OpenAlbum.Person -> apply({ CorrectionText.THUMB_CHANGED }, of.shown.name ?: return, people = true, newPerson = false) { calls.choosePersonThumb(of.shown, item?.id, it) }
            is OpenAlbum.Own, null -> {}
        }
    }

    private fun named(still: () -> Boolean, then: (List<PersonShown>) -> Unit) {
        val asked = turn
        calls.people { shown ->
            if (asked != turn || !still()) return@people
            if (shown == null) notice = CorrectionNotice(CorrectionText.NOT_SAVED)
            else then(shown.filter { it.name != null && !it.hidden })
        }
    }

    /** The sheet alone; the marked faces stay. */
    internal fun dismissSheet() {
        asking = null
    }

    /** The screen is left, or something else covers it. */
    internal fun close() {
        left++
        drop()
    }

    private fun drop() {
        turn++
        waiting = null
        asking = null
        picking = null
        hiddenAsk = null
    }

    /** Drops [shown], or whatever notice there is. */
    internal fun dismiss(shown: CorrectionNotice? = notice) {
        if (notice === shown) notice = null
    }

    /** Those of [leaving] leave the open page at once. */
    private fun apply(done: String, name: String, leaving: Set<ObjectId>, people: Boolean, call: ((Corrected) -> Unit) -> Unit) {
        val next = { open: OpenAlbum.Smart, _: Corrected -> open.without(leaving) }
        apply({ done }, name, people, next = next.takeIf { people || leaving.isNotEmpty() }, call = call)
    }

    /**
     * [next]: what the open category or person is until the host has worked them out again; null: as it is. [newPerson]: someone
     * may be added, so no room for one more is a reason.
     */
    private fun apply(
        done: (Corrected) -> String,
        name: String,
        people: Boolean,
        newPerson: Boolean = people,
        next: ((OpenAlbum.Smart, Corrected) -> OpenAlbum.Smart)? = null,
        /** What was open when it was asked for; a yes to a question keeps it. */
        opened: OpenAlbum? = calls.open,
        call: ((Corrected) -> Unit) -> Unit,
    ) {
        startSaving()
        val from = left
        call { out ->
            val ask = out.ask
            if (ask != null && (from != left || calls.open?.key != opened?.key)) {
                // Its page is gone: asked here, it would be about someone else's.
                notice = CorrectionNotice(CorrectionText.NOT_SAVED)
                saved()
                return@call
            }
            if (ask != null) {
                // This question comes first; what was asked for meanwhile is asked for again after it.
                drop()
                hiddenAsk = HiddenAsk(ask.question) { apply(done, name, people, newPerson, next, opened) { calls.agree(ask, it) } }
                saved()
                return@call
            }
            notice = when (out.result) {
                CorrectionResult.FULL -> CorrectionNotice(
                    when {
                        newPerson && calls.peopleKept >= SmartPeople.MAX -> com.cairnlabs.core.ui.PeopleText.FULL
                        !people && calls.categories.size >= com.cairnlabs.core.format.v2.SmartCategories.MAX && calls.categories.none { it.trim().equals(name, ignoreCase = true) } -> com.cairnlabs.core.ui.SmartText.FULL
                        else -> CorrectionText.full(name)
                    },
                )
                CorrectionResult.NOT_SAVED -> CorrectionNotice(CorrectionText.NOT_SAVED)
                CorrectionResult.SAVED -> {
                    // Only what is still open, as it is now: it may have been worked out again meanwhile.
                    val before = (calls.open as? OpenAlbum.Smart)?.takeIf { it.key == opened?.key && (it is OpenAlbum.Person) == people && next != null }
                    // Those taken out leave at once; the host then works the people or categories out again, and the page follows.
                    if (before != null && next != null) calls.show(next(before, out))
                    calls.changed()
                    CorrectionNotice(done(out), out.undo, before)
                }
            }
            saved()
        }
    }

    internal fun undo() {
        val shown = notice ?: return
        val undo = shown.undo ?: return
        startSaving()
        calls.undo(undo) { ok ->
            if (!ok) {
                notice = CorrectionNotice(CorrectionText.NOT_UNDONE)
            } else {
                shown.before?.let { if (calls.open?.key == it.key) calls.show(it) }
                calls.changed()
            }
            saved()
        }
    }
}
