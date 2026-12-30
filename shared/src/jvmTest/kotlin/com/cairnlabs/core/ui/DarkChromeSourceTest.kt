package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * P32.10: inside the dark chrome, text with no colour of its own is light. Before, it kept the
 * outer theme's content colour, so in the light theme the doc scan's "Saved" title was dark on dark.
 */
class DarkChromeSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val theme = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui/theme/VaultTheme.kt").readText()

    @Test
    fun darkChromeSetsTheDarkContentColour() {
        val body = theme.substringAfter("fun DarkChrome(").substringBefore("\n}\n")
        assertTrue("LocalContentColor provides VaultDark.onSurface" in body)
        assertTrue("colorScheme = VaultDark" in body)
    }
}
