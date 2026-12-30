package com.cairnlabs.core.camera

import kotlin.math.abs

/**
 * P36.20: which side of the phone took a photo, from the focal length in it ([taken], in mm) and those of the phone's
 * front cameras ([front]) and of the back cameras it lists ([back]). A photo names no side, and a phone need not list
 * every back camera, so a length no front camera has is the back's. Null when it cannot be told.
 */
fun lensOfPhoto(taken: Double, front: List<Float>, back: List<Float>): Lens? {
    if (!(taken > 0.0) || front.isEmpty()) return null
    fun among(all: List<Float>) = all.any { abs(it - taken) <= FOCAL_ROUNDING_MM }
    return when {
        !among(front) -> Lens.BACK
        among(back) -> null
        else -> Lens.FRONT
    }
}

/** Photos carry the length rounded to one or two decimals. */
private const val FOCAL_ROUNDING_MM = 0.051
