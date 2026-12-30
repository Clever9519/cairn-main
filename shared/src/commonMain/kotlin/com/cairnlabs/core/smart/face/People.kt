package com.cairnlabs.core.smart.face

import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.FaceAnchor
import com.cairnlabs.core.format.v2.SmartCorrections
import com.cairnlabs.core.format.v2.SmartPeople
import com.cairnlabs.core.format.v2.SmartPerson
import com.cairnlabs.core.smart.text.TextFold

/** One face of the open area as grouping sees it: where it is (§27.2.5's box and number), how sure the finder was, its vector. */
class FaceRef(val itemId: ObjectId, val index: Int, val x: Int, val y: Int, val w: Int, val h: Int, val score: Int, val vector: FloatArray) {
    val anchor: FaceAnchor get() = FaceAnchor(itemId, index)
    val area: Long get() = w.toLong() * h

    /** Not a face but the middle of [itemId]'s picture ([whole]). */
    val isWhole: Boolean get() = index == WHOLE

    companion object {
        private const val WHOLE = -1

        /** Stands in for a face where only a picture is drawn: never grouped, kept or corrected. */
        fun whole(itemId: ObjectId) = FaceRef(itemId, WHOLE, 0, 0, FaceData.BOX_MAX, FaceData.BOX_MAX, 0, FloatArray(0))
    }
}

/**
 * Grouping faces into people (§27.9), worked out on the phone each time and never kept. Faces of [MIN_SCORE] or more go
 * best first (score, then size); each joins the group whose faces it is closest to on average, if that average cosine is
 * at least [SAME_PERSON], else starts a group; then groups that close to each other on average are joined. AuraFace, like
 * other ArcFace models, puts two photos of one person at about 0.5 to 0.8 and two people under 0.3 (test faces
 * 2026-12-25: the same face in eight edits 0.89 to 0.98, six different people −0.08 to 0.28), so 0.45 keeps different
 * people apart and lets a few photos of one person split, which naming both the same joins again.
 */
object FaceGrouping {
    const val SAME_PERSON = 0.45f
    const val MIN_SCORE = 90
    const val MIN_FACES = 2

    /** At most this many faces are grouped, the best ones. */
    const val MAX_FACES = 8_000

    /**
     * At most this many groups take new faces (review fix 2026-12-25): the time grows with faces × groups, so 8,000 faces
     * cost at most 8,000 × 2,000 × 512 multiplications (a few seconds on a phone). A face that joins none of them once
     * there are this many stays a group of one that no later face is compared with; faces go best first, so those are the
     * weakest. The joining pass compares only groups of two or more.
     */
    const val MAX_GROUPS = 2_000

    /** How often, in faces or groups, grouping asks whether it should stop. */
    const val CHECK_EVERY = 64

    /** Every group, singles too, biggest first, each best face first, with nothing to stop it. Worker thread. */
    fun group(faces: List<FaceRef>, maxGroups: Int = MAX_GROUPS): List<List<FaceRef>> = groupUnless(faces, maxGroups) { false }!!

