package com.cairnlabs.core.session

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper

/**
 * Feeds the accelerometer, and the proximity sensor where the phone has one, to a [PanicDetector]
 * (P15.6). No permission is needed for either, and nothing leaves the phone: a sample is read, tested
 * and dropped.
 *
 * It listens **only while told to** ([update]): the host says so when the vault is unlocked, the app
 * is on screen and "Lock when turned face down or shaken" is on, and says no on a lock, on leaving
 * the app and on switching the setting off. Both sensors are registered and unregistered together.
 * Each registration starts the detector from nothing. The samples arrive on the main thread
 * (accelerometer at `SENSOR_DELAY_GAME`, about every 20 ms), where [onPanic] runs: a shake locks with
 * no waiting, and a face-down signal gives a sound recording a quick save first (see
 * [PanicResponder]). After the signal it stops itself.
 *
 * **Proximity** (review I1): "face down" must mean laid on something. Where the phone has a proximity
 * sensor, the detector locks on face down only while it reads near; where it has none (or it cannot be
 * registered), the detector asks for stillness instead. A phone with no accelerometer does nothing.
 * **Main thread only.**
 */
class AndroidPanicSensor(
    context: Context,
    private val onPanic: (PanicSignal) -> Unit,
    /** Asked on every sample: false while a shake must not count (the vault camera or a sound recording is running). */
    private val shakeAllowed: () -> Boolean = { true },
    private val detector: PanicDetector = PanicDetector(),
) : SensorEventListener {

    private val sensors = context.applicationContext.getSystemService(SensorManager::class.java)
    private val accelerometer: Sensor? = runCatching { sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) }.getOrNull()
    private val proximity: Sensor? = runCatching { sensors?.getDefaultSensor(Sensor.TYPE_PROXIMITY) }.getOrNull()
    private val main = Handler(Looper.getMainLooper())
    private var listening = false

    /** A reading below this is "near": the sensor's range, but at most 5 cm (many phones report only 0 and the range). */
    private val nearBelow: Float = proximity?.let { minOf(it.maximumRange, MAX_NEAR_CM) } ?: 0f

    init {
        // A 2 g accelerometer cannot show a 12 m/s² excess on one axis (review m3).
        accelerometer?.let { detector.shakeExcess = PanicDetector.shakeExcessFor(it.maximumRange) }
    }

    /** Registers or unregisters to match [run]. */
    fun update(run: Boolean) {
        if (run) start() else stop()
    }

    private fun start() {
        if (listening) return
        val accel = accelerometer ?: return
        detector.reset()
        val registered = runCatching { sensors?.registerListener(this, accel, SensorManager.SENSOR_DELAY_GAME, main) == true }.getOrDefault(false)
        if (!registered) return
        listening = true
        // Proximity is on-change: the system sends the current reading on registration. If it cannot be
        // registered, face down falls back to stillness.
        detector.hasProximity = proximity != null &&
            runCatching { sensors?.registerListener(this, proximity, SensorManager.SENSOR_DELAY_NORMAL, main) == true }.getOrDefault(false)
    }

    private fun stop() {
        if (!listening) return
        listening = false
        runCatching { sensors?.unregisterListener(this) } // both sensors: this is the listener of each
        detector.reset()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!listening || event.values.isEmpty()) return
        if (event.sensor.type == Sensor.TYPE_PROXIMITY) {
            detector.onProximity(event.values[0] < nearBelow)
            return
        }
        if (event.values.size < 3) return
        // A shake is likely while the vault camera or a sound records; face down still locks (plan P15.6).
        detector.shakeEnabled = shakeAllowed()
        // The event's own array is reused by the system: read it now.
        val signal = detector.onSample(event.timestamp / NANOS_PER_MS, event.values[0], event.values[1], event.values[2]) ?: return
        stop()
        onPanic(signal)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private companion object {
        const val NANOS_PER_MS = 1_000_000L
        const val MAX_NEAR_CM = 5f
    }
}
