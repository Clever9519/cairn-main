package com.cairnlabs.core.intruder

import com.cairnlabs.core.camera.InboxSavers
import com.cairnlabs.core.camera.PhoneCameraFixtures
import com.cairnlabs.core.camera.PhotoFacts
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.unlock.FakeUnlockPlatform
import com.cairnlabs.core.unlock.UnlockFlow
import com.cairnlabs.core.unlock.UnlockKindStore
import com.cairnlabs.core.unlock.UnlockTraffic
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P17.4 fix round: the photo's seal key is fixed when it starts (I1), a dropped photo is wiped and never sealed (I1), and the
 * seal never keeps a waiting guess or the fingerprint prompt back on the vault's one worker (I2).
 */
class IntruderPhotoFixRoundTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val t0 = 1_763_700_000_000

    private fun savers() = InboxSavers(describePhoto = { PhotoFacts(byteArrayOf(1, 2, 3), 640, 480) }, temp = MemoryFileSystem(), describeVideo = { null }, now = { 5 })

    // ---- I1: the key is fixed at the start ------------------------------------------------------------

    @Test
    fun theKeyIsReadOnceAtTriggerTimeAndThePhotoIsSealedToIt() {
        val fs = MemoryFileSystem().also { AppVaults.create(it).close() }
        val writer = InboxWriterV2(fs)
        var reads = 0
        val held = mutableListOf<IntruderShot>()
        val trigger = IntruderPhotoTrigger(
            canShoot = { true },
            sealKey = { reads++; writer.currentKey() },
            shoot = { shot, _ -> held += shot },
            now = { t0 },
        )
        assertEquals(t0, trigger.begin())
        assertEquals(1, reads, "read once, when the photo starts")

        // Another area opens meanwhile (a decoy, a duress code): inbox.pub is now somebody else's key.
        fs.writeDurably("vault/inbox.pub", VaultCrypto.randomBytes(32))
        assertTrue(IntruderPhotoSealer(savers(), writer).seal(held.single(), PhoneCameraFixtures.jpegWithGps()))
        assertEquals(1, reads, "and never read again")

        // It was sealed to the key it started with: that area opens it (sealed to the other key, nobody could).
        AppVaults.open(fs).use { v ->
            val photo = v.items.single()
            assertEquals(ItemV2.SOURCE_INBOX, photo.source)
            assertEquals(t0, photo.createdAt)
        }
    }

    @Test
    fun withNoKeyThereIsNoPhoto() {
        var shot = false
        val trigger = IntruderPhotoTrigger(canShoot = { true }, sealKey = { null }, shoot = { _, _ -> shot = true }, now = { t0 })
        assertEquals(0L, trigger.begin())
        assertFalse(shot)
        assertFalse(trigger.busy)
    }

    @Test
    fun aDroppedShotLosesItsKeyStopsTheCameraAndSealsNothing() {
        val aborted = mutableListOf<String>()
        val shot = IntruderShot(t0, ByteArray(32) { 7 })
        shot.onDrop { aborted += "stop" }
        assertNotNull(shot.key())
        shot.drop()
        shot.drop()
        assertEquals(listOf("stop"), aborted, "the camera is told once")
        assertNull(shot.key())
        assertTrue(shot.isDropped)
        // A camera that registers after the drop is told at once.
        val late = mutableListOf<String>()
        shot.onDrop { late += "stop" }
        assertEquals(listOf("stop"), late)

        val fs = MemoryFileSystem().also { AppVaults.create(it).close() }
        val jpeg = PhoneCameraFixtures.jpegWithGps()
        assertFalse(IntruderPhotoSealer(savers(), InboxWriterV2(fs)).seal(shot, jpeg))
        assertTrue(jpeg.all { it == 0.toByte() })
        assertTrue(fs.list("vault/inbox").isEmpty())
    }

    @Test
    fun cancelDropsTheFlightAndFreesTheTrigger() {
        val held = mutableListOf<IntruderShot>()
        val finishes = mutableListOf<() -> Unit>()
        val trigger = IntruderPhotoTrigger(canShoot = { true }, shoot = { s, f -> held += s; finishes += f }, now = { t0 })
        trigger.cancel() // nothing in flight: nothing happens
        trigger.begin()
        trigger.cancel()
        assertTrue(held.single().isDropped)
        assertFalse(trigger.busy)
        assertTrue(trigger.begin() > 0, "the next one may start")
        finishes[0]()
        assertTrue(trigger.busy, "the dropped one's late finish does not free the newer")
    }

    // ---- I2: a waiting guess goes first -------------------------------------------------------------

    private val queue = ArrayDeque<() -> Unit>()

    private fun drainOne() = queue.removeFirst()()

    @Test
    fun aSealQueuedBeforeAGuessLetsTheGuessGoFirst() {
        val fs = MemoryFileSystem().also { AppVaults.create(it).close() }
        val platform = FakeUnlockPlatform()
        val traffic = UnlockTraffic()
        val log = mutableListOf<String>()
        var flow: UnlockFlow? = null
        flow = UnlockFlow(
            store = VaultStoreV2(fs), kindStore = UnlockKindStore(fs), platform = platform,
            worker = { queue.addLast(it) },
            main = { task -> task(); log += "pad wrong=${flow!!.wrong}" },
            onUnlocked = { _, _ -> },
            traffic = traffic,
        )
        val f = flow!!
        f.start()
        drainOne()
        log.clear()
        val jobs = YieldingJobs({ queue.addLast(it) }, traffic)
        // The photo's seal is queued; then the owner enters a wrong PIN.
        jobs.run { log += "seal" }
        f.submit(SecretBytes.of(AppVaults.wrongPattern))
        assertTrue(traffic.busy, "a guess is waiting")
        while (queue.isNotEmpty()) drainOne()
        assertEquals(listOf("pad wrong=true", "seal"), log, "the guess is answered before the seal runs")
        assertFalse(traffic.busy)
    }

    @Test
    fun withNothingWaitingTheSealRunsAtOnce() {
        val traffic = UnlockTraffic()
        val log = mutableListOf<String>()
        YieldingJobs({ queue.addLast(it) }, traffic).run { log += "seal" }
        drainOne()
        assertEquals(listOf("seal"), log)
    }

    @Test
    fun aPromptThatStaysUpHoldsTheSealBackOnlyAFewTimes() {
        val traffic = UnlockTraffic()
        traffic.fingerprintPrompt(true)
        var ran = 0
        YieldingJobs({ queue.addLast(it) }, traffic, maxYields = 3).run { ran++ }
        var pops = 0
        while (queue.isNotEmpty()) { drainOne(); pops++ }
        assertEquals(4, pops, "three turns given away, then it runs")
        assertEquals(1, ran)
        traffic.fingerprintPrompt(false)
        assertFalse(traffic.busy)
    }

    @Test
    fun theTrafficCountsGuessesAndThePromptSeparately() {
        val t = UnlockTraffic()
        assertFalse(t.busy)
        t.guessStarted()
        assertTrue(t.busy)
        t.fingerprintPrompt(true)
        t.guessEnded()
        assertTrue(t.busy, "the prompt is still up")
        t.fingerprintPrompt(false)
        assertFalse(t.busy)
    }
}
