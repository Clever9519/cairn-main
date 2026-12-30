package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P33.24 part 5: the recorder's buttons, the Files filter and the crop screen on iPhone, read as text. */
class IosPlainScreensSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val app = root.resolve("iosApp/Cairn")

    private fun swift(path: String): String {
        val noBlock = app.resolve(path).readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    @Test
    fun theRecorderStopsWithARoundButtonThatKeepsItsPlaceWhileSaving() {
        val page = swift("Audio/RecorderScreen.swift")
        assertTrue("Button { recorder.stop() }" in page)
        assertTrue(".accessibilityLabel(T.STOP_AND_SAVE)" in page)
        assertTrue(".accessibilityLabel(paused ? T.RESUME : T.PAUSE)" in page)
        assertTrue(".contentTransition(.symbolEffect(.replace))" in page)
        assertTrue("if sealing || recorder.active {" in page && ".disabled(sealing)" in page)
        assertTrue("if recorder.active { askDiscard = true } else { dismiss() }" in page, "close still asks")
        assertFalse("MainButton(title: T.STOP_AND_SAVE)" in page)
    }

    @Test
    fun filesAreFilteredFromAMenuAndSayWhatIsOn() {
        val page = swift("Files/FilesScreen.swift")
        assertFalse("private var chips" in page)
        assertTrue("FilterMenu(tab: tab, watch: watch)" in page)
        val menu = page.substringAfter("private struct FilterMenu").substringBefore("struct FileMenu")
        assertTrue("let _ = watch.tick" in menu, "a toolbar does not follow its page")
        assertTrue("tab.selectChip(index: Int32(\$0))" in menu && ".pickerStyle(.inline)" in menu)
        assertTrue("Toggle(\"Favourites Only\"" in menu && "tab.setFavouritesOnly(on: \$0)" in menu)
        assertTrue(".accessibilityValue(" in menu)
        assertTrue("\"\\(kind) only\"" in page && "\"Favourites only\"" in page)
    }

    @Test
    fun cropHasOneBarAndTurnsWithoutMovingUnderReduceMotion() {
        val page = swift("Photos/EditScreen.swift")
        assertTrue(".modifier(GlassBar())" in page)
        for (call in listOf("editor.rotateRight()", "editor.selectAspect(index:", "editor.reset()")) assertTrue(call in page, call)
        assertTrue(".disabled(!changed)" in page, "Reset is grey with nothing to reset")
        assertTrue("accessibilityReduceMotion" in page)
        assertTrue("reduceMotion ? 0 : Double(behind)" in page)
        assertTrue("reduceMotion || behind % 180 == 0 ? 1" in page)
        assertTrue("withAnimation(.easeInOut(duration: 0.3))" in page)
        assertTrue("CropThirds(crop: crop)" in page && "CropBrackets(crop: crop)" in page)
    }
}
