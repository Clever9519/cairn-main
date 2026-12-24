package com.cairnlabs.core.scan

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.audio.AudioDays
import com.cairnlabs.core.camera.ScanFrame
import com.cairnlabs.core.camera.ScanTarget
import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.AlbumNames
import com.cairnlabs.core.limits.ItemAllowance
import com.cairnlabs.core.limits.LimitKind
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.ByteSource

/**
 * P32.3: photos from the phone's gallery for the open vault's scanner ("+" on the page stack). Only the open vault's
 * scanner has one: the locked scanner and "Make a scan" of a vault photo have none.
 */
interface ScanGallery {
    /**
     * Opens the system photo picker for up to [max] photos, in the order they are picked where the picker can keep
     * it, under rule 5's grace. [onResult] runs on the main thread.
     */
    fun pick(max: Int, onResult: (com.cairnlabs.core.imports.PickResult) -> Unit)

    /** One picked photo, read into memory, never a file; null if it cannot be read. On the scanner's thread. */
    fun read(handle: Any): ByteArray?

    /** The same, giving up when [stop] says the scan is over: a photo can take long to arrive (from iCloud, on iPhone). */
    fun read(handle: Any, stop: () -> Boolean): ByteArray? = read(handle)
}

/**
 * What a page is drawn from when the PDF is made: its picture, corners and clean-up as they were at Save, and (P34)
 * its black-out boxes and signature, burned in, and whether it is an ID card sheet that is already flat.
 */
class ScanPageSpec(
    val image: ScanImage,
    val quad: ScanQuad,
    val cleanUp: CleanUp,
    val marks: List<PageMark> = emptyList(),
    val flat: Boolean = false,
)

/**
 * The phone side of the scanner (P18.6): decoding, the perspective map and clean-up, and the PDF. Every call is on a
 * worker thread, and none of them writes a file: pictures stay bitmaps in memory and the PDF goes into a sink.
 * A call that finds a picture already wiped (the scan ended meanwhile) returns null or false.
 */
interface ScanPlatform {
    /** [jpeg] decoded, turned upright and shrunk to [ScanMath.HIGH_SIDE]. [jpeg] is wiped whatever happens. Null if it cannot be read. */
    fun decodeJpeg(jpeg: ByteArray): ScanImage?

    /** A photo of the open vault, decrypted in memory, decoded and shrunk the same way. Null if it cannot be read. */
    fun decodePhoto(vault: UnlockedVaultV2, item: ItemV2): ScanImage?

    /** A small copy of [image], [maxSide] on its long side, for the stack in the camera. Null if it cannot be made. */
    fun thumbnail(image: ScanImage, maxSide: Int): ScanImage?

    /**
     * The sheet inside [quad], mapped onto a page of its own shape (P20.3) whose long side is [longSide], with [cleanUp]
     * applied. P34: the edges trimmed and the border cleaned unless [flat] (an ID card sheet), then [marks] burned in.
     */
    fun render(
        image: ScanImage,
        quad: ScanQuad,
        cleanUp: CleanUp,
        longSide: Int,
        marks: List<PageMark> = emptyList(),
        flat: Boolean = false,
    ): ScanImage?

    /**
     * Every page, rendered one at a time with [longSide] on its long side, as one PDF into [sink]: JPEG pages at
     * [jpegQuality] (P34: 70 for Small), B&W pages as lossless grey PNG, and [watermark] on every page when given.
     * [stopped] is asked before each page and before the PDF is written: when it says true (the scan ended, or the
     * vault locked) this stops at once, erases what it made and returns false. False too if the PDF could not be made.
     */
    fun writePdf(
        pages: List<ScanPageSpec>,
        longSide: Int,
        sink: ByteSink,
        jpegQuality: Int,
        watermark: String?,
        stopped: () -> Boolean,
    ): Boolean

    /**
     * One page, rendered with [longSide] on its long side, as a photo with its JPEG thumbnail (P23.2): a JPEG, or for
     * B&W a lossless grey PNG (P34, [ScanPhoto.mimeType]). Null if it cannot be made.
     */
    fun photo(page: ScanPageSpec, longSide: Int): ScanPhoto?

    /**
     * P34: a small copy of [image], [maxSide] on its long side, as ARGB pixels for the page finder and Smart scan.
     * The caller zeroes it. Null where it cannot be made (then the page keeps the whole photo and the last look).
     */
    fun pixels(image: ScanImage, maxSide: Int): ScanArgb? = null

    /**
     * P34: an ID card's [front] and [back], each drawn from its corners and look, laid on one sheet
     * ([CardSheet.combine]). The caller owns the result. Null if it cannot be made.
     */
    fun cardSheet(front: ScanPageSpec, back: ScanPageSpec): ScanImage? = null

    /**
     * P34: the corner model, read from the app's own files into memory (never fetched); null if there is none here
     * (the JVM tests) or it fails, and the finder then uses its fallback. On iPhone the same model through Core ML, or
     * Apple's Vision in its place ([CornerNet.guess], P33.23). On the scanner's thread.
     */
    fun openCornerNet(): CornerNet? = null
}

/**
 * One scanned page as a photo, in memory only; [wipe] erases both pictures. [jpeg] holds the encoded page: a JPEG, or
 * since P34 a grey PNG for a B&W page, as [mimeType] says. The thumbnail is always a JPEG.
 */
class ScanPhoto(
    val jpeg: ByteArray,
    val thumbnail: ByteArray?,
    val width: Long,
    val height: Long,
    val mimeType: String = ScanModel.JPEG_MIME,
) {
    /** The file name's extension for [mimeType]. */
    val extension: String get() = if (mimeType == ScanModel.PNG_MIME) "png" else "jpg"

    fun wipe() {
        VaultCrypto.wipe(jpeg)
        thumbnail?.let(VaultCrypto::wipe)
    }
}

/**
 * A buffer for the PDF in fixed chunks of [CHUNK] bytes (review I1: a doubling array copies the whole PDF each time
 * it grows, which on the Java heap fails for a large one). Every chunk is wiped by [wipe].
 */
class WipingByteSink : ByteSink {
    private val parts = ArrayList<ByteArray>()
    var size: Long = 0
        private set

    /** The chunks, for the tests to hold and check after [wipe]. */
    internal val chunks: List<ByteArray> get() = parts

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        var from = offset
        var left = length
        while (left > 0) {
            val inLast = (size % CHUNK).toInt()
            if (inLast == 0 && size / CHUNK >= parts.size) parts += ByteArray(CHUNK)
            val room = CHUNK - inLast
            val n = minOf(room, left)
            bytes.copyInto(parts[(size / CHUNK).toInt()], inLast, from, from + n)
            size += n
            from += n
            left -= n
        }
    }

    /** The content, read in place (no copy). */
    fun source(): ByteSource {
        var at = 0L
        return ByteSource { into ->
            if (at >= size) return@ByteSource -1
            val chunk = parts[(at / CHUNK).toInt()]
            val inChunk = (at % CHUNK).toInt()
            val n = minOf(into.size.toLong(), size - at, (CHUNK - inChunk).toLong()).toInt()
            chunk.copyInto(into, 0, inChunk, inChunk + n)
            at += n
            n
        }
    }

    fun wipe() {
        for (part in parts) VaultCrypto.wipe(part)
        parts.clear()
        size = 0
    }

    companion object {
        const val CHUNK = 1 shl 20
    }
}

/**
 * Puts a finished scan into the vault, with `source` 5. Worker. As a PDF (P18.6, F6): one file with `page_count` set.
 * As photos (P23.2): one JPEG photo for each page.
 */
object ScanSaver {
    /** The longest name that can be typed on the Save page. (Not NAME_MAX: a C macro of that name breaks the iPhone header.) */
    const val MAX_NAME_CHARS = 80

    /** What a file name cannot hold, so the file exports safely. */
    private const val UNSAFE = "\\/:*?\"<>|"

    /**
     * "Scan 21 Nov 2026 14.05.pdf": the day and time in the phone's zone, no colon or comma, so it exports safely.
     * A scan attached to a note is named like this: its Save page asks for no name.
     */
    fun name(now: Long, offsetMs: Int): String =
        "Scan " + AudioDays.stamp(now, offsetMs).replace(",", "").replace(":", ".") + ".pdf"

    /** "Scan 21 Nov 2026": what the Save page's Name starts as (P21.34). */
    fun defaultName(now: Long, offsetMs: Int): String = "Scan " + AudioDays.stamp(now, offsetMs).substringBefore(",")

    /** The file name for what was [typed]: unsafe characters become spaces, a blank one is [defaultName], ".pdf" once. */
    fun fileName(typed: String, now: Long, offsetMs: Int): String {
        val safe = typed.map { if (it < ' ' || it == '\u007f' || it in UNSAFE) ' ' else it }.joinToString("")
        val clean = safe.replace(Regex(" +"), " ").trim()
        val stem = if (clean.endsWith(".pdf", ignoreCase = true)) clean.dropLast(4) else clean
        // No leading dot: some apps hide such a file.
        val base = stem.trim().trimStart('.').trim()
        return base.ifEmpty { defaultName(now, offsetMs) } + ".pdf"
    }

    /**
     * "Scan 21 Nov 2026 14.05 (1 of 3).jpg" for page [page] (from 1) of [pages]; a scan of one page has no count.
     * P34: [extension] "png" for a B&W page.
     */
    fun photoName(now: Long, offsetMs: Int, page: Int, pages: Int, extension: String = "jpg"): String {
        val stem = name(now, offsetMs).removeSuffix(".pdf")
        return if (pages == 1) "$stem.$extension" else "$stem ($page of $pages).$extension"
    }

    /** One page as a photo, dated [takenAt], as the [ScanPhoto.mimeType] it was made in (P34). The caller wipes [photo]. */
    fun savePhoto(vault: UnlockedVaultV2, photo: ScanPhoto, name: String, takenAt: Long): ItemV2 {
        var at = 0
        return vault.addItem(
            NewItemV2(
                mediaType = ItemV2.MEDIA_PHOTO,
                mimeType = photo.mimeType,
                createdAt = takenAt,
                addedAt = takenAt,
                width = photo.width,
                height = photo.height,
                originalName = name,
                source = ItemV2.SOURCE_SCANNER,
            ),
            ByteSource { into ->
                if (at >= photo.jpeg.size) return@ByteSource -1
                val n = minOf(into.size, photo.jpeg.size - at)
                photo.jpeg.copyInto(into, 0, at, at + n)
                at += n
                n
            },
            photo.thumbnail,
        )
    }

    fun save(vault: UnlockedVaultV2, pdf: WipingByteSink, pages: Int, name: String, now: Long): ItemV2 =
        vault.addItem(pdfItem(pages, name, now), pdf.source(), null)

    /** The record of a scan saved as a PDF (`source` 5, `page_count`); P34.5's combine and split add to it. */
    fun pdfItem(pages: Int, name: String, now: Long): NewItemV2 =
        NewItemV2(
            mediaType = ItemV2.MEDIA_FILE,
            mimeType = "application/pdf",
            createdAt = now,
            addedAt = now,
            originalName = name,
            source = ItemV2.SOURCE_SCANNER,
            pageCount = pages.toLong(),
        )
}

enum class ScanView { CORNERS, RESULT }

/**
 * Where the scanner is (P21.34, the Scan board). [CAMERA] is the camera under it; every other step covers it.
 * P34: [MARKUP] (black-out boxes and the signature) opens from [EDIT] and goes back to it.
 */
enum class ScanStep { CAMERA, PAGES, EDIT, MARKUP, SAVE, SEALING, SAVED }

/**
 * How much detail the PDF keeps: the long side each page is drawn at (P21.34), and the JPEG quality of its colour
 * pages. P34: Small (1,240 px, JPEG 70) is for sending.
 */
