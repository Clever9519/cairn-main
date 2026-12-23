package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * P21.1: the app is Cairn, and nothing it shows still says the old name. Looks at every string
 * literal in the shipped Kotlin and at every Android resource and the manifest; comments, which no
 * one is shown, are left out.
 */
class AppNameTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val old = Regex("private\\s+vault", RegexOption.IGNORE_CASE)

    private fun files(dir: String, ending: String) =
        root.resolve(dir).walkTopDown().filter { it.isFile && it.name.endsWith(ending) }.toList()

    /** Comments and literals in one pass, so a "//" inside a string is not taken for a comment. */
    private val token = Regex(
        "\"\"\"[\\s\\S]*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])+'|//[^\\n]*|/\\*[\\s\\S]*?\\*/",
    )

    private fun literals(source: String) = token.findAll(source).map { it.value }.filter { it.startsWith("\"") }.toList()

    @Test
    fun theScanFindsAStringAndSkipsAComment() {
        val source = "/* Cairn */ // \"Cairn\"\nval a = \"see https://x // \" + '\"' + \"the Cairn\""
        assertEquals(listOf("\"see https://x // \"", "\"the Cairn\""), literals(source))
    }

    @Test
    fun noStringInTheCodeSaysTheOldName() {
        val sources = listOf("shared/src/commonMain", "shared/src/androidMain", "androidApp/src/main")
            .flatMap { files(it, ".kt") }
        assertTrue(sources.size > 50, "found ${sources.size} files")
        val found = sources.flatMap { f -> literals(f.readText()).filter(old::containsMatchIn).map { "${f.name}: $it" } }
        assertEquals(emptyList(), found)
    }

    @Test
    fun noAndroidResourceSaysTheOldName() {
        val xml = files("androidApp/src/main", ".xml") + files("shared/src/androidMain", ".xml")
        assertTrue(xml.size > 10, "found ${xml.size} files")
        val found = xml.filter { old.containsMatchIn(it.readText().replace(Regex("<!--[\\s\\S]*?-->"), "")) }.map { it.path }
        assertEquals(emptyList(), found)
    }
}
