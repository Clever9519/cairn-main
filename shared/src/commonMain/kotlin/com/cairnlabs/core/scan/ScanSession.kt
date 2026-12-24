package com.cairnlabs.core.scan

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap

/**
 * A page picture held in memory (P18.6), decoded and at most [ScanMath.HIGH_SIDE] on its long side. Plaintext:
 * [wipe] erases its pixels, and any use after it must fail rather than draw something. On Android it wraps a bitmap.
 */
interface ScanImage {
    val width: Int
    val height: Int

    /** For drawing only; shares the pixels, so it is gone after [wipe]. */
    fun toImageBitmap(): ImageBitmap

    /** Erases the pixels and lets the memory go. Idempotent. */
    fun wipe()
}

/** What a page's [ScanPage.cover] was drawn from: it is out of date once the page's corners, look or marks differ. */
data class CoverKey(val quad: ScanQuad, val cleanUp: CleanUp, val marks: List<PageMark> = emptyList(), val flat: Boolean = false)

/**
 * One page of a scan: its picture, a small picture of the shot, its four corners, its look and a small picture of the
 * page as it will be saved ([cover], for the Pages grid). Changed only through [ScanSession]; [wipe] erases every
 * picture.
 */
class ScanPage internal constructor(
    val id: Int,
    val image: ScanImage,
    val thumbnail: ScanImage?,
    quad: ScanQuad,
    cleanUp: CleanUp,
    /** P34: the page finder's outline of the sheet, in page pixels, for "Auto" in the editor; null when none was found. */
    val found: ScanQuad? = null,
    /** P34: Smart scan chose [cleanUp] for this page ("Picked" under its look until the owner picks another). */
    picked: Boolean = false,
    /** P34: an ID card sheet, already flat (no edge trim or border clean when it is drawn). */
    val flat: Boolean = false,
    /** P36.9: no edges were found, so the corners are only the photo's own; see [ScanPage.edgesMissing]. */
    edgesMissing: Boolean = false,
) {
    /**
     * P36.9: the page finder found no sheet and the owner has not said where it is. Gone once the owner drags a corner
     * or an edge, takes "Auto" or "Whole photo", or retakes the page with edges found. An Undo of that brings it back.
     */
    var edgesMissing: Boolean by mutableStateOf(edgesMissing)
        internal set

    /** P36.9: "Auto" has edges to go to. */
    val canAuto: Boolean get() = found != null && ScanMath.isUsable(found, image.width, image.height)

    var quad: ScanQuad by mutableStateOf(quad)
        internal set
    var cleanUp: CleanUp by mutableStateOf(cleanUp)
        internal set

    /** P34: whether [cleanUp] is still Smart scan's choice. */
    var picked: Boolean by mutableStateOf(picked)
        internal set

    /**
     * P34: black-out boxes and the signature, normalised on the page as it will be saved (after its turns), burned
     * into the pixels when it is drawn. Memory only (Q5); they turn with the page.
     */
    var marks: List<PageMark> by mutableStateOf(emptyList())
        internal set

    /** Quarter turns clockwise the owner has made: the corner editor draws the shot turned by as many. */
    var turns: Int by mutableStateOf(0)
        internal set

    /** The page as it will be saved, small; null until it has been drawn. */
    var cover: ScanImage? by mutableStateOf(null)
        internal set

    /** The turns [cover] was drawn with, so that it can be shown turned while a new one is drawn. */
    var coverTurns: Int = 0
        internal set

    /** What [cover] was drawn from. */
    var coverKey: CoverKey? = null
        internal set

    val key: CoverKey get() = CoverKey(quad, cleanUp, marks, flat)

    internal fun wipe() {
        marks = emptyList()
        image.wipe()
        thumbnail?.wipe()
        cover?.wipe()
        cover = null
        coverKey = null
    }
}

/**
 * The pages of one scan (P18.6): held in memory only, and gone when [end] runs, which the screen calls when the scan
 * is saved or left, when the camera ends and when the vault locks. Main thread, except that [ended] may be read from
 * any thread.
 *
 * - P34 (Owner's Q1, 2026-12-17): a page is added with the corners the page finder found and the look Smart scan
 *   picked; with nothing found, the whole photo and the look of the page before it (Original for the first).
 * - **A scan holds at most [MAX_PAGES] (30) pages, in any look** (P32.2). Every held page is a full picture in
 *   memory, about 16 MB whatever its look, so the count is what is limited. (P18.6 to P32.1 weighed a colour page
 *   double, for `PdfDocument`'s large colour pages; our own writer made those small.)
 * - After [end] nothing is kept: a page handed to [add] is wiped at once.
 * - **A deleted page that can still be put back** (P36.9, [takeOut]) waits here, in memory as the live pages are and
 *   nowhere else. There is at most one. It is wiped by [dropWaiting], by the next [takeOut], and by [end] with the rest.
 */
class ScanSession {
    private val list = mutableStateListOf<ScanPage>()
    private var nextId = 1

