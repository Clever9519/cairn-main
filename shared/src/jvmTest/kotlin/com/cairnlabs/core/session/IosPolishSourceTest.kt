package com.cairnlabs.core.session

import com.cairnlabs.core.ui.IphoneSmartWords
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The points of the last design check of the iPhone app (2026-12-29) that a reader of the source can hold. */
class IosPolishSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    private fun code(path: String): String {
        val noBlock = root.resolve(path).readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
    }

    private fun swift(path: String) = code("iosApp/Cairn/$path")

    /**
     * The height stands on what is inside the button's label: outside the button it does not widen what takes a tap. 44
     * points; 30 where the button's style adds its own padding (.bordered, .glass), which makes it 44.
     */
    @Test
    fun aTextButtonsTapAreaIsInsideItsLabel() {
        val padded = setOf("Smart/CategoriesPage.swift", "Find/SmartDownloadsPage.swift", "Photos/ViewerScreen.swift", "Photos/MemoriesViews.swift")
        val files = mapOf(
            "Search/SearchResultsView.swift" to 5, "Vault/SimilarSection.swift" to 1, "Audio/SpokenWords.swift" to 1,
            "Audio/RecordingDetail.swift" to 2, "Audio/AudioScreen.swift" to 1, "Smart/CategoriesPage.swift" to 1,
            "Find/SmartDownloadsPage.swift" to 1, "Photos/PhotosScreen.swift" to 1, "Photos/ViewerScreen.swift" to 1,
            "Photos/MemoriesViews.swift" to 1,
        )
        for ((file, least) in files) {
            val height = if (file in padded) 30 else 44
            val inside = Regex("(Text|Label)\\([^\\n]*\\)[^\\n]*(\\n\\s*)?\\.frame\\([^\\n]*minHeight: $height\\)\\.contentShape\\(\\.rect\\)")
            val found = inside.findAll(swift(file)).count()
            assertTrue(found >= least, "$file: $found labels with their own $height points, $least expected")
        }
    }

    @Test
    fun aTypedNameIsNotLostByASwipeDown() {
        assertTrue(".interactiveDismissDisabled(!box.typed.isEmpty)" in swift("Photos/WhoViews.swift"))
        val corrections = swift("Find/SmartCorrections.swift")
        assertTrue(".interactiveDismissDisabled(name != started)" in corrections)
        assertTrue(".onDisappear { started = \"\" }" in corrections, "what it started with is let go too")
        assertTrue(".interactiveDismissDisabled(name != (people.nameOf(key: key) ?? \"\"))" in swift("Smart/PeoplePage.swift"))
    }

    /** VoiceOver hears the notice as it appears, never from a bar that has gone, and no time limit runs under it. */
    @Test
    fun aNoticeIsSaidAndWaitsForVoiceOver() {
        for (file in listOf("Photos/PhotosScreen.swift", "Photos/WhoViews.swift")) {
            val task = swift(file).substringAfter("-\\(voiceOver)\") {").substringBefore("Task.sleep")
            val gone = task.indexOf("!Task.isCancelled")
            val said = task.indexOf("AccessibilityNotification.Announcement(text).post()")
            assertTrue(gone >= 0 && gone < said, "$file: nothing is said for a bar that is gone")
            assertTrue(task.indexOf("guard !voiceOver else { return }") > said, "$file: no time limit with VoiceOver")
        }
    }

    @Test
    fun noFaceAndNoPhotoLiesOnTheFold() {
        val people = swift("Smart/PeoplePage.swift")
        assertTrue("widthClass == .regular && !alone" in people)
        assertTrue("textSize.isAccessibilitySize ? 2 : 4" in people)
        assertTrue("count: 6)" in swift("Find/SmartThumbSheet.swift"))
    }

    @Test
    fun theNameIsSmartSearchOnTheIphone() {
        assertEquals("Smart Search: photos, words, notes", IphoneSmartWords.searchHint(emptyList()))
        assertEquals("Smart Search needs these to work offline.", IphoneSmartWords.DOWNLOADS_INTRO)
        assertEquals("made by Smart Search", IphoneSmartWords.MADE_BY)
        assertEquals("Smart Search", IphoneSmartWords.SMART_SEARCH)
        assertTrue("IphoneSmartWords.MADE_BY" in code("shared/src/iosMain/kotlin/com/cairnlabs/core/session/IosFolders.kt"))
    }

    @Test
    fun oneActionHasOneName() {
        val who = code("shared/src/iosLogic/kotlin/com/cairnlabs/core/session/WhoPage.kt")
        assertTrue("IphoneSmartWords.THIS_ISNT} \$it" in who)
        assertFalse("CorrectionText::notPerson" in who)
        assertEquals("Who Is This?", IphoneSmartWords.NAME_NEW)
    }

    @Test
    fun memoriesDoNotRunUnderVoiceOverAndASimilarPhotoNeverStaysBlack() {
        val memories = swift("Photos/MemoriesViews.swift")
        assertTrue("!reduceMotion && !voiceOver && scenePhase == .active" in memories)
        assertTrue("if !reduceMotion && !voiceOver {" in memories, "no Pause where nothing runs")
        val similar = swift("Vault/SimilarSection.swift")
        assertTrue("Text(W.NOT_SHOWN)" in similar)
        assertTrue("ProgressView()" in similar.substringAfter("struct SimilarPreview"))
    }
}
