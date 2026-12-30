package com.cairnlabs.core.smart.text

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.textReadingOn
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.format.v2.SmartShardCodec
import com.cairnlabs.core.scan.ScanArgb
import com.cairnlabs.core.smart.SmartFile
import com.cairnlabs.core.smart.SmartLook
import com.cairnlabs.core.smart.SmartModel

/**
 * Text search's model (private gallery 2b, built on Owner's go-ahead of 2026-12-23, awaiting his review): reads the words
 * in each photo, scans saved as photos included, into a text shard (§27.1 kind 1, `data` as [TextData]).
 *
 * [loadModels] loads the two networks on first use and they stay until [rest] or [close]; null: they could not be loaded,
 * so the first photo, or PDF page, that needs them ends this model's reading until the next unlock.
 * [modelsInBuild] false: this build carries none, and PDFs are read from their text layers alone. [decode] gives the
 * picture's pixels, turned upright, its longest side at most [PageReader.READ_SIDE], or null when it cannot be read now
 * (tried again after the next unlock). The pixels are wiped here once read.
 *
 * PDFs too (Owner 2026-12-25: "Pdf searching"): each page's text layer ([PdfText]); a page with too little of one is drawn
 * by [openPdf] at [PageReader.READ_SIDE] and read as a photo is, at most [PdfLines.MAX_PICTURE_PAGES] pages a PDF. All in
 * memory. The lines go into the same `data`, pages kept apart by [PdfLines]. Null [openPdf]: text layers only.
 */
