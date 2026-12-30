package com.cairnlabs.core.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.camera.CameraHandoff
import com.cairnlabs.core.camera.CameraStatus
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.AlbumNames
import com.cairnlabs.core.gallery.ThumbnailRequests
import com.cairnlabs.core.notes.AttachKind
import com.cairnlabs.core.notes.Attachments
import com.cairnlabs.core.scan.CardStep
import com.cairnlabs.core.scan.CleanUp
import com.cairnlabs.core.scan.IosScanImage
import com.cairnlabs.core.scan.MarkBox
import com.cairnlabs.core.scan.PageMark
import com.cairnlabs.core.scan.ScanFormat
import com.cairnlabs.core.scan.ScanImage
import com.cairnlabs.core.scan.ScanPage
import com.cairnlabs.core.scan.ScanPoint
import com.cairnlabs.core.scan.ScanQuad
import com.cairnlabs.core.scan.ScanQuality
import com.cairnlabs.core.scan.ScanSession
import com.cairnlabs.core.scan.ScanStep
import com.cairnlabs.core.scan.ScanView
import com.cairnlabs.core.scan.ScanWatermark
import com.cairnlabs.core.scan.Signature
import com.cairnlabs.core.ui.IphoneScanEditor
import com.cairnlabs.core.ui.ScanToolKind
import com.cairnlabs.core.ui.UNDO_MOST
import com.cairnlabs.core.ui.attachCountLabel
import com.cairnlabs.core.ui.markupHint
import com.cairnlabs.core.ui.markupTitle
import com.cairnlabs.core.ui.resizedBox
import com.cairnlabs.core.ui.signatureBox
import com.cairnlabs.core.ui.turnedPoint
import com.cairnlabs.core.ui.unturnedDelta
import platform.UIKit.UIImage

/** A point, for Swift. */
class IosPoint internal constructor(val x: Double, val y: Double)

/** One page of the scan as the strip shows it. */
class IosScanPage internal constructor(
    val id: Int,
    val number: Int,
    /** The page as it will be saved, small, or the shot until that is drawn; null before either. */
    val picture: UIImage?,
    val marked: Boolean,
    /** Quarter turns clockwise to draw [picture] with, until a new one is drawn. */
    val pictureTurns: Int,
    /** No edges were found and none are set yet: the yellow mark. */
    val noEdges: Boolean,
    /** Ringed: the open page, or every page while All is chosen. */
    val chosen: Boolean,
    /** For VoiceOver. */
    val label: String,
    val canMoveEarlier: Boolean,
    val canMoveLater: Boolean,
)

/**
 * A tool under the page. [kind]: 0 Edges, 1 Look, 2 Turn, 3 Mark Up, 4 Retake, 5 Delete. Not [enabled]: drawn grey but still
 * tapped, since [IosScan.tapTool] then says why.
 */
class IosScanTool internal constructor(
    val kind: Int,
    val name: String,
    /** For VoiceOver. */
    val spoken: String,
    val enabled: Boolean,
    val chosen: Boolean,
    val marked: Boolean,
    /** Why it cannot be used, or null. */
    val refusal: String?,
)

/** A folder of Files the scan can go into; [key] is empty for Files itself. */
class IosScanFolder internal constructor(val key: String, val name: String)

/** One mark on the page: a black box, or the signature's strokes as points in shares of the page. */
class IosMark internal constructor(
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
    val isSignature: Boolean,
    val strokes: List<List<IosPoint>>,
    /** The signature lies on its side: its pen is measured across, not up. */
    val turned: Boolean,
)

/*
 * P33.11: the scanner for SwiftUI, over the shared `ScanModel`: the pages in hand, their edges, looks and marks, and the
 * save. Everything is in memory; the shared camera layer wipes it when the camera or the vault goes (`ScanModel.end`),
 * and a wiped picture draws black. Points are in shares (0 to 1) of the page as it is shown, already turned, so Swift
 * only multiplies by the size it draws at. Main thread.
 */
