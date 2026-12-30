package com.cairnlabs.core.backup.set

import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.io.FileSource

/** How a [BackupSetCopier.copy] run ended. Every `copied` counts pieces put in that run, never the head. */
sealed interface CopyResult {

    /** The destination holds the whole set at [headGeneration]; [skipped] pieces were gone or resized on the phone. */
    data class Done(val copied: Int, val deleted: Int, val skipped: Int, val headGeneration: Long) : CopyResult

    /** `stop` turned true between pieces; [copied] pieces were put first. No head was put after them, nothing was deleted. */
    data class Stopped(val copied: Int) : CopyResult

    /**
     * P12.3c K1: [skipped] pieces were gone on the phone while the bundle was known to be behind the open vault
     * (an edit since the seal replaced them). [copied] pieces were put as extras; no head was put after them and
     * nothing was deleted, so the destination keeps its last whole restore point. The next lock seals a new list.
     */
    data class Held(val copied: Int, val skipped: Int) : CopyResult

    /**
     * P35.16: every piece the phone has is there, [copied] of them put now; [skipped] were gone on the phone. No head was
     * put and nothing was deleted, so this is not a backup yet: the open vault's sync finishes it.
     */
    data class PiecesOnly(val copied: Int, val skipped: Int) : CopyResult

    /** The destination failed with [problem] after [copied] pieces were put. */
    data class Failed(val problem: Problem, val copied: Int) : CopyResult
}

/**
 * Copies a [SealedBundle] to a [BackupDestination] (P10.6). Only ciphertext
 * moves, so no key is needed. [openLocalPiece] opens a piece on the phone by
 * its name (`files/` or `thumbs/`), or returns null if it is gone.
 */
private const val V2_KEYS = "keys"

/** How many pieces a [BackupSetCopier] that only adds pieces puts before it looks again for another phone's `keys`. */
private const val LOOK_EVERY = 10

class BackupSetCopier(private val openLocalPiece: (name: String) -> FileSource?) {

    /**
     * Copies [bundle] to [destination], whose head is at [headGenerationThere]
     * (0 if it has none), in this order:
     *
     * 0. If [headGenerationThere] is above [bundle]'s generation, returns
     *    [CopyResult.Failed] with [Problem.FAILED] before anything is listed,
     *    put or deleted: the destination's head is newer than this bundle,
     *    and the pieces it names must not be deleted as strays.
     * 1. `list()`.
     * 2. If the list has neither `head` nor `head.new`, puts the head first, so
     *    a half-finished first copy already restores what it holds (plan
     *    decision 4).
     * 3. For each of [bundle]'s pieces not in the list, in order: checks [stop]
     *    (true: returns [CopyResult.Stopped]), then opens the local piece. One
     *    that is gone, or whose size is not the bundle's, is skipped; otherwise
     *    it is put. Every local piece opened is closed.
     * 4. Puts the head, unless step 2 did or the destination's head is
     *    already this bundle's generation.
     * 5. Deletes the names from step 1 that match [PIECE_NAME]
     *    (`^[0-9a-f]{32}\.(blob|thumb)$`) and are not in [bundle] (plan
     *    decision 5). Only after the head is there, so nothing the destination's current head names is ever
     *    deleted; `head`, `head.new` and any other name are never deleted.
     *
     * **K1 (P12.3c):** after step 3, if any piece was skipped and [bundleIsBehind] is true (the owner's vault is open
     * and has changed since [bundle] was sealed, so an edit replaced the pieces), steps 4 and 5 are left out and
     * [CopyResult.Held] is returned: the head the destination has, and every piece it names, stay. Asked only then,
     * once. False (a locked vault, a process started since) moves on as before: a piece missing from a list sealed
     * by the vault as it is now is really gone, and holding would stall the backup for good.
     *
     * **[piecesOnly] (P35.16):** for a set that other phones may write too and that has no `keys` yet: steps 2, 4 and
     * 5 are left out, so no list of this phone's is taken for the set's, and it ends as [CopyResult.PiecesOnly]. The
     * listing is read again every [LOOK_EVERY] pieces and at the end; `keys` there by then ends the run as
     * [CopyResult.Held], and a piece another phone put meanwhile is not sent again.
     *
     * [onProgress] counts items, not pieces (P29.4): an item is a `.blob`
     * with the `.thumb` that follows it in [bundle]'s order (§24.5). `total`
     * is the number of items with a piece missing at the destination, `done`
     * the items whose missing pieces have all been handled, skipped ones
     * included. It is called after each piece handled.
     *
     * A [DestinationException] at any step returns [CopyResult.Failed];
     * anything else is thrown.
     *
     * [headGenerationThere] must be read from the destination itself just
     * before this run: the generation of the head a restore would choose
     * there (`head.new` if it verifies, else `head`, §24.6), opened with the
     * owner's keys ([BackupSetV1.readOwnHead]), or 0 if it has none; never a
     * value remembered from an earlier run. A caller without the owner's keys
     * (the background worker) passes 0, which makes step 4 always put the head
     * and gives up step 0's newer-head guard; a remembered value must never be
     * passed. The one value such a caller may pass instead is
     * `bundle.headGeneration`, and only when `destination.holdsHead(bundle.head)`
     * has just returned true: the destination itself showed that its head is
     * byte for byte this bundle's, so step 4 has nothing to put and step 0
     * cannot fire (P10.8 decision 6). Runs for one destination must be
     * serialized, one at a time and never overlapping, so nothing changes
     * the destination between that read and this run's last step.
     */
    /**
     * Each piece's item, numbered in [pieces]' order: a `.blob` starts an item and the `.thumb` after it joins
     * it (§24.5: each item's `.blob` then its `.thumb`). A `.thumb` with no `.blob` before it counts as its own.
     */
    internal fun itemIndexes(pieces: List<Piece>): Map<String, Int> {
        val out = HashMap<String, Int>(pieces.size * 2)
        var item = -1
        var open = false
        for (piece in pieces) {
            if (piece.name.endsWith(".thumb") && open) {
                out[piece.name] = item
                open = false
            } else {
                item++
                out[piece.name] = item
                open = piece.name.endsWith(".blob")
            }
        }
        return out
    }

