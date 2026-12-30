package com.cairnlabs.core.smart.face

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.FaceAnchor
import com.cairnlabs.core.format.v2.SmartCorrections
import com.cairnlabs.core.format.v2.SmartPeople
import com.cairnlabs.core.format.v2.SmartPerson

/**
 * One face in a photo and who it is shown as now ([person], null: nobody), for "Who is this?". A hidden person stays in
 * [person], which a correction needs; only [name] may be shown.
 */
class FaceInPhoto(val face: FaceRef, val person: PersonShown?) {
    /** Null for nobody, someone with no name, and someone hidden. */
    val name: String? get() = person?.takeIf { !it.hidden }?.name
}

/**
 * The people list after the owner corrects who is in a photo (§27.9, docs/SMART_CORRECTIONS_SPEC.md; Owner 2026-12-26).
 * Each function gives the whole new list, or null when a list would pass its limit ([SmartCorrections.MAX],
 * [SmartPeople.MAX]): then nothing is to be saved. Pure; ids and names only.
 *
 * What is added clears what was taken out before, and the reverse. A face is one person's anchor at most.
 */
object PeopleCorrections {
    /**
     * Whom of [people] a page that shows [person] means: the same one, else, when it changed since the page was made, the
     * one of that name, else the one who holds one of its faces. Null when there is none any more.
     */
    fun find(people: List<SmartPerson>, person: SmartPerson?): SmartPerson? {
        if (person == null) return null
        return people.firstOrNull { it == person }
            ?: people.firstOrNull { it.name.isNotBlank() && sameName(it, person.name) }
            ?: people.firstOrNull { p -> p.anchors.any { it in person.anchors } }
    }

    internal fun sameName(p: SmartPerson, name: String): Boolean = p.name.trim().equals(name.trim(), ignoreCase = true)

    /**
     * "Not Anna" on [photos] of [shown]: her faces in them are never hers again, and a photo added whole leaves. When all
     * her anchors were in them, the best of her other faces take their place; one left with no face and no photo goes.
     */
    fun takeOut(people: List<SmartPerson>, shown: PersonShown, photos: Set<ObjectId>): List<SmartPerson>? {
        val p = find(people, shown.person) ?: return people
        val faces = shown.faces.filter { it.itemId in photos }.map { it.anchor } + p.anchors.filter { it.itemId in photos }
        return replace(people, p, without(people, p, faces.distinct(), p.also.filter { it !in photos }, shown.faces) ?: return null)
    }

    /**
     * [p] without [faces] and with [also]; [hers] are the faces she is shown with, maybe from before the last correction, so
     * one that was taken out of her or that someone else of [people] has by now never marks her again. Null past the limit.
     */
    private fun without(people: List<SmartPerson>, p: SmartPerson, faces: List<FaceAnchor>, also: List<ObjectId>, hers: List<FaceRef>): SmartPerson? {
        val not = (p.notFaces + faces).distinct()
        if (not.size > SmartCorrections.MAX) return null
        val out = faces.toHashSet()
        val anchors = p.anchors.filter { it !in out }.ifEmpty {
            val never = people.filter { it != p }.flatMapTo(not.toHashSet()) { it.anchors }
            hers.map { it.anchor }.filter { it !in never }.take(SmartPeople.MAX_ANCHORS)
        }
        return p.copy(anchors = anchors, notFaces = not, also = also)
    }

    /** [people] with [next] in [p]'s place, or without her when nothing marks her any more. */
    private fun replace(people: List<SmartPerson>, p: SmartPerson, next: SmartPerson): List<SmartPerson> =
        people.mapNotNull { if (it != p) it else next.takeIf { n -> n.anchors.isNotEmpty() || n.also.isNotEmpty() } }

    /** "Add to Anna": [photos] are hers whole, whether a face was found in them or not. Faces of them taken out before may be hers again. */
    fun addPhotos(people: List<SmartPerson>, shown: PersonShown, photos: Set<ObjectId>): List<SmartPerson>? {
        val p = find(people, shown.person) ?: return people
        val also = (photos + p.also).distinct()
        if (also.size > SmartCorrections.MAX) return null
        return replace(people, p, p.copy(also = also, notFaces = p.notFaces.filter { it.itemId !in photos }))
    }

