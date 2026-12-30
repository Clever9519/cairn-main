package com.cairnlabs.core.notes

import com.cairnlabs.core.audio.AudioDays
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2

/** What a note can keep with it (P18.7 for incidents, any note since P18.10). A scan is a file saved by the scanner (`source` 5). */
enum class AttachKind(val label: String) {
    PHOTO("Photo"), VIDEO("Video"), RECORDING("Recording"), SCAN("Doc scan"), FILE("File"),
}

/** Where a tap on a note's attachment leads (P36.18): the viewer, the player over the note, or the Files tab's own way. */
enum class NoteOpens { VIEWER, SOUND, FILE }

/** What a note may link, and how new items found are taken (P18.7 for incidents; any note since P18.10). */
object Attachments {
    /** What [item] is as an attachment, or null if it cannot be one (a note, a hidden history item, anything deleted). */
    fun kindOf(item: ItemV2): AttachKind? {
        if (item.isHistoryItem || item.deletedAt != 0L) return null
        return when (item.mediaType) {
            ItemV2.MEDIA_PHOTO -> AttachKind.PHOTO
            ItemV2.MEDIA_VIDEO -> AttachKind.VIDEO
            ItemV2.MEDIA_AUDIO -> AttachKind.RECORDING
            ItemV2.MEDIA_FILE -> if (item.source == ItemV2.SOURCE_SCANNER) AttachKind.SCAN else AttachKind.FILE
            else -> null
        }
    }

    /** How [item] opens from a note; null when it is not an attachment (deleted, for one). */
    fun opens(item: ItemV2): NoteOpens? = when (kindOf(item)) {
        AttachKind.PHOTO, AttachKind.VIDEO -> NoteOpens.VIEWER
        AttachKind.RECORDING -> NoteOpens.SOUND
        AttachKind.SCAN, AttachKind.FILE -> NoteOpens.FILE
        null -> null
    }

    private fun live(items: List<ItemV2>): List<ItemV2> = items.filter { kindOf(it) != null }

    /** The ids of everything that can be attached now. */
    fun ids(items: List<ItemV2>): Set<ObjectId> = live(items).mapTo(HashSet()) { it.id }

    /** What was not there in [before], oldest first: what a camera, a recorder, a scan or an import just added. */
    fun added(before: Set<ObjectId>, items: List<ItemV2>): List<ObjectId> =
        live(items).filter { it.id !in before }
            .sortedWith(compareBy<ItemV2> { it.addedAt }.thenBy { it.createdAt }.thenBy { it.id.toHex() })
            .map { it.id }

    /** What the "From the vault" list offers, newest first. */
    fun candidates(items: List<ItemV2>, kinds: Set<AttachKind>? = null): List<ItemV2> =
        live(items).filter { kinds == null || kindOf(it) in kinds }
            .sortedWith(compareByDescending<ItemV2> { it.addedAt }.thenByDescending { it.id.toHex() })

    /** The second line under an attachment: its size, and pixels, length or pages where it has them. */
    fun detailOf(item: ItemV2, kind: AttachKind): String = when (kind) {
        AttachKind.PHOTO ->
            if (item.width > 0 && item.height > 0) "${item.width} x ${item.height} px, ${sizeOf(item.plaintextSize)}" else sizeOf(item.plaintextSize)
        AttachKind.VIDEO ->
            if (item.durationMs > 0) "${AudioDays.duration(item.durationMs)}, ${sizeOf(item.plaintextSize)}" else sizeOf(item.plaintextSize)
        AttachKind.RECORDING ->
            if (item.durationMs > 0) "Length ${AudioDays.duration(item.durationMs)}" else sizeOf(item.plaintextSize)
        AttachKind.SCAN ->
            (if (item.pageCount > 0) (if (item.pageCount == 1L) "1 page, " else "${item.pageCount} pages, ") else "") + sizeOf(item.plaintextSize)
        AttachKind.FILE -> sizeOf(item.plaintextSize)
    }

    /** "3 KB", "12.4 MB". */
    fun sizeOf(bytes: Long): String = when {
        bytes < 1024L * 1024 -> "${(bytes + 1023) / 1024} KB"
        else -> "${bytes * 10 / (1024 * 1024) / 10}.${bytes * 10 / (1024 * 1024) % 10} MB"
    }
}
