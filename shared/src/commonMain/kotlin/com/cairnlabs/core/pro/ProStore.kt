package com.cairnlabs.core.pro

import com.cairnlabs.core.io.Crc32
import com.cairnlabs.core.io.VaultFileSystem

/** What Play last said about `cairn_pro`. The order is the byte in the file (VAULT_FORMAT §17). */
enum class PlayStatus { NONE, PENDING, OWNED }

/**
 * The `pro` file's fields (P11.1b, plan §3.1). The defaults are what a missing or damaged file reads as:
 * the trial not started and no purchase. Nothing here is a key or a secret, and nothing names the owner.
 */
data class ProState(
    /** Wall-clock ms when the trial started; 0 while it has not. */
    val trialStartWall: Long = 0,
    /** Trial time counted so far ([TrialClock]); only ever grows. */
    val trialUsedMs: Long = 0,
    /** The latest wall-clock ms seen at a checkpoint. */
    val lastWall: Long = 0,
    /** Ms since boot at the last checkpoint. */
    val lastElapsed: Long = 0,
    /** The boot count at the last checkpoint; 0 when unknown. */
    val lastBoot: Long = 0,
    val playStatus: PlayStatus = PlayStatus.NONE,
    /** BLAKE2b-256 of the purchase token, for acknowledgement bookkeeping only; null with no purchase. */
    val purchaseTokenHash: List<Byte>? = null,
    /** The "your trial ended" sheet has been shown (plan §6.3). */
    val trialEndSeen: Boolean = false,
    /** The "your trial ends tomorrow" card has been shown (plan §6.3). */
    val lastDayNoticeSeen: Boolean = false,
    /** The "a Pro feature was turned off" notice has been shown, once per install (plan §6.1). */
    val turnedOffSeen: Boolean = false,
) {
    init {
        require(purchaseTokenHash == null || purchaseTokenHash.size == ProStore.HASH_BYTES) { "token hash length" }
    }
}

/**
 * `<noBackupFilesDir>/pro` (VAULT_FORMAT §17): app state beside `backupset/`, not part of any vault, backup or
 * test vector. No wipe and no duress erase deletes it, so every area shows the same status.
 *
 * A missing or damaged file reads as [ProState]'s defaults: damage gives at most a fresh trial, never a lockout.
 */
class ProStore(private val fs: VaultFileSystem) {

    fun read(): ProState {
        val bytes = runCatching { if (fs.exists(PATH)) fs.readBytes(PATH) else null }.getOrNull() ?: return ProState()
        return decode(bytes) ?: ProState()
    }

    /** Atomic, as `settings`: temp file, fsync, rename, fsync of the folder. */
    fun write(state: ProState) {
        fs.writeDurably(TMP, encode(state))
        fs.rename(TMP, PATH)
        fs.syncDirectory(ROOT)
    }

    companion object {
        const val PATH = "pro"
        const val TMP = "pro.tmp"
        private const val ROOT = ""
        const val SIZE = 80
        const val HASH_BYTES = 32
        private val MAGIC = byteArrayOf(0x56, 0x50, 0x52) // "VPR"
        private const val VERSION: Byte = 1
        private const val TRIAL_END_SEEN = 1
        private const val LAST_DAY_SEEN = 2
        private const val TURNED_OFF_SEEN = 4
        private const val HASH_AT = 44
        private const val CRC_AT = 76

        fun encode(s: ProState): ByteArray {
            val out = ByteArray(SIZE)
            MAGIC.copyInto(out)
            out[3] = VERSION
            out[4] = s.playStatus.ordinal.toByte()
            var flags = 0
            if (s.trialEndSeen) flags = flags or TRIAL_END_SEEN
            if (s.lastDayNoticeSeen) flags = flags or LAST_DAY_SEEN
            if (s.turnedOffSeen) flags = flags or TURNED_OFF_SEEN
            out[5] = flags.toByte()
            put(out, 8, s.trialStartWall, 8)
            put(out, 16, s.trialUsedMs, 8)
            put(out, 24, s.lastWall, 8)
            put(out, 32, s.lastElapsed, 8)
            put(out, 40, s.lastBoot, 4)
            if (s.playStatus != PlayStatus.NONE) s.purchaseTokenHash?.toByteArray()?.copyInto(out, HASH_AT)
            put(out, CRC_AT, Crc32.of(out, 0, CRC_AT), 4)
            return out
        }

        /** Null for anything that is not a sound version 1 file: the caller reads the defaults. */
        fun decode(bytes: ByteArray): ProState? {
            if (bytes.size != SIZE) return null
            for (i in MAGIC.indices) if (bytes[i] != MAGIC[i]) return null
            if (bytes[3] != VERSION) return null
            if (get(bytes, CRC_AT, 4) != Crc32.of(bytes, 0, CRC_AT)) return null
            val play = PlayStatus.entries.getOrNull(bytes[4].toInt()) ?: return null
            val flags = bytes[5].toInt() and 0xFF
            if (flags and (TRIAL_END_SEEN or LAST_DAY_SEEN or TURNED_OFF_SEEN).inv() != 0) return null
            if (bytes[6] != 0.toByte() || bytes[7] != 0.toByte()) return null
            val times = LongArray(4) { get(bytes, 8 + 8 * it, 8) }
            if (times.any { it < 0 }) return null
            val hash = bytes.copyOfRange(HASH_AT, HASH_AT + HASH_BYTES)
            val hasHash = hash.any { it != 0.toByte() }
            if (play == PlayStatus.NONE && hasHash) return null
            return ProState(
                trialStartWall = times[0],
                trialUsedMs = times[1],
                lastWall = times[2],
                lastElapsed = times[3],
                lastBoot = get(bytes, 40, 4),
                playStatus = play,
                purchaseTokenHash = if (hasHash) hash.toList() else null,
                trialEndSeen = flags and TRIAL_END_SEEN != 0,
                lastDayNoticeSeen = flags and LAST_DAY_SEEN != 0,
                turnedOffSeen = flags and TURNED_OFF_SEEN != 0,
            )
        }

        private fun put(into: ByteArray, at: Int, value: Long, length: Int) {
            for (i in 0 until length) into[at + i] = (value ushr (8 * i)).toByte()
        }

        private fun get(bytes: ByteArray, at: Int, length: Int): Long {
            var v = 0L
            for (i in 0 until length) v = v or ((bytes[at + i].toLong() and 0xFF) shl (8 * i))
            return v
        }
    }
}
