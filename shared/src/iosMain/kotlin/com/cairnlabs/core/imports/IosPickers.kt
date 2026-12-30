package com.cairnlabs.core.imports

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.media.IosImages
import com.cairnlabs.core.media.LocationPlan
import com.cairnlabs.core.media.MadeThumbnail
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.autoreleasepool
import platform.Foundation.NSData
import platform.Foundation.NSItemProvider
import platform.Foundation.NSURL
import platform.PhotosUI.PHPickerConfiguration
import platform.PhotosUI.PHPickerConfigurationAssetRepresentationModeCurrent
import platform.PhotosUI.PHPickerConfigurationSelectionOrdered
import platform.PhotosUI.PHPickerFilter
import platform.PhotosUI.PHPickerResult
import platform.PhotosUI.PHPickerViewController
import platform.PhotosUI.PHPickerViewControllerDelegateProtocol
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIViewController
import platform.UIKit.modalInPresentation
import platform.UniformTypeIdentifiers.UTType
import platform.UniformTypeIdentifiers.UTTypeAudio
import platform.UniformTypeIdentifiers.UTTypeData
import platform.UniformTypeIdentifiers.UTTypeFolder
import platform.UniformTypeIdentifiers.UTTypeImage
import platform.UniformTypeIdentifiers.UTTypeItem
import platform.UniformTypeIdentifiers.conformsToType
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_MSEC
import platform.darwin.NSObject
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_time
import kotlin.concurrent.AtomicReference

/**
 * The topmost view controller under [root], to present a picker from. Main thread.
 */
internal fun topController(root: UIViewController?): UIViewController? {
    var top = root ?: return null
    while (true) top = top.presentedViewController ?: return top
}

/**
 * Apple's photo picker (P33.6), photos only for now (videos come with P33.10). It runs in its own process and needs
 * no access to the photo library (CLAUDE.md, rule 3 on iPhone); it opens on top of the app, so it needs no grace
 * (rule 5 on iPhone). The original file is asked for, not a converted copy, so the vault stores what the phone hands
 * it, as on Android (P21.21). Main thread.
 */
internal class IosPhotoPicker(private val root: () -> UIViewController?) {

    /** Held while the picker is open: Objective-C keeps only a weak reference to its delegate. */
    private var delegate: NSObject? = null
    private var open: PHPickerViewController? = null
    private var pending: ((List<NSItemProvider>) -> Unit)? = null

    /**
     * Opens the picker; [onPicked] gets the item providers, empty when cancelled or [close]d. It is called exactly once
     * for each open that returned true. False if it could not open.
     */
    fun open(onPicked: (List<NSItemProvider>) -> Unit): Boolean = open(scanRoom = null, onPicked)

    /** With [scanRoom], for Doc Scan's "+": photos only, at most that many, numbered and handed over in the order tapped. */
    fun open(scanRoom: Int?, onPicked: (List<NSItemProvider>) -> Unit): Boolean {
        // A picker that is no longer on screen but never called back must not block every later one: its caller is
        // told nothing was picked, and a new one opens.
        open?.let { earlier -> if (earlier.presentingViewController == null) finish(emptyList()) else return false }
        val from = topController(root()) ?: return false
        val configuration = PHPickerConfiguration()
        // P33.10b: photos and videos. A video comes as a file Apple's picker copies for us (IosPickedVideo).
        if (scanRoom == null) {
            configuration.filter = PHPickerFilter.anyFilterMatchingSubfilters(listOf(PHPickerFilter.imagesFilter, PHPickerFilter.videosFilter))
            configuration.selectionLimit = 0 // any number
        } else {
            configuration.filter = PHPickerFilter.imagesFilter
            configuration.selectionLimit = scanRoom.coerceAtLeast(1).toLong()
            configuration.selection = PHPickerConfigurationSelectionOrdered
        }
        configuration.preferredAssetRepresentationMode = PHPickerConfigurationAssetRepresentationModeCurrent
        val picker = PHPickerViewController(configuration = configuration)
        // No swipe down: the picker ends only through its delegate, so the idle hold is always given back.
        picker.modalInPresentation = true
        val done = object : NSObject(), PHPickerViewControllerDelegateProtocol {
            override fun picker(picker: PHPickerViewController, didFinishPicking: List<*>) {
                picker.dismissViewControllerAnimated(true, null)
                // One picker at a time, so whatever calls back is the open one. (Comparing the two references failed on
                // the iPhone 12, P33.6 first run: the photos were dropped and "+" stayed dead until a restart.)
                finish(didFinishPicking.filterIsInstance<PHPickerResult>().map { it.itemProvider })
            }
        }
        picker.delegate = done
        delegate = done
        open = picker
        pending = onPicked
        from.presentViewController(picker, animated = true, completion = null)
        return true
    }

    /** At a lock: the picker goes, and its caller is told nothing was picked. */
    fun close() {
        val picker = open ?: return
        picker.dismissViewControllerAnimated(false, null)
        finish(emptyList())
    }

