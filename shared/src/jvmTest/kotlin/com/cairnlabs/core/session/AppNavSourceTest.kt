package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P33.7, read as text: the navigation left `VaultApp.kt` for the plain shared model `AppNav.kt`, which both phones use,
 * and the Swift bridge's two halves are in place (this PC cannot compile Swift; Codemagic's simulator run checks it).
 */
class AppNavSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")
    private fun text(file: File) = file.readText().replace("\r\n", "\n")

    @Test
    fun vaultAppKeepsNoNavigationStateOfItsOwn() {
        val app = text(main.resolve("VaultApp.kt"))
        val content = app.substringAfter("private fun VaultAppContent(").substringBefore("private fun FingerprintScope(")
        // Only the two system-bar answers stay with the Compose screens; they are Android's look, not navigation.
        val states = Regex("var (\\w+) by remember \\{ mutableStateOf").findAll(content).map { it.groupValues[1] }.toList()
        assertEquals(listOf("darkOverlay", "welcomeUp"), states)
        assertFalse("addLockListener" in content, "the model hears the locks")
        assertFalse("fun opened(" in app || "fun upgrade(" in app, "what follows an unlock is the model's")
        // P33.9: the iPhone passes the navigation its SwiftUI screens share; Android gets its own, as before.
        assertTrue("remember(host, nav) { nav ?: AppNav(AppNavHost.forHost(host)) }" in app)
    }

    @Test
    fun theModelIsPlainSharedKotlin() {
        val nav = text(main.resolve("AppNav.kt"))
        val imports = nav.lines().filter { it.startsWith("import ") }
        assertTrue(imports.all { it.startsWith("import androidx.compose.runtime.") || it.startsWith("import com.cairnlabs.core.") }, "$imports")
        assertFalse("@Composable" in nav)
        val model = nav.substringAfter("class AppNav(").substringBefore("enum class Page")
        assertFalse(Regex("\\bAppHost\\b").containsMatchIn(model), "the model knows the host only through AppNavHost")
        assertTrue("class AppNav(private val host: AppNavHost)" in nav)
    }

    @Test
    fun theBridgeSaysOnlyThatSomethingChanged() {
        val common = text(main.resolve("bridge/StateWatch.kt"))
        assertTrue("Snapshot.registerApplyObserver" in common && "Snapshot.observe(" in common)
        val ios = text(root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core/bridge/SwiftWatch.kt"))
        assertTrue("class SwiftWatch(read: () -> Any?, changed: () -> Unit)" in ios, "Swift gets no value through it")
        assertTrue("dispatch_get_main_queue()" in ios && "Snapshot.sendApplyNotifications()" in ios)
        val swift = text(root.resolve("iosApp/Cairn/KotlinWatch.swift"))
        assertTrue("@MainActor\n@Observable\nfinal class KotlinWatch" in swift)
        assertTrue("SwiftWatch(read: read, changed:" in swift && "[weak self]" in swift && "watch?.close()" in swift)
        // The debug page's check: started before the key checks, read when they answer, printed before AUTO DONE.
        val page = text(root.resolve("iosApp/Cairn/DebugCheckView.swift"))
        val run = page.substringAfter("func runChecks(").substringBefore("private func startBridgeCheck")
        assertTrue(run.indexOf("startBridgeCheck()") in 0 until run.indexOf("runKeyChecks"))
        assertTrue("lines + [self.finishBridgeCheck(id: lines.count)]" in run)
    }
}
