package com.cairnlabs.core.imports

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.files.AddedRoute
import com.cairnlabs.core.files.MaybeSound
import com.cairnlabs.core.files.displayName
import com.cairnlabs.core.files.maybeSound
import com.cairnlabs.core.files.routeAdded
import com.cairnlabs.core.format.MediaSniffer
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.media.LocationNotRemovedException
import com.cairnlabs.core.media.LocationPlan
import com.cairnlabs.core.media.MadeThumbnail
import com.cairnlabs.core.media.MediaDetails

/**
 * One picked or shared item as the platform reads it (P17.3a). The pipeline ([ItemPipeline]) makes the
 * item from it; on Android it is a content URI (`AndroidImportSource`). Worker thread.
 */
interface ImportSource {
    /** The name the provider gives, or null. */
    fun displayName(): String?

    /** The type the provider declares, or null. */
    fun declaredType(): String?

    /** The provider's last-modified time, or null. */
    fun lastModified(): Long?

    /** Up to [count] first bytes, or null when it cannot be opened. */
    fun head(count: Int): ByteArray?

    /** The thumbnail and details, read from the original before it is encrypted; null if it will not decode. */
    fun thumbnail(video: Boolean): MadeThumbnail?

    /**
     * The first read of a type [LocationRemover.scans] ([LocationRemover.plan], at any position, so the picture and
     * video data are skipped, not read). Null when it cannot be opened.
     * @throws LocationNotRemovedException when it cannot be read at any position.
     */
    fun planLocation(mimeType: String): LocationPlan?

    /** A PDF's page count; 0 if it cannot be read. */
    fun pdfPages(): Int

    /** Opens the content and streams it, once, to [use], then closes it. False when it could not be opened. */
    fun stream(use: (ByteSource) -> Unit): Boolean

    /** Its size in bytes, or null when the provider cannot tell (a pipe). For the locked save's space check (P17.3 fix round). */
    fun size(): Long? = null

    /** The size the photo picker names for the file that was picked, where it can be held to it; else null ([isNotThePicked]). */
    fun pickedSize(): Long? = null
}

/**
 * P35.30: whether the file handed over, of [size] bytes, is not the one that was picked. Seen on Android 12 (OnePlus 7T): a
 * photo or video deleted on the phone and another put under its name (or one changed in place) has the old one's id, and
 * the photo picker then opens the **old** file. One of exactly the same size cannot be told.
 *
 * Videos too, by size alone: Android hands one over converted, so in another size, only to an app that says it cannot play
 * the newer kinds. If that ever happens, the import is refused with a way round it; nothing wrong is stored.
 */
internal fun isNotThePicked(pickedSize: Long?, size: Long?): Boolean =
    pickedSize != null && pickedSize > 0 && size != null && pickedSize != size

/**
 * Whether a content URI ([authority], [segments] of its path) is one of the phone's own files in Android's photo picker:
 * `content://media/picker/0/com.android.providers.media.photopicker/media/<id>`, or `picker_get_content`; `10@media` for
 * another profile. Only there is the size it names the file's: a cloud photo, or another provider's, may come in another.
 */
internal fun isPhonesOwnPick(authority: String?, segments: List<String>): Boolean =
    authority?.substringAfterLast('@') == "media" && "com.android.providers.media.photopicker" in segments

/**
 * Where a made item is written (P17.3a): the open vault ([UnlockedVaultV2.itemSink]) or, while locked, the inbox
 * (P17.3b). Worker thread. [content] streams; the caller wipes [thumbnail].
 */
fun interface ItemSink {
    fun write(item: NewItemV2, content: ByteSource, thumbnail: ByteArray?)
}

/** The open vault as an [ItemSink]: [UnlockedVaultV2.addItem]. */
fun UnlockedVaultV2.itemSink(): ItemSink = ItemSink { item, content, thumbnail -> addItem(item, content, thumbnail) }