    private fun finish(providers: List<NSItemProvider>) {
        val callback = pending
        open = null
        delegate = null
        pending = null
        callback?.invoke(providers)
    }
}

/**
 * The Files app's picker (P33.6): for the restore, one file or one folder; to add files to the vault, any number (P33.12). It opens on top of the app (no grace,
 * rule 5 on iPhone). The file is not copied in (`asCopy` false): the restore reads it where it is. Main thread.
 */
internal class IosDocumentPicker(private val root: () -> UIViewController?) {

    private var delegate: NSObject? = null
    private var open: UIDocumentPickerViewController? = null

    private var pending: ((List<NSURL>) -> Unit)? = null

    /** [onPicked] gets the URL, or null when cancelled. False if it could not open. */
    fun open(folder: Boolean, onPicked: (NSURL?) -> Unit): Boolean =
        open(listOfNotNull(if (folder) UTTypeFolder else UTTypeItem), several = false) { onPicked(it.firstOrNull()) }

    /** P33.12: files to add, any number, read where they are ([sounds]: sound files only). Empty when cancelled or [close]d. */
    fun openFiles(sounds: Boolean, onPicked: (List<NSURL>) -> Unit): Boolean =
        open(listOfNotNull(if (sounds) UTTypeAudio else UTTypeData), several = true, onPicked)

    /** At a lock: the picker goes, and its caller is told nothing was picked. */
    fun close() {
        val picker = open ?: return
        picker.dismissViewControllerAnimated(false, null)
        settle(emptyList())
    }

    private fun settle(urls: List<NSURL>) {
        val callback = pending
        open = null
        delegate = null
        pending = null
        callback?.invoke(urls)
    }

    private fun open(types: List<UTType>, several: Boolean, onPicked: (List<NSURL>) -> Unit): Boolean {
        // As the photo picker: one no longer on screen does not block the next, and its caller is told.
        open?.let { earlier -> if (earlier.presentingViewController == null) settle(emptyList()) else return false }
        val from = topController(root()) ?: return false
        val picker = UIDocumentPickerViewController(forOpeningContentTypes = types, asCopy = false)
        picker.allowsMultipleSelection = several
        // No swipe down: it ends only through its delegate, so the next restore can open it again.
        picker.modalInPresentation = true
        val done = object : NSObject(), UIDocumentPickerDelegateProtocol {
            override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
                finish(didPickDocumentsAtURLs.filterIsInstance<NSURL>())
            }

            override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
                finish(emptyList())
            }

            private fun finish(urls: List<NSURL>) {
                // One picker at a time, so whatever calls back is the open one (see the photo picker above).
                if (open == null) return
                settle(urls)
            }
        }
        picker.delegate = done
        delegate = done
        open = picker
        pending = onPicked
        from.presentViewController(picker, animated = true, completion = null)
        return true
    }
}

