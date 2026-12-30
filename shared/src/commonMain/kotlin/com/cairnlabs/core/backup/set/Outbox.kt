package com.cairnlabs.core.backup.set

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId

/**
 * P35.21: what the open vault had still to tell its Drive set when it locked, for a job that holds no key. [record] is
 * this phone's next change record (§26.4, kind 3), sealed at the lock: the job uploads the pieces it needs, then the
 * record itself as `log/<n>`. Kept as one file, `noBackupFilesDir/backupset/outbox`. App state, not a format any other
 * reader sees; only ciphertext, ids and counts (rule 6).
 *
 * ```
 * "VBOX"(4) ‖ u8 version 1 ‖ set_id(16) ‖ device_id(16) ‖ u64 committed_n ‖ u64 n ‖ u32 before ‖ u32 ops ‖
 * u8 flags (1 sent, 2 all) ‖ u32 items ‖ u32 piece_count ‖ (id(16) ‖ u8 thumb)* ‖ u32 record_length ‖ record ‖
 * BLAKE2b-256 of every preceding byte
 * ```
 *
 * The vault's index does not know that [record] went up: the next sync finds `log/<n>` on Drive and lets go of its
 * changes (`SetSync.push`). Until that sync [committedN], the index's own next number, stays, and the numbers from it up
 * to [n] are the job's. That holds because the waiting changes only grow at their end meanwhile.
 *
 * @property before how many of the waiting changes went up in records the job sent before this one, since the last sync.
 * @property ops how many of the waiting changes, after those, [record] carries.
 * @property all whether [record] carries every one of them, so that Drive is up to date once it is there.
 * @property items how many items the vault held, for "Backed up · 9 items".
 * @property sent the record is on Drive. The file stays, so the next lock goes on with the next number.
 * @property pieces the files [record]'s items need, as they are named on Drive. Each is there before the record is.
 */
class Outbox(
    val setId: ObjectId,
    val deviceId: ObjectId,
    val committedN: Long,
    val n: Long,
    val before: Int,
    val ops: Int,
    val all: Boolean,
    val items: Int,
    val sent: Boolean,
    val pieces: List<String>,
    val record: ByteArray,
) {
    init {
        require(committedN >= 1 && n >= committedN) { "change numbers start at 1" }
        require(before >= 0 && ops > 0 && items >= 0) { "counts" }
    }

    /** Both are this phone's, made from an index that stood at the same number: no sync was committed between them. */
    fun sameRunAs(other: Outbox): Boolean =
        setId == other.setId && deviceId == other.deviceId && committedN == other.committedN

    /** The very same sealed record: a sealed record has a random nonce, so no two are alike. */
    fun isSameAs(other: Outbox): Boolean = sameRunAs(other) && n == other.n && record.contentEquals(other.record)

    fun asSent() = Outbox(setId, deviceId, committedN, n, before, ops, all, items, true, pieces, record)

    /** Of an outbox that follows others: all that went up before it, as the one record before it, sent. It holds nothing to send. */
    fun recordBefore() = Outbox(setId, deviceId, committedN, n - 1, 0, before, false, items, true, emptyList(), ByteArray(0))

    fun encode(): ByteArray {
        val out = ByteArray(FIXED_BYTES + pieces.size * PIECE_BYTES + record.size)
        var at = 0
        fun put(bytes: ByteArray) { bytes.copyInto(out, at); at += bytes.size }
        put(MAGIC)
        put(byteArrayOf(VERSION))
        put(setId.toByteArray())
        put(deviceId.toByteArray())
        put(VaultCrypto.u64(committedN))
        put(VaultCrypto.u64(n))
        put(VaultCrypto.u32(before.toLong()))
        put(VaultCrypto.u32(ops.toLong()))
        put(byteArrayOf(((if (sent) SENT else 0) or (if (all) ALL else 0)).toByte()))
        put(VaultCrypto.u32(items.toLong()))
        put(VaultCrypto.u32(pieces.size.toLong()))
        for (name in pieces) {
            require(PIECE_NAME.matches(name)) { "not a piece name" }
            put(ByteArray(ID_BYTES) { name.substring(it * 2, it * 2 + 2).toInt(16).toByte() })
            put(byteArrayOf(if (name.endsWith(THUMB)) 1 else 0))
        }
        put(VaultCrypto.u32(record.size.toLong()))
        put(record)
        put(VaultCrypto.hash(out.copyOfRange(0, at)))
        check(at == out.size)
        return out
    }

    companion object {
        private val MAGIC = "VBOX".encodeToByteArray()
        private const val VERSION: Byte = 1
        private const val ID_BYTES = 16
        private const val PIECE_BYTES = ID_BYTES + 1
        private const val SENT = 1
        private const val ALL = 2
        private const val BLOB = ".blob"
        private const val THUMB = ".thumb"
        private const val FIXED_BYTES = 4 + 1 + 2 * ID_BYTES + 8 + 8 + 4 + 4 + 1 + 4 + 4 + 4 + VaultCrypto.HASH_BYTES

        /** The outbox in [bytes], or null if they are not exactly one well-formed outbox. Never throws. */
        fun decode(bytes: ByteArray): Outbox? = runCatching { parse(bytes) }.getOrNull()

        private fun parse(bytes: ByteArray): Outbox? {
            if (bytes.size < FIXED_BYTES) return null
            val end = bytes.size - VaultCrypto.HASH_BYTES
            if (!VaultCrypto.hash(bytes.copyOfRange(0, end)).contentEquals(bytes.copyOfRange(end, bytes.size))) return null
            for (i in MAGIC.indices) if (bytes[i] != MAGIC[i]) return null
            if (bytes[4] != VERSION) return null
            var at = 5
            fun id(): ObjectId = ObjectId.of(bytes.copyOfRange(at, at + ID_BYTES)).also { at += ID_BYTES }
            fun u64(): Long = VaultCrypto.readU64(bytes, at).also { at += 8 }
            fun count(): Int = VaultCrypto.readU32(bytes, at).also { at += 4 }.let { require(it <= Int.MAX_VALUE); it.toInt() }
            val setId = id()
            val deviceId = id()
            val committedN = u64()
            val n = u64()
            val before = count()
            val ops = count()
            val flags = bytes[at++].toInt()
            val items = count()
            val pieceCount = count()
            // Against what is left before anything is allocated: the record's length must still follow.
            if (pieceCount > (end - at - 4) / PIECE_BYTES) return null
            val pieces = List(pieceCount) {
                val hex = id().toHex()
                hex + if (bytes[at++].toInt() == 1) THUMB else BLOB
            }
            val length = count()
            if (length != end - at) return null
            return Outbox(
                setId, deviceId, committedN, n, before, ops, flags and ALL != 0, items, flags and SENT != 0, pieces,
                bytes.copyOfRange(at, end),
            )
        }
    }
}
