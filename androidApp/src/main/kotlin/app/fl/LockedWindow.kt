package app.fl

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import com.cairnlabs.core.session.OutsideTheVault

/**
 * What every "Capture while locked" window shares (P17.2 [Capture]; P23.3 [ScanCapture]; P23.4 [RecordCapture]):
 *
 * - `FLAG_SECURE` before any content (rule 4); shown over the phone's lock screen; the manifest keeps it out of
 *   recents, in a task of its own, never exported.
 * - **It never uses the session or the lock manager's vault.** It locks any vault still open behind it as it opens
 *   (review M4: no grace keeps it open, so Back can never land in it), and the lock does not count it as the app
 *   being on screen ([OutsideTheVault]).
 * - **Gated** by the one switch, "Capture while locked"; refused, [refused] decides where the shortcut leads. Pro
 *   ended does not refuse (P24.5, plan F6 q. C): the window opens asking for Pro ([proEnded]) and takes nothing;
 *   Open the app ([openAppForPro]) leads to the unlock and the Pro sheet.
 * - **The session ends on leaving** (Back, Close, Home, recents, another app, the screen turning off): [endSession]
 *   wipes what it holds, and the window finishes. No grace is involved: no vault is open. Only a window that sent the
 *   owner somewhere on purpose (the locked scanner's share sheet) may wait, at most [LEAVE_GRACE_MS], when
 *   [waitsOnLeave] says so; the screen turning off ends it at once whatever.
 */
abstract class LockedWindow : ComponentActivity(), OutsideTheVault {

    protected val app: App get() = application as App
    protected val main = Handler(Looper.getMainLooper())

    /** The session is over (or never began): every byte it held is wiped. */
    protected var ended = false
        private set

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) endAndFinish()
        }
    }
    private var screenWatched = false
    private val leaveTimeout = Runnable { endAndFinish() }

    final override fun onCreate(savedInstanceState: Bundle?) {
        // Rule 4: before any content exists, as in Main.
        // P13.1: only the debug screenshot build leaves this off.
        if (!com.cairnlabs.core.ScreenCapturePolicy.allowed) window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        showOverLockScreen()
        super.onCreate(savedInstanceState)
        drawBehindSystemBars(alwaysDark = true)
        val switchOn = com.cairnlabs.core.protection.AndroidCameraWhileLocked(this).isOn()
        if (switchOn) {
            // Review M4: a vault left open behind (a grace) is locked first, so Back from here can never land in it.
            app.lock.lockNow()
        }
        if (!switchOn) {
            ended = true
            refused()
            finish()
            return
        }
        // P24.5: Pro ended no longer refuses the window: it opens asking for Pro (NEEDS_PRO) and takes nothing. Read
        // from the local `pro` file and the clocks only; Google Play is never reached from here (rule 3).
        proEnded = com.cairnlabs.core.pro.AndroidPro.hasEnded(this)
        watchScreen()
        open()
    }

    /** P24.5: Pro has ended; [open] shows the NEEDS_PRO state and opens no camera or microphone. */
    protected var proEnded = false
        private set

    /** The switch is off: the session never starts and the window finishes after this. By default it leads nowhere (a shortcut left pinned, P17.2 E1). */
    protected open fun refused() {}

    /**
     * P24.5: Open the app on NEEDS_PRO: the unlock screen, and the Pro sheet for "Capture while locked" after the
     * unlock. The session ends first.
     */
    protected fun openAppForPro() {
        startActivity(
            Intent(this, Main::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(Main.EXTRA_PRO_AFTER_UNLOCK, true),
        )
        endAndFinish()
    }

    /** Builds the window's content; the gate has passed and any open vault is locked. */
    protected abstract fun open()

    /** Wipes everything the session holds. Called once. */
    protected abstract fun endSession()

    /** Leaving now waits (at most [LEAVE_GRACE_MS]) instead of ending the session: the window sent the owner away on purpose. */
    protected open fun waitsOnLeave(): Boolean = false

    /** Over the phone's lock screen, like the phone's own camera (plan E1). The attribute is API 27+; 26 takes the flag. */
    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
    }

    private fun watchScreen() {
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        runCatching {
            ContextCompat.registerReceiver(this, screenOff, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            screenWatched = true
        }
    }

    override fun onStart() {
        super.onStart()
        main.removeCallbacks(leaveTimeout)
    }

    /** Leaving it in any way ends the session (plan E2). Not for a rotation: configChanges keeps this Activity. */
    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations || ended) return
        if (waitsOnLeave()) {
            main.removeCallbacks(leaveTimeout)
            main.postDelayed(leaveTimeout, LEAVE_GRACE_MS)
        } else {
            endAndFinish()
        }
    }

    override fun onDestroy() {
        main.removeCallbacks(leaveTimeout)
        end()
        if (screenWatched) runCatching { unregisterReceiver(screenOff) }
        screenWatched = false
        super.onDestroy()
    }

    private fun end() {
        if (ended) return
        ended = true
        endSession()
    }

    protected fun endAndFinish() {
        end()
        if (!isFinishing) finish()
    }

    companion object {
        /** Rule 5's share-sheet limit, kept here too: the longest a window waits for the owner to come back. */
        const val LEAVE_GRACE_MS = 60_000L
    }
}
