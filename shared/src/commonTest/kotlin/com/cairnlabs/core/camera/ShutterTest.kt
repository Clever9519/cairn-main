package com.cairnlabs.core.camera

import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.ObjectId
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P7.2: the shutter, saving in order, flash and focus, and what a release does to a photo in flight. */
class ShutterTest {

    @BeforeTest
    fun setUp() = com.cairnlabs.core.crypto.VaultCrypto.initialize()

    private class Engine(val events: CameraEvents) : CameraEngine {
        val shots = ArrayDeque<Pair<(ByteArray) -> Unit, () -> Unit>>()
        var flashMode: FlashMode? = null
        val focus = mutableListOf<Pair<Float, Float>>()
        var released = false
        override fun takePhoto(onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) { shots.addLast(onJpeg to onFailed) }
        override fun setFlash(mode: FlashMode) { flashMode = mode }
        override fun focusAt(x: Float, y: Float) { focus += x to y }
        override fun release() { released = true }
    }

    private val engines = mutableListOf<Engine>()
    private val saves = ArrayDeque<Pair<ByteArray, (CameraSaved?) -> Unit>>()
    private var sounds = 0

    private fun item(n: Int) = ItemV2(
        id = ObjectId.random { Random(n).nextBytes(it) }, thumbId = ObjectId.of(ByteArray(16) { 0x7f }), mediaType = ItemV2.MEDIA_PHOTO,
        mimeType = "image/jpeg", plaintextSize = 10, createdAt = 1, addedAt = 1, width = 4, height = 3,
        durationMs = 0, albumIds = emptyList(), modifiedOnImport = false,
    )

    private fun model(): CameraModel {
        val m = CameraModel(
            permission = object : CameraPermission {
                override fun granted() = true
                override fun request(onResult: (Boolean) -> Unit) = onResult(true)
                override fun openSettings() {}
            },
            hasLens = { true },
            newEngine = { _, events -> Engine(events).also { engines += it } },
            save = { jpeg, done -> saves.addLast(jpeg to done) },
            shutterSound = { sounds++ },
            choices = CameraChoices(cameraSounds = true),
        )
        m.start()
        engines.last().events.onOpened()
        engines.last().events.onFlashAvailable(true)
        return m
    }

    private fun Engine.deliver(bytes: ByteArray = byteArrayOf(1, 2, 3)) = shots.removeFirst().first(bytes)

    @Test
    fun theShutterTakesOnePhotoAtATimeAndHandsItToTheSaver() {
        val m = model()
        val e = engines.last()
        assertTrue(m.canShoot)
        m.shutter()
        assertTrue(m.taking)
        assertFalse(m.canShoot, "the shutter waits for the camera")
        m.shutter()
        assertEquals(1, e.shots.size, "a second press while taking does nothing")
        assertEquals(1, sounds)
        assertEquals(1, m.shots)
        e.deliver()
        assertFalse(m.taking)
        assertEquals(1, m.saving)
        assertEquals(1, saves.size)
    }

    /** P17.2: the locked camera's saves land in the inbox; they count, and nothing of the vault is named. */
    @Test
    fun aSaveIntoTheLockedInboxCountsWithoutAVaultItem() {
        val m = model()
        val e = engines.last()
        m.shutter()
        e.deliver()
        saves.removeFirst().second(CameraSaved.InInbox)
        assertEquals(1, m.savedToInbox)
        assertNull(m.lastSaved, "the corner of the locked camera reads its own session, never a vault item")
        assertEquals(0, m.failed)
        assertEquals(0, m.saving)
    }

    @Test
    fun quickShotsWaitToBeSavedAndTheLastSavedShowsInTheCorner() {
        val m = model()
        val e = engines.last()
        repeat(3) {
            m.shutter()
            e.deliver()
        }
        assertEquals(3, m.saving)
        val (_, first) = saves.removeFirst()
        first(CameraSaved.InVault(item(1)))
        assertEquals(2, m.saving)
        assertEquals(item(1).id, m.lastSaved!!.id)
        saves.removeFirst().second(null) // lost, e.g. the vault locked
        assertEquals(1, m.failed)
        saves.removeFirst().second(CameraSaved.InVault(item(3)))
        assertEquals(0, m.saving)
        assertEquals(item(3).id, m.lastSaved!!.id)
    }

    @Test
    fun aPhotoTheCameraCouldNotTakeIsCounted() {
        val m = model()
        m.shutter()
        engines.last().shots.removeFirst().second()
        assertFalse(m.taking)
        assertEquals(1, m.failed)
        assertTrue(m.canShoot)
    }

    @Test
    fun aPhotoDeliveredAfterReleaseIsWipedNotSaved() {
        val m = model()
        val e = engines.last()
        m.shutter()
        m.release()
        val jpeg = byteArrayOf(9, 9, 9)
        e.deliver(jpeg)
        assertTrue(saves.isEmpty())
        assertTrue(jpeg.all { it == 0.toByte() }, "wiped")
    }

    @Test
    fun aLensSwitchWhileTakingIsRefused() {
        val m = model()
        m.shutter()
        m.switchLens()
        assertTrue(m.taking)
        assertEquals(1, engines.size, "no new camera while a photo is being taken")
        assertEquals(Lens.BACK, m.lens)
    }

