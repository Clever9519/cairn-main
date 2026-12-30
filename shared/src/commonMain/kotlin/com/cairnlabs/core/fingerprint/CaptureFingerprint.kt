package com.cairnlabs.core.fingerprint

/**
 * What the capture fingerprint says and how it is written (P18.8, plan F7; spec §6.3 and §8.3 field 17).
 * `capture_sha256` is SHA-256 over the bytes as they entered the vault, after location removal. It shows that
 * the stored file is the one that went in. It does not show when or where it was made ([HELP]).
 *
 * **No format change:** everything here reads fields the index already has.
 */
object CaptureFingerprint {
    const val TITLE = "Fingerprint (SHA-256)"

    /** F7's help line, word for word. */
    const val HELP =
        "This shows the file has not changed since it entered the vault. " +
            "It does not prove when or where it was made: with no internet, there is no outside timestamp."

    /*
     * F7 also wants "Edited in the vault" on a cropped or rotated photo. **It is not shown** (P18.8 fix round):
     * no field says an item was edited, and `source` 0 ("not recorded") is also what a photo edit, every note, a
     * v1 upgrade, a repaired item and a phone-camera or recorded item saved before the P18.8 fix round carry. An edited photo is a new item
     * with a fingerprint of its own, which is the part that matters. Needs Owner's yes: a `source` value 8
     * (spec §8.3 field 25, rule 8). See DECISIONS "P18.8 fix round".
     */
    const val NOT_RECORDED = "Not recorded (added before this version)"

    /** Hex characters in a group, and groups on a line, as shown. */
    const val GROUP_CHARS = 4
    const val GROUPS_PER_LINE = 4

    private const val DIGITS = "0123456789abcdef"

    /** Lower-case hex, no spaces: what `sha256sum` prints, and what Copy puts on the clipboard. */
    fun hex(sha: ByteArray): String {
        val out = StringBuilder(sha.size * 2)
        for (b in sha) {
            val v = b.toInt() and 0xff
            out.append(DIGITS[v shr 4]).append(DIGITS[v and 0x0f])
        }
        return out.toString()
    }

    /** [hex] in groups of four characters, [GROUPS_PER_LINE] groups to a line (64 characters: four lines of four groups). */
    fun grouped(sha: ByteArray): String {
        val groups = hex(sha).chunked(GROUP_CHARS)
        return groups.chunked(GROUPS_PER_LINE).joinToString("\n") { it.joinToString(" ") }
    }

    /** "Unchanged since it entered the vault on <date>." ([dateText] is the item's `added_at`, as Details shows it.) */
    fun unchangedLine(dateText: String): String = "Unchanged since it entered the vault on $dateText."

    const val CHANGED_LINE =
        "This does not match the fingerprint recorded when it entered the vault. The item opens, so the recorded fingerprint may be what is wrong."

    /**
     * **A damaged container is damaged, never "changed"** (the plan's rule): an item that fails to open, or whose
     * length is wrong, could not be compared at all. The line must not use the word "changed".
     */
    const val DAMAGED_LINE =
        "This item is damaged. It could not be read back, so it could not be compared with its fingerprint."

    /** Under Copy: the sensitive flag is a hint to the system, and keyboards and synced clipboards may still keep the text. */
    const val COPIED_LINE = "Copied. Your keyboard and other apps may keep what you copy."

    const val LOCKED_LINE = "The vault is locked."
    const val UNREADABLE_LINE = "This item could not be read. Try again."
    const val CANCELLED_LINE = "Check stopped."

    /** The one line a finished [CheckOutcome] says. */
    fun lineFor(outcome: CheckOutcome, dateText: String): String = when (outcome) {
        CheckOutcome.Unchanged -> unchangedLine(dateText)
        CheckOutcome.Changed -> CHANGED_LINE
        CheckOutcome.Damaged -> DAMAGED_LINE
        CheckOutcome.NotRecorded -> NOT_RECORDED
        CheckOutcome.Locked -> LOCKED_LINE
        CheckOutcome.Unreadable -> UNREADABLE_LINE
        CheckOutcome.Cancelled -> CANCELLED_LINE
    }
}