    /**
     * As [group]; null when [cancelled] said so (asked every
     * [CHECK_EVERY] faces or groups), and then nothing made is kept. Faces with a vector that is not [FaceData.DIM]
     * finite numbers are left out. Worker thread: never the main one.
     */
    fun groupUnless(faces: List<FaceRef>, maxGroups: Int = MAX_GROUPS, cancelled: () -> Boolean): List<List<FaceRef>>? {
        val order = faces.filter { it.score >= MIN_SCORE && FaceData.usable(it.vector) }
            .sortedWith(compareByDescending<FaceRef> { it.score }.thenByDescending { it.area }.thenBy { it.itemId.toHex() }.thenBy { it.index })
            .take(MAX_FACES)
        val sums = ArrayList<FloatArray>()
        val members = ArrayList<MutableList<FaceRef>>()
        val alone = ArrayList<FaceRef>()
        try {
            for ((n, f) in order.withIndex()) {
                if (n % CHECK_EVERY == 0 && cancelled()) return null
                var best = -1
                var bestSim = SAME_PERSON
                for (g in sums.indices) {
                    val sim = FaceData.dot(f.vector, sums[g]) / members[g].size
                    // Written so that a NaN never joins.
                    if (sim >= bestSim) { bestSim = sim; best = g }
                }
                if (best >= 0) {
                    val s = sums[best]
                    for (i in s.indices) s[i] += f.vector[i]
                    members[best] += f
                } else if (sums.size < maxGroups) {
                    sums += f.vector.copyOf()
                    members += mutableListOf(f)
                } else {
                    alone += f
                }
            }
            // Join groups of two or more as close as one face must be to join one, biggest first, once.
            val alive = BooleanArray(sums.size) { true }
            val byStart = sums.indices.filter { members[it].size >= MIN_FACES }.sortedByDescending { members[it].size }.toIntArray()
            for (n in byStart.indices) {
                if (n % CHECK_EVERY == 0 && cancelled()) return null
                val i = byStart[n]
                if (!alive[i]) continue
                for (m in n + 1 until byStart.size) {
                    val j = byStart[m]
                    if (!alive[j]) continue
                    val sim = FaceData.dot(sums[i], sums[j]) / (members[i].size.toFloat() * members[j].size)
                    if (!(sim >= SAME_PERSON)) continue
                    for (k in sums[i].indices) sums[i][k] += sums[j][k]
                    members[i] += members[j]
                    alive[j] = false
                }
            }
            if (cancelled()) return null
            return (members.indices.filter { alive[it] }.map { members[it] } + alone.map { mutableListOf(it) }).map { g ->
                g.sortedWith(compareByDescending<FaceRef> { it.score }.thenByDescending { it.area })
            }.sortedByDescending { it.size }
        } finally {
            sums.forEach { it.fill(0f) }
        }
    }
}

/**
 * One person as the People page shows them: their faces (best first, one or more per photo), the [person] the owner
 * named or hid when there is one, else null, and the photos the owner added whole ([also], shown ones only). [likely]:
 * for someone with no face of their own, the only face in a photo of [also]; it is drawn, and says nothing of who it is.
 * [likelyInThumb]: the same in the photo the owner chose to show ([SmartPerson.thumb]), when none of [faces] is in it.
 */
class PersonShown(
    val faces: List<FaceRef>,
    val person: SmartPerson?,
    val also: List<ObjectId> = emptyList(),
    val likely: FaceRef? = null,
    val likelyInThumb: FaceRef? = null,
) {
    val name: String? get() = person?.name?.takeIf { it.isNotBlank() }
    val hidden: Boolean get() = person?.hidden == true
    val photos: Set<ObjectId> by lazy { faces.mapTo(LinkedHashSet()) { it.itemId }.apply { addAll(also) } }
    /** Null for someone who only has photos added whole. */
    val cover: FaceRef? get() = faces.firstOrNull()
    /**
     * What is drawn for them, everywhere: what the owner chose, while it is one of [photos] (their face in it, else its
     * middle; Owner 2026-12-28), else their best face, else [likely], else the first photo added whole.
     */
    val picture: FaceRef? get() = chosen ?: cover ?: likely ?: also.firstOrNull()?.let(FaceRef::whole)

    private val chosen: FaceRef? get() = person?.thumb?.takeIf { it in photos }?.let { t ->
        faces.firstOrNull { it.itemId == t } ?: likelyInThumb?.takeIf { it.itemId == t } ?: FaceRef.whole(t)
    }

    /** With only the photos that are [kept]. */
    fun only(kept: (ObjectId) -> Boolean) =
        PersonShown(faces.filter { kept(it.itemId) }, person, also.filter(kept), likely?.takeIf { kept(it.itemId) }, likelyInThumb?.takeIf { kept(it.itemId) })

    /** The same faces and photos, of [person] as they are kept now. */
    fun keptAs(person: SmartPerson) = PersonShown(faces, person, also, likely, likelyInThumb)
}

