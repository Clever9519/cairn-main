package com.cairnlabs.core.setup

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.w3c.dom.Element

/**
 * P36.1 F4: folding, unfolding or resizing the window keeps the owner's place in setup. Setup is in memory only
 * (CLAUDE.md rule 2), so its place is kept by not recreating the activity, never by saving anything.
 */
class SetupKeepsItsPlaceSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val android = "http://schemas.android.com/apk/res/android"

    /** Each activity's name to the configuration changes it handles itself, from the source manifest. */
    private fun handled(): Map<String, Set<String>> {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val nodes = factory.newDocumentBuilder().parse(root.resolve("androidApp/src/main/AndroidManifest.xml"))
            .getElementsByTagName("activity")
        return (0 until nodes.length).map { nodes.item(it) as Element }.associate {
            it.getAttributeNS(android, "name") to it.getAttributeNS(android, "configChanges").split('|').toSet()
        }
    }

    private val sizes = setOf("orientation", "screenSize", "smallestScreenSize", "screenLayout", "keyboardHidden", "uiMode")

    @Test
    fun aFoldOrAResizeDoesNotRecreateTheMainWindow() {
        assertEquals(sizes + setOf("density", "keyboard", "navigation", "colorMode"), handled().getValue("app.fl.Main"))
    }

    @Test
    fun theLockedWindowsAreAsTheyWere() {
        for (name in listOf("app.fl.Capture", "app.fl.ScanCapture", "app.fl.RecordCapture")) {
            assertEquals(sizes, handled().getValue(name), name)
        }
    }

    @Test
    fun nothingOfSetupIsSavedToSurviveARecreation() {
        val flow = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/setup/SetupFlow.kt").readText()
        val screens = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui/SetupScreens.kt").readText()
        val main = root.resolve("androidApp/src/main/kotlin/app/fl/Main.kt").readText()
        for (text in listOf(flow, screens)) assertFalse("rememberSaveable" in text || "SaveableStateRegistry" in text)
        assertFalse("onSaveInstanceState" in main)
        assertFalse("onRetainCustomNonConfigurationInstance" in main)
        // Leaving the app still starts setup again: the lock's background signal reaches the flow.
        val app = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/VaultApp.kt").readText()
        assertTrue("host.background { flow.onBackground() }" in app)
    }
}
