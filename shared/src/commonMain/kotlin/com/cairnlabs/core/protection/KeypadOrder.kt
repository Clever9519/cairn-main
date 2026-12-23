package com.cairnlabs.core.protection

import com.cairnlabs.core.crypto.VaultCrypto

/**
 * The shuffled PIN keypad's order (P15.5, plan D6; spec v2 §17 flags bit 4).
 *
 * [digits] is the ten digits in the ten places of the pad: places 0 to 8 are the three rows of three,
 * place 9 is the bottom middle (between Delete and OK). The usual order is 1 to 9, then 0.
 *
 * The shuffle is Fisher-Yates over bytes from `VaultCrypto.randomBytes` (spec §0: no other source),
 * each index drawn by rejection sampling, so every one of the 10! orders is equally likely (no modulo
 * bias). Nothing here is secret in itself, but it is never logged or saved: a new one is drawn each
 * time the pad is shown and after each wrong guess.
 */
object KeypadOrder {
    /** The usual layout: 1 to 9 in rows, then 0. */
    val USUAL: List<Int> = listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 0)

    /** A fresh random order of the digits 0 to 9. [random] is `VaultCrypto.randomBytes`; tests pass their own. */
    fun shuffled(random: (Int) -> ByteArray = VaultCrypto::randomBytes): List<Int> {
        val digits = USUAL.toMutableList()
        val draw = ByteDraw(random)
        for (i in digits.lastIndex downTo 1) {
            val j = draw.below(i + 1)
            val t = digits[i]
            digits[i] = digits[j]
            digits[j] = t
        }
        return digits
    }

    /** Uniform integers below a bound from a byte source, by rejection: a byte at or above the largest multiple of the bound is thrown away. */
    private class ByteDraw(private val random: (Int) -> ByteArray) {
        private var buffer = ByteArray(0)
        private var at = 0

        fun below(bound: Int): Int {
            require(bound in 1..256)
            val limit = 256 - 256 % bound
            while (true) {
                if (at >= buffer.size) {
                    buffer = random(BATCH)
                    at = 0
                    check(buffer.isNotEmpty()) { "no random bytes" }
                }
                val b = buffer[at++].toInt() and 0xFF
                if (b < limit) return b % bound
            }
        }
    }

    private const val BATCH = 32
}
