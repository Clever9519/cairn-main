package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P36.5: where the moods are used, and where they never are. */
class CatMoodPlacesSourceTest {

    private val main = File("src/commonMain/kotlin/com/cairnlabs/core")
    private val sources = main.walkTopDown().filter { it.extension == "kt" }.associate { it.name to it.readText().replace("\r\n", "\n") }
    private val users = sources.filter { (name, text) -> name != "CatMoods.kt" && name != "Cat.kt" && "CatMood." in text }

    @Test
    fun everyScreenNamesItsMoodOutright() {
        // Decoy equals real: a screen's mood is a fixed name, never chosen by the area, the items or what is typed.
        val fixed = Regex("(CatPose\\.Mood\\((com\\.cairnlabs\\.core\\.ui\\.)?CatMood\\.[A-Z_]+\\)|catPose\\(CatPose\\.\\w+(\\([\\w.]*\\))?, CatMood\\.[A-Z_]+\\))")
        for ((name, text) in users) {
            for (line in text.lines().filter { "CatMood." in it }) {
                assertEquals(line.split("CatMood.").size - 1, fixed.findAll(line).count(), "$name: $line")
            }
        }
        for (word in listOf("decoy", "duress", "digits", "pinPad", "patternPad")) {
            assertFalse(sources.getValue("CatMoods.kt").contains(word, ignoreCase = true), word)
        }
    }

    @Test
    fun noneBeforeUnlockNoneUnderADisguiseNoneInNotifications() {
        // The unlock and setup screens are the ones a disguise covers; no mood is on them or in Android's code. P36.10:
        // the new onboarding has the approved prototype's moods, each drawn only in the app's own look.
        assertEquals(
            listOf(
                "AlbumScreens.kt", "BackupEmber.kt", "EmberComponents.kt", "FileScreens.kt", "GalleryFind.kt", "GalleryScreen.kt", "GetStarted.kt",
                "HistoryScreens.kt", "JournalScreens.kt", "OnboardingEmber.kt", "ProSheet.kt", "RecentlyDeletedScreen.kt", "SettingsScreens.kt",
                "StartPages.kt", "StorageScreen.kt", "TrialEnd.kt",
            ),
            users.keys.sorted(),
        )
        for (name in listOf("OnboardingEmber.kt", "StartPages.kt")) {
            for (line in users.getValue(name).lines().filter { "CatMood." in it }) assertTrue("if (look.showCat" in line, "$name: $line")
        }
        val android = File("src/androidMain").walkTopDown().plus(File("../androidApp/src/main").walkTopDown())
        assertTrue(android.filter { it.extension == "kt" }.none { "CatMood" in it.readText() || "CatPose" in it.readText() })
    }

    @Test
    fun theOriginalLookKeepsItsPoses() {
        assertTrue("if (emberUi()) CatPose.Mood(mood) else old" in sources.getValue("CatMoods.kt"))
    }
}
