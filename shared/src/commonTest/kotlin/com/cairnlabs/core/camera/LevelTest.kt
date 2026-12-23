package com.cairnlabs.core.camera

import com.cairnlabs.core.crypto.VaultCrypto
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P8.14: the level hint, from gravity readings. */
class LevelTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val g = 9.81f

    /** Gravity for a phone held upright and turned clockwise (seen from the front) by [clockwise]°, tipped back by [back]°. */
    private fun gravity(clockwise: Float, back: Float = 0f): Triple<Float, Float, Float> {
        val r = clockwise * PI.toFloat() / 180
        val p = back * PI.toFloat() / 180
        val upright = g * cos(p)
        return Triple(-upright * sin(r), upright * cos(r), g * sin(p))
    }

    private fun Level.feed(t: Triple<Float, Float, Float>, times: Int = 1) = repeat(times) { update(t.first, t.second, t.third) }

    @Test
    fun uprightIsLevel() {
        val l = Level()
        l.feed(gravity(0f))
        assertEquals(0, l.shownDegrees)
        assertTrue(l.level)
        assertTrue(l.shown)
    }

    @Test
    fun aClockwiseTurnReadsNegativeSoTheLineTurnsBackWithTheHorizon() {
        val l = Level()
        l.feed(gravity(5f), 30)
        assertEquals(-5, l.shownDegrees)
        val a = Level()
        a.feed(gravity(-3f), 30)
        assertEquals(3, a.shownDegrees)
    }

    @Test
    fun sidewaysAndUpsideDownCountAsStraightToo() {
        for (base in listOf(90f, 180f, -90f)) {
            val l = Level()
            l.feed(gravity(base + 2f), 30)
            assertEquals(-2, l.shownDegrees, "held at $base")
        }
    }

    @Test
    fun itAppearsOnlyNearLevelAndGoesWhenTippedTowardsFlat() {
        val l = Level()
        l.feed(gravity(20f), 30)
        assertFalse(l.shown, "20° off: not yet")
        l.feed(gravity(6f), 30)
        assertTrue(l.shown, "within 8°")
        l.feed(gravity(30f), 30)
        assertTrue(l.shown, "once shown it stays while upright")
        l.feed(gravity(0f, back = 60f), 30)
        assertFalse(l.shown, "tipped towards flat")
        l.feed(gravity(0f, back = 35f), 30)
        assertFalse(l.shown, "35° back: more than 25° to come back")
        l.feed(gravity(0f, back = 10f), 30)
        assertTrue(l.shown)
    }

    @Test
    fun readingsAreSmoothed() {
        val l = Level()
        l.feed(gravity(0f))
        l.feed(gravity(10f))
        assertTrue(l.roll > -10f && l.roll < 0f, "one jolt moves it part of the way: ${l.roll}")
    }

    // --- the model

    private val stops = mutableListOf<Int>()
    private var reading: ((Float, Float, Float) -> Unit)? = null

    private fun model(level: Boolean): Pair<CameraModel, CameraEvents> {
        var events: CameraEvents? = null
        val m = CameraModel(
            permission = object : CameraPermission {
                override fun granted() = true
                override fun request(onResult: (Boolean) -> Unit) = onResult(true)
                override fun openSettings() {}
            },
            hasLens = { true },
            newEngine = { _, e ->
                events = e
                object : CameraEngine {
                    override fun takePhoto(onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) {}
                    override fun setFlash(mode: FlashMode) {}
                    override fun focusAt(x: Float, y: Float) {}
                    override fun release() {}
                }
            },
            choices = CameraChoices(level = level),
            gravity = { onReading ->
                reading = onReading
                ({ stops += 1; reading = null })
            },
        )
        m.start()
        events!!.onOpened()
        return m to events!!
    }

    @Test
    fun theSensorRunsOnlyWhileTheHintCanShow() {
        val (m, _) = model(level = false)
        assertEquals(null, reading, "off: no sensor")
        m.setLevelOn(true)
        val r = reading!!
        val (x, y, z) = gravity(-4f)
        repeat(30) { r(x, y, z) }
        assertTrue(m.levelShown)
        assertEquals(4, m.levelDegrees)
        m.selectMode(CaptureMode.VIDEO)
        assertEquals(1, stops.size, "Video: stopped")
        assertFalse(m.levelShown)
        m.selectMode(CaptureMode.PHOTO)
        assertTrue(reading != null)
        m.release()
        assertEquals(2, stops.size, "released: stopped")
    }

    @Test
    fun aLevelChoiceOpensWithTheSensorOnceThePreviewIsUp() {
        model(level = true)
        assertTrue(reading != null)
    }
}
