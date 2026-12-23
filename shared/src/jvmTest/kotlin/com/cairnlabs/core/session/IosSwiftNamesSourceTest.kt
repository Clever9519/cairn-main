package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Build 16 failed on Codemagic: a `private final class PlayerView: UIView` in Photos/VideoPage.swift had the name of the
 * SwiftUI `PlayerView` in Audio/SoundPlayer.swift, and Swift took the other one. No two types declared at the top of a
 * file in the app's target may share a name, whatever their access level.
 */
class IosSwiftNamesSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val app = root.resolve("iosApp/Cairn")

    private val topLevelType = Regex(
        "^(?:@\\w+(?:\\([^)]*\\))?\\s+)*(?:(?:private|fileprivate|internal|public|final|nonisolated)\\s+)*" +
            "(?:class|struct|enum|protocol|actor|typealias)\\s+([A-Za-z_][A-Za-z0-9_]*)",
    )

    @Test
    fun noTwoTopLevelSwiftTypesShareAName() {
        val files = app.walkTopDown().filter { it.extension == "swift" }.toList()
        assertTrue(files.size > 30, "the app's Swift files are found")
        val names = files.flatMap { file ->
            file.readLines().mapNotNull { line -> topLevelType.find(line)?.groupValues?.get(1)?.let { it to file.name } }
        }
        val doubled = names.groupBy({ it.first }, { it.second }).filterValues { it.size > 1 }
        assertEquals(emptyMap(), doubled, "type names declared twice, with the files")
        assertTrue(names.any { it.first == "VideoLayerView" } && names.any { it.first == "PlayerView" })
    }
}