/** Names on groups (§27.9): which group is which person, and the people list after a name or a hide. */
object PeopleNames {
    /**
     * Each person to show for [groups] and the owner's [people]: a group holding a person's face takes that person (the
     * one with most faces in it when several do), and every group a person takes is one person. A named or hidden
     * person also keeps a face of theirs that is in no group of two. A group of one with no person is not shown.
     * Named first, then by how many faces.
     *
     * The owner's word beats the grouping (Owner 2026-12-26): an anchored face is its own person's, whatever group it is
     * in, and also when it is in none ([ungrouped]: weak faces that grouping leaves out); a face the owner took out of a
     * person is never theirs. What a group's person does not take is grouped again by itself. A photo added whole
     * ([SmartPerson.also]) is the person's. Only photos that [isShown] count, the groups' faces too, which may be from
     * before a photo was deleted.
     */
    fun resolve(
        groups: List<List<FaceRef>>,
        people: List<SmartPerson>,
        ungrouped: List<FaceRef> = emptyList(),
        facesOf: (Set<ObjectId>) -> List<FaceRef> = { emptyList() },
        isShown: (ObjectId) -> Boolean = { true },
    ): List<PersonShown> {
        val owner = HashMap<FaceAnchor, Int>()
        people.forEachIndexed { i, p -> p.anchors.forEach { a -> owner.getOrPut(a) { i } } }
        val not = people.map { it.notFaces.toHashSet() }
        val taken = HashMap<Int, MutableList<FaceRef>>()
        val loose = ArrayList<List<FaceRef>>()
        val left = ArrayDeque(groups.map { g -> g.filter { isShown(it.itemId) } })
        while (left.isNotEmpty()) {
            val g = left.removeFirst()
            val who = personOf(g, owner, not)
            if (who == null) {
                if (g.size >= FaceGrouping.MIN_FACES) loose += g
                continue
            }
            // At least the face that voted is taken, so this ends.
            val (theirs, rest) = g.partition { f -> owner[f.anchor]?.let { it == who } ?: (f.anchor !in not[who]) }
            taken.getOrPut(who) { ArrayList() } += theirs
            if (rest.isNotEmpty()) left += apart(rest)
        }
        for (f in ungrouped) if (isShown(f.itemId)) owner[f.anchor]?.let { taken.getOrPut(it) { ArrayList() } += f }
        // The photo added whole that the owner chose to show, with no face known to be theirs.
        fun wholeThumb(i: Int): ObjectId? = people[i].thumb?.takeIf { t -> t in people[i].also && isShown(t) && taken[i].orEmpty().none { it.itemId == t } }
        // Asked once for all of them: it looks through every face there is.
        val asked = people.indices.filter { taken[it].isNullOrEmpty() }.flatMapTo(HashSet()) { people[it].also.filter(isShown) }
        people.indices.mapNotNullTo(asked, ::wholeThumb)
        val inPhotos = if (asked.isEmpty()) emptyMap() else facesOf(asked).groupBy { it.itemId }
        // Someone's by grouping alone counts too: a hidden person must not come back as another one's picture.
        val someones = if (inPhotos.isEmpty()) emptySet() else taken.values.flatMapTo(HashSet()) { l -> l.map { it.anchor } }
        fun likely(i: Int, photos: List<ObjectId>): FaceRef? = photos.firstNotNullOfOrNull { photo ->
            inPhotos[photo]?.singleOrNull()?.takeIf { f -> (owner[f.anchor] ?: i) == i && f.anchor !in not[i] && f.anchor !in someones }
        }
        val shown = people.indices.mapNotNull { i ->
            val faces = taken[i].orEmpty()
            val also = people[i].also.filter(isShown)
            if (faces.isEmpty() && also.isEmpty()) null
            else PersonShown(
                faces.sortedWith(compareByDescending<FaceRef> { it.score }.thenByDescending { it.area }), people[i], also,
                likely = if (faces.isEmpty()) likely(i, also) else null,
                likelyInThumb = wholeThumb(i)?.let { likely(i, listOf(it)) },
            )
        } + loose.map { PersonShown(it, null) }
        return shown.sortedWith(compareBy<PersonShown> { it.name == null }.thenByDescending { it.photos.size })
    }

