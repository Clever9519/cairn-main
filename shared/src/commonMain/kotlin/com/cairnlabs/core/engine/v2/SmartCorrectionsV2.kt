package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.SmartCategories
import com.cairnlabs.core.format.v2.SmartCategory
import com.cairnlabs.core.format.v2.SmartCorrections
import com.cairnlabs.core.format.v2.SmartPeople
import com.cairnlabs.core.format.v2.SmartPerson
import com.cairnlabs.core.smart.face.FaceInPhoto
import com.cairnlabs.core.smart.face.HiddenJoins
import com.cairnlabs.core.smart.face.HiddenQuestion
import com.cairnlabs.core.smart.face.Naming
import com.cairnlabs.core.smart.face.PeopleCorrections
import com.cairnlabs.core.smart.face.PeopleNames
import com.cairnlabs.core.smart.face.PersonShown

/*
 * What the owner corrects by hand in the open area's categories and people (§27.8, §27.9, docs/SMART_CORRECTIONS_SPEC.md;
 * approved by Owner 2026-12-26). Each call is one commit that changes only `smart`, or none. The area's own index alone
 * holds it, so nothing passes between a vault and its decoy. Ids are never logged.
 */

/** What came of a correction. */
enum class CorrectionResult {
    /** Kept, or there was nothing to change. */
    SAVED,

    /** Nothing changed: a list would hold over [SmartCorrections.MAX] ids, or the people over [SmartPeople.MAX]. */
    FULL,

    /** Nothing changed: the feature is off, the category or person is not there any more or has no name yet, or it could not be written. */
    NOT_SAVED,
}

/**
 * [undo] takes it back ([undoCorrection]); null when nothing was changed. [renamed]: after a [renamePerson] that was kept.
 * [ask]: nothing was changed, since the owner is to be asked first ([nameOrAsk]). [already]: "Who is this?" said what was kept.
 */
class Corrected(val result: CorrectionResult, val undo: CorrectionUndo? = null, val renamed: Renamed? = null, val ask: HiddenJoin? = null, val already: AlreadyTheirs? = null)

/** The face named in "Who is this?" was kept as [name]'s already: they are [shownAgain] now, or nothing changed. */
class AlreadyTheirs(val name: String, val shownAgain: Boolean)

/** A name that would join someone hidden or show them again: [question] is asked, and a yes gives this back to [nameOrAsk]. In memory only. */
class HiddenJoin internal constructor(val question: HiddenQuestion, internal val naming: Naming)

/** Whom a [renamePerson] left: [person] as kept now; [joined]: someone else had the name, and the two are one. */
class Renamed(val person: SmartPerson, val joined: Boolean)

/** How things were before one correction, and after it. In memory only, for the Undo of the message that follows it. */
sealed class CorrectionUndo {
    internal class InCategory(val before: SmartCategory, val after: SmartCategory, val chosen: Boolean) : CorrectionUndo()
    internal class NewCategory(val after: SmartCategory, val chosen: Boolean) : CorrectionUndo()
    internal class OfPeople(val before: List<SmartPerson>, val after: List<SmartPerson>) : CorrectionUndo()
}

private val FULL = Corrected(CorrectionResult.FULL)
private val NOT_SAVED = Corrected(CorrectionResult.NOT_SAVED)
private val UNCHANGED = Corrected(CorrectionResult.SAVED)

/** [change], for a screen: anything that stops it (a lock, no space) is [CorrectionResult.NOT_SAVED]. */
fun corrected(change: () -> Corrected): Corrected = runCatching(change).getOrDefault(NOT_SAVED)

private fun UnlockedVaultV2.itemsHere(): Set<ObjectId> = manifest.items.mapTo(HashSet()) { it.id }

/** The items that may be shown at [now]: not in Recently deleted, past their timer or hidden (§27.3). Never waits for a change. */
fun UnlockedVaultV2.shownItems(now: Long): Set<ObjectId> = manifest.items.filter { it.isShown(now) }.mapTo(HashSet()) { it.id }