enum class ScanQuality(val label: String, val longSide: Int, val jpegQuality: Int = ScanPdfWriter.JPEG_QUALITY) {
    SMALL("Small", SMALL_SIDE, SMALL_JPEG_QUALITY),
    STANDARD("Standard", ScanMath.MAX_SIDE),
    HIGH("High", ScanMath.HIGH_SIDE),
}

/** P34 (spec, approved): Small's long side, about A4 at 150 dpi, and its JPEG quality (Sealed Scan's Small). */
const val SMALL_SIDE = 1240
const val SMALL_JPEG_QUALITY = 70

/** P34: an ID card scan, front then back, made one page ([ScanModel.startCard]). */
enum class CardStep { FRONT, BACK }

/** P36.9: what the last change to a scan was ([ScanModel.undo]). */
enum class ScanChange { LOOK, TURN, AUTO_EDGES, WHOLE_PHOTO, CORNERS, MARKS, ORDER, DELETE }

/** P36.9: [done] of [total] small pictures redrawn after a change to every page. */
data class ScanProgress(val done: Int, val total: Int)

/**
 * P36.9: the change [ScanModel.undoLast] would take back. [token] is a new number for each, so the screen can start
 * its countdown again. [all]: it was made to every page, [pages] of them. [changed]: how many it went to: with [all],
 * not those left alone for their marks ([ScanLeftAlone]) nor, for "Auto", those with no edges to go to. [page]: the number (from 1) of the page changed, deleted (the place it
 * had) or moved (its new place). [look]: the look chosen.
 */
data class ScanUndo(
    val token: Int,
    val change: ScanChange,
    val all: Boolean,
    val pages: Int,
    val changed: Int,
    val page: Int,
    val look: CleanUp? = null,
    /**
     * 1 when the open page's corners moved under its black boxes or signature. Marks stay where they were on the page,
     * so what is under them may be something else now: the owner should look ([checkText]). Never for every page: an
     * edge change to all of them leaves pages with marks alone.
     */
    val marksToCheck: Int = 0,
) {
    /** What to say with [text] when [marksToCheck] is set; null otherwise. */
    val checkText: String? get() = if (marksToCheck > 0) "Check the marks on this page" else null

    /** One line for the Undo bar. */
    val text: String
        get() = when (change) {
            ScanChange.LOOK -> look?.label.orEmpty() + if (all) " on all $pages pages" else " on page $page"
            ScanChange.TURN -> if (all) "Turned all $pages pages" else "Page $page turned"
            ScanChange.AUTO_EDGES -> when {
                !all -> "Edges found on page $page"
                changed == pages -> "Edges found on all $pages pages"
                else -> "Edges found on $changed of $pages pages"
            }
            ScanChange.WHOLE_PHOTO -> when {
                !all -> "Whole photo on page $page"
                changed == pages -> "Whole photo on all $pages pages"
                else -> "Whole photo on $changed of $pages pages"
            }
            ScanChange.CORNERS -> "Edges moved on page $page"
            ScanChange.MARKS -> "Marks changed on page $page"
            ScanChange.ORDER -> "Moved to page $page"
            ScanChange.DELETE -> "Page deleted"
        }
}

/**
 * P36.9: "Auto" or "Whole photo" on every page left the [pages] pages with marks as they were, since new corners could
 * uncover what a black box hides on a page nobody is looking at. [token] is a new number each time.
 */
data class ScanLeftAlone(val token: Int, val pages: Int) {
    val text: String
        get() = if (pages == 1) "1 page with marks was left as it is" else "$pages pages with marks were left as they are"
}

/** What a scan is saved as (P23.2). */
enum class ScanFormat(val label: String) {
    PDF("PDF"),
    PHOTOS("Photos"),
}

/** A folder of the Files tab the scan can go into. */
data class ScanFolder(val id: ObjectId, val name: String)

/**
 * What a scan was saved as, for the Saved page. [folderName] is null at the top of Files. As photos, [item] is the
 * first of them, [pages] how many were saved and [bytes] their total. [item] is null when it was sealed into the
 * locked inbox (P23.3): it becomes an item only at the next unlock.
 */
class SavedScan(
    val item: ItemV2?,
    val pages: Int,
    val folderName: String?,
    val photos: Boolean = false,
    val bytes: Long = item?.plaintextSize ?: 0,
    val name: String = item?.originalName ?: "",
)

/** One stored page or PDF (P23.3): the vault's new item, or null for a capture sealed into the locked inbox. */
class ScanStored(val item: ItemV2?, val name: String, val bytes: Long)

/**
 * Where a scan is stored (P23.3): the open vault ([VaultScanStore]) or the locked inbox ([InboxScanStore]).
 * The saves run on the vault's I/O thread and throw on failure.
 */
interface ScanStore {
    /** The vault is locked: work in progress gives up. Any thread. */
    val closed: Boolean

    /** Sealed into the locked inbox: no folders, nothing to open, it shows in the vault at the next unlock. */
    val locked: Boolean get() = false

    /** The folders of the Files tab (albums for files); none in the locked inbox. */
    fun fileFolders(): List<com.cairnlabs.core.format.Album>

    fun createFolder(name: String, at: Long): com.cairnlabs.core.format.Album

    /** A photo of the open vault, decoded for "Make a scan"; null where there is no vault to read. */
    fun decodePhoto(platform: ScanPlatform, item: ItemV2): ScanImage?

    fun savePdf(pdf: WipingByteSink, pages: Int, name: String, at: Long): ScanStored

    fun savePhoto(photo: ScanPhoto, name: String, takenAt: Long): ScanStored
}

/** The open vault (P18.6, P23.2): `addItem`, with `source` 5. */
class VaultScanStore(
    private val vault: UnlockedVaultV2,
    private val saver: (UnlockedVaultV2, WipingByteSink, Int, String, Long) -> ItemV2 = ScanSaver::save,
    private val photoSaver: (UnlockedVaultV2, ScanPhoto, String, Long) -> ItemV2 = ScanSaver::savePhoto,
) : ScanStore {
    override val closed: Boolean get() = vault.isLocked

    override fun fileFolders() = vault.manifest.albums.filter { it.forFiles }

    override fun createFolder(name: String, at: Long) = vault.createAlbum(name, at, forFiles = true)

    override fun decodePhoto(platform: ScanPlatform, item: ItemV2): ScanImage? = platform.decodePhoto(vault, item)

    override fun savePdf(pdf: WipingByteSink, pages: Int, name: String, at: Long): ScanStored =
        saver(vault, pdf, pages, name, at).let { ScanStored(it, it.originalName, it.plaintextSize) }

    override fun savePhoto(photo: ScanPhoto, name: String, takenAt: Long): ScanStored =
        photoSaver(vault, photo, name, takenAt).let { ScanStored(it, it.originalName, it.plaintextSize) }
}

/**
 * One file of the scan just made, in memory only (P23.3), for the locked scanner's Share: the PDF, or one page as a
 * JPEG. [wipe] erases it.
 */
class ScanOutput(val name: String, val mimeType: String, private val data: WipingByteSink) {
    val size: Long get() = data.size

    fun source(): ByteSource = data.source()

    fun wipe() = data.wipe()
}

/**
 * Sends the scan just made through the share sheet (P23.3, the locked scanner). [share] reads [files] (on its own
 * thread) and calls `done` on the main thread once it has finished reading them: null when the sheet was opened, or
 * why it was not. It never keeps the files; the scanner wipes them.
 */
fun interface ScanSharer {
    fun share(files: List<ScanOutput>, done: (failed: String?) -> Unit)
}

/**
 * A save as photos that stopped part way (P23.2): the [saved] pages are in Photos and gone from the scan, the [left]
 * ones are still here. [limit]: the free limit stopped it, not a failure.
 */
data class PartialScan(val saved: Int, val left: Int, val limit: Boolean) {
    val text: String
        get() = "$saved of ${saved + left} pages saved to Photos. " +
            (if (limit) "The rest were not: ${LimitKind.PHOTOS.limitWords}. " else "The rest couldn't be saved. ") +
            "They are still here."
}

/**
 * The scanner's state (P18.6, F6), apart from the composables so the JVM tests reach it. Main thread; the answers
 * come back on [main].
 *
 * - **Steps (P21.34, the Scan board):** the camera, the Pages page, one page's editor, Save as PDF with its name,
 *   folder and quality, sealing, and Saved ([ScanStep]). [back] goes one step back. A scan of a photo already in the
 *   vault has no camera ([hasCamera]); one attached to a note has no name or folder ([forNote]).
 * - **Two kinds of worker.** [scanWorker] is the scanner's own thread: decoding a shot, the small pictures, and
 *   building the PDF, which can take long and can be stopped. [worker] is the vault's I/O thread, used only to open a
 *   vault photo ([ScanPlatform.decodePhoto]), to make a folder, and for the final [ScanSaver.save] (`addItem`), each
 *   a short job, so a long scan never holds up an unlock (review I2).
 * - **Pages are plaintext in memory only.** A shot arrives as a JPEG, is decoded and shrunk, and the JPEG is wiped.
 * - **[end] wipes every picture:** on Back or Close, when the camera ends, and when the vault locks (the screens'
 *   disposal). A save wipes them as soon as the PDF is stored. A save in progress sees `stopped` (ended or locked)
 *   before each page and just before `addItem`, and gives up, wiping its buffer (review I2, I3).
 * - **As photos (P23.2):** one page at a time, each rendered on [scanWorker] and stored on [worker]; no folder and no
 *   typed name. The pages saved stay if a later one is stopped, and leave the scan, so a second Save never doubles
 *   them ([partial]).
 * - **One window (P36.9, [oneWindow]):** the editor holds every page and there is no Pages page: camera, [ScanStep.EDIT],
 *   Save. Look, Turn, Auto and Whole photo go to the open page or, with [allPages], to every page. The last change can
 *   be taken back once ([undo], [undoLast]). A page deleted with [deletePage] waits in the session, in memory as the
 *   live pages are, and is wiped when the Undo ends ([endUndo]), at the next change or shot, on leaving the editor for
 *   the camera or the Save page, when the scan is saved, and by [end] (so on every lock). With [oneWindow] off nothing
 *   is kept for an Undo and every function does what it did before.
 * - **Saving** renders each page into a PDF held in a wiping buffer, then [UnlockedVaultV2.addItem] encrypts it.
 *   The size is estimated first ([ScanEstimate]): too large is refused, a large one is asked about.
 */
