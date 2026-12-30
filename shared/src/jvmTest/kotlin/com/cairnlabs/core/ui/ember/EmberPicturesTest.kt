package com.cairnlabs.core.ui.ember

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Rect
import com.cairnlabs.core.BackEdge
import com.cairnlabs.core.Page
import com.cairnlabs.core.ui.VaultTab
import com.cairnlabs.core.ui.emberPagePictured
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** A frame clock turned by hand; with [scale] 0 it is a phone with "Remove animations" on. */
internal class HandClock(private val scale: Float = 1f) : MonotonicFrameClock {
    private val waiting = mutableListOf<(Long) -> Unit>()
    private var now = 0L

    override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R = suspendCancellableCoroutine { cont ->
        val waiter: (Long) -> Unit = { t -> cont.resume(onFrame(t)) }
        waiting += waiter
        cont.invokeOnCancellation { waiting.remove(waiter) }
    }

    fun frames(n: Int) = repeat(n) {
        now += 16_000_000L
        val due = waiting.toList()
        waiting.clear()
        due.forEach { it(now) }
    }

    fun scope(): CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Unconfined + this + object : MotionDurationScale {
            override val scaleFactor: Float get() = scale
        },
    )
}

/**
 * P36.4: Ember's page movement, with stand-in pictures and a clock turned by hand. The limits are A1 of the plan of
 * 2026-12-23: a picture stays at most half a second and only while the vault is unlocked, a lock takes every one at
 * once, and the camera, the scanner and the secret pages never leave one.
 */
class EmberPicturesTest {
    private class Picture

    private val clock = HandClock()
    private val scope = clock.scope()
    private val made = mutableListOf<Picture>()
    private val freed = mutableListOf<Picture>()
    private val pictures = EmberPictures().apply { opened() }

    private fun place(place: EmberPlace, on: EmberPictures = pictures, scope: CoroutineScope = this.scope) =
        EmberMovement(place, on, scope, make = { Picture().also { made += it } }, free = { freed += it }).also { on.add(place, it) }

    private fun EmberMovement<Picture>.start(move: EmberMove, spot: Rect? = null, on: CoroutineScope = scope): Job {
        begin(move, spot?.let { "spot" }, spot)
        return on.launch { run({ EmberMotion.pageMove(it, calm) }) { spot != null } }
    }

    private val button = Rect(10f, 20f, 60f, 70f)

    private fun assertNoPicture() {
        assertEquals(made.toSet(), freed.toSet(), "every picture made was released")
        assertEquals(made.size, freed.size, "and only once")
    }

    @AfterTest
    fun stop() = scope.cancel()

    @Test
    fun aLockInTheMiddleOfAnyMovementLeavesNoPicture() {
        for (place in EmberPlace.entries) for (move in EmberMove.entries - EmberMove.NONE) for (calm in listOf(false, true)) {
            made.clear()
            freed.clear()
            val own = EmberPictures().apply { opened() }
            val m = place(place, own)
            m.calm = calm
            m.layer()
            if (move == EmberMove.SHRINK) {
                m.start(EmberMove.GROW, button)
                clock.frames(40)
                m.layer()
            }
            m.start(move, button)
            m.layer()
            clock.frames(4)
            val name = "$place $move calm=$calm"
            assertNotNull(m.left, "$name: its picture is moving")

            own.locked()
            assertNull(m.left, "$name: the reference is dropped at once")
            assertEquals(EmberMove.NONE, m.move, name)
            assertNull(m.source, "$name: nor is what was tapped remembered")
            assertNoPicture()
            assertNull(m.layer(), "$name: none is made while locked")
            clock.frames(40)
            assertNull(m.left)
            m.begin(move, "spot", button)
            assertNull(m.left, "$name: nor by a page change after the lock")
            assertNoPicture()
        }
    }

    @Test
    fun aLockUnderAFingerLeavesNoPicture() {
        val page = place(EmberPlace.PAGE)
        page.start(EmberMove.PUSH)
        page.layer()
        clock.frames(40)
        val back = pictures.preview(EmberPlace.PAGE)
        back.started(BackEdge.LEFT)
        back.progress(0.4f)
        assertEquals(0.4f, page.pull)
        pictures.locked()
        assertEquals(0f, page.pull)
        assertNoPicture()
        back.progress(0.6f)
        assertEquals(0f, page.pull, "the gesture's rest moves nothing")
    }

    @Test
    fun theNextUnlockMayPictureAgain() {
        val page = place(EmberPlace.PAGE)
        pictures.locked()
        assertNull(page.layer())
        pictures.opened()
        assertNotNull(page.layer())
    }

