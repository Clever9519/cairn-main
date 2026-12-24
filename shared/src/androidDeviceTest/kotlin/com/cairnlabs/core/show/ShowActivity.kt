package com.cairnlabs.core.show

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.cairnlabs.core.AndroidAppHost
import com.cairnlabs.core.AppHost
import com.cairnlabs.core.BackEdge
import com.cairnlabs.core.VaultApp
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.session.AndroidLockDriver

/** What the running [ScreenShowDeviceTest] hands its activity. One process, one show. */
object ShowSession {
    var real: AndroidAppHost? = null
    var host: AppHost? = null
    var lock: AndroidLockDriver? = null
    var fontScale: Float? = null

    /** Set for `backup=true`: the Backup page alone, over this vault ([ShowBackup]). */
    var backupOf by mutableStateOf<UnlockedVaultV2?>(null)

    /** The screens are drawn only once the vault is handed over (or at once for a first run). */
    var ready by mutableStateOf(false)
}

/**
 * The test APK's stand-in for `app.fl.Main`: the same window setup and the same wiring of the host, without the system
 * pickers and prompts, and without FLAG_SECURE (throwaway vault only).
 */
class ShowActivity : ComponentActivity() {

    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { ShowSession.real?.onBack() }
        override fun handleOnBackStarted(backEvent: BackEventCompat) {
            ShowSession.real?.onBackStarted(
                when (backEvent.swipeEdge) {
                    BackEventCompat.EDGE_LEFT -> BackEdge.LEFT
                    BackEventCompat.EDGE_RIGHT -> BackEdge.RIGHT
                    else -> BackEdge.NONE
                },
            )
        }
        override fun handleOnBackProgressed(backEvent: BackEventCompat) { ShowSession.real?.onBackProgressed(backEvent.progress) }
        override fun handleOnBackCancelled() { ShowSession.real?.onBackCancelled() }
    }

    override fun attachBaseContext(newBase: Context) {
        val scale = ShowSession.fontScale
        super.attachBaseContext(
            if (scale == null) newBase
            else newBase.createConfigurationContext(Configuration().apply { fontScale = scale }),
        )
    }

    /** P36.13: as Main. */
    private val turning = com.cairnlabs.core.ScreenTurning(this)

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        turning.changed()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        @Suppress("DEPRECATION")
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        val real = ShowSession.real ?: return finish()
        val host = ShowSession.host ?: return finish()
        real.systemBars = { hidden ->
            val c = WindowCompat.getInsetsController(window, window.decorView)
            if (hidden) {
                c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                c.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                c.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        real.lightSystemBars = { light ->
            val c = WindowCompat.getInsetsController(window, window.decorView)
            c.isAppearanceLightStatusBars = light
            c.isAppearanceLightNavigationBars = light
        }
        real.backEnabled = { back.isEnabled = it }
        real.lifecycleOwner = this
        real.keepUpright = { turning.keepUpright = it }
        turning.apply()
        onBackPressedDispatcher.addCallback(this, back)
        back.isEnabled = real.handlesBack
        setContent {
            val alone = ShowSession.backupOf
            val scan = ShowScan.model
            if (ShowLocked.on) ShowLocked.Page(host, this) else if (alone != null) ShowBackup.Page(host, alone, this) else if (ShowSession.ready) {
                if (scan != null) ShowScan.Page(host, scan) else VaultApp(host)
            }
        }
    }

    /** Only for [ShowBackup] and [ShowLocked]: Page down is the next state, End finishes the first backup. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (ShowLocked.on && event.keyCode in listOf(KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_PAGE_UP)) {
            if (event.action == KeyEvent.ACTION_DOWN) ShowLocked.move(if (event.keyCode == KeyEvent.KEYCODE_PAGE_DOWN) 1 else -1)
            return true
        }
        if (ShowSession.backupOf == null || event.keyCode !in listOf(KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MOVE_END)) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) if (event.keyCode == KeyEvent.KEYCODE_PAGE_DOWN) ShowBackup.at++ else ShowBackup.finish()
        return true
    }

    /** As Main: a touch restarts the idle lock. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) ShowSession.lock?.userInteraction()
        return super.dispatchTouchEvent(ev)
    }
}