/** "Add to category": [photos] are in the category named [category] whatever photo search finds, first in it. */
fun UnlockedVaultV2.addToCategory(category: String, photos: Collection<ObjectId>): Corrected = correctCategory(category, photos) { c, ids ->
    c.copy(added = (ids + c.added).distinct(), removed = c.removed.filter { it !in ids })
}

/**
 * "Add a category" for chosen photos: a category called [name] with [photos] in it, last in the list. One of that name (in any
 * case) that is there already gets them. A name the app suggests brings its search words.
 */
fun UnlockedVaultV2.addToNewCategory(name: String, photos: Collection<ObjectId>): Corrected = change {
    val clean = name.replace('\n', ' ').trim().take(SmartCategories.MAX_NAME).trim()
    if (!photoSearchOn || clean.isEmpty()) return@change NOT_SAVED
    val list = smartCategories
    if (list.any { it.name.trim().equals(clean, ignoreCase = true) }) return@change addToCategory(clean, photos)
    val here = itemsHere()
    val ids = photos.filter { it in here }.distinct()
    if (ids.isEmpty()) return@change NOT_SAVED
    if (list.size >= SmartCategories.MAX || ids.size > SmartCorrections.MAX) return@change FULL
    val words = SmartCategories.SUGGESTIONS.firstOrNull { it.name.equals(clean, ignoreCase = true) }?.words.orEmpty()
    val new = SmartCategory(clean, words, added = ids)
    val chosen = manifest.smart?.categoriesChosen == true
    commitSmart { it.copy(categories = list + new, categoriesChosen = true) }
    Corrected(CorrectionResult.SAVED, CorrectionUndo.NewCategory(new, chosen))
}

/** "Not in Dogs": [photos] are not in the category named [category], whatever photo search finds. The photos stay. */
fun UnlockedVaultV2.removeFromCategory(category: String, photos: Collection<ObjectId>): Corrected = correctCategory(category, photos) { c, ids ->
    c.copy(added = c.added.filter { it !in ids }, removed = (ids + c.removed).distinct())
}

/** Correcting one of the app's own categories makes the list the owner's (§27.8), as adding or removing one does. */
private fun UnlockedVaultV2.correctCategory(name: String, photos: Collection<ObjectId>, edit: (SmartCategory, Set<ObjectId>) -> SmartCategory): Corrected = change {
    if (!photoSearchOn) return@change NOT_SAVED
    val list = smartCategories
    val at = list.indexOfFirst { it.name.trim().equals(name.trim(), ignoreCase = true) }
    if (at < 0) return@change NOT_SAVED
    val here = itemsHere()
    val before = list[at]
    val after = edit(before, photos.filterTo(LinkedHashSet()) { it in here })
    if (after == before) return@change UNCHANGED
    if (after.added.size > SmartCorrections.MAX || after.removed.size > SmartCorrections.MAX) return@change FULL
    val chosen = manifest.smart?.categoriesChosen == true
    commitSmart { it.copy(categories = list.toMutableList().also { l -> l[at] = after }, categoriesChosen = true) }
    Corrected(CorrectionResult.SAVED, CorrectionUndo.InCategory(before, after, chosen))
}

/** "Not Anna": the faces [person] is shown with in [photos] are never hers again, and photos added whole leave her. */
fun UnlockedVaultV2.notThisPerson(person: PersonShown, photos: Collection<ObjectId>): Corrected = correctPerson(person, photos) { list, ids ->
    PeopleCorrections.takeOut(list, person, ids)
}

/** "Add to Anna": [photos] are hers whole, also where no face was found. */
fun UnlockedVaultV2.addToPerson(person: PersonShown, photos: Collection<ObjectId>): Corrected = correctPerson(person, photos) { list, ids ->
    PeopleCorrections.addPhotos(list, person, ids)
}

/**
 * The one way for a screen to give a name (Owner 2026-12-28): when [naming] would join someone hidden, or show them again,
 * nothing is changed and [Corrected.ask] says what to ask.
 */
fun UnlockedVaultV2.nameOrAsk(naming: Naming): Corrected = named(naming, agreed = null)

/**
 * The owner said yes to [agreed]. Looked at again in the same change that saves: when the question would say something else by
 * now it is asked anew, and when nobody of that name is here any more, or two who were to stay hidden are shown by now,
 * nothing is changed.
 */
