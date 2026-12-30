package com.cairnlabs.core.quality

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.awayItems
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.GalleryOrder
import com.cairnlabs.core.viewer.PageState

/** One photo as it is on this phone, opened in memory. [close] wipes it. */
interface OriginalPicture<out T> {
    val state: PageState<T>
    fun close()
}

/** What a smaller level would make of the photo on screen. */
data class LevelSize(val bytes: Long, val width: Int, val height: Int, val asItIs: Boolean)

/** Every photo among [items], in albums or not, newest first: what the page can show. */
fun qualityPhotos(items: List<ItemV2>): List<ItemV2> =
    items.filter { it.mediaType == ItemV2.MEDIA_PHOTO }.sortedByDescending { GalleryOrder.dateOf(it) }

/** [qualityPhotos] of [vault], without those only in a backup (§8.4): none of them can be shown or tried. */
fun qualityPhotos(vault: UnlockedVaultV2): List<ItemV2> {
    val away = vault.awayItems()
    return qualityPhotos(vault.items.filter { it.id !in away })
}

/** The albums that hold one of [photos], in the Albums page's order (newest album first). Never a Files folder. */
fun qualityAlbums(albums: List<Album>, photos: List<ItemV2>): List<Album> {
    val used = photos.flatMapTo(HashSet()) { it.albumIds }
    return albums.filter { !it.forFiles && it.id in used }
        .sortedWith(compareByDescending<Album> { it.createdAt }.thenBy { it.id.toHex() })
}

/** The grid of "Choose another photo": one album's photos or all ([albumId] null), by date or by size. */
fun qualityGrid(photos: List<ItemV2>, albumId: ObjectId?, largest: Boolean): List<ItemV2> {
    val shown = if (albumId == null) photos else photos.filter { albumId in it.albumIds }
    return if (largest) shown.sortedByDescending { it.plaintextSize } else shown
}

private val LOSSY = setOf("image/jpeg", "image/jpg", "image/pjpeg", "image/heic", "image/heif", "image/avif")

/**
 * Which of [photos] to try for the first picture, best first: a photo likely to show a clear difference. Of the types
 * that get a copy, JPEG, HEIC, HEIF and AVIF come before PNG and WebP, and the largest file first. Photos over 60
 * megapixels are slow, so they are left out unless there is no other.
 */
fun firstPhotoCandidates(photos: List<ItemV2>): List<ItemV2> {
    val compressible = photos.filter { PhotoQuality.copies(it.mimeType) }
    val quick = compressible.filter { it.width.toLong() * it.height.toLong() <= DriveQualityModel.SLOW_PIXELS }
    return quick.ifEmpty { compressible }
        .sortedWith(compareBy<ItemV2> { if (it.mimeType.lowercase() in LOSSY) 0 else 1 }.thenByDescending { it.plaintextSize })
        .take(DriveQualityModel.TRIES)
}

/**
 * P36.18: the state of the page "Photo quality on Drive". Main thread.
 *
 * One request runs at a time, so at most one full-size copy is made beyond the one shown. A result for a photo that
 * is no longer chosen is wiped and dropped; every JPEG is wiped as soon as it has been read.
 */
