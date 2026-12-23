package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P33.8: the iPhone app's design foundation and the board app, read as text (this PC cannot compile Swift).
 * - Ember in code and the asset catalog's accent colour are the same two values;
 * - the app icon has its light, dark and tinted pictures, each 1024 × 1024, and the project names it;
 * - the PIN keys' button style shows nothing while pressed (plan §4.5);
 * - the board app (iosBoards/) is never part of the app: not in project.yml, its own bundle id;
 * - the Codemagic `ios-boards` workflow starts only by hand, holds no secrets and signs nothing.
 */
class IosDesignSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val design = root.resolve("iosApp/Cairn/Design")
    private val assets = root.resolve("iosApp/Cairn/Assets.xcassets")
    private val project by lazy { root.resolve("iosApp/project.yml").readText() }

    private fun code(file: File): String {
        val noBlock = file.readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    @Test
    fun foundationFilesExist() {
        val names = design.listFiles()!!.filter { it.extension == "swift" }.map { it.name }.toSet()
        assertEquals(setOf("Palette.swift", "Cat.swift", "Buttons.swift"), names)
    }

    @Test
    fun emberMatchesTheAccentColour() {
        val palette = code(design.resolve("Palette.swift"))
        val ember = Regex("""static var ember: Color \{ pair\(0x(\w{6}), 0x(\w{6})""").find(palette)
            ?: error("Palette.ember not found")
        val json = assets.resolve("AccentColor.colorset/Contents.json").readText()
        fun hex(block: String): String {
            fun part(name: String) = Regex("\"$name\"\\s*:\\s*\"0x(\\w{2})\"").find(block)!!.groupValues[1]
            return (part("red") + part("green") + part("blue")).uppercase()
        }
        val blocks = json.split("\"idiom\"").dropLast(1)
        assertEquals(2, blocks.size, json)
        assertFalse("luminosity" in blocks[0])
        assertTrue("\"dark\"" in blocks[1])
        assertEquals(ember.groupValues[1].uppercase(), hex(blocks[0]))
        assertEquals(ember.groupValues[2].uppercase(), hex(blocks[1]))
    }

    @Test
    fun onEmberIsDarkNotWhite() {
        // White on Ember fails 4.5:1 (plan §4.2): the words on an Ember fill are near-black.
        val palette = code(design.resolve("Palette.swift"))
        val on = Regex("""static var onEmber: Color \{ Color\(rgb\(0x(\w{6})\)\) \}""").find(palette)!!.groupValues[1]
        val fill = Regex("""static var emberFill: Color \{ Color\(rgb\(0x(\w{6})\)\) \}""").find(palette)!!.groupValues[1]
        assertTrue(contrast(on, fill) >= 4.5, "onEmber on emberFill: ${contrast(on, fill)}")
    }

    private fun contrast(a: String, b: String): Double {
        fun lum(hex: String): Double {
            val c = (0..2).map { hex.substring(it * 2, it * 2 + 2).toInt(16) / 255.0 }
                .map { if (it <= 0.03928) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
            return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2]
        }
        val (hi, lo) = listOf(lum(a), lum(b)).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    @Test
    fun appIconHasThreeAppearancesAt1024() {
        val set = assets.resolve("AppIcon.appiconset")
        val json = set.resolve("Contents.json").readText()
        for (name in listOf("AppIcon-light.png", "AppIcon-dark.png", "AppIcon-tinted.png")) {
            assertTrue("\"$name\"" in json, name)
            val bytes = set.resolve(name).readBytes()
            fun int(at: Int) = (0..3).fold(0) { acc, i -> acc shl 8 or (bytes[at + i].toInt() and 255) }
            assertEquals(1024, int(16), "$name width")
            assertEquals(1024, int(20), "$name height")
        }
        assertTrue("\"tinted\"" in json && "\"dark\"" in json)
        assertTrue(Regex("ASSETCATALOG_COMPILER_APPICON_NAME:\\s*AppIcon\\b").containsMatchIn(project))
        assertTrue(Regex("ASSETCATALOG_COMPILER_GLOBAL_ACCENT_COLOR_NAME:\\s*AccentColor\\b").containsMatchIn(project))
    }

    @Test
    fun pinKeysShowNothingWhilePressed() {
        val buttons = code(design.resolve("Buttons.swift"))
        val still = buttons.substringAfter("struct StillButtonStyle").substringBefore("\n}")
        assertTrue("configuration.label" in still)
        assertFalse("isPressed" in still)
        assertFalse("scaleEffect" in still || "opacity" in still)
    }

    @Test
    fun boardAppIsNeverPartOfTheApp() {
        assertFalse("iosBoards" in project)
        val plist = root.resolve("iosBoards/Info.plist").readText()
        val id = Regex("<key>CFBundleIdentifier</key><string>([^<]+)</string>").find(plist)!!.groupValues[1]
        assertEquals("com.cairnlabs.app.boards", id)
        // The board app reads its start arguments from UserDefaults and prints; the app's foundation does neither.
        for (file in design.listFiles()!!.filter { it.extension == "swift" }) {
            val swift = code(file)
            for (banned in listOf("UserDefaults", "Start.", "MadeUp", "print(", "Bundle.main")) assertFalse(banned in swift, "${file.name}: $banned")
        }
    }

    @Test
    fun codemagicBoardsWorkflowIsByHandUnsignedAndSecretFree() {
        val yaml = root.resolve("codemagic.yaml").readText()
        val start = yaml.indexOf("\n  ios-boards:")
        assertTrue(start >= 0)
        val next = Regex("\n  [\\w-]+:\n").find(yaml, start + 1)?.range?.first ?: yaml.length
        val workflow = yaml.substring(start, next)
        for (banned in listOf("triggering:", "integrations:", "publishing:", "code_signing", "ios_signing", "groups:",
            "app_store_connect", "gradlew")) {
            assertFalse(banned in workflow, banned)
        }
        assertTrue("xcode: 27.2" in workflow)
        assertTrue("-swift-version 6" in workflow)
    }
}
