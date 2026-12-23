package com.cairnlabs.core.backup

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P12.3c case 1.6: the Android wiring, read as text (it cannot run on a JVM). The app's restore passes the wall
 * clock, so passed timers are moved inside the restore; nothing moves them later from memory.
 */
class RestoreTimersSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    private fun code(path: String): String {
        val noBlock = root.resolve(path).readText().replace(Regex("/\\*.*?\\*/",RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    @Test
    fun theAppsRestoreGivesTheClock() {
        val host = code("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt")
        val flow = host.substringAfter("override fun newRestoreFlow(").substringBefore("private val restorePermit")
        assertTrue(flow.contains("now = System::currentTimeMillis"))
    }

    @Test
    fun noPostponeIsLeftForAfterTheRestore() {
        val app = code("shared/src/commonMain/kotlin/com/cairnlabs/core/VaultApp.kt")
        // P33.7: what follows a restore moved into the shared navigation model.
        val nav = code("shared/src/commonMain/kotlin/com/cairnlabs/core/AppNav.kt")
        assertFalse(app.contains("postponeTimersAfterRestore") || nav.contains("postponeTimersAfterRestore"))
        assertTrue(nav.contains("result.postponedTimers"))
    }
}