class DriveQualityModel<T>(
    /** The vault's own photos, newest first. */
    val photos: List<ItemV2>,
    start: PhotoQuality,
    private val openOriginal: (ItemV2) -> OriginalPicture<T>,
    /** The photo as Drive would get it; null when it goes as it is. The JPEG is this model's to wipe. */
    private val atQuality: (ItemV2, PhotoQuality, (EditedPhoto?) -> Unit) -> Unit,
    /**
     * Reads a JPEG off the main thread and answers on it, always; null when it cannot. The picture is this model's to
     * close, which erases it.
     */
    private val decode: (ByteArray, (ThumbnailLease<T>?) -> Unit) -> Unit,
    private val locked: () -> Boolean,
) {
    var selected by mutableStateOf(start)
        private set

    /** The photo on the page; null with no photo. While the first one is looked for, the first candidate. */
    var item by mutableStateOf<ItemV2?>(null)
        private set

    var original by mutableStateOf<OriginalPicture<T>?>(null)
        private set

    /** The one smaller copy held, and its level. Erased once another takes its place. */
    var copy by mutableStateOf<Pair<PhotoQuality, ThumbnailLease<T>>?>(null)
        private set

    val sizes = mutableStateMapOf<PhotoQuality, LevelSize>()

    /** Levels whose copy was made but could not be read. */
    private val unreadable = mutableStateMapOf<PhotoQuality, Boolean>()

    /** Still looking for a first photo that shows a clear difference ([firstPhotoCandidates]). */
    var searching by mutableStateOf(false)
        private set

    private val candidates = firstPhotoCandidates(photos)
    private var candidate = 0

    /** The tried candidate that saved the most, should none save enough, and the part of it saved. */
    private var best: ItemV2? = null
    private var bestSaved = 0.0
    private var epoch = 0
    private var busy = false
    private var closed = false

    init {
        if (photos.isNotEmpty()) {
            if (candidates.isEmpty()) {
                choose(photos.first())
            } else {
                searching = true
                // Its picture shows while the copies are made.
                show(candidates.first())
                pump()
            }
        }
    }

    /** The level's copy cannot be shown. */
    fun cannotShow(quality: PhotoQuality): Boolean = unreadable[quality] == true

    /** The picture for [selected]; while its copy is made, the one already there stays. */
    fun picture(): T? {
        val own = (original?.state as? PageState.Shown)?.image
        val asItIs = selected == PhotoQuality.ORIGINAL || sizes[selected]?.asItIs == true
        val made = copy?.second?.value
        return if (asItIs) own ?: made else made ?: own
    }

    /** The selected level is still being made. */
    val working: Boolean
        get() = item != null && selected != PhotoQuality.ORIGINAL && sizes[selected]?.asItIs != true &&
            copy?.first != selected && !cannotShow(selected)

    fun select(quality: PhotoQuality) {
        if (closed) return
        selected = quality
        pump()
    }

    fun choose(next: ItemV2) {
        if (closed) return
        searching = false
        if (item?.id == next.id) return
        drop()
        show(next)
        pump()
    }

    private fun show(next: ItemV2) {
        item = next
        original = openOriginal(next)
    }

    /** The search ended on [next]; the picture already there stays if it is the same photo. */
    private fun settle(next: ItemV2) {
        searching = false
        if (item?.id == next.id) return
        original?.close()
        show(next)
    }

    /** The page closed or the vault locked: every picture is let go, and nothing more is shown. */
    fun close() {
        if (closed) return
        closed = true
        searching = false
        drop()
    }

    private fun drop() {
        epoch++
        copy?.second?.close()
        copy = null
        sizes.clear()
        unreadable.clear()
        original?.close()
        original = null
        item = null
    }

    private fun pump() {
        if (closed || busy || locked()) return
        val target: ItemV2
        val level: PhotoQuality
        if (searching) {
            target = candidates[candidate]
            // Saver is the smallest: a photo it cannot make much smaller, High cannot either.
            level = PhotoQuality.SAVER
        } else {
            target = item ?: return
            level = when {
                working -> selected
                else -> LEVELS.firstOrNull { it !in sizes } ?: return
            }
        }
        busy = true
        val asked = epoch
        val looking = searching
        atQuality(target, level) { made -> arrived(asked, looking, target, level, made) }
    }

    private fun arrived(asked: Int, looking: Boolean, target: ItemV2, level: PhotoQuality, made: EditedPhoto?) {
        made?.thumbnail?.let { VaultCrypto.wipe(it) }
        if (closed || asked != epoch || looking != searching || locked()) {
            made?.let { VaultCrypto.wipe(it.jpeg) }
            busy = false
            pump()
            return
        }
        if (looking) {
            val saved = if (made == null || target.plaintextSize <= 0) 0.0 else 1.0 - made.jpeg.size.toDouble() / target.plaintextSize
            // In whole bytes: exactly a fifth smaller counts.
            val clear = made != null && made.jpeg.size * 100L <= target.plaintextSize * (100 - CLEAR_SAVING_PERCENT)
            if (made == null || !clear) {
                if (made != null) VaultCrypto.wipe(made.jpeg)
                if (saved > bestSaved) {
                    best = target
                    bestSaved = saved
                }
                busy = false
                candidate++
                if (candidate >= candidates.size) settle(best ?: photos.first())
                pump()
                return
            }
            settle(target)
        }
        if (made == null) {
            sizes[level] = LevelSize(target.plaintextSize, target.width.toInt(), target.height.toInt(), asItIs = true)
            busy = false
            pump()
            return
        }
        sizes[level] = LevelSize(made.jpeg.size.toLong(), made.width, made.height, asItIs = false)
        if (level != selected) {
            VaultCrypto.wipe(made.jpeg)
            busy = false
            pump()
            return
        }
        val now = epoch
        decode(made.jpeg) { image ->
            VaultCrypto.wipe(made.jpeg)
            busy = false
            if (closed || now != epoch || locked()) {
                image?.close()
            } else if (image == null) {
                unreadable[level] = true
            } else {
                val before = copy?.second
                copy = level to image
                before?.close()
            }
            pump()
        }
    }

    companion object {
        /** How many candidates are tried for the first picture, before the best of them or the newest is taken. */
        const val TRIES = 6

        /** A candidate is taken at once when its copy is at least this much smaller. */
        const val CLEAR_SAVING_PERCENT = 20L
        const val SLOW_PIXELS = 60_000_000L
        private val LEVELS = listOf(PhotoQuality.HIGH, PhotoQuality.SAVER)
    }
}