fun UnlockedVaultV2.nameOrAsk(agreed: HiddenJoin): Corrected = named(agreed.naming, agreed)

private fun UnlockedVaultV2.named(naming: Naming, agreed: HiddenJoin?): Corrected = change {
    val here = itemsHere()
    val now = when (naming) {
        is Naming.Person -> naming
        // Only what is still here can be added, so nothing is asked for what is not.
        is Naming.Photos -> Naming.Photos(naming.name, naming.photos.filterTo(LinkedHashSet()) { it in here }).takeIf { it.photos.isNotEmpty() }
        is Naming.Face -> naming.takeIf { it.who.face.itemId in here }
    } ?: return@change NOT_SAVED
    val question = HiddenJoins.question(smartPeople, now)
    if (question != null && question != agreed?.question) return@change Corrected(CorrectionResult.NOT_SAVED, ask = HiddenJoin(question, naming))
    if (question == null && agreed != null) {
        val mine = (naming as? Naming.Person)?.let { PeopleCorrections.find(smartPeople, it.person.person) }
        if (agreed.question.kind == HiddenQuestion.Kind.BOTH || HiddenJoins.holder(smartPeople, naming, except = mine) == null) return@change NOT_SAVED
        // The yes was to showing them, not to giving them this face, which is not theirs any more.
        if (agreed.question.kind == HiddenQuestion.Kind.SHOW && !HiddenJoins.isKept(smartPeople, naming as Naming.Face)) return@change NOT_SAVED
    }
    when (naming) {
        is Naming.Person -> renamePerson(naming.person, naming.name)
        is Naming.Photos -> addToNewPerson(naming.name, naming.photos)
        is Naming.Face -> {
            val theirs = HiddenJoins.holder(smartPeople, naming)
            if (question?.kind == HiddenQuestion.Kind.SHOW && theirs != null) {
                val out = correctPeople { PeopleNames.withHidden(it, PersonShown(emptyList(), theirs), hidden = false) }
                Corrected(out.result, out.undo, already = AlreadyTheirs(theirs.name, shownAgain = true))
            } else {
                val out = nameFace(naming.who, naming.name)
                if (out.result != CorrectionResult.SAVED || out.undo != null || theirs == null) out
                else Corrected(out.result, already = AlreadyTheirs(theirs.name, shownAgain = false))
            }
        }
    }
}

/** "New name" for chosen photos: a new person called [name], or the one of that name, has [photos] whole. */
fun UnlockedVaultV2.addToNewPerson(name: String, photos: Collection<ObjectId>): Corrected = change {
    val here = itemsHere()
    val ids = photos.filterTo(LinkedHashSet()) { it in here }
    if (name.isBlank() || ids.isEmpty()) return@change NOT_SAVED
    correctPeople { PeopleCorrections.newPerson(it, name, ids) }
}

/** "Who is this?": the face of [who] is [name]'s, a person of this area (in any case) or a new one. */
fun UnlockedVaultV2.nameFace(who: FaceInPhoto, name: String): Corrected = change {
    if (name.isBlank() || who.face.itemId !in itemsHere()) return@change NOT_SAVED
    correctPeople { PeopleCorrections.nameFace(it, who, name) }
}

/**
 * Rename on a person's own page: [person] is called [name], or, when someone here has that name (in any case), the two are
 * joined under it ([PeopleNames.withName]). Someone with no name yet gets one. An empty name, a person who is not there any
 * more, or a group that became someone's since is not saved.
 */
fun UnlockedVaultV2.renamePerson(person: PersonShown, name: String): Corrected = change {
    val clean = name.trim().take(SmartPeople.MAX_NAME).trim()
    val mine = PeopleCorrections.find(smartPeople, person.person)
    if (clean.isEmpty() || (mine == null && person.person != null)) return@change NOT_SAVED
    val same = smartPeople.firstOrNull { it != mine && PeopleCorrections.sameName(it, clean) }
    if (mine == null && PeopleNames.isTaken(smartPeople, person, except = same)) return@change NOT_SAVED
    val out = correctPeople { if (mine?.name == clean) it else PeopleNames.withName(it, person, clean) }
    if (out.result != CorrectionResult.SAVED) return@change out
    val now = smartPeople.firstOrNull { PeopleCorrections.sameName(it, clean) } ?: return@change NOT_SAVED
    Corrected(out.result, out.undo, Renamed(now, joined = same != null))
}

