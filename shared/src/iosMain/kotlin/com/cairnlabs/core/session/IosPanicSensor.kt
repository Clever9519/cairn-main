package com.cairnlabs.core.session

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreMotion.CMMotionManager
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState

/**
 * P33.13: "Lock by Shaking" (P15.6) on iPhone: Core Motion's accelerometer into the shared [PanicDetector]. It listens
 * only while the vault is open and the switch is on ([update]); a reading is tested and dropped, and needs no
 * permission. Core Motion reports g with the axes the other way round from Android's sensor, so each is turned and
 * scaled. No proximity: lying face down is told by stillness, as on an Android phone without that sensor. Main thread.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosPanicSensor(
    private val onPanic: (PanicSignal) -> Unit,
    /** False while a shake must not count (the camera or a sound recording is running); face down still locks. */
    private val shakeAllowed: () -> Boolean,
    private val detector: PanicDetector = PanicDetector(),
) {
    private val motion = CMMotionManager()
    private var listening = false

    fun update(run: Boolean) {
        if (run) start() else stop()
    }

    private fun start() {
        if (listening || !motion.accelerometerAvailable) return
        detector.reset()
        listening = true
        motion.accelerometerUpdateInterval = EVERY_S
        motion.startAccelerometerUpdatesToQueue(NSOperationQueue.mainQueue) { data, _ ->
            if (listening && data != null) {
                // Behind another app (a share still open) the phone is in use elsewhere: nothing counts.
                if (UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateBackground) {
                    detector.reset()
                } else {
                    detector.shakeEnabled = shakeAllowed()
                    val atMs = (data.timestamp * 1000.0).toLong()
                    val signal = data.acceleration.useContents {
                        detector.onSample(atMs, (-x * G).toFloat(), (-y * G).toFloat(), (-z * G).toFloat())
                    }
                    if (signal != null) {
                        stop()
                        onPanic(signal)
                    }
                }
            }
        }
    }

    private fun stop() {
        if (!listening) return
        listening = false
        motion.stopAccelerometerUpdates()
        detector.reset()
    }

    private companion object {
        const val EVERY_S = 0.02
        const val G = 9.80665
    }
}