/**
 * The import pipeline (P6.2, P16.5; split out in P17.3a): **making** an item, from the bytes of what was picked or
 * shared, is one code path whatever it is written to, so what is removed cannot differ between the open vault and
 * the locked inbox. Worker thread.
 *
 * 1. **The type comes from the file's first bytes** ([MediaSniffer], [routeAdded]), not from what the provider
 *    says. [addMedia] refuses anything that is not a known photo or video; [addAny] keeps anything else as a file.
 * 2. **The thumbnail and details** (capture date, size, length) are read from the original; one that will not
 *    decode leaves the item without a thumbnail, for `MissingThumbnails` to try later.
 * 3. **Nothing is removed** (P21.21, Owner 2026-11-29): the vault stores what the phone hands it, byte for byte, and
 *    `modified_on_import` stays false. (Android itself may have removed a photo's location before the app sees it.)
 * 4. **The content streams** into the [ItemSink], which encrypts it chunk by chunk: it is never held whole in
 *    memory and nothing but the encrypted item touches the disk.
 *    A file that is not the one the owner picked is refused first ([isNotThePicked], P35.30).
 * 5. **The free limits** (Phase 11 §4.2): [allowed] is asked, with the type the bytes say, before anything is read
 *    further. The open vault's imports pass `ItemAllowance.importing`'s check; a share saved while locked is never limited.
 */
object ItemPipeline {
    const val HEAD_BYTES = 32
    private const val PDF = "application/pdf"

    /**
     * A photo or video (the photo picker's import, P6.2). [now] is the `added_at`; [source] the item's `source`
     * (0: none recorded, as the photo picker's import has always written).
     */
    fun addMedia(src: ImportSource, sink: ItemSink, now: () -> Long, source: Long = 0, allowed: (mediaType: Long) -> Boolean = { true }): ImportItemResult {
        val head = runCatching { src.head(HEAD_BYTES) }.getOrNull() ?: return ImportItemResult.FAILED
        val guess = MediaSniffer.sniff(head)
        VaultCrypto.wipe(head)
        if (guess.mediaType != ItemV2.MEDIA_PHOTO && guess.mediaType != ItemV2.MEDIA_VIDEO) return ImportItemResult.NOT_MEDIA
        val video = guess.mediaType == ItemV2.MEDIA_VIDEO
        if (!allowed(guess.mediaType)) return if (video) ImportItemResult.OVER_VIDEO_LIMIT else ImportItemResult.OVER_PHOTO_LIMIT

        // P21.23 (Owner 2026-11-29): the file's own name is kept, so Save to device and search use it; none, none kept.
        val name = src.displayName()?.takeIf { it.isNotBlank() }?.let(::displayName).orEmpty()
        val made: MadeThumbnail? = runCatching { src.thumbnail(video) }.getOrNull()
        val details = made?.details ?: MediaDetails(width = 0, height = 0, durationMs = 0, createdAt = 0)
        try {
            if (isNotThePicked(src.pickedSize(), src.size())) return ImportItemResult.ANOTHER_FILE
            // P21.21 (Owner 2026-11-29): stored as received, byte for byte; nothing is removed on the way in.
            val opened = src.stream { raw ->
                sink.write(
                    NewItemV2(
                        mediaType = guess.mediaType,
                        mimeType = guess.mimeType,
                        createdAt = details.createdAt,
                        addedAt = now(),
                        width = details.width,
                        height = details.height,
                        durationMs = details.durationMs,
                        modifiedOnImport = false,
                        source = source,
                        originalName = name,
                    ),
                    raw,
                    made?.jpeg,
                )
            }
            if (!opened) return ImportItemResult.FAILED
        } finally {
            made?.jpeg?.let(VaultCrypto::wipe)
        }
        return ImportItemResult.ADDED
    }

    /**
     * Anything (the system file picker's import and another app's share, P16.5): a photo or video goes to the
     * library through [addMedia], as received; anything else becomes a FILE with its name, the
     * provider's last-modified time as its date (0 if there is none) and, for a PDF, its page count.
     * [mediaSource] is the `source` a photo or video gets (P17.3a: 0, as before).
     *
     * An MP4 that holds only sound (an `.m4a`) becomes a recording, as the Audio tab adds it, and no free limit counts it.
     */
    fun addAny(
        src: ImportSource,
        sink: ItemSink,
        now: () -> Long,
        source: Long,
        mediaSource: Long = 0,
        pageCounts: Boolean = true,
        allowed: (mediaType: Long) -> Boolean = { true },
    ): ImportItemResult {
        val name = src.displayName()
        val declared = src.declaredType()
        val head = runCatching { src.head(HEAD_BYTES) }.getOrNull() ?: return ImportItemResult.FAILED
        val route = routeAdded(head, declared, name)
        val sound = maybeSound(head, declared, name)
        VaultCrypto.wipe(head)
        if (sound != null) soundLength(src, sound)?.let { return addSound(src, sink, now, sound.mimeType, it, name, source) }
        return when (route) {
            AddedRoute.Media -> addMedia(src, sink, now, mediaSource, allowed)
            is AddedRoute.File ->
                if (allowed(ItemV2.MEDIA_FILE)) addFile(src, sink, now, route.mimeType, name, source, pageCounts) else ImportItemResult.OVER_FILE_LIMIT
        }
    }