    /**
     * "New name" for chosen photos: someone called [name] who has [photos] whole, with no face of theirs known yet. A person
     * here who has that name (in any case) gets them, and is shown again if hidden. Null for no name, or past a limit.
     */
    fun newPerson(people: List<SmartPerson>, name: String, photos: Set<ObjectId>): List<SmartPerson>? {
        val clean = name.trim().take(SmartPeople.MAX_NAME)
        if (clean.isEmpty()) return null
        val same = people.firstOrNull { it.name.isNotBlank() && sameName(it, clean) }
        if (same != null) {
            val more = addPhotos(people, PersonShown(emptyList(), same), photos) ?: return null
            return more.map { if (it.hidden && sameName(it, clean)) it.copy(hidden = false) else it }
        }
        if (people.size >= SmartPeople.MAX || photos.size > SmartCorrections.MAX) return null
        return people + SmartPerson(clean, emptyList(), also = photos.toList())
    }

    /**
     * "Who is this?": the face of [who] is [name]'s from now on, a person here (in any case) or a new one. Someone named or
     * hidden who had that face loses it, and only it. A face of a group nobody named names the whole group, as naming it on
     * the People page does (§27.9: a group that holds a person's face is that person). Null for no name too.
     */
    fun nameFace(people: List<SmartPerson>, who: FaceInPhoto, name: String): List<SmartPerson>? {
        val clean = name.trim().take(SmartPeople.MAX_NAME)
        if (clean.isEmpty()) return null
        val face = who.face.anchor
        val target = people.firstOrNull { it.name.isNotBlank() && sameName(it, clean) }
        val now = find(people, who.person?.person)
        if (now != null && now == target && face in now.anchors) return people
        var list = people
        for (p in people) {
            if (p == target || (p != now && face !in p.anchors)) continue
            val hers = if (p == now) who.person!!.faces else emptyList()
            list = replace(list, p, without(list, p, listOf(face), p.also, hers) ?: return null)
        }
        // Unless the group became someone's since it was asked about: then only this face is moved.
        val group = who.person?.takeIf { now == null && !PeopleNames.isTaken(list, it) }?.faces.orEmpty().filter { it.anchor != face }
        return PeopleNames.withName(list, PersonShown(listOf(who.face) + group, null), target?.name ?: clean)
    }

    /**
     * The anchors kept and the photos added whole when [anchors] are more than a person may have: the first
     * [SmartPeople.MAX_ANCHORS] stay, and the photo of each of [own] that has to make room is kept in [also] while there is
     * space, so a face the owner once placed by hand is not lost.
     */
    internal fun fit(anchors: List<FaceAnchor>, own: List<FaceAnchor>, also: List<ObjectId>): Pair<List<FaceAnchor>, List<ObjectId>> {
        val kept = anchors.distinct().take(SmartPeople.MAX_ANCHORS)
        val on = kept.mapTo(HashSet()) { it.itemId }
        val left = own.filter { it !in kept }.map { it.itemId }.filter { it !in on }
        return kept to (also + left).distinct().take(maxOf(SmartCorrections.MAX, also.size))
    }

    /**
     * §27.9, once a new face model has read photos an anchor or a `not_faces` is on: each such one of [people] moves to the
     * face at the same place in the picture, an intersection over union of [PeopleFromOthers.SAME_FACE] or more between
     * [old]'s box and one of [now]'s (both by item, in the data's order). The photo of an anchor whose face the new model
     * does not find stays the person's whole; a `not_faces` of one goes. An item [old] does not have keeps its places.
     */
    fun moved(people: List<SmartPerson>, old: Map<ObjectId, List<IntArray>>, now: Map<ObjectId, List<IntArray>>): List<SmartPerson> {
        fun place(a: FaceAnchor): FaceAnchor? {
            val before = old.getValue(a.itemId).getOrNull(a.face) ?: return null
            val best = now[a.itemId].orEmpty().withIndex().maxByOrNull { PeopleFromOthers.iou(before, it.value) } ?: return null
            return FaceAnchor(a.itemId, best.index).takeIf { PeopleFromOthers.iou(before, best.value) >= PeopleFromOthers.SAME_FACE }
        }
        return SmartPeople.cleanAll(
            people.map { p ->
                if ((p.anchors + p.notFaces).none { it.itemId in old }) return@map p
                val anchors = p.anchors.map { if (it.itemId in old) place(it) else it }
                val lost = p.anchors.zip(anchors).mapNotNull { (a, b) -> a.itemId.takeIf { b == null } }
                p.copy(
                    anchors = anchors.filterNotNull().distinct(),
                    notFaces = p.notFaces.mapNotNull { if (it.itemId in old) place(it) else it }.distinct(),
                    also = (p.also + lost).distinct(),
                )
            },
        )
    }
}
