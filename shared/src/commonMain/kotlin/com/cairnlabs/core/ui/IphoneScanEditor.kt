package com.cairnlabs.core.ui

import com.cairnlabs.core.scan.CleanUp
import com.cairnlabs.core.scan.ScanModel
import com.cairnlabs.core.scan.ScanPage
import com.cairnlabs.core.scan.ScanQuad
import com.cairnlabs.core.scan.ScanStep
import com.cairnlabs.core.scan.ScanView

/** The tools under the page, in their order. The iPhone's bar has the first four; Retake and Delete are under More. */
internal enum class ScanToolKind { EDGES, LOOK, TURN, MARK_UP, RETAKE, DELETE }

/** One tool as it stands now. Not [enabled]: drawn grey, and a tap shows [refusal]. */
internal class ScanToolState(
    val kind: ScanToolKind,
    val name: String,
    val spoken: String,
    val enabled: Boolean,
    val chosen: Boolean = false,
    /** The page has marks: a small pen on Mark Up. */
    val marked: Boolean = false,
    val refusal: String? = null,
)

/*
 * P33.22 B: the rules and words of the iPhone's one-window scan editor (`IosScan`, `ScanEditor.swift`), over the shared
 * [ScanModel]. They are what Android's window ([ScanEditorWindow]) does, apart from its composables; Android does not use
 * this file. The iPhone differs in two things: Mark Up has its own bar and Undo, and titles are in title case.
 */
internal object IphoneScanEditor {
    const val NEXT = "Next"
    const val MOVE_EARLIER = "Move Earlier"
    const val MOVE_LATER = "Move Later"
    const val PREVIOUS_PAGE = "Previous Page"
    const val NEXT_PAGE = "Next Page"
    const val APPLY_ALL = "Apply to All Pages"
    const val MORE = "More"
    const val ADD_PAGES = "Add Pages"
    const val RETAKE_PAGE = "Retake Page"
    const val DELETE_PAGE = "Delete Page"

    private fun index(model: ScanModel) = model.session.pages.indexOfFirst { it.id == model.selectedId }

    // ---- The top ----

    fun title(model: ScanModel): String = iphoneCase(editorTitle(index(model), model.session.pages.size, model.allPages))

    fun canGoOn(model: ScanModel): Boolean = model.session.pages.isNotEmpty() && !model.arriving

    fun canUndo(model: ScanModel): Boolean = model.step == ScanStep.EDIT && model.selected != null && model.undo != null

    /** The only page was deleted: the camera offers it back for a moment, as Android's does. */
    fun cameraUndo(model: ScanModel): String? = if (model.step == ScanStep.CAMERA) model.undo?.text else null

    /** Takes the last change back; what was taken back, for VoiceOver, or null if nothing was. */
    fun undo(model: ScanModel): String? {
        // A drag still going on is the last change.
        model.endDrag()
        val what = model.undo?.text
        return if (model.undoLast() && what != null) "Undone: $what" else null
    }

    // ---- The switch for all pages, and the strip ----

    fun allOffered(model: ScanModel): Boolean = model.session.pages.size > 1

    fun canAdd(model: ScanModel): Boolean = model.hasCamera && !model.session.isFull

    fun pageLabel(number: Int, marked: Boolean, noEdges: Boolean): String =
        "Page $number" + (if (marked) ", marked" else "") + (if (noEdges) ", no page found" else "")

    // ---- The tools ----

    /** Retake needs the camera; Delete is not there for a vault photo's only page. */
    fun tools(model: ScanModel): List<ScanToolState> {
        val page = model.selected
        val all = model.allPages
        val flat = page?.flat == true
        val edges = !flat && model.view == ScanView.CORNERS
        fun one(kind: ScanToolKind, name: String, spoken: String, marked: Boolean = false) =
            ScanToolState(kind, name, spoken, enabled = page != null && !all, marked = marked, refusal = if (all) ONE_PAGE_FIRST else null)
        return listOfNotNull(
            ScanToolState(
                ScanToolKind.EDGES, "Edges", "Edges", enabled = page != null && !flat, chosen = edges,
                refusal = if (flat) CARD_SHEET_LINE else null,
            ),
            ScanToolState(ScanToolKind.LOOK, "Look", "Look", enabled = page != null, chosen = !edges),
            ScanToolState(ScanToolKind.TURN, "Turn", if (all) "Turn every page" else "Turn the page", enabled = page != null),
            one(ScanToolKind.MARK_UP, "Mark Up", "Mark Up", marked = page?.marks?.isNotEmpty() == true),
            one(ScanToolKind.RETAKE, "Retake", "Retake this page").takeIf { model.hasCamera },
            one(ScanToolKind.DELETE, "Delete", "Delete this page").takeIf { model.hasCamera || model.session.pages.size > 1 },
        )
    }