    /**
     * The person most of [g]'s anchored faces are of, the first of [owner]'s list when even; null when there is none. A face
     * the owner took out of one person and gave to another says nothing about the rest of the group while the first has
     * faces in it.
     */
    private fun personOf(g: List<FaceRef>, owner: Map<FaceAnchor, Int>, not: List<Set<FaceAnchor>>): Int? {
        val votes = g.mapNotNull { f -> owner[f.anchor]?.let { f.anchor to it } }
        val here = votes.mapTo(HashSet()) { it.second }
        val counts = votes.filter { (a, _) -> here.none { a in not[it] } }.ifEmpty { votes }.groupingBy { it.second }.eachCount()
        return counts.entries.sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenBy { it.key }).firstOrNull()?.key
    }

    /** [faces], grouped by themselves; one that grouping leaves out is a group of one. */
    private fun apart(faces: List<FaceRef>): List<List<FaceRef>> {
        if (faces.size == 1) return listOf(faces)
        val made = FaceGrouping.group(faces)
        val inOne = made.flatMapTo(HashSet()) { it }
        return made + faces.filter { it !in inOne }.map { listOf(it) }
    }

    /** Each face of one photo ([faces]) and whom of [shown] it is shown as, in the data's order. */
    fun facesIn(faces: List<FaceRef>, shown: List<PersonShown>): List<FaceInPhoto> =
        faces.sortedBy { it.index }.map { f -> FaceInPhoto(f, shown.firstOrNull { p -> p.faces.any { it.anchor == f.anchor } }) }

    /** The best faces of [shown], a group nobody named, as anchors, at most [SmartPeople.MAX_ANCHORS]. */
    private fun anchorsOf(shown: PersonShown): List<FaceAnchor> = shown.faces.map { it.anchor }.distinct().take(SmartPeople.MAX_ANCHORS)

    /**
     * Whether [shown], a group nobody had named when its page was made, has become someone's since: one of [people], but not
     * [except], holds one of its faces. Then it is theirs whole, and is neither named nor hidden from that page.
     */
    internal fun isTaken(people: List<SmartPerson>, shown: PersonShown, except: SmartPerson? = null): Boolean {
        val faces = shown.faces.mapTo(HashSet()) { it.anchor }
        return people.any { p -> p != except && p.anchors.any { it in faces } }
    }

    /**
     * [people] after [shown] is named [name] (trimmed, at most 40 characters): a rename of their person, a new person, or,
     * when another person already has that name in any case, both joined under it, with what the owner corrected in either
     * (Owner 2026-12-26) and the photo chosen to show for the one who had the name, else the other's. The faces named are no longer among those taken out of that person.
     *
     * [shown] may be from before the last correction, so it says only who is meant (Owner 2026-12-28): a rename changes the
     * name and nothing else of the person as they are in [people], and a join takes their faces from there. Null when the
     * name is empty, a new person would pass [SmartPeople.MAX], a join more corrections than are kept, or [isTaken].
     */
    fun withName(people: List<SmartPerson>, shown: PersonShown, name: String): List<SmartPerson>? {
        val clean = name.trim().take(SmartPeople.MAX_NAME)
        if (clean.isEmpty()) return null
        val mine = PeopleCorrections.find(people, shown.person)
        val same = people.firstOrNull { it != mine && it.name.isNotBlank() && it.name.trim().equals(clean, ignoreCase = true) }
        if (mine == null && isTaken(people, shown, except = same)) return null
        if (same != null) {
            // Joined: half of the anchors from this group, the rest from the person who had the name.
            // The person who goes keeps their own anchors first, so another phone that still has them never brings them
            // back as someone new (§27.9).
            val fromHere = (mine?.anchors ?: anchorsOf(shown)).take(SmartPeople.MAX_ANCHORS / 2)
            val added = (same.also + mine?.also.orEmpty()).distinct()
            val (anchors, also) = PeopleCorrections.fit(fromHere + same.anchors, own = mine?.anchors.orEmpty() + same.anchors, also = added)
            // Not what was taken out of them, or given to someone else, since the page was made.
            val gone = people.filter { it != mine && it != same }.flatMapTo(mine?.notFaces.orEmpty().toHashSet()) { it.anchors }
            val theirs = shown.faces.map { it.anchor }.filterTo(HashSet()) { it !in gone } + anchors
            val not = (same.notFaces + mine?.notFaces.orEmpty()).distinct().filter { it !in theirs }
            if (added.size > SmartCorrections.MAX || not.size > SmartCorrections.MAX) return null
            val joined = same.copy(name = clean, hidden = same.hidden && (mine?.hidden ?: false), anchors = anchors, notFaces = not, also = also, thumb = same.thumb ?: mine?.thumb)
            return people.filter { it != mine }.map { if (it == same) joined else it }
        }
        if (mine != null) return people.map { if (it == mine) mine.copy(name = clean) else it }
        if (people.size >= SmartPeople.MAX) return null
        return people + SmartPerson(clean, anchorsOf(shown))
    }

    /** [people] after [shown] is hidden, or shown again ([hidden] false; a person with no name then goes): nothing else of them changes, as [withName]. Null when full, or [isTaken]. */
    fun withHidden(people: List<SmartPerson>, shown: PersonShown, hidden: Boolean): List<SmartPerson>? {
        val mine = PeopleCorrections.find(people, shown.person)
        if (mine != null) {
            if (!hidden && mine.name.isBlank()) return people.filter { it != mine }
            return people.map { if (it == mine) mine.copy(hidden = hidden) else it }
        }
        if (!hidden) return people
        if (isTaken(people, shown)) return null
        if (people.size >= SmartPeople.MAX) return null
        return people + SmartPerson("", anchorsOf(shown), hidden = true)
    }
}

