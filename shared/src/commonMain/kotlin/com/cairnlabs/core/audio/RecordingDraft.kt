package com.cairnlabs.core.audio

import com.cairnlabs.core.engine.v2.InboxCapture
import com.cairnlabs.core.engine.v2.InboxDraftV2
import com.cairnlabs.core.engine.v2.ItemDraftV2
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.format.v2.ItemV2

/**
 * Where [AudioRecorderModel] writes a recording while it is made, encrypted as it goes, never a plaintext file:
 * inside the open vault ([inVault], P18.1) or, with the vault locked, into the locked inbox ([inInbox], P23.4).
 * Its methods run on the capture thread.
 */
interface RecordingDraft {
    /** Appends the next encoded bytes. Throws if the draft was wiped (the vault locked) or could not be written. */
    fun write(bytes: ByteArray, offset: Int, count: Int)

    /**
     * Saves the recording, with [thumbnail] (the caller wipes it). Returns the vault's new entry, or null when it was
     * sealed into the locked inbox, where it has no entry until the next unlock folds it in. A failure keeps nothing.
     */
    fun commit(recording: NewItemV2, thumbnail: ByteArray?): ItemV2?

    /** Throws it away. Idempotent. */
    fun discard()

    companion object {
        /** The vault's own draft ([com.cairnlabs.core.engine.v2.UnlockedVaultV2.beginItem]). */
        fun inVault(draft: ItemDraftV2): RecordingDraft = object : RecordingDraft {
            override fun write(bytes: ByteArray, offset: Int, count: Int) = draft.write(bytes, offset, count)
            override fun commit(recording: NewItemV2, thumbnail: ByteArray?): ItemV2 = draft.commit(recording, thumbnail)
            override fun discard() = draft.discard()
        }

        /**
         * The locked inbox's draft ([com.cairnlabs.core.engine.v2.InboxWriterV2.begin]). Only what the inbox's sealed
         * payload carries is kept (VAULT_FORMAT §6.2 kind 2): name, note and favourite are not (they live in the
         * index), so the locked recorder does not offer them. [serially] runs the seal where an unlock's fold-in cannot
         * run at the same time (the app's vault-io thread) and returns its result or throws its exception.
         */
        fun inInbox(draft: InboxDraftV2, serially: (() -> Unit) -> Unit = { it() }): RecordingDraft = object : RecordingDraft {
            override fun write(bytes: ByteArray, offset: Int, count: Int) = draft.write(bytes, offset, count)

            override fun commit(recording: NewItemV2, thumbnail: ByteArray?): ItemV2? {
                val capture = InboxCapture(
                    mediaType = recording.mediaType,
                    mimeType = recording.mimeType,
                    source = recording.source,
                    createdAt = recording.createdAt,
                    durationMs = recording.durationMs,
                )
                serially { draft.commit(capture, thumbnail) }
                return null
            }

            override fun discard() = draft.discard()
        }
    }
}