    @Test
    fun aPictureIsGoneWhenItsMovementEnds() {
        val page = place(EmberPlace.PAGE)
        val old = page.layer()
        page.start(EmberMove.PUSH)
        val new = page.layer()
        assertSame(old, page.left)
        assertTrue(old !== new, "the new page is drawn into its own picture")
        clock.frames(10)
        assertTrue(page.progress > 0.5f && page.progress < 1f)
        clock.frames(15)
        assertNull(page.left)
        assertEquals(1f, page.progress)
        assertEquals(listOf(old), freed.toList())
    }

    @Test
    fun aPictureGoesInHalfASecondWithNoFrameAtAll() {
        // The app in the background, or a screen that is off: no frame comes, and the picture must still go.
        for (move in EmberMove.entries - EmberMove.NONE) {
            val page = place(EmberPlace.PAGE)
            page.layer()
            page.begin(move, "spot", button)
            val job = scope.launch { page.run({ EmberMotion.pageMove(it, false) }) }
            assertNotNull(page.left)
            runBlocking { delay(PICTURE_MAX_MS + 300) }
            assertNull(page.left, "$move")
            assertEquals(1f, page.progress, "$move: and the page is in its place")
            job.cancel()
            page.forget()
        }
        assertNoPicture()
    }

    @Test
    fun aCancelledMovementLeavesThePageInPlaceAndNoPicture() {
        val page = place(EmberPlace.PAGE)
        page.layer()
        val job = page.start(EmberMove.PUSH)
        clock.frames(3)
        job.cancel()
        assertNull(page.left)
        assertEquals(1f, page.progress)
        assertEquals(EmberMove.NONE, page.move)
        assertNoPicture()
    }

    @Test
    fun aNewPageInTheMiddleTakesOverFromTheOldMovement() {
        val tabs = place(EmberPlace.TABS)
        val first = tabs.layer()
        val job = tabs.start(EmberMove.PUSH)
        val second = tabs.layer()
        clock.frames(3)
        // As Compose does it: the new page is there first, then the old movement is cancelled.
        tabs.start(EmberMove.BACK)
        job.cancel()
        assertSame(second, tabs.left, "the late end of the old movement does not touch the new one")
        assertEquals(EmberMove.BACK, tabs.move)
        assertTrue(first in freed, "never two old pages at once")
        clock.frames(40)
        assertNull(tabs.left)
    }

    @Test
    fun theCameraAndTheScannerAreNeverPictured() {
        val page = place(EmberPlace.PAGE)
        val editor = place(EmberPlace.EDITOR)
        page.layer()
        editor.layer()
        editor.start(EmberMove.SHRINK)
        assertNotNull(editor.left)
        val release = pictures.hold()
        assertNoPicture()
        assertNull(editor.left, "what was moving goes too")
        assertNull(page.layer(), "nothing is pictured under the camera")
        page.start(EmberMove.PUSH)
        assertNull(page.left)
        val second = pictures.hold()
        release()
        release()
        assertNull(page.layer(), "still held by the other")
        second()
        assertNotNull(page.layer())
    }

    @Test
    fun aSecretPageIsNeverPictured() {
        for (secret in listOf(Page.CHANGE_SECRET, Page.RECOVERY_WORDS, Page.DECOY_SETUP, Page.DURESS_SETUP, Page.DECOY_FIND)) {
            assertFalse(emberPagePictured(secret), "$secret")
        }
        val page = place(EmberPlace.PAGE)
        page.layer(pictured = true)
        assertNull(page.layer(pictured = false), "and a picture there was goes")
        page.start(EmberMove.BACK)
        assertNull(page.left)
        assertNoPicture()
    }

    @Test
    fun aPageInsideATabNeverDrawsIntoTheOldPagesPicture() {
        // The leaving album's picture holds the tab's own picture inside it.
        for (inside in listOf(EmberPlace.ALBUM, EmberPlace.FOLDER, EmberPlace.GROUP)) {
            val tabs = place(EmberPlace.TABS)
            val album = place(inside)
            album.layer()
            val before = tabs.layer()
            album.start(EmberMove.PUSH)
            assertTrue(tabs.layer() !== before, "$inside")
            clock.frames(40)
        }
    }

    /** The left menu's pages and the search page: what they leave holds the tab's picture and its floating buttons'. */
    @Test
    fun aPageAroundATabNeverDrawsIntoItsPictures() {
        for (around in listOf(EmberPlace.OVER_MENU, EmberPlace.SEARCH)) {
            val tabs = place(EmberPlace.TABS)
            val buttons = place(EmberPlace.TAB_BUTTONS)
            val page = place(around)
            page.layer()
            val before = tabs.layer() to buttons.layer()
            page.start(EmberMove.GROW, button)
            assertTrue(tabs.layer() !== before.first && buttons.layer() !== before.second, "$around")
            clock.frames(40)
        }
    }

