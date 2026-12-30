package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * P22.6 (plan B6 step 3), read as text: screens take their transitions from `VaultMotion`, not from Compose's
 * defaults. No `scaleIn()` without an `initialScale`, and no bare `fadeIn()`, `fadeOut()`, `slideInVertically {` or
 * `tween(` in `ui/` outside the vocabulary itself, the endless motion, the onboarding scenes and the camera's blink.
 */
class MotionVocabularySourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val ui = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui")

    private val allowed = setOf("VaultMotion.kt", "Motion.kt", "OnboardingScenes.kt", "EmberMotion.kt")

    /** Code without comments; the lines of the camera's blink and focus ring are dropped. */
    private fun code(file: File): String {
        val noBlock = file.readText().replace("\r\n", "\n").replace(Regex("""/[*].*?[*]/""", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().filterNot { "\"blink\"" in it || "\"focus ring\"" in it }
            .joinToString("\n") { it.replace(Regex("""//.*$"""), "") }
    }

    private val files by lazy {
        ui.walkTopDown().filter { it.extension == "kt" && it.name !in allowed }.map { it.name to code(it) }.toList()
            .also { assertTrue(it.size > 50, "sources not found") }
    }

    private fun offenders(pattern: Regex) = files.flatMap { (name, text) -> pattern.findAll(text).map { "$name: ${it.value}" }.toList() }

    @Test
    fun noScaleInStartsFromNothing() {
        val bad = files.flatMap { (name, text) ->
            Regex("""scaleIn\(([^()]*(\([^()]*\))?[^()]*)\)""").findAll(text)
                .filter { "initialScale" !in it.groupValues[1] }.map { "$name: ${it.value}" }.toList()
        }
        assertTrue(bad.isEmpty(), bad.toString())
    }

    @Test
    fun noBareFadesSlidesOrTweens() {
        val bad = offenders(Regex("""(?<!VaultMotion\.)(?<![A-Za-z])(fadeIn\(\)|fadeOut\(\)|slideInVertically \{|slideOutVertically \{|tween\()"""))
        assertTrue(bad.isEmpty(), bad.toString())
    }

    /** P32.13: no screen picks the theme's springs by hand: the theme's are expressive and bounce, `VaultMotion`'s name the job. */
    @Test
    fun noScreenTakesTheThemesSpringsDirectly() {
        val bad = offenders(Regex("""motionScheme\.\w+Spec"""))
        assertTrue(bad.isEmpty(), bad.toString())
    }

    /** P32.13: progress never overshoots its value, so every bar and ring that follows work uses `VaultMotion.progress`. */
    @Test
    fun progressFollowsWorkWithoutBouncing() {
        val labels = listOf("copy", "restore", "adding", "saving-video", "import", "lockedShare", "share", "upgrade")
        val all = files.joinToString("\n") { it.second }
        for (label in labels) {
            val at = all.indexOf("label = \"$label\"")
            assertTrue(at > 0, "the $label progress is gone")
            // The call's spec sits just before its label.
            val call = all.substring(all.lastIndexOf("animateFloatAsState(", at), at)
            assertTrue("VaultMotion.progress()" in call, "the $label progress: $call")
        }
    }

    @Test
    fun theSwitchTicksOncePerToggleInTheRowAndInTheSwitch() {
        val components = code(ui.resolve("Components.kt"))
        assertTrue("ToggleOn" in components && "ToggleOff" in components)
        // the row that toggles itself and the switch that is toggled, each with its own tick
        assertTrue(Regex("""RowEnd.Toggle -> Modifier.toggleable[^\n]*onValueChange = \{ on ->\s*haptic.performHapticFeedback""").containsMatchIn(components))
        assertTrue(Regex("""onCheckedChange = onCheckedChange\?\.let""").containsMatchIn(components))
    }
}
