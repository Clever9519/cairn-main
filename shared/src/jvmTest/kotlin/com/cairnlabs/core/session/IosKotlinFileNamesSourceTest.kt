package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A top-level Kotlin name reaches Swift as `<File>Kt.<name>`. Moved to another file of the same package, Kotlin still compiles
 * and Swift does not (2026-12-29: `TRY_AGAIN` left FirstRunWords.kt with the merge from Android). Read as text here, since
 * Swift is only compiled on the Mac.
 */
class IosKotlinFileNamesSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    private fun code(file: File): String = file.readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        .lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }

    @Test
    fun everyTopLevelNameIsInTheFileSwiftNames() {
        val kotlin = listOf("commonMain", "iosMain", "iosLogic")
            .flatMap { root.resolve("shared/src/$it/kotlin").walk().filter { f -> f.extension == "kt" }.toList() }
            .groupBy { it.nameWithoutExtension.replace(".ios", "_ios") }
        val used = root.resolve("iosApp").walk().filter { it.extension == "swift" }
            .flatMap { file -> Regex("\\b([A-Z]\\w*)Kt\\.(\\w+)").findAll(code(file)).map { Triple(file.name, it.groupValues[1], it.groupValues[2]) } }
            .toList()
        assertTrue(used.size > 50, "only ${used.size} found")
        val gone = used.filter { (_, file, name) ->
            kotlin[file].orEmpty().none { declares(code(it), name) }
        }
        assertEquals(emptyList(), gone.map { (swift, file, name) -> "$swift: ${file}Kt.$name" }.distinct())
    }

    /** At the left edge, so not inside a class or an object; private ones do not count. */
    private fun declares(kotlin: String, name: String): Boolean =
        Regex("^(?!private )(?:(?:public|const|inline|suspend|expect|actual|lateinit) )*(?:fun|val|var) (?:<[^>]*> )?(?:[\\w<>?.]+\\.)?$name\\b", RegexOption.MULTILINE)
            .containsMatchIn(kotlin)
}
