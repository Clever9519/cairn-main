package com.cairnlabs.core.session

import com.cairnlabs.core.IosAppHost
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.storage.IphoneSimilar
import com.cairnlabs.core.storage.IphoneSimilarGroup
import com.cairnlabs.core.storage.IphoneSimilarQuestion
import com.cairnlabs.core.storage.SimilarPhotosModel
import platform.UIKit.UIImage

/**
 * Storage's Similar photos for SwiftUI, over the shared [SimilarPhotosModel] through [IphoneSimilar]. One open area's
 * groups and check marks; a lock drops them at once. Its thumbnails and whole photos come as `UIImage`s. Main thread.
 */
class IosSimilar internal constructor(private val host: IosAppHost, private val vault: UnlockedVaultV2, private val page: IphoneSimilar<*>) {
    private var closed = false
    private val live: Boolean get() = !closed && !vault.isLocked

    /** Only for its `UIImage` thumbnails: it reads and changes nothing until asked. */
    private val pictures = host.newSwiftDeleted(vault)

    private val unlisten: () -> Unit = host.addLockListener { close() }

    fun watched(): Any? {
        page.watched()
        return null
    }

    val title: String get() = SimilarPhotosModel.TITLE
    val detail: String get() = SimilarPhotosModel.DETAIL
    val findTitle: String get() = com.cairnlabs.core.ui.iphoneCase(SimilarPhotosModel.FIND)
    val stopTitle: String get() = SimilarPhotosModel.STOP
    val noneLine: String? get() = if (page.checked && page.groups.isEmpty()) SimilarPhotosModel.NONE else null
    val lookClosely: String get() = SimilarPhotosModel.LOOK_CLOSELY
    val largestWord: String get() = SimilarPhotosModel.LARGEST
    val unreadLine: String? get() = if (page.checked && page.model.unread > 0) SimilarPhotosModel.SOME_UNREAD else null
    val failedLine: String? get() = if (page.model.failed) SimilarPhotosModel.FAILED else null

    val running: Boolean get() = page.running
    val moving: Boolean get() = page.model.moving
    val progressText: String? get() = page.progressText
    val progress: Float get() = page.progress
    val groups: List<IphoneSimilarGroup> get() = if (live) page.groups else emptyList()

    /** Storage moved or brought back something: the groups are read against the vault again. */
    fun refresh() = page.refresh()

    fun find() {
        if (live) page.model.find()
    }

    fun stop() = page.model.stop()

    fun toggle(key: String) {
        if (live) page.toggle(key)
    }

    val moveButton: String? get() = page.moveButton
    val question: IphoneSimilarQuestion? get() = page.question

    fun ask() {
        if (live) page.ask()
    }

    fun answer(yes: Boolean) {
        if (live) page.answer(yes)
    }

    val movedText: String? get() = page.movedText

    fun undo() {
        if (live) page.model.undo()
    }

    fun dismissUndo() = page.model.clearUndo()

    private fun item(key: String) = if (live) vault.items.firstOrNull { it.id.toHex() == key } else null

    fun thumbnail(key: String, onReady: (UIImage?) -> Unit): IosCancel = lease(pictures, item(key)?.id, onReady)

    /** The photo whole, to look at closely; [IosCancel.cancel] lets it go. */
    fun picture(key: String, onReady: (UIImage?) -> Unit): IosCancel {
        val item = item(key)
        if (item == null) {
            onReady(null)
            return IosCancel {}
        }
        val release = host.swiftPictureOf(vault, item, onReady)
        return IosCancel { release() }
    }

    fun close() {
        if (closed) return
        closed = true
        unlisten()
        page.close()
        pictures.dispose()
    }
}
