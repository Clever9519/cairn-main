package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** docs/PLAN_CLOUD_3.md: where the app holds [CloudParts], and what goes through it. The code read as text. */
class CloudWiringSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private fun source(path: String) = root.resolve("shared/src/$path").readText().replace("\r\n", "\n")
    private val app = source("commonMain/kotlin/com/cairnlabs/core/VaultApp.kt")

    @Test
    fun withTheSwitchOffThereIsNoneOfIt() {
        val made = source("androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").substringAfter("override fun openCloud(").substringBefore("\n    }\n")
        assertEquals("if (!com.cairnlabs.core.backup.auto.CLOUD_ITEMS) return onReady(null)", made.lines()[1].trim())
        assertEquals(1, app.split("host.openCloud(").size - 1)
    }

    @Test
    fun aLockAndTheEndOfTheScreenCloseIt() {
        val locked = app.substringAfter("    fun locked() {\n        model.locked()").substringBefore("\n    }")
        assertTrue("endCloud()" in locked)
        val end = app.substringAfter("    fun endCloud() {").substringBefore("\n    }")
        assertTrue("cloud?.close()" in end && "cloud = null" in end)
        assertTrue("            leaveCloud()\n            files.dispose()" in app)
        assertTrue("if (made == null || gone || vault.isLocked) {\n            made?.close()" in app, "one that is ready too late")
    }

    @Test
    fun aShareAndASaveWaitForTheFiles() {
        for (use in listOf("share.start(ready, chosen)", "host.exportFile(vault, item) { outcome ->")) {
            for (before in app.split(use).dropLast(1)) assertTrue("withFiles(" in before.takeLast(250), use)
        }
        assertEquals(1, app.split("share.start(").size - 1)
    }
}
