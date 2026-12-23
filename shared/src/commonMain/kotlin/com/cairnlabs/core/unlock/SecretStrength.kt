package com.cairnlabs.core.unlock

import kotlin.math.roundToLong

/**
 * Why a pattern or PIN is weak. Advice only (decision 2 of P5.1): the screen
 * warns and asks "use anyway", and only [PatternRules.MIN_DOTS] and the PIN
 * length limits are enforced.
 */
enum class StrengthWarning {
    /** Pattern under 6 dots, or PIN under 8 digits (spec §3.2 encourages 8 or more). */
    SHORT,

    /** A pattern made of one or two straight lines, such as an L. */
    STRAIGHT_LINES,

    /** A pattern in the shape of a letter or the square, in any rotation, mirror image or direction. */
    COMMON_SHAPE,

    /** A PIN that is one digit repeated. */
    ONE_DIGIT,

    /** A PIN that counts up or down, such as 123456 or 987654. */
    SEQUENCE,

    /** A PIN that repeats a shorter block, such as 121212 or 12341234. */
    REPEATED_BLOCK,

    /** A PIN that reads as a date, the first thing anyone who knows you tries. */
    DATE,

    /** A PIN on the list of the most often chosen ones, mostly keypad shapes. */
    COMMON,
}

/**
 * What a secret is worth against the strongest attacker spec §3.2 describes:
 * code running as this app on the unlocked phone, making one Keystore call per
 * guess and ignoring the lockout. Decision 3 of P5.1: always the faster, TEE
 * figure, so the number shown is the worst case.
 */
class Assessment(
    val kind: UnlockKind,
    /** Dots or digits. */
    val length: Int,
    /** False when the secret may not be used at all (too few dots, or a PIN outside 6–16 digits). */
    val acceptable: Boolean,
    val warnings: Set<StrengthWarning>,
    /** How many secrets of this kind and exact length exist. */
    val space: Long,
) {
    /** Seconds to try every one of [space] at [SECONDS_PER_GUESS]. */
    val secondsToExhaust: Double get() = space * SECONDS_PER_GUESS

    /** "Malware on your unlocked phone could try every 6-dot pattern in about 8 minutes." */
    fun worthText(): String {
        val what = when (kind) {
            UnlockKind.PATTERN -> "$length-dot pattern"
            UnlockKind.PIN -> "$length-digit PIN"
        }
        return "Malware on your unlocked phone could try every $what in ${describeDuration(secondsToExhaust)}."
    }

    companion object {
        /**
         * One Keystore HMAC on the TEE, measured on the OnePlus CPH2491
         * (spec §3.2, `KeystoreLockAndLatencyTest.hmacLatency`). StrongBox is
         * about nine times slower; the faster figure is the honest worst case.
         */
        const val SECONDS_PER_GUESS = 0.0196
    }
}

object PatternRules {
    const val MIN_DOTS = PatternGrid.MIN_DOTS

    /** Below this a pattern is allowed but warned about (spec §3.2's table starts at 6). */
    const val ENCOURAGED_DOTS = 6

    fun assess(entry: SecretEntry): Assessment {
        check(entry.kind == UnlockKind.PATTERN)
        return entry.peek { bytes, length -> assess(bytes, length) }
    }

    /** [bytes] holds dot indices 0–8; only the first [length] are read. */
    fun assess(bytes: ByteArray, length: Int = bytes.size): Assessment {
        require(length in 0..PatternGrid.DOTS && length <= bytes.size)
        val warnings = mutableSetOf<StrengthWarning>()
        if (length < ENCOURAGED_DOTS) warnings += StrengthWarning.SHORT
        if (length >= 2 && segments(bytes, length) <= 2) warnings += StrengthWarning.STRAIGHT_LINES
        if (isCommonShape(bytes, length)) warnings += StrengthWarning.COMMON_SHAPE
        return Assessment(
            kind = UnlockKind.PATTERN,
            length = length,
            acceptable = length >= MIN_DOTS,
            warnings = warnings,
            space = if (length == 0) 0 else PatternGrid.countPatterns(length),
        )
    }

