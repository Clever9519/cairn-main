package com.cairnlabs.core.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.MediaActionSound
import android.os.Build
import android.os.Handler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

/**
 * The shutter's sounds (P7.2 decision 3, P8.10), for the vault's camera and the locked camera (P17.2) alike.
 * Main thread.
 */
class ShutterSounds(context: Context) {
    private val appContext = context.applicationContext

    private val shutter by lazy { MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) } }

    /** P7.2 decision 3: unless the phone is on silent or vibrate, and always where the law requires it. */
    private val softClick by lazy { SoftClick() }

    private val required: Boolean get() = Build.VERSION.SDK_INT >= 33 && MediaActionSound.mustPlayShutterSound()

    /**
     * Quiet and short, from [softClick], unless the law requires the shutter sound, which stays the
     * system's. Only when the phone's ringer is on.
     */
    fun play() {
        val audio = appContext.getSystemService(AudioManager::class.java)
        when {
            required -> runCatching { shutter.play(MediaActionSound.SHUTTER_CLICK) }
            audio?.ringerMode == AudioManager.RINGER_MODE_NORMAL -> softClick.play()
        }
    }

    /** With camera sounds off (P8.10): only where the law requires it. */
    fun playRequired() {
        if (required) runCatching { shutter.play(MediaActionSound.SHUTTER_CLICK) }
    }
}

/**
 * The level hint's sensor (P8.14): gravity where the phone has it, else
 * the accelerometer, at the UI rate (no permission needed). Readings
 * arrive on [handler]'s thread. Returns its stop.
 */
fun startGravity(context: Context, handler: Handler, onReading: (Float, Float, Float) -> Unit): () -> Unit {
    val sensors = context.applicationContext.getSystemService(SensorManager::class.java) ?: return {}
    val sensor = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY)
        ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        ?: return {}
    val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) = onReading(event.values[0], event.values[1], event.values[2])
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }
    sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI, handler)
    return { sensors.unregisterListener(listener) }
}

/** The camera's live preview on a secure surface (P7.1), for the vault's camera and the locked camera (P17.2). */
@Composable
fun SecureCameraPreview(model: CameraModel, modifier: Modifier) {
    val engine = model.engine as? CameraXEngine ?: return
    key(engine) {
        AndroidView(
            factory = { context -> SecurePreviewView(context, engine).also { it.attach() } },
            modifier = modifier,
            onRelease = { it.detach() },
        )
    }
}
