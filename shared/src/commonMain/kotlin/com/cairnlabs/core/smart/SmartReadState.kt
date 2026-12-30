package com.cairnlabs.core.smart

import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.smartIndexed
import com.cairnlabs.core.format.ObjectId

/**
 * Whether Smart features still need one item's file on this phone, for the storage plan (nothing calls it yet). Over
 * every feature that is on and reads that kind of item, and only for the results still missing:
 *
 * - [READ]: nothing is missing. Also when no feature that is on reads this kind of item, and when the file itself is no
 *   longer here: results already made stay.
 * - [NOT_HERE]: something is missing, and this phone has neither the file nor a smaller copy of it.
 * - [WAITING]: a feature has not looked yet and may still do so. A feature that is on but whose model is not downloaded
 *   counts here: the owner asked for it, and the file is needed once the model comes. So does an item the loop leaves
 *   alone for now (in Recently deleted, or past its timer): it is read once it is restored.
 * - [NO_MODEL]: what is missing waits only for a model that would not load in this unlock.
 * - [UNREADABLE]: every feature still missing tried this file in this unlock and could not read it. A real answer, so
 *   one bad file does not hold its space for ever.
 *
 * A feature that is off is not asked about. Turned on later, it needs the file again. Only the current model's results
 * count: an item that has just an older model's (kept while its file is not here, §27.3) is [NOT_HERE], not [READ].
 *
 * [NO_MODEL] and [UNREADABLE] are known only while this vault stays open ([SmartTried]): keeping them would change what
 * is stored (CLAUDE.md rule 8), so after the next unlock such an item is [WAITING] until it was tried once more.
 */
enum class SmartReadState { READ, WAITING, NO_MODEL, UNREADABLE, NOT_HERE }

/**
 * What the loop tried in this unlock and could not do: the files a model could not read, and the models that would not
 * load. Ids only, in memory only, gone with the loop. Any thread.
 */
class SmartTried {
    private val guard = UseGuard()
    private val unreadable = HashSet<Pair<Long, ObjectId>>()
    private val notLoaded = HashSet<Long>()

    /** The model of [kind] could not read [item]'s file. */
    fun isUnreadable(kind: Long, item: ObjectId): Boolean = guard.exclusive { (kind to item) in unreadable }

    /** The model of [kind] would not load. */
    fun isNotLoaded(kind: Long): Boolean = guard.exclusive { kind in notLoaded }

    internal fun unreadable(kind: Long, item: ObjectId) = guard.exclusive { unreadable += kind to item }

    internal fun notLoaded(kind: Long) = guard.exclusive { notLoaded += kind }

    /** [kind]'s files came again: it may be tried. False when it had not failed. */
    internal fun loadAgain(kind: Long): Boolean = guard.exclusive { notLoaded.remove(kind) }
}

/**
 * [SmartReadState] for each of [ids] that is in this open vault; an id that is not is left out. [models] are the app's,
 * and [tried] is the running loop's ([SmartIndexer.tried]).
 *
 * Meant for many items at once: each feature's list of read items is taken once, and the disk is asked only about items
 * with something missing. The first call after an unlock may decrypt the results' files, so not on the main thread. Takes
 * the vault's change lock for a moment for each feature; throws when the vault is locked.
 */
fun UnlockedVaultV2.smartReadStates(ids: Collection<ObjectId>, models: List<SmartModel>, tried: SmartTried): Map<ObjectId, SmartReadState> {
    val asked = ids.toHashSet()
    val on = models.filter { it.switchedOn(this) }.map { it to smartIndexed(it.kind, it.modelId) }
    val out = HashMap<ObjectId, SmartReadState>()
    for (item in manifest.items) {
        if (item.id !in asked) continue
        val missing = on.filter { (model, read) -> item.id !in read && model.wants(item) }.map { it.first.kind }
        out[item.id] = when {
            missing.isEmpty() -> SmartReadState.READ
            !hasContainer(item.id) -> SmartReadState.NOT_HERE
            missing.any { !tried.isNotLoaded(it) && !tried.isUnreadable(it, item.id) } -> SmartReadState.WAITING
            missing.any { !tried.isUnreadable(it, item.id) } -> SmartReadState.NO_MODEL
            else -> SmartReadState.UNREADABLE
        }
    }
    return out
}
