package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * P32.15: two fixes a phone check found.
 * - The open audio row closed in one frame: its size animated outside the card, so the card's fill and edge jumped
 *   to the new size at once. The size now animates inside the card.
 * - Reopening the screenshot build showed the gallery for a moment: Android's recents picture of the window. The main
 *   window never lets Android take it, in any build.
 */
class AudioRowAndRecentsSourceTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private fun text(path: String) = File(root, path).readText()

    @Test
    fun theAudioRowAnimatesItsSizeInsideTheCard() {
        val audio = text("shared/src/commonMain/kotlin/com/cairnlabs/core/ui/AudioScreens.kt")
        assertTrue("Column(Modifier.animateContentSize(VaultMotion.move()))" in audio, "the row's inner column animates its size")
        assertTrue("modifier = modifier.fillMaxWidth().animateContentSize" !in audio, "not on the Surface's own modifier")
        assertEquals(1, Regex("""\.animateContentSize\(""").findAll(audio).count())
    }

    @Test
    fun noSurfaceAnimatesItsSizeOnItsOwnModifier() {
        // A Surface draws its fill and edge inside the modifier it is given: a size animation there snaps on shrinking.
        val ui = File(root, "shared/src/commonMain/kotlin/com/cairnlabs/core/ui")
        ui.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
            val t = f.readText()
            var at = t.indexOf("Surface(")
            while (at >= 0) {
                val body = t.indexOf(") {", at).let { if (it < 0) t.length else it }
                val head = t.substring(at, body)
                assertTrue("animateContentSize" !in head, "${f.name}: a Surface animates its size on its own modifier")
                at = t.indexOf("Surface(", at + 1)
            }
        }
    }

    @Test
    fun theMainWindowNeverGivesAndroidARecentsPicture() {
        val main = text("androidApp/src/main/kotlin/app/fl/Main.kt")
        val line = "if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)"
        assertTrue(line in main)
        // Not behind the screenshot build's guard: every build has it, and it comes before any content.
        assertTrue("allowed) $line" !in main && "allowed)\n        $line" !in main)
        assertTrue(main.indexOf(line) < main.indexOf("super.onCreate(savedInstanceState)"))
    }
}
