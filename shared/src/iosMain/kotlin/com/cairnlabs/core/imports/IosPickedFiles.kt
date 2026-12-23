package com.cairnlabs.core.imports

import com.cairnlabs.core.backup.openPosixRead
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.files.FileMark
import com.cairnlabs.core.files.OriginalsResult
import com.cairnlabs.core.files.audioMimeFor
import com.cairnlabs.core.files.displayName
import com.cairnlabs.core.files.mayDelete
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.media.IosImages
import com.cairnlabs.core.media.IosVideoFacts
import com.cairnlabs.core.media.LocationPlan
import com.cairnlabs.core.media.MadeThumbnail
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.AVFoundation.AVURLAsset
import platform.CoreMedia.CMTimeGetSeconds
import platform.Foundation.NSFileCoordinator
import platform.Foundation.NSFileCoordinatorReadingWithoutChanges
import platform.Foundation.NSFileCoordinatorWritingForDeleting
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.PDFKit.PDFDocument
import platform.UniformTypeIdentifiers.UTType
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_MSEC
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_time
import platform.posix.QOS_CLASS_USER_INITIATED
import platform.posix.lstat
import platform.posix.stat
import kotlin.concurrent.AtomicInt
import kotlin.concurrent.AtomicReference
import kotlin.math.roundToLong

/*
 * P33.12: files picked in the Files app, added to the vault. Each is **read where it is**: no copy of it is made on the
 * phone (rule 6 on iPhone), and it is never changed. It is deleted only by [IosOriginals], after the owner tapped Delete.
 */

/**
 * One picked file, as the import's handle. Apple's right to read it ([scoped]) is taken only while it is used. [mark]
 * is what it looked like when it was added whole; null until then, or if it changed meanwhile.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosPickedOriginal(val url: NSURL) {
    @kotlin.concurrent.Volatile
    var mark: FileMark? = null

    val name: String? get() = url.lastPathComponent

    fun <T> scoped(block: () -> T): T {
        val began = url.startAccessingSecurityScopedResource()
        try {
            return block()
        } finally {
            if (began) url.stopAccessingSecurityScopedResource()
        }
    }

    /** As it is on disk now; null if it cannot be seen. */
    fun look(): FileMark? = url.path?.let(::markOf)
}

@OptIn(ExperimentalForeignApi::class)
private fun markOf(path: String): FileMark? = memScoped {
    val s = alloc<stat>()
    if (lstat(path, s.ptr) != 0) return null
    FileMark(s.st_size, s.st_mtimespec.tv_sec * 1000L + s.st_mtimespec.tv_nsec / 1_000_000L)
}

/** One picked file, read for [ItemPipeline], as `AndroidImportSource` is a content URI. Worker thread, inside [IosPickedOriginal.scoped]. */
@OptIn(ExperimentalForeignApi::class)
internal class IosPickedFile(private val original: IosPickedOriginal) : ImportSource {
    private var reader: FileSource? = null
    private var before: FileMark? = null

    /**
     * Opens the file. One kept in a cloud service (iCloud Drive, Google Drive) is brought onto the phone first by its
     * own app, which can take long, so this waits in short slices: [stop] (the vault locked) or the limit gives up.
     */
    fun open(stop: () -> Boolean): Boolean {
        val path = original.url.path ?: return false
        val got = AtomicReference<FileSource?>(null)
        // 0 waiting, 1 this import has it, 2 given up: then the block closes what it opened.
        val owner = AtomicInt(0)
        val arrived = dispatch_semaphore_create(0)
        val coordinator = NSFileCoordinator(filePresenter = null)
        dispatch_async(dispatch_get_global_queue(QOS_CLASS_USER_INITIATED.toLong(), 0u)) {
            coordinator.coordinateReadingItemAtURL(original.url, options = NSFileCoordinatorReadingWithoutChanges, error = null) { url ->
                val opened = runCatching { openPosixRead(url?.path ?: path) }.getOrNull()
                got.value = opened
                if (!owner.compareAndSet(0, 1)) {
                    got.value = null
                    opened?.close()
                }
            }
            dispatch_semaphore_signal(arrived)
        }
        var waited = 0L
        while (dispatch_semaphore_wait(arrived, dispatch_time(DISPATCH_TIME_NOW, SLICE_MS * NSEC_PER_MSEC.toLong())) != 0L) {
            waited += SLICE_MS
            if (stop() || waited >= LIMIT_MS) {
                if (owner.compareAndSet(0, 2)) {
                    coordinator.cancel()
                    return false
                }
                break // it opened just now
            }
        }
        val source = got.value ?: return false
        reader = source
        before = original.look()
        return true
    }

    /** The item is stored: the original may be offered for deletion if it did not change while it was read. */
    fun added() {
        val now = original.look()
        original.mark = now?.takeIf { it == before && it.size == reader?.size }
    }

    fun close() {
        reader?.let { runCatching { it.close() } }
        reader = null
    }

    override fun displayName(): String? = original.name

    override fun declaredType(): String? =
        original.url.pathExtension?.takeIf { it.isNotEmpty() }?.let { UTType.typeWithFilenameExtension(it)?.preferredMIMEType }

    override fun lastModified(): Long? = before?.modifiedMs

    override fun head(count: Int): ByteArray? {
        val source = reader ?: return null
        val n = minOf(count.toLong(), source.size).toInt()
        return ByteArray(n).also { if (n > 0) source.readFully(0, it, 0, n) }
    }

