package com.cairnlabs.core.camera

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The level hint (P8.14, GrapheneOS Camera's "gyroscope suggestions"): how
 * far the phone is turned from straight, from the gravity sensor. Shown only
 * near level, as there: it appears once the phone is within [ENTER_ROLL]° of
 * straight and [ENTER_PITCH]° of upright, and goes when it is tipped more than
 * [EXIT_PITCH]° towards flat.
 */
class Level {
    /** Degrees from the nearest straight way of holding the phone, -45..45; positive when the phone is turned anticlockwise. */
    var roll = 0f
        private set

    /** Degrees the camera points above or below the horizon. */
    var pitch = 0f
        private set

    var shown = false
        private set

    private val filtered = FloatArray(3)
    private var started = false

    /** One gravity reading, in the phone's axes (x right, y up the screen, z out of it). */
    fun update(x: Float, y: Float, z: Float) {
        if (!started) {
            filtered[0] = x
            filtered[1] = y
            filtered[2] = z
            started = true
        } else {
            filtered[0] = ALPHA * filtered[0] + (1 - ALPHA) * x
            filtered[1] = ALPHA * filtered[1] + (1 - ALPHA) * y
            filtered[2] = ALPHA * filtered[2] + (1 - ALPHA) * z
        }
        val (fx, fy, fz) = filtered
        roll = rollOf(fx, fy)
        pitch = degrees(atan2(fz, sqrt(fx * fx + fy * fy)))
        shown = when {
            abs(pitch) > EXIT_PITCH -> false
            shown -> true
            else -> abs(roll) <= ENTER_ROLL && abs(pitch) <= ENTER_PITCH
        }
    }

    /** Whole degrees, 0 when within half a degree: what the hint shows and when it says "level". */
    val shownDegrees: Int get() = roll.roundToInt()

    val level: Boolean get() = shownDegrees == 0

    fun reset() {
        started = false
        shown = false
        roll = 0f
        pitch = 0f
    }

    companion object {
        const val ENTER_ROLL = 8f
        const val ENTER_PITCH = 25f
        const val EXIT_PITCH = 45f
        private const val ALPHA = 0.7f

        /** The phone's turn from the nearest of upright, either side or upside down. */
        internal fun rollOf(x: Float, y: Float): Float {
            if (x == 0f && y == 0f) return 0f
            val angle = degrees(atan2(x, y))
            val nearest = (angle / 90f).roundToInt() * 90f
            return angle - nearest
        }

        private fun degrees(radians: Float): Float = (radians * 180.0 / PI).toFloat()
    }
}