    /** A tool was tapped: it is done, or the words that say why not are given back. */
    fun tap(model: ScanModel, kind: ScanToolKind): String? {
        val tool = tools(model).firstOrNull { it.kind == kind } ?: return null
        if (!tool.enabled) return tool.refusal
        when (kind) {
            ScanToolKind.EDGES -> model.showView(ScanView.CORNERS)
            ScanToolKind.LOOK -> model.showView(ScanView.RESULT)
            ScanToolKind.TURN -> model.rotate()
            ScanToolKind.MARK_UP -> model.markup()
            ScanToolKind.RETAKE -> model.retake()
            ScanToolKind.DELETE -> model.deletePage()
        }
        return null
    }

    // ---- Edges and Look ----

    private fun shown(model: ScanModel): List<ScanPage> = if (model.allPages) model.session.pages else listOfNotNull(model.selected)

    private fun turned(quad: ScanQuad, turns: Int): ScanQuad {
        var q = quad
        repeat(turns) { q = q.rotated() }
        return q
    }

    /** "Auto" is what the page has now; with All, every page. */
    fun onAuto(model: ScanModel): Boolean {
        val pages = shown(model)
        return pages.isNotEmpty() && pages.all { p -> p.found?.let { !p.edgesMissing && p.quad == turned(it, p.turns) } == true }
    }

    fun onWhole(model: ScanModel): Boolean {
        val pages = shown(model)
        return pages.isNotEmpty() && pages.all { !it.edgesMissing && it.quad == turned(ScanQuad.full(it.image.width, it.image.height), it.turns) }
    }

    /** The look in use, as its place in [CleanUp]; with All, only when every page has it, else -1. */
    fun lookIndex(model: ScanModel): Int = shown(model).map { it.cleanUp }.distinct().singleOrNull()?.ordinal ?: -1

    // ---- The lines under the page ----

    /** Android's line says "Whole photo", as its button does; the iPhone's button says "Whole". */
    fun allEdgesLine(pages: Int): String = "Auto and Whole change all $pages pages."

    /** What to look out for, one line each. */
    fun warnings(model: ScanModel): List<String> = listOfNotNull(
        model.undo?.checkText,
        scanPagesLine(model.arriving, model.failed, model.hasCamera && model.session.isFull),
        model.leftAlone?.text,
        model.notice,
    )

    /** "Updating pages · 2 of 4", while the small pictures are drawn again after a change to every page. */
    fun progress(model: ScanModel): String? = model.redraw?.let { redrawText(it.done, it.total) }

    /** The open page's edges were not found and are still to be set: [hint] is a warning. */
    fun hintWarns(model: ScanModel): Boolean =
        model.view == ScanView.CORNERS && !model.allPages && model.selected?.let { it.edgesMissing && !it.flat } == true

    /** What the tool is for. What was just done ([ScanModel.undo]) takes its place, but never a warning's. */
    fun hint(model: ScanModel): String? {
        val page = model.selected ?: return null
        val warns = hintWarns(model)
        if (model.undo != null && !warns) return null
        return when {
            page.flat -> CARD_SHEET_LINE
            model.view != ScanView.CORNERS -> null
            model.allPages -> allEdgesLine(model.session.pages.size)
            warns -> EDGES_HINT_NONE
            else -> EDGES_HINT
        }
    }

    // ---- The picture of the page as it will be saved ----

    /**
     * The large picture is the page with the marks it has now. An Undo can bring back a black box the picture was drawn
     * without, and then it is not shown. In Mark Up the picture has no marks on purpose: they are drawn over it.
     */
    fun previewFits(model: ScanModel): Boolean {
        val page = model.selected ?: return false
        return model.preview != null && (model.step == ScanStep.MARKUP || model.previewHasMarksOf(page))
    }

    /** The page's small picture is exactly the page as it now is: it stands in until the large one is drawn. */
    fun coverFits(page: ScanPage): Boolean = page.cover != null && page.coverKey == page.key

    /** There is nothing to show yet, or the look is being drawn again. A turn only turns the picture there is. */
    fun previewWaits(model: ScanModel): Boolean {
        val page = model.selected ?: return true
        return if (previewFits(model)) model.previewing && model.previewLook != page.cleanUp else !coverFits(page)
    }

    /** How many quarter turns clockwise to show a picture that was drawn with [drawn] turns. */
    fun turnsSince(page: ScanPage, drawn: Int): Int = ((page.turns - drawn) % 4 + 4) % 4
}