    @Test
    fun withNoPictureOfTheOldPageTheNewOneIsThereAtOnce() {
        val tabs = place(EmberPlace.TABS)
        tabs.turn(EmberMove.PUSH)
        assertEquals(EmberMove.NONE, tabs.move, "never an empty strip beside it")
        assertEquals(1f, tabs.progress)
        tabs.layer()
        tabs.turn(EmberMove.PUSH)
        assertEquals(EmberMove.PUSH, tabs.move)
    }

    // ---- Directions ----

    @Test
    fun aLaterTabComesFromTheRightAndAnEarlierOneFromTheLeft() {
        assertEquals(EmberMove.NONE, emberTabMove(null, VaultTab.PHOTOS), "the first one is just there")
        assertEquals(EmberMove.NONE, emberTabMove(VaultTab.NOTES, VaultTab.NOTES))
        for (from in VaultTab.entries) for (to in VaultTab.entries) if (from != to) {
            assertEquals(if (to.ordinal > from.ordinal) EmberMove.PUSH else EmberMove.BACK, emberTabMove(from, to), "$from to $to")
        }
        assertEquals(1f, emberShiftIn(EmberMove.PUSH, 0f, rtl = false), "from the right")
        assertEquals(-1f, emberShiftIn(EmberMove.BACK, 0f, rtl = false), "from the left")
        assertEquals(-1f, emberShiftIn(EmberMove.PUSH, 0f, rtl = true), "mirrored")
        assertEquals(1f, emberShiftIn(EmberMove.BACK, 0f, rtl = true))
        assertEquals(1f, emberShiftOut(EmberMove.BACK, 1f, rtl = false), "back goes out to the right")
    }

    @Test
    fun thereIsNeverAGapBetweenTheTwoPages() {
        for (move in listOf(EmberMove.PUSH, EmberMove.BACK)) for (rtl in listOf(false, true)) for (i in 0..100) {
            val p = i / 100f
            val apart = emberShiftIn(move, p, rtl) - emberShiftOut(move, p, rtl)
            assertEquals(1f, kotlin.math.abs(apart), 1e-5f, "$move rtl=$rtl at $p")
        }
    }

    @Test
    fun anAlbumOpensOneWayAndClosesTheOther() {
        fun move(from: String?, to: String) = emberChildMove(from, to, EmberMove.GROW, EmberMove.SHRINK)
        assertEquals(EmberMove.NONE, move(null, ""))
        assertEquals(EmberMove.NONE, move(null, "a"), "a tab that comes back with its album open")
        assertEquals(EmberMove.GROW, move("", "a"))
        assertEquals(EmberMove.SHRINK, move("a", ""))
    }

    @Test
    fun withNothingOnScreenToGrowFromThePageIsPushed() {
        assertEquals(EmberMove.PUSH, emberResolve(EmberMove.GROW, spotOnScreen = false))
        assertEquals(EmberMove.BACK, emberResolve(EmberMove.SHRINK, spotOnScreen = false))
        assertEquals(EmberMove.GROW, emberResolve(EmberMove.GROW, spotOnScreen = true))

        val editor = place(EmberPlace.EDITOR)
        editor.start(EmberMove.GROW, spot = null)
        assertEquals(EmberMove.PUSH, editor.move)
        clock.frames(40)
        editor.layer()
        editor.begin(EmberMove.SHRINK, "spot", button)
        assertEquals(EmberMove.BACK, editor.move, "what was pushed in goes back out the same way")
        editor.forget()

        editor.start(EmberMove.GROW, button)
        clock.frames(40)
        editor.layer()
        editor.begin(EmberMove.SHRINK, "spot", null)
        scope.launch { editor.run({ EmberMotion.pageMove(it, false) }) { false } }
        assertEquals(EmberMove.SHRINK, editor.move)
        clock.frames(1)
        assertEquals(EmberMove.BACK, editor.move, "the note was deleted: its card is not there to go back into")
    }

    @Test
    fun theTabsMoveAsideForALayerThatIsPushedInAndNotForOneThatGrows() {
        val editor = place(EmberPlace.EDITOR)
        editor.start(EmberMove.GROW, button)
        assertSame<Any?>(editor, pictures.over)
        assertEquals(0f, emberUnderShift(pictures.over, rtl = false))
        editor.forget()
        editor.start(EmberMove.GROW, null)
        clock.frames(4)
        assertEquals(editor.progress, -emberUnderShift(editor, rtl = false), 1e-5f)
        clock.frames(40)
        assertEquals(0f, emberUnderShift(editor, rtl = false))
        place(EmberPlace.TABS).start(EmberMove.PUSH)
        assertSame<Any?>(editor, pictures.over, "a tab change is not a layer")
    }

