@file:OptIn(ExperimentalSerializationApi::class)

package com.cairnlabs.core.format

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoIntegerType
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.protobuf.ProtoType

/** A note's kind (§6.5): `note_kind` in the index and `kind` in the payload. */
object NoteKind {
    const val TEXT = 1L
    const val CHECKLIST = 2L

    /** P18.4: a journal entry, on the day in `journal_day`. */
    const val JOURNAL = 3L

    /** P18.5: a record, a template (`template`, 1..6) and its fields; photos attached through `linked_ids`. */
    const val RECORD = 4L
}

/** One checklist row. */
data class ChecklistEntry(val text: String, val done: Boolean)

/**
 * A note's content (docs/VAULT_FORMAT.md §6.5; the v2 draft's §11 as it
 * stands): the blob of an item with `media_type` NOTE, in Protocol Buffers.
 * Plain text only; no rich text (P18.3). [journalDay], [template] and
 * [fields] are defined now for P18.4 and P18.5 and written by nothing yet.
 */
data class NotePayload(
    val kind: Long,
    val title: String,
    val body: String = "",
    val checklist: List<ChecklistEntry> = emptyList(),
    /** Days since 1970-01-01 in the phone's zone (P18.4). */
    val journalDay: Int = 0,
    /** P18.5: 1 ID card, 2 passport, 3 medical, 4 insurance, 5 bank, 6 contact. Never a password. */
    val template: Long = 0,
    val fields: List<Pair<String, String>> = emptyList(),
    /** Milliseconds since the epoch, UTC. */
    val editedAt: Long,
) {
    init {
        require(kind in 0..ManifestItem.UINT32_MAX && template in 0..ManifestItem.UINT32_MAX) { "uint32 field out of range" }
    }

    /** What the index keeps (D8a): the first [ManifestItem.NOTE_PREVIEW_CHARS] characters, checklist rows one a line. */
    fun preview(): String {
        val text = if (kind == NoteKind.CHECKLIST) {
            checklist.joinToString("\n") { (if (it.done) "☑ " else "☐ ") + it.text }
        } else {
            body
        }
        return text.take(ManifestItem.NOTE_PREVIEW_CHARS).let { cut ->
            // Never cut a surrogate pair in half.
            if (cut.isNotEmpty() && cut.last().isHighSurrogate()) cut.dropLast(1) else cut
        }
    }
}

/** The note payload's wire format, exactly §6.5's table. Field numbers are permanent. */
object NotePayloadCodec {

    const val MIME_TYPE = "application/x-vault-note"

    private val protoBuf = ProtoBuf { encodeDefaults = false }

    fun encode(note: NotePayload): ByteArray = protoBuf.encodeToByteArray(
        WireNote.serializer(),
        WireNote(
            kind = note.kind,
            title = note.title,
            body = note.body,
            checklist = note.checklist.map { WireCheck(it.text, it.done) },
            journalDay = note.journalDay,
            template = note.template,
            fields = note.fields.map { WireField(it.first, it.second) },
            editedAt = note.editedAt,
        ),
    )

    /** @throws MalformedNoteException for bytes that are not a note. */
    fun decode(bytes: ByteArray): NotePayload {
        val w = try {
            protoBuf.decodeFromByteArray(WireNote.serializer(), bytes)
        } catch (e: SerializationException) {
            throw MalformedNoteException()
        } catch (e: IllegalArgumentException) {
            throw MalformedNoteException()
        } catch (e: IndexOutOfBoundsException) {
            throw MalformedNoteException()
        }
        return try {
            NotePayload(
                kind = w.kind,
                title = w.title,
                body = w.body,
                checklist = w.checklist.map { ChecklistEntry(it.text, it.done) },
                journalDay = w.journalDay,
                template = w.template,
                fields = w.fields.map { it.key to it.value },
                editedAt = w.editedAt,
            )
        } catch (e: IllegalArgumentException) {
            throw MalformedNoteException()
        }
    }

    @Serializable
    private class WireNote(
        @ProtoNumber(1) val kind: Long = 0,
        @ProtoNumber(2) val title: String = "",
        @ProtoNumber(3) val body: String = "",
        @ProtoNumber(4) val checklist: List<WireCheck> = emptyList(),
        @ProtoNumber(5) @ProtoType(ProtoIntegerType.SIGNED) val journalDay: Int = 0,
        @ProtoNumber(6) val template: Long = 0,
        @ProtoNumber(7) val fields: List<WireField> = emptyList(),
        @ProtoNumber(8) @ProtoType(ProtoIntegerType.SIGNED) val editedAt: Long = 0,
    )

    @Serializable
    private class WireCheck(
        @ProtoNumber(1) val text: String = "",
        @ProtoNumber(2) val done: Boolean = false,
    )

    @Serializable
    private class WireField(
        @ProtoNumber(1) val key: String = "",
        @ProtoNumber(2) val value: String = "",
    )
}

/** A note item's content does not decode. The message is fixed. */
class MalformedNoteException internal constructor() : Exception("This note is damaged and cannot be read.")