/**
 * One photo from Apple's picker, read for [ItemPipeline] (P33.6), as `AndroidImportSource` is a content URI. Worker
 * thread. **The photo is loaded into memory** ([load]), never into a file (rule 6 on iPhone): Apple's data
 * representation, copied once into an array that [wipe] zeroes. The `NSData` the picker hands over is its own and
 * cannot be wiped by the app (spec §6.4), as Android's decoders' copies cannot.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosPickedPhoto(private val provider: NSItemProvider) : ImportSource {

    private var bytes: ByteArray? = null
    private var typeId: String? = null

    /** Why [load] returned false, in a few words, for the test build's note (P33.6). Never holds the photo's bytes. */
    var trouble: String? = null
        private set

    /**
     * Loads the photo; false when the provider gave no image, nothing came within [LOAD_TIMEOUT_S], or [stop] said to
     * stop (the vault locked). It waits in short slices, so a lock is not held up by a photo still on its way.
     */
    fun load(stop: () -> Boolean = { false }): Boolean {
        val types = provider.registeredTypeIdentifiers.filterIsInstance<String>()
        val type = types.firstOrNull { id ->
            UTType.typeWithIdentifier(id)?.conformsToType(UTTypeImage) == true
        } ?: return fail("no picture type among ${types.joinToString()}")
        val got = AtomicReference<NSData?>(null)
        val problem = AtomicReference<String?>(null)
        val arrived = dispatch_semaphore_create(0)
        val progress = provider.loadDataRepresentationForTypeIdentifier(type) { data, error ->
            got.value = data
            if (error != null) problem.value = "${error.domain} ${error.code}: ${error.localizedDescription}"
            dispatch_semaphore_signal(arrived)
        }
        var waited = 0L
        while (dispatch_semaphore_wait(arrived, dispatch_time(DISPATCH_TIME_NOW, SLICE_MS * NSEC_PER_MSEC.toLong())) != 0L) {
            waited += SLICE_MS
            if (stop() || waited >= LOAD_TIMEOUT_S * 1000) {
                progress.cancel()
                return fail(if (stop()) "the vault locked" else "$type did not arrive in $LOAD_TIMEOUT_S s")
            }
        }
        val data = got.value ?: return fail("$type: no data (${problem.value ?: "no error given"})")
        val length = data.length.toLong()
        if (length <= 0L || length > MAX_BYTES) return fail("$type: $length bytes")
        bytes = data.bytes?.let { IosImages.copyOut(it, length.toInt()) } ?: return fail("$type: bytes not readable")
        typeId = type
        return true
    }

    private fun fail(why: String): Boolean {
        trouble = why
        return false
    }

    /** Hands the loaded copy over; it is the caller's to wipe now. */
    fun take(): ByteArray? = bytes.also { bytes = null }

    /** Zeroes the loaded copy. Idempotent. */
    fun wipe() {
        bytes?.let(VaultCrypto::wipe)
        bytes = null
    }

    override fun displayName(): String? {
        val name = provider.suggestedName?.takeIf { it.isNotBlank() } ?: return null
        val ext = typeId?.let { UTType.typeWithIdentifier(it)?.preferredFilenameExtension }
        return if (ext.isNullOrEmpty() || name.endsWith(".$ext", ignoreCase = true)) name else "$name.$ext"
    }

    override fun declaredType(): String? = typeId?.let { UTType.typeWithIdentifier(it)?.preferredMIMEType }

    override fun lastModified(): Long? = null

    override fun head(count: Int): ByteArray? = bytes?.let { it.copyOf(minOf(count, it.size)) }

    override fun thumbnail(video: Boolean): MadeThumbnail? = if (video) null else bytes?.let(IosImages::thumbnail)

    /** Not read on the photo picker's path ([ItemPipeline.addMedia] stores what it is handed, P21.21). */
    override fun planLocation(mimeType: String): LocationPlan? = null

    override fun pdfPages(): Int = 0

    override fun stream(use: (ByteSource) -> Unit): Boolean {
        val all = bytes ?: return false
        var at = 0
        use(
            ByteSource { into ->
                if (at >= all.size) {
                    -1
                } else {
                    val n = minOf(into.size, all.size - at)
                    all.copyInto(into, 0, at, at + n)
                    at += n
                    n
                }
            },
        )
        return true
    }

    override fun size(): Long? = bytes?.size?.toLong()

    companion object {
        /** A photo that takes longer than this to arrive (from iCloud, say) fails, and can be picked again. */
        const val LOAD_TIMEOUT_S = 120L

        /** How long one wait lasts before the lock is looked at again. */
        const val SLICE_MS = 250L

        /** The largest photo held whole in memory: as the viewer's limit on Android. */
        const val MAX_BYTES = 128L shl 20
    }
}

/**
 * Imports one photo Apple's picker returned (P33.6), as `AndroidMediaImporter`. Worker thread. [onTrouble] gets, in a
 * few words, why a photo was not added (the type, an error's code and text, an exception's class and message), for
 * the test build's note: these screens are Debug only, and nothing in it is a key or the photo.
 */
internal object IosMediaImporter {
    fun importOne(
        vault: UnlockedVaultV2,
        handle: Any,
        now: () -> Long,
        allowed: (mediaType: Long) -> Boolean,
        onTrouble: (String) -> Unit = {},
        /** Where a picked video's file goes while it is sealed (`capture/`); null: videos are not added. */
        capture: com.cairnlabs.core.io.IosVaultFileSystem? = null,
    ): ImportItemResult {
        val provider = handle as? NSItemProvider ?: return ImportItemResult.FAILED.also { onTrouble("not a picker item") }
        if (IosPickedVideo.isVideo(provider)) {
            if (capture == null) return ImportItemResult.NOT_MEDIA.also { onTrouble("videos are not added here") }
            return autoreleasepool {
                val source = IosPickedVideo(provider, capture)
                try {
                    if (!source.load(stop = { vault.isLocked })) {
                        onTrouble(source.trouble ?: "could not be loaded")
                        ImportItemResult.FAILED
                    } else {
                        val result = ItemPipeline.pickedMedia(source, vault.itemSink(), now, allowed)
                        if (result != ImportItemResult.ADDED) onTrouble("${source.declaredType() ?: "unknown type"}: $result")
                        result
                    }
                } catch (e: Exception) {
                    onTrouble("${e::class.simpleName}: ${e.message}")
                    throw e
                } finally {
                    // Sealed or not, the copy in capture/ goes now.
                    source.wipe()
                }
            }
        }
        // One pool per photo: the picker's data and ImageIO's objects go as soon as this photo is done, not after the batch.
        return autoreleasepool {
            val source = IosPickedPhoto(provider)
            try {
                if (!source.load(stop = { vault.isLocked })) {
                    onTrouble(source.trouble ?: "could not be loaded")
                    ImportItemResult.FAILED
                } else {
                    val result = try {
                        ItemPipeline.pickedMedia(source, vault.itemSink(), now, allowed)
                    } catch (e: Exception) {
                        onTrouble("${e::class.simpleName}: ${e.message}")
                        throw e
                    }
                    if (result != ImportItemResult.ADDED) onTrouble("${source.declaredType() ?: "unknown type"}: $result")
                    result
                }
            } finally {
                source.wipe()
            }
        }
    }
}
