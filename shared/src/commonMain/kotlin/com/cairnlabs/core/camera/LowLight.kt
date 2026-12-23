package com.cairnlabs.core.camera

/**
 * Whether the scene in front of the camera is dark (P8.16), from the ISO of
 * its preview frames.
 *
 * Why it matters: a Zero lag photo is a preview frame the camera already
 * held, so it skips whatever the phone does to a photo taken in the ordinary
 * way. On the S25 that is its low-light noise reduction, and the same dark
 * scene came out about fifteen times grainier (DECISIONS P8.16). In the dark
 * the Zero lag shutter therefore shoots as Fast ([shootsZeroLag]).
 *
 * Dark starts at [ENTER_ISO] and ends at [LEAVE_ISO], and each must have
 * lasted [FRAMES] frames, so a scene near the mark or a light going past does
 * not switch the camera back and forth: every switch rebinds it.
 */
class DarkScene {
    var dark = false
        private set

    /** Frames in a row on the other side of the mark. */
    private var run = 0

    /** One preview frame's ISO. True when [dark] changed with it. */
    fun frame(iso: Int): Boolean {
        val other = if (dark) iso <= LEAVE_ISO else iso >= ENTER_ISO
        if (!other) {
            run = 0
            return false
        }
        if (++run < FRAMES) return false
        run = 0
        dark = !dark
        return true
    }

    companion object {
        /** Where grain starts to show on a phone's sensor. A judgement, not a measurement. */
        const val ENTER_ISO = 800
        const val LEAVE_ISO = 400

        /** About half a second of preview. */
        const val FRAMES = 15
    }
}

/**
 * Whether zero shutter lag is offered on [lens] (P8.16): only on the back
 * camera, and only where the camera reports it. The S25's front camera
 * reports it and then cannot start: the session fails ("Error configuring
 * streams: Broken pipe"), the preview stops and no photo arrives. A front
 * camera has no focus to wait for, so it gains nothing from it anyway (P8.5:
 * 0.25 to 0.30 s in every mode).
 */
fun offersZeroLag(lens: Lens, cameraReportsIt: Boolean): Boolean = lens == Lens.BACK && cameraReportsIt

/** Whether a photo is taken with zero shutter lag: chosen, offered by the lens, and not in the dark (P8.16). */
fun shootsZeroLag(shutter: ShutterMode, zslSupported: Boolean, dark: Boolean): Boolean =
    shutter == ShutterMode.ZERO_LAG && zslSupported && !dark

/**
 * Whether the preview's ISO is read at all (P8.16): only while Zero lag is
 * chosen on a lens that has it, in the camera's own mode. With any other
 * shutter the camera is set up exactly as before.
 */
fun watchesTheScene(shutter: ShutterMode, zslSupported: Boolean, makerMode: MakerMode?): Boolean =
    shutter == ShutterMode.ZERO_LAG && zslSupported && makerMode == null
