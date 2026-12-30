package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Phase 31: the welcome's scenes stay shared code, and every picture they ask for ships with Android. */
class OnboardingArtSourceTest {
    private val shared: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set"))
        .parentFile.resolve("shared/src")

    @Test
    fun theScenesAreCommonCodeWithNoAndroidOrNetwork() {
        val files = shared.resolve("commonMain/kotlin/com/cairnlabs/core/ui/onboarding").listFiles().orEmpty()
        assertTrue(files.isNotEmpty())
        for (f in files) {
            val imports = f.readLines().filter { it.startsWith("import ") }.map { it.removePrefix("import ") }
            assertEquals(emptyList(), imports.filter { it.startsWith("android.") || it.startsWith("java.") || ".drive" in it || ".net." in it }, f.name)
        }
    }

    @Test
    fun everyPictureShips() {
        val names = Regex("""\("([a-z0-9_]+)"\)""").findAll(shared.resolve("commonMain/kotlin/com/cairnlabs/core/ui/onboarding/OnboardingImages.kt").readText())
            .map { it.groupValues[1] }.toList()
        assertEquals(23, names.size)
        val android = shared.resolve("androidMain/kotlin/com/cairnlabs/core/ui/AndroidOnboardingImages.kt").readText()
        for (name in names) {
            assertTrue(shared.resolve("androidMain/res/drawable-nodpi/onb_$name.webp").isFile, name)
            assertTrue("\"$name\" -> R.drawable.onb_$name" in android, name)
        }
    }
}
