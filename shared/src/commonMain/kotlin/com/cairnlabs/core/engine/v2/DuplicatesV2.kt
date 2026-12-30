package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.engine.ItemNotFoundException
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2

/** What [moveExtrasTo] changed besides the dates of the extras, for [undoMoveExtras]. Memory only. */
class ExtrasMoved internal constructor(
    /** The kept copy and what linked to an extra: (as it was, as it became). */
    internal val changed: List<Pair<ItemV2, ItemV2>>,
    /** The timers the move ended, by extra. */
    internal val timers: Map<ObjectId, Long>,
    /** The extras that went to Recently deleted. */
    val extras: List<ObjectId>,
)

/**
 * "Move extra copies" (P16.6) for one group, in **one** index commit: [extras], copies of [keepId] byte for byte, go to Recently deleted, and what
 * the owner set on them goes to the kept copy. **It keeps a timer only if every copy had one**, and then the latest: the owner wanted the photo to
 * stay when one copy had none. It is starred if any was, its note gets theirs, and links to and from an extra become its own. A copy already in
 * Recently deleted has no say. Null, with nothing changed, when the kept copy itself is not among the shown items any more. No format change.
 */
internal fun UnlockedVaultV2.moveExtrasTo(keepId: ObjectId, extras: Collection<ObjectId>, now: Long): ExtrasMoved? = change {
    require(now > 0L) { "a date of 0 means not deleted" }
    val kept = manifest.items.firstOrNull { it.id == keepId && it.deletedAt == 0L } ?: return@change null
    val wanted = extras.toSet() - keepId
    val gone = manifest.items.filter { it.id in wanted && it.deletedAt == 0L }
    if (gone.isEmpty()) return@change null
    val goneIds = gone.mapTo(HashSet()) { it.id }
    val all = listOf(kept) + gone
    fun moved(links: List<ObjectId>) = links.map { if (it in goneIds) keepId else it }.distinct()
    val next = manifest.items.map { item ->
        when {
            item.id == keepId -> item.copy(
                deleteAfter = if (all.all { it.hasTimer }) all.maxOf { it.deleteAfter } else 0L,
                favourite = all.any { it.favourite },
                caption = all.map { it.caption }.filter { it.isNotBlank() }.distinctBy { it.trim() }.joinToString("\n\n"),
                linkedIds = moved(all.flatMap { it.linkedIds }) - keepId,
            )
            item.id in goneIds -> item.copy(deletedAt = now, deleteAfter = 0L)
            item.linkedIds.any { it in goneIds } -> item.copy(linkedIds = moved(item.linkedIds))
            else -> item
        }
    }
    val before = manifest.items
    commitIndex(manifest.copy(generation = manifest.generation + 1, items = next))
    ExtrasMoved(
        changed = before.zip(next).filter { (old, new) -> old !== new && old.id !in goneIds },
        timers = gone.filter { it.hasTimer }.associate { it.id to it.deleteAfter },
        extras = gone.map { it.id },
    )
}

/**
 * The Undo of [moveExtrasTo], for all of [moves] in one commit: the extras come back with their timers, and what the kept copies and the links took
 * over goes again, field by field, unless it was changed since. A timer whose time has passed is not put back (as [UnlockedVaultV2.undoDelete]).
 */
internal fun UnlockedVaultV2.undoMoveExtras(moves: List<ExtrasMoved>, now: Long): Unit = change {
    val timers = moves.flatMap { it.timers.entries }.associate { it.key to it.value }
    val extras = moves.flatMapTo(HashSet()) { it.extras }
    if (!manifest.items.mapTo(HashSet()) { it.id }.containsAll(extras)) throw ItemNotFoundException()
    // Newest first: something that linked to extras of two groups changed twice.
    val changed = moves.asReversed().flatMap { it.changed }.groupBy { (old, _) -> old.id }
    val next = manifest.items.map { item ->
        if (item.id in extras) {
            item.copy(deletedAt = 0L, deleteAfter = timers[item.id]?.takeIf { it > now } ?: item.deleteAfter)
        } else {
            changed[item.id].orEmpty().fold(item) { it, (old, new) ->
                it.copy(
                    deleteAfter = if (it.deleteAfter == new.deleteAfter) old.deleteAfter.takeIf { time -> time > now } ?: 0L else it.deleteAfter,
                    favourite = if (it.favourite == new.favourite) old.favourite else it.favourite,
                    caption = if (it.caption == new.caption) old.caption else it.caption,
                    linkedIds = if (it.linkedIds == new.linkedIds) old.linkedIds else it.linkedIds,
                )
            }
        }
    }
    commitIndex(manifest.copy(generation = manifest.generation + 1, items = next))
}
