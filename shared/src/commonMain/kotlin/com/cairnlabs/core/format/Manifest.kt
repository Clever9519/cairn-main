package com.cairnlabs.core.format

import com.cairnlabs.core.crypto.VaultCrypto

/**
 * A 16-byte identifier: an item, a thumbnail or an album (docs/VAULT_FORMAT.md
 * §6.3). Item and thumbnail ids are also filenames, so none of these is secret;
 * the class exists for value equality and to make a wrong length impossible.
 */
class ObjectId private constructor(private val bytes: ByteArray) {

    fun toByteArray(): ByteArray = bytes.copyOf()

    /** Lowercase hex, which is also the container's filename (§1). */
    fun toHex(): String = bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    override fun equals(other: Any?): Boolean = other is ObjectId && bytes.contentEquals(other.bytes)
    override fun hashCode(): Int = bytes.contentHashCode()
    override fun toString(): String = "ObjectId(${toHex()})"

    companion object {
        const val BYTES = 16

        fun of(bytes: ByteArray): ObjectId {
            require(bytes.size == BYTES) { "an id is $BYTES bytes, was ${bytes.size}" }
            return ObjectId(bytes.copyOf())
        }

        /** A fresh id from `randombytes_buf` (§0). */
        fun random(random: (Int) -> ByteArray = VaultCrypto::randomBytes): ObjectId = ObjectId(random(BYTES))
    }
}

/**
 * The decrypted index, §6.3: what exists in the vault. The manifest is the
 * authority — a container with no entry here is garbage (§9).
 */
data class Manifest(
    val generation: Long,
    val items: List<ManifestItem>,
    val albums: List<Album>,
    val schemaVersion: Long = SCHEMA_VERSION,
) {
    init {
        require(generation >= 1) { "generation starts at 1" }
        require(schemaVersion >= 1) { "schema_version must be at least 1" }
    }

    companion object {
        /**
         * 2 since P18.1 (§6.3, §16): `media_type` 3 = AUDIO exists. 3 since
         * P18.3: `media_type` 5 = NOTE and the item fields `title`, `preview`
         * and `note_kind`. 4 since
         * P16.5: `media_type` 4 = FILE and the item fields `original_name`,
         * `source` and `page_count` (16, 25, 26). Every commit
         * writes at least this ([UnlockedVault][com.cairnlabs.core.engine.UnlockedVault]),
         * so a vault moves up at its next change. Readers accept any value of 1
         * or more: a reader that predates a media type keeps the item and shows
         * it as unsupported, so no vault becomes unreadable.
         */
        const val SCHEMA_VERSION = 4L
    }
}

/**
 * One photo, video, recording, file or note. Unsigned protobuf fields are held in `Long` so that the
 * full `uint32` range survives a round trip.
 */
data class ManifestItem(
    val id: ObjectId,
    val thumbId: ObjectId?,
    /** [MEDIA_PHOTO], [MEDIA_VIDEO], [MEDIA_AUDIO], [MEDIA_FILE], [MEDIA_NOTE], or a value from a newer app, kept as is. */
    val mediaType: Long,
    val mimeType: String,
    /** The authenticated copy of the container's `plaintext_length` (§5.3). */
    val plaintextSize: Long,
    /** Milliseconds since the epoch, UTC; 0 if unknown. */
    val createdAt: Long,
    val addedAt: Long,
    val width: Long,
    val height: Long,
    val durationMs: Long,
    val albumIds: List<ObjectId>,
    val modifiedOnImport: Boolean,
    /** A note's title (P18.3, schema 3, field 21); empty for anything else. */
    val title: String = "",
    /** A note's first [NOTE_PREVIEW_CHARS] characters (field 22, D8a), so the list opens no item. */
    val preview: String = "",
    /** [NoteKind] for a note (field 23); 0 for anything else. */
    val noteKind: Long = 0,
    /** A file's name as it was when it came in (P16.5, schema 4, field 16); empty for anything else. */
    val originalName: String = "",
    /** Where the item came from, one of the SOURCE_ values (field 25); 0 = not recorded. */
    val source: Long = 0,
    /** A file's page count (field 26); 0 = unknown or not a document. */
    val pageCount: Long = 0,
) {
    init {
        require(plaintextSize >= 0) { "plaintext_size out of range" }
        for (v in listOf(mediaType, width, height, durationMs, noteKind, source, pageCount)) {
            require(v in 0..UINT32_MAX) { "uint32 field out of range: $v" }
        }
    }

    companion object {
        const val MEDIA_PHOTO = 1L
        const val MEDIA_VIDEO = 2L

        /** A sound recording (P18.1): AAC in ADTS frames, `audio/aac` (§6.3, schema 2). */
        const val MEDIA_AUDIO = 3L

        /** A file (P16.5): any document, kept as it came in, with its name in `original_name` (§6.3, schema 4). */
        const val MEDIA_FILE = 4L

        /** `source` values (§6.3). 1, 2, 6 and 7 are reserved as the v2 draft numbers them. */
        const val SOURCE_IMPORT = 3L
        const val SOURCE_SHARE_IN = 4L
        const val SOURCE_SCANNER = 5L

        /** A note (P18.3): its content is a [NotePayload] (§6.5, schema 3). */
        const val MEDIA_NOTE = 5L

        /** How much of a note the index holds (D8a). */
        const val NOTE_PREVIEW_CHARS = 200
        internal const val UINT32_MAX = 0xFFFF_FFFFL
    }
}

data class Album(
    val id: ObjectId,
    val name: String,
    val createdAt: Long,
    val coverItemId: ObjectId?,
    /**
     * A folder of the Files tab rather than a photo album (P20.4, v2 manifest schema 7, album field 5). Absent or false:
     * an album, as every album was before. A folder holds only files; an album never holds a file.
     */
    val forFiles: Boolean = false,
)
