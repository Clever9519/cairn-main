package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** B8: the value screens' pager and the setup motion, read as text where a JVM cannot run them. */
class OnboardingMotionSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val ui = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui")
    private fun src(name: String) = ui.resolve(name).readText()

    @Test
    fun theValueScreensAreOnePagerThatTheButtonsAndBackDrive() {
        val s = src("SetupScreens.kt")
        assertEquals(1, Regex("HorizontalPager[(]").findAll(s).count())
        // The buttons still change the flow's page; the pager follows it, and a settled drag is sent back to the flow.
        assertTrue("flow.showWelcomePage(page + 1)" in s)
        assertTrue("QuietAction(\"Skip\", flow::continueFromWelcome," in s, "Skip goes to What will you keep here? (P24.1)")
        assertTrue("QuietAction(\"Back\", flow::back," in s)
        val sync = s.substringAfter("private fun ValuePagerSync(").substringBefore("/** What \"Creating")
        assertTrue("pager.animateScrollToPage(target, animationSpec = move)" in sync)
        assertTrue("pager.scrollToPage(target)" in sync, "Remove animations: at once")
        assertTrue("pager.settledPage" in sync)
        assertTrue("VaultMotion.move<Float>()" in sync)
    }

    @Test
    fun theValuePagesMoveOnlyWithThePagerArtIncluded() {
        val welcome = src("SetupScreens.kt").substringAfter("private fun Welcome(").substringBefore("/** Under a value screen")
        assertFalse(".arrive(" in welcome, "a page that follows the finger does not also rise")
        // P22.17: the art moves with its page; a lag clipped to the page cut it into a strip mid-swipe.
        assertFalse("ART_LAG" in welcome || "translationX" in welcome, "the art does not lag its page")
        // P22.18: pages of different heights neither move up and down mid-swipe nor change the pager's height.
        assertTrue("verticalAlignment = Alignment.Top" in welcome && "beyondViewportPageCount = VALUE_PAGES.lastIndex" in welcome)
        // P22.16: a page is in view while any of it shows, and the art is clipped to its own page.
        assertTrue("LocalSceneActive provides inView" in welcome && "sceneVisible(" in welcome)
        assertTrue("clipToBounds()" in welcome.substringBefore("HeroScene("))
        // P31: the scenes that play once start over only after the page is wholly gone, and rest on the last frame.
        assertTrue("if (!animationsOn()) return { end }" in welcome && "if (gone) time.reset()" in welcome)
        val clock = src("OnboardingScenes.kt").substringAfter("fun rememberSceneTime(").substringBefore("/* ---- the person")
        assertTrue("LocalSceneActive.current" in clock && "animationsOn()" in clock && "withFrameNanos" in clock)
        assertFalse("rememberInfiniteTransition" in src("OnboardingScenes.kt"), "scenes pause, so they use the scene clock")
    }

    @Test
    fun theDotsAreReadInTheLayoutAndDrawPhases() {
        val dots = src("SetupScreens.kt").substringAfter("private fun PageDots(").substringBefore("/** 1 when the pager")
        assertTrue("layout {" in dots && "drawBehind {" in dots)
        assertFalse("animateDpAsState" in dots)
    }

    @Test
    fun setupStepsThatCarryASecretGainNothing() {
        val s = src("SetupScreens.kt")
        assertTrue("StepSlide(slide)" in s)
        assertTrue("setupSlide(trail.last, flow.step)" in s)
        val fn = src("PageMotion.kt").substringAfter("internal fun setupSlide(").substringBefore("/**\n * A step coming in")
        assertTrue("NEEDS_SCREEN_LOCK" in fn && "FAILED" in fn)
        for (secret in listOf("ENTER", "CONFIRM", "SHOW_PHRASE", "WARNINGS", "SAVING_FILE", "CONFIRM_SKIP")) assertFalse(secret in fn, secret)
    }

    @Test
    fun theCreatingTicksDrawAndTheTimerNeverWaitsForThem() {
        val creating = src("SetupScreens.kt").substringAfter("private fun SetupCreating(").substringBefore("/** Where a step bar is")
        assertTrue("DrawnTick(" in creating)
        assertTrue("kotlinx.coroutines.delay(CREATING_TICK_MS)" in creating)
        assertFalse("animateTo" in creating)
        val tick = src("DrawnTick.kt")
        assertTrue("animationsOn()" in tick && "VaultMotion.snappy" in tick)
    }
}
