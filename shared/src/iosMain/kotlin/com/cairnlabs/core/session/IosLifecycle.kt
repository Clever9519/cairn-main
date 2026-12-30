package com.cairnlabs.core.session

import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationProtectedDataWillBecomeUnavailable
import platform.UIKit.UIApplicationUserDidTakeScreenshotNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIApplicationWillResignActiveNotification
import platform.UIKit.UIBackgroundTaskInvalid
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSObjectProtocol
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time

/** [LockTimer] on the main queue. Its clock stops while the phone sleeps; [LockManager.onForeground] covers that. */
internal class MainTimer : LockTimer {
    private var current = 0

    override fun set(delayMs: Long, fire: () -> Unit) {
        val mine = ++current
        val at = dispatch_time(DISPATCH_TIME_NOW, delayMs * NANOS_PER_MS)
        dispatch_after(at, dispatch_get_main_queue()) { if (mine == current) fire() }
    }

    override fun cancel() {
        current++
    }

    private companion object {
        const val NANOS_PER_MS = 1_000_000L
    }
}

/** [BackgroundTime] from `UIApplication`. The task's name says nothing about the app. */
internal class AppBackgroundTime : BackgroundTime {
    override fun ask(ranOut: () -> Unit): (() -> Unit)? {
        val app = UIApplication.sharedApplication
        val id = app.beginBackgroundTaskWithName("finish") { ranOut() }
        if (id == UIBackgroundTaskInvalid) return null
        var ended = false
        return {
            if (!ended) {
                ended = true
                app.endBackgroundTask(id)
            }
        }
    }
}

/**
 * Tells an [IosLockDriver] what the app is doing, for the life of the process. With no queue, each notification runs at
 * once, before the system call that sent it goes on: the cover must be up before iOS takes its picture of the app.
 *
 * Also passes iOS's word that the owner took a screenshot to [onScreenshot] ([ScreenshotNotice.onScreenshot]), and
 * reads the capture state again ([readCapture]) on the way back and before the app is active, since a recording can
 * start or stop while the app is suspended and its notification be missed: the cover must not come down on a recorded
 * screen, nor stay up on one that is no longer recorded.
 */
internal class IosLifecycle(
    private val driver: IosLockDriver,
    private val onScreenshot: () -> Unit = {},
    private val readCapture: () -> Unit = {},
    /** Build 23: before the unlock screen can take a PIN (share-in, parked until App Groups). */
    private val onForeground: () -> Unit = {},
) {
    private val observers = mutableListOf<NSObjectProtocol>()

    fun start() {
        if (observers.isNotEmpty()) return
        on(UIApplicationWillResignActiveNotification) { driver.resigned() }
        on(UIApplicationDidEnterBackgroundNotification) { driver.background() }
        on(UIApplicationWillEnterForegroundNotification) {
            onForeground()
            readCapture()
            driver.foreground()
        }
        on(UIApplicationDidBecomeActiveNotification) {
            readCapture() // before the cover can come down
            driver.active()
        }
        on(UIApplicationProtectedDataWillBecomeUnavailable) { driver.phoneLocking() }
        on(UIApplicationUserDidTakeScreenshotNotification) { onScreenshot() }
    }

    private fun on(name: String?, block: () -> Unit) {
        observers += NSNotificationCenter.defaultCenter.addObserverForName(name, null, null) { block() }
    }
}