/**
 * §27.9 at a sync: which of other phones' people this phone takes (review fix 2026-12-25). Other phones' people come only
 * where they cannot undo a decision made here: a removed, renamed or joined person must not come back.
 */
object PeopleFromOthers {
    /** Two boxes this much alike (intersection over union) are one face. */
    const val SAME_FACE = 0.5f

    /** Intersection over union of two §27.2.5 boxes, each x, y, w, h; 0 for empty boxes. */
    fun iou(a: IntArray, b: IntArray): Float {
        val ix = minOf(a[0] + a[2], b[0] + b[2]) - maxOf(a[0], b[0])
        val iy = minOf(a[1] + a[3], b[1] + b[3]) - maxOf(a[1], b[1])
        if (ix <= 0 || iy <= 0) return 0f
        val inter = ix.toLong() * iy
        val union = a[2].toLong() * a[3] + b[2].toLong() * b[3] - inter
        return if (union <= 0) 0f else (inter.toDouble() / union).toFloat()
    }

    /**
     * The people of [others] to add to [mine]: each named, its name new here (in any case), with its anchors on [here]'s
     * items. While this phone has no people (a join, a restore, faces just turned on) they come as they are; an anchor
     * this phone's faces cannot hold ([boxes] reads them, null for an item not read here) is dropped. Once this phone
     * has people, a person comes only when its every anchor lands on a face this phone has read and no person here holds
     * one of its faces: the same place, or a box that overlaps it by [SAME_FACE] or more in this phone's face data (so a
     * face that moved place still counts). An anchor on a photo not read here is dropped, and a person left with none is
     * not added. A person who already holds a face here, under another name, is someone this phone knows: renamed,
     * joined or hidden here, so they never come back.
     *
     * What was corrected or chosen by hand (`not_faces`, `also`, `thumb`) comes only with the first rule, as names do then; after that each
     * phone keeps its own corrections (docs/SMART_CORRECTIONS_SPEC.md, "Two phones").
     */
    fun take(
        mine: List<SmartPerson>,
        others: List<SmartPerson>,
        here: Set<ObjectId>,
        boxes: (ObjectId) -> List<IntArray>?,
    ): List<SmartPerson> {
        val names = mine.filter { it.name.isNotBlank() }.mapTo(HashSet()) { it.name.trim().lowercase() }
        val held = mine.flatMapTo(ArrayList()) { it.anchors }
        val first = mine.isEmpty()
        fun box(a: FaceAnchor): IntArray? = boxes(a.itemId)?.getOrNull(a.face)
        fun isHeld(a: FaceAnchor): Boolean {
            val b = box(a)
            return held.any { h -> h.itemId == a.itemId && (h.face == a.face || (b != null && box(h)?.let { iou(it, b) >= SAME_FACE } == true)) }
        }
        val added = ArrayList<SmartPerson>()
        for (p in others) {
            val name = p.name.trim()
            if (name.isEmpty() || name.lowercase() in names) continue
            val onHere = p.anchors.filter { it.itemId in here }.distinct()
            val also = if (first) p.also.filter { it in here } else emptyList()
            if (onHere.isEmpty() && also.isEmpty()) continue
            fun canBe(a: FaceAnchor) = boxes(a.itemId).let { it == null || a.face < it.size }
            val anchors = if (first) {
                // Not read here yet: the faces will come from the phone that named them.
                onHere.filter { a -> canBe(a) && !isHeld(a) }
            } else {
                if (onHere.any(::isHeld)) continue
                onHere.filter { box(it) != null }
            }
            if (anchors.isEmpty() && also.isEmpty()) continue
            names += name.lowercase()
            held += anchors
            val not = if (first) p.notFaces.filter { it.itemId in here && canBe(it) } else emptyList()
            added += p.copy(name = name, anchors = anchors.take(SmartPeople.MAX_ANCHORS), notFaces = not, also = also, thumb = p.thumb?.takeIf { first && it in here })
        }
        return added
    }
}

