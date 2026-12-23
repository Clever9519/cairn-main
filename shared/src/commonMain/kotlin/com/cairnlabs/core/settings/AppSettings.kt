package com.cairnlabs.core.settings

import com.cairnlabs.core.io.Crc32
import com.cairnlabs.core.io.VaultFileSystem

/**
 * The app's settings (P5.4). Plain, because two of them are needed before
 * the vault is open: whether the pattern is drawn, and whether a wrong guess
 * can erase the vault.
 */
data class AppSettings(
    /** Lock after this many minutes without a touch: one of [IDLE_CHOICES]. */
    val idleMinutes: Int = DEFAULT_IDLE_MINUTES,
    /** Draw the pattern while it is drawn on the unlock screen. */
    val showPatternTrail: Boolean = true,
    /** Erase the vault on the [com.cairnlabs.core.unlock.AutoWipe.AFTER_FAILURES]th wrong guess in a row (P5.4c). */
    val autoWipe: Boolean = false,
    /**
     * Set when `vault.attempts` was found damaged, cleared by the next
     * successful unlock. While set, the auto-wipe cannot fire: spec §8 rule 2,
     * since a damaged counter is reset to failures that never happened.
     */
    val wipeDisarmed: Boolean = false,
    /**
     * The owner chose "Don't show this again" on the note before the phone's own camera app
     * opens (P8.17; flag bit 6, spec v2 §17). Off by default: the note is shown. One choice
     * covers the photo note and the video note; Settings turns the note back on.
     */
    val hidePhoneCameraNote: Boolean = false,
    /**
     * Lockdown (P15.3, plan D5; flag bit 7, spec v2 §17): a long press on a Lock button locked the
     * vault and turned fingerprint unlock off, and the question "Turn fingerprint unlock back on?"
     * is still to be asked, in the area the fingerprint used to open, after its next pattern or
     * PIN unlock. Cleared when it is answered, or when the fingerprint is turned on by hand.
     */
    val lockdownPending: Boolean = false,
    /**
     * "Require PIN after restart" (P15.3, plan D6; byte 6 bit 0, spec v2 §17): after each phone
     * restart the fingerprint is not offered until one pattern or PIN unlock of the area it opens.
     */
    val pinAfterRestart: Boolean = false,
    /**
     * "Shuffle the PIN keypad" (P15.5, plan D6; flag bit 4, spec v2 §17): the digits take new places
     * each time a PIN pad is shown and after each wrong guess. Off by default.
     */
    val shuffleKeypad: Boolean = false,
    /**
     * "Lock when turned face down or shaken" (P15.6, plan D6; flag bit 5, spec v2 §17): while the vault is
     * open and on screen, the phone lying screen down, or a hard shake, locks it at once. Off by default.
     */
    val panicLock: Boolean = false,
    /**
     * "Unlock history" (P17.5, plan E4; byte 6 bit 6, spec v2 §17): each wrong guess, written while locked through the
     * inbox, and each unlock are recorded in a hidden history item. Off by default. Read while locked, so it is in this
     * plaintext file: anyone with a copy of the app's files can see that it is on.
     */
    val unlockHistory: Boolean = false,
    /**
     * "Photo after wrong tries" (P17.4, plan E3; byte 6 bit 2 on, bits 3 to 5 the choice, spec v2 §17): 0 for off, else
     * one of [INTRUDER_CHOICES]: the front camera takes one photo into the inbox each time the count of wrong tries
     * reaches a multiple of this. Off by default. Read while locked, so it is in this plaintext file: anyone with a
     * copy of the app's files can see that it is on.
     */
    val intruderPhotoAfter: Int = 0,
    /**
     * The phone's boot count at the last pattern or PIN unlock of **the area the fingerprint
     * opens** (P15.3; bytes 8 to 11, spec v2 §17), 0 for none or unknown. Written by no other
     * area's unlock, so a forced decoy unlock never brings the fingerprint back for the real
     * vault. A u32, as the boot count in `vault.attempts`.
     */
    val lastSecretUnlockBoot: Long = 0L,
) {
    init {
        require(idleMinutes in IDLE_CHOICES) { "idle timeout must be one of $IDLE_CHOICES" }
        require(lastSecretUnlockBoot in 0..U32_MAX) { "the boot count is a u32" }
        require(intruderPhotoAfter == 0 || intruderPhotoAfter in INTRUDER_CHOICES) {
            "the intruder photo's count must be off or one of $INTRUDER_CHOICES"
        }
    }

    val idleTimeoutMs: Long get() = idleMinutes * 60_000L

    companion object {
        val IDLE_CHOICES = listOf(1, 2, 5, 10)
        const val DEFAULT_IDLE_MINUTES = 2

        /** The wrong-try counts the intruder photo can follow (P17.4, plan E3, as Owner changed it). */
        val INTRUDER_CHOICES = listOf(1, 2, 3, 5, 10)

        /** The count suggested when "Photo after wrong tries" is turned on. */
        const val INTRUDER_DEFAULT = 3
        private const val U32_MAX = 0xFFFF_FFFFL
    }
}

