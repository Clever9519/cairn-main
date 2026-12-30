package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P21.9: motion and access read as text (the screens cannot run on a JVM):
 * - every endless animation reads the "Remove animations" setting (plan rule 10), and so does every arrival;
 * - screens use the app's buttons, so each shrinks when pressed and keeps Material's 48 dp target;
 * - the keys that type a secret gain no motion, and the unlock screen arrives in one go (principles 3 and 4);
 * - every icon button says what it does to a screen reader.
 */
class MotionAccessSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")

    /** The code without comments, so a KDoc that names a rule does not count as breaking it. */
    private fun code(file: File): String {
        val noBlock = file.readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private fun ui(name: String) = code(main.resolve("ui/$name"))

    private val sources: Map<String, String> by lazy {
        main.walkTopDown().filter { it.extension == "kt" }.associate { it.name to code(it) }.also { assertTrue(it.size > 50, "sources not found") }
    }

    /** Each top-level function: its name and its text, up to the closing brace at the margin. */
    private fun functions(text: String): List<Pair<String, String>> {
        val start = Regex("^(?:(?:private|internal) )?fun (?:<[^>]+> )?(?:[A-Za-z]+\\.)?([A-Za-z0-9_]+)\\(", RegexOption.MULTILINE)
        return start.findAll(text).map { m ->
            val rest = text.substring(m.range.first)
            val end = rest.indexOf("\n}")
            m.groupValues[1] to if (end < 0) rest else rest.substring(0, end + 2)
        }.toList()
    }

    /** The arguments and trailing block of every call of [name]. */
    private fun calls(text: String, name: String): List<String> =
        Regex("(?<![A-Za-z0-9_.])$name\\(").findAll(text).filterNot { text.substring(0, it.range.first).endsWith("fun ") }.map { m ->
            var i = m.range.last
            var depth = 0
            while (i < text.length) {
                if (text[i] == '(') depth++
                if (text[i] == ')' && --depth == 0) break
                i++
            }
            var j = i + 1
            while (j < text.length && text[j] == ' ') j++
            if (j < text.length && text[j] == '{') {
                depth = 0
                while (j < text.length) {
                    if (text[j] == '{') depth++
                    if (text[j] == '}' && --depth == 0) break
                    j++
                }
                i = j
            }
            text.substring(m.range.first, minOf(i + 1, text.length))
        }.toList()

    // ---- Remove animations (rule 10) ----

    @Test
    fun everyEndlessAnimationReadsTheReduceMotionSetting() {
        val endless = sources.flatMap { (file, text) ->
            functions(text).filter { (_, body) -> "rememberInfiniteTransition" in body || "infiniteRepeatable" in body }.map { Triple(file, it.first, it.second) }
        }
        // The cat, its floating icon and the recording dot. The onboarding scenes run on a pausing frame clock instead (P22.16, below). A new one must be added here and read the setting.
        assertEquals(listOf("Cat.kt:Bubble", "Cat.kt:movingCat", "Motion.kt:breathing"), endless.map { "${it.first}:${it.second}" }.sorted())
        for ((file, name, body) in endless) {
            if (name != "movingCat") assertTrue("animationsOn()" in body, "$file: $name runs with animations removed")
        }
        // The cat's own moves are only asked for when the setting allows them.
        val asks = sources.getValue("Cat.kt").lines().filter { "movingCat()" in it && "fun movingCat" !in it }
        assertEquals(1, asks.size)
        assertTrue("animationsOn()" in asks.single())
        // No endless animation hides in a file whose functions this test cannot split.
        val files = sources.filterValues { "rememberInfiniteTransition(" in it || "infiniteRepeatable(" in it }.keys
        assertEquals(setOf("Cat.kt", "Motion.kt"), files)
        // The onboarding scenes' clock (P22.16) reads the setting too, and only runs while its page is in view.
        val clock = functions(sources.getValue("OnboardingScenes.kt")).toMap().getValue("rememberSceneTime")
        assertTrue("animationsOn()" in clock && "withFrameNanos" in clock, "the scene clock ignores the setting")
        assertTrue("animationsOn()" in functions(sources.getValue("OnboardingScenes.kt")).toMap().getValue("looping"), "looping ignores the setting")
    }

    @Test
    fun spinnersAndWavesComeOnlyFromMotionKtAndHoldStill() {
        val endless = listOf("LoadingIndicator", "ContainedLoadingIndicator", "CircularProgressIndicator", "CircularWavyProgressIndicator", "LinearWavyProgressIndicator")
        for ((file, text) in sources) {
            if (file == "Motion.kt") continue
            for (name in endless) assertTrue(calls(text, name).isEmpty(), "$file draws $name itself")
            // A plain bar with a figure is still; one without a figure moves for ever.
            for (call in calls(text, "LinearProgressIndicator")) assertTrue("progress =" in call, "$file: an endless bar")
        }
        val motion = functions(ui("Motion.kt")).toMap()
        for (name in listOf("BusyIndicator", "BusyRing", "BusyBar", "WavyBar", "breathing")) {
            assertTrue("animationsOn()" in motion.getValue(name), "$name ignores the setting")
        }
    }

    @Test
    fun arrivalsShowAtOnceWithAnimationsRemoved() {
        val components = functions(ui("Components.kt")).toMap()
        for (name in listOf("arrive", "arriveZoom")) assertTrue("animationsOn()" in components.getValue(name), name)
        assertTrue("animationsOn()" in functions(ui("theme/VaultTheme.kt")).toMap().getValue("riseIn"))
        // A cascade stops growing at the eighth, whichever of the two draws it.
        assertTrue("RiseIn.delayMs(order)" in components.getValue("arrive"))
    }

    // ---- Buttons ----

    /** The keys that type a secret: they gain no motion (principle 4). */
    private val secretKeys = setOf("PhraseKeypad.kt", "SecretPads.kt")

    @Test
    fun screensUseTheAppsButtonsSoEachShrinksWhenPressed() {
        val material = listOf("IconButton", "FilledIconButton", "FilledTonalIconButton", "OutlinedIconButton", "TextButton", "FilledTonalButton", "OutlinedButton")
        for ((file, text) in sources) {
            if (file == "Buttons.kt" || file in secretKeys) continue
            for (name in material) assertTrue(calls(text, name).isEmpty(), "$file uses Material's $name")
            // Components.kt draws the two filled buttons the rest are made of.
            if (file != "Components.kt") assertTrue(calls(text, "Button").isEmpty(), "$file uses Material's Button")
        }
        val buttons = functions(ui("Buttons.kt"))
        assertTrue(buttons.size >= 5)
        for ((name, body) in buttons) assertTrue("pressScale(enabled)" in body, "$name does not shrink")
        val components = functions(ui("Components.kt")).toMap()
        for (name in listOf("PillButton", "DialogButton", "BarAction", "GradientPill", "SquareButton", "VaultChip")) {
            assertTrue("pressScale(" in components.getValue(name), name)
        }
    }

    @Test
    fun theSecretKeysGainNoMotion() {
        for (file in secretKeys) {
            val text = ui(file)
            for (term in listOf("pressScale", "riseIn(", "arrive(", "arriveZoom")) assertFalse(term in text, "$file uses $term")
        }
    }

    @Test
    fun theUnlockPadIsThereFromTheFirstFrame() {
        // P32.14: the screen seen most often does not animate in; the repair steps under it still arrive.
        val unlock = ui("UnlockScreens.kt")
        val pad = unlock.substringAfter("private fun Pad(flow: UnlockFlow").substringBefore("private fun Problem(")
        assertTrue("PinPad(" in pad && "PatternPad(" in pad)
        assertFalse("arrive(" in pad || "riseIn(" in pad, "something on the unlock pad rises in")
        assertFalse(Regex("arrive\\([1-9]").containsMatchIn(unlock), "a staggered arrival on the unlock screen")
    }

    // ---- Access ----

    @Test
    fun everyIconButtonSaysWhatItDoes() {
        var found = 0
        for ((file, text) in sources) {
            if (file == "Buttons.kt") continue
            for (call in calls(text, "VaultIconButton") + calls(text, "VaultFilledIconButton")) {
                found++
                assertTrue("contentDescription = " in call, "$file: an icon button with no description: $call")
                assertFalse("contentDescription = null" in call, "$file: $call")
            }
        }
        assertTrue(found > 40, "only $found icon buttons found")
        // The ones made by a helper take the words as an argument.
        for (call in calls(ui("Components.kt"), "SquareButton")) assertTrue("description" in call)
    }

    @Test
    fun noIconButtonIsSizedUnderTheTouchTarget() {
        for ((file, text) in sources) {
            for (call in calls(text, "VaultIconButton") + calls(text, "VaultFilledIconButton")) {
                // The button's own modifier, not the icon's inside its block.
                val args = call.substringBefore("{ Icon(").substringBefore(") {\n")
                if ("minimumInteractiveComponentSize()" in args) continue
                for (size in Regex("modifier = Modifier[^,\\n]*\\.size\\((\\d+)\\.dp\\)").findAll(args)) {
                    assertTrue(size.groupValues[1].toInt() >= 48, "$file: a button ${size.groupValues[1]} dp across")
                }
            }
        }
    }
}