    private class Waiting(val page: ScanPage, val at: Int)

    /** P36.9: the deleted page an Undo can still put back. */
    private var waiting: Waiting? = null

    /** P36.9: a deleted page is waiting for its Undo. */
    val hasWaiting: Boolean get() = waiting != null

    @kotlin.concurrent.Volatile
    var ended: Boolean = false
        private set

    val pages: List<ScanPage> get() = list

    /** A new page starts with the clean-up of the last one (a long Black and white scan stays so), else Original, as taken (P32.1; Document in P27.5 S8). */
    val nextCleanUp: CleanUp get() = list.lastOrNull()?.cleanUp ?: CleanUp.ORIGINAL

    /** Whether [pending] more pages and one more still fit. */
    fun canAdd(pending: Int = 0): Boolean = list.size + pending + 1 <= MAX_PAGES

    val isFull: Boolean get() = !canAdd()

    /**
     * Takes [image] (and its [thumbnail]) as the next page and owns them from now; null (and both wiped) if the
     * session is over or has no room. P34: [found] is the finder's outline (in page pixels) and the corners start on it;
     * [cleanUp] is Smart's pick ([picked]) or, with none, the look of the page before.
     */
    fun add(
        image: ScanImage,
        quad: ScanQuad? = null,
        thumbnail: ScanImage? = null,
        cleanUp: CleanUp? = null,
        found: ScanQuad? = null,
    ): ScanPage? {
        if (ended || isFull) {
            image.wipe()
            thumbnail?.wipe()
            return null
        }
        val known = quad ?: found?.takeIf { ScanMath.isUsable(it, image.width, image.height) }
        val start = known ?: ScanQuad.full(image.width, image.height)
        val page = ScanPage(nextId++, image, thumbnail, start, cleanUp ?: nextCleanUp, found = found, picked = cleanUp != null, edgesMissing = known == null)
        list += page
        return page
    }

    /**
     * P34: the ID card's [sheet] (both sides on one page) takes the place of the front, page [frontId]: flat, whole,
     * Original, and the front is wiped (the back never became a page). Null (and the sheet wiped) if the session is
     * over or the front is gone.
     */
    fun combineCard(frontId: Int, sheet: ScanImage, thumbnail: ScanImage? = null): ScanPage? {
        val at = list.indexOfFirst { it.id == frontId }
        if (ended || at < 0) {
            sheet.wipe()
            thumbnail?.wipe()
            return null
        }
        val old = list[at]
        val page = ScanPage(nextId++, sheet, thumbnail, ScanQuad.full(sheet.width, sheet.height), CleanUp.ORIGINAL, flat = true)
        list[at] = page
        old.wipe()
        return page
    }

    fun page(id: Int): ScanPage? = list.firstOrNull { it.id == id }

    /**
     * A retake: [image] (and [thumbnail]) take the place of page [id], keeping its look, with fresh corners (on the
     * finder's outline, [found], P34, else the whole photo); the old page and its marks are wiped. Null (and both
     * wiped) if the session is over or the page is not there.
     */
    fun replace(id: Int, image: ScanImage, thumbnail: ScanImage? = null, found: ScanQuad? = null): ScanPage? {
        val at = list.indexOfFirst { it.id == id }
        if (ended || at < 0) {
            image.wipe()
            thumbnail?.wipe()
            return null
        }
        val old = list[at]
        val known = found?.takeIf { ScanMath.isUsable(it, image.width, image.height) }
        val start = known ?: ScanQuad.full(image.width, image.height)
        val page = ScanPage(nextId++, image, thumbnail, start, old.cleanUp, found = found, edgesMissing = known == null)
        list[at] = page
        old.wipe()
        return page
    }

    /** Gives page [id] its [cover], drawn from [key]; wiped at once if the page is gone. */
    fun setCover(id: Int, cover: ScanImage, key: CoverKey, turns: Int = 0) {
        val page = page(id)
        if (ended || page == null) {
            cover.wipe()
            return
        }
        val old = page.cover
        page.cover = cover
        page.coverKey = key
        page.coverTurns = turns
        if (old !== cover) old?.wipe()
    }

    /** Drops the page and wipes its pictures. */
    fun remove(id: Int) {
        val at = list.indexOfFirst { it.id == id }
        if (at < 0) return
        list.removeAt(at).wipe()
    }

    /**
     * P36.9: takes page [id] out of the scan and keeps it, whole and unwiped, for [putBack]. A page already waiting is
     * wiped. False (and nothing changed) if the session is over or the page is not there.
     */
    fun takeOut(id: Int): Boolean {
        val at = list.indexOfFirst { it.id == id }
        if (ended || at < 0) return false
        dropWaiting()
        waiting = Waiting(list.removeAt(at), at)
        return true
    }