/**
 * `<filesDir>/settings` (P5.4 decision 1; spec §1, §13, v2 §17): sixteen bytes beside
 * `unlock.kind`, outside `vault/`, so no backup carries them.
 *
 * ```
 * 0   3  magic "VST"
 * 3   1  version 2 (P15.3; version 1 is twelve bytes and still reads, §17)
 * 4   1  idle minutes: 1, 2, 5 or 10
 * 5   1  flags: bit 0 show the pattern, bit 1 auto-wipe on, bit 2 auto-wipe disarmed,
 *          bit 3 was "remove camera maker data" (P7.4; dropped in P21.21: read and ignored, written 0),
 *          bit 4 shuffle the PIN keypad (P15.5), bit 5 lock when turned face down or shaken (P15.6),
 *          bit 6 never show the note before the phone's camera app (P8.17),
 *          bit 7 lockdown waiting for the next pattern or PIN unlock (P15.3)
 * 6   1  flags 2: bit 0 require the pattern or PIN after each phone restart (P15.3),
 *          bit 2 photo after wrong tries is on (P17.4), bits 3 to 5 its choice (0 = after 1, 1 = 2, 2 = 3, 3 = 5,
 *          4 = 10; 0 while it is off), bit 1 was "remove location when adding" (P21.20; dropped in P21.21: read and ignored, written 0), bit 6 unlock history (P17.5), bit 7 reserved, 0
 * 7   1  reserved, 0
 * 8   4  boot count at the last pattern or PIN unlock of the fingerprint's area (P15.3), u32 little-endian
 * 12  4  CRC32 of bytes 0–11, little-endian
 * ```
 *
 * **A version 1 file** has bytes 6 and 7 reserved (0), no bit 7 and no boot count, and its CRC
 * of bytes 0–7 at 8–11; it reads with the three new settings at their defaults, and the next
 * write makes it version 2.
 *
 * A missing or damaged file reads as the defaults, which leave the auto-wipe
 * off: damage can never arm it. (Nor does it turn on "Require PIN after restart".)
 */
class AppSettingsStore(private val fs: VaultFileSystem) {

    fun read(): AppSettings {
        val bytes = runCatching { if (fs.exists(PATH)) fs.readBytes(PATH) else null }.getOrNull() ?: return AppSettings()
        return decode(bytes) ?: AppSettings()
    }

    /** Atomic, as every other file: temp file, fsync, rename, fsync of `filesDir`. */
    fun write(settings: AppSettings) {
        fs.writeDurably(TMP, encode(settings))
        fs.rename(TMP, PATH)
        fs.syncDirectory(ROOT)
    }

    /** For the auto-wipe, which takes the app back to first-run setup. */
    fun delete() {
        fs.delete(TMP)
        fs.delete(PATH)
        fs.syncDirectory(ROOT)
    }