    /** How many straight strokes the pattern is drawn with: consecutive moves in the same direction are one. */
    private fun segments(bytes: ByteArray, length: Int): Int {
        var count = 0
        var lastDr = 0
        var lastDc = 0
        for (i in 1 until length) {
            val a = bytes[i - 1].toInt()
            val b = bytes[i].toInt()
            var dr = PatternGrid.row(b) - PatternGrid.row(a)
            var dc = PatternGrid.column(b) - PatternGrid.column(a)
            val g = gcd(kotlin.math.abs(dr), kotlin.math.abs(dc))
            dr /= g
            dc /= g
            if (i == 1 || dr != lastDr || dc != lastDc) count++
            lastDr = dr
            lastDc = dc
        }
        return count
    }

    private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

    private fun isCommonShape(bytes: ByteArray, length: Int): Boolean =
        commonShapes.any { shape ->
            shape.size == length && (0 until length).all { shape[it] == bytes[it] }
        }

    /**
     * Letters and outlines people draw, each in all eight rotations and mirror
     * images and in both directions. The L is not here: [StrengthWarning.STRAIGHT_LINES]
     * already covers it.
     */
    private val baseShapes: List<IntArray> = listOf(
        intArrayOf(0, 1, 2, 4, 6, 7, 8), // Z
        intArrayOf(6, 3, 0, 4, 8, 5, 2), // N
        intArrayOf(0, 3, 6, 7, 8, 5, 2), // U (and C)
        intArrayOf(0, 1, 2, 5, 4, 3, 6, 7, 8), // S, the snake
        intArrayOf(6, 3, 0, 4, 2, 5, 8), // M (and W)
        intArrayOf(0, 1, 2, 5, 8, 7, 6, 3), // the square
        intArrayOf(0, 1, 2, 5, 8, 7, 6, 3, 4), // the spiral
        intArrayOf(0, 1, 2, 4, 6), // 7
        intArrayOf(0, 1, 4, 3), // the small square
        intArrayOf(1, 5, 7, 3), // the diamond
    )

    private val commonShapes: List<ByteArray> by lazy {
        val transforms: List<(Int, Int) -> Pair<Int, Int>> = listOf(
            { r, c -> r to c },
            { r, c -> c to 2 - r },
            { r, c -> 2 - r to 2 - c },
            { r, c -> 2 - c to r },
            { r, c -> r to 2 - c },
            { r, c -> c to r },
            { r, c -> 2 - r to c },
            { r, c -> 2 - c to 2 - r },
        )
        val out = mutableListOf<ByteArray>()
        for (shape in baseShapes) for (t in transforms) {
            val moved = ByteArray(shape.size) { i ->
                val (r, c) = t(PatternGrid.row(shape[i]), PatternGrid.column(shape[i]))
                PatternGrid.dot(r, c).toByte()
            }
            out += moved
            out += moved.reversedArray()
        }
        out.distinctBy { it.toList() }
    }
}

object PinRules {
    /** Spec §3.2: PINs of 6 to 16 digits, 8 or more encouraged. */
    const val MIN_DIGITS = 6
    const val MAX_DIGITS = 16
    const val ENCOURAGED_DIGITS = 8

    fun assess(entry: SecretEntry): Assessment {
        check(entry.kind == UnlockKind.PIN)
        return entry.peek { bytes, length -> assess(bytes, length) }
    }

    /** [bytes] holds ASCII digits; only the first [length] are read. */
    fun assess(bytes: ByteArray, length: Int = bytes.size): Assessment {
        require(length in 0..bytes.size)
        val digitsOnly = (0 until length).all { bytes[it] in ZERO..NINE }
        val warnings = mutableSetOf<StrengthWarning>()
        if (length < ENCOURAGED_DIGITS) warnings += StrengthWarning.SHORT
        if (digitsOnly && length >= 2) {
            if (isOneDigit(bytes, length)) {
                warnings += StrengthWarning.ONE_DIGIT
            } else if (isRepeatedBlock(bytes, length)) {
                warnings += StrengthWarning.REPEATED_BLOCK
            }
            if (isSequence(bytes, length)) warnings += StrengthWarning.SEQUENCE
            if (isDate(bytes, length)) warnings += StrengthWarning.DATE
            if (isCommon(bytes, length)) warnings += StrengthWarning.COMMON
        }
        var space = 1L
        repeat(length) { space *= 10 }
        return Assessment(
            kind = UnlockKind.PIN,
            length = length,
            acceptable = digitsOnly && length in MIN_DIGITS..MAX_DIGITS,
            warnings = warnings,
            space = if (length == 0) 0 else space,
        )
    }