/**
 * The faces of the open area, held for the People page and search by name: decoded from the face shards after an unlock
 * and each commit, grouped when asked, wiped at the lock. Any thread.
 *
 * Grouping (review fix 2026-12-25) takes a copy of the list under the guard and works outside it, so a load or the
 * lock's [wipe] never waits for it: [wipe] zero-fills every vector, the running grouping's too (they are the same
 * arrays), and tells it to stop, which it sees within [FaceGrouping.CHECK_EVERY] faces; what it made is then dropped.
 * [grouper] is [FaceGrouping.groupUnless]; tests give their own.
 */
class FaceIndex(
    private val grouper: (List<FaceRef>, () -> Boolean) -> List<List<FaceRef>>? = { faces, cancelled -> FaceGrouping.groupUnless(faces, cancelled = cancelled) },
) {
    private val guard = UseGuard()
    private var faces: List<FaceRef> = emptyList()
    private var groups: List<List<FaceRef>>? = null
    /** The faces a grouping is working on now, kept from zero-filling by a load until it ends. */
    private var busy: List<FaceRef>? = null
    private var version = 0L
    private var groupedVersion = -1L

    /** Raised by every [wipe]: a grouping that began before it stops and keeps nothing. */
    @kotlin.concurrent.Volatile
    private var wipes = 0L

    /**
     * Replaces every face with what [entries] (item id to a shard's `data`) hold. Leaves [entries] to the caller. The same
     * faces again, as after another feature's results were saved, change nothing, so they are not grouped again.
     */
    fun load(entries: Map<ObjectId, ByteArray>) {
        val next = ArrayList<FaceRef>()
        for ((id, data) in entries) {
            FaceData.decode(data).forEachIndexed { i, f -> next += FaceRef(id, i, f.x, f.y, f.w, f.h, f.score, f.vector) }
        }
        guard.exclusive {
            if (same(faces, next)) {
                next.forEach { it.vector.fill(0f) }
                return@exclusive
            }
            val old = faces
            faces = next
            version++
            release(old)
        }
    }

    private fun same(a: List<FaceRef>, b: List<FaceRef>): Boolean {
        if (a.size != b.size) return false
        val held = a.associateBy { it.anchor }
        return b.all { f ->
            held[f.anchor]?.let { it.x == f.x && it.y == f.y && it.w == f.w && it.h == f.h && it.score == f.score && it.vector.contentEquals(f.vector) } == true
        }
    }

    /** Zero-fills each of [candidates] that no list here still holds. Inside the guard. */
    private fun release(candidates: Collection<FaceRef>) {
        if (candidates.isEmpty()) return
        val held = HashSet<FaceRef>(faces)
        groups?.forEach { held.addAll(it) }
        busy?.let { held.addAll(it) }
        for (f in candidates) if (f !in held) f.vector.fill(0f)
    }

    val count: Int get() = guard.exclusive { faces.size }

    /**
     * Each person to show for [people]. The faces are grouped again when none were grouped yet (or there were none to
     * group, and there are now), or when they changed and [fresh] is true (the People page opening, reading ending); otherwise the last groups are used. Worker thread, never
     * the main one; the guard is held only to take the list and to keep the result. Empty once wiped meanwhile. [isShown]:
     * whether a photo may be shown now (§27.3).
     */
    fun people(people: List<SmartPerson>, fresh: Boolean, isShown: (ObjectId) -> Boolean = { true }): List<PersonShown> {
        val start = wipes
        var snapshot: List<FaceRef>? = null
        var since = 0L
        var waiting = false
        val last = guard.exclusive {
            val g = groups
            waiting = g == null && busy != null
            // One grouping at a time; a second asker gets the last groups.
            if (busy != null || (g != null && (version == groupedVersion || (!fresh && g.isNotEmpty())))) return@exclusive g ?: emptyList()
            snapshot = faces
            since = version
            busy = faces
            null
        }
        // Nothing grouped yet, while the first grouping runs: nobody, rather than half of someone.
        if (last != null) return if (waiting) emptyList() else resolve(last, people, isShown)
        val list = snapshot ?: return emptyList()
        val made = runCatching { grouper(list) { wipes != start } }.getOrNull()
        val kept = guard.exclusive {
            busy = null
            if (made == null || wipes != start) {
                release(list)
                return@exclusive null
            }
            val old = groups
            groups = made
            groupedVersion = since
            old?.let { release(it.flatten()) }
            release(list)
            made
        } ?: return emptyList()
        return if (wipes != start) emptyList() else resolve(kept, people, isShown)
    }

    /** The people of [grouped], with the anchored faces that grouping left out. */
    private fun resolve(grouped: List<List<FaceRef>>, people: List<SmartPerson>, isShown: (ObjectId) -> Boolean): List<PersonShown> {
        val anchored = people.flatMapTo(HashSet()) { it.anchors }
        val weak = if (anchored.isEmpty()) emptyList() else {
            val inGroups = HashSet<FaceAnchor>()
            for (g in grouped) for (f in g) inGroups += f.anchor
            guard.exclusive { faces.filter { it.anchor in anchored && it.anchor !in inGroups } }
        }
        return PeopleNames.resolve(grouped, people, weak, facesOf = { photos -> guard.exclusive { faces.filter { it.itemId in photos } } }, isShown = isShown)
    }

    /** Every face found in [photo], the weak ones too. */
    fun facesOf(photo: ObjectId): List<FaceRef> = guard.exclusive { faces.filter { it.itemId == photo } }

    /** Every vector zero-filled and let go of, a running grouping's too. Never waits for a grouping. */
    fun wipe() {
        wipes++
        guard.exclusive {
            faces.forEach { it.vector.fill(0f) }
            groups?.forEach { list -> list.forEach { it.vector.fill(0f) } }
            busy?.forEach { it.vector.fill(0f) }
            faces = emptyList()
            groups = null
            busy = null
            groupedVersion = -1L
        }
    }
}