class IosScan internal constructor(
    private val handoff: CameraHandoff,
    private val vault: UnlockedVaultV2,
    /** The camera's own pictures, for the vault's photos in "From the Vault". */
    private val pictures: ThumbnailRequests<UIImage>,
) {
    private val model = handoff.scan

    /** What the camera's screen shows of the scan. */
    internal fun watchedInCamera() {
        model.session.pages.size
        model.step
        model.arriving
        model.pageCount
        model.isFull
        model.failed
        model.card
        model.retakingId
        model.pickNote
        model.picking
        model.choosing
        model.autoCapture
        model.hasCamera
        model.undo
        model.session.pages.forEach { it.cover }
    }

    /** What the scanner's pages show. */
    fun watched(): Any? {
        watchedInCamera()
        model.session.pages.forEach { p ->
            p.quad
            p.cleanUp
            p.picked
            p.marks
            p.turns
            p.edgesMissing
            p.cover
        }
        model.selectedId
        model.view
        model.allPages
        model.undo
        model.redraw
        model.leftAlone
        model.error
        model.notice
        model.largeWarning
        model.name
        model.quality
        model.format
        model.partial
        model.folders
        model.folderId
        model.folderFailed
        model.saved
        model.preview
        model.previewing
        model.previewTurns
        model.previewLook
        model.looks
        model.looksTurns
        model.signature
        model.watermark
        return null
    }

    /** The live outline, many times a second; watched only by the view that draws it. */
    fun watchedLive(): Any? {
        model.track
        return null
    }

    // ---- In the camera ------------------------------------------------------------------------------

    /** The scanner's pages are up, over the camera. */
    val reviewing: Boolean get() = model.reviewing

    /** 0 camera, 2 edit (every page, one window), 3 mark up, 4 save, 5 sealing, 6 saved. 1, the old Pages page, never comes. */
    val step: Int get() = model.step.ordinal

    val captureTitle: String get() = com.cairnlabs.core.ui.captureTitle(model.pageCount)
    val captureNote: String
        get() = if (model.hasGallery && !retaking && !model.isFull) com.cairnlabs.core.ui.CAPTURE_NOTE_GALLERY else com.cairnlabs.core.ui.CAPTURE_NOTE

    /** The outline of the page the camera sees, four corners in shares of the whole preview; empty when none is seen. */
    val outline: List<IosPoint> get() = model.track?.quad?.points?.map { IosPoint(it.x.toDouble(), it.y.toDouble()) } ?: emptyList()

    /** How far Auto scan's wait has come, 0 to 1. */
    val autoProgress: Double
        get() = if (model.autoCapture && !model.isFull) (model.track?.progress ?: 0f).toDouble() else 0.0

    val pageTotal: Int get() = model.pageCount
    val hasPages: Boolean get() = model.session.pages.isNotEmpty()
    val arriving: Boolean get() = model.arriving
    val failed: Int get() = model.failed

    /** The newest page's id, 0 with none: it grows with each page added. */
    val newestId: Int get() = model.session.pages.maxOfOrNull { it.id } ?: 0

    fun numberOf(id: Int): Int = model.session.pages.indexOfFirst { it.id == id } + 1

    /** The last three pages' pictures, for the stack. */
    val stack: List<IosScanPage> get() = pages.takeLast(3)

    /** 0 no ID card, 1 its front, 2 its back. */
    val card: Int get() = model.card?.let { it.ordinal + 1 } ?: 0
    val cardLabel: String get() = com.cairnlabs.core.ui.cardWords(model.card)
    val cardRatio: Double get() = com.cairnlabs.core.ui.CARD_RATIO.toDouble()

    /** ID card on or off; the words to show for it, or null if it could not start. */
    fun toggleCard(): String? {
        val card = model.card
        if (card == null) {
            model.startCard()
            return if (model.card != null) com.cairnlabs.core.ui.CARD_ON_TOAST else null
        }
        model.cancelCard()
        return if (card == CardStep.BACK) com.cairnlabs.core.ui.CARD_OFF_FRONT_TOAST else com.cairnlabs.core.ui.CARD_OFF_TOAST
    }

    fun cardJoinedToast(failed: Boolean): String = if (failed) com.cairnlabs.core.ui.CARD_FAILED_TOAST else com.cairnlabs.core.ui.CARD_JOINED_TOAST

    val shotFailedToast: String get() = com.cairnlabs.core.ui.SHOT_FAILED_TOAST

    val retaking: Boolean get() = model.retakingId != null

    fun cancelRetake() = model.cancelRetake()

    /** The pill's words (Android's [com.cairnlabs.core.ui.captureHint]). [added] is the page just added, 0 for none. */
    fun hint(added: Int, joining: Boolean): String = com.cairnlabs.core.ui.captureHint(
        added = added.takeIf { it > 0 },
        joining = joining,
        adding = model.arriving,
        shooting = handoff.camera.taking,
        retaking = model.retakingNumber,
        card = model.card,
        starting = handoff.camera.status != CameraStatus.PREVIEWING,
        seen = model.track?.quad != null,
        auto = model.autoCapture,
        steady = model.track?.steady == true,
    )

    fun review() = model.review()

    /** The only page was deleted and the camera is back: what its Undo bar says ([undoChange]), or null. */
    val cameraUndoText: String? get() = IphoneScanEditor.cameraUndo(model)

    /** The bar's time is up: the deleted page is wiped. */
    fun undoOver() {
        if (model.step == ScanStep.CAMERA) model.endUndo()
    }

    // ---- "+": photos already taken, from Apple's Photos or from the vault ------------------------------

    /** "+" can be used: not while retaking, full, or with a picker open. */
    val canPick: Boolean get() = model.canPickPhotos

    /** A picker is over the camera: the volume buttons take nothing. */
    val pickerOpen: Boolean get() = model.picking || model.choosing

    fun pickFromPhotos() = model.pickPhotos()

    /** The vault open now (a decoy's own, in a decoy) holds a photo. */
    val vaultHasPhotos: Boolean
        get() = !vault.isLocked && vault.items.any { Attachments.kindOf(it) == AttachKind.PHOTO }

    val choosingFromVault: Boolean get() = model.choosing

    /** The photos the list shows, by key; only while it is open. */
    private var offered: Map<String, ItemV2> = emptyMap()

    fun openVaultList() = model.chooseFromVault(true)

    fun closeVaultList() {
        offered = emptyMap()
        model.chooseFromVault(false)
    }

    /** Every photo of the vault, newest first. Read once, as the list opens. */
    fun vaultPhotoKeys(): List<String> {
        if (vault.isLocked || !model.choosing) return emptyList()
        offered = Attachments.candidates(vault.items, setOf(AttachKind.PHOTO)).associateBy { it.id.toHex() }
        return offered.keys.toList()
    }

    fun loadVaultPhoto(key: String, onReady: (UIImage?) -> Unit): IosCancel = lease(pictures, offered[key]?.id, onReady)

    /** How many more pages fit. */
    val roomLeft: Int get() = (ScanSession.MAX_PAGES - model.pageCount).coerceAtLeast(0)
    val noRoomLine: String get() = "One scan holds ${ScanSession.MAX_PAGES} pages."

    fun addLabel(count: Int): String = attachCountLabel(count)

    /** The chosen photos become pages, in the order chosen; the photos in the vault stay as they are. */
    fun addFromVault(keys: List<String>) {
        val items = keys.mapNotNull { offered[it] }
        offered = emptyMap()
        model.addVaultPhotos(items)
    }

    // ---- The pages ------------------------------------------------------------------------------------

    val pages: List<IosScanPage>
        get() = model.session.pages.mapIndexed { i, p ->
            val cover = picture(p.cover)
            val marked = p.marks.isNotEmpty()
            IosScanPage(
                p.id, i + 1, cover ?: picture(p.thumbnail), marked,
                pictureTurns = IphoneScanEditor.turnsSince(p, if (cover != null) p.coverTurns else 0),
                noEdges = p.edgesMissing,
                chosen = model.allPages || p.id == model.selectedId,
                label = IphoneScanEditor.pageLabel(i + 1, marked, p.edgesMissing),
                canMoveEarlier = i > 0,
                canMoveLater = i < model.session.pages.lastIndex,
            )
        }

    val canAdd: Boolean get() = IphoneScanEditor.canAdd(model)
    val canGoOn: Boolean get() = IphoneScanEditor.canGoOn(model)

    fun requestCovers() = model.requestCovers()

    /** Changes when a page would be saved differently: its card's picture is asked for again. */
    val coversState: String get() = model.session.pages.joinToString { it.key.hashCode().toString() }

    fun addPage() = model.backToCamera()

    fun move(from: Int, to: Int) {
        val last = model.session.pages.lastIndex
        if (from in 0..last && to in 0..last && from != to) model.move(from, to)
    }

    fun moveEarlier(id: Int) = numberOf(id).let { if (it > 0) move(it - 1, it - 2) }

    fun moveLater(id: Int) = numberOf(id).let { if (it > 0) move(it - 1, it) }

    val moveEarlierLabel: String get() = IphoneScanEditor.MOVE_EARLIER
    val moveLaterLabel: String get() = IphoneScanEditor.MOVE_LATER

    fun toSave() = model.toSave()

    /** One step back (Mark Up to the editor, Save to the editor, the editor to the camera); with none behind, the camera's own way out. */
    fun back() {
        if (model.step == ScanStep.SAVED) handoff.finish(null) else if (!model.back()) handoff.close()
    }

    // ---- The one window (P33.22 B): its top, "All", the tools and the lines ----------------------------------

    val windowTitle: String get() = IphoneScanEditor.title(model)
    val windowNext: String get() = IphoneScanEditor.NEXT

    /** The window's Undo has something to take back. Mark Up's own is [canUndo]. */
    val canUndoChange: Boolean get() = IphoneScanEditor.canUndo(model)

    /** Takes back the last change, whatever it was; the words for VoiceOver to say, or null if there was none. */
    fun undoChange(): String? = IphoneScanEditor.undo(model)

    /** Not with one page only. */
    val allOffered: Boolean get() = IphoneScanEditor.allOffered(model)
    val allChosen: Boolean get() = model.allPages
    val applyAllLabel: String get() = IphoneScanEditor.APPLY_ALL
    val previousPageLabel: String get() = IphoneScanEditor.PREVIOUS_PAGE
    val nextPageLabel: String get() = IphoneScanEditor.NEXT_PAGE
    val moreName: String get() = IphoneScanEditor.MORE
    val addPagesName: String get() = IphoneScanEditor.ADD_PAGES
    val retakeName: String get() = IphoneScanEditor.RETAKE_PAGE
    val deleteName: String get() = IphoneScanEditor.DELETE_PAGE

    /** The switch turned: every page, or back to the open one. */
    fun chooseAll() = model.chooseAll(!model.allPages)

    fun choosePage(id: Int) = model.openPage(id)

    val tools: List<IosScanTool>
        get() = IphoneScanEditor.tools(model).map { IosScanTool(it.kind.ordinal, it.name, it.spoken, it.enabled, it.chosen, it.marked, it.refusal) }

    /** A tool was tapped, grey or not: it is done (null), or these words say why not. */
    fun tapTool(kind: Int): String? = ScanToolKind.entries.getOrNull(kind)?.let { IphoneScanEditor.tap(model, it) }

    /** Lines in amber: marks to check, a page still arriving or lost, pages left alone for their marks. */
    val warningLines: List<String> get() = IphoneScanEditor.warnings(model)

    /** "Updating pages · 2 of 4", or null. */
    val progressLine: String? get() = IphoneScanEditor.progress(model)

    /** What was just done ("Turned all 4 pages"), until it is undone or the next change. */
    val doneLine: String? get() = model.undo?.text

    /** A new number for each change, to announce [doneLine] again when its words are the same; 0 with none. */
    val doneNumber: Int get() = model.undo?.token ?: 0

    /** What the tool is for, or null; [hintWarns]: in amber. */
    val hintLine: String? get() = IphoneScanEditor.hint(model)
    val hintWarns: Boolean get() = IphoneScanEditor.hintWarns(model)

    // ---- The editor --------------------------------------------------------------------------------------

    private val page: ScanPage? get() = model.selected

    val pageId: Int get() = page?.id ?: 0
    private val pageIndex: Int get() = model.session.pages.indexOfFirst { it.id == page?.id }

    /** An ID card's sheet: already flat, so it has no edges to fix. */
    val flat: Boolean get() = page?.flat == true

    /** The page is shown as it will be saved, with the looks under it; else its photo and corners. */
    val onLook: Boolean get() = flat || model.view == ScanView.RESULT

    /** The shot, unturned; [turns] quarter turns clockwise show it as the page stands. */
    val shot: UIImage? get() = picture(page?.image)
    val turns: Int get() = page?.turns ?: 0

    /** The shot's shape as shown, turned: width over height. */
    val shownAspect: Double
        get() {
            val p = page ?: return 1.0
            val (w, h) = shownSize(p)
            return w.toDouble() / h.coerceAtLeast(1f)
        }

    private fun shownSize(p: ScanPage): Pair<Float, Float> {
        val w = p.image.width.toFloat()
        val h = p.image.height.toFloat()
        return if (p.turns % 2 == 0) w to h else h to w
    }

    /** The four corners in shares of the picture as shown. */
    val corners: List<IosPoint>
        get() {
            val p = page ?: return emptyList()
            val (w, h) = shownSize(p)
            return p.quad.points.map { c ->
                val at = turnedPoint(c.x, c.y, p.image.width, p.image.height, p.turns)
                IosPoint((at.x / w).toDouble(), (at.y / h).toDouble())
            }
        }

    fun cornerLabel(index: Int): String = com.cairnlabs.core.ui.cornerName(index)

    fun edgeLabel(index: Int): String = com.cairnlabs.core.ui.edgeName(index)

    private var dragFrom: ScanQuad? = null

    /** A corner or an edge was taken hold of: the drags that follow count from here, and are one change with one Undo. */
    fun beginDrag() {
        model.startDrag()
        dragFrom = page?.quad
    }

    fun endDrag() {
        dragFrom = null
        model.endDrag()
    }

    /** Corner [corner] moved by ([dx], [dy]) shares of the picture as shown, since [beginDrag]. */
    fun dragCorner(corner: Int, dx: Double, dy: Double) {
        val from = dragFrom?.takeIf { model.dragging } ?: return
        val by = inPagePixels(dx, dy) ?: return
        val p = from.corner(corner)
        model.dragCorner(corner, p.x + by.x, p.y + by.y)
    }

    /** Edge [edge] (it joins corner [edge] and the next) moved by ([dx], [dy]) shares, since [beginDrag]. */
    fun dragEdge(edge: Int, dx: Double, dy: Double) {
        val from = dragFrom?.takeIf { model.dragging } ?: return
        val by = inPagePixels(dx, dy) ?: return
        model.dragEdge(edge, from, by.x, by.y)
    }

    private fun inPagePixels(dx: Double, dy: Double): ScanPoint? {
        val p = page ?: return null
        val (w, h) = shownSize(p)
        val by = unturnedDelta(androidx.compose.ui.geometry.Offset(dx.toFloat() * w, dy.toFloat() * h), p.turns)
        return ScanPoint(by.x, by.y)
    }

    /** No page to show: it could not be opened. */
    val pageFailed: Boolean get() = page == null && model.failed > 0

    /** Auto has edges to go to; with All, on any page. */
    val autoFound: Boolean get() = model.canAutoCorners
    val onAuto: Boolean get() = IphoneScanEditor.onAuto(model)
    val onWhole: Boolean get() = IphoneScanEditor.onWhole(model)

    /** The edges the finder found again; the words to show when it found none. */
    fun autoCorners(): String? = if (model.autoCorners()) null else com.cairnlabs.core.ui.NO_PAGE_TOAST

    fun wholePhoto() = model.resetCorners()

    fun selectNeighbour(by: Int) = model.selectNeighbour(by)

    // ---- The look ----------------------------------------------------------------------------------------

    /** The page as it will be saved; null while it is drawn the first time. In Mark Up, the page without its marks. */
    val result: UIImage? get() = if (IphoneScanEditor.previewFits(model)) picture(model.preview) else null

    /** Quarter turns clockwise to draw [result] with, until the turned page is drawn. */
    val resultTurns: Int get() = page?.let { IphoneScanEditor.turnsSince(it, model.previewTurns) } ?: 0

    /** The page's small picture, exactly as the page now is: shown while [result] is null. */
    val standIn: UIImage? get() = page?.takeIf(IphoneScanEditor::coverFits)?.let { picture(it.cover) }
    val standInTurns: Int get() = page?.let { IphoneScanEditor.turnsSince(it, it.coverTurns) } ?: 0

    /** Show the spinner: neither picture is there, or another look is being drawn. */
    val resultWaits: Boolean get() = IphoneScanEditor.previewWaits(model)

    /** Changes whenever the page would be saved differently: Swift then asks for [requestResult] again. */
    val lookState: String
        get() = page?.let { "${it.id}-${it.quad.hashCode()}-${it.cleanUp.ordinal}-${it.marks.hashCode()}-${it.turns}" } ?: ""

    /** As [lookState], for the five small pictures, which do not depend on the look chosen. */
    val looksState: String get() = page?.let { "${it.id}-${it.quad.hashCode()}-${it.marks.hashCode()}-${it.turns}" } ?: ""

    fun requestResult() = model.requestPreview(withMarks = model.step != ScanStep.MARKUP)

    fun requestLooks() = model.requestLooks()

    val lookNames: List<String> get() = CleanUp.entries.map { it.label }

    /** The look in use, -1 when All is chosen and the pages differ. */
    val lookIndex: Int get() = IphoneScanEditor.lookIndex(model)

    /** Smart scan chose the look: "Picked" under it. */
    val lookPicked: Boolean get() = page?.picked == true && !model.allPages
    val pickedLabel: String get() = com.cairnlabs.core.ui.LOOK_PICKED

    /** The open page in look [index], small; null until it is drawn as the page now is. */
    fun lookPicture(index: Int): UIImage? =
        if (page?.let(model::looksStillRight) == true) CleanUp.entries.getOrNull(index)?.let { picture(model.looks[it]) } else null

    /** Quarter turns clockwise to draw the five small pictures with. */
    val lookPictureTurns: Int get() = page?.let { IphoneScanEditor.turnsSince(it, model.looksTurns) } ?: 0

    fun chooseLook(index: Int) {
        CleanUp.entries.getOrNull(index)?.let(model::setCleanUp)
    }

    // ---- Mark up -------------------------------------------------------------------------------------------

    /**
     * The marks while the Mark up page is open, as Android's page keeps them: the picture under them is drawn without
     * them, so a box can be moved off what it hid. The page itself has them all the while, and every change goes to the
     * model at once, so what is under a box is hidden in what is saved however the page is left.
     */
    private var marksNow by mutableStateOf<List<PageMark>>(emptyList())
    private var history = emptyList<List<PageMark>>()
    private var marking = false

    /** The Mark up page appeared. */
    fun beginMarkup() {
        val p = page ?: return
        if (marking) return
        marking = true
        marksNow = p.marks
        history = emptyList()
        markPicked = -1
        blackOut = true
        justSigned = false
        requestResult()
    }

    /** The Mark up page is going. */
    fun endMarkup() {
        if (!marking) return
        marking = false
        marksNow = emptyList()
        history = emptyList()
    }

    /** What the Mark up page shows, for its watch. */
    fun watchedMarks(): Any? {
        marksNow
        markPicked
        blackOut
        justSigned
        model.preview
        model.signature
        return null
    }

    val markupPageTitle: String get() = markupTitle(pageIndex + 1)

    /** The picked mark's place in [marks], or -1. */
    var markPicked by mutableStateOf(-1)
        private set

    /** Black out is the tool in hand: a drag on the page makes a box. */
    var blackOut by mutableStateOf(true)
        private set
    private var justSigned by mutableStateOf(false)

    val markHint: String? get() = markupHint(marksNow.getOrNull(markPicked), justSigned, blackOut)
    val canUndo: Boolean get() = marksNow.let { history.isNotEmpty() }
    val hasSignature: Boolean get() = model.signature != null

    val marks: List<IosMark> get() = marksNow.map(::markOf)

    private fun markOf(mark: PageMark): IosMark {
        val b = mark.box.normalised()
        val strokes = if (mark is PageMark.Sign) {
            mark.signature.strokes.map { s ->
                (0 until s.size / 2).map { i ->
                    val (x, y) = turnedShare(s[2 * i], s[2 * i + 1], mark.quarter)
                    IosPoint((b.l + x * b.width).toDouble(), (b.t + y * b.height).toDouble())
                }
            }
        } else {
            emptyList()
        }
        return IosMark(b.l.toDouble(), b.t.toDouble(), b.r.toDouble(), b.b.toDouble(), mark is PageMark.Sign, strokes, mark is PageMark.Sign && mark.quarter % 2 != 0)
    }

    /** A point of the signature's own box after [quarter] quarter turns clockwise. */
    private fun turnedShare(x: Float, y: Float, quarter: Int): Pair<Float, Float> = when (quarter and 3) {
        1 -> (1f - y) to x
        2 -> (1f - x) to (1f - y)
        3 -> y to (1f - x)
        else -> x to y
    }

    /** The pen's width as a share of the signature's upright height. */
    val penShare: Double get() = com.cairnlabs.core.scan.PageMarks.PEN.toDouble()

    fun pickMark(index: Int) {
        markPicked = if (index in marksNow.indices) index else -1
        justSigned = false
    }

    fun chooseBlackOut() {
        blackOut = true
        markPicked = -1
    }

    private var markFrom: MarkBox? = null
    private var marksBefore: List<PageMark>? = null
    private var liveIndex = -1

    /** A drag begins: on mark [index], or on none (-1) to make a new black box. False if it would do nothing. */
    fun beginMark(index: Int, x: Double, y: Double): Boolean {
        marksBefore = marksNow
        if (index in marksNow.indices) {
            liveIndex = index
            markFrom = marksNow[index].box
            return true
        }
        if (!blackOut) {
            marksBefore = null
            return false
        }
        val at = MarkBox(x.toFloat(), y.toFloat(), x.toFloat(), y.toFloat())
        markFrom = at
        marksNow = marksNow + PageMark.Hide(at.normalised())
        liveIndex = marksNow.lastIndex
        return true
    }

    /** The new box's far corner is now at ([x], [y]). */
    fun stretchMark(x: Double, y: Double) {
        val from = markFrom ?: return
        setLive(MarkBox(from.l, from.t, x.toFloat(), y.toFloat()).normalised())
    }

    /** The mark moved by ([dx], [dy]) since the drag began. */
    fun moveMark(dx: Double, dy: Double) {
        val from = markFrom ?: return
        setLive(from.moved(dx.toFloat(), dy.toFloat()))
    }

    /** The mark's corner [corner] (0 top left, clockwise) pulled to ([x], [y]). */
    fun resizeMark(corner: Int, x: Double, y: Double) {
        val from = markFrom ?: return
        val mark = marksNow.getOrNull(liveIndex) ?: return
        val aspect = (mark as? PageMark.Sign)?.let { if (it.quarter and 1 == 0) it.signature.aspect else 1f / it.signature.aspect }
        val shown = model.preview
        setLive(resizedBox(from, corner, x.toFloat(), y.toFloat(), aspect, shown?.width ?: 1, shown?.height ?: 1))
    }

    private fun setLive(box: MarkBox) {
        marksNow = marksNow.mapIndexed { i, m -> if (i == liveIndex) m.withBox(box) else m }
    }

    /** The finger lifted: the change is kept (and can be undone), or a box too small to be one is dropped. */
    fun finishMark() {
        val before = marksBefore ?: return
        val made = marksNow.size > before.size
        val box = marksNow.getOrNull(liveIndex)?.box
        val small = made && (box == null || box.width < com.cairnlabs.core.ui.MARK_MIN || box.height < com.cairnlabs.core.ui.MARK_MIN)
        val next = if (small) before else marksNow
        val at = liveIndex
        marksBefore = null
        markFrom = null
        liveIndex = -1
        marksNow = before
        if (small) return
        change(next)
        markPicked = at
        justSigned = false
    }

    /** The touch was taken away (a call, the lock): the marks are as they were. */
    fun cancelMark() {
        marksBefore?.let { marksNow = it }
        marksBefore = null
        markFrom = null
        liveIndex = -1
    }

    private fun change(next: List<PageMark>) {
        if (next == marksNow) return
        history = (history + listOf(marksNow)).takeLast(UNDO_MOST)
        marksNow = next
        model.setMarks(next)
    }

    fun undoMark() {
        val back = history.lastOrNull() ?: return
        history = history.dropLast(1)
        marksNow = back
        model.setMarks(back)
        markPicked = -1
    }

    fun deleteMark() {
        val at = markPicked
        if (at !in marksNow.indices) return
        markPicked = -1
        change(marksNow.filterIndexed { i, _ -> i != at })
    }

    /** The signature already drawn for this scan, placed again. False when there is none: Swift opens the pad. */
    fun placeSignature(): Boolean {
        val signature = model.signature ?: return false
        place(signature)
        return true
    }

    private fun place(signature: Signature) {
        val shown = model.preview
        change(marksNow + PageMark.Sign(signature, signatureBox(signature.aspect, shown?.width ?: 1, shown?.height ?: 1)))
        markPicked = marksNow.lastIndex
        justSigned = true
        blackOut = false
    }

    val signTitle: String get() = com.cairnlabs.core.ui.SIGN_TITLE
    val signLine: String get() = com.cairnlabs.core.ui.SIGN_LINE

    /** The pad's strokes, in its own points, kept here so they can be zeroed (rule 2's care, P34 Q5). */
    private val padStrokes = ArrayList<FloatArray>()
    private var padCount = 0
    private var padCurrent = FloatArray(PAD_CHUNK)

    fun beginStroke(x: Double, y: Double) {
        padCount = 0
        addToStroke(x, y)
    }

    fun addToStroke(x: Double, y: Double) {
        if (padCount + 2 > padCurrent.size) {
            val longer = padCurrent.copyOf(padCurrent.size * 2)
            padCurrent.fill(0f)
            padCurrent = longer
        }
        padCurrent[padCount++] = x.toFloat()
        padCurrent[padCount++] = y.toFloat()
    }

    fun endStroke() {
        if (padCount >= 2) padStrokes += padCurrent.copyOf(padCount)
        padCurrent.fill(0f)
        padCount = 0
    }

    /** Clear, and what the pad does as it closes. */
    fun clearPad() {
        padStrokes.forEach { it.fill(0f) }
        padStrokes.clear()
        padCurrent.fill(0f)
        padCount = 0
    }

    /** Use: the strokes become this scan's signature, placed on the page. [pen] is the pen's width on the pad. */
    fun usePad(pen: Double) {
        endStroke()
        val made = Signature.fromDrawing(padStrokes, pen.toFloat())
        clearPad()
        if (made != null) {
            model.useSignature(made)
            place(made)
        }
    }

    // ---- Save -------------------------------------------------------------------------------------------------

    val forNote: Boolean get() = model.forNote
    val asPhotos: Boolean get() = model.format == ScanFormat.PHOTOS
    val saveTitle: String get() = com.cairnlabs.core.ui.saveTitle(model.format)
    val saveLine: String get() = com.cairnlabs.core.ui.saveSubtitle(model.session.pages.size).replace("this phone", "this iPhone")

    fun chooseFormat(photos: Boolean) = model.chooseFormat(if (photos) ScanFormat.PHOTOS else ScanFormat.PDF)

    val name: String get() = model.name

    fun rename(text: String) = model.rename(text)

    /** Files itself first, then its folders. */
    val folders: List<IosScanFolder> get() = listOf(IosScanFolder("", "Files")) + model.folders.map { IosScanFolder(it.id.toHex(), it.name) }
    val folderKey: String get() = model.folderId?.toHex().orEmpty()
    val folderFailed: Boolean get() = model.folderFailed

    fun chooseFolder(key: String) = model.chooseFolder(model.folders.firstOrNull { it.id.toHex() == key }?.id)

    /** Why the name cannot be used, or null once the folder is being made. */
    fun addFolder(name: String): String? = model.createFolder(name)?.let(AlbumNames::message)

    val qualityNames: List<String> get() = ScanQuality.entries.map { it.label }
    val qualityIndex: Int get() = model.quality.ordinal
    val qualityLine: String get() = com.cairnlabs.core.ui.QUALITY_LINE

    fun chooseQuality(index: Int) {
        ScanQuality.entries.getOrNull(index)?.let(model::chooseQuality)
    }

    val watermarkTitle: String get() = com.cairnlabs.core.ui.WATERMARK_TITLE
    val watermarkDetail: String get() = com.cairnlabs.core.ui.WATERMARK_DETAIL
    val watermarkSavedLine: String get() = com.cairnlabs.core.ui.WATERMARK_SAVED_LINE
    val watermark: String? get() = model.watermark
    val watermarkDefault: String get() = ScanWatermark.DEFAULT
    val watermarkMost: Int get() = ScanWatermark.MAX

    /** The words on every page; null or blank for none. */
    fun chooseWatermark(words: String?) = model.chooseWatermark(words)

    /** Some pages were saved as photos and some were not. */
    val partialText: String? get() = model.partial?.text

    fun save() = model.save()

    val errorTitle: String get() = "Couldn't Save the Doc Scan"
    val error: String? get() = model.error

    fun dismissError() = model.dismissError()

    val largeTitle: String get() = "This Doc Scan Is Large"
    val largeText: String?
        get() = model.largeWarning?.let { mb ->
            "The PDF will be about $mb MB, and making it needs a lot of memory, so it may fail on this iPhone. " +
                "Standard quality and Black and white pages are much smaller. Save it anyway?"
        }

    fun confirmLarge() = model.confirmLarge()

    fun dismissLarge() = model.dismissLargeWarning()

    val sealingTitle: String get() = com.cairnlabs.core.ui.sealingTitle(model.session.pages.size)
    val sealingText: String get() = com.cairnlabs.core.ui.sealingText(model.format)

    // ---- Saved ------------------------------------------------------------------------------------------------

    val savedPhotos: Boolean get() = model.saved?.photos == true
    val savedPlace: String get() = com.cairnlabs.core.ui.savedPlace(model.forNote, model.saved?.folderName, savedPhotos)
    val savedName: String
        get() = model.saved?.let { if (it.photos) com.cairnlabs.core.ui.photosLabel(it.pages) else com.cairnlabs.core.files.displayName(it.name) }.orEmpty()
    val savedMeta: String
        get() = model.saved?.let { if (it.photos) com.cairnlabs.core.ui.fileSize(it.bytes) else com.cairnlabs.core.ui.savedMeta(it.pages, it.bytes) }.orEmpty()

    fun openSaved() = handoff.finish(model.saved?.item)

    fun doneSaved() = handoff.finish(null)

    fun scanAnother() = model.scanAnother()

    internal fun close() {
        endMarkup()
        clearPad()
        offered = emptyMap()
    }

    private fun picture(image: ScanImage?): UIImage? = (image as? IosScanImage)?.takeIf { !it.isWiped }?.image

    private companion object {
        const val PAD_CHUNK = 512
    }
}
