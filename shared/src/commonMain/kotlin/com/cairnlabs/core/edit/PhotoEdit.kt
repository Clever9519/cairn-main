package com.cairnlabs.core.edit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.ItemOnlyInBackupException
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.isOnlyViewed
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.limits.ItemAllowance
import com.cairnlabs.core.limits.LimitKind
import com.cairnlabs.core.io.ByteSource
import kotlin.math.abs
import kotlin.math.roundToInt

/** The crop shapes offered (P16.7, overnight plan decision 8). */
enum class CropAspect(val label: String) {
    FREE("Free"),
    SQUARE("1:1"),
    FOUR_THREE("4:3"),
    SIXTEEN_NINE("16:9"),
    ;

    /**
     * Width over height for a picture [width] × [height] as shown: 4:3 and
     * 16:9 follow the picture's own shape (3:4 for a tall one). Null: free.
     */
    fun ratioFor(width: Float, height: Float): Float? = when (this) {
        FREE -> null
        SQUARE -> 1f
        FOUR_THREE -> if (width >= height) 4f / 3f else 3f / 4f
        SIXTEEN_NINE -> if (width >= height) 16f / 9f else 9f / 16f
    }
}

/** A rectangle in fractions of the picture, 0..1 on each axis. */
data class NormRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    companion object {
        val FULL = NormRect(0f, 0f, 1f, 1f)
    }
}

/** A rectangle in pixels. */
data class PixelRect(val left: Int, val top: Int, val width: Int, val height: Int)

/** What the crop frame's drag grabbed. */
enum class CropHandle { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT, MOVE }

/**
 * The geometry of crop and rotate (P16.7), apart from any image, so the JVM
 * tests reach it. "Oriented" means as the photo is normally shown (its EXIF
 * orientation applied); "shown" means after the owner's rotation; "raw" means
 * the pixels as stored, before EXIF orientation.
 */
object CropMath {
    /** The smallest crop side, as a fraction of the picture's side. */
    const val MIN_SIDE = 0.08f

    /** The size of a [width] × [height] picture after [rotation] (0, 90, 180, 270, clockwise). */
    fun shownSize(width: Float, height: Float, rotation: Int): Pair<Float, Float> =
        if (rotation % 180 == 0) width to height else height to width

    /** The largest centred rectangle of [aspect] in a [width] × [height] picture; the whole picture when free. */
    fun centered(aspect: CropAspect, width: Float, height: Float): NormRect {
        val ratio = aspect.ratioFor(width, height) ?: return NormRect.FULL
        val pictureRatio = width / height
        return if (ratio >= pictureRatio) {
            val h = pictureRatio / ratio // as a fraction of the height
            NormRect(0f, (1 - h) / 2, 1f, (1 + h) / 2)
        } else {
            val w = ratio / pictureRatio
            NormRect((1 - w) / 2, 0f, (1 + w) / 2, 1f)
        }
    }

    /**
     * Point (u, v) of a picture shown turned [rotation] degrees clockwise, as a
     * point of the picture before the turn.
     */
    fun unrotatePoint(u: Float, v: Float, rotation: Int): Pair<Float, Float> = when (norm(rotation)) {
        90 -> v to 1 - u
        180 -> 1 - u to 1 - v
        270 -> 1 - v to u
        else -> u to v
    }

    /** [rect], drawn on the picture turned [rotation] clockwise, as a rectangle of the picture before the turn. */
    fun unrotate(rect: NormRect, rotation: Int): NormRect {
        val (u1, v1) = unrotatePoint(rect.left, rect.top, rotation)
        val (u2, v2) = unrotatePoint(rect.right, rect.bottom, rotation)
        return NormRect(minOf(u1, u2), minOf(v1, v2), maxOf(u1, u2), maxOf(v1, v2))
    }

    /**
     * [rect] in the oriented picture, as a rectangle of the raw pixels. The
     * oriented picture is the raw one turned [exifRotation] clockwise and then,
     * if [mirror], flipped left to right (as `AndroidThumbnails.orientationMatrix`).
     */
    fun orientedToRaw(rect: NormRect, exifRotation: Int, mirror: Boolean): NormRect {
        val unflipped = if (mirror) NormRect(1 - rect.right, rect.top, 1 - rect.left, rect.bottom) else rect
        return unrotate(unflipped, exifRotation)
    }