/**
 * The names of the people in the open area's photos, folded ([TextFold]) and held in byte arrays for search: a person's
 * name finds their photos. Hidden people are left out. Filled when the people are worked out; [wipe] at the lock. Any thread.
 */
class PeopleWords : com.cairnlabs.core.find.PeopleFoundWords {
    private val guard = UseGuard()
    private var names: Map<ObjectId, List<ByteArray>> = emptyMap()

    fun load(shown: List<PersonShown>) {
        val next = HashMap<ObjectId, MutableList<ByteArray>>()
        for (p in shown) {
            val name = p.name ?: continue
            if (p.hidden) continue
            val raw = name.encodeToByteArray()
            val folded = TextFold.fold(raw)
            VaultCrypto.wipe(raw)
            for (id in p.photos) next.getOrPut(id) { ArrayList() } += folded
        }
        val old = guard.exclusive { names.also { names = next } }
        old.values.flatten().toSet().forEach(VaultCrypto::wipe)
    }

    override fun has(item: ObjectId, foldedWord: ByteArray): Boolean = guard.exclusive {
        names[item]?.any { TextFold.contains(it, foldedWord) } == true
    }

    override val isEmpty: Boolean get() = guard.exclusive { names.isEmpty() }

    fun wipe() = load(emptyList())
}
