package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Kotlin gives Swift a function whose first word is alloc, copy, mutableCopy, new or init under another name: `copyLine`
 * is `doCopyLine` there. A Swift line that calls the Kotlin name reads well, passes every test here and doesn't compile
 * on the Mac (build 9's `copyToPhone`, and `copyLine` found by reading on 2026-12-29).
 */
class IosKotlinNamesInSwiftSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    private fun code(file: File) = file.readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        .lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }

    @Test
    fun swiftCallsNoKotlinFunctionByANameItDoesNotGet() {
        val changed = Regex("fun (?:<[^>]+> )?(?:[\\w.]+\\.)?((?:alloc|copy|mutableCopy|new|init)[A-Z0-9_]\\w*)\\(")
        val names = listOf("commonMain", "iosLogic", "iosMain").flatMap { set ->
            root.resolve("shared/src/$set/kotlin").walkTopDown().filter { it.extension == "kt" }.flatMap { f -> changed.findAll(code(f)).map { it.groupValues[1] } }
        }.toSet()
        assertTrue("copyToPhone" in names, "the search finds Kotlin's functions")
        val calls = root.resolve("iosApp/Cairn").walkTopDown().filter { it.extension == "swift" }.flatMap { f ->
            val text = code(f)
            Regex("\\.(\\w+)\\(").findAll(text).map { it.groupValues[1] }.filter { it in names }.map { "${f.name}: .$it(" }
        }.toList()
        assertEquals(emptyList(), calls, "Swift knows these as \"do\" and the name with a capital: rename the function in Kotlin")
        assertTrue("doCopyToPhone(" in code(root.resolve("iosApp/Cairn/Photos/ShareFlow.swift")) || root.resolve("iosApp/Cairn").walkTopDown().any { it.extension == "swift" && "doCopyToPhone(" in it.readText() })
    }
}
