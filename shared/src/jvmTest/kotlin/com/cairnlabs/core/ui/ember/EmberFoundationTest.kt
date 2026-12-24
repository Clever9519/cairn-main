package com.cairnlabs.core.ui.ember

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The Ember redesign's foundation (docs/android-ember-plan.md): the pieces that decide what a screen shows,
 * and the rule that keeps every other platform on the old look.
 */
class EmberFoundationTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")

    @Test
    fun theLightDarkSystemChoicePicksTheTheme() {
        val saved = mutableListOf<ThemeMode>()
        val state = AppearanceState(ThemeMode.SYSTEM, reduce = false, saveMode = { saved += it }, saveReduce = {})
        assertTrue(state.dark(phoneDark = true))
        assertFalse(state.dark(phoneDark = false))
        state.choice().setMode(ThemeMode.LIGHT)
        assertFalse(state.dark(phoneDark = true))
        state.choice().setMode(ThemeMode.DARK)
        assertTrue(state.dark(phoneDark = false))
        state.choice().setMode(ThemeMode.DARK)
        assertEquals(listOf(ThemeMode.LIGHT, ThemeMode.DARK), saved, "a choice already made is not saved again")
    }

    @Test
    fun reduceMotionIsSavedOnlyWhenItChanges() {
        val saved = mutableListOf<Boolean>()
        val state = AppearanceState(ThemeMode.SYSTEM, reduce = false, saveMode = {}, saveReduce = { saved += it })
        state.choice().setReduceMotion(false)
        state.choice().setReduceMotion(true)
        assertTrue(state.reduce)
        assertEquals(listOf(true), saved)
    }

    @Test
    fun theCalmerMotionCapsEveryDurationAtAFade() {
        assertEquals(EmberMotion.PushMs, EmberMotion.ms(EmberMotion.PushMs, reduced = false))
        assertEquals(EmberMotion.FadeMs, EmberMotion.ms(EmberMotion.PushMs, reduced = true))
        assertEquals(120, EmberMotion.ms(120, reduced = true))
    }

    @Test
    fun groupedRowsRoundOnlyTheOuterCorners() {
        assertEquals(GroupPos.Single, groupPos(0, 1))
        assertEquals(GroupPos.First, groupPos(0, 3))
        assertEquals(GroupPos.Middle, groupPos(1, 3))
        assertEquals(GroupPos.Last, groupPos(2, 3))
    }

    @Test
    fun aGrowingContainerStartsOnItsOriginAndEndsFullScreen() {
        val size = Size(1000f, 2000f)
        val from = Rect(100f, 300f, 300f, 500f)
        val start = GrowShape(from, 0f, 16f, 28f).createOutline(size, LayoutDirection.Ltr, Density(1f)) as Outline.Rounded
        assertEquals(from, Rect(start.roundRect.left, start.roundRect.top, start.roundRect.right, start.roundRect.bottom))
        assertEquals(16f, start.roundRect.topLeftCornerRadius.x)
        val end = GrowShape(from, 1f, 16f, 28f).createOutline(size, LayoutDirection.Ltr, Density(1f)) as Outline.Rounded
        assertEquals(Rect(0f, 0f, 1000f, 2000f), Rect(end.roundRect.left, end.roundRect.top, end.roundRect.right, end.roundRect.bottom))
        assertEquals(0f, end.roundRect.topLeftCornerRadius.x)
        val mid = GrowShape(from, 0.5f, 16f, 28f).createOutline(size, LayoutDirection.Ltr, Density(1f)) as Outline.Rounded
        assertEquals(28f, mid.roundRect.topLeftCornerRadius.x)
    }

    @Test
    fun theContentFadesInDuringTheMiddleOfTheOpen() {
        assertEquals(0f, contentAlpha(0f))
        assertEquals(0f, contentAlpha(0.2f))
        assertEquals(1f, contentAlpha(0.8f))
        assertTrue(contentAlpha(0.5f) in 0.3f..0.7f)
    }

    @Test
    fun onlyTheAndroidHostTurnsEmberOn() {
        val host = main.resolve("AppHost.kt").readText()
        assertTrue("val emberUi: Boolean get() = false" in host, "off by default, so iOS keeps its look")
        val android = root.resolve("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").readText()
        assertTrue("override val emberUi: Boolean get() = true" in android)
        val emberTheme = main.resolve("ui/ember/EmberTheme.kt").readText()
        assertTrue("val LocalEmberUi = staticCompositionLocalOf { false }" in emberTheme)
    }

    /** Every screen file that draws Ember asks first whether Ember is on, so the old look stays the default. */
    @Test
    fun emberIsAlwaysBehindTheFlagOutsideItsOwnFiles() {
        val ui = main.resolve("ui")
        val drawing = Regex("""Ember\.colors|Ember\.type|EmberPrimaryPill|EmberSecondaryPill|EmberSettingsGroup|EmberSettingsRow|EmberGroupedRow|EmberSwitch\(|emberGrow\(""")
        val ungated = ui.walkTopDown()
            .filter { it.extension == "kt" && it.parentFile.name != "ember" }
            .filter { drawing.containsMatchIn(it.readText()) }
            .filterNot { "emberUi()" in it.readText() }
            .map { it.name }
            .toList()
        assertTrue(ungated.isEmpty(), "Ember drawn without the flag in $ungated")
    }
}
