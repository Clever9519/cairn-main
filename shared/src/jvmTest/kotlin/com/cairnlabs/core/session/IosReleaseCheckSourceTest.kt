package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Owner, 2026-12-30: an App Store build stops while `COVER_WHILE_RECORDING` is off (`tools/ios_release_check.sh`), and
 * his test builds don't. Xcode runs the check before every build of the app.
 */
class IosReleaseCheckSourceTest {
    private val root = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val script = root.resolve("tools/ios_release_check.sh")
    private val switchPath = "shared/src/iosMain/kotlin/com/cairnlabs/core/session/IosStartup.kt"
    private val offLine = "internal const val COVER_WHILE_RECORDING = false"
    private val onLine = "internal const val COVER_WHILE_RECORDING = true"

    @Test
    fun theSwitchIsWhereTheCheckLooks() {
        val lines = root.resolve(switchPath).readLines()
        assertEquals(1, lines.count { it == offLine || it == onLine }, "the check reads this one line")
        assertTrue(switchPath in script.readText())
        assertTrue("if (COVER_WHILE_RECORDING) captureWatch = IosCaptureWatch(scene)" in lines.joinToString("\n"), "the switch is what puts the cover up")
    }

    @Test
    fun xcodeRunsItBeforeEveryBuildOfTheApp() {
        val app = root.resolve("iosApp/project.yml").readText().substringAfter("\n  Cairn:\n").substringBefore("\n  CairnUITests:\n")
        val scripts = app.substringAfter("\n    preBuildScripts:\n").substringBefore("\n    settings:\n")
        assertTrue("script: sh \"\$SRCROOT/../tools/ios_release_check.sh\"" in scripts)
        assertTrue("basedOnDependencyAnalysis: false" in scripts, "at every build, not only when a file changed")
        assertTrue("ENABLE_USER_SCRIPT_SANDBOXING: NO" in app, "it reads a file outside the project's folder")
    }

    /** One that signs, uploads or archives has to run the check by name, before Xcode starts. */
    @Test
    fun aWorkflowForTheStoreRunsItFirst() {
        assertEquals(emptyList(), unchecked(root.resolve("codemagic.yaml").readText()))
        val store = "workflows:\n  ios-app:\n    scripts: xcodebuild build -configuration Debug\n  ios-store:\n    scripts: |\n"
        val archive = "      xcodebuild archive -scheme Cairn\n"
        val check = "      tools/ios_release_check.sh release\n"
        assertEquals(listOf("ios-store"), unchecked(store + archive))
        assertEquals(listOf("ios-store"), unchecked(store + archive + check), "too late")
        assertEquals(listOf("ios-store"), unchecked("$store      # tools/ios_release_check.sh release\n$archive"), "a comment")
        assertEquals(emptyList(), unchecked(store + check + archive))
        assertEquals(listOf("ios-store"), unchecked("$store      xcode-project build-ipa\n    publishing:\n      app_store_connect:\n"))
    }

    /** The workflows that can make a build for the App Store and don't run the check before Xcode. */
    private fun unchecked(yaml: String): List<String> {
        val text = yaml.lines().filterNot { it.trimStart().startsWith("#") }.joinToString("\n")
        val signs = Regex("app_store_connect|build-ipa|\\barchive\\b|-configuration Release|ios_signing")
        return text.substringAfter("workflows:\n").split(Regex("(?m)^(?=  [A-Za-z][\\w-]*:)")).filter { flow ->
            val xcode = Regex("xcodebuild (?!-version|-list)|xcode-project").find(flow)?.range?.first ?: Int.MAX_VALUE
            signs.containsMatchIn(flow) && flow.indexOf("tools/ios_release_check.sh release") !in 0 until xcode
        }.map { it.trim().substringBefore(":") }
    }

    @Test
    fun onlyATestBuildPassesWhileItIsOff() {
        val dev = "com.cairnlabs.app.dev"
        val store = "com.cairnlabs.app"
        assertEquals(0, run(offLine, "Debug", dev, "build"), "Owner's test build")
        assertEquals(1, run(offLine, "Release", dev, "build"))
        assertEquals(1, run(offLine, "Debug", store, "build"))
        assertEquals(1, run(offLine, "Debug", dev, "install"), "an archive")
        assertEquals(1, run(offLine, null, null, null), "nothing known about the build")
        assertEquals(1, run(offLine, "Debug", dev, "build", "release"), "asked for by a workflow")
        assertEquals(1, run("// $onLine\n$offLine", "Release", store, "install"), "a comment is no switch")
        for (build in listOf("Debug" to dev, "Release" to store)) assertEquals(0, run(onLine, build.first, build.second, "install"))
        assertEquals(0, run(onLine, "Release", store, "install", "release"))
    }

    /** The real script, over a copy of the switch as [switch]. Windows runs it through Git's `sh`. */
    private fun run(switch: String, configuration: String?, id: String?, action: String?, vararg args: String): Int {
        val here = kotlin.io.path.createTempDirectory("release-check").toFile()
        try {
            val copy = here.resolve("tools/ios_release_check.sh").apply { parentFile.mkdirs() }
            copy.writeText(script.readText().replace("\r\n", "\n"))
            here.resolve(switchPath).apply { parentFile.mkdirs() }.writeText("package x\n\n$switch\n")
            val process = ProcessBuilder(listOf(shell, "tools/ios_release_check.sh") + args).directory(here).redirectErrorStream(true)
            process.environment().apply {
                for ((name, value) in listOf("CONFIGURATION" to configuration, "PRODUCT_BUNDLE_IDENTIFIER" to id, "ACTION" to action)) {
                    if (value == null) remove(name) else put(name, value)
                }
            }
            val started = process.start()
            val said = started.inputStream.bufferedReader().readText()
            val code = started.waitFor()
            if (code != 0) assertTrue("error: " in said && "COVER_WHILE_RECORDING" in said, said)
            return code
        } finally {
            here.deleteRecursively()
        }
    }

    private val shell: String = listOf("C:/Program Files/Git/bin/sh.exe", "/bin/sh").firstOrNull { File(it).exists() } ?: "sh"
}
