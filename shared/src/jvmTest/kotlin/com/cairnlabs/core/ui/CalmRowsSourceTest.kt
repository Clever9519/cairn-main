package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P32.16 to P32.18 (plan 2026-12-15-calmer-rows): the Vault tab's state under the titles, and quieter rows. */
class CalmRowsSourceTest {
    private val ui: File = File(
        generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() },
        "shared/src/commonMain/kotlin/com/cairnlabs/core/ui",
    )
    private fun text(name: String) = File(ui, name).readText().replace("\r\n", "\n")

    @Test
    fun theVaultTabsStateIsUnderTheTitle() {
        val row = text("SettingsScreens.kt").substringAfter("for (g in groups) {").substringBefore("\n        }\n")
        assertTrue("detail = state," in row && "detailTone = tone," in row)
        assertTrue("value =" !in row, "nothing sits at the row's end beside the chevron")
    }

    @Test
    fun storageIsADrive() {
        assertTrue("VaultGroup.STORAGE -> VaultIcons.HardDrive" in text("SettingsScreens.kt"))
        // The chip stays only for an item of a kind this version does not know.
        val chip = ui.walkTopDown().filter { it.extension == "kt" && "VaultIcons.Memory" in it.readText() }.map { it.name }.toList()
        assertEquals(listOf("RecentlyDeletedScreen.kt"), chip)
    }

    /** P32.17: orange is for the one thing to do, so a row's icon is neutral unless its colour says something. */
    @Test
    fun aRowsIconIsNeutralUnlessItNamesATone() {
        val row = text("Components.kt").substringAfter("\nfun ListRow(").substringBefore("\n) {")
        assertTrue("tone: Tone = Tone.NEUTRAL," in row)
        val point = text("ProtectionScreens.kt").substringAfter("internal class Point(").substringBefore("\n")
        assertTrue("Tone.NEUTRAL" in point)
        // The Pro star keeps its colour on both of its rows.
        for (name in listOf("ProSheet.kt", "StorageScreen.kt")) {
            assertTrue(Regex("""icon = VaultIcons\.StarFilled,\s+tone = Tone\.INFO,""").containsMatchIn(text(name)), name)
        }
    }

    /** P32.18: the Pro and Trial tag is one shared, neutral piece, so it never looks like a button. */
    @Test
    fun theProTagIsNeutralAndShared() {
        val tag = text("Components.kt").substringAfter("internal fun TitleTag(").substringBefore("\n}\n")
        assertTrue("scheme.surfaceContainerHighest" in tag && "scheme.onSurface," in tag)
        assertTrue("primary" !in tag)
        assertTrue("TitleTag(" in text("GetStarted.kt") && "primaryContainer" !in text("GetStarted.kt"))
    }

    @Test
    fun aFinishedTaskIsNotStruckThrough() {
        assertTrue("LineThrough" !in text("GetStarted.kt"))
    }
}
