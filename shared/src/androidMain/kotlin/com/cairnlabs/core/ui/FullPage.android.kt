package com.cairnlabs.core.ui

import android.graphics.Color
import android.os.Build
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

@Composable
internal actual fun FullPageWindow(onBack: () -> Unit, darkIcons: Boolean, content: @Composable () -> Unit) {
    // FLAG_SECURE follows the activity's window: that is the default, and nothing here changes it (rule 4).
    Dialog(
        onDismissRequest = onBack,
        properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            if (window == null) return@SideEffect
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            // The page moves by itself, and a lock takes it at once: no dimming and no window animation.
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.setWindowAnimations(0)
            // P36.16: this window has bars of its own, so it lets the page show behind them as the app's main window
            // does (SystemBars.kt). Android 15 and later already do.
            if (Build.VERSION.SDK_INT < 35) {
                @Suppress("DEPRECATION")
                run {
                    window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
                    window.statusBarColor = Color.TRANSPARENT
                    window.navigationBarColor = Color.TRANSPARENT
                }
            }
            // No pale strip of the system's own over the three-button bar, which Android 15 and later draw too.
            if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
            val bars = WindowCompat.getInsetsController(window, window.decorView)
            bars.isAppearanceLightStatusBars = darkIcons
            bars.isAppearanceLightNavigationBars = darkIcons
        }
        content()
    }
}