class ScanModel(
    /** Where the scan goes: the open vault, or the locked inbox (P23.3). */
    private val store: ScanStore,
    private val platform: ScanPlatform,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    private val now: () -> Long,
    private val zoneOffsetMs: (Long) -> Int = { 0 },
    /**
     * After a save, on the main thread, with the new file. Not called if the scan ended while it was being saved, nor
     * for a scan sealed into the locked inbox (it has no item until the next unlock).
     */
    private val onSaved: (ItemV2) -> Unit = {},
    /** The scanner's own thread; the vault's [worker] by default (the tests). */
    private val scanWorker: (() -> Unit) -> Unit = worker,
    /** Holds the idle lock off while a save runs; returns the function that lets it count again (review M4). */
    private val holdIdle: () -> (() -> Unit) = { {} },
    private val estimate: (List<CleanUp>, ScanQuality) -> Long = ScanEstimate::bytes,
    /** The free limits (Phase 11 §4.2): a scan is a file. Refused at Save, with the pages kept. */
    private val allowance: ItemAllowance? = null,
    /**
     * P23.3, the locked scanner only: Share on the Save and Saved pages. With it, what a save sealed is kept in memory
     * until the scan ends or "Scan another", so the scan just made can be shared from the Saved page.
     */
    private val sharer: ScanSharer? = null,
    /** P32.3: "+" adds photos from the gallery; null where there is none (the locked scanner). */
    private val gallery: ScanGallery? = null,
) : ScanTarget {

    /** The open vault's scanner (P18.6), as it always was. */
    constructor(
        vault: UnlockedVaultV2,
        platform: ScanPlatform,
        worker: (() -> Unit) -> Unit,
        main: (() -> Unit) -> Unit,
        now: () -> Long,
        zoneOffsetMs: (Long) -> Int = { 0 },
        onSaved: (ItemV2) -> Unit = {},
        scanWorker: (() -> Unit) -> Unit = worker,
        holdIdle: () -> (() -> Unit) = { {} },
        estimate: (List<CleanUp>, ScanQuality) -> Long = ScanEstimate::bytes,
        saver: (UnlockedVaultV2, WipingByteSink, Int, String, Long) -> ItemV2 = ScanSaver::save,
        allowance: ItemAllowance? = null,
        photoSaver: (UnlockedVaultV2, ScanPhoto, String, Long) -> ItemV2 = ScanSaver::savePhoto,
        gallery: ScanGallery? = null,
    ) : this(VaultScanStore(vault, saver, photoSaver), platform, worker, main, now, zoneOffsetMs, onSaved, scanWorker, holdIdle, estimate, allowance, gallery = gallery)

    /** P23.3: sealed into the locked inbox, not the open vault. */
    val locked: Boolean get() = store.locked

    /** The pages of the scan in hand; a new one after "Scan another". */
    var session by mutableStateOf(ScanSession())
        private set

    /** New pages being decoded, not yet in the session. */
    private var decoding by mutableIntStateOf(0)

    /** Retaken pages being decoded, each to take an old page's place. */
    private var replacing by mutableIntStateOf(0)

    /** A shot is still being decoded: the pages shown are not all there yet. */
    val arriving: Boolean get() = decoding > 0 || replacing > 0

    override val pageCount: Int get() = session.pages.size + decoding
    override val isFull: Boolean get() = retakingId == null && !session.canAdd(decoding)

    /** Shots that could not be kept (unreadable, or no room). */
    var failed by mutableIntStateOf(0)
        private set

    var step: ScanStep
        get() = stepState
        private set(value) {
            stepState = value
            liveChanged()
        }
    private var stepState by mutableStateOf(ScanStep.CAMERA)

    /** Whether one of the scanner's pages is on screen (over the camera, or over the viewer). */
    val reviewing: Boolean get() = step != ScanStep.CAMERA

    val saving: Boolean get() = step == ScanStep.SEALING

    /** Back and Close do nothing while a save runs. */
    val canLeave: Boolean get() = !saving

    /** False for a scan made from a photo of the vault: no camera to go back to, so no "Add a page" and no Retake. */
    var hasCamera by mutableStateOf(true)
        private set

    /** The scan is being attached to a note, which holds it: the Save page asks for no name or folder. */
    var forNote by mutableStateOf(false)
        private set

    /** The page open in the editor. */
    var selectedId by mutableStateOf<Int?>(null)
        private set

    val selected: ScanPage? get() = selectedId?.let(session::page)

    var view by mutableStateOf(ScanView.CORNERS)
        private set

    /**
     * P36.9: the one-window editor is in use ([ScanStep.EDIT] holds all the pages; [ScanStep.PAGES] is never shown).
     * Set where the scan is made, before its first page.
     */
    var oneWindow: Boolean = false

    private var allChosen by mutableStateOf(false)

    /** P36.9: "All pages" is selected: Look, Turn, Auto and Whole photo change every page. Never with one page. */
    val allPages: Boolean get() = allChosen && session.pages.size > 1

    /** P36.9: what [undoLast] would take back, for the screen to name; null when there is nothing. */
    var undo by mutableStateOf<ScanUndo?>(null)
        private set

    /**
     * P36.9: the pages the last "Auto" or "Whole photo" on every page left alone for their marks; null when there were
     * none. Set also when that was every page, so nothing changed and there is no new [undo]. Gone at the next change,
     * selection or Undo, and on leaving the editor.
     */
    var leftAlone by mutableStateOf<ScanLeftAlone?>(null)
        private set

    /** How to take the last change back; set and cleared with [undo]. */
    private var before: Before? = null

    /** A scan of a vault photo: its page as it came, and whether anything was chosen on the Save page. */
    private var opened: PageBefore? = null
    private var chosen by mutableStateOf(false)

    /**
     * P36.9: leaving now would lose something and nothing else asks about it: a scan of a vault photo ([hasCamera]
     * false) in the one window, changed since it opened (a change undone does not count) and not saved. The screen
     * asks before it closes, as it does when a scan is thrown away. With a camera, the pages held are asked about.
     */
    val wouldLoseChanges: Boolean
        get() {
            if (!oneWindow || hasCamera || step == ScanStep.SAVED || session.ended) return false
            val was = opened ?: return false
            return chosen || watermark != null || session.page(was.id)?.let(was::differs) == true
        }

    /** The page being dragged on ([startDrag]), as it was, and whether its marks or its corners are what moved. */
    private var drag: PageBefore? = null

    /** A drag goes on ([startDrag]). Another page, a turn or an Undo ends it while the finger is still down. */
    val dragging: Boolean get() = drag != null
    private var dragged = ScanChange.CORNERS

    /** P36.9: the small pictures still being redrawn after a change to every page; null when they are all up to date. */
    var redraw by mutableStateOf<ScanProgress?>(null)
        private set

    /** The pages [redraw] counts. */
    private var redrawing: Set<Int> = emptySet()

    /** The page the next shot replaces ("Retake"); null for a shot that adds a page. */
    var retakingId by mutableStateOf<Int?>(null)
        private set

    /** The number (from 1) of the page being retaken, for the camera's pill. */
    val retakingNumber: Int?
        get() {
            val id = retakingId ?: return null
            val at = session.pages.indexOfFirst { it.id == id }
            return if (at < 0) null else at + 1
        }

    /** Why the last save did not work, for one line. */
    var error by mutableStateOf<String?>(null)
        private set

    /** A short line under the looks (the page limit), until the next change. */
    var notice by mutableStateOf<String?>(null)
        private set

    /** The size in MB when Save is waiting for the owner's yes to a large scan; null otherwise. */
    var largeWarning by mutableStateOf<Long?>(null)
        private set

    /** What was typed as the Name on the Save page. */
    var name by mutableStateOf("")
        private set

    /** A name chosen before the first shot (P26.6, M6: a starter folder's "Prescription"); the Save page can still change it. */
    fun presetName(preset: String) {
        if (name.isEmpty()) name = preset
    }

    var quality by mutableStateOf(ScanQuality.STANDARD)
        private set

    /** PDF, or one photo for each page (P23.2). */
    var format by mutableStateOf(ScanFormat.PDF)
        private set

    /** The last save as photos stopped part way. */
    var partial by mutableStateOf<PartialScan?>(null)
        private set

    /** The folders of the Files tab, newest first, as read when the Save page opened. */
    var folders by mutableStateOf<List<ScanFolder>>(emptyList())
        private set

    /** The folder the scan goes into; null for the top of Files. */
    var folderId by mutableStateOf<ObjectId?>(null)
        private set

    /** "New folder" did not work. */
    var folderFailed by mutableStateOf(false)
        private set

    /** Where the saved file is to be filed: the chosen folder, never for a note's scan. */
    val destination: ObjectId? get() = if (forNote || locked || format == ScanFormat.PHOTOS) null else folderId

    /** The file the scan was saved as; set on the Saved page. */
    var saved by mutableStateOf<SavedScan?>(null)
        private set

    /** The selected page as it will be saved (small), for the Look view. Wiped when replaced and by [end]. */
    var preview by mutableStateOf<ScanImage?>(null)
        private set
    var previewing by mutableStateOf(false)
        private set

    /** What [preview] was drawn from, so that a turn can show it turned until the new one is drawn. */
    var previewTurns by mutableIntStateOf(0)
        private set
    var previewLook by mutableStateOf<CleanUp?>(null)
        private set
    var previewQuad by mutableStateOf<ScanQuad?>(null)
        private set
    private var previewMarks by mutableStateOf<List<PageMark>>(emptyList())

    /**
     * [preview] has the black-outs and signatures [page] has now, on the same spots. Without that it is not shown: an
     * Undo can bring back a black-out that the picture was drawn without.
     */
    fun previewHasMarksOf(page: ScanPage): Boolean = sameAfterTurns(previewMarks, page.marks, page.turns - previewTurns)
    @kotlin.concurrent.Volatile
    private var previewToken = 0

    /**
     * P33.24: runs what it is given once a new [preview] has faded in over the old one (iPhone), which is wiped then. Null:
     * the old one is wiped at once. Whatever wipes [preview] itself also wipes those still fading, at once.
     */
    var wipeAfterFade: ((() -> Unit) -> Unit)? = null
    private val fading = mutableListOf<ScanImage>()

    /** The selected page in each look, small: the four pictures under the Look view. Wiped like [preview]. */
    var looks by mutableStateOf<Map<CleanUp, ScanImage>>(emptyMap())
        private set
    @kotlin.concurrent.Volatile
    private var looksToken = 0

    /** P36.16: the page and what of it [looks] were drawn from, so that they stay while they are still right. */
    private var looksOf: LooksOf? = null

    private data class LooksOf(val id: Int, val quad: ScanQuad, val marks: List<PageMark>, val flat: Boolean)

    /**
     * [looks] show [page] as it now is: the same corners, and its black-outs on the same spots (a turn since is shown by
     * turning them).
     */
    fun looksStillRight(page: ScanPage): Boolean {
        val of = looksOf ?: return false
        if (of.id != page.id || of.flat != page.flat) return false
        // A turn names the corners anew, from the new top left.
        var quad = of.quad
        repeat((page.turns - looksTurns + 4) % 4) { quad = quad.rotated() }
        return quad == page.quad && sameAfterTurns(of.marks, page.marks, page.turns - looksTurns)
    }

    /** [was], turned [turns] quarters clockwise, is [now]. A turned box is counted from the other edge, so not to the last digit. */
    private fun sameAfterTurns(was: List<PageMark>, now: List<PageMark>, turns: Int): Boolean {
        if (was.size != now.size) return false
        var turned = was
        repeat((turns % 4 + 4) % 4) { turned = turned.map { it.turnedCw() } }
        return turned.zip(now).all { (a, b) ->
            a.withBox(b.box) == b && listOf(a.box.l - b.box.l, a.box.t - b.box.t, a.box.r - b.box.r, a.box.b - b.box.b).all { it in -0.0001f..0.0001f }
        }
    }

    /** The turns [looks] were drawn with. */
    var looksTurns by mutableIntStateOf(0)
        private set

    /** Covers asked for and not yet begun, by page. One the page has since changed from is never drawn. */
    private var wanted: Map<Int, CoverKey> = emptyMap()

    /** The page whose cover is being drawn; the next is chosen when it is done. */
    private var drawing: Int? = null
    private var resumeIdle: (() -> Unit)? = null

    /** The Files folder open when the scanner was, and whether a note is waiting for the scan. Before the first shot. */
    fun setDestination(folder: ObjectId?, forNote: Boolean) {
        folderId = folder
        this.forNote = forNote
    }

    // ---- Adding pages -------------------------------------------------------------

    /** A shot from the camera. [jpeg] is wiped. [done] runs on the main thread: true if a page was added or retaken. */
    override fun addJpeg(jpeg: ByteArray, done: (Boolean) -> Unit) {
        val mine = session
        // P34: the back of an ID card takes the front's place, so it needs no room of its own.
        val front = cardFrontId?.takeIf { card == CardStep.BACK && retakingId == null }?.let(mine::page)
        if (mine.ended || (isFull && front == null)) {
            VaultCrypto.wipe(jpeg)
            if (!mine.ended) failed++
            done(false)
            return
        }
        // P36.9: a new shot is a newer change; a deleted page is wiped before the shot is decoded, so the limit holds.
        endUndo()
        // The same sheet is not taken again by Auto scan while it is still under the camera.
        tracker.captured()
        // Where the page was in the camera (P34): the photo's own edges are looked for near it.
        val live = liveQuad
        if (front != null) return addCardBack(mine, front, jpeg, live, done)
        // This shot is the retake; any after it adds a page.
        val replace = retakingId
        retakingId = null
        if (replace == null) decoding++ else replacing++
        scanWorker {
            val image = if (stopped(mine)) null else runCatching { platform.decodeJpeg(jpeg) }.getOrNull()
            VaultCrypto.wipe(jpeg)
            val thumb = image?.let { runCatching { platform.thumbnail(it, THUMBNAIL_SIDE) }.getOrNull() }
            val found = image?.let { findPage(it, live, smart = replace == null) } ?: Found.NONE
            main { arrived(mine, replace, image, thumb, done, found) }
        }
    }

    /**
     * P34: the back of an ID card. Its edges and look are found as for any page, then both sides are drawn and laid on
     * one sheet, which takes the front's place; the back's photo is wiped. If the sheet cannot be made, the front stays
     * as it was and the shot counts as failed.
     */
    private fun addCardBack(mine: ScanSession, front: ScanPage, jpeg: ByteArray, live: ScanQuad?, done: (Boolean) -> Unit) {
        val frontId = front.id
        val frontSpec = specOf(front)
        card = null
        cardFrontId = null
        replacing++
        scanWorker {
            val image = if (stopped(mine)) null else runCatching { platform.decodeJpeg(jpeg) }.getOrNull()
            VaultCrypto.wipe(jpeg)
            var sheet: ScanImage? = null
            if (image != null) {
                val found = findPage(image, live, smart = true)
                val quad = found.quad?.takeIf { ScanMath.isUsable(it, image.width, image.height) } ?: ScanQuad.full(image.width, image.height)
                val back = ScanPageSpec(image, quad, found.look ?: frontSpec.cleanUp)
                sheet = if (stopped(mine)) null else runCatching { platform.cardSheet(frontSpec, back) }.getOrNull()
                image.wipe()
            }
            val thumb = sheet?.let { runCatching { platform.thumbnail(it, THUMBNAIL_SIDE) }.getOrNull() }
            main {
                if (mine !== session) {
                    sheet?.wipe()
                    thumb?.wipe()
                    return@main done(false)
                }
                replacing--
                val page = sheet?.let { mine.combineCard(frontId, it, thumb) }
                if (page == null) {
                    if (sheet == null) thumb?.wipe()
                    if (!mine.ended) failed++
                    return@main done(false)
                }
                endUndo()
                if (selectedId == frontId) {
                    dropPreview()
                    selectedId = page.id
                }
                done(true)
            }
        }
    }

    /** "Make a scan" on a photo of the vault: one page, and its editor is open from the start. */
    fun addPhoto(item: ItemV2, done: (Boolean) -> Unit = {}) {
        val mine = session
        if (mine.ended) return done(false)
        hasCamera = false
        view = ScanView.CORNERS
        step = ScanStep.EDIT
        decoding++
        // P34: the corner model, for this photo's edges; until it is ready the fallback finds them.
        openNet()
        // Opening the vault is the vault's own thread's job; finding the page is the scanner's.
        worker {
            val image = if (stopped(mine)) null else runCatching { store.decodePhoto(platform, item) }.getOrNull()
            val thumb = image?.let { runCatching { platform.thumbnail(it, THUMBNAIL_SIDE) }.getOrNull() }
            if (image == null) {
                main { arrived(mine, null, null, thumb, done) }
            } else {
                scanWorker {
                    val found = if (stopped(mine)) Found.NONE else findPage(image, null, smart = true)
                    main { arrived(mine, null, image, thumb, done, found) }
                }
            }
        }
    }

    // ---- P32.3: photos from the gallery ---------------------------------------------

    /** The photo picker is open for this scan. */
    var picking by mutableStateOf(false)
        private set

    /** What the last pick could not add ("left out", "could not be read"), for the camera's line; null when all came. */
    var pickNote by mutableStateOf<String?>(null)
        private set

    /** This scanner has "+" at all (the open vault's camera), whether or not it can be used right now. */
    val hasGallery: Boolean get() = gallery != null && hasCamera

    /** Whether "+" is offered: the open vault's camera, not retaking, and room for a page. */
    val canPickPhotos: Boolean
        get() = gallery != null && hasCamera && !session.ended && step == ScanStep.CAMERA && retakingId == null && !picking && !choosing && !isFull

    /** "+": opens the picker for as many photos as still fit. */
    fun pickPhotos() {
        val from = gallery ?: return
        if (!canPickPhotos) return
        val room = ScanSession.MAX_PAGES - pageCount
        if (room <= 0) return
        picking = true
        liveChanged()
        pickNote = null
        val mine = session
        from.pick(room) { result ->
            picking = false
            liveChanged()
            if (result is com.cairnlabs.core.imports.PickResult.Picked && mine === session) addPicked(result.items)
        }
    }

    /**
     * The picked photos as pages, in the order given, after any pages already held or being decoded. Each is read and
     * decoded on the scanner's one thread, one after another, so they arrive in that order; its bytes are wiped as
     * soon as it is decoded. Those over the limit are left out and said.
     */
    fun addPicked(handles: List<Any>) {
        val from = gallery ?: return
        val mine = session
        addAll(mine, handles) { handle, done ->
            scanWorker {
                val bytes = if (stopped(mine)) null else runCatching { from.read(handle) { stopped(mine) } }.getOrNull()
                val image = bytes?.let { runCatching { platform.decodeJpeg(it) }.getOrNull() }
                bytes?.let(VaultCrypto::wipe)
                val thumb = image?.let { runCatching { platform.thumbnail(it, THUMBNAIL_SIDE) }.getOrNull() }
                val found = image?.let { findPage(it, null, smart = true) } ?: Found.NONE
                main { arrived(mine, null, image, thumb, found = found, done = done) }
            }
        }
    }

    /** iPhone: the app's own list of the vault's photos is open for this scan ("From the Vault"). */
    var choosing by mutableStateOf(false)
        private set

    /** Opens or closes the vault's list; it opens only where "+" is offered. */
    fun chooseFromVault(open: Boolean) {
        if (open && (!canPickPhotos || store.locked)) return
        choosing = open
        liveChanged()
    }

    /**
     * Photos of the open vault as pages, in the order given, as [addPicked]: decrypted and decoded in memory only, and the
     * photos themselves stay as they are. Closes the list ([choosing]).
     */
    fun addVaultPhotos(items: List<ItemV2>) {
        chooseFromVault(false)
        val mine = session
        if (!hasCamera || step != ScanStep.CAMERA || retakingId != null) return
        pickNote = null
        addAll(mine, items) { item, done ->
            // As [addPhoto]: opening the vault is its own thread's job; finding the page is the scanner's.
            worker {
                val image = if (stopped(mine)) null else runCatching { store.decodePhoto(platform, item) }.getOrNull()
                val thumb = image?.let { runCatching { platform.thumbnail(it, THUMBNAIL_SIDE) }.getOrNull() }
                scanWorker {
                    val found = if (image == null || stopped(mine)) Found.NONE else findPage(image, null, smart = true)
                    main { arrived(mine, null, image, thumb, done, found) }
                }
            }
        }
    }

    /** Starts [add] for as many of [picked] as fit; what was left out or could not be read is said once all are done. */
    private fun <T> addAll(mine: ScanSession, picked: List<T>, add: (T, (Boolean) -> Unit) -> Unit) {
        if (mine.ended || picked.isEmpty()) return
        val room = (ScanSession.MAX_PAGES - pageCount).coerceAtLeast(0)
        val taken = picked.take(room)
        val leftOut = picked.size - taken.size
        if (taken.isEmpty()) {
            pickNote = leftOutText(leftOut)
            return
        }
        endUndo()
        var pending = taken.size
        var unreadable = 0
        decoding += taken.size
        for (one in taken) {
            add(one) { added ->
                if (!added) unreadable++
                pending--
                if (pending == 0 && mine === session && !mine.ended) pickNote = pickText(leftOut, unreadable)
            }
        }
    }

    private fun leftOutText(n: Int): String? =
        if (n <= 0) null else "Only ${ScanSession.MAX_PAGES} pages fit in one scan; ${photosLabel(n)} ${if (n == 1) "was" else "were"} left out."

    private fun pickText(leftOut: Int, unreadable: Int): String? = when {
        leftOut > 0 && unreadable > 0 -> "${leftOutText(leftOut)} ${photosLabel(unreadable)} could not be read."
        leftOut > 0 -> leftOutText(leftOut)
        unreadable > 0 -> "${photosLabel(unreadable)} could not be read."
        else -> null
    }

    private fun photosLabel(n: Int) = if (n == 1) "1 photo" else "$n photos"

    private fun arrived(
        mine: ScanSession,
        replace: Int?,
        image: ScanImage?,
        thumb: ScanImage?,
        done: (Boolean) -> Unit,
        found: Found = Found.NONE,
    ) {
        // A shot of a scan that "Scan another" has since replaced: nothing of it is kept or counted.
        if (mine !== session) {
            image?.wipe()
            thumb?.wipe()
            return done(false)
        }
        if (replace == null) decoding-- else replacing--
        if (image == null) {
            thumb?.wipe()
            if (!mine.ended) {
                failed++
                // A retake that could not be read: the next shot is still the retake.
                if (replace != null && retakingId == null && step == ScanStep.CAMERA) retakingId = replace
            }
            return done(false)
        }
        // A retake takes the old page's place; if that page has meanwhile been deleted, the shot is a page of its own.
        if (replace != null && mine.page(replace) != null) {
            val page = mine.replace(replace, image, thumb, found.quad) ?: return done(false)
            // P36.9: an Undo kept for the page this one replaces has nothing left to put back.
            endUndo()
            if (step == ScanStep.CAMERA || selectedId == replace) {
                dropPreview()
                selectedId = page.id
            }
            // Back to the page just retaken, to check its corners.
            if (step == ScanStep.CAMERA) {
                view = if (oneWindow) firstView(page) else ScanView.CORNERS
                step = ScanStep.EDIT
            }
            return done(true)
        }
        val page = mine.add(image, thumbnail = thumb, cleanUp = found.look, found = found.quad)
        if (page == null) {
            if (!mine.ended) failed++
            return done(false)
        }
        // P36.9: the shot took the last place, so a deleted page can no longer come back.
        if (mine.isFull && mine.hasWaiting) endUndo()
        if (selectedId == null) {
            selectedId = page.id
            // "Make a scan" of a vault photo: the editor is open already, waiting for this page.
            if (oneWindow && step == ScanStep.EDIT) view = firstView(page)
            if (oneWindow && !hasCamera) opened = PageBefore(page)
        }
        // P34: the front of an ID card is in; the next shot is its back.
        if (card == CardStep.FRONT && hasCamera) {
            cardFrontId = page.id
            card = CardStep.BACK
        }
        done(true)
    }

    // ---- P34.3: the page finder, Smart scan and the corner model ------------------------

    /** What the finder and Smart scan made of a page arriving: the sheet's corners in page pixels, and its look. */
    private class Found(val quad: ScanQuad?, val look: CleanUp?) {
        companion object {
            val NONE = Found(null, null)
        }
    }

    /**
     * On the scanner's thread: finds the sheet on a small copy of [image] (near [live], where the camera saw it) and,
     * with [smart], picks its look on a smaller flattened copy (Owner's Q1). Every copy is zeroed here. Nothing found
     * gives no corners (the whole photo); no copy gives nothing at all (the look of the page before).
     */
    private fun findPage(image: ScanImage, live: ScanQuad?, smart: Boolean): Found {
        val copy = runCatching { platform.pixels(image, ScanFinder.PHOTO_SIDE) }.getOrNull() ?: return Found.NONE
        try {
            val quad = runCatching { finder.refine(copy, live, ScanQuad.UNIT) }.getOrDefault(ScanQuad.UNIT)
            val sheet = if (quad === ScanQuad.UNIT) null else quad
            val look = if (smart) runCatching { smartLook(copy, sheet ?: ScanQuad.UNIT) }.getOrNull() else null
            return Found(sheet?.inPixels(image.width, image.height), look)
        } finally {
            copy.wipe()
        }
    }

    private fun smartLook(copy: ScanArgb, quad: ScanQuad): CleanUp {
        val (w, h) = ScanMath.outputSize(quad.inPixels(copy.width, copy.height), SMART_SIDE)
        val flat = ScanWarp.perspective(copy.px, copy.width, copy.height, quad, w, h)
        try {
            return ScanFilters.choose(flat, w, h)
        } finally {
            flat.fill(0)
        }
    }

    /** The finder in use: with the corner model once it is loaded, else the fallback alone. Any thread reads it. */
    @kotlin.concurrent.Volatile
    private var finder = ScanFinder(null)

    /** Guards [netWanted], [netGen] and the swap of [finder], between the main thread and the scanner's (plan §3.8). */
    private val netGuard = UseGuard()
    private var netWanted = false
    private var netGen = 0

    /** The corner model is loaded (for the tests). */
    val hasCornerModel: Boolean get() = finder.hasNet

    /** Loads the corner model on the scanner's thread, if it is not loaded or loading. Main thread. */
    private fun openNet() {
        val gen = netGuard.exclusive {
            if (netWanted) {
                -1
            } else {
                netWanted = true
                ++netGen
            }
        }
        if (gen < 0) return
        scanWorker {
            val wanted = netGuard.exclusive { netWanted && gen == netGen }
            val net = if (wanted) runCatching { platform.openCornerNet() }.getOrNull() else null
            if (net != null) {
                val installed = netGuard.exclusive {
                    if (netWanted && gen == netGen) {
                        finder = ScanFinder(net)
                        true
                    } else {
                        false
                    }
                }
                if (!installed) runCatching { net.close() }
            }
        }
    }

    /** Lets the corner model go (leaving Doc scan, the scan ending, the vault locking); a load under way is dropped. */
    private fun closeNet() {
        val old = netGuard.exclusive {
            netWanted = false
            netGen++
            finder.also { finder = ScanFinder(null) }
        }
        runCatching { old.close() }
    }

    // ---- P34.3: the live outline and Auto scan ------------------------------------------

    /** Doc scan is open on the camera (main thread). */
    private var docOpen = false

    /** Frames are wanted: Doc scan open and the camera not covered by a page step. Read on the analysis thread. */
    @kotlin.concurrent.Volatile
    private var framesWanted = false

    private val tracker = ScanTracker()

    override var track by mutableStateOf<TrackState?>(null)
        private set

    /** The front camera's preview is a mirror; [liveQuad] undoes it for the photo. */
    private var trackMirrored = false

    override val liveQuad: ScanQuad?
        get() = track?.quad?.let { if (trackMirrored) ScanFrame.mirror(it) else it }

    override var autoCapture by mutableStateOf(true)
        private set

    private var autoShot: (() -> Unit)? = null

    override fun chooseAutoCapture(on: Boolean) {
        autoCapture = on
    }

    override fun setAutoShot(shot: (() -> Unit)?) {
        autoShot = shot
    }

    override fun docScanOpen(open: Boolean) {
        if (open == docOpen) return
        docOpen = open
        if (open) {
            openNet()
        } else {
            closeNet()
            cancelCard()
            // P36.9: the last page was deleted and Doc scan left: there is nowhere to undo it.
            if (step == ScanStep.CAMERA) endUndo()
        }
        liveChanged()
    }

    /**
     * The step, Doc scan or a picker changed: frames are read only on the camera, and the outline is forgotten off it. Not
     * under a picker either: on iPhone the camera goes on behind it, and Auto scan would take whatever it sees there.
     */
    private fun liveChanged() {
        val onCamera = docOpen && stepState == ScanStep.CAMERA && !session.ended
        framesWanted = onCamera && !picking && !choosing
        if (!framesWanted) {
            // A picker over the camera: the sheet just taken may still lie there after it, and is not taken again.
            if (onCamera) tracker.pause() else tracker.reset()
            track = null
        }
    }

    override fun analyse(frame: ScanFrame) {
        if (!framesWanted || session.ended) return
        val found = runCatching { finder.find(frame.argb(), thorough = false) }.getOrNull()
        val detection = found?.let {
            val upright = frame.upright(it.quad)
            ScanDetection(if (frame.mirrored) ScanFrame.mirror(upright) else upright, it.confidence)
        }
        val at = frame.timeMs
        val mirrored = frame.mirrored
        main { framed(detection, mirrored, at) }
    }

    /** One frame's page, on the main thread: the outline follows it, and Auto scan fires once it has held still. */
    private fun framed(detection: ScanDetection?, mirrored: Boolean, at: Long) {
        if (!framesWanted) return
        val auto = autoCapture && autoShot != null && !isFull
        val state = tracker.update(detection, at, auto)
        trackMirrored = mirrored
        track = state
        if (state.fire && auto) autoShot?.invoke()
    }

    // ---- P34: the ID card --------------------------------------------------------------

    /** Front, then back, of an ID card; null when not scanning one. */
    var card by mutableStateOf<CardStep?>(null)
        private set

    private var cardFrontId: Int? = null

    /** "ID card": the next shot is the card's front, the one after its back; the two become one page. */
    fun startCard() {
        if (!hasCamera || step != ScanStep.CAMERA || retakingId != null || session.ended || isFull) return
        card = CardStep.FRONT
        cardFrontId = null
    }

    /** Leaves the ID card: a front already taken stays a page of its own. */
    fun cancelCard() {
        card = null
        cardFrontId = null
    }

    /** [mine] is over or the vault is locked: work in progress gives up. Any thread. */
    private fun stopped(mine: ScanSession): Boolean = mine.ended || store.closed

    // ---- The steps ----------------------------------------------------------------

    /** Done, or the stack of pages, in the camera: the Pages page, or the one-window editor. */
    fun review() {
        if (session.ended || session.pages.isEmpty()) return
        if (oneWindow) return openEditor()
        retakingId = null
        if (selected == null) selectedId = session.pages.first().id
        showPages()
    }

    fun showPages() {
        if (saving || step == ScanStep.SAVED) return
        if (oneWindow && session.pages.isNotEmpty()) return backToEditor()
        notice = null
        dropPreview()
        step = ScanStep.PAGES
    }

    /**
     * P36.9, Done in the camera: the one-window editor, on the first page whose edges were not found, so it is fixed
     * first; with none, on the page last open.
     */
    fun openEditor() {
        if (saving || step == ScanStep.SAVED || session.ended) return
        val page = session.pages.firstOrNull { it.edgesMissing } ?: selected ?: session.pages.firstOrNull() ?: return
        retakingId = null
        allChosen = false
        select(page.id)
        view = firstView(page)
        step = ScanStep.EDIT
    }

    /** Back in the one-window editor from Save or Mark up: the same page, the same selection. */
    private fun backToEditor() {
        if (selected == null) selectedId = session.pages.firstOrNull()?.id
        notice = null
        dropPreview()
        step = ScanStep.EDIT
    }

    /** What a page opens on in the one-window editor: its edges if they still have to be set, else its look. */
    private fun firstView(page: ScanPage) = if (page.edgesMissing && !page.flat) ScanView.CORNERS else ScanView.RESULT

    /** Back to the camera for more pages ("Add a page", and Back on the Pages page). */
    fun backToCamera() {
        if (saving || !hasCamera || step == ScanStep.SAVED) return
        closeUndo()
        retakingId = null
        dropPreview()
        step = ScanStep.CAMERA
    }

    /** Opens page [id] in the editor, on its corners. */
    fun edit(id: Int) {
        if (saving || step == ScanStep.SAVED || session.page(id) == null) return
        select(id)
        view = ScanView.CORNERS
        step = ScanStep.EDIT
    }

    /** "Retake": the camera, and the next shot takes the open page's place. */
    fun retake() {
        if (!hasCamera || !editing || allPages) return
        val id = selected?.id ?: return
        closeUndo()
        dropPreview()
        retakingId = id
        step = ScanStep.CAMERA
    }

    /** Back in the camera during a retake: the page stays as it was, open in the editor. */
    fun cancelRetake() {
        val id = retakingId ?: return
        retakingId = null
        edit(id)
        if (oneWindow) selected?.let { view = firstView(it) }
    }

    /** Next on the Pages page, or in the one-window editor: Save as PDF, once every shot has arrived. */
    fun toSave() {
        if ((step != ScanStep.PAGES && !(oneWindow && editing)) || session.pages.isEmpty() || arriving) return
        closeUndo()
        dropPreview()
        val at = now()
        if (name.isEmpty()) name = ScanSaver.defaultName(at, zoneOffsetMs(at))
        loadFolders()
        folderFailed = false
        step = ScanStep.SAVE
    }

    /**
     * One step back. False when there is no step behind this one, so the caller leaves: the camera (which asks about
     * pages not saved), the Pages page of a photo's scan, and the Saved page.
     */
    fun back(): Boolean = when (step) {
        ScanStep.CAMERA -> {
            val retaking = retakingId != null
            cancelRetake()
            retaking
        }
        ScanStep.PAGES -> {
            backToCamera()
            hasCamera
        }
        ScanStep.EDIT -> if (!hasCamera && (oneWindow || session.pages.isEmpty())) {
            false
        } else if (oneWindow) {
            backToCamera()
            true
        } else {
            showPages()
            true
        }
        ScanStep.MARKUP -> {
            // P34.5: the markup page's picture has no marks; the editor draws its own, with them.
            dropPreview()
            step = ScanStep.EDIT
            true
        }
        ScanStep.SAVE -> {
            showPages()
            true
        }
        ScanStep.SEALING -> true
        ScanStep.SAVED -> false
    }

    /** "Scan another" on the Saved page: an empty scan, and the camera. The folder and quality chosen stay. */
    fun scanAnother() {
        if (step != ScanStep.SAVED || !hasCamera || sharing) return
        dropKept()
        closeUndo()
        session = ScanSession()
        forgetDrawing()
        allChosen = false
        decoding = 0
        replacing = 0
        failed = 0
        selectedId = null
        retakingId = null
        saved = null
        partial = null
        pickNote = null
        name = ""
        error = null
        notice = null
        // P34 (Q5): the signature and watermark are for one scan only.
        dropSignatures()
        watermark = null
        cancelCard()
        view = ScanView.CORNERS
        step = ScanStep.CAMERA
    }

    // ---- The editor ---------------------------------------------------------------

    fun select(id: Int) {
        if (saving || session.page(id) == null) return
        endDrag()
        selectedId = id
        notice = null
        dropPreview()
    }

    /** The pager: the page [by] places on from the open one, if there is one. */
    fun selectNeighbour(by: Int) {
        val at = session.pages.indexOfFirst { it.id == selectedId }
        if (at < 0) return
        session.pages.getOrNull(at + by)?.let { if (oneWindow) openPage(it.id) else select(it.id) }
    }

    // ---- P36.9: the one-window editor -------------------------------------------------

    /** The editor is open, on its own or with Mark up. */
    private val editing: Boolean get() = step == ScanStep.EDIT || (oneWindow && step == ScanStep.MARKUP)

    /** "All" in the strip: Look, Turn, Auto and Whole photo go to every page, or back to the open one. Leaves Mark up. */
    fun chooseAll(on: Boolean) {
        if (!oneWindow || saving || !editing) return
        endDrag()
        leftAlone = null
        allChosen = on && session.pages.size > 1
        if (allChosen) leaveMarkup()
    }

    /**
     * A page tapped in the strip, or swiped to: that page alone is selected. One whose edges were not found opens on
     * its edges; coming from such a page, any other opens on its look; else the tool stays. Leaves Mark up.
     */
    fun openPage(id: Int) {
        if (!oneWindow || saving || !editing) return
        val page = session.page(id) ?: return
        endDrag()
        leftAlone = null
        val wasMissing = selected?.edgesMissing == true
        allChosen = false
        leaveMarkup()
        if (id != selectedId) select(id)
        when {
            page.edgesMissing || page.flat -> showView(firstView(page))
            wasMissing -> showView(ScanView.RESULT)
        }
    }

    private fun leaveMarkup() {
        if (step != ScanStep.MARKUP) return
        dropPreview(keepLooks = true)
        view = ScanView.RESULT
        step = ScanStep.EDIT
    }

    /** Whether [deletePage] can delete the open page: one page is selected, and it is not a vault photo's only page. */
    val canDeletePage: Boolean
        get() = oneWindow && !saving && editing && !allPages && selected != null && (hasCamera || session.pages.size > 1)

    /**
     * Deletes the open page and offers it back ([ScanChange.DELETE]). It waits in the session, unwiped, until the Undo
     * ends (see the class). The page after it opens; with none left, the camera, where the Undo is still offered.
     */
    fun deletePage() {
        if (!canDeletePage) return
        val id = selectedId ?: return
        endDrag()
        val at = session.pages.indexOfFirst { it.id == id }
        val next = session.pages.getOrNull(at + 1) ?: session.pages.getOrNull(at - 1)
        endUndo()
        if (!session.takeOut(id)) return
        offerUndo(ScanUndo(undoToken + 1, ScanChange.DELETE, all = false, pages = 1, changed = 1, page = at + 1), Before())
        notice = null
        countRedraw()
        if (next == null) {
            dropPreview()
            selectedId = null
            step = ScanStep.CAMERA
        } else {
            leaveMarkup()
            select(next.id)
            view = firstView(next)
        }
    }

    /**
     * A finger is down on a corner, an edge or a mark of the open page: every [dragCorner], [dragEdge] and [setMarks]
     * until [endDrag] is one change with one Undo. It is about one page, so "All pages" is left.
     */
    fun startDrag() {
        endDrag()
        if (!oneWindow || saving) return
        allChosen = false
        leftAlone = null
        drag = selected?.let(::PageBefore)
    }

    /** The finger is up, or the drag was cancelled. Also done by anything else that changes or leaves the page. */
    fun endDrag() {
        val from = drag ?: return
        drag = null
        offer(dragged, listOf(from), all = false)
        requestCovers()
    }

    /**
     * Takes the last change back: every page it touched is exactly as it was (look, corners, turns, marks and the
     * "no edges" mark), the order too, and a deleted page is in its place again. False when there is nothing to undo.
     */
    fun undoLast(): Boolean {
        endDrag()
        val what = undo ?: return false
        val was = before ?: return false
        if (saving || session.ended) return false
        leftAlone = null
        undo = null
        before = null
        if (what.change == ScanChange.DELETE) {
            val page = session.putBack() ?: return false
            if (step == ScanStep.CAMERA) step = ScanStep.EDIT
            openPage(page.id)
            requestCovers()
            return true
        }
        was.order?.let(session::arrange)
        for (old in was.pages) session.page(old.id)?.let(old::restore)
        if (what.all) {
            redrawAll(was.pages.map { it.id })
            return true
        }
        requestCovers()
        // The page it was about comes back into view, on its edges if they have to be set again.
        val page = was.pages.firstOrNull()?.let { session.page(it.id) } ?: return true
        if (page.id != selectedId || allPages) {
            openPage(page.id)
        } else if (page.edgesMissing && step == ScanStep.EDIT) {
            showView(ScanView.CORNERS)
        }
        return true
    }

    /**
     * The Undo is over (its time is up, or a newer change came): a deleted page that was waiting for it is wiped. The
     * screen calls this when it stops offering the Undo. Idempotent.
     */
    fun endUndo() {
        undo = null
        before = null
        session.dropWaiting()
    }

    /** The editor is left, or the scan is over: no drag goes on and nothing can be undone. */
    private fun closeUndo() {
        drag = null
        leftAlone = null
        endUndo()
    }

    private var undoToken = 0

    private fun offerUndo(what: ScanUndo, was: Before) {
        leftAlone = null
        undoToken = what.token
        undo = what
        before = was
    }

    /** What [undoLast] puts back; a deleted page itself waits in the session. */
    private class Before(val pages: List<PageBefore> = emptyList(), val order: List<Int>? = null)

    /** Everything the owner can change on a page, as it was. No picture is copied. */
    private class PageBefore(page: ScanPage) {
        val id = page.id
        val quad = page.quad
        val cleanUp = page.cleanUp
        val picked = page.picked
        val marks = page.marks
        val turns = page.turns
        val edgesMissing = page.edgesMissing

        /** "Picked" alone is not a change worth an Undo. */
        fun differs(page: ScanPage) = quad != page.quad || cleanUp != page.cleanUp || marks != page.marks ||
            turns != page.turns || edgesMissing != page.edgesMissing

        fun restore(page: ScanPage) {
            page.quad = quad
            page.cleanUp = cleanUp
            page.picked = picked
            page.marks = marks
            page.turns = turns
            page.edgesMissing = edgesMissing
        }
    }

    /** The pages a change goes to: every page with [allPages], else the open one. */
    private fun targets(): List<ScanPage> = if (allPages) session.pages.toList() else listOfNotNull(selected)

    /**
     * Makes one change to [pages] in one go, on the main thread, so a lock or a save never sees half of it; the
     * pictures follow, one at a time ([redraw]). In the one window it becomes what [undo] takes back.
     */
    private fun change(kind: ScanChange, pages: List<ScanPage>, make: (ScanPage) -> Unit) {
        val all = allPages
        if (!oneWindow) return pages.forEach(make)
        endDrag()
        leftAlone = null
        val was = pages.map(::PageBefore)
        pages.forEach(make)
        offer(kind, was, all)
    }

    /** Offers the Undo of a change just made to the pages [was] describes; nothing if none of them differs. */
    private fun offer(kind: ScanChange, was: List<PageBefore>, all: Boolean) {
        val changed = was.filter { old -> session.page(old.id)?.let(old::differs) == true }
        val first = changed.firstOrNull() ?: return
        endUndo()
        val page = session.page(first.id)
        // A turn takes the marks with it; corners that move under them do not. Every page at once: see [moveEdges].
        val loose = if (all || kind == ScanChange.TURN) 0 else changed.count { old ->
            session.page(old.id)?.let { it.marks.isNotEmpty() && it.quad != old.quad } == true
        }
        offerUndo(
            ScanUndo(
                undoToken + 1, kind, all,
                pages = if (all) session.pages.size else 1,
                changed = if (all) was.size else 1,
                page = session.pages.indexOf(page) + 1,
                look = if (kind == ScanChange.LOOK) page?.cleanUp else null,
                marksToCheck = loose,
            ),
            Before(changed),
        )
        if (all) redrawAll(changed.map { it.id }) else requestCovers()
    }

    /** Draws the small pictures of [ids] again, one at a time, and counts them in [redraw]. */
    private fun redrawAll(ids: List<Int>) {
        redrawing = redrawing + ids
        redraw = null
        requestCovers()
        val left = leftToDraw()
        if (left == 0) redrawing = emptySet() else redraw = ScanProgress(0, left)
    }

    private fun leftToDraw(): Int = session.pages.count {
        it.id in redrawing && it.coverKey != it.key && (wanted[it.id] == it.key || it.id == drawing || it.id == drag?.id)
    }

    private fun countRedraw() {
        val shown = redraw ?: return
        val left = leftToDraw()
        redraw = if (left == 0) null else shown.copy(done = (shown.total - left).coerceAtLeast(0))
        if (left == 0) redrawing = emptySet()
    }

    fun showView(next: ScanView) {
        if (saving || next == view) return
        view = next
        if (next == ScanView.CORNERS) dropPreview(keepLooks = true)
    }

    fun dragCorner(corner: Int, x: Float, y: Float) {
        if (saving) return
        pull { session.dragCorner(it, corner, x, y) }
    }

    /** P32.8: edge [edge] of the open page shifted by ([dx], [dy]) page pixels from the corners it had at [from]. */
    fun dragEdge(edge: Int, from: ScanQuad, dx: Float, dy: Float) {
        if (saving) return
        pull { session.dragEdge(it, edge, from, dx, dy) }
    }

    /** Corners moved by hand, always on the open page alone: part of the drag ([startDrag]), or a change by itself. */
    private fun pull(make: (Int) -> Unit) {
        val page = selected ?: return
        if (oneWindow) allChosen = false
        if (drag == null) return change(ScanChange.CORNERS, listOf(page)) { make(it.id) }
        dragged = ScanChange.CORNERS
        make(page.id)
    }

    /** A look for the open page, or for every page with [allPages]; any look fits (P32.2: the limit is pages, not looks). */
    fun setCleanUp(cleanUp: CleanUp) {
        if (saving) return
        val pages = targets().ifEmpty { return }
        change(ScanChange.LOOK, pages) { session.setCleanUp(it.id, cleanUp) }
        notice = null
    }

    /** P27.5 (S8): the open page's look for every page. */
    fun setCleanUpForAll() {
        if (saving) return
        val look = selectedId?.let { session.page(it)?.cleanUp } ?: return
        endUndo()
        if (session.setCleanUpForAll(look)) notice = null
    }

    /** Turns the open page's saved result (every page's with [allPages]) a quarter clockwise. */
    fun rotate() {
        if (saving) return
        change(ScanChange.TURN, targets()) { session.rotate(it.id) }
    }

    /**
     * "Whole photo": the corners on the photo's edges, keeping its turns; with [allPages], on every page that has no
     * marks ([leftAlone] counts the others).
     */
    fun resetCorners() {
        if (saving) return
        moveEdges(ScanChange.WHOLE_PHOTO, targets()) { session.wholeQuad(it.id) }
    }

    /**
     * New corners for [pages]. With [allPages], a page with marks is left exactly as it is: they would stay in place
     * over a page that moved under them, and could uncover what they hide where the owner is not looking.
     */
    private fun moveEdges(kind: ScanChange, pages: List<ScanPage>, make: (ScanPage) -> Unit) {
        if (!allPages) return change(kind, pages, make)
        change(kind, pages.filter { it.marks.isEmpty() }, make)
        val marked = session.pages.count { it.marks.isNotEmpty() }
        if (marked > 0) leftAlone = ScanLeftAlone(++undoToken, marked)
    }

    /**
     * P34 "Auto": the corners back on the edges the finder found; false when it found none. With [allPages] (P36.9),
     * on every page that has some and has no marks; the others stay as they are, "no edges" mark included. True also
     * when marks kept every such page as it was ([leftAlone] says so).
     */
    fun autoCorners(): Boolean {
        if (saving) return false
        val pages = targets().filter { if (oneWindow) it.canAuto else it.found != null }
        if (pages.isEmpty()) return false
        moveEdges(ScanChange.AUTO_EDGES, pages) { session.autoQuad(it.id) }
        return true
    }

    /** P34: the open page found its edges (with [allPages], any page), so "Auto" is offered. */
    val canAutoCorners: Boolean get() = if (allPages) session.pages.any { it.canAuto } else selected?.found != null

    // ---- P34: black-out boxes, the signature and the watermark --------------------------

    /** Markup (black-out boxes and the signature) for the open page, from its editor. */
    fun markup() {
        if (saving || step != ScanStep.EDIT || selected == null || allPages) return
        dropPreview()
        step = ScanStep.MARKUP
    }

    /**
     * The open page's marks, normalised on the page as it will be saved. They are what a save burns in, whatever step
     * is open, so in the one window they are never taken off to draw the page without them: that is
     * [requestPreview] with `withMarks` false.
     */
    fun setMarks(marks: List<PageMark>) {
        if (saving) return
        val page = selected ?: return
        if (oneWindow) allChosen = false
        if (drag != null) {
            dragged = ScanChange.MARKS
            session.setMarks(page.id, marks)
        } else {
            change(ScanChange.MARKS, listOf(page)) { session.setMarks(it.id, marks) }
        }
    }

    /** The signature drawn for this scan (Q5: memory only, for one scan); null until one is drawn. */
    var signature by mutableStateOf<Signature?>(null)
        private set

    /** Every signature drawn in this scan, still on pages or not: all are wiped when it ends. */
    private val signatures = ArrayList<Signature>()

    fun useSignature(next: Signature?) {
        if (saving) return
        if (next != null && signatures.none { it === next }) signatures += next
        signature = next
    }

    private fun dropSignatures() {
        signature = null
        signatures.forEach(Signature::wipe)
        signatures.clear()
    }

    /** Words printed across every page of the PDF (P34, PDF only, tidied by [ScanWatermark.clean]); null for none. */
    var watermark by mutableStateOf<String?>(null)
        private set

    fun chooseWatermark(text: String?) {
        if (!saving) watermark = ScanWatermark.clean(text)
    }

    /** Deletes a page. From its editor this goes back to the Pages page, or to the camera when none is left. */
    fun remove(id: Int) {
        if (saving) return
        val at = session.pages.indexOfFirst { it.id == id }
        if (at < 0) return
        val wasSelected = selectedId == id
        closeUndo()
        session.remove(id)
        notice = null
        if (retakingId == id) retakingId = null
        if (wasSelected) {
            selectedId = session.pages.getOrNull(minOf(at, session.pages.size - 1))?.id
            dropPreview()
        }
        if (session.pages.isEmpty()) {
            step = if (hasCamera) ScanStep.CAMERA else ScanStep.PAGES
        } else if (step == ScanStep.EDIT) {
            showPages()
        }
    }

    /** The page at [from] to place [to] (both from 0). */
    fun move(from: Int, to: Int) {
        if (saving) return
        if (!oneWindow) return session.move(from, to)
        endDrag()
        val order = session.pages.map { it.id }
        session.move(from, to)
        if (session.pages.map { it.id } == order) return
        endUndo()
        offerUndo(ScanUndo(undoToken + 1, ScanChange.ORDER, all = false, pages = 1, changed = 1, page = to + 1), Before(order = order))
    }

    // ---- Small pictures -----------------------------------------------------------

    /**
     * Draws, small, every page that has no picture of itself as it will now be saved. One at a time (P36.9): the next
     * is chosen only when one is done, so a change to every page of a long scan has one picture in work, never draws
     * a look that has since changed again, lets the open page's own picture in between, and stops at a lock.
     */
    fun requestCovers() {
        if (session.ended) return
        wanted = session.pages.filter { it.coverKey != it.key && it.id != drag?.id }.associate { it.id to it.key }
        if (drawing == null) drawNext()
    }

    private fun drawNext() {
        val mine = session
        if (stopped(mine)) return
        val page = mine.pages.firstOrNull { it.coverKey != it.key && wanted[it.id] == it.key } ?: return
        val key = page.key
        val id = page.id
        val image = page.image
        val turns = page.turns
        // Tried once for each time it is asked for, so one that cannot be drawn does not come round for ever.
        wanted = wanted - id
        drawing = id
        scanWorker {
            val out = if (stopped(mine)) null else runCatching { platform.render(image, key.quad, key.cleanUp, COVER_SIDE, key.marks, key.flat) }.getOrNull()
            main {
                // Changed or undone meanwhile: the page keeps the picture it has until its new one is drawn.
                if (out != null && mine.page(id)?.key == key) mine.setCover(id, out, key, turns) else out?.wipe()
                // Not once the scan has ended, nor for a scan "Scan another" has since replaced.
                if (mine === session && !mine.ended) {
                    drawing = null
                    drawNext()
                    countRedraw()
                }
            }
        }
    }

    private fun forgetDrawing() {
        drawing = null
        wanted = emptyMap()
        redrawing = emptySet()
        redraw = null
    }

    /**
     * Renders the selected page as it will be saved, small, for the Look view. Answers replace older requests.
     * [withMarks] false (P36.9) leaves its marks off the picture only, for Mark up, where they are drawn over it.
     */
    fun requestPreview(withMarks: Boolean = true) {
        val page = selected ?: return
        val mine = session
        if (mine.ended) return
        val token = ++previewToken
        val image = page.image
        val quad = page.quad
        val cleanUp = page.cleanUp
        val marks = if (withMarks) page.marks else emptyList()
        val flat = page.flat
        val turns = page.turns
        previewing = true
        scanWorker {
            // One that was asked for again meanwhile is not drawn at all (P33.23), so the newest does not wait behind it.
            val out = if (mine.ended || token != previewToken) null else runCatching { platform.render(image, quad, cleanUp, PREVIEW_SIDE, marks, flat) }.getOrNull()
            main {
                if (token != previewToken || mine.ended) {
                    out?.wipe()
                    return@main
                }
                previewing = false
                val old = preview
                preview = out
                previewTurns = turns
                previewLook = cleanUp
                previewQuad = quad
                previewMarks = marks
                val later = wipeAfterFade
                if (later == null || old == null) {
                    old?.wipe()
                } else {
                    fading += old
                    later {
                        fading -= old
                        old.wipe()
                    }
                }
            }
        }
    }

    /** Renders the selected page in each of the looks, small, for the pictures that pick one. */
    fun requestLooks() {
        val page = selected ?: return
        val mine = session
        if (mine.ended) return
        val token = ++looksToken
        val image = page.image
        val quad = page.quad
        val marks = page.marks
        val flat = page.flat
        val turns = page.turns
        scanWorker {
            val out = LinkedHashMap<CleanUp, ScanImage>()
            for (look in CleanUp.entries) {
                if (mine.ended || token != looksToken) break
                runCatching { platform.render(image, quad, look, LOOK_SIDE, marks, flat) }.getOrNull()?.let { out[look] = it }
            }
            main {
                if (token != looksToken || mine.ended) {
                    out.values.forEach(ScanImage::wipe)
                    return@main
                }
                val old = looks
                looks = out
                looksTurns = turns
                looksOf = LooksOf(page.id, quad, marks, flat)
                old.values.forEach(ScanImage::wipe)
            }
        }
    }

    /**
     * Wipes the Look view's pictures; answers still on their way are wiped when they come. [keepLooks]: the page stays
     * open (only the tool changes), so its small pictures stay for when Look is back ([looksStillRight] guards them).
     */
    private fun dropPreview(keepLooks: Boolean = false) {
        previewToken++
        previewing = false
        val old = preview
        preview = null
        old?.wipe()
        fading.forEach(ScanImage::wipe)
        fading.clear()
        if (keepLooks) return
        looksOf = null
        looksToken++
        val oldLooks = looks
        looks = emptyMap()
        oldLooks.values.forEach(ScanImage::wipe)
    }

    // ---- Saving -------------------------------------------------------------------

    fun rename(text: String) {
        if (saving) return
        var next = text.replace('\n', ' ').take(ScanSaver.MAX_NAME_CHARS)
        // Never half a character at the cut.
        if (next.isNotEmpty() && next.last().isHighSurrogate()) next = next.dropLast(1)
        if (next != name) chosen = true
        name = next
    }

    fun chooseQuality(next: ScanQuality) {
        if (saving || next == quality) return
        quality = next
        chosen = true
    }

    /** A note's scan is one attachment, so it stays a PDF. */
    fun chooseFormat(next: ScanFormat) {
        if (saving || forNote || next == format) return
        format = next
        chosen = true
        largeWarning = null
        error = null
    }

    fun chooseFolder(id: ObjectId?) {
        if (saving || (id != null && folders.none { it.id == id })) return
        if (id != folderId) chosen = true
        folderId = id
        folderFailed = false
    }

    private fun fileFolders() = store.fileFolders()

    private fun loadFolders() {
        if (store.closed || locked) return
        folders = fileFolders()
            .sortedWith(compareByDescending<com.cairnlabs.core.format.Album> { it.createdAt }.thenBy { it.id.toHex() })
            .map { ScanFolder(it.id, it.name) }
        if (folders.none { it.id == folderId }) folderId = null
    }

    /** "New folder" on the Save page: makes it and picks it. Why the name cannot be used, or null once started. */
    fun createFolder(newName: String): AlbumNames.Problem? {
        AlbumNames.check(newName, fileFolders())?.let { return it }
        val trimmed = newName.trim()
        val mine = session
        folderFailed = false
        worker {
            val made = if (stopped(mine)) null else runCatching { store.createFolder(trimmed, now()) }.getOrNull()
            main {
                if (stopped(mine)) return@main
                if (made == null) {
                    folderFailed = true
                } else {
                    loadFolders()
                    folderId = made.id
                    chosen = true
                }
            }
        }
        return null
    }

    /** How big the PDF will be, as [ScanEstimate] guesses it for the pages and the quality chosen. */
    val estimatedBytes: Long get() = estimate(session.pages.map { it.cleanUp }, quality)

    /**
     * Makes the PDF and puts it in the vault; on success the pages are wiped, the Saved page shows and [onSaved] runs.
     * A scan whose estimated PDF is over [ScanEstimate.REFUSE_BYTES] is refused; one over [ScanEstimate.WARN_BYTES]
     * waits for [confirmLarge] (see [largeWarning]).
     */
    fun save() = startSave(confirmed = false)

    /** The yes to [largeWarning]. */
    fun confirmLarge() = startSave(confirmed = true)

    fun dismissLargeWarning() {
        largeWarning = null
    }

    private fun startSave(confirmed: Boolean) {
        val mine = session
        if (saving || sharing || step == ScanStep.SAVED || mine.ended || mine.pages.isEmpty()) return
        partial = null
        if (format == ScanFormat.PHOTOS) return startPhotoSave(mine)
        // Pages are never lost to the limit: they stay until the owner saves or discards them.
        if (allowance?.check(LimitKind.FILES) == false) {
            largeWarning = null
            return
        }
        val size = estimatedBytes
        when (ScanEstimate.verdict(size)) {
            ScanEstimate.Verdict.TOO_LARGE -> {
                error = ScanEstimate.tooLargeText(quality)
                return
            }
            ScanEstimate.Verdict.WARN -> if (!confirmed) {
                largeWarning = ScanEstimate.megabytes(size)
                return
            }
            ScanEstimate.Verdict.OK -> {}
        }
        // Checked again and held in one step (review I1): an import may have taken the last place since the first check.
        val hold = if (allowance == null) null else allowance.take(LimitKind.FILES) ?: run {
            largeWarning = null
            return
        }
        largeWarning = null
        error = null
        notice = null
        dropPreview()
        closeUndo()
        retakingId = null
        step = ScanStep.SEALING
        resumeIdle = holdIdle()
        val specs = mine.pages.map(::specOf)
        val longSide = quality.longSide
        val jpegQuality = quality.jpegQuality
        val mark = watermark
        val stamp = now()
        val offset = zoneOffsetMs(stamp)
        val fileName = if (forNote) ScanSaver.name(stamp, offset) else ScanSaver.fileName(name, stamp, offset)
        val folderName = folders.firstOrNull { it.id == destination }?.name
        val keep = sharer != null
        scanWorker {
            val sink = WipingByteSink()
            val made = try {
                !stopped(mine) && platform.writePdf(specs, longSide, sink, jpegQuality, mark) { stopped(mine) }
            } catch (_: Throwable) {
                false
            }
            if (!made || stopped(mine)) {
                sink.wipe()
                main {
                    hold?.invoke()
                    saveEnded(mine, null, specs.size, folderName, emptyList())
                }
            } else {
                // Only the encrypting is the vault thread's; it checks once more, immediately before addItem.
                worker {
                    var stored: ScanStored? = null
                    try {
                        if (!stopped(mine)) stored = runCatching { store.savePdf(sink, specs.size, fileName, stamp) }.getOrNull()
                    } finally {
                        // P23.3: the locked scanner keeps what it sealed, for Share, until the scan ends.
                        if (!keep || stored == null) sink.wipe()
                    }
                    val output = if (keep && stored != null) listOf(ScanOutput(fileName, PDF_MIME, sink)) else emptyList()
                    main {
                        hold?.invoke()
                        saveEnded(mine, stored, specs.size, folderName, output)
                    }
                }
            }
        }
    }

    /** A save as photos under way: what it has stored so far, and the places it holds of the free limit. */
    private class PhotoJob(
        val mine: ScanSession,
        val pages: List<Int>,
        val specs: List<ScanPageSpec>,
        val holds: List<(() -> Unit)?>,
        val longSide: Int,
        val stamp: Long,
        val offset: Int,
    ) {
        val items = ArrayList<ScanStored>()

        /** P23.3: copies of the pages as sealed, kept for Share by the locked scanner. */
        val outputs = ArrayList<ScanOutput>()
    }

    /**
     * P23.2: as many pages as the free limit has room for, from the first. No size estimate: pages are rendered and
     * stored one at a time. Names say each page's place among the pages of this Save, and each is dated a moment before the one
     * ahead of it, so page 1 comes first in Photos.
     */
    private fun startPhotoSave(mine: ScanSession) {
        if (allowance?.check(LimitKind.PHOTOS) == false) return
        val holds = ArrayList<(() -> Unit)?>()
        for (page in mine.pages) {
            if (allowance == null) holds += null else holds += allowance.take(LimitKind.PHOTOS, quietly = true) ?: break
        }
        // An import may have taken the last place since the check.
        if (holds.isEmpty()) {
            allowance?.refuse(LimitKind.PHOTOS)
            return
        }
        error = null
        notice = null
        dropPreview()
        closeUndo()
        retakingId = null
        step = ScanStep.SEALING
        resumeIdle = holdIdle()
        val stamp = now()
        val job = PhotoJob(
            mine,
            mine.pages.map { it.id },
            mine.pages.map(::specOf),
            holds,
            quality.longSide,
            stamp,
            zoneOffsetMs(stamp),
        )
        savePhoto(job, 0)
    }

    /** Page [at] of [job]: rendered on the scanner's thread, stored on the vault's, then the next. */
    private fun savePhoto(job: PhotoJob, at: Int) {
        val keep = sharer != null
        scanWorker {
            val photo = if (stopped(job.mine)) null else runCatching { platform.photo(job.specs[at], job.longSide) }.getOrNull()
            worker {
                var stored: ScanStored? = null
                var copy: ScanOutput? = null
                val name = ScanSaver.photoName(job.stamp, job.offset, at + 1, job.specs.size, photo?.extension ?: "jpg")
                try {
                    // Checked once more, immediately before addItem.
                    if (photo != null && !stopped(job.mine)) {
                        stored = runCatching { store.savePhoto(photo, name, job.stamp - at) }.getOrNull()
                        if (keep && stored != null) copy = ScanOutput(name, photo.mimeType, WipingByteSink().also { it.write(photo.jpeg, 0, photo.jpeg.size) })
                    }
                } finally {
                    photo?.wipe()
                }
                main {
                    if (stored != null) job.items += stored
                    copy?.let { job.outputs += it }
                    if (stored != null && at + 1 < job.holds.size && !stopped(job.mine)) {
                        savePhoto(job, at + 1)
                    } else {
                        photosEnded(job)
                    }
                }
            }
        }
    }

    private fun photosEnded(job: PhotoJob) {
        job.holds.forEach { it?.invoke() }
        // As [saveEnded]: what was stored is in the vault, and an owner who has left is not moved.
        if (job.mine !== session || job.mine.ended) {
            job.outputs.forEach(ScanOutput::wipe)
            return
        }
        resumeIdle?.invoke()
        resumeIdle = null
        val done = job.items.size
        when {
            done == job.pages.size -> {
                val first = job.items.first()
                wipePictures()
                saved = SavedScan(first.item, done, null, photos = true, bytes = job.items.sumOf { it.bytes }, name = first.name)
                keepOutputs(job.outputs)
                step = ScanStep.SAVED
                first.item?.let(onSaved)
            }
            done == 0 -> {
                job.outputs.forEach(ScanOutput::wipe)
                step = ScanStep.SAVE
                if (!store.closed) error = "The scan could not be saved. Try again."
            }
            else -> {
                // The pages not saved stay; Share makes them afresh from those.
                job.outputs.forEach(ScanOutput::wipe)
                step = ScanStep.SAVE
                job.pages.take(done).forEach(session::remove)
                selectedId = session.pages.firstOrNull()?.id
                // Every place held was used: it was the limit that stopped it.
                partial = PartialScan(done, job.pages.size - done, limit = done == job.holds.size)
                job.items.first().item?.let(onSaved)
            }
        }
    }

    private fun saveEnded(mine: ScanSession, stored: ScanStored?, pages: Int, folderName: String?, outputs: List<ScanOutput>) {
        // A scan ended meanwhile has already let the idle lock count again. If its file was stored it is in the vault,
        // and nothing here should move the owner, who has left.
        if (mine !== session || mine.ended) {
            outputs.forEach(ScanOutput::wipe)
            return
        }
        resumeIdle?.invoke()
        resumeIdle = null
        if (stored != null) {
            wipePictures()
            saved = SavedScan(stored.item, pages, folderName, bytes = stored.bytes, name = stored.name)
            keepOutputs(outputs)
            step = ScanStep.SAVED
            stored.item?.let(onSaved)
        } else {
            outputs.forEach(ScanOutput::wipe)
            step = ScanStep.SAVE
            if (!store.closed) error = "The scan could not be saved. Try again."
        }
    }

    fun dismissError() {
        error = null
    }

    // ---- Share (P23.3, the locked scanner) -------------------------------------------

    /** What the last save sealed, in memory, for Share on the Saved page. Wiped when the scan ends or "Scan another". */
    private var kept: List<ScanOutput> = emptyList()

    /** The files a share is reading now; they are wiped (if no longer [kept]) when it has read them. */
    private var lent: List<ScanOutput>? = null

    /** Share is being made ready, or the files are being copied for the share sheet. */
    var sharing by mutableStateOf(false)
        private set

    /** Why the last Share did not open the share sheet, for one line; null otherwise. */
    var shareError by mutableStateOf<String?>(null)
        private set

    /** Share is offered: the locked scanner, on the Save page with pages, or on the Saved page with what was sealed. */
    val canShare: Boolean
        get() = sharer != null && when (step) {
            ScanStep.SAVE -> session.pages.isNotEmpty()
            ScanStep.SAVED -> keptCount > 0
            else -> false
        }

    /** How many files the Saved page's Share sends. */
    var keptCount by mutableIntStateOf(0)
        private set

    private fun keepOutputs(outputs: List<ScanOutput>) {
        dropKept()
        kept = outputs
        keptCount = outputs.size
    }

    private fun dropKept() {
        val old = kept
        kept = emptyList()
        keptCount = 0
        // Being read by a share: wiped when it is done with them.
        if (old !== lent) old.forEach(ScanOutput::wipe)
    }

    fun dismissShareError() {
        shareError = null
    }

    /**
     * Share (P23.3): only the scan just made, from memory. On the Saved page, what was sealed; on the Save page, the
     * pages as the format and quality chosen would save them, made now and wiped once the share has read them.
     */
    fun share() {
        val sharer = sharer ?: return
        if (sharing || saving || !canShare) return
        shareError = null
        when (step) {
            ScanStep.SAVED -> lend(sharer, kept)
            ScanStep.SAVE -> makeForShare(sharer)
            else -> {}
        }
    }

    private fun lend(sharer: ScanSharer, files: List<ScanOutput>) {
        sharing = true
        lent = files
        sharer.share(files) { failed ->
            lent = null
            sharing = false
            // Made for this share, or let go of meanwhile (the scan ended, or "Scan another").
            if (files !== kept) files.forEach(ScanOutput::wipe)
            shareError = failed
        }
    }

    private fun makeForShare(sharer: ScanSharer) {
        val mine = session
        if (mine.ended || mine.pages.isEmpty()) return
        val photos = format == ScanFormat.PHOTOS
        if (!photos && ScanEstimate.verdict(estimatedBytes) == ScanEstimate.Verdict.TOO_LARGE) {
            error = ScanEstimate.tooLargeText(quality)
            return
        }
        sharing = true
        val specs = mine.pages.map(::specOf)
        val longSide = quality.longSide
        val jpegQuality = quality.jpegQuality
        val mark = watermark
        val stamp = now()
        val offset = zoneOffsetMs(stamp)
        val pdfName = ScanSaver.fileName(name, stamp, offset)
        scanWorker {
            val made = ArrayList<ScanOutput>()
            var ok = true
            try {
                if (photos) {
                    for ((i, spec) in specs.withIndex()) {
                        if (stopped(mine)) break
                        val photo = runCatching { platform.photo(spec, longSide) }.getOrNull()
                        if (photo == null) {
                            ok = false
                            break
                        }
                        try {
                            val sink = WipingByteSink().also { it.write(photo.jpeg, 0, photo.jpeg.size) }
                            made += ScanOutput(ScanSaver.photoName(stamp, offset, i + 1, specs.size, photo.extension), photo.mimeType, sink)
                        } finally {
                            photo.wipe()
                        }
                    }
                } else {
                    val sink = WipingByteSink()
                    val written = runCatching { !stopped(mine) && platform.writePdf(specs, longSide, sink, jpegQuality, mark) { stopped(mine) } }.getOrDefault(false)
                    if (written) made += ScanOutput(pdfName, PDF_MIME, sink) else {
                        sink.wipe()
                        ok = false
                    }
                }
            } catch (_: Throwable) {
                ok = false
            }
            main {
                if (!ok || stopped(mine) || mine !== session || made.size != (if (photos) specs.size else 1)) {
                    made.forEach(ScanOutput::wipe)
                    sharing = false
                    if (!stopped(mine) && mine === session) shareError = SHARE_FAILED
                    return@main
                }
                sharing = false
                lend(sharer, made)
            }
        }
    }

    /** A page as the PDF or a photo draws it (P34: with its marks, and flat for a card sheet). */
    private fun specOf(page: ScanPage) = ScanPageSpec(page.image, page.quad, page.cleanUp, page.marks, page.flat)

    private fun wipePictures() {
        closeUndo()
        session.end()
        dropPreview()
        forgetDrawing()
        allChosen = false
        opened = null
        chosen = false
        selectedId = null
        retakingId = null
        largeWarning = null
    }

    /**
     * Wipes every page and every small picture, and what was kept for Share; P34: the signature too, and lets the
     * corner model go. Idempotent.
     */
    fun end() {
        wipePictures()
        dropKept()
        closeNet()
        dropSignatures()
        watermark = null
        cancelCard()
        choosing = false
        liveChanged()
        step = ScanStep.CAMERA
        saved = null
        partial = null
        pickNote = null
        name = ""
        shareError = null
        resumeIdle?.invoke()
        resumeIdle = null
    }

    companion object {
        const val PDF_MIME = "application/pdf"
        const val JPEG_MIME = "image/jpeg"

        /** P34: a B&W page saved as a photo is a lossless grey PNG. */
        const val PNG_MIME = "image/png"

        /** The long side of the flattened copy Smart scan picks a look on. */
        const val SMART_SIDE = 400

        /** P23.3: Share could not make the files or copy them. */
        const val SHARE_FAILED = "The scan couldn't be shared. Try again."

        /** The long side of the Look view's picture. */
        const val PREVIEW_SIDE = 1200

        /** The long side of a page's picture on the Pages and Save pages. */
        const val COVER_SIDE = 480

        /** The long side of each of the look pictures. */
        const val LOOK_SIDE = 200

        /** The long side of a shot's small picture, for the camera's stack. */
        const val THUMBNAIL_SIDE = 256
    }
}