    /** [rect] in pixels of a [width] × [height] picture, at least 1 × 1 and inside it. */
    fun toPixels(rect: NormRect, width: Int, height: Int): PixelRect {
        val left = (rect.left * width).roundToInt().coerceIn(0, width - 1)
        val top = (rect.top * height).roundToInt().coerceIn(0, height - 1)
        val right = (rect.right * width).roundToInt().coerceIn(left + 1, width)
        val bottom = (rect.bottom * height).roundToInt().coerceIn(top + 1, height)
        return PixelRect(left, top, right - left, bottom - top)
    }

    /** [rect] moved by ([du], [dv]) without leaving the picture. */
    fun move(rect: NormRect, du: Float, dv: Float): NormRect {
        val dx = du.coerceIn(-rect.left, 1 - rect.right)
        val dy = dv.coerceIn(-rect.top, 1 - rect.bottom)
        return NormRect(rect.left + dx, rect.top + dy, rect.right + dx, rect.bottom + dy)
    }

    /**
     * [rect] after its [handle] corner is dragged by ([du], [dv]) in fractions,
     * on a picture shown at [width] × [height]. The opposite corner stays put.
     * With [aspect] other than free, the shape is kept: the width follows the
     * drag and the height follows the width. Never smaller than [MIN_SIDE],
     * never outside the picture.
     */
    fun drag(rect: NormRect, handle: CropHandle, du: Float, dv: Float, aspect: CropAspect, width: Float, height: Float): NormRect {
        if (handle == CropHandle.MOVE) return move(rect, du, dv)
        val right = handle == CropHandle.TOP_RIGHT || handle == CropHandle.BOTTOM_RIGHT
        val bottom = handle == CropHandle.BOTTOM_LEFT || handle == CropHandle.BOTTOM_RIGHT
        val anchorU = if (right) rect.left else rect.right
        val anchorV = if (bottom) rect.top else rect.bottom
        val cornerU = (if (right) rect.right else rect.left) + du
        val cornerV = (if (bottom) rect.bottom else rect.top) + dv
        // Room from the anchor towards the dragged corner.
        val roomU = if (right) 1 - anchorU else anchorU
        val roomV = if (bottom) 1 - anchorV else anchorV
        var w = (if (right) cornerU - anchorU else anchorU - cornerU).coerceIn(MIN_SIDE, roomU)
        var h = (if (bottom) cornerV - anchorV else anchorV - cornerV).coerceIn(MIN_SIDE, roomV)
        aspect.ratioFor(width, height)?.let { ratio ->
            // ratio is in pixels: w_px / h_px = ratio, so h = w * width / (ratio * height) in fractions.
            val perW = width / (ratio * height)
            h = w * perW
            if (h > roomV) {
                h = roomV
                w = h / perW
            }
            if (h < MIN_SIDE) {
                h = MIN_SIDE
                w = h / perW
            }
            if (w < MIN_SIDE) {
                w = MIN_SIDE
                h = w * perW
            }
        }
        val l = if (right) anchorU else anchorU - w
        val t = if (bottom) anchorV else anchorV - h
        return NormRect(l, t, l + w, t + h)
    }

    /** Whether [a] and [b] are the same to within a hair: a crop dragged back to where it was is no crop. */
    fun same(a: NormRect, b: NormRect): Boolean =
        abs(a.left - b.left) < 1e-3f && abs(a.top - b.top) < 1e-3f && abs(a.right - b.right) < 1e-3f && abs(a.bottom - b.bottom) < 1e-3f

    private fun norm(rotation: Int): Int = ((rotation % 360) + 360) % 360
}

/**
 * A box drawn over part of a photo before it is saved or shared (private gallery, "Blur faces before sharing": the
 * hand-drawn cover, built on Owner's go-ahead of 2026-12-23, awaiting his check). [coarse] false: a solid block, which
 * nothing can read back. True: coarse pixels, offered "for faces" only, since blurred or pixelated text can sometimes be
 * read again.
 */
data class Cover(val rect: NormRect, val coarse: Boolean)

/** Where covers go (private gallery). Boxes are drawn on the picture as shown: turned, before the crop. */
object CoverMath {
    /** A box smaller than this, as a fraction of the picture's side, is a tap, not a box. */
    const val MIN_SIDE = 0.02f

