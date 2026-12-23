package com.cairnlabs.core.crypto

/**
 * Which kind of item container: docs/VAULT_FORMAT.md §5 and §6.4.
 *
 * The two share one byte layout and one code path. They differ only in the
 * wrapping sub-key, the two domain strings (held in [VaultCrypto]) and the
 * one-chunk limit on thumbnails.
 */
enum class ItemKind(val wrappingSubKey: VaultCrypto.SubKey, val singleChunk: Boolean) {
    /** `files/<id>.blob`, content wrapped under `file_key`. */
    BLOB(VaultCrypto.SubKey.FILE, singleChunk = false),

    /** `thumbs/<id>.thumb`, wrapped under `thumb_key`; always exactly one chunk. */
    THUMBNAIL(VaultCrypto.SubKey.THUMB, singleChunk = true),
}

/** Byte layout of the item container, spec §5.1. Every offset is from the start of the file. */
object ItemContainerFormat {

    const val HEADER_BYTES = 128

    /** `"VLB"`. */
    val MAGIC: ByteArray = byteArrayOf(0x56, 0x4C, 0x42)

    const val BLOB_VERSION = 1
    const val MIN_READER_VERSION = 1

    /** What this code can read. A container needing more is refused. */
    const val READER_VERSION = 1

    /** Spec §5.2. Fixed: §15 forbids changing it and §16 has v1 readers refuse others. */
    const val CHUNK_SIZE = 65_536

    const val OFFSET_BLOB_VERSION = 3
    const val OFFSET_MIN_READER_VERSION = 4
    const val OFFSET_ITEM_ID = 8
    const val OFFSET_NONCE_PREFIX = 24
    const val OFFSET_CHUNK_SIZE = 40
    const val OFFSET_PLAINTEXT_LENGTH = 48
    const val OFFSET_KEY_NONCE = 56

    /**
     * The 48-byte wrapped content key. Spec §9.1: deleting an item overwrites
     * exactly this range with random bytes before unlinking the file.
     */
    const val OFFSET_WRAPPED_CONTENT_KEY = 80
    const val WRAPPED_CONTENT_KEY_BYTES = VaultCrypto.WRAPPED_KEY_BYTES

    /** Stored size of one full chunk: plaintext plus the 16-byte tag. */
    const val SEALED_CHUNK_BYTES = CHUNK_SIZE + VaultCrypto.TAG_BYTES

    /**
     * Spec §5.2: `max(1, ceil(plaintext_length / 65536))`. An empty item has one
     * empty chunk; an exact multiple of 64 KiB has no trailing empty chunk.
     */
    fun chunkCount(plaintextLength: Long): Long {
        require(plaintextLength >= 0) { "length must not be negative" }
        if (plaintextLength == 0L) return 1
        return (plaintextLength + CHUNK_SIZE - 1) / CHUNK_SIZE
    }

    /** Total file size: header, every chunk's plaintext, and one tag per chunk. */
    fun containerSize(plaintextLength: Long): Long =
        HEADER_BYTES + plaintextLength + VaultCrypto.TAG_BYTES * chunkCount(plaintextLength)

    /**
     * The longest item this code accepts: chunk indices stay within an `Int`.
     * That is 128 TiB, far beyond any phone, and it keeps every size
     * calculation clear of overflow.
     */
    const val MAX_PLAINTEXT_LENGTH: Long = Int.MAX_VALUE.toLong() * CHUNK_SIZE
}

/**
 * The container is structurally wrong in a way that is checked before any
 * decryption. Treated exactly like any other failed open (spec §0); the reason
 * exists for tests and diagnostics, and the message carries no data from the file.
 */
class DamagedContainerException internal constructor(val reason: Reason) :
    VaultTamperedException("This item is damaged or was altered (${reason.name.lowercase()}).") {

    enum class Reason {
        /** Shorter than the 128-byte header. */
        TRUNCATED_HEADER,

        /** Not `"VLB"`. */
        BAD_MAGIC,

        /** Header `item_id` is not the id the manifest names. */
        WRONG_ITEM_ID,

        /** `chunk_size` is not 65536 (spec §16). */
        BAD_CHUNK_SIZE,

        /** Header `plaintext_length` is not the manifest's size (obligation 3). */
        LENGTH_MISMATCH,

        /** Too many chunks for this kind: a multi-chunk thumbnail, or past [ItemContainerFormat.MAX_PLAINTEXT_LENGTH]. */
        TOO_MANY_CHUNKS,

        /** File size is not exactly what the length implies: trailing data (obligation 1) or truncation (obligation 2). */
        WRONG_SIZE,
    }
}

/**
 * Written by a newer version of the app. Not damage: the user needs to update
 * (spec §15: refuse, with a clear message, never guess).
 */
class UnsupportedFormatVersionException internal constructor(
    val requiredVersion: Int,
    val supportedVersion: Int,
) : Exception(
    "This was made by a newer version of the app (format $requiredVersion; this " +
        "version reads up to $supportedVersion). Update the app to open it.",
)
