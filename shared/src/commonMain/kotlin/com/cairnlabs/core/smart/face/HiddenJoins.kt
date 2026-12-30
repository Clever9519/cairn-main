package com.cairnlabs.core.smart.face

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.SmartPeople
import com.cairnlabs.core.format.v2.SmartPerson

/** What the owner did with a name, which may make two people one. In memory only. */
sealed class Naming {
    abstract val name: String

    /** Rename or "Add a name", on a person's own page or on the People page. */
    class Person(val person: PersonShown, override val name: String) : Naming()

    /** "New name" for chosen photos and videos. */
    class Photos(override val name: String, val photos: Set<ObjectId>) : Naming()

    /** "Who is this?". */
    class Face(val who: FaceInPhoto, override val name: String) : Naming()
}

/**
 * What is asked before someone hidden is joined, or shown again by a name (Owner 2026-12-28): all its words come from here,
 * so an equal question says the same. [hidden]: the hidden one's name, null for none. [other]: who is not hidden, null for
 * a group with no name. [Kind.SHOW]: the face is kept as the hidden one's already, so a yes only shows them again.
 */
data class HiddenQuestion(val kind: Kind, val hidden: String? = null, val other: String? = null) {
    enum class Kind { JOIN, PHOTOS, FACE, SHOW, BOTH }
}

object HiddenJoins {
    /** The question that [naming] needs with [people] as they are now; null: it joins or shows nobody hidden, or changes nothing. */
    fun question(people: List<SmartPerson>, naming: Naming): HiddenQuestion? = when (naming) {
        is Naming.Person -> {
            val mine = PeopleCorrections.find(people, naming.person.person)
            val same = holder(people, naming, except = mine)
            when {
                same == null || (mine == null && naming.person.person != null) || (mine?.hidden != true && !same.hidden) -> null
                PeopleNames.withName(people, naming.person, naming.name) == null -> null
                mine?.hidden == true && same.hidden -> HiddenQuestion(HiddenQuestion.Kind.BOTH)
                mine?.hidden == true -> HiddenQuestion(HiddenQuestion.Kind.JOIN, nameOf(mine), nameOf(same))
                else -> HiddenQuestion(HiddenQuestion.Kind.JOIN, nameOf(same), mine?.let(::nameOf))
            }
        }
        is Naming.Photos -> shown(people, naming, HiddenQuestion.Kind.PHOTOS) { PeopleCorrections.newPerson(people, naming.name, naming.photos) }
        is Naming.Face -> if (isKept(people, naming)) holder(people, naming)?.takeIf { it.hidden }?.let { HiddenQuestion(HiddenQuestion.Kind.SHOW, nameOf(it)) }
        else shown(people, naming, HiddenQuestion.Kind.FACE) { PeopleCorrections.nameFace(people, naming.who, naming.name) }
    }

    /** The face is kept as that of whoever has the name already; one only grouped with theirs is not. */
    fun isKept(people: List<SmartPerson>, naming: Naming.Face): Boolean = holder(people, naming)?.let { naming.who.face.anchor in it.anchors } == true

    /** Who has the name [naming] gives, in any case; null: nobody else. */
    fun holder(people: List<SmartPerson>, naming: Naming, except: SmartPerson? = null): SmartPerson? =
        // Cut as it is when saved, so the one asked about is the one it finds.
        naming.name.trim().take(SmartPeople.MAX_NAME).let { name -> people.firstOrNull { it != except && it.name.isNotBlank() && PeopleCorrections.sameName(it, name) } }

    private fun shown(people: List<SmartPerson>, naming: Naming, kind: HiddenQuestion.Kind, next: () -> List<SmartPerson>?): HiddenQuestion? {
        val who = holder(people, naming)?.takeIf { it.hidden } ?: return null
        return next()?.takeIf { it != people }?.let { HiddenQuestion(kind, nameOf(who)) }
    }

    private fun nameOf(p: SmartPerson): String? = p.name.trim().ifEmpty { null }
}
