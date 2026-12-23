package app.fl

import android.graphics.Color
import android.os.Build
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge

/**
 * P31.8: Android 14 and older would keep the status and navigation bars solid black, hiding dark icons on light
 * screens. They are made see-through and the app draws behind them, as Android 15 does by itself, so every screen's
 * bars take its own background. [alwaysDark]: light icons whatever the phone's theme (the locked camera's windows);
 * otherwise the icons start as the theme says and the screen shown then sets them (`setLightSystemBars`).
 */
fun ComponentActivity.drawBehindSystemBars(alwaysDark: Boolean = false) {
    if (Build.VERSION.SDK_INT >= 35) return
    val style = if (alwaysDark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)
    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    // No pale strip of the system's own over the three-button bar; the screen's icon colour keeps it readable.
    if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
    // Below Android 11 the keyboard's height reaches a see-through window only with this.
    @Suppress("DEPRECATION")
    window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
}
