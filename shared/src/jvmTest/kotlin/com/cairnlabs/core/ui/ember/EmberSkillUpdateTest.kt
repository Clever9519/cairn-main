package com.cairnlabs.core.ui.ember

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The changes from the second version of the ember-ui skill (December 2026). */
class EmberSkillUpdateTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val ui = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui")
    private fun text(name: String) = ui.resolve(name).readText().replace("\r\n", "\n")

    @Test
    fun interactiveEdgesReachThreeToOneInBothThemes() {
        // Cairn's warm versions of the skill's 3:1 edges and its 4.5:1 attention colour (contrast checked by hand).
        assertEquals(Color(0xFF6E6560), EmberDarkColors.toggleOffEdge, "3.5:1 on the dark canvas")
        assertEquals(Color(0xFF8C8079), EmberLightColors.toggleOffEdge, "3.6:1 on the light canvas")
        assertEquals(Color(0xFFB4441A), EmberLightColors.attention, "5.2:1 on the light canvas")
        assertTrue("private fun emberPatternDot(): Color = Ember.colors.toggleOffEdge" in text("SecretPads.kt"))
    }

    @Test
    fun reduceMotionTurnsEverySpringIntoAShortTween() {
        try {
            EmberMotion.reduced = false
            assertTrue(EmberMotion.springIndicator<Float>() is SpringSpec<Float>)
            EmberMotion.reduced = true
            for (spec in listOf(EmberMotion.springIndicator<Float>(), EmberMotion.springMenu(), EmberMotion.springSurface())) {
                assertEquals(150, (spec as TweenSpec<Float>).durationMillis)
            }
            assertEquals(100, (EmberMotion.springPress<Float>() as TweenSpec<Float>).durationMillis)
            assertTrue(EmberMotionScheme.defaultSpatialSpec<Float>() is TweenSpec<Float>, "Material's springs follow it too")
        } finally {
            EmberMotion.reduced = false
        }
        assertTrue("SideEffect { EmberMotion.reduced = appearance.reduce }" in text("ember/EmberApp.kt"))
    }

    @Test
    fun reduceMotionStopsDecorativeLoopsButNotSpinners() {
        assertTrue("if (!animationsOn() || emberReduced()) return remember { mutableFloatStateOf(1f) }" in text("Motion.kt"))
        assertTrue("val running = animationsOn() && !emberReduced() && LocalSceneActive.current" in text("OnboardingScenes.kt"))
    }

    @Test
    fun gridsUseAnEvenColumnCount() {
        // A 360 dp phone at density 1 with 2 dp gaps: four 88 dp columns, never three.
        assertEquals(4, evenCellSizes(360, 2, 88, 8).size)
        assertEquals(2, evenCellSizes(300, 2, 108, 8).size, "two fit, three would not be even")
        assertEquals(8, evenCellSizes(1200, 2, 88, 8).size, "capped")
        assertEquals(360 - 3 * 2, evenCellSizes(360, 2, 88, 8).sum(), "no pixel lost")
        // P36.6 (Owner, 2026-12-22): Photos is three across on a phone; wider windows keep the even count.
        assertTrue("columns = if (emberUi()) ZoomedPhotoCells(GridZoomMemory.chosen) else" in text("GalleryScreen.kt"))
        assertTrue("evenCellSizes(available, spacing, min, 8).size" in text("GalleryEmber.kt"))
    }

    @Test
    fun wideWindowsGetFloatingSheetsAndACappedNav() {
        assertEquals(EmberWidthClass.Small, EmberWidthClass.of(320.dp))
        assertEquals(EmberWidthClass.Compact, EmberWidthClass.of(411.dp))
        assertEquals(EmberWidthClass.Medium, EmberWidthClass.of(673.dp))
        assertEquals(EmberWidthClass.Expanded, EmberWidthClass.of(900.dp))
        val sheet = text("Components.kt").substringAfter("fun VaultSheet(").substringBefore("\n}\n")
        assertTrue("sheetMaxWidth = if (floating) com.cairnlabs.core.ui.ember.EmberAdaptive.SheetMax" in sheet)
        assertTrue("widthIn(max = com.cairnlabs.core.ui.ember.EmberAdaptive.NavMax)" in text("TabBar.kt"))
    }

    @Test
    fun theRebuiltDocScanIsEmberOnAndroidOnly() {
        val screens = text("ScanScreens.kt")
        assertTrue("private fun scanAccent(): Color = if (emberUi()) Ember.colors.coral else Brand.Ember" in screens)
        assertTrue("containerColor = if (emberUi()) Ember.colors.inverse else Brand.Ember" in screens, "Done is the inverse pill")
        val bar = text("CameraTopBar.kt")
        assertTrue("if (docScan && scan != null) EmberDocScanButtons(model, scan, previewing, cue)" in bar)
        assertTrue("EmberCameraTopBar(model, scan, locked, panels, onClose, cue, onSkip)" in bar)
        assertTrue("EmberShutter(look, enabled, onClick, progress)" in text("CameraShutter.kt"), "Auto scan's ring shows on the Ember shutter")
    }

    @Test
    fun everyScreenTakesItsMotionFromTheSkillThroughOneVocabulary() {
        try {
            EmberMotion.active = true
            assertEquals(150, (com.cairnlabs.core.ui.VaultMotion.snappy<Float>() as TweenSpec<Float>).durationMillis, "small changes: 150 ms")
            assertEquals(EmberMotion.DialMs, (com.cairnlabs.core.ui.VaultMotion.move<Float>() as TweenSpec<Float>).durationMillis)
        } finally {
            EmberMotion.active = false
        }
        assertTrue(com.cairnlabs.core.ui.VaultMotion.snappy<Float>() is SpringSpec<Float>, "iOS keeps its springs")
        // P36.4 (Owner, 2026-12-23): both pages move together, tabs too, and an earlier tab comes from the left.
        val stage = text("PageMotion.kt").substringAfter("fun EmberPageStage(").substringBefore("\n}\n")
        assertTrue("EmberStage(" in stage && "pictured = ::emberPagePictured" in stage)
        for (name in listOf("GalleryScreen.kt", "AudioScreens.kt", "FileScreens.kt", "NoteScreens.kt", "SettingsScreens.kt")) {
            assertTrue("emberTabPage()" in text(name), "$name's page moves as a tab")
        }
        // P36.14: a tab's top bar moves with its page, as in the prototype; nothing holds it apart.
        val tabPage = text("ember/EmberStage.kt").substringAfter("fun Modifier.emberTabPage()").substringBefore("\n}\n")
        assertTrue("clipRect {" in tabPage && "clipRect(bottom" !in tabPage && "clipRect(top" !in tabPage, "header and page move as one")
        for (name in listOf("GalleryScreen.kt", "AudioScreens.kt", "FileScreens.kt", "NoteScreens.kt")) {
            assertTrue(".emberTabButtons()" in text(name), "$name's floating buttons move with it")
        }
    }

    @Test
    fun theCatIsCairnsOwnAgain() {
        // Owner, 2026-12-20: the cat and its empty pages as before the redesign; the old dark page lit it well.
        val empty = text("ember/EmberComponents.kt").substringAfter("fun EmberEmptyState(").substringBefore("\n}\n")
        assertTrue("com.cairnlabs.core.ui.EmptyState(" in empty)
        assertTrue("CatInk" !in text("Cat.kt"))
        assertEquals(Color(0xFF0E0B0A), EmberDarkColors.bg, "Cairn's own night")
    }

    @Test
    fun pagesMoveOnOneAxisAndSecretsNeverMove() {
        assertEquals(com.cairnlabs.core.ui.EmberPageMove.PUSH, com.cairnlabs.core.ui.emberPageMove(com.cairnlabs.core.Page.HOME, com.cairnlabs.core.Page.STORAGE))
        assertEquals(com.cairnlabs.core.ui.EmberPageMove.PUSH, com.cairnlabs.core.ui.emberPageMove(com.cairnlabs.core.Page.STORAGE, com.cairnlabs.core.Page.RECENTLY_DELETED))
        assertEquals(com.cairnlabs.core.ui.EmberPageMove.POP, com.cairnlabs.core.ui.emberPageMove(com.cairnlabs.core.Page.STORAGE, com.cairnlabs.core.Page.HOME))
        assertEquals(com.cairnlabs.core.ui.EmberPageMove.NONE, com.cairnlabs.core.ui.emberPageMove(null, com.cairnlabs.core.Page.HOME), "the unlock has its own arrival")
        for (secret in listOf(com.cairnlabs.core.Page.CHANGE_SECRET, com.cairnlabs.core.Page.RECOVERY_WORDS, com.cairnlabs.core.Page.DECOY_SETUP, com.cairnlabs.core.Page.DURESS_SETUP, com.cairnlabs.core.Page.DECOY_FIND)) {
            assertEquals(com.cairnlabs.core.ui.EmberPageMove.NONE, com.cairnlabs.core.ui.emberPageMove(com.cairnlabs.core.Page.HOME, secret), "$secret shows at once")
            assertEquals(com.cairnlabs.core.ui.EmberPageMove.NONE, com.cairnlabs.core.ui.emberPageMove(secret, com.cairnlabs.core.Page.HOME), "$secret goes at once")
            assertFalse(com.cairnlabs.core.ui.emberPagePictured(secret), "no picture is kept of $secret")
        }
        assertTrue(com.cairnlabs.core.ui.emberPagePictured(com.cairnlabs.core.Page.HOME))
    }

    @Test
    fun whatGrowsOutOfAButtonGoesBackIntoIt() {
        // Owner, 2026-12-20: "zooming in from the button pressed area and going back is retract to the button".
        val app = text("../VaultApp.kt")
        assertEquals(4, app.split("EmberRetractBack(retract, open =").size - 1, "the note editor, the reader, the recorder and the camera")
        assertTrue("EmberPlace.CAMERA, picture = false)" in app, "the camera keeps no picture: its preview is a surface of its own")
        assertTrue("emberReveal(com.cairnlabs.core.ui.ember.EmberKeys.CAMERA)" in app, "the camera opens out of its button")
        assertTrue("emberChildMove(from, to, open = EmberMove.GROW, close = EmberMove.SHRINK)" in text("GalleryScreen.kt"), "an album")
        // Owner 2026-12-27: the whole search page, out of the bar's button; out of an open album's or folder's own there.
        assertTrue("EmberSearchStage(parts.search.open, parts.searchButton(tab))" in app, "the search page")
        assertTrue("EmberMove.GROW else EmberMove.SHRINK" in text("LeftMenu.kt").substringAfter("fun EmberSearchStage("), "out of its button and back into it")
        assertTrue("emberOrigin(com.cairnlabs.core.ui.ember.EmberKeys.SEARCH" in text("TabBar.kt"), "the bar's and the rail's button")
        for ((name, key) in listOf("GalleryScreen.kt" to "\"photos\"", "FileScreens.kt" to "VaultTab.FILES")) {
            assertTrue("emberOrigin(EmberKeys.search($key)" in text(name), "$name's search button")
        }
        val reveal = text("ember/EmberContainer.kt").substringAfter("fun Modifier.emberReveal(").substringBefore("\n}\n")
        assertTrue("contentAlpha" !in reveal && "scaleX" !in reveal && "layer.alpha" !in reveal, "the preview is only cut, never faded or scaled")
    }
}
