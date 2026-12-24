package com.cairnlabs.core.ui.theme

import androidx.compose.ui.graphics.Color
import com.cairnlabs.core.protection.DisguiseArt
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The Android resources from the Cairn brand (P21.1) agree with the code: the launch
 * window matches the Compose background, the launcher icon is the cat that Settings draws,
 * the launch screen names no icon of its own, and Inter is bundled with its licence.
 */
class BrandResourcesTest {

    private val main: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set"))
        .parentFile.resolve("androidApp/src/main")
    private val res = main.resolve("res")
    private val cat = DisguiseArt.Cat

    private fun colorRes(dir: String, name: String): Color {
        val xml = res.resolve("$dir/colors.xml").readText()
        val hex = Regex("""<color name="$name">#([0-9A-Fa-f]{8})</color>""").find(xml)?.groupValues?.get(1)
            ?: error("$name missing from $dir/colors.xml")
        return Color(hex.toLong(16))
    }

    private fun drawable(name: String) = res.resolve("drawable/$name.xml").readText()

    private fun pathData(xml: String) = Regex("""android:pathData="([^"]+)"""").findAll(xml).map { it.groupValues[1] }.toList()

    private fun hex(argb: Long) = "#" + java.lang.Long.toHexString(argb).uppercase()

    private fun numbers(s: String) = Regex("""-?\d+(\.\d+)?""").findAll(s).map { it.value.toDouble() }.toList()

    @Test
    fun launchWindowMatchesTheComposeBackground() {
        assertEquals(VaultLight.background, colorRes("values", "vault_window"))
        assertEquals(VaultDark.background, colorRes("values-night", "vault_window"))
        assertEquals(Brand.Night, colorRes("values", "vault_splash"))
    }

    /**
     * Android 12's launch screen shows the icon of the launcher entry that opened the app, so it follows a
     * disguise. Naming an icon in the theme would show the cat under "Notes" (P15.4).
     */
    @Test
    fun theLaunchScreenSetsItsBackgroundAndNoIconOfItsOwn() {
        val themes = res.walkTopDown().filter { it.isFile && it.parentFile.name.startsWith("values") }
            .map { it to it.readText().replace(Regex("<!--[\\s\\S]*?-->"), "") }
            .toList()
        for ((file, xml) in themes) {
            for (item in listOf(
                "windowSplashScreenAnimatedIcon",
                "windowSplashScreenIconBackgroundColor",
                "windowSplashScreenBrandingImage",
                "windowSplashScreenAnimationDuration",
            )) {
                assertFalse(item in xml, "${file.parentFile.name}/${file.name} sets $item")
            }
        }
        val v31 = themes.single { it.first.parentFile.name == "values-v31" && it.first.name == "themes.xml" }.second
        assertEquals(
            listOf("@color/vault_splash"),
            Regex("""name="android:windowSplashScreen[A-Za-z]*">([^<]*)<""").findAll(v31).map { it.groupValues[1] }.toList(),
        )
    }

    @Test
    fun theLauncherForegroundIsTheCatSettingsDraws() {
        val xml = drawable("ic_launcher_foreground")
        val eyes = cat.eyes
        assertEquals(cat.ears + cat.HEAD + eyes + cat.pupils + cat.glints, pathData(xml))
        for (color in listOf(cat.FUR, cat.EYE_CENTRE, cat.EYE_EDGE, cat.GLINT)) assertTrue(hex(color) in xml, hex(color))
        assertEquals(
            cat.eyeCentres.map { it.first to it.second },
            Regex("""android:centerX="([^"]+)"\s+android:centerY="([^"]+)"""").findAll(xml)
                .map { it.groupValues[1].toFloat() to it.groupValues[2].toFloat() }.toList(),
        )
        assertEquals(List(eyes.size) { cat.EYE_GRADIENT_RADIUS }, Regex("""gradientRadius="([^"]+)"""").findAll(xml).map { it.groupValues[1].toFloat() }.toList())
        assertEquals(List(cat.ears.size) { cat.EAR_STROKE }, Regex("""strokeWidth="([^"]+)"""").findAll(xml).map { it.groupValues[1].toFloat() }.toList())
    }

    @Test
    fun theThemedIconIsTheSameFaceWithTheEyesCutOut() {
        val xml = drawable("ic_launcher_monochrome")
        assertEquals(cat.ears + (cat.HEAD + cat.eyes.joinToString("")), pathData(xml))
        assertEquals(1, Regex("""android:fillType="evenOdd"""").findAll(xml).count())
        val colors = Regex("""#[0-9A-Fa-f]{8}""").findAll(xml).map { it.value }.toSet()
        assertEquals(setOf("#FFFFFFFF"), colors)
    }

    @Test
    fun theCatStaysInsideThe66dpSafeZone() {
        val half = cat.EAR_STROKE / 2
        // Ears: every point and control point, with the outline. Head: its two ends and its radii.
        val points = cat.ears.flatMap { numbers(it).chunked(2) }.map { it[0] to it[1] }
        for ((x, y) in points) {
            assertTrue(abs(x - 54) <= 33 - half && abs(y - 54) <= 33 - half, "ear point $x,$y")
            val dx = x - 54
            val dy = y - 54
            assertTrue(dx * dx + dy * dy <= (33.0 - half) * (33.0 - half), "ear point $x,$y outside the circle")
        }
        val head = numbers(cat.HEAD)
        val (left, cy, rx, ry) = head.take(4)
        for ((x, y) in listOf(left to cy, left + 2 * rx to cy, left + rx to cy - ry, left + rx to cy + ry)) {
            assertTrue((x - 54) * (x - 54) + (y - 54) * (y - 54) <= 33.0 * 33.0, "head at $x,$y")
        }
    }

    @Test
    fun theLauncherBackgroundIsTheEmberGradient() {
        val xml = drawable("ic_launcher_background")
        assertTrue("""android:type="linear"""" in xml)
        assertTrue("""android:startColor="${hex(cat.BACKGROUND_START)}"""" in xml)
        assertTrue("""android:endColor="${hex(cat.BACKGROUND_END)}"""" in xml)
        assertEquals(Brand.GradientStart, Color(cat.BACKGROUND_START))
        assertEquals(Brand.GradientEnd, Color(cat.BACKGROUND_END))
        assertEquals(Brand.Cat, Color(cat.FUR))
    }

    @Test
    fun theNotificationIconIsTheFaceInWhiteAlone() {
        val xml = drawable("ic_notification")
        assertEquals(3, pathData(xml).size, "two ears and the head with its eyes cut out")
        assertEquals(setOf("#FFFFFFFF"), Regex("""#[0-9A-Fa-f]{8}""").findAll(xml).map { it.value }.toSet())
        assertTrue("""android:width="24dp"""" in xml)
        assertEquals(1, Regex("""android:fillType="evenOdd"""").findAll(xml).count())
    }

    @Test
    fun everyLauncherMipmapHasAMonochromeLayer() {
        for (name in listOf("ic_launcher", "ic_launcher_round")) {
            val xml = res.resolve("mipmap-anydpi-v26/$name.xml").readText()
            assertTrue("@drawable/ic_launcher_background" in xml, name)
            assertTrue("@drawable/ic_launcher_foreground" in xml, name)
            assertTrue("@drawable/ic_launcher_monochrome" in xml, "$name needs the themed-icon layer")
        }
    }

    @Test
    fun interIsBundledInSixWeightsWithItsLicenceAndNothingElse() {
        val fonts = main.resolve("assets/fonts")
        val weights = listOf("Regular", "Medium", "SemiBold", "Bold", "ExtraBold", "Black").map { "Inter-$it.ttf" }
        assertEquals((weights + "Inter_OFL.txt").sorted(), fonts.list()!!.sorted())
        for (name in weights) {
            val head = fonts.resolve(name).inputStream().use { it.readNBytes(4) }
            assertEquals(listOf<Byte>(0, 1, 0, 0), head.toList(), "$name is a TrueType file")
        }
        val licence = fonts.resolve("Inter_OFL.txt").readText()
        assertTrue("SIL OPEN FONT LICENSE" in licence)
        assertTrue("Inter" in licence)
    }
}