    /** The box from two corners the finger went between, kept inside the picture; null when it is too small. */
    fun between(u1: Float, v1: Float, u2: Float, v2: Float): NormRect? {
        val l = minOf(u1, u2).coerceIn(0f, 1f)
        val r = maxOf(u1, u2).coerceIn(0f, 1f)
        val t = minOf(v1, v2).coerceIn(0f, 1f)
        val b = maxOf(v1, v2).coerceIn(0f, 1f)
        return if (r - l < MIN_SIDE || b - t < MIN_SIDE) null else NormRect(l, t, r, b)
    }

    /** [rect] after the picture is turned a quarter clockwise. */
    fun turnQuarter(rect: NormRect): NormRect = NormRect(1 - rect.bottom, rect.left, 1 - rect.top, rect.right)

    /**
     * [covers] as parts of the saved picture, which is [crop] of the picture as shown: each box is cut to the crop and
     * measured from it. A box wholly outside the crop is left out.
     */
    fun inCrop(covers: List<Cover>, crop: NormRect): List<Cover> = covers.mapNotNull { c ->
        val l = maxOf(c.rect.left, crop.left)
        val t = maxOf(c.rect.top, crop.top)
        val r = minOf(c.rect.right, crop.right)
        val b = minOf(c.rect.bottom, crop.bottom)
        if (r <= l || b <= t || crop.width <= 0f || crop.height <= 0f) {
            null
        } else {
            Cover(
                NormRect((l - crop.left) / crop.width, (t - crop.top) / crop.height, (r - crop.left) / crop.width, (b - crop.top) / crop.height),
                c.coarse,
            )
        }
    }

    /** The side of one coarse pixel for a box [w] x [h] pixels: about 10 across its shorter side, never under 8. */
    fun blockSide(w: Int, h: Int): Int = maxOf(8, minOf(w, h) / 10)
}

/** The edited photo, ready to store. [jpeg] is plaintext: the caller wipes it. */
class EditedPhoto(val jpeg: ByteArray, val thumbnail: ByteArray?, val width: Int, val height: Int)

/** An edit that cannot be made, with the reason to show. */
class EditRefusedException(message: String) : Exception(message)

/**
 * Makes the edited JPEG of [item] (P16.7): [crop] is in the oriented picture,
 * then the result is turned [rotation] clockwise. Worker thread. Throws
 * [EditRefusedException] with a reason to show when it cannot.
 */
fun interface PhotoRenderer {
    /** [covers] are measured on the saved picture itself (after the crop and the turn): [CoverMath.inCrop]. */
    fun render(vault: UnlockedVaultV2, item: ItemV2, crop: NormRect, rotation: Int, covers: List<Cover>): EditedPhoto
}

/** An edited copy was saved, but the original could not be deleted. Both are in the vault. */
class ReplaceIncompleteException(val saved: ItemV2, cause: Throwable) : Exception("the original could not be deleted", cause)

/**
 * Stores an edit (P16.7, decision 8). The new item takes the original's date
 * taken, albums, favourite and note (P16.3), and with Replace the auto-delete timer (P18.9). **Replace adds the new item first, then moves the
 * original to Recently deleted**, so a crash between the two leaves both, never neither; a
 * replace also moves an album cover to the new item.
 */
object PhotoEditSaver {
    fun save(vault: UnlockedVaultV2, given: ItemV2, edited: EditedPhoto, now: Long, replace: Boolean): ItemV2 {
        // As the vault has it now: albums may have changed since the screen read it.
        val original = vault.manifest.items.firstOrNull { it.id == given.id } ?: given
        val added = vault.addItem(
            NewItemV2(
                ItemV2.MEDIA_PHOTO,
                "image/jpeg",
                createdAt = original.createdAt,
                addedAt = now,
                width = edited.width.toLong(),
                height = edited.height.toLong(),
                // A new picture: nothing of the original's metadata, location included.
                modifiedOnImport = true,
                // P18.9 fix round (I2): Replace puts the edit where the original was, so the owner's auto-delete timer
                // goes with it, in the same commit as the item. A copy keeps no timer: the original keeps its own.
                deleteAfter = if (replace && original.hasTimer) original.deleteAfter else 0,
            ),
            bytes(edited.jpeg),
            edited.thumbnail,
        )
        // Before the albums and the Replace move, so a crash after this still leaves a copy that carries both.
        if (original.favourite) vault.setFavourite(added.id, true)
        if (original.caption.isNotEmpty()) vault.setCaption(added.id, original.caption)
        for (albumId in original.albumIds) vault.addToAlbum(albumId, listOf(added.id))
        if (!replace) return fresh(vault, added)
        try {
            for (album in vault.manifest.albums) {
                if (album.coverItemId == original.id) vault.setAlbumCover(album.id, added.id)
            }
            vault.moveToRecentlyDeleted(listOf(original.id), now)
        } catch (e: Exception) {
            throw ReplaceIncompleteException(fresh(vault, added), e)
        }
        return fresh(vault, added)
    }

