package com.cairnlabs.core

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Point
import android.os.Build
import com.cairnlabs.core.ui.ember.EmberAdaptive

/**
 * P36.13: the main window turns with the device on tablets and open foldables, and stays upright on phones. It is asked
 * again at every change of the display, so folding shut goes back to upright. The window handles its own configuration
 * changes, so nothing restarts and nothing is saved. The locked windows keep the manifest's rule. Main thread.
 */
class ScreenTurning(private val activity: Activity) {
    /** The camera and the scanner are laid out for an upright screen only. */
    var keepUpright: Boolean = false
        set(value) {
            field = value
            apply()
        }

    /** A new configuration. An older Android can report it before the display has its new size, so it is asked twice. */
    fun changed() {
        apply()
        activity.window.decorView.post { if (!activity.isDestroyed) apply() }
    }

    fun apply() {
        val wanted = if (EmberAdaptive.mayTurn(shorterSideDp(), keepUpright)) {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        if (activity.requestedOrientation != wanted) activity.requestedOrientation = wanted
    }

    /** Of the display the window is on, not of the window: a tablet in split screen still turns, a phone never does. */
    private fun shorterSideDp(): Float {
        val shorter = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.windowManager.maximumWindowMetrics.bounds.let { minOf(it.width(), it.height()) }
        } else {
            val size = Point()
            @Suppress("DEPRECATION")
            activity.windowManager.defaultDisplay.getRealSize(size)
            minOf(size.x, size.y)
        }
        return shorter / activity.resources.displayMetrics.density
    }
}
