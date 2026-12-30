package com.cairnlabs.core.scan

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.audio.AudioDays
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.files.displayName
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.limits.ItemAllowance
import com.cairnlabs.core.limits.LimitKind
import kotlin.concurrent.Volatile

/**
 * The two sheets a scan's menu in Files opens (P34.4, spec S9 and S10): "Combine with another scan" and "Move pages to
 * a new PDF". The work is [ScanPdfTools]'; this holds what the sheets show and says how it ended, in the spec's words.
 *
 * - Only a PDF made by the scanner offers them ([offersCombine], [offersSplit]); one our writer did not make (before
 *   P32.1) says [TOO_OLD] instead of opening a sheet.
 * - Combine lists the open vault's other scans, newest first; a row is off when the two would pass 120 pages or
 *   90 MB, or when the other scan is too old. It holds no place of the free limit: two files go, one comes.
 * - Split takes one place of the free limit ([ItemAllowance.take], its own sheet if refused): one file goes, two come.
 * - [end] (the sheet is closed, the vault locks, the Files tab goes) closes everything at once; work under way stores
 *   nothing more and its result is not shown.
 *
 * Public calls on the main thread; the reads and the work run on [worker], the vault's own thread.
 */
class ScanToolsModel(
    private val vault: UnlockedVaultV2,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    private val now: () -> Long,
    private val zoneOffsetMs: (Long) -> Int = { 0 },
    private val allowance: ItemAllowance? = null,
    /** A combine or split worked: the new PDFs, for Files to show. Main thread. */
    private val onChanged: (List<ItemV2>) -> Unit = {},
) {
    enum class RowState { READY, TOO_MANY, TOO_LARGE, TOO_OLD }

    /** One other scan in the combine sheet: its [name], its [detail] line, and whether it can be picked. */
    class CombineRow(val item: ItemV2, val name: String, val detail: String, val state: RowState) {
        val enabled: Boolean get() = state == RowState.READY
    }

    /** The combine sheet for [item] ([pages] pages): the other scans, newest first; empty for [EMPTY]. */
    class CombineSheet(val item: ItemV2, val pages: Int, val rows: List<CombineRow>)

    /** The split sheet for [item], which has [pages] pages. */
    class SplitSheet(val item: ItemV2, val pages: Int)

    var combine by mutableStateOf<CombineSheet?>(null)
        private set

    var split by mutableStateOf<SplitSheet?>(null)
        private set

    /** The pages picked to move in the split sheet, from 0. */
    var picked by mutableStateOf<Set<Int>>(emptySet())
        private set

    /** A scan being checked before its sheet opens. */
    var checking by mutableStateOf<ItemV2?>(null)
        private set

    /** "Combining…" or "Moving the pages…" while the work runs; null otherwise. */
    var working by mutableStateOf<String?>(null)
        private set

    /** How the last one ended, said once (a toast). */
    var notice by mutableStateOf<String?>(null)
        private set

    /** Raised by [end] and by each new sheet, so late results from before are dropped. */
    private var generation = 0

    @Volatile
    private var ended = false

    private val busy: Boolean get() = checking != null || working != null

    /** Whether an item is only in a backup: its pages cannot be read here, so neither tool offers it. Set by the app. */
    @Volatile
    var isAway: (ItemV2) -> Boolean = { false }

    fun offersCombine(item: ItemV2): Boolean = ScanPdfTools.isScan(item) && !isAway(item)

    /** A one-page scan has nothing to move (spec S10). */
    fun offersSplit(item: ItemV2): Boolean = offersCombine(item) && item.pageCount >= 2

    // ---- Combine ---------------------------------------------------------------------

    fun openCombine(item: ItemV2) {
        if (busy || ended || !offersCombine(item)) return
        val mine = ++generation
        checking = item
        worker {
            val pages = if (vault.isLocked) null else ScanPdfTools.pageCount(vault, item)
            val rows = if (pages == null) emptyList() else rows(item, pages)
            main {
                if (mine != generation || ended) return@main
                checking = null
                if (pages == null) {
                    if (!vault.isLocked) notice = TOO_OLD
                } else {
                    combine = CombineSheet(item, pages, rows)
                }
            }
        }
    }

    /** The other scans, newest first, each checked. Vault worker. */
    private fun rows(item: ItemV2, pages: Int): List<CombineRow> {
        val stamp = now()
        return vault.items
            .filter { it.id != item.id && offersCombine(it) }
            .sortedByDescending { it.addedAt }
            .map { other ->
                val theirs = ScanPdfTools.pageCount(vault, other)
                val state = when {
                    theirs == null -> RowState.TOO_OLD
                    pages + theirs > ScanPdfTools.MAX_PAGES -> RowState.TOO_MANY
                    item.plaintextSize + other.plaintextSize > ScanPdfTools.MAX_BYTES -> RowState.TOO_LARGE
                    else -> RowState.READY
                }
                val detail = when (state) {
                    RowState.READY -> "${pagesLabel(theirs ?: 0)} · ${AudioDays.dayLabel(other.addedAt, stamp, zoneOffsetMs)}"
                    RowState.TOO_MANY -> TOO_MANY_DETAIL
                    RowState.TOO_LARGE -> TOO_LARGE_DETAIL
                    RowState.TOO_OLD -> TOO_OLD_DETAIL
                }
                CombineRow(other, title(other), detail, state)
            }
    }

    /** A row of the combine sheet was tapped: its pages go after this scan's. */
    fun combineWith(row: CombineRow) {
        val sheet = combine ?: return
        if (busy || ended || !row.enabled || sheet.rows.none { it.item.id == row.item.id }) return
        val mine = generation
        working = COMBINING
        val stamp = now()
        worker {
            val result = ScanPdfTools.combine(vault, sheet.item, row.item, stamp) { ended || mine != generation }
            main {
                if (mine != generation || ended) return@main
                working = null
                combine = null
                notice = when (result.outcome) {
                    ScanPdfTools.Outcome.DONE -> combined(title(row.item))
                    ScanPdfTools.Outcome.STOPPED -> null
                    else -> COMBINE_FAILED
                }
                if (result.outcome == ScanPdfTools.Outcome.DONE) onChanged(result.made)
            }
        }
    }

    // ---- Split -----------------------------------------------------------------------

    fun openSplit(item: ItemV2) {
        if (busy || ended || !offersSplit(item)) return
        val mine = ++generation
        checking = item
        worker {
            val pages = if (vault.isLocked) null else ScanPdfTools.pageCount(vault, item)
            main {
                if (mine != generation || ended) return@main
                checking = null
                when {
                    pages == null -> if (!vault.isLocked) notice = TOO_OLD
                    pages >= 2 -> {
                        picked = emptySet()
                        split = SplitSheet(item, pages)
                    }
                }
            }
        }
    }

    /** A page picture was tapped: picked or not. */
    fun toggle(page: Int) {
        val sheet = split ?: return
        if (working != null || page !in 0 until sheet.pages) return
        picked = if (page in picked) picked - page else picked + page
    }

    /** "Second half": the pages after the middle (the middle page of an odd count stays). */
    fun secondHalf() {
        val sheet = split ?: return
        if (working != null) return
        picked = ((sheet.pages + 1) / 2 until sheet.pages).toSet()
    }

    /** "Clear", shown while any page is picked. */
    fun clearPicked() {
        if (working != null) return
        picked = emptySet()
    }

    /** The sheet's button: what it says, and [canMove] whether it works. */
    val moveLabel: String
        get() {
            val total = split?.pages ?: 0
            val count = picked.size
            return when {
                count == 0 -> "Pick pages to move"
                count >= total -> "Leave at least one page"
                count == 1 -> "Move 1 page"
                else -> "Move $count pages"
            }
        }

    val canMove: Boolean get() = split.let { it != null && picked.size in 1 until it.pages } && !busy

    fun move() {
        val sheet = split ?: return
        if (!canMove || ended) return
        // Two files come for one: one more place of the free limit, held until the work ends.
        val hold = if (allowance == null) null else allowance.take(LimitKind.FILES) ?: return
        val pages = picked
        val mine = generation
        working = MOVING
        val stamp = now()
        val newName = title(sheet.item.originalName.let(ScanPdfTools::movedName))
        worker {
            val result = ScanPdfTools.split(vault, sheet.item, pages, stamp) { ended || mine != generation }
            main {
                hold?.invoke()
                if (mine != generation || ended) return@main
                working = null
                split = null
                picked = emptySet()
                notice = when (result.outcome) {
                    ScanPdfTools.Outcome.DONE -> movedTo(pages.size, newName)
                    ScanPdfTools.Outcome.STOPPED -> null
                    else -> SPLIT_FAILED
                }
                if (result.outcome == ScanPdfTools.Outcome.DONE) onChanged(result.made)
            }
        }
    }

    // ---- Closing ---------------------------------------------------------------------

    /** Back or a tap outside: the open sheet closes, unless its work is under way (that ends on its own). */
    fun closeSheet() {
        if (working != null) return
        generation++
        checking = null
        combine = null
        split = null
        picked = emptySet()
    }

    fun dismissNotice() {
        notice = null
    }

    /** The vault locks or the Files tab goes: everything closes at once, and work under way stores nothing more. */
    fun end() {
        ended = true
        generation++
        checking = null
        working = null
        combine = null
        split = null
        picked = emptySet()
        notice = null
    }

    private fun title(item: ItemV2): String = title(item.originalName)

    private fun title(name: String): String {
        val shown = displayName(name)
        return if (shown.endsWith(".pdf", ignoreCase = true)) shown.dropLast(4) else shown
    }

    companion object {
        const val TOO_OLD = "This scan was made by an older version of Cairn and can't be changed."
        const val EMPTY = "There's no other scan to combine with."
        const val COMBINING = "Combining…"
        const val MOVING = "Moving the pages…"
        const val COMBINE_FAILED = "They couldn't be combined. Both are unchanged."
        const val SPLIT_FAILED = "The pages couldn't be moved. Nothing changed."
        const val TOO_MANY_DETAIL = "Too many pages together (most is ${ScanPdfTools.MAX_PAGES})"
        const val TOO_LARGE_DETAIL = "Too large together (most is 90 MB)"
        const val TOO_OLD_DETAIL = "Made by an older version · can't be combined"

        fun combined(name: String) = "“$name” added at the end"

        fun movedTo(count: Int, name: String) = "${pagesLabel(count)} moved to “$name”"

        private fun pagesLabel(n: Int) = if (n == 1) "1 page" else "$n pages"
    }
}