    /** [item] as the vault has it now, with its albums. */
    private fun fresh(vault: UnlockedVaultV2, item: ItemV2): ItemV2 =
        vault.manifest.items.firstOrNull { it.id == item.id } ?: item

    private fun bytes(data: ByteArray): ByteSource {
        var at = 0
        return ByteSource { into ->
            if (at >= data.size) return@ByteSource -1
            val n = minOf(into.size, data.size - at)
            data.copyInto(into, 0, at, at + n)
            at += n
            n
        }
    }
}

/**
 * The edit screen's state (P16.7). The picture is [orientedWidth] ×
 * [orientedHeight] as normally shown (only the shape matters here). Public
 * calls on the main thread; the render and the save on [worker].
 */
class PhotoEditModel(
    private val vault: UnlockedVaultV2,
    val item: ItemV2,
    private val orientedWidth: Float,
    private val orientedHeight: Float,
    private val renderer: PhotoRenderer,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    private val now: () -> Long,
    /** The free limits (Phase 11 §4.2): a copy is a new photo; Replace the original is never limited. */
    private val allowance: ItemAllowance? = null,
    /** After a save, on the main thread, with the new item. */
    private val onSaved: (ItemV2) -> Unit,
) {
    /** Clockwise, 0, 90, 180 or 270. */
    var rotation by mutableStateOf(0)
        private set

    var aspect by mutableStateOf(CropAspect.FREE)
        private set

    /** The crop, in the picture as shown (after [rotation]). */
    var crop by mutableStateOf(NormRect.FULL)
        private set

    var busy by mutableStateOf(false)
        private set

    /** Boxes drawn over the picture, on the picture as shown (turned, before the crop). */
    var covers by mutableStateOf<List<Cover>>(emptyList())
        private set

    /** The Cover tool is open: a drag on the picture draws a box rather than moving the crop. */
    var covering by mutableStateOf(false)
        private set

    /** New boxes are coarse pixels ("for faces") rather than solid. */
    var coarse by mutableStateOf(false)
        private set

    /** Why the last save did not work, for one line on screen. */
    var error by mutableStateOf<String?>(null)
        private set

    /** The picture's shape as shown now, width to height. */
    val shownSize: Pair<Float, Float> get() = CropMath.shownSize(orientedWidth, orientedHeight, rotation)

    /** Something to save: turned, or cropped. */
    val changed: Boolean get() = rotation != 0 || !CropMath.same(crop, NormRect.FULL) || covers.isNotEmpty()

    /** The turn, crop and covers of the last save that stored the edit. */
    private var kept by mutableStateOf<Triple<Int, NormRect, List<Cover>>?>(null)

    /** Changes no save has stored: closing now would lose them (P21.5). */
    val unsaved: Boolean get() = changed &&
        kept?.let { (turn, frame, boxes) -> turn == rotation && CropMath.same(frame, crop) && boxes == covers } != true

    /** The covers as parts of the picture that would be saved now. */
    val coversInCrop: List<Cover> get() = CoverMath.inCrop(covers, crop)

    fun toggleCovering() {
        if (!busy) covering = !covering
    }

    fun selectCoarse(on: Boolean) {
        if (!busy) coarse = on
    }

    /** A box dragged between two points of the picture as shown; too small a drag adds nothing. */
    fun addCover(u1: Float, v1: Float, u2: Float, v2: Float) {
        if (busy) return
        val rect = CoverMath.between(u1, v1, u2, v2) ?: return
        covers = covers + Cover(rect, coarse)
    }

    fun undoCover() {
        if (!busy && covers.isNotEmpty()) covers = covers.dropLast(1)
    }

    /** Turns the picture a quarter clockwise; the crop starts again in the chosen shape. */
    fun rotateRight() {
        if (busy) return
        rotation = (rotation + 90) % 360
        // The boxes turn with the picture; the crop starts again.
        covers = covers.map { it.copy(rect = CoverMath.turnQuarter(it.rect)) }
        resetCrop()
    }

    fun selectAspect(next: CropAspect) {
        if (busy) return
        aspect = next
        resetCrop()
    }

    private fun resetCrop() {
        val (w, h) = shownSize
        crop = CropMath.centered(aspect, w, h)
    }

    /** The frame's [handle] dragged by ([du], [dv]), in fractions of the shown picture. */
    fun drag(handle: CropHandle, du: Float, dv: Float) {
        if (busy) return
        val (w, h) = shownSize
        crop = CropMath.drag(crop, handle, du, dv, aspect, w, h)
    }

    /** Back to the photo as it is. */
    fun reset() {
        if (busy) return
        rotation = 0
        aspect = CropAspect.FREE
        crop = NormRect.FULL
        covers = emptyList()
        error = null
    }

    /**
     * Set when a replace saved the edited copy but could not delete the
     * original: the screen shows [error], and [acknowledge] then closes it.
     */
    var savedAnyway by mutableStateOf<ItemV2?>(null)
        private set

    /**
     * P12.3b K2: a Replace stored the edit (the original is in Recently deleted, or, when that failed, still in the
     * vault beside it), so the editor saves nothing more and the screen closes (after [savedAnyway]'s message, if any).
     */
    var replaced by mutableStateOf(false)
        private set

    /** P12.3b K2: the edit on screen was just saved as a copy; the screen says so until the next change. */
    val savedAsCopy: Boolean get() = changed && !unsaved && !replaced

    fun dismissError() {
        error = null
    }

    /** After [savedAnyway]'s message: carries on as after a save. */
    fun acknowledge() {
        val saved = savedAnyway ?: return
        savedAnyway = null
        error = null
        onSaved(saved)
    }

    /**
     * Saves the edit as a new item, or in place of the original if [replace]
     * (the screen asks first, since the original then goes for good).
     */
    fun save(replace: Boolean) {
        // P12.3b K2: the edit on screen is saved once; after a Replace, nothing more.
        if (busy || !unsaved || savedAnyway != null || replaced) return
        // Refused, the edit stays on screen: Replace the original still saves it.
        val hold = if (replace || allowance == null) null else allowance.take(LimitKind.PHOTOS) ?: return
        busy = true
        error = null
        val frame = crop
        val cropInOriented = CropMath.unrotate(frame, rotation)
        val turn = rotation
        val boxes = covers
        val boxesInCrop = CoverMath.inCrop(boxes, frame)
        worker {
            var outcome: Result<ItemV2>
            if (vault.isLocked) {
                outcome = Result.failure(IllegalStateException("locked"))
            } else {
                outcome = runCatching {
                    // §26.14: here only to be looked at. An edit brings the photo back first (`CloudOpen.openToKeep`).
                    if (vault.isOnlyViewed(item.id)) throw ItemOnlyInBackupException()
                    val edited = renderer.render(vault, item, cropInOriented, turn, boxesInCrop)
                    try {
                        PhotoEditSaver.save(vault, item, edited, now(), replace)
                    } finally {
                        VaultCrypto.wipe(edited.jpeg)
                        edited.thumbnail?.let(VaultCrypto::wipe)
                    }
                }
            }
            main {
                hold?.invoke()
                busy = false
                val failure = outcome.exceptionOrNull()
                // A replace that could not delete the original still stored the edit.
                if (failure == null || failure is ReplaceIncompleteException) {
                    kept = Triple(turn, frame, boxes)
                    if (replace) replaced = true
                }
                when {
                    failure == null -> onSaved(outcome.getOrThrow())
                    vault.isLocked -> {} // the screen is gone
                    failure is ReplaceIncompleteException -> {
                        error = "The edited photo was saved, but the original could not be deleted. Both are in the vault."
                        savedAnyway = failure.saved
                    }
                    failure is EditRefusedException -> error = failure.message
                    else -> error = "The edit could not be saved. Try again."
                }
            }
        }
    }
}
