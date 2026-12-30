package com.cairnlabs.core.camera

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.scan.ScanModel

/**
 * P33.11: the open vault camera, handed to a host that draws it itself (the iPhone's SwiftUI camera). Everything that
 * decides what the camera does stays in the shared code that made it (`VaultApp`'s camera layer): the models, how it
 * ends, where a scan lands, the first camera after setup. The host only draws [camera] and [scan] and calls these.
 * Main thread.
 */
class CameraHandoff(
    val camera: CameraModel,
    val scan: ScanModel,
    /** The newest photo or video this camera saved that is still in the vault, for the corner; null if none. */
    private val cornerItem: () -> ItemV2?,
    /** Close or Back from the camera: asks first while scanned pages are held ([discardAsked]). */
    private val onClose: () -> Unit,
    /** The Saved page's ways out (P21.34): [onFinish] with the file to open, or null for Done. */
    private val onFinish: (ItemV2?) -> Unit,
    /** The corner was tapped: the camera closes for the photo (pages held are asked about first). */
    private val onOpenPhoto: (ItemV2) -> Unit,
    /** P24.5: the first capture after setup says once where it went. */
    val firstShotProof: Boolean,
    /** The host has said it ([firstShotProof]); it is not said again. */
    private val onFirstShotProofShown: () -> Unit,
    /** P31.9: this is the first camera after setup. */
    val firstCamera: Boolean,
) {
    /** "Discard N pages?" is up; what waits for the answer is kept here. */
    var discardAsked by mutableStateOf(false)
        private set

    private var afterDiscard: (() -> Unit)? = null

    /** Set by the camera layer: leaving waits for the owner's answer while pages are held. */
    internal fun askDiscard(leave: () -> Unit) {
        afterDiscard = leave
        discardAsked = true
    }

    fun discard() {
        val leave = afterDiscard
        afterDiscard = null
        discardAsked = false
        leave?.invoke()
    }

    fun keep() {
        afterDiscard = null
        discardAsked = false
    }

    val corner: ItemV2? get() = cornerItem()

    fun close() = onClose()

    fun finish(open: ItemV2?) = onFinish(open)

    fun firstShotProofShown() = onFirstShotProofShown()

    fun openPhoto(item: ItemV2) = onOpenPhoto(item)
}

/**
 * P33.11: the host's own Camera button was tapped, inside [album] if one was open (P23.6: what it takes goes there).
 * P33.12: with [scan], the Doc scan button of a Files tab the host draws itself, inside [folder] if one was open, named
 * [scanName] by a starter folder's example. [forNote]: for an open note, which links what is new once the camera closes.
 */
class CameraAsk(
    val album: ObjectId?,
    val scan: Boolean = false,
    val folder: ObjectId? = null,
    val scanName: String? = null,
    val forNote: Boolean = false,
)

/** P33.11: the photo opened from the camera's corner. [close] goes back to the camera, as closing Android's viewer does. */
class CameraPhoto(val item: ItemV2, private val onClose: () -> Unit) {
    fun close() = onClose()
}
