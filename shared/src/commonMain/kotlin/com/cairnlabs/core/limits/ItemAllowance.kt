package com.cairnlabs.core.limits

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.pro.ProFeature
import com.cairnlabs.core.pro.ProGate
import com.cairnlabs.core.pro.ProStatus
import kotlin.concurrent.Volatile

/** What the free app limits (Phase 11 plan §1.1). Audio recordings, notes and the journal never count. */
enum class LimitKind(val free: Int, private val one: String) {
    PHOTOS(100, "photo"),
    VIDEOS(10, "video"),
    FILES(20, "file");

    val many: String get() = one + "s"

    /** "the free limit is 100 photos" */
    val limitWords: String get() = "the free limit is $free $many"

    companion object {
        /** The limit an item of [mediaType] counts against; null for a kind that is never limited. */
        fun of(mediaType: Long): LimitKind? = when (mediaType) {
            ItemV2.MEDIA_PHOTO -> PHOTOS
            ItemV2.MEDIA_VIDEO -> VIDEOS
            ItemV2.MEDIA_FILE -> FILES
            else -> null
        }
    }
}

/**
 * How many more photos, videos and files may be added to the open area (plan §4). One per open vault, so each area
 * counts only its own items (VAULT_FORMAT §17 W-15) and every add path sees what the others have under way.
 *
 * **Only the user-facing add paths ask** (§4.2). The engine is not gated: restore, repair, the locked inbox's fold-in,
 * Recently deleted's Restore and Replace the original are never refused, and nothing saved is ever held back.
 *
 * A path that starts something that lands later (a shot, a recording, a scan being sealed, an import's item while it
 * is encrypted) [take]s its place, checked and held in one step, so another path cannot take it meanwhile (P11.3a
 * review I1: an add on the main thread and an import on the vault's never make 101). Any thread.
 */
class ItemAllowance(
    private val gate: ProGate,
    /** The open area's items, as the Storage page counts them; empty once locked. */
    private val items: () -> List<ItemV2>,
) {
    /** The limit that last refused an add, until [dismiss]: the Pro sheet opens from it. */
    var refused by mutableStateOf<LimitKind?>(null)
        private set

    /** Replaced whole on each change, so another thread reads a consistent list. */
    @Volatile
    private var held: List<Hold> = emptyList()

    private class Hold(val kind: LimitKind)

    /** Makes a check and its hold one step against every other thread's. */
    private val guard = UseGuard()

    /** No limits here: Pro, or the trial. */
    val unlimited: Boolean get() = gate.allows(ProFeature.UNLIMITED_ITEMS)

    /** How many more of [kind] may be added now; [Int.MAX_VALUE] with Pro, never below 0 (an area may hold more). */
    fun allowance(kind: LimitKind): Int {
        if (unlimited) return Int.MAX_VALUE
        val under = held.count { it.kind == kind }
        return (kind.free - MediaCounts.of(items()).count(kind) - under).coerceAtLeast(0)
    }

    /**
     * §4.2's counters: "92 of 100 photos" for each of [kinds] past 80 % of its limit, of what is saved. Nothing with
     * Pro or during the trial.
     */
    fun nearLimit(kinds: List<LimitKind>): List<String> {
        if (unlimited) return emptyList()
        val counts = MediaCounts.of(items())
        return kinds.mapNotNull { kind ->
            val count = counts.count(kind)
            if (count * 5 > kind.free * 4) "$count of ${kind.free} ${kind.many}" else null
        }
    }

    /** Whether an item of [mediaType] may be added now, with nothing said if not: the imports count their own. */
    fun takes(mediaType: Long): Boolean {
        val kind = LimitKind.of(mediaType) ?: return true
        return allowance(kind) > 0
    }

    /** Before an add the owner asked for: true to go on; else [refused] says which limit. Holds nothing: see [take]. */
    fun check(kind: LimitKind): Boolean {
        if (allowance(kind) > 0) return true
        refused = kind
        return false
    }

    /**
     * Checks and holds one place of [kind] in one step: the release to call when the add has landed or failed (again
     * is harmless), or null if the limit is reached, with [refused] set unless [quietly].
     */
    fun take(kind: LimitKind, quietly: Boolean = false): (() -> Unit)? {
        val release = guard.exclusive { if (allowance(kind) > 0) hold(kind) else null }
        if (release == null && !quietly) refused = kind
        return release
    }

    /**
     * Runs one import of an item: the `allowed` it gives [block] takes a place for the type the bytes say, held until
     * [block] returns, by when the item is in the vault (or is not). Nothing is said if refused: the import counts it.
     */
    fun <R> importing(block: (allowed: (mediaType: Long) -> Boolean) -> R): R {
        var release: (() -> Unit)? = null
        try {
            return block { mediaType ->
                val kind = LimitKind.of(mediaType) ?: return@block true
                release?.invoke()
                release = take(kind, quietly = true)
                release != null
            }
        } finally {
            release?.invoke()
        }
    }

    /** Says that [kind]'s limit left something out, where the screen that asked would not otherwise show it. */
    fun refuse(kind: LimitKind) {
        refused = kind
    }

    fun dismiss() {
        refused = null
    }

    /** One place of [kind] taken by an add under way. Call the result when it has landed or failed; again is harmless. */
    fun reserve(kind: LimitKind): () -> Unit = guard.exclusive { hold(kind) }

    private fun hold(kind: LimitKind): () -> Unit {
        val hold = Hold(kind)
        held = held + hold
        return { guard.exclusive { held = held.filter { it !== hold } } }
    }

    companion object {
        /** No limits at all: tests, and hosts with no store. */
        fun none(): ItemAllowance = ItemAllowance(ProGate { ProStatus.Pro }) { emptyList() }
    }
}