class TextModel(
    override val modelId: String,
    private val loadModels: () -> OcrModels?,
    private val decode: (SmartFile) -> ScanArgb?,
    private val openPdf: ((ByteArray) -> PdfPictures?)? = null,
    private val modelsInBuild: Boolean = true,
) : SmartModel {
    override val kind: Long = SmartShard.KIND_TEXT

    private var reader: PageReader? = null
    private var models: OcrModels? = null
    private var failed = false

    override fun wants(item: ItemV2): Boolean = item.mediaType == ItemV2.MEDIA_PHOTO || PdfLines.isPdf(item)

    /** Off until the owner turns on text reading in Smart features (§27.1 `text_on`). */
    override fun isOn(vault: UnlockedVaultV2): Boolean = vault.textReadingOn

    override fun look(file: SmartFile, keepGoing: () -> Boolean): SmartLook {
        val goOn = GoOn(keepGoing)
        if (PdfLines.isPdf(file)) return lookPdf(file, goOn)
        val engine = engine() ?: return SmartLook.NoModel
        val img = decode(file) ?: return SmartLook.Unreadable
        val lines = try {
            if (!goOn()) return SmartLook.Stopped
            engine.read(img, goOn)
        } finally {
            img.wipe()
        }
        return try {
            if (goOn.stopped) SmartLook.Stopped else SmartLook.Found(TextData.encode(lines))
        } finally {
            lines.forEach { it.wipe() }
        }
    }

    /**
     * `keepGoing`, remembering a no. Told to stop even once, what was read may be cut short. Never told, it is whole, also
     * when a pause comes right after, and the loop keeps it.
     */
    private class GoOn(private val ask: () -> Boolean) : () -> Boolean {
        var stopped = false
            private set

        override fun invoke(): Boolean = ask().also { if (!it) stopped = true }
    }

    /**
     * A PDF: found, but empty, when it is too large, not a PDF or has no text. Unreadable when every page it tried to
     * draw failed and nothing was found; no model when the reading models would not load for a page that needs them.
     * Both are tried again after the next unlock. A drawing that failed because of the PDF itself (too slow, or it
     * ended the drawing process: [PdfPictures.badPages]) is not tried again: that page counts as read, and after
     * [PdfLines.MAX_BAD_PAGES] such pages no more are drawn, so one bad PDF cannot hold up reading at every unlock.
     */
    private fun lookPdf(file: SmartFile, keepGoing: GoOn): SmartLook {
        val pdf = PdfBytes.read(file) ?: return SmartLook.Found(ByteArray(0))
        val lines = ArrayList<ReadLine>()
        var layer: PdfTextLayer? = null
        var drawer: PdfPictures? = null
        var opened = false
        var drawFailed = false
        try {
            if (!keepGoing()) return SmartLook.Stopped
            val read = PdfText.read(pdf, maxBytes = SmartShardCodec.MAX_ENTRY_BYTES, keepGoing = keepGoing).also { layer = it }
            if (!keepGoing()) return SmartLook.Stopped
            fun pictures(): PdfPictures? {
                if (!opened) {
                    opened = true
                    if (modelsInBuild) drawer = runCatching { openPdf?.invoke(pdf) }.getOrNull()
                }
                return drawer
            }
            // No page list found (a damaged or unusual file): the drawn PDF says how many pages there are.
            val count = minOf(PdfLines.MAX_PAGES, read.pageCount.takeIf { it > 0 } ?: (pictures()?.pageCount ?: 0))
            var drawn = 0
            for (page in 0 until count) {
                if (!keepGoing()) return SmartLook.Stopped
                if (PdfLines.full(lines)) break
                val text = read.pages.getOrNull(page).orEmpty()
                if (PdfText.enough(text)) {
                    lines += PdfLines.fromText(page, text)
                    continue
                }
                var seen: List<ReadLine> = emptyList()
                // No way to draw pages on this phone is not a failure: such a page keeps what its text layer has.
                val drawing = if (drawn < PdfLines.MAX_PICTURE_PAGES) pictures() else null
                if (drawing != null && drawing.badPages < PdfLines.MAX_BAD_PAGES) {
                    // The page needs reading as a picture: models that would not load mean trying again later.
                    val engine = engine() ?: return SmartLook.NoModel
                    drawn++
                    val badBefore = drawing.badPages
                    val img = drawing.page(page, PageReader.READ_SIDE)
                    if (img == null) {
                        // A page that would not draw now is a failure; one this PDF made fail is read as it is.
                        if (drawing.badPages == badBefore) drawFailed = true
                    } else {
                        seen = try { engine.read(img, keepGoing) } finally { img.wipe() }
                    }
                }
                if (seen.isNotEmpty()) {
                    lines += PdfLines.fromPicture(page, seen)
                } else {
                    lines += PdfLines.fromText(page, text)
                }
            }
            if (keepGoing.stopped) return SmartLook.Stopped
            if (drawFailed && lines.isEmpty()) return SmartLook.Unreadable
            return SmartLook.Found(TextData.encode(lines))
        } finally {
            // The text layer's arrays are the same as the lines' that came from it: wiped either way.
            lines.forEach { it.wipe() }
            layer?.wipe()
            drawer?.let { p -> runCatching { p.close() } }
            VaultCrypto.wipe(pdf)
        }
    }

    private fun engine(): PageReader? {
        if (failed) return null
        reader?.let { return it }
        val loaded = runCatching { loadModels() }.getOrNull()
        if (loaded == null) {
            failed = true
            return null
        }
        models = loaded
        return PageReader(loaded).also { reader = it }
    }

    override fun rest() {
        runCatching { models?.close() }
        models = null
        reader = null
    }

    override fun close() {
        rest()
        // Models that would not load are tried again after the next unlock.
        failed = false
    }
}

/**
 * The model id of the text models this build carries (`assets/smart/`, README there): it changes with either file or with
 * [PageReader]'s preparation, so every text shard is built again (§27.3). Swapping in Marble Scan's PP-OCRv5 pair means
 * new files, a new id here, and new hashes in `TextModelFileTest`. r2 (2026-12-26): pages on their side.
 */
const val TEXT_MODEL_ID = "ppocrv6s-det-d1de8192-rec-63265309-r2"
