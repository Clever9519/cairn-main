package com.cairnlabs.core.guide

import com.cairnlabs.core.io.Crc32
import com.cairnlabs.core.io.VaultFileSystem

/**
 * P23.6: what "Get started" remembers. [ticked] are the tasks that were read or opened (never what a vault holds: that
 * is read from the open area each time); [filesTipClosed] is the Files tab's tip; [finished] is that all of them were
 * ticked once and the button is gone for good (kept apart from [ticked], so the last tick is seen first).
 */
data class GuideState(
    val ticked: Set<GuideTask> = emptySet(),
    val filesTipClosed: Boolean = false,
    val finished: Boolean = false,
    /** P26.3 (D9): the one-time "You've hidden 25 things" card was answered. Once per install, never per vault. */
    val valueCardSeen: Boolean = false,
    /** P26.7 (M9): the note editor's keyboard hint was closed. Once per install. */
    val keyboardHintSeen: Boolean = false,
    /** P36.11: Get started opened by itself for a moment. Once per new vault, whichever area showed it. */
    val openedOnce: Boolean = false,
)

/**
 * `<noBackupFilesDir>/guide`: app state beside `pro` (the same pattern: a flags byte), shared by every area, not part
 * of any vault, backup or test vector. Nothing in it is secret or names the owner. A missing or damaged file reads as
 * nothing ticked.
 */
class GuideStore(private val fs: VaultFileSystem) {

    fun read(): GuideState {
        val bytes = runCatching { if (fs.exists(PATH)) fs.readBytes(PATH) else null }.getOrNull() ?: return GuideState()
        return decode(bytes) ?: GuideState()
    }

    /** Atomic, as `pro`. */
    fun write(state: GuideState) {
        fs.writeDurably(TMP, encode(state))
        fs.rename(TMP, PATH)
        fs.syncDirectory("")
    }

    fun delete() {
        fs.delete(TMP)
        fs.delete(PATH)
        fs.syncDirectory("")
    }

    companion object {
        const val PATH = "guide"
        const val TMP = "guide.tmp"
        const val SIZE = 10
        private val MAGIC = byteArrayOf(0x56, 0x47, 0x44) // "VGD"
        private const val VERSION: Byte = 1
        private const val TIP_CLOSED = 1
        private const val FINISHED = 2
        private const val VALUE_CARD_SEEN = 4
        private const val KEYBOARD_HINT_SEEN = 8
        private const val OPENED_ONCE = 16
        private const val CRC_AT = 6

        fun encode(s: GuideState): ByteArray {
            val out = ByteArray(SIZE)
            MAGIC.copyInto(out)
            out[3] = VERSION
            out[4] = s.ticked.fold(0) { bits, t -> bits or (1 shl t.ordinal) }.toByte()
            out[5] = (
                (if (s.filesTipClosed) TIP_CLOSED else 0) or (if (s.finished) FINISHED else 0) or
                    (if (s.valueCardSeen) VALUE_CARD_SEEN else 0) or (if (s.keyboardHintSeen) KEYBOARD_HINT_SEEN else 0) or
                    (if (s.openedOnce) OPENED_ONCE else 0)
                ).toByte()
            val crc = Crc32.of(out, 0, CRC_AT)
            for (i in 0 until 4) out[CRC_AT + i] = (crc ushr (8 * i)).toByte()
            return out
        }

        fun decode(bytes: ByteArray): GuideState? {
            if (bytes.size != SIZE) return null
            for (i in MAGIC.indices) if (bytes[i] != MAGIC[i]) return null
            if (bytes[3] != VERSION) return null
            var crc = 0L
            for (i in 0 until 4) crc = crc or ((bytes[CRC_AT + i].toLong() and 0xFF) shl (8 * i))
            if (crc != Crc32.of(bytes, 0, CRC_AT)) return null
            val bits = bytes[4].toInt() and 0xFF
            return GuideState(
                ticked = GuideTask.entries.filterTo(LinkedHashSet()) { bits and (1 shl it.ordinal) != 0 },
                filesTipClosed = bytes[5].toInt() and TIP_CLOSED != 0,
                finished = bytes[5].toInt() and FINISHED != 0,
                valueCardSeen = bytes[5].toInt() and VALUE_CARD_SEEN != 0,
                keyboardHintSeen = bytes[5].toInt() and KEYBOARD_HINT_SEEN != 0,
                openedOnce = bytes[5].toInt() and OPENED_ONCE != 0,
            )
        }
    }
}
