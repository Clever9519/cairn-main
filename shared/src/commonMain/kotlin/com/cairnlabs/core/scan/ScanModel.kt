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
     * (the JVM tests) or it fails, and the finder then uses its fallback. On iPhone (P33.11) Apple's Vision, part of iOS,
     * in its place ([CornerNet.guess]). On the scanner's thread.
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
    private var previewToken = 0

    /** The selected page in each look, small: the four pictures under the Look view. Wiped like [preview]. */
    var looks by mutableStateOf<Map<CleanUp, ScanImage>>(emptyMap())
        private set
    private var looksToken = 0

    /** Covers asked for and not yet drawn, by page, so one is not drawn twice. */
    private val drawing = HashMap<Int, CoverKey>()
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
                drawing.remove(frontId)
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
        get() = gallery != null && hasCamera && !session.ended && step == ScanStep.CAMERA && retakingId == null && !picking && !isFull

    /** "+": opens the picker for as many photos as still fit. */
    fun pickPhotos() {
        val from = gallery ?: return
        if (!canPickPhotos) return
        val room = ScanSession.MAX_PAGES - pageCount
        if (room <= 0) return
        picking = true
        pickNote = null
        val mine = session
        from.pick(room) { result ->
            picking = false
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
        if (mine.ended || handles.isEmpty()) return
        val room = (ScanSession.MAX_PAGES - pageCount).coerceAtLeast(0)
        val taken = handles.take(room)
        val leftOut = handles.size - taken.size
        if (taken.isEmpty()) {
            pickNote = leftOutText(leftOut)
            return
        }
        var pending = taken.size
        var unreadable = 0
        decoding += taken.size
        for (handle in taken) {
            scanWorker {
                val bytes = if (stopped(mine)) null else runCatching { from.read(handle) }.getOrNull()
                val image = bytes?.let { runCatching { platform.decodeJpeg(it) }.getOrNull() }
                bytes?.let(VaultCrypto::wipe)
                val thumb = image?.let { runCatching { platform.thumbnail(it, THUMBNAIL_SIDE) }.getOrNull() }
                val found = image?.let { findPage(it, null, smart = true) } ?: Found.NONE
                main {
                    arrived(mine, null, image, thumb, found = found, done = { added ->
                        if (!added) unreadable++
                        pending--
                        if (pending == 0 && mine === session && !mine.ended) pickNote = pickText(leftOut, unreadable)
                    })
                }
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
            if (step == ScanStep.CAMERA || selectedId == replace) {
                dropPreview()
                selectedId = page.id
            }
            // Back to the page just retaken, to check its corners.
            if (step == ScanStep.CAMERA) {
                view = ScanView.CORNERS
                step = ScanStep.EDIT
            }
            return done(true)
        }
        val page = mine.add(image, thumbnail = thumb, cleanUp = found.look, found = found.quad)
        if (page == null) {
            if (!mine.ended) failed++
            return done(false)
        }
        if (selectedId == null) selectedId = page.id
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
        }
        liveChanged()
    }

    /** The step or Doc scan changed: frames are read only on the camera, and the outline is forgotten off it. */
    private fun liveChanged() {
        framesWanted = docOpen && stepState == ScanStep.CAMERA && !session.ended
        if (!framesWanted) {
            tracker.reset()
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

    /** Done, or the stack of pages, in the camera: the Pages page. */
    fun review() {
        if (session.ended || session.pages.isEmpty()) return
        retakingId = null
        if (selected == null) selectedId = session.pages.first().id
        showPages()
    }

    fun showPages() {
        if (saving || step == ScanStep.SAVED) return
        notice = null
        dropPreview()
        step = ScanStep.PAGES
    }

    /** Back to the camera for more pages ("Add a page", and Back on the Pages page). */
    fun backToCamera() {
        if (saving || !hasCamera || step == ScanStep.SAVED) return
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
        if (!hasCamera || step != ScanStep.EDIT) return
        val id = selected?.id ?: return
        dropPreview()
        retakingId = id
        step = ScanStep.CAMERA
    }

    /** Back in the camera during a retake: the page stays as it was, open in the editor. */
    fun cancelRetake() {
        val id = retakingId ?: return
        retakingId = null
        edit(id)
    }

    /** Next on the Pages page: Save as PDF, once every shot has arrived. */
    fun toSave() {
        if (step != ScanStep.PAGES || session.pages.isEmpty() || arriving) return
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
        ScanStep.EDIT -> if (!hasCamera && session.pages.isEmpty()) {
            false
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
        session = ScanSession()
        drawing.clear()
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
        selectedId = id
        notice = null
        dropPreview()
    }

    /** The pager: the page [by] places on from the open one, if there is one. */
    fun selectNeighbour(by: Int) {
        val at = session.pages.indexOfFirst { it.id == selectedId }
        if (at < 0) return
        session.pages.getOrNull(at + by)?.let { select(it.id) }
    }

    fun showView(next: ScanView) {
        if (saving || next == view) return
        view = next
        if (next == ScanView.CORNERS) dropPreview()
    }

    fun dragCorner(corner: Int, x: Float, y: Float) {
        if (saving) return
        selectedId?.let { session.dragCorner(it, corner, x, y) }
    }

    /** P32.8: edge [edge] of the open page shifted by ([dx], [dy]) page pixels from the corners it had at [from]. */
    fun dragEdge(edge: Int, from: ScanQuad, dx: Float, dy: Float) {
        if (saving) return
        selectedId?.let { session.dragEdge(it, edge, from, dx, dy) }
    }

    /** A look for the open page; any look fits (P32.2: the limit is pages, not looks). */
    fun setCleanUp(cleanUp: CleanUp) {
        if (saving) return
        val id = selectedId ?: return
        if (session.setCleanUp(id, cleanUp)) notice = null
    }

    /** P27.5 (S8): the open page's look for every page. */
    fun setCleanUpForAll() {
        if (saving) return
        val look = selectedId?.let { session.page(it)?.cleanUp } ?: return
        if (session.setCleanUpForAll(look)) notice = null
    }

    /** Turns the open page's saved result a quarter clockwise. */
    fun rotate() {
        if (saving) return
        selectedId?.let(session::rotate)
    }

    /** "Whole photo": the corners on the photo's edges, keeping its turns. */
    fun resetCorners() {
        if (saving) return
        selectedId?.let(session::wholeQuad)
    }

    /** P34 "Auto": the corners back on the edges the finder found; false when it found none. */
    fun autoCorners(): Boolean {
        if (saving) return false
        return selectedId?.let(session::autoQuad) ?: false
    }

    /** P34: the open page found its edges, so "Auto" is offered. */
    val canAutoCorners: Boolean get() = selected?.found != null

    // ---- P34: black-out boxes, the signature and the watermark --------------------------

    /** Markup (black-out boxes and the signature) for the open page, from its editor. */
    fun markup() {
        if (saving || step != ScanStep.EDIT || selected == null) return
        dropPreview()
        step = ScanStep.MARKUP
    }

    /** The open page's marks, normalised on the page as it will be saved. */
    fun setMarks(marks: List<PageMark>) {
        if (saving) return
        selectedId?.let { session.setMarks(it, marks) }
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
        session.remove(id)
        drawing.remove(id)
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

    fun move(from: Int, to: Int) {
        if (!saving) session.move(from, to)
    }

    // ---- Small pictures -----------------------------------------------------------

    /** Draws, small, every page that has no picture of itself as it will now be saved. */
    fun requestCovers() {
        val mine = session
        if (mine.ended) return
        for (page in mine.pages) {
            val key = page.key
            val id = page.id
            if (page.coverKey == key || drawing[id] == key) continue
            drawing[id] = key
            val image = page.image
            scanWorker {
                val out = if (mine.ended) null else runCatching { platform.render(image, key.quad, key.cleanUp, COVER_SIDE, key.marks, key.flat) }.getOrNull()
                main {
                    if (mine === session && drawing[id] == key) drawing.remove(id)
                    if (out != null) mine.setCover(id, out, key)
                }
            }
        }
    }

    /** Renders the selected page as it will be saved, small, for the Look view. Answers replace older requests. */
    fun requestPreview() {
        val page = selected ?: return
        val mine = session
        if (mine.ended) return
        val token = ++previewToken
        val image = page.image
        val quad = page.quad
        val cleanUp = page.cleanUp
        val marks = page.marks
        val flat = page.flat
        previewing = true
        scanWorker {
            val out = if (mine.ended) null else runCatching { platform.render(image, quad, cleanUp, PREVIEW_SIDE, marks, flat) }.getOrNull()
            main {
                if (token != previewToken || mine.ended) {
                    out?.wipe()
                    return@main
                }
                previewing = false
                val old = preview
                preview = out
                old?.wipe()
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
        scanWorker {
            val out = LinkedHashMap<CleanUp, ScanImage>()
            for (look in CleanUp.entries) {
                if (mine.ended) break
                runCatching { platform.render(image, quad, look, LOOK_SIDE, marks, flat) }.getOrNull()?.let { out[look] = it }
            }
            main {
                if (token != looksToken || mine.ended) {
                    out.values.forEach(ScanImage::wipe)
                    return@main
                }
                val old = looks
                looks = out
                old.values.forEach(ScanImage::wipe)
            }
        }
    }

    /** Wipes the Look view's pictures; answers still on their way are wiped when they come. */
    private fun dropPreview() {
        previewToken++
        previewing = false
        val old = preview
        preview = null
        old?.wipe()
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
        name = next
    }

    fun chooseQuality(next: ScanQuality) {
        if (!saving) quality = next
    }

    /** A note's scan is one attachment, so it stays a PDF. */
    fun chooseFormat(next: ScanFormat) {
        if (saving || forNote || next == format) return
        format = next
        largeWarning = null
        error = null
    }

    fun chooseFolder(id: ObjectId?) {
        if (saving || (id != null && folders.none { it.id == id })) return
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
                for (id in job.pages.take(done)) {
                    session.remove(id)
                    drawing.remove(id)
                }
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
        session.end()
        dropPreview()
        drawing.clear()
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
