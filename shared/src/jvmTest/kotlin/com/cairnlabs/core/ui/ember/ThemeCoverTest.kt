package com.cairnlabs.core.ui.ember

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P36.4: the cover over a theme change always goes, and the drawing is always told. */
class ThemeCoverTest {
    private val clock = HandClock()
    private val scope = clock.scope()

    @AfterTest
    fun stop() = scope.cancel()

    /** Stands in for Compose's drawing: draws again only when something the last drawing read has changed. */
    private class Drawing<T>(private val draw: () -> T) {
        private var stale = false
        private val observer = SnapshotStateObserver { it() }.apply { start() }
        var shown: T? = null
            private set

        init {
            redraw()
        }

        fun redraw() {
            stale = false
            observer.observeReads(this, onValueChangedForScope = { stale = true }) { shown = draw() }
        }

        /** The end of a frame. */
        fun frame() {
            Snapshot.sendApplyNotifications()
            if (stale) redraw()
        }

        fun stop() {
            observer.stop()
            observer.clear()
        }
    }

    private fun lift(cover: ThemeCover, calm: Boolean = false) = scope.launch { cover.lift(EmberMotion.quick(EmberMotion.ThemeMs), calm) }

    @Test
    fun theCauseTheOldCoverWasNeverRedrawnAsItFaded() {
        // What emberThemeFade did before P36.4: solid on the first frame, without reading the fade.
        val fade = Animatable(0f)
        var shownDark = true
        val drawing = Drawing { if (shownDark) 1f else fade.value }
        scope.launch {
            fade.snapTo(1f)
            shownDark = false
            fade.animateTo(0f, EmberMotion.quick(EmberMotion.ThemeMs))
        }
        repeat(40) {
            clock.frames(1)
            drawing.frame()
        }
        assertEquals(0f, fade.value, "the fade had run")
        assertEquals(1f, drawing.shown, "but the screen was still covered")
        drawing.stop()
    }

    @Test
    fun theCoverIsDrawnAwayFrameByFrame() {
        val cover = ThemeCover(dark = true)
        assertNull(cover.shade())
        cover.follow(false)
        val drawing = Drawing { cover.shade() }
        assertEquals(EmberDarkColors.bg, drawing.shown, "the first new frame is all old canvas")
        lift(cover)
        repeat(8) {
            clock.frames(1)
            drawing.frame()
        }
        val half = assertNotNull(drawing.shown).alpha
        assertTrue(half > 0f && half < 1f)
        repeat(20) {
            clock.frames(1)
            drawing.frame()
        }
        assertNull(drawing.shown)
        drawing.stop()
    }

    @Test
    fun aCancelledFadeTakesTheCoverWithIt() {
        val cover = ThemeCover(dark = true)
        cover.follow(false)
        val job = lift(cover)
        clock.frames(3)
        assertNotNull(cover.shade())
        job.cancel()
        assertNull(cover.shade())
    }

    @Test
    fun withNoFrameAtAllTheCoverStillGoes() {
        // A lock, or the app going to the background, right after the choice.
        val cover = ThemeCover(dark = false)
        cover.follow(true)
        lift(cover)
        runBlocking { delay(PICTURE_MAX_MS + 300) }
        assertNull(cover.shade())
    }

    @Test
    fun aSecondChangeInTheMiddleHasItsOwnCover() {
        val cover = ThemeCover(dark = true)
        cover.follow(false)
        val first = lift(cover)
        clock.frames(3)
        cover.follow(true)
        assertEquals(EmberLightColors.bg, cover.shade())
        first.cancel()
        assertEquals(EmberLightColors.bg, cover.shade(), "the end of the first does not flash the new screen")
        lift(cover)
        clock.frames(40)
        assertNull(cover.shade())
    }

    @Test
    fun withThePhonesAnimationsOffItStillGoes() {
        val still = HandClock(scale = 0f)
        val phone = still.scope()
        val cover = ThemeCover(dark = true)
        cover.follow(false)
        phone.launch { cover.lift(EmberMotion.quick(EmberMotion.FadeMs), calm = true) }
        still.frames(14)
        assertNull(cover.shade())
        phone.cancel()
    }
}
