package com.cairnlabs.core.backup.set

import com.cairnlabs.core.crypto.VaultCrypto

/** One piece a sealed head names: its file name (`<32 hex>.blob` or `.thumb`) and its container size in bytes. */
data class Piece(val name: String, val size: Long)

/**
 * A piece's file name (§24.2, plan decision 5): 32 lowercase hex characters,
 * then `.blob` or `.thumb`. The only names a [SealedBundle] holds, the only
 * names [BackupSetCopier] ever deletes and the only names [FolderSetSource] opens.
 */
internal val PIECE_NAME = Regex("^[0-9a-f]{32}\\.(blob|thumb)$")

/**
 * The latest sealed backup set head and the pieces it names, kept as one file,
 * `noBackupFilesDir/backupset/sealed`, so the two can never disagree after a
 * crash (P10.6, plan decision 3). It is app state (spec §17), not a format any
 * other reader sees, and it holds only ciphertext and ids (rule 6).
 *
 * ```
 * "VBSL"(4) ‖ u8 version 1 ‖ set_id(16) ‖ u64 head_generation ‖ u64 head_length ‖ head ‖
 * u32 piece_count ‖ (u8 name_length ‖ ASCII name ‖ u64 size)* ‖ BLAKE2b-256 of every preceding byte
 * ```
 *
 * Version 2 (2026-12-24, §27.7) adds `u32 shard_piece_count` before the hash: the last that many pieces are the head's
 * text shards, not items. A bundle with none is still written as version 1, byte for byte.
 *
 * Every name matches [PIECE_NAME]: [encode] refuses any other, and [decode]
 * returns null for one.
 *
 * Integers are little-endian, as everywhere in the format (spec §0).
 */
class SealedBundle(
    val setId: ByteArray,
    val headGeneration: Long,
    val head: ByteArray,
    val pieces: List<Piece>,
    /** §27.7: the last this many of [pieces] are text shards (`<shard id>.blob`, no thumbnail), not items. */
    val shardPieces: Int = 0,
) {
    init {
        require(shardPieces in 0..pieces.size) { "shard_piece_count out of range" }
    }

    /** The pieces of items (each `.blob`, then its `.thumb`), without the shards. */
    val itemPieces: List<Piece> get() = if (shardPieces == 0) pieces else pieces.subList(0, pieces.size - shardPieces)

    /** The bytes of the layout above. Throws if a field cannot be encoded. */
    fun encode(): ByteArray {
        require(setId.size == SET_ID_BYTES) { "set_id must be 16 bytes" }
        require(headGeneration >= 0) { "head_generation must not be negative" }
        val names = pieces.map { piece ->
            require(piece.size >= 0) { "a piece size must not be negative" }
            require(PIECE_NAME.matches(piece.name)) { "not a piece name" }
            piece.name.encodeToByteArray()
        }
        // One array, filled in place: the head can be 64 MB and the list thousands of pieces long.
        val bodyLength = FIXED_BYTES - VaultCrypto.HASH_BYTES + head.size + names.sumOf { MIN_PIECE_BYTES - 1 + it.size } +
            (if (shardPieces > 0) 4 else 0)
        val out = ByteArray(bodyLength + VaultCrypto.HASH_BYTES)
        var at = 0
        fun put(bytes: ByteArray) {
            bytes.copyInto(out, at)
            at += bytes.size
        }
        put(MAGIC)
        put(byteArrayOf(if (shardPieces > 0) VERSION_SHARDS else VERSION))
        put(setId)
        put(VaultCrypto.u64(headGeneration))
        put(VaultCrypto.u64(head.size.toLong()))
        put(head)
        put(VaultCrypto.u32(pieces.size.toLong()))
        for (i in pieces.indices) {
            put(byteArrayOf(names[i].size.toByte()))
            put(names[i])
            put(VaultCrypto.u64(pieces[i].size))
        }
        if (shardPieces > 0) put(VaultCrypto.u32(shardPieces.toLong()))
        check(at == bodyLength)
        put(VaultCrypto.hash(out.copyOfRange(0, bodyLength)))
        return out
    }

    companion object {
        private val MAGIC = "VBSL".encodeToByteArray()
        private const val VERSION: Byte = 1
        private const val VERSION_SHARDS: Byte = 2
        private const val SET_ID_BYTES = 16
        private const val FIXED_BYTES = 4 + 1 + SET_ID_BYTES + 8 + 8 + 4 + VaultCrypto.HASH_BYTES
        private const val MIN_PIECE_BYTES = 1 + 1 + 8

        /** The bundle in [bytes], or null if they are not exactly one well-formed bundle. Never throws. */
        fun decode(bytes: ByteArray): SealedBundle? = runCatching { parse(bytes) }.getOrNull()

        private fun parse(bytes: ByteArray): SealedBundle? {
            if (bytes.size < FIXED_BYTES) return null
            val end = bytes.size - VaultCrypto.HASH_BYTES
            val hash = VaultCrypto.hash(bytes.copyOfRange(0, end))
            if (!hash.contentEquals(bytes.copyOfRange(end, bytes.size))) return null

            for (i in MAGIC.indices) if (bytes[i] != MAGIC[i]) return null
            val version = bytes[4]
            if (version != VERSION && version != VERSION_SHARDS) return null
            var at = 5
            val setId = bytes.copyOfRange(at, at + SET_ID_BYTES)
            at += SET_ID_BYTES
            val generation = VaultCrypto.readU64(bytes, at)
            at += 8
            val headLength = VaultCrypto.readU64(bytes, at)
            at += 8
            // Checked against what is left before anything is allocated: 4 bytes of piece_count must follow.
            if (headLength < 0 || headLength > end - at - 4) return null
            if (generation < 0) return null
            val head = bytes.copyOfRange(at, at + headLength.toInt())
            at += headLength.toInt()
            val count = VaultCrypto.readU32(bytes, at)
            at += 4
            if (count > (end - at) / MIN_PIECE_BYTES) return null

            val pieces = ArrayList<Piece>(count.toInt())
            repeat(count.toInt()) {
                if (end - at < MIN_PIECE_BYTES) return null
                val nameLength = bytes[at].toInt() and 0xFF
                at += 1
                if (nameLength == 0 || nameLength + 8 > end - at) return null
                val name = bytes.copyOfRange(at, at + nameLength).decodeToString()
                if (!PIECE_NAME.matches(name)) return null
                at += nameLength
                val size = VaultCrypto.readU64(bytes, at)
                at += 8
                if (size < 0) return null
                pieces += Piece(name, size)
            }
            var shards = 0
            if (version == VERSION_SHARDS) {
                if (end - at != 4) return null
                val n = VaultCrypto.readU32(bytes, at)
                at += 4
                if (n < 1 || n > pieces.size) return null
                shards = n.toInt()
            }
            if (at != end) return null
            return SealedBundle(setId, generation, head, pieces, shards)
        }
    }
}
