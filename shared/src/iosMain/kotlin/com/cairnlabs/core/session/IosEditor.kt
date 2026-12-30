package com.cairnlabs.core.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** One box of the Cover tool, in fractions of the picture as shown; [coarse]: coarse pixels, not solid. */
class IosCoverBox internal constructor(val left: Double, val top: Double, val right: Double, val bottom: Double, val coarse: Boolean)

/**
 * P33.10b: the crop and turn screen (boards "edit") on the shared `PhotoEditModel`, through plain values: the crop in
 * fractions of the picture as shown, the turn, the shape. Save writes a new JPEG with no metadata; Replace adds it and
 * moves the original to Recently Deleted (the screen asks twice first). Main thread.
 */
class IosEditor internal constructor() {
    internal lateinit var model: com.cairnlabs.core.edit.PhotoEditModel

    /** The new item's key once a save stored the edit, then Swift closes the screen. */
    var savedKey by mutableStateOf<String?>(null)
        private set

    internal fun saved(key: String) {
        savedKey = key
    }

    fun watched(): Any? {
        model.rotation
        model.aspect
        model.crop
        model.busy
        model.error
        model.savedAnyway
        model.replaced
        model.covers
        model.covering
        model.coarse
        savedKey
        return null
    }

    /** Clockwise: 0, 90, 180 or 270. */
    val rotation: Int get() = model.rotation

    /** 0 free, 1 square, 2 4:3, 3 16:9. */
    val aspectIndex: Int get() = model.aspect.ordinal

    val cropLeft: Double get() = model.crop.left.toDouble()
    val cropTop: Double get() = model.crop.top.toDouble()
    val cropRight: Double get() = model.crop.right.toDouble()
    val cropBottom: Double get() = model.crop.bottom.toDouble()

    /** The picture's shape as shown now (after the turn). */
    val shownWidth: Double get() = model.shownSize.first.toDouble()
    val shownHeight: Double get() = model.shownSize.second.toDouble()

    val busy: Boolean get() = model.busy
    val error: String? get() = model.error

    /** Turned or cropped. */
    val changed: Boolean get() = model.changed

    /** Changes no save has stored: Cancel asks first. */
    val unsaved: Boolean get() = model.unsaved

    /** A Replace stored the edit but the original could not be moved: [error] says so, then [acknowledge]. */
    val savedAnyway: Boolean get() = model.savedAnyway != null

    private var closed = false

    // ---- The Cover tool (Android's: hide parts of a photo) ---------------------------------

    /** The tool is open: a drag on the picture draws a box rather than moving the crop. */
    val covering: Boolean get() = model.covering

    /** New boxes are coarse pixels, "for faces", rather than solid. */
    val coarse: Boolean get() = model.coarse

    /** The boxes on the picture as shown (turned, before the crop), in fractions, oldest first. */
    val boxes: List<IosCoverBox>
        get() = model.covers.map { c ->
            IosCoverBox(c.rect.left.toDouble(), c.rect.top.toDouble(), c.rect.right.toDouble(), c.rect.bottom.toDouble(), c.coarse)
        }

    val canUndoCover: Boolean get() = model.covers.isNotEmpty() && !model.busy

    val coverTool: String get() = com.cairnlabs.core.ui.iphoneCase(com.cairnlabs.core.ui.COVER_TOOL)
    val coverSolid: String get() = com.cairnlabs.core.ui.iphoneCase(com.cairnlabs.core.ui.COVER_SOLID)
    /** "Pixelated", the word Owner approved for the iPhone's Cover tool, for Android's coarse pixels. */
    val coverPixelated: String get() = "Pixelated"
    val coverUndo: String get() = com.cairnlabs.core.ui.iphoneCase(com.cairnlabs.core.ui.COVER_UNDO)
    val coverHelp: String get() = com.cairnlabs.core.ui.COVER_HELP.replace("coarse pixels", "pixelated boxes")

    /** The words of the second question before Replace Original; with covers, what else is still there. */
    val replaceLine: String
        get() = com.cairnlabs.core.ui.GalleryWords.REPLACE_LINE +
            if (model.covers.isEmpty()) "" else " Until then, the photo without its covers is there too."

    fun toggleCovering() {
        if (!closed) model.toggleCovering()
    }

    fun selectCoarse(on: Boolean) {
        if (!closed) model.selectCoarse(on)
    }

    /** A box dragged between two points of the picture as shown, in fractions; too small a drag adds nothing. */
    fun addCover(u1: Double, v1: Double, u2: Double, v2: Double) {
        if (!closed) model.addCover(u1.toFloat(), v1.toFloat(), u2.toFloat(), v2.toFloat())
    }

    fun undoCover() {
        if (!closed) model.undoCover()
    }

    fun rotateRight() {
        if (!closed) model.rotateRight()
    }

    fun selectAspect(index: Int) {
        if (closed) return
        com.cairnlabs.core.edit.CropAspect.entries.getOrNull(index)?.let(model::selectAspect)
    }

    /** Handle 0 top left, 1 top right, 2 bottom left, 3 bottom right, 4 the whole frame; moved by fractions. */
    fun drag(handle: Int, du: Double, dv: Double) {
        if (closed) return
        val grabbed = com.cairnlabs.core.edit.CropHandle.entries.getOrNull(handle) ?: return
        model.drag(grabbed, du.toFloat(), dv.toFloat())
    }

    fun reset() {
        if (!closed) model.reset()
    }

    fun save(replace: Boolean) {
        if (!closed) model.save(replace)
    }

    fun dismissError() = model.dismissError()

    fun acknowledge() = model.acknowledge()

    /** The screen is gone: a save already running finishes, and nothing new starts. */
    fun close() {
        closed = true
    }
}