    // ---- The Back gesture ----

    @Test
    fun aPageFollowsTheFingerAndComesBackWhenLetGo() {
        val page = place(EmberPlace.PAGE)
        val back = pictures.preview(EmberPlace.PAGE)
        back.started(BackEdge.LEFT)
        back.progress(0.3f)
        assertEquals(0.3f, page.pull)
        back.cancelled()
        clock.frames(4)
        assertTrue(page.pull < 0.3f && page.pull > 0f, "it glides back")
        clock.frames(40)
        assertEquals(0f, page.pull)
        assertNoPicture()
    }

    @Test
    fun lettingGoCarriesOnFromTheFinger() {
        val page = place(EmberPlace.PAGE)
        page.layer()
        val back = pictures.preview(EmberPlace.PAGE)
        back.started(BackEdge.RIGHT)
        back.progress(0.4f)
        back.committed()
        assertEquals(0.4f, page.pull, "it waits where it is for the page to go")
        page.start(EmberMove.BACK)
        assertEquals(0.4f, page.progress)
        assertEquals(0f, page.pull)
        clock.frames(40)
        assertNull(page.left)

        page.start(EmberMove.GROW, button)
        clock.frames(40)
        page.layer()
        back.started(BackEdge.LEFT)
        back.progress(0.5f)
        back.committed()
        page.begin(EmberMove.SHRINK, "spot", button)
        assertEquals(0.5f * GROWN_PULL, page.progress)
    }

    @Test
    fun aPageThatDoesNotGoAfterAllComesBack() {
        val page = place(EmberPlace.PAGE)
        val back = pictures.preview(EmberPlace.PAGE)
        back.started(BackEdge.LEFT)
        back.progress(0.8f)
        back.committed()
        runBlocking { delay(PICTURE_MAX_MS + 200) }
        clock.frames(40)
        assertEquals(0f, page.pull)
    }

    @Test
    fun theGestureMovesNothingWhereBackDoesNotLeaveOrMotionIsReduced() {
        val page = place(EmberPlace.PAGE)
        pictures.preview(EmberPlace.PAGE) { false }.run {
            started(BackEdge.LEFT)
            progress(0.5f)
        }
        assertEquals(0f, page.pull)
        page.calm = true
        pictures.preview(EmberPlace.PAGE).run {
            started(BackEdge.LEFT)
            progress(0.5f)
        }
        assertEquals(0f, page.pull)
    }

    // ---- Less movement ----

    @Test
    fun lessMovementIsAShortFadeAlsoWithThePhonesAnimationsOff() {
        for (move in EmberMove.entries - EmberMove.NONE) {
            assertEquals(EmberMotion.FadeMs, (EmberMotion.pageMove(move, calm = true) as androidx.compose.animation.core.TweenSpec).durationMillis)
        }
        val still = HandClock(scale = 0f)
        val phone = still.scope()
        val page = place(EmberPlace.PAGE, scope = phone)
        page.calm = true
        page.layer()
        page.start(EmberMove.PUSH, on = phone)
        still.frames(5)
        assertTrue(page.progress > 0f && page.progress < 1f, "a fade, not a jump: ${page.progress}")
        assertNotNull(page.left)
        still.frames(8)
        assertNull(page.left)
        phone.cancel()
    }

    @Test
    fun theTimesAreTheApprovedOnes() {
        fun ms(move: EmberMove) = (EmberMotion.pageMove(move, calm = false) as androidx.compose.animation.core.TweenSpec).durationMillis
        assertEquals(300, ms(EmberMove.PUSH))
        assertEquals(300, ms(EmberMove.BACK))
        assertEquals(380, ms(EmberMove.GROW))
        assertEquals(300, ms(EmberMove.SHRINK))
        assertTrue(EmberMotion.UnlockMs < PICTURE_MAX_MS)
    }

    // ---- The unlock ----

    @Test
    fun theUnlockCircleReachesTheFarthestCorner() {
        assertEquals(500f, unlockRadius(0f, 0f, 300f, 400f))
        assertEquals(500f, unlockRadius(300f, 400f, 300f, 400f))
        assertEquals(250f, unlockRadius(150f, 200f, 300f, 400f))
    }

    @Test
    fun anOriginThatIsNotOnScreenIsNone() {
        val origins = EmberOrigins()
        assertNull(origins.rect(EmberKeys.UNLOCK_CAT), "disguised: no cat was drawn, so the unlock is a plain fade")
        origins.put("a", Rect(10f, 10f, 10f, 10f), 16.dpOf())
        assertNull(origins.rect("a"), "scrolled out of view")
    }

    private fun Int.dpOf() = androidx.compose.ui.unit.Dp(toFloat())
}
