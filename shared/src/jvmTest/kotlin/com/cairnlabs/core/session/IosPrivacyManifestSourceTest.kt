package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Apple refuses an app that calls one of these APIs without a reason in its privacy manifest (checked 2026-12-29). */
class IosPrivacyManifestSourceTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "iosApp/project.yml").exists() }
    private val manifest = File(root, "iosApp/Cairn/PrivacyInfo.xcprivacy").readText()

    private val apis = mapOf(
        "FileTimestamp" to listOf(
            "lstat", "fstat", "stat", "fstatat", "getattrlist", "fgetattrlist", "getattrlistbulk", "getattrlistat",
            "NSFileCreationDate", "NSFileModificationDate", "NSURLContentModificationDateKey", "NSURLCreationDateKey",
            "contentModificationDateKey", "creationDateKey", "fileModificationDate",
        ),
        "SystemBootTime" to listOf("systemUptime", "mach_absolute_time"),
        "DiskSpace" to listOf(
            "NSFileSystemFreeSize", "NSFileSystemSize", "systemFreeSize", "systemSize", "statfs", "statvfs", "fstatfs", "fstatvfs",
            "NSURLVolumeAvailableCapacityKey", "NSURLVolumeAvailableCapacityForImportantUsageKey", "NSURLVolumeTotalCapacityKey",
            "NSURLVolumeAvailableCapacityForOpportunisticUsageKey", "volumeAvailableCapacityKey",
            "volumeAvailableCapacityForImportantUsageKey", "volumeTotalCapacityKey",
        ),
        "UserDefaults" to listOf("NSUserDefaults", "UserDefaults", "AppStorage"),
        "ActiveKeyboards" to listOf("activeInputModes"),
    )

    @Test
    fun everyApiThatNeedsAReasonHasOneAndNoOther() {
        val comment = Regex("""/\*.*?\*/|//[^\n]*""", RegexOption.DOT_MATCHES_ALL)
        val code = listOf("iosApp", "shared/src/iosMain", "shared/src/iosLogic")
            .flatMap { File(root, it).walkTopDown().filter { f -> f.extension == "kt" || f.extension == "swift" } }
            .joinToString("\n") { comment.replace(it.readText(), "") }
        val called = apis.filterValues { names -> names.any { Regex("""\b$it\b""").containsMatchIn(code) } }.keys
        val named = Regex("NSPrivacyAccessedAPICategory(\\w+)").findAll(manifest).map { it.groupValues[1] }.toSet()
        assertEquals(called, named)
        assertEquals(setOf("FileTimestamp", "SystemBootTime", "DiskSpace"), called)
    }

    @Test
    fun itSaysNoTrackingAndNothingCollectedAndIsInTheApp() {
        assertTrue(Regex("""<key>NSPrivacyTracking</key>\s*<false/>""").containsMatchIn(manifest))
        assertTrue(Regex("""<key>NSPrivacyCollectedDataTypes</key>\s*<array/>""").containsMatchIn(manifest))
        val project = File(root, "iosApp/project.yml").readText()
        assertTrue(Regex("""- path: Cairn/PrivacyInfo.xcprivacy\s+buildPhase: resources""").containsMatchIn(project))
    }
}