    /** P36.9: the waiting page back in its place, with everything on it; null if none waits, or (then wiped) if there is no room. */
    fun putBack(): ScanPage? {
        val back = waiting ?: return null
        if (ended || isFull) {
            dropWaiting()
            return null
        }
        waiting = null
        list.add(back.at.coerceAtMost(list.size), back.page)
        return back.page
    }

    /** P36.9: wipes the page waiting for its Undo, if there is one. */
    fun dropWaiting() {
        val gone = waiting ?: return
        waiting = null
        gone.page.wipe()
    }

    /** P36.9: the pages in the order of [ids]; any not in it (added since) stay after them, in the order they are. */
    fun arrange(ids: List<Int>) {
        val sorted = list.sortedBy { page -> ids.indexOf(page.id).let { if (it < 0) ids.size else it } }
        if (sorted.map { it.id } == list.map { it.id }) return
        list.clear()
        list.addAll(sorted)
    }

    /** Moves the page at [from] to [to] (both indexes); anything out of range changes nothing. */
    fun move(from: Int, to: Int) {
        if (from !in list.indices || to !in list.indices || from == to) return
        list.add(to, list.removeAt(from))
    }

    /** New corners for the page, if they make a usable shape; false (and nothing changed) if not. */
    fun setQuad(id: Int, quad: ScanQuad): Boolean {
        val page = page(id) ?: return false
        if (!ScanMath.isUsable(quad, page.image.width, page.image.height)) return false
        page.quad = quad
        page.edgesMissing = false
        return true
    }

    fun dragCorner(id: Int, corner: Int, x: Float, y: Float) {
        val page = page(id) ?: return
        placeEdges(page, ScanMath.dragCorner(page.quad, corner, x, y, page.image.width, page.image.height))
    }

    /** Corners from a drag; a touch that moved nothing sets no edges. */
    private fun placeEdges(page: ScanPage, quad: ScanQuad) {
        if (quad == page.quad) return
        page.quad = quad
        page.edgesMissing = false
    }

    /**
     * Edge [edge] shifted by ([dx], [dy]) (page pixels) from where the drag began, [from] (P32.8). A shift that cannot
     * be made (crossed over or tiny) leaves the corners where they are now.
     */
    fun dragEdge(id: Int, edge: Int, from: ScanQuad, dx: Float, dy: Float) {
        val page = page(id) ?: return
        ScanMath.shiftEdge(from, edge, dx, dy, page.image.width, page.image.height)?.let { placeEdges(page, it) }
    }

    /**
     * Turns the saved page a quarter clockwise (by turning the corners' labels), upright and on its side swapping;
     * its marks turn with it (P34).
     */
    fun rotate(id: Int) {
        val page = page(id) ?: return
        page.quad = page.quad.rotated()
        page.turns = (page.turns + 1) % 4
        if (page.marks.isNotEmpty()) page.marks = page.marks.map { it.turnedCw() }
    }

    /**
     * P34 "Auto": the corners back on the finder's outline, keeping the turns the owner made. False (and nothing
     * changed) when none was found.
     */
    fun autoQuad(id: Int): Boolean {
        val page = page(id) ?: return false
        var quad = page.found ?: return false
        repeat(page.turns) { quad = quad.rotated() }
        page.quad = quad
        page.edgesMissing = false
        return true
    }

    /** "Whole photo": the corners on the shot's edges (P32.1's reset), keeping the turns the owner made. */
    fun wholeQuad(id: Int) {
        val page = page(id) ?: return
        var quad = ScanQuad.full(page.image.width, page.image.height)
        repeat(page.turns) { quad = quad.rotated() }
        page.quad = quad
        page.edgesMissing = false
    }

    /** False (and nothing changed) if the page is not there. The owner's pick, so no longer Smart's. */
    fun setCleanUp(id: Int, cleanUp: CleanUp): Boolean {
        val page = page(id) ?: return false
        page.cleanUp = cleanUp
        page.picked = false
        return true
    }

    /** P27.5 (S8): [cleanUp] for every page. False (and nothing changed) if there are no pages. */
    fun setCleanUpForAll(cleanUp: CleanUp): Boolean {
        if (list.isEmpty()) return false
        for (page in list) {
            page.cleanUp = cleanUp
            page.picked = false
        }
        return true
    }

    /** P34: the page's black-out boxes and signature, normalised on the page as saved. False if the page is not there. */
    fun setMarks(id: Int, marks: List<PageMark>): Boolean {
        val page = page(id) ?: return false
        page.marks = marks
        return true
    }

    /** Wipes every page's pictures, and those of a deleted page still waiting, and forgets the pages. Idempotent. */
    fun end() {
        ended = true
        dropWaiting()
        val all = list.toList()
        list.clear()
        for (page in all) page.wipe()
    }

    companion object {
        /** The most pages one scan holds, in any look (P32.2). */
        const val MAX_PAGES = 30

        /** One line for the cap, shown in the camera and on the Pages page. */
        const val LIMIT_TEXT = "That is the most pages in one scan: 30. Save this one and start another."
    }
}
