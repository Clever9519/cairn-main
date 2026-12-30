package com.cairnlabs.core.smart

import com.cairnlabs.core.engine.v2.OpenedItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2

/**
 * The one file a [SmartModel] looks at: what it is, how large, and how to open it. A model gets this and never the
 * vault, so it can reach nothing else in it.
 *
 * [mediaType], [mimeType] and [size] are those of the file that [open] opens. For a photo this phone holds only as its
 * smaller Drive copy (§26.10) they are the copy's, not the original's (review F1, 2026-12-25: the decoding process was
 * told the original's size, waited for bytes that never came, and the photo was never read).
 */
class SmartFile(
    val mediaType: Long,
    val mimeType: String,
    /** The plaintext's length in bytes. */
    val size: Long,
    private val opener: () -> OpenedItemV2,
) {
    /**
     * Opens it; the caller closes it. A lock closes it too. Throws when the vault is locked, or when the file is not the
     * one described any more (the original of a smaller copy arrived meanwhile), so nobody reads it at a wrong size.
     */
    fun open(): OpenedItemV2 {
        val opened = opener()
        if (opened.reader.trueLength != size) {
            opened.close()
            error("the file changed")
        }
        return opened
    }
}

/**
 * [item]'s file as this phone holds it now: its own, or its smaller Drive copy when only that is here. Null when neither
 * is on this phone. Asked of the disk each time. Any thread.
 */
internal fun UnlockedVaultV2.smartFile(item: ItemV2): SmartFile? {
    if (!hasContainer(item.id)) return null
    val held = asHeld(item)
    return SmartFile(held.mediaType, held.mimeType, held.plaintextSize) { openItem(item.id) }
}

/** What a [SmartModel] says after one [SmartModel.look]. */
sealed interface SmartLook {
    /** It looked. [data] is what it found, empty when there is nothing; the caller wipes it. */
    class Found(val data: ByteArray) : SmartLook

    /** This one file could not be read. It is not tried again until the next unlock; the other files go on. */
    data object Unreadable : SmartLook

    /** It gave up because it was told to (`keepGoing` said no: a lock or a pause). Never a failure. */
    data object Stopped : SmartLook

    /** The model itself would not load, whatever the file. The loop leaves this model until the next unlock. */
    data object NoModel : SmartLook
}

/**
 * A model's files would not open. Thrown by the platform's models where they make a session on first use, so that a
 * failed load is never taken for a file that could not be read. Its cause names a model file at most, nothing of the owner's.
 */
class ModelNotLoaded(cause: Throwable? = null) : Exception("the model did not load", cause)
