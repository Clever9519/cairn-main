package com.cairnlabs.core.unlock

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.intruder.IntruderPhoto
import com.cairnlabs.core.intruder.IntruderPhotoTrigger
import com.cairnlabs.core.intruder.IntruderShot
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.settings.AppSettings
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P17.4 (plan E3): the intruder photo after a counted wrong guess. The trigger is started after the pad has its answer,
 * at the chosen counts only, never twice at once, and nothing it does can change a guess's result.
 */
class IntruderPhotoFlowTest {

    private lateinit var fs: MemoryFileSystem
    private val platform = FakeUnlockPlatform()
    private val unlocked = mutableListOf<UnlockedVaultV2>()
    private val log = mutableListOf<String>()

    /** What the fake camera was asked for, and the `finished` callbacks it holds (nothing finishes until the test says). */
    private val shots = mutableListOf<Long>()
    private val shotObjects = mutableListOf<IntruderShot>()
    private val finishes = mutableListOf<() -> Unit>()
    private var clockMs = 1_763_700_000_000L
    private var canShoot = true
    private var shootThrows = false

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        AppVaults.create(fs).lock()
    }

    private fun trigger() = IntruderPhotoTrigger(
        canShoot = { if (shootThrows) throw IllegalStateException("no camera") else canShoot },
        shoot = { shot, finished ->
            log += "photo"
            shots += shot.createdAt
            shotObjects += shot
            finishes += finished
        },
        now = { clockMs++ },
    )

    private fun flow(
        after: Int,
        history: Boolean = false,
        trigger: IntruderPhotoTrigger? = trigger(),
        note: (Long) -> Unit = { log += "note:$it" },
        proEnded: () -> Boolean = { false },
    ): UnlockFlow {
        var f: UnlockFlow? = null
        f = UnlockFlow(
            store = VaultStoreV2(fs), kindStore = UnlockKindStore(fs), platform = platform,
            worker = { it() },
            main = { task -> task(); log += "pad: wrong=${f!!.wrong} failures=${f!!.failedAttempts}" },
            onUnlocked = { vault, _ -> unlocked += vault },
            settings = { AppSettings(intruderPhotoAfter = after, unlockHistory = history) },
            onWrongGuess = note,
            intruder = trigger,
            proEnded = proEnded,
        )
        return f.also { it.start() }
    }

    private fun failures() = (VaultStoreV2(fs).readAttempts() as AttemptsState.Known).failedAttempts
    private fun wrong() = SecretBytes.of(AppVaults.wrongPattern)
    private fun right() = SecretBytes.of(AppVaults.pattern)

    private fun waitOut(f: UnlockFlow) {
        platform.lockoutClock.sinceBoot += f.remainingMs()
    }

    private fun finishAll() {
        finishes.toList().forEach { it() }
        finishes.clear()
    }

    private fun guesses(f: UnlockFlow, n: Int) = repeat(n) {
        f.submit(wrong())
        waitOut(f)
    }

    @Test
    fun withThreeAPhotoIsTakenAtThreeSixAndNineOnly() {
        val f = flow(after = 3)
        val taken = mutableListOf<Long>()
        for (count in 1L..9L) {
            val before = shots.size
            f.submit(wrong())
            waitOut(f)
            finishAll()
            if (shots.size > before) taken += count
        }
        assertEquals(listOf(3L, 6L, 9L), taken)
    }

    @Test
    fun withOneEveryWrongTryTakesAPhotoOnceThePreviousOneIsOver() {
        val f = flow(after = 1)
        repeat(4) {
            f.submit(wrong())
            waitOut(f)
            finishAll()
        }
        assertEquals(4, shots.size)
        assertEquals(shots.sorted(), shots, "each carries its own capture time")
        assertEquals(4, shots.toSet().size)
    }

    /** Phase 11 §6.1: until an unlock turns them off, an ended Pro takes no photo and notes nothing. */
    @Test
    fun onceProHasEndedAWrongGuessIsCountedButNeitherPhotographedNorNoted() {
        var ended = true
        val f = flow(after = 1, history = true, proEnded = { ended })
        log.clear()
        f.submit(wrong())
        assertTrue(f.wrong)
        assertEquals(1, failures())
        assertEquals(listOf("pad: wrong=true failures=1"), log)
        ended = false
        waitOut(f)
        f.submit(wrong())
        assertEquals(1, shots.size, "with Pro again, as before")
        assertEquals("note:${shots.single()}", log.last())
    }

    /** P11.3b review: the `pro` file is read after the pad has its answer (P17.4, plan E3), never before it. */
    @Test
    fun whetherProHasEndedIsAskedOnlyAfterThePadHasItsAnswer() {
        val f = flow(after = 1, history = true, proEnded = { log += "pro?"; true })
        log.clear()
        f.submit(wrong())
        assertEquals(listOf("pad: wrong=true failures=1", "pro?"), log)
    }

    @Test
    fun withNeitherOnWhetherProHasEndedIsNeverAsked() {
        val off = flow(after = 0, history = false, proEnded = { log += "pro?"; true })
        log.clear()
        off.submit(wrong())
        assertEquals(listOf("pad: wrong=true failures=1"), log)
    }

    @Test
    fun offTakesNeverAndNeitherDoesAFlowWithNoCamera() {
        val off = flow(after = 0)
        guesses(off, 6)
        assertTrue(shots.isEmpty())
        val none = flow(after = 1, trigger = null)
        waitOut(none)
        none.submit(wrong())
        assertTrue(none.wrong, "no trigger: the guess is judged as ever")
    }

    @Test
    fun backToBackTriesNeverQueueASecondPhotoWhileOneIsBeingTaken() {
        val f = flow(after = 1)
        guesses(f, 3) // no photo has finished: only the first is started
        assertEquals(1, shots.size, "a second is never queued")
        assertEquals(3, failures(), "every guess still counted")
        finishes.single().invoke()
        guesses(f, 1)
        assertEquals(2, shots.size, "the next try after it finishes takes the next")
    }

    @Test
    fun thePadAnswersBeforeThePhotoIsStartedAndThePhotoBeforeTheNote() {
        val f = flow(after = 1, history = true)
        log.clear()
        f.submit(wrong())
        assertEquals(listOf("pad: wrong=true failures=1", "photo", "note:${shots.single()}"), log)
    }

    @Test
    fun theNoteGetsThePhotosCaptureTimeToLinkItAndZeroWhenNoPhotoWasStarted() {
        val f = flow(after = 2, history = true)
        log.clear()
        f.submit(wrong())
        waitOut(f)
        assertEquals(listOf("pad: wrong=true failures=1", "note:0"), log, "count 1 of 2: no photo, no link")
        f.submit(wrong())
        assertEquals("note:${shots.single()}", log.last())
        assertTrue(shots.single() > 0)
    }

    @Test
    fun whenNoPhotoCanBeTakenNothingStartsAndTheNoteHasNoLink() {
        canShoot = false
        val f = flow(after = 1, history = true)
        log.clear()
        f.submit(wrong())
        assertTrue(shots.isEmpty())
        assertEquals(listOf("pad: wrong=true failures=1", "note:0"), log)
        // And it never gets stuck busy: the camera comes back, the next try takes a photo.
        canShoot = true
        waitOut(f)
        f.submit(wrong())
        assertEquals(1, shots.size)
    }

    @Test
    fun aCameraThatFailsLeavesTheGuessAndItsCountUnchanged() {
        shootThrows = true
        val f = flow(after = 1, history = true)
        f.submit(wrong())
        assertTrue(f.wrong)
        assertEquals(UnlockStep.ENTER, f.step)
        assertEquals(1, failures())
        waitOut(f)
        shootThrows = false
        val exploding = IntruderPhotoTrigger(canShoot = { true }, shoot = { _, _ -> throw IllegalStateException("camera in use") }, now = { 5L })
        val g = flow(after = 1, trigger = exploding)
        g.submit(wrong())
        assertTrue(g.wrong)
        assertEquals(2, failures(), "the guess still counted")
        waitOut(g)
        g.submit(right())
        assertEquals(1, unlocked.size, "and the right guess still opens the vault")
        unlocked.single().lock()
    }

    @Test
    fun rightGuessesAndGuessesThatAreNotOnesTakeNoPhoto() {
        val f = flow(after = 1)
        f.submit(right())
        assertEquals(1, unlocked.size)
        unlocked.single().lock()
        platform.busy = 1
        f.submit(wrong()) // a busy Keystore: not a guess
        assertTrue(f.tryAgain)
        platform.keyGone = true
        f.submit(wrong())
        assertEquals(UnlockStep.KEY_GONE, f.step)
        assertFalse("photo" in log)
        assertTrue(shots.isEmpty())
    }

    /** P17.4 fix round I1: the camera belongs to the unlock screen only. */
    @Test
    fun anUnlockWhileAPhotoIsBeingTakenDropsItAndTheNextLockMayStartAnother() {
        val trig = trigger()
        val f = flow(after = 1, trigger = trig)
        f.submit(wrong())
        val shot = shotObjects.single()
        assertTrue(trig.busy)
        assertFalse(shot.isDropped)
        waitOut(f)
        f.submit(right()) // the owner gets it right while the camera is still working
        assertEquals(1, unlocked.size)
        assertTrue(shot.isDropped, "the vault opened: the photo is dropped")
        assertEquals(null, shot.key(), "and it can no longer be sealed to anything")
        assertFalse(trig.busy, "nothing is held in flight")
        unlocked.single().lock()
        // A late `finished` from the dropped photo changes nothing; the next wrong try after a lock takes a photo.
        finishes.forEach { it() }
        finishes.clear()
        waitOut(f)
        f.submit(wrong())
        assertEquals(2, shots.size)
    }

    @Test
    fun aPhotoStartedBeforeAnUnlockIsNotSealedAfterIt() {
        val fs2 = MemoryFileSystem().also { AppVaults.create(it).close() }
        val writer = com.cairnlabs.core.engine.v2.InboxWriterV2(fs2)
        val savers = com.cairnlabs.core.camera.InboxSavers(
            describePhoto = { com.cairnlabs.core.camera.PhotoFacts(null, 10, 10) }, temp = MemoryFileSystem(), describeVideo = { null }, now = { 1 },
        )
        val sealer = com.cairnlabs.core.intruder.IntruderPhotoSealer(savers, writer)
        val trig = trigger()
        val f = flow(after = 1, trigger = trig)
        f.submit(wrong())
        val shot = shotObjects.single()
        waitOut(f)
        f.submit(right())
        val jpeg = com.cairnlabs.core.camera.PhoneCameraFixtures.jpegWithGps()
        assertFalse(sealer.seal(shot, jpeg), "dropped: nothing sealed")
        assertTrue(jpeg.all { it == 0.toByte() }, "and the JPEG is wiped")
        assertTrue(fs2.list("vault/inbox").isEmpty(), "nothing was written")
        unlocked.single().lock()
    }

    @Test
    fun aDamagedCounterTakesAPhotoOnlyAtOne() {
        assertFalse(IntruderPhoto.due(1_000, damaged = true, settings = AppSettings(intruderPhotoAfter = 3)))
        assertTrue(IntruderPhoto.due(1_000, damaged = true, settings = AppSettings(intruderPhotoAfter = 1)))
    }
}
