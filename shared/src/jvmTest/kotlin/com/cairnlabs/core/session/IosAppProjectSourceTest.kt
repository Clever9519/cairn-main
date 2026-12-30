package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P33.0b plan §2: the empty iPhone app's project files, read as text (this PC cannot run XcodeGen or compile Swift).
 * - test builds are `com.cairnlabs.app.dev`, never the store id (the free test Apple ID must not claim it);
 * - Info.plist asks for Face ID only: no camera, microphone, photos, location, network or background keys;
 * - no entitlements, so no iCloud, App Groups or Keychain sharing;
 * - the debug check page exists only in Debug builds, and the app's own Swift files use no CryptoKit or Keychain calls
 *   (those stay in CairnKeys and Kotlin);
 * - the Codemagic `ios-app` workflow starts only by hand, holds no secrets and signs nothing.
 */
class IosAppProjectSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val app = root.resolve("iosApp")
    private val project by lazy { app.resolve("project.yml").readText() }
    private val plist by lazy { app.resolve("Cairn/Info.plist").readText() }

    /** Swift without comments (`/* */` and `//`). */
    private fun code(file: File): String {
        val noBlock = file.readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    @Test
    fun testBuildsUseTheDevIdNeverTheStoreId() {
        val ids = Regex("PRODUCT_BUNDLE_IDENTIFIER:\\s*(\\S+)").findAll(project).map { it.groupValues[1] }.toList()
        assertEquals(listOf("com.cairnlabs.app.dev"), ids)
        assertTrue("Cairn Dev" in plist)
    }

    @Test
    fun infoPlistAsksForFaceIdCameraAndMicrophoneOnly() {
        val usage = Regex("<key>(NS\\w+UsageDescription)</key>").findAll(plist).map { it.groupValues[1] }.toList()
        // P33.11 added the camera and the microphone. Never the photo library: Apple's picker needs no permission.
        assertEquals(listOf("NSCameraUsageDescription", "NSFaceIDUsageDescription", "NSMicrophoneUsageDescription"), usage)
        for (key in listOf("NSAppTransportSecurity", "NSBonjourServices", "UIFileSharingEnabled",
            "LSSupportsOpeningDocumentsInPlace", "NSUbiquitousContainers")) {
            assertFalse(key in plist, key)
        }
        // P33.14a (Owner, choice 4): background time for the automatic backup, and no other background mode.
        val modes = plist.substringAfter("<key>UIBackgroundModes</key>").substringBefore("</array>")
        assertEquals(listOf("processing"), Regex("<string>(.*?)</string>").findAll(modes).map { it.groupValues[1] }.toList())
        val tasks = plist.substringAfter("<key>BGTaskSchedulerPermittedIdentifiers</key>").substringBefore("</array>")
        // Build 22: Google Drive's runs have their own, since they need a network.
        assertEquals(listOf("\$(PRODUCT_BUNDLE_IDENTIFIER).backup", "\$(PRODUCT_BUNDLE_IDENTIFIER).drive"), Regex("<string>(.*?)</string>").findAll(tasks).map { it.groupValues[1] }.toList())
        assertTrue("\"BackgroundTasks\"" in project)
    }

    @Test
    fun noEntitlements() {
        assertFalse(app.walkTopDown().any { it.extension == "entitlements" })
        assertTrue(Regex("CODE_SIGN_ENTITLEMENTS:\\s*\"\"").containsMatchIn(project))
        assertFalse("com.apple.developer" in project)
    }

    @Test
    fun debugPageOnlyInDebugBuilds() {
        val page = app.resolve("Cairn/DebugCheckView.swift").readText().trim()
        val firstCode = page.lines().first { it.isNotBlank() && !it.trimStart().startsWith("//") }
        assertEquals("#if DEBUG", firstCode.trim())
        assertEquals("#endif", page.lines().last { it.isNotBlank() }.trim().substringBefore("//").trim())
        // Any other Swift file names the page only inside #if DEBUG.
        for (file in app.resolve("Cairn").listFiles()!!.filter { it.extension == "swift" && it.name != "DebugCheckView.swift" }) {
            var depth = 0
            for (line in code(file).lines()) {
                val t = line.trim()
                if (t.startsWith("#if DEBUG")) depth++ else if (depth > 0 && t.startsWith("#endif")) depth--
                if ("DebugCheckView" in t || "IosDebugCheck" in t) assertTrue(depth > 0, "${file.name}: $t")
            }
        }
    }

    /**
     * P33.6: today's Compose screens are for testing only. Swift asks for them only inside `#if DEBUG`, so a Release
     * build never shows them; Compose needs the frame-rate key, and the pickers need no usage key.
     */
    @Test
    fun composeScreensOnlyInDebugBuilds() {
        var reached = 0
        for (file in app.resolve("Cairn").listFiles()!!.filter { it.extension == "swift" }) {
            var depth = 0
            for (line in code(file).lines()) {
                val t = line.trim()
                if (t.startsWith("#if DEBUG")) depth++ else if (depth > 0 && t.startsWith("#endif")) depth--
                if ("contentController" in t) {
                    assertTrue(depth > 0, "${file.name}: $t")
                    reached++
                }
            }
        }
        assertEquals(1, reached)
        assertTrue(Regex("<key>CADisableMinimumFrameDurationOnPhone</key>\\s*<true/>").containsMatchIn(plist))
        for (framework in listOf("PhotosUI", "ImageIO", "UniformTypeIdentifiers", "CoreML")) {
            assertTrue(Regex("- \"-framework\"\\s*\n\\s*- \"$framework\"").containsMatchIn(project), framework)
        }
    }

    @Test
    fun appSwiftLeavesCryptoAndKeychainToTheirOwnCode() {
        // P33.8: the design foundation's folder too.
        val files = app.resolve("Cairn").walkTopDown().filter { it.extension == "swift" && it.name != "KeysBridge.swift" }.toList()
        assertTrue(files.any { it.parentFile.name == "Design" }, "$files")
        assertTrue(files.size >= 3, "$files")
        for (file in files) {
            val swift = code(file)
            for (banned in listOf("import CryptoKit", "SecItem", "rawRepresentation", "UserDefaults", "NSUserActivity",
                "URLSession", "os_log", "Logger(", "print(")) {
                assertFalse(banned in swift, "${file.name}: $banned")
            }
        }
    }

    /**
     * Every public Kotlin name lands in the framework's Objective-C header, where a C macro of the same name breaks it
     * (Codemagic run, 2026-12-16: `ScanSaver.NAME_MAX` against `sys/syslimits.h`). `DEBUG` is passed as `-D DEBUG=1`.
     */
    @Test
    fun noPublicKotlinNameIsACMacro() {
        val macros = setOf("NAME_MAX", "PATH_MAX", "ARG_MAX", "LINE_MAX", "OPEN_MAX", "CHILD_MAX", "LINK_MAX", "PIPE_BUF",
            "INT_MAX", "INT_MIN", "UINT_MAX", "LONG_MAX", "LONG_MIN", "SIZE_MAX", "CHAR_BIT", "INT32_MAX", "INT64_MAX",
            "UINT8_MAX", "UINT16_MAX", "UINT32_MAX", "UINT64_MAX", "BUFSIZ", "EOF", "FILENAME_MAX", "TMP_MAX", "RAND_MAX",
            "EXIT_SUCCESS", "EXIT_FAILURE", "CLOCKS_PER_SEC", "NSEC_PER_SEC", "USEC_PER_SEC", "NSEC_PER_MSEC",
            "PAGE_SIZE", "MAXPATHLEN", "NGROUPS_MAX", "INFINITY", "NAN", "DEBUG", "NULL", "YES", "NO", "TRUE", "FALSE",
            "nil", "Nil", "errno", "stdin", "stdout", "stderr")
        val declared = Regex("^\\s*(?:@\\w+\\s+)*(?!private|internal)(?:public\\s+)?(?:const\\s+)?(?:val|var|fun)\\s+(\\w+)")
        val dirs = listOf("commonMain", "iosMain", "iosLogic").map { root.resolve("shared/src/$it") }
        val found = dirs.flatMap { dir ->
            dir.walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
                file.readLines().mapNotNull { line -> declared.find(line)?.groupValues?.get(1)?.takeIf { it in macros }?.let { "${file.name}: $it" } }
            }
        }
        assertEquals(emptyList(), found)
    }

    /**
     * Swift gives up on a view with a long `+` chain of words in it, or one with choices in it (Codemagic build 14,
     * `AudioScreen`): "unable to type-check this expression in reasonable time". Use `\(...)` or build the words in steps.
     */
    @Test
    fun swiftWordsAreNotLongPlusChains() {
        val found = app.resolve("Cairn").walkTopDown().filter { it.extension == "swift" }.flatMap { file ->
            code(file).lines().map { it.trim() }.filter { line ->
                val bare = Regex("\"(?:\\\\.|[^\"\\\\])*\"").replace(line, "\"\"")
                val joins = Regex(" \\+ ").findAll(bare).count()
                "\"\"" in bare && (joins >= 3 || joins >= 1 && " ? " in bare)
            }.map { "${file.name}: $it" }
        }.toList()
        assertEquals(emptyList(), found)
    }

    @Test
    fun codemagicAppWorkflowIsByHandUnsignedAndSecretFree() {
        val yaml = root.resolve("codemagic.yaml").readText()
        val start = yaml.indexOf("\n  ios-app:")
        assertTrue(start >= 0)
        val next = Regex("\n  [\\w-]+:\n").find(yaml, start + 1)?.range?.first ?: yaml.length
        val workflow = yaml.substring(start, next)
        for (banned in listOf("triggering:", "integrations:", "publishing:", "code_signing", "ios_signing", "groups:",
            "app_store_connect")) {
            assertFalse(banned in workflow, banned)
        }
        assertTrue("CODE_SIGNING_ALLOWED=NO" in workflow)
        assertTrue("Cairn-dev.ipa" in workflow)
    }

    /**
     * The optimised framework for the iPhone has to fit the build Mac's 8 GB: the optimiser step that alone needs about 6.5 GB is
     * left out, for that framework only, and the Java heap shrinks once the compiler works outside it.
     */
    @Test
    fun theOptimisedFrameworkFitsTheBuildMac() {
        val framework = root.resolve("shared/build.gradle.kts").readText().substringAfter("target.binaries.framework {").substringBefore("sourceSets {")
        val release = framework.substringAfter("if (buildType == org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType.RELEASE) {", "")
        assertTrue("-Xdisable-phases=RemoveRedundantCallsToStaticInitializersPhase" in release)
        val link = root.resolve("codemagic.yaml").readText().substringAfter("\n  ios-app:\n").lines().single { ":shared:linkReleaseFrameworkIosArm64" in it }
        for (setting in listOf("-Xmx6g", "-XX:G1PeriodicGCInterval=", "-XX:MaxHeapFreeRatio=")) assertTrue(setting in link, setting)
    }
}