    private const val ZERO = '0'.code.toByte()
    private const val NINE = '9'.code.toByte()

    private fun digit(bytes: ByteArray, i: Int): Int = bytes[i] - ZERO

    private fun isOneDigit(bytes: ByteArray, length: Int): Boolean =
        (1 until length).all { bytes[it] == bytes[0] }

    /** Counts up or down one at a time, wrapping 9 to 0 (567890) and 0 to 9. */
    private fun isSequence(bytes: ByteArray, length: Int): Boolean {
        val up = (1 until length).all { (digit(bytes, it) - digit(bytes, it - 1) + 10) % 10 == 1 }
        val down = (1 until length).all { (digit(bytes, it - 1) - digit(bytes, it) + 10) % 10 == 1 }
        return up || down
    }

    private fun isRepeatedBlock(bytes: ByteArray, length: Int): Boolean {
        for (block in 2..length / 2) {
            if (length % block != 0) continue
            if ((block until length).all { bytes[it] == bytes[it - block] }) return true
        }
        return false
    }

    private fun number(bytes: ByteArray, from: Int, count: Int): Int {
        var n = 0
        for (i in from until from + count) n = n * 10 + digit(bytes, i)
        return n
    }

    private fun validDay(day: Int, month: Int): Boolean {
        if (month !in 1..12 || day < 1) return false
        val max = when (month) {
            2 -> 29
            4, 6, 9, 11 -> 30
            else -> 31
        }
        return day <= max
    }

    /** DDMMYY, MMDDYY, YYMMDD; DDMMYYYY, MMDDYYYY, YYYYMMDD with a year from 1900 to 2099. */
    private fun isDate(bytes: ByteArray, length: Int): Boolean = when (length) {
        6 -> {
            val a = number(bytes, 0, 2)
            val b = number(bytes, 2, 2)
            val c = number(bytes, 4, 2)
            validDay(a, b) || validDay(b, a) || validDay(c, b)
        }
        8 -> {
            val a = number(bytes, 0, 2)
            val b = number(bytes, 2, 2)
            val tailYear = number(bytes, 4, 4)
            val headYear = number(bytes, 0, 4)
            val m = number(bytes, 4, 2)
            val d = number(bytes, 6, 2)
            (tailYear in 1900..2099 && (validDay(a, b) || validDay(b, a))) ||
                (headYear in 1900..2099 && validDay(d, m))
        }
        else -> false
    }

    private fun isCommon(bytes: ByteArray, length: Int): Boolean =
        common.any { it.size == length && (0 until length).all { i -> it[i] == bytes[i] } }

    /**
     * Often-chosen PINs the other rules miss: mostly lines and shapes on the
     * keypad, and mirrored halves. Constants, not secrets.
     */
    private val common: List<ByteArray> = listOf(
        "159753", "753951", "357951", "951357", "147258", "258369", "369258", "852741",
        "147852", "963852", "123654", "789456", "456123", "456789", "112233", "111222",
        "123321", "321123", "159357", "147369", "102030", "142536", "741852", "852963",
        "11223344", "12344321", "14725836", "15975346", "13579246", "11112222", "12341234",
    ).map { it.encodeToByteArray() }
}

/** "about 8 minutes", "about 23 days", "about 6 million years". English only, like the rest of v1's text. */
fun describeDuration(seconds: Double): String {
    val minute = 60.0
    val hour = 60 * minute
    val day = 24 * hour
    val year = 365.25 * day
    val month = year / 12
    fun about(n: Double, unit: String): String {
        val r = n.roundToLong().coerceAtLeast(1)
        return "about $r $unit${if (r == 1L) "" else "s"}"
    }
    return when {
        seconds < 90 -> about(((seconds / 10).roundToLong() * 10).toDouble().coerceAtLeast(1.0), "second")
        seconds < 90 * minute -> about(seconds / minute, "minute")
        seconds < 36 * hour -> about(seconds / hour, "hour")
        seconds < 60 * day -> about(seconds / day, "day")
        seconds < 2 * year -> about(seconds / month, "month")
        seconds < 1_000 * year -> about(seconds / year, "year")
        seconds < 1_000_000 * year -> "about ${(seconds / year / 1_000).roundToLong()} thousand years"
        else -> "about ${(seconds / year / 1_000_000).roundToLong()} million years"
    }
}
