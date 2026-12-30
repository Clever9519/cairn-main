package com.cairnlabs.core.unlock

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto

/** Which secret the vault's unlock slot takes (docs/VAULT_FORMAT.md §3.2). Only one is ever configured. */
enum class UnlockKind {
    /** Dot indices 0–8 in the order touched, one byte each. */
    PATTERN,

    /** The digits as ASCII, `0x30`–`0x39`. */
    PIN,
}

/**
 * A pattern or PIN while it is being entered (P5.1).
 *
 * The secret goes straight from the pad into one fixed array of [capacity]
 * bytes, already in the spec §3.2 encoding, so it never exists as a `String`,
 * a list of boxed numbers, Compose state or saved state (CLAUDE.md rule 2,
 * spec §14). [take] hands a copy over as [SecretBytes], which the receiver owns
 * and closes; [clear] and [close] wipe the array.
 *
 * Not thread-safe: the pads use it from the main thread only.
 */
class SecretEntry private constructor(val kind: UnlockKind, val capacity: Int) : AutoCloseable {

    private val buffer = ByteArray(capacity)
    private var closed = false

    /** How many dots or digits are in. Not secret: the pads show it. */
    var length: Int = 0
        private set

    val isEmpty: Boolean get() = length == 0
    val isFull: Boolean get() = length == capacity

    /**
     * The dot at [position] in the order touched, for drawing the trail.
     * Patterns only: a PIN pad shows how many digits are in, never which.
     */
    fun dotAt(position: Int): Int {
        check(kind == UnlockKind.PATTERN) { "a PIN is never read back for display" }
        require(position in 0 until length) { "no dot at position $position" }
        return buffer[position].toInt()
    }

    /** True when [dot] is already in the pattern. Patterns only. */
    fun containsDot(dot: Int): Boolean {
        check(kind == UnlockKind.PATTERN) { "patterns only" }
        for (i in 0 until length) if (buffer[i].toInt() == dot) return true
        return false
    }

    /** Appends one dot (0–8). Returns false, changing nothing, if it is already in or the entry is full. */
    fun appendDot(dot: Int): Boolean {
        check(kind == UnlockKind.PATTERN) { "patterns only" }
        require(dot in 0 until PatternGrid.DOTS) { "a dot is 0–8" }
        if (isFull || containsDot(dot)) return false
        return append(dot.toByte())
    }

    /** Appends one digit (0–9) as ASCII. Returns false, changing nothing, if the entry is full. */
    fun appendDigit(digit: Int): Boolean {
        check(kind == UnlockKind.PIN) { "PINs only" }
        require(digit in 0..9) { "a digit is 0–9" }
        if (isFull) return false
        return append(('0'.code + digit).toByte())
    }

    /** Removes the last dot or digit and zeroes its byte. */
    fun removeLast() {
        checkOpen()
        if (length == 0) return
        length--
        buffer[length] = 0
    }

    /** Wipes everything entered so far. The entry stays usable. */
    fun clear() {
        checkOpen()
        VaultCrypto.wipe(buffer)
        length = 0
    }

    /**
     * A copy of what was entered, in the spec §3.2 encoding, for the receiver
     * to own and close. The entry itself is left as it is, so a pattern can
     * stay on screen until the next touch; call [clear] when it should go.
     */
    fun take(): SecretBytes {
        checkOpen()
        check(length > 0) { "nothing entered" }
        return SecretBytes.adopt(buffer.copyOf(length))
    }

    /**
     * Runs [block] on the live bytes (exactly [length] of them are meaningful)
     * without making a copy, for the strength checks. [block] must not keep
     * the array.
     */
    fun <R> peek(block: (bytes: ByteArray, length: Int) -> R): R {
        checkOpen()
        return block(buffer, length)
    }

    /** Wipes the bytes. Idempotent; the entry is unusable afterwards. */
    override fun close() {
        if (closed) return
        VaultCrypto.wipe(buffer)
        length = 0
        closed = true
    }

    /** Never prints the contents. */
    override fun toString(): String = "SecretEntry(kind=$kind, length=$length, closed=$closed)"

    private fun append(b: Byte): Boolean {
        checkOpen()
        buffer[length] = b
        length++
        return true
    }

    private fun checkOpen() = check(!closed) { "SecretEntry has been closed and wiped" }

    companion object {
        /** A pattern cannot revisit a dot, so 9 is the most it can hold. */
        fun pattern(): SecretEntry = SecretEntry(UnlockKind.PATTERN, PatternGrid.DOTS)

        fun pin(): SecretEntry = SecretEntry(UnlockKind.PIN, PinRules.MAX_DIGITS)
    }
}