/**
 * "Choose thumbnail" (§27.9 field 6): [item], one of [person]'s photos and videos, is shown for them; null: the app's own
 * choice again. Only for someone with a name: the area keeps nothing of anyone else.
 */
fun UnlockedVaultV2.choosePersonThumb(person: PersonShown, item: ObjectId?): Corrected = change {
    val mine = PeopleCorrections.find(smartPeople, person.person)
    if (mine == null || mine.name.isBlank()) return@change NOT_SAVED
    if (item != null && (item !in person.photos || item !in itemsHere())) return@change NOT_SAVED
    correctPeople { list -> list.map { if (it == mine) mine.copy(thumb = item) else it } }
}

/** "Choose thumbnail" (§27.8 field 5): [item] is shown for the category named [category]; null: the app's own choice again. */
fun UnlockedVaultV2.chooseCategoryThumb(category: String, item: ObjectId?): Corrected = change {
    if (item != null && item !in itemsHere()) return@change NOT_SAVED
    correctCategory(category, emptyList()) { c, _ -> c.copy(thumb = item) }
}

private fun UnlockedVaultV2.correctPerson(
    person: PersonShown,
    photos: Collection<ObjectId>,
    edit: (List<SmartPerson>, Set<ObjectId>) -> List<SmartPerson>?,
): Corrected = change {
    // Only someone named or hidden is kept (§27.9), so nobody else can be corrected.
    if (PeopleCorrections.find(smartPeople, person.person) == null) return@change NOT_SAVED
    val here = itemsHere()
    correctPeople { edit(it, photos.filterTo(LinkedHashSet()) { id -> id in here }) }
}

private fun UnlockedVaultV2.correctPeople(edit: (List<SmartPerson>) -> List<SmartPerson>?): Corrected {
    if (!facesOn) return NOT_SAVED
    val before = smartPeople
    setSmartPeople(edit(before) ?: return FULL)
    val after = smartPeople
    return if (after == before) UNCHANGED else Corrected(CorrectionResult.SAVED, CorrectionUndo.OfPeople(before, after))
}

/**
 * Takes one correction back, in one commit. False, and nothing changed, when what it changed has changed again since (or the
 * feature is off). Photos deleted meanwhile stay out, and what a sync brought meanwhile stays.
 */
fun UnlockedVaultV2.undoCorrection(undo: CorrectionUndo): Boolean = change {
    val here = itemsHere()
    when (undo) {
        is CorrectionUndo.InCategory -> {
            if (!photoSearchOn) return@change false
            val list = smartCategories.toMutableList()
            val at = list.indexOf(undo.after.only { it in here })
            if (at < 0) return@change false
            list[at] = undo.before.only { it in here }
            // The app's own list again, if that is what it was.
            val chosen = undo.chosen || list != SmartCategories.DEFAULTS
            commitSmart { it.copy(categories = if (chosen) list else emptyList(), categoriesChosen = chosen) }
            true
        }
        is CorrectionUndo.NewCategory -> {
            if (!photoSearchOn) return@change false
            val list = smartCategories.toMutableList()
            if (!list.remove(undo.after.only { it in here })) return@change false
            val chosen = undo.chosen || list != SmartCategories.DEFAULTS
            commitSmart { it.copy(categories = if (chosen) list else emptyList(), categoriesChosen = chosen) }
            true
        }
        is CorrectionUndo.OfPeople -> {
            if (!facesOn) return@change false
            val before = undo.before.mapNotNull { p -> p.only { it in here } }
            val after = undo.after.mapNotNull { p -> p.only { it in here } }
            val list = smartPeople.toMutableList()
            if (after.any { it !in before && !list.remove(it) }) return@change false
            before.forEachIndexed { at, p -> if (p !in after) list.add(at.coerceAtMost(list.size), p) }
            setSmartPeople(list)
            true
        }
    }
}