    companion object {
        const val PATH = "settings"
        const val TMP = "settings.tmp"
        private const val ROOT = ""
        const val SIZE = 16
        const val SIZE_V1 = 12
        private val MAGIC = byteArrayOf(0x56, 0x53, 0x54) // "VST"
        private const val VERSION: Byte = 2
        private const val VERSION_1: Byte = 1
        private const val TRAIL = 1
        private const val WIPE = 2
        private const val DISARMED = 4
        // P21.21: no setting any more. An old file with the bit still reads (never as damage), and it is written 0.
        private const val MAKER_DATA = 8
        private const val SHUFFLE_KEYPAD = 16
        private const val PANIC_LOCK = 32
        private const val HIDE_PHONE_NOTE = 64
        private const val LOCKDOWN_PENDING = 128
        private const val PIN_AFTER_RESTART = 1
        // P21.21: as MAKER_DATA, a dropped setting.
        private const val REMOVE_LOCATION = 2
        private const val UNLOCK_HISTORY = 64
        private const val INTRUDER_ON = 4
        private const val INTRUDER_SHIFT = 3
        private const val INTRUDER_MASK = 0b111 shl INTRUDER_SHIFT

        fun encode(s: AppSettings): ByteArray {
            val out = ByteArray(SIZE)
            MAGIC.copyInto(out)
            out[3] = VERSION
            out[4] = s.idleMinutes.toByte()
            var flags = 0
            if (s.showPatternTrail) flags = flags or TRAIL
            if (s.autoWipe) flags = flags or WIPE
            if (s.wipeDisarmed) flags = flags or DISARMED
            if (s.shuffleKeypad) flags = flags or SHUFFLE_KEYPAD
            if (s.panicLock) flags = flags or PANIC_LOCK
            if (s.hidePhoneCameraNote) flags = flags or HIDE_PHONE_NOTE
            if (s.lockdownPending) flags = flags or LOCKDOWN_PENDING
            out[5] = flags.toByte()
            var flags2 = 0
            if (s.pinAfterRestart) flags2 = flags2 or PIN_AFTER_RESTART
            if (s.unlockHistory) flags2 = flags2 or UNLOCK_HISTORY
            if (s.intruderPhotoAfter != 0) {
                flags2 = flags2 or INTRUDER_ON or (AppSettings.INTRUDER_CHOICES.indexOf(s.intruderPhotoAfter) shl INTRUDER_SHIFT)
            }
            out[6] = flags2.toByte()
            for (i in 0 until 4) out[8 + i] = (s.lastSecretUnlockBoot ushr (8 * i)).toByte()
            val crc = Crc32.of(out, 0, 12)
            for (i in 0 until 4) out[12 + i] = (crc ushr (8 * i)).toByte()
            return out
        }

        /** Null for anything that is not a sound version 1 or version 2 file: the caller reads the defaults. */
        fun decode(bytes: ByteArray): AppSettings? {
            for (i in MAGIC.indices) if (bytes.getOrNull(i) != MAGIC[i]) return null
            return when (bytes.getOrNull(3)) {
                VERSION_1 -> decodeV1(bytes)
                VERSION -> decodeV2(bytes)
                else -> null
            }
        }

        private fun u32At(bytes: ByteArray, at: Int): Long {
            var v = 0L
            for (i in 0 until 4) v = v or ((bytes[at + i].toLong() and 0xFF) shl (8 * i))
            return v
        }

        private fun decodeV1(bytes: ByteArray): AppSettings? {
            if (bytes.size != SIZE_V1) return null
            if (u32At(bytes, 8) != Crc32.of(bytes, 0, 8)) return null
            val idle = bytes[4].toInt()
            if (idle !in AppSettings.IDLE_CHOICES) return null
            val flags = bytes[5].toInt() and 0xFF
            if (flags and (TRAIL or WIPE or DISARMED or MAKER_DATA or HIDE_PHONE_NOTE).inv() != 0) return null
            if (bytes[6] != 0.toByte() || bytes[7] != 0.toByte()) return null
            return AppSettings(
                idleMinutes = idle,
                showPatternTrail = flags and TRAIL != 0,
                autoWipe = flags and WIPE != 0,
                wipeDisarmed = flags and DISARMED != 0,
                hidePhoneCameraNote = flags and HIDE_PHONE_NOTE != 0,
            )
        }

        private fun decodeV2(bytes: ByteArray): AppSettings? {
            if (bytes.size != SIZE) return null
            if (u32At(bytes, 12) != Crc32.of(bytes, 0, 12)) return null
            val idle = bytes[4].toInt()
            if (idle !in AppSettings.IDLE_CHOICES) return null
            val flags = bytes[5].toInt() and 0xFF
            if (flags and (TRAIL or WIPE or DISARMED or MAKER_DATA or SHUFFLE_KEYPAD or PANIC_LOCK or HIDE_PHONE_NOTE or LOCKDOWN_PENDING).inv() != 0) return null
            val flags2 = bytes[6].toInt() and 0xFF
            if (flags2 and (PIN_AFTER_RESTART or REMOVE_LOCATION or UNLOCK_HISTORY or INTRUDER_ON or INTRUDER_MASK).inv() != 0 || bytes[7] != 0.toByte()) return null
            // P17.4: the choice bits are 0 while it is off, and one of the five choices while it is on; anything else is damage.
            val choice = (flags2 and INTRUDER_MASK) shr INTRUDER_SHIFT
            val intruder = when {
                flags2 and INTRUDER_ON != 0 -> AppSettings.INTRUDER_CHOICES.getOrNull(choice) ?: return null
                choice != 0 -> return null
                else -> 0
            }
            return AppSettings(
                idleMinutes = idle,
                showPatternTrail = flags and TRAIL != 0,
                autoWipe = flags and WIPE != 0,
                wipeDisarmed = flags and DISARMED != 0,
                hidePhoneCameraNote = flags and HIDE_PHONE_NOTE != 0,
                lockdownPending = flags and LOCKDOWN_PENDING != 0,
                shuffleKeypad = flags and SHUFFLE_KEYPAD != 0,
                panicLock = flags and PANIC_LOCK != 0,
                pinAfterRestart = flags2 and PIN_AFTER_RESTART != 0,
                unlockHistory = flags2 and UNLOCK_HISTORY != 0,
                intruderPhotoAfter = intruder,
                lastSecretUnlockBoot = u32At(bytes, 8),
            )
        }
    }
}

/**
 * What protects this vault, shown read-only in Settings (spec §3.3 asks for
 * the key storage; P3.2's calibration for the Argon2id figures).
 */
data class ProtectionInfo(
    /** Where the device key lives, or null if it could not be read just now. */
    val keyStorage: com.cairnlabs.core.crypto.HardwareSecurityLevel?,
    val memoryBytes: Long,
    val passes: Long,
)
