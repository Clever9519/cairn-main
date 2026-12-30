package com.cairnlabs.core.session

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.cairnlabs.core.engine.v2.UnlockedVaultV2

/**
 * Drives a [LockManager] from Android (P4.5): activity start and stop say
 * when the app enters and leaves the foreground, and a main-thread [Handler]
 * fires the manager's next deadline. No `lifecycle-process` library: with one
 * activity, counting started activities is enough, and a configuration change
 * (which this app declares it handles itself) is never taken for leaving.
 *
 * Register it with `Application.registerActivityLifecycleCallbacks`, and call
 * [used] with what the owner does in each window of the app (never from
 * `Activity.onUserInteraction`, see `Main`). **Main thread only.**
 * Anything that changes a deadline goes through here, not straight to the
 * manager, so the timer is moved with it.
 */
class AndroidLockDriver(
    val manager: LockManager,
    private val handler: Handler = Handler(Looper.getMainLooper()),
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : Application.ActivityLifecycleCallbacks {

    private val count = ForegroundCount()
    private val tick = Runnable {
        manager.onDeadline()
        reschedule()
    }

    fun unlocked(vault: UnlockedVaultV2) {
        // P12.3c 1.8: a vault that locked itself after a failed save is locked the usual way too, on the main thread.
        vault.onLockedAfterFailedSave = {
            handler.post {
                manager.lockIfCurrent(vault)
                reschedule()
            }
        }
        manager.unlocked(vault)
        reschedule()
    }

    fun lockNow() {
        manager.lockNow()
        reschedule()
    }

    /** P15.3: a long press on a Lock button; the same lock as [lockNow]. */
    fun lockdownNow() {
        manager.lockdownNow()
        reschedule()
    }

    /** P15.6: the phone turned face down or shaken; the same lock as [lockNow], with another reason. */
    fun panicNow() {
        manager.panicNow()
        reschedule()
    }

    /** From Settings (P5.4). Takes effect at once: the deadline moves with it. */
    fun setIdleTimeout(ms: Long) {
        manager.idleTimeoutMs = ms
        reschedule()
    }

    /** [sealsFirst]: see [LockManager.beginGrace] (P11.2 option A, the recording-finish grace only). */
    fun beginGrace(kind: GraceKind, sealsFirst: Boolean = false): GraceToken {
        val token = manager.beginGrace(kind, sealsFirst)
        reschedule()
        return object : GraceToken {
            override fun release() {
                token.release()
                reschedule()
            }
        }
    }

    fun holdIdle(): IdleHold {
        val hold = manager.holdIdle()
        reschedule()
        return object : IdleHold {
            override fun release() {
                hold.release()
                reschedule()
            }
        }
    }

    /**
     * The screen turned off or the phone was locked (P8.7): ends the
     * phone-camera video's grace, the one with no time limit, by locking. With
     * any other grace, or none, it changes nothing.
     */
    fun screenOff() {
        manager.onScreenOff()
        reschedule()
    }

    private var screenWatched = false

    /**
     * Listens for the screen turning off, for the life of the process (P8.7).
     * The receiver is registered at runtime and not exported; only the system
     * can send `ACTION_SCREEN_OFF`, and it needs no permission. A frozen app
     * may never hear it: the lock manager's sleep check on return is the
     * backstop ([LockManager.onForeground]).
     */
    fun watchScreen(context: Context) {
        if (screenWatched) return
        screenWatched = true
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_SCREEN_OFF) screenOff()
            }
        }
        val app = context.applicationContext
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= 33) {
            app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            // Before Android 13 a runtime receiver has no such flag. It hears only what
            // matches its filter, and no app can send this protected system broadcast.
            app.registerReceiver(receiver, filter)
        }
    }

    /**
     * Every touch. The timer is not moved here: when it fires early, the
     * manager sees the recent touch, does not lock, and names a later deadline.
     */
    fun userInteraction() = manager.onUserInteraction()

    /** What the owner did, in any window of the app. The timer is not moved here either. */
    fun used(use: OwnerUse) = when (use) {
        OwnerUse.TOUCH -> manager.onUserInteraction()
        OwnerUse.ACTIVE -> manager.onUserActive()
    }

    /** `Activity.onUserLeaveHint`: the owner goes out of the app ([LockManager.openedAgain]). A call that covers it is not told so. */
    fun ownerLeaves() = manager.onOwnerLeaves()

    /** An intent of another app, or of one of the app's own shortcuts, brought the vault to the front ([LockManager.openedAgain]). */
    fun openedFromOutside() = manager.onOpenedFromOutside()

    /** The app's first activity started: it is in the foreground. */
    fun appStarted() {
        if (count.started(outsideTheVault = false)) manager.onForeground()
        reschedule()
    }

    /** An activity stopped; when none is left, the app has gone to the background. */
    fun appStopped(changingConfigurations: Boolean) {
        if (count.stopped(outsideTheVault = false, changingConfigurations)) manager.onBackground()
        reschedule()
    }

    private fun reschedule() {
        handler.removeCallbacks(tick)
        val deadline = manager.nextDeadlineMs() ?: return
        handler.postDelayed(tick, (deadline - clock()).coerceAtLeast(0))
    }

    /**
     * P17.2: an activity of the app that is not the vault ([OutsideTheVault], the locked camera) is not counted ([ForegroundCount]).
     * With only it on screen the app is in the background, so the vault behind it locks as on leaving the app.
     */
    override fun onActivityStarted(activity: Activity) {
        if (count.started(uncounted(activity))) manager.onForeground()
        reschedule()
    }

    override fun onActivityStopped(activity: Activity) {
        if (count.stopped(uncounted(activity), activity.isChangingConfigurations)) manager.onBackground()
        reschedule()
    }

    /** P11.1c: nor are Play Billing's proxy activities ([PLAY_PROXY_ACTIVITIES]), which cannot carry the marker. */
    private fun uncounted(activity: Activity): Boolean =
        activity is OutsideTheVault || activity.javaClass.name in PLAY_PROXY_ACTIVITIES

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityResumed(activity: Activity) {
        if (!uncounted(activity)) manager.onResumed()
    }

    override fun onActivityPaused(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}

/**
 * An activity of the app that shows nothing of the vault and holds no key (P17.2: the locked camera,
 * `app.fl.Capture`). [AndroidLockDriver] does not count it as the app being on screen.
 */
interface OutsideTheVault