    @Test
    fun aPhotoFromACameraThatFailedMeanwhileIsWipedNotSaved() {
        val m = model()
        val e = engines.last()
        m.shutter()
        e.events.onError()
        val jpeg = byteArrayOf(5, 5, 5)
        e.deliver(jpeg)
        assertTrue(saves.isEmpty())
        assertTrue(jpeg.all { it == 0.toByte() })
        assertEquals(CameraStatus.ERROR, m.status)
    }

    @Test
    fun flashCyclesOffAutoOnAndIsGivenToTheEngine() {
        val m = model()
        val e = engines.last()
        assertEquals(FlashMode.OFF, e.flashMode)
        m.cycleFlash()
        assertEquals(FlashMode.AUTO, m.flash)
        assertEquals(FlashMode.AUTO, e.flashMode)
        m.cycleFlash()
        m.cycleFlash()
        assertEquals(FlashMode.OFF, m.flash)
        m.switchLens()
        assertEquals(FlashMode.OFF, engines.last().flashMode, "the new lens gets the current mode")
        assertFalse(m.flashAvailable, "unknown until the new lens says")
        m.cycleFlash()
        assertEquals(FlashMode.OFF, m.flash, "no flash, no change")
    }

    // ---- P8.8: Close and Back wait for a photo being taken -------------------------

    private val waits = mutableListOf<Pair<Long, () -> Unit>>()
    private var waitsCancelled = 0

    /** A model whose clock is held by the test, so the close wait does not run out by itself. */
    private fun waitingModel(): CameraModel {
        val m = CameraModel(
            permission = object : CameraPermission {
                override fun granted() = true
                override fun request(onResult: (Boolean) -> Unit) = onResult(true)
                override fun openSettings() {}
            },
            hasLens = { true },
            newEngine = { _, events -> Engine(events).also { engines += it } },
            save = { jpeg, done -> saves.addLast(jpeg to done) },
            schedule = { delay, block ->
                waits += delay to block
                ({ waitsCancelled++ })
            },
        )
        m.start()
        engines.last().events.onOpened()
        return m
    }

    @Test
    fun closingWhileAPhotoIsBeingTakenWaitsForItAndSavesIt() {
        val m = waitingModel()
        val e = engines.last()
        var closed = 0
        m.shutter()
        m.close { closed++; m.release() }
        assertEquals(0, closed, "the screen stays until the photo arrives")
        assertFalse(e.released, "and so does the camera")
        m.close { error("a second close while waiting changes nothing") }

        e.deliver(byteArrayOf(4, 5, 6))
        assertEquals(1, saves.size, "the photo went to the saver, not the bin")
        assertEquals(listOf<Byte>(4, 5, 6), saves.single().first.toList())
        assertEquals(1, closed, "then the screen ends")
        assertTrue(e.released)
        assertEquals(1, waitsCancelled, "and the wait's timer is stopped")
    }

    @Test
    fun closingWithNothingInFlightClosesAtOnce() {
        val m = waitingModel()
        var closed = 0
        m.close { closed++ }
        assertEquals(1, closed)
        assertTrue(waits.isEmpty(), "no wait is started")
    }

    @Test
    fun aPhotoThatFailsOrNeverArrivesStillLetsTheCameraClose() {
        val m = waitingModel()
        var closed = 0
        m.shutter()
        m.close { closed++ }
        engines.last().shots.removeFirst().second() // the camera could not take it
        assertEquals(1, closed, "a failed shot ends the wait")

        val second = waitingModel()
        var secondClosed = 0
        second.shutter()
        second.close { secondClosed++ }
        val (delay, runOut) = waits.last()
        assertEquals(CameraModel.CLOSE_WAIT_MS, delay)
        runOut() // nothing came back from the camera in time
        assertEquals(1, secondClosed, "the wait is bounded")
        runOut()
        assertEquals(1, secondClosed, "and ends the screen only once")
    }

    @Test
    fun aLockWhileWaitingToCloseStillLosesThePhoto() {
        // Rule 5: a lock or leaving the app releases the camera at once, whatever was asked before.
        val m = waitingModel()
        val e = engines.last()
        m.shutter()
        m.close { error("the screen was already ended by the lock") }
        m.release()
        val jpeg = byteArrayOf(9, 9, 9)
        e.deliver(jpeg)
        assertTrue(saves.isEmpty())
        assertTrue(jpeg.all { it == 0.toByte() }, "wiped, not saved")
    }

    @Test
    fun closingDuringTheSelfTimerStopsItAndClosesAtOnce() {
        val m = waitingModel()
        m.cycleTimer()
        m.shutter()
        assertEquals(3, m.countdown)
        var closed = 0
        m.close { closed++ }
        assertEquals(1, closed)
        assertNull(m.countdown)
        assertTrue(engines.last().shots.isEmpty(), "no photo is taken after Close")
    }

    @Test
    fun focusIsKeptInsideThePreview() {
        val m = model()
        m.focusAt(0.25f, 1.7f)
        assertEquals(0.25f to 1f, engines.last().focus.single())
    }

    @Test
    fun nothingCanBeTakenBeforeThePreviewIsUp() {
        val m = CameraModel(
            permission = object : CameraPermission {
                override fun granted() = true
                override fun request(onResult: (Boolean) -> Unit) = onResult(true)
                override fun openSettings() {}
            },
            hasLens = { true },
            newEngine = { _, events -> Engine(events).also { engines += it } },
        )
        m.start()
        m.shutter()
        assertTrue(engines.last().shots.isEmpty())
        assertNull(m.lastSaved)
    }
}