    fun copy(
        destination: BackupDestination,
        bundle: SealedBundle,
        headGenerationThere: Long,
        stop: () -> Boolean,
        bundleIsBehind: () -> Boolean = { false },
        piecesOnly: Boolean = false,
        /** §26.14: step 5 leaves this one, although [bundle] does not name it ([BackupSetStore.repaired]). */
        leaves: (name: String) -> Boolean = { false },
        /** P36.18: step 2 put the head: from now on every piece that arrives is one the destination's head names. */
        onHeadFirst: () -> Unit = {},
        /** P36.19: a piece that does not go: it is not on the phone, or not as the list has it. Before its [onProgress]. */
        onSkipped: (name: String) -> Unit = {},
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): CopyResult {
        if (headGenerationThere > bundle.headGeneration) return CopyResult.Failed(Problem.FAILED, 0)
        var copied = 0
        try {
            val there = destination.list()
            // P34.4: a v2 set (§26) has a `keys` file and pieces of other phones, which this copier's stray
            // rule (step 5) would delete. A v2 set is synced by SetSync, never copied here.
            if (V2_KEYS in there) return CopyResult.Held(0, 0) // P34.6: the open vault's sync writes a v2 set, not this run

            val headFirst = !piecesOnly && BackupSetV1.HEAD !in there && BackupSetV1.HEAD_NEW !in there
            if (headFirst) {
                destination.putHead(ArraySource(bundle.head))
                onHeadFirst()
            }

            // §27.7: on a set other phones share, each phone puts its own text shards with its `words` record (SetSync).
            val shards = bundle.pieces.subList(bundle.itemPieces.size, bundle.pieces.size).mapTo(HashSet()) { it.name }
            val missing = (if (piecesOnly) bundle.itemPieces else bundle.pieces).filter { it.name !in there }
            // A shard is no item: it counts for nothing in the progress.
            val itemOf = itemIndexes(bundle.itemPieces)
            // Pieces still to handle for each item with one missing.
            val left = HashMap<Int, Int>()
            for (piece in missing) if (piece.name !in shards) left[itemOf.getValue(piece.name)] = (left[itemOf.getValue(piece.name)] ?: 0) + 1
            val totalItems = left.size
            var itemsDone = 0
            var skipped = 0
            var since = 0
            var putByOthers = emptySet<String>()
            for (piece in missing) {
                if (stop()) return CopyResult.Stopped(copied)
                if (piecesOnly && since == LOOK_EVERY) {
                    putByOthers = destination.list()
                    if (V2_KEYS in putByOthers) return CopyResult.Held(copied, skipped)
                    since = 0
                }
                val already = piece.name in putByOthers
                val source = if (already) null else openLocalPiece(piece.name)
                if (source == null) {
                    if (!already) { skipped++; onSkipped(piece.name) }
                } else {
                    source.use {
                        if (it.size != piece.size) {
                            skipped++
                            onSkipped(piece.name)
                        } else {
                            destination.put(piece.name, it)
                            copied++
                            since++
                        }
                    }
                }
                if (piece.name in shards) continue
                val item = itemOf.getValue(piece.name)
                val remaining = left.getValue(item) - 1
                left[item] = remaining
                if (remaining == 0) itemsDone++
                onProgress(itemsDone, totalItems)
            }

            // K1: a list the open vault has moved past names pieces an edit replaced. Moving the head and deleting
            // strays now would drop the version the destination still holds, leaving the item in no version at all.
            if (skipped > 0 && bundleIsBehind()) return CopyResult.Held(copied, skipped)

            if (piecesOnly) {
                return if (since > 0 && V2_KEYS in destination.list()) CopyResult.Held(copied, skipped) else CopyResult.PiecesOnly(copied, skipped)
            }

            if (!headFirst && headGenerationThere != bundle.headGeneration) {
                if (destination.hasBecomeV2()) return CopyResult.Held(copied, skipped)
                destination.putHead(ArraySource(bundle.head))
            }

            val named = bundle.pieces.mapTo(HashSet()) { it.name }
            // P35.14: another phone may have made this a v2 set during the copy; its pieces are no strays.
            if (there.any { PIECE_NAME.matches(it) && it !in named } && V2_KEYS in destination.list()) return CopyResult.Held(copied, skipped)
            var deleted = 0
            for (name in there) {
                if (PIECE_NAME.matches(name) && name !in named && !leaves(name)) {
                    destination.delete(name)
                    deleted++
                }
            }
            return CopyResult.Done(copied, deleted, skipped, bundle.headGeneration)
        } catch (e: DestinationException) {
            return CopyResult.Failed(e.problem, copied)
        }
    }
}
