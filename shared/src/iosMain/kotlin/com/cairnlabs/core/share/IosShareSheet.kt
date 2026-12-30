package com.cairnlabs.core.share

import com.cairnlabs.core.imports.topController
import com.cairnlabs.core.io.IosVaultFileSystem
import com.cairnlabs.core.session.GraceToken
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSURL
import platform.UIKit.UIActivityTypeSaveToCameraRoll
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIViewController
import platform.UIKit.popoverPresentationController
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * P33.10b: Apple's share sheet for [ShareModel], as `AndroidShare` is Android's. The copies are already in `share/`
 * (complete protection); the sheet gets their file URLs. While it is open, rule 5's share-sheet grace (60 s) is held,
 * since the app the owner picks may take the screen. When the sheet ends, [ShareLauncher.launch]'s callback runs and the
 * model deletes the copies; a lock meanwhile closes the sheet ([close]) and sweeps the folder. Main thread.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosShareSheet(
    private val files: IosVaultFileSystem,
    private val root: () -> UIViewController?,
    private val grace: (viewing: Boolean) -> GraceToken,
) : ShareLauncher {
    private var open: UIActivityViewController? = null
    private var token: GraceToken? = null

    override fun launch(files: List<SharedFile>, onReturned: () -> Unit): Boolean = show(files, viewing = false, onReturned)

    /** P33.12: "Open in Another App": Apple's sheet lists the apps that take this file; one of them gets its own copy. */
    override fun view(file: SharedFile, onReturned: () -> Unit): ViewStart {
        if (open?.presentingViewController != null) return ViewStart.BUSY
        return if (show(listOf(file), viewing = true, onReturned)) ViewStart.OPENED else ViewStart.FAILED
    }

    private fun show(files: List<SharedFile>, viewing: Boolean, onReturned: () -> Unit): Boolean {
        // A sheet that is no longer on screen but never called back must not block every later share.
        open?.let { earlier -> if (earlier.presentingViewController == null) end(earlier) else return false }
        val from = topController(root()) ?: return false
        val urls = files.map { NSURL.fileURLWithPath(this.files.absolutePath(it.path)) }
        val sheet = UIActivityViewController(activityItems = urls, applicationActivities = null)
        // Rule 3 on iPhone: nothing from the vault is saved to Photos (and the app asks for no Photos access).
        sheet.excludedActivityTypes = listOf(UIActivityTypeSaveToCameraRoll)
        sheet.popoverPresentationController?.let { popover ->
            // iPad: the sheet points at the middle of the screen.
            popover.sourceView = from.view
            from.view.bounds.useContents { popover.sourceRect = CGRectMake(size.width / 2, size.height / 2, 1.0, 1.0) }
        }
        token = grace(viewing)
        returned = onReturned
        sheet.completionWithItemsHandler = { _, _, _, _ ->
            dispatch_async(dispatch_get_main_queue()) { end(sheet) }
        }
        open = sheet
        from.presentViewController(sheet, animated = true) {
            // It did not appear (the screen under it was busy): the grace and the copies go as after a share.
            if (sheet.presentingViewController == null) end(sheet)
        }
        return true
    }

    private var returned: (() -> Unit)? = null

    /** The sheet [sheet] is over: the grace ends and the model hears it once. */
    private fun end(sheet: UIActivityViewController) {
        if (open !== sheet) return
        open = null
        token?.release()
        token = null
        val callback = returned
        returned = null
        callback?.invoke()
    }

    /** No grants to take back on iPhone: the copies go with their folder. */
    override fun revokeAll() {}

    /** At a lock: the sheet goes without a word (the model hears nothing; the lock ends its screen). */
    fun close() {
        val sheet = open ?: return
        open = null
        token?.release()
        token = null
        returned = null
        sheet.dismissViewControllerAnimated(false, null)
    }
}

/**
 * P33.10b: Save to Device. Apple's "export" picker (Files) gets one copy made as it is stored in `share/`, and keeps
 * its own copy where the owner chooses; then the copy in `share/` is deleted. The picker opens on top of the app, so it
 * needs no grace (rule 5 on iPhone). Main thread.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosExportPicker(private val root: () -> UIViewController?) {
    private var delegate: NSObject? = null
    private var open: UIDocumentPickerViewController? = null
    private var pending: ((Boolean) -> Unit)? = null

    /** Opens the picker over [url]; [onDone] says whether it was saved, once. False if it could not open. */
    fun open(url: NSURL, onDone: (saved: Boolean) -> Unit): Boolean {
        // A picker that is no longer on screen but never called back must not block every later one.
        open?.let { earlier -> if (earlier.presentingViewController == null) finish(false) else return false }
        val from = topController(root()) ?: return false
        val picker = UIDocumentPickerViewController(forExportingURLs = listOf(url), asCopy = true)
        val done = object : NSObject(), UIDocumentPickerDelegateProtocol {
            override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
                finish(true)
            }

            override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
                finish(false)
            }
        }
        picker.delegate = done
        delegate = done
        open = picker
        pending = onDone
        from.presentViewController(picker, animated = true) {
            // It did not appear: told as cancelled, so the idle lock and the copy are given back.
            if (open === picker && picker.presentingViewController == null) finish(false)
        }
        return true
    }

    /** At a lock: the picker goes, as cancelled. */
    fun close() {
        val picker = open ?: return
        picker.dismissViewControllerAnimated(false, null)
        finish(false)
    }

    private fun finish(saved: Boolean) {
        val callback = pending
        open = null
        delegate = null
        pending = null
        callback?.invoke(saved)
    }
}

/** The name Save to Device suggests (P33.10b): the item's own name, else "photo.jpg", "video.mp4", as a share names it. */
internal fun exportName(item: com.cairnlabs.core.format.v2.ItemV2): String =
    namedCopyName(item, fresh = false) ?: when (item.mediaType) {
        com.cairnlabs.core.format.v2.ItemV2.MEDIA_FILE -> copyNameFor(item)
        com.cairnlabs.core.format.v2.ItemV2.MEDIA_VIDEO -> "video.${com.cairnlabs.core.files.sharedExtension(item.mimeType)}"
        com.cairnlabs.core.format.v2.ItemV2.MEDIA_AUDIO -> "recording.${com.cairnlabs.core.files.sharedExtension(item.mimeType)}"
        else -> "photo.${com.cairnlabs.core.files.sharedExtension(item.mimeType)}"
    }

/** [item] written as stored to [path] for Save to Device; false (nothing left there) if it could not be. Worker. */
internal fun copyAsStoredForExport(
    vault: com.cairnlabs.core.engine.v2.UnlockedVaultV2,
    files: com.cairnlabs.core.io.VaultFileSystem,
    item: com.cairnlabs.core.format.v2.ItemV2,
    path: String,
): Boolean = copyAsStored(vault, files, item, path, stop = { false }) == null