    override fun thumbnail(video: Boolean): MadeThumbnail? {
        if (video) return original.url.path?.let(IosVideoFacts::thumbnail)
        val source = reader ?: return null
        if (source.size !in 1..MAX_PHOTO_BYTES) return null
        val bytes = ByteArray(source.size.toInt())
        return try {
            source.readFully(0, bytes, 0, bytes.size)
            IosImages.thumbnail(bytes)
        } finally {
            VaultCrypto.wipe(bytes)
        }
    }

    /** Not read: what is added is stored as it is (P21.21). */
    override fun planLocation(mimeType: String): LocationPlan? = null

    override fun pdfPages(): Int = runCatching { PDFDocument(uRL = original.url).pageCount.toInt() }.getOrDefault(0)

    override fun stream(use: (ByteSource) -> Unit): Boolean {
        val source = reader ?: return false
        var at = 0L
        use(
            ByteSource { into ->
                val left = source.size - at
                if (left <= 0) {
                    -1
                } else {
                    val n = minOf(into.size.toLong(), left).toInt()
                    source.readFully(at, into, 0, n)
                    at += n
                    n
                }
            },
        )
        return true
    }

    override fun size(): Long? = reader?.size

    /** Its length as sound, or 0 when the phone cannot tell. */
    @Suppress("DEPRECATION") // the asset's synchronous property: this runs on the import's worker, which may wait
    fun soundLengthMs(): Long {
        val seconds = CMTimeGetSeconds(AVURLAsset(uRL = original.url, options = null).duration)
        return if (seconds.isFinite() && seconds > 0) (seconds * 1000).roundToLong() else 0L
    }

    companion object {
        const val SLICE_MS = 250L

        /** Ten minutes for a cloud service to hand the file over. */
        const val LIMIT_MS = 600_000L

        /** As the photo picker's largest picture for a thumbnail. */
        const val MAX_PHOTO_BYTES = 256L shl 20
    }
}

/** The Files app's import (P33.12), as `AndroidFileImporter` and `AndroidAudioImporter`. Worker thread. */
internal object IosFileImporter {

    /** Photos and videos go to the library, anything else becomes a file ([ItemPipeline.picked]). */
    fun importOne(
        vault: UnlockedVaultV2,
        handle: Any,
        now: () -> Long,
        source: Long,
        allowed: (mediaType: Long) -> Boolean,
    ): ImportItemResult = read(vault, handle) { file -> ItemPipeline.picked(file, vault.itemSink(), now, source, allowed) }

    /** A sound file becomes a recording with its own name, date and length; anything that is not sound fails. */
    fun importSound(vault: UnlockedVaultV2, handle: Any, now: () -> Long): ImportItemResult = read(vault, handle) { file ->
        val mime = audioMimeFor(file.declaredType(), file.displayName()) ?: return@read ImportItemResult.FAILED
        val added = now()
        val duration = file.soundLengthMs()
        val stored = file.stream { content ->
            vault.addItem(
                NewItemV2(
                    mediaType = ItemV2.MEDIA_AUDIO,
                    mimeType = mime,
                    createdAt = file.lastModified()?.takeIf { it > 0 } ?: added,
                    addedAt = added,
                    durationMs = duration,
                    originalName = displayName(file.displayName()),
                    source = ItemV2.SOURCE_IMPORT,
                ),
                content,
                null,
            )
        }
        if (stored) ImportItemResult.ADDED else ImportItemResult.FAILED
    }

    private fun read(vault: UnlockedVaultV2, handle: Any, use: (IosPickedFile) -> ImportItemResult): ImportItemResult {
        val original = handle as? IosPickedOriginal ?: return ImportItemResult.FAILED
        return autoreleasepool {
            original.scoped {
                val file = IosPickedFile(original)
                try {
                    if (!file.open(stop = { vault.isLocked })) {
                        ImportItemResult.FAILED
                    } else {
                        use(file).also { if (it == ImportItemResult.ADDED) file.added() }
                    }
                } finally {
                    file.close()
                }
            }
        }
    }
}

/**
 * Deletes the originals of files just added, **only after the owner tapped Delete** (P33.12; Owner: "original copy
 * should not be deleted without user consent"). Each goes only if it is still the very file that was added
 * ([mayDelete]); any other, or one its service will not delete, is named so the owner can. Worker thread.
 */
@OptIn(ExperimentalForeignApi::class)
internal object IosOriginals {
    fun delete(originals: List<IosPickedOriginal>): OriginalsResult {
        var deleted = 0
        val left = mutableListOf<String>()
        for (original in originals) {
            if (original.scoped { deleteOne(original) }) deleted++ else left += displayName(original.name)
        }
        return OriginalsResult(deleted, left)
    }

    private fun deleteOne(original: IosPickedOriginal): Boolean {
        if (original.mark == null) return false
        var gone = false
        NSFileCoordinator(filePresenter = null).coordinateWritingItemAtURL(
            original.url,
            options = NSFileCoordinatorWritingForDeleting,
            error = null,
        ) { url ->
            // Looked at again inside the coordination: nothing else can be writing it now.
            val path = url?.path
            if (url != null && path != null && mayDelete(original.mark, markOf(path))) {
                gone = NSFileManager.defaultManager.removeItemAtURL(url, error = null)
            }
        }
        return gone
    }
}
