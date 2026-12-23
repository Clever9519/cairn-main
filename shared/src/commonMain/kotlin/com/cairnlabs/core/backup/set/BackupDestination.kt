package com.cairnlabs.core.backup.set

import com.cairnlabs.core.io.RandomAccessSource

/**
 * Where a backup set is copied to: one set's folder (§24.2), in a folder the
 * user chose (P10.7) or on Google Drive (P10.8). Everything that passes
 * through it is ciphertext, so it needs no key.
 *
 * Every method throws [DestinationException] when the destination cannot do
 * it; [BackupSetCopier] turns that into [CopyResult.Failed].
 *
 * **The contract every implementation keeps**, which [BackupSetCopier] relies on:
 * - [put] and [putHead] are all-or-nothing and durable. A name appears in
 *   [list] only once its file is whole and synced: a folder writes a temp
 *   name, syncs it and renames it into place; Drive's upload creates the file
 *   only once the content is complete. A failure leaves the old file (or none)
 *   under that name, never part of the new one.
 * - [list] never shows a partial file, so a name it shows is a whole piece the
 *   copier need not put again.
 * - Calls for one destination never overlap: one copier run at a time, one
 *   call at a time.
 */
interface BackupDestination {

    /** The names in this set's folder. Creates the folder if it is missing. Never a partial file. */
    fun list(): Set<String>

    /**
     * Writes [piece] as [name] in the set's folder, replacing any file of that
     * name: all at once and durably, so [name] is listed only once it is whole
     * and synced.
     */
    fun put(name: String, piece: RandomAccessSource)

    /**
     * Makes [head] the set's head, all at once and durably. A folder does it
     * with [FolderHeadSwap.replace]; Drive updates the one `head` file's
     * content, which is atomic (§24.6).
     */
    fun putHead(head: RandomAccessSource)

    /** Deletes [name] from the set's folder. */
    fun delete(name: String)

    /**
     * True only if this destination's head is, for certain, byte for byte
     * [head], so putting it again would change nothing (P10.8 decision 6). A
     * folder: there is no `head.new` and `head` is equal. Drive: exactly one
     * `head` file, of [head]'s size, with equal bytes (the size is checked
     * first, so a changed head costs no download). Unsure is false, and the
     * default is false. It changes nothing, and may throw
     * [DestinationException]; a caller counts that as false.
     */
    fun holdsHead(head: ByteArray): Boolean = false
}

/** Why a destination could not do what was asked. */
enum class Problem { FULL, SIGNED_OUT, UNREACHABLE, FAILED }

/** A [BackupDestination] could not do what was asked, for [problem]. Its message never holds a key. */
class DestinationException(val problem: Problem, cause: Throwable? = null) : Exception("backup destination: $problem", cause)