    /** The photo picker's import (P6.2): a photo or video, `source` 3 (spec §8.3 field 25; 0 before P17.3). */
    fun pickedMedia(src: ImportSource, sink: ItemSink, now: () -> Long, allowed: (mediaType: Long) -> Boolean = { true }): ImportItemResult =
        addMedia(src, sink, now, ItemV2.SOURCE_IMPORT, allowed)

    /** The file picker's import ([source] 3) or an open vault's share ([source] 4) (P16.5): photos and videos record it too (P17.3). */
    fun picked(src: ImportSource, sink: ItemSink, now: () -> Long, source: Long, allowed: (mediaType: Long) -> Boolean = { true }): ImportItemResult =
        addAny(src, sink, now, source, mediaSource = source, allowed = allowed)

    /**
     * A share saved while locked (P17.3), `source` 4 for everything. The page count is not read (review M6: kind 2
     * cannot carry it, so `PdfRenderer` would parse an untrusted file for nothing); [AfterFoldIn] reads it after the unlock.
     */
    fun sharedLocked(src: ImportSource, sink: ItemSink, now: () -> Long): ImportItemResult =
        addAny(src, sink, now, ItemV2.SOURCE_SHARE_IN, mediaSource = ItemV2.SOURCE_SHARE_IN, pageCounts = false)

    /**
     * How long [src] plays when it is sound alone; null when it has a picture, so it is a video as before. One the phone
     * cannot open is sound only if its own brand says so.
     */
    private fun soundLength(src: ImportSource, sound: MaybeSound): Long? {
        val made = runCatching { src.thumbnail(video = true) }.getOrNull()
        made?.jpeg?.let(VaultCrypto::wipe)
        val details = made?.details ?: return if (sound.certain) 0L else null
        return if (details.width > 0 || details.height > 0) null else details.durationMs
    }

    /** As `AndroidAudioImporter` adds one: its own name, its last-modified time (now if there is none), its length, no picture. */
    private fun addSound(src: ImportSource, sink: ItemSink, now: () -> Long, mimeType: String, durationMs: Long, name: String?, source: Long): ImportItemResult {
        val added = now()
        val createdAt = src.lastModified()?.takeIf { it > 0 } ?: added
        val opened = src.stream { content ->
            sink.write(
                NewItemV2(
                    mediaType = ItemV2.MEDIA_AUDIO,
                    mimeType = mimeType,
                    createdAt = createdAt,
                    addedAt = added,
                    durationMs = durationMs,
                    originalName = displayName(name),
                    source = source,
                ),
                content,
                null,
            )
        }
        return if (opened) ImportItemResult.ADDED else ImportItemResult.FAILED
    }

    private fun addFile(src: ImportSource, sink: ItemSink, now: () -> Long, mimeType: String, name: String?, source: Long, pageCounts: Boolean): ImportItemResult {
        val createdAt = src.lastModified()?.takeIf { it > 0 } ?: 0L
        val pages = if (mimeType == PDF && pageCounts) src.pdfPages() else 0
        val opened = src.stream { content ->
            sink.write(
                NewItemV2(
                    mediaType = ItemV2.MEDIA_FILE,
                    mimeType = mimeType,
                    createdAt = createdAt,
                    addedAt = now(),
                    originalName = displayName(name),
                    source = source,
                    pageCount = pages.toLong(),
                ),
                content,
                null,
            )
        }
        return if (opened) ImportItemResult.ADDED else ImportItemResult.FAILED
    }
}
