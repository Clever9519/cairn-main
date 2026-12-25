package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P33.22: the iPhone's PIN circles, Get Started card and empty pages, read as text (this PC cannot compile Swift).
 */
class IosEmptyAndGuideSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val app = root.resolve("iosApp/Cairn")

    private fun code(file: File): String {
        val noBlock = file.readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private fun swift(name: String) = code(app.resolve(name))

    @Test
    fun onlyChoosingAPinShowsThePlusAndTheUnlockScreenKeepsItsDots() {
        val page = swift("Screens/NewSecretPage.swift")
        val repeat = page.substringAfter("if confirming {").substringBefore("} else {")
        assertTrue("PinDots(count:" in repeat && "NewPinDots" !in repeat)
        assertTrue("circles: Int(model.pinCircles), plus: model.pinPlus" in page)
        for (file in app.walk().filter { it.extension == "swift" && it.name !in setOf("NewSecretPage.swift", "Pads.swift") }) {
            assertFalse("NewPinDots" in code(file), file.name)
        }
        assertTrue("PinDots(count: Int(pin.length), error: pin.showError, least:" in swift("Screens/UnlockView.swift"))
        val dots = swift("Screens/Pads.swift").substringAfter("struct NewPinDots").substringBefore("struct PinPadView")
        assertTrue(".accessibilityElement(children: .ignore)" in dots && "digits entered" in dots)
    }

    @Test
    fun theCardSaysWhenItIsSeenAndLeavesTheTimingToKotlin() {
        val card = swift("Photos/GetStartedCard.swift")
        assertTrue("Watched(watch) {" in card)
        assertTrue(".onAppear { if !covered { guide.appeared() } }" in card)
        assertTrue(".onDisappear { guide.left() }" in card)
        assertTrue("if now { guide.left() } else { guide.appeared() }" in card)
        assertTrue("accessibilityReduceMotion" in card && ".animation(reduceMotion ? nil :" in card)
        // P33.24: the next step only, clipped, fading with Reduce Motion; the sheet opens only on a tap.
        assertTrue("let next: IosGuideRow? = guide.next" in card && ".clipShape(shape)" in card)
        // Build 24 (Owner: the card was too big): title, count, bars and one Continue that opens the sheet.
        assertFalse("private func words(" in card || "private func goButton(" in card, "no step text or step button on the card")
        assertTrue("Text(FirstRunWordsKt.CONTINUE)" in card)
        assertEquals(1, card.split("guide.openSheet()").size - 1)
        assertTrue("guide.openSheet()" in card.substringAfter("private func header").substringBefore("private var bars"))
        assertTrue("onDismiss: goChosen" in card)
        val sheet = card.substringAfter("private struct GuideSheet")
        assertFalse("guide.go(" in sheet, "the sheet must be gone before a task goes to its place")
        assertTrue("guide.go(id: id)" in card.substringAfter("private func goChosen").substringBefore("private var card"))
        for (timer in listOf("Task.sleep", "Timer", "asyncAfter", ".task")) assertFalse(timer in card, timer)
        val grid = swift("Photos/PhotosScreen.swift")
        assertTrue("if !inAlbum && !selecting && !searching && searchText.isEmpty {" in grid)
        assertTrue("covered: viewing != nil || addToAlbum != nil || shareKeys != nil" in grid)
        assertTrue(".animation(reduceMotion ? nil : .snappy, value: guideShape)" in grid)
    }

    @Test
    fun everyEmptyPageNamesItsMood() {
        var pages = 0
        for (file in app.walk().filter { it.extension == "swift" }) {
            val text = code(file)
            var at = text.indexOf("EmptyMessage(")
            while (at >= 0) {
                var depth = 0
                var end = at + "EmptyMessage".length
                do {
                    if (text[end] == '(') depth++
                    if (text[end] == ')') depth--
                    end++
                } while (depth > 0)
                assertTrue("mood: CatMood." in text.substring(at, end), "${file.name}: ${text.substring(at, end)}")
                pages++
                at = text.indexOf("EmptyMessage(", end)
            }
        }
        assertEquals(22, pages)
        val message = swift("Photos/PhotosHome.swift").substringAfter("struct EmptyCat")
        assertTrue("if !textSize.isAccessibilitySize {" in message && "shortScreen ? 100 : 140" in message)
    }

    @Test
    fun noSecondButtonWhereAFloatingOneDoesIt() {
        val photos = swift("Photos/PhotosScreen.swift").substringAfter("private func emptyView").substringBefore("private let photosGridSpace")
        assertFalse("W.IMPORT" in photos)
        assertFalse("button: T.RECORD" in swift("Audio/AudioScreen.swift"))
        assertFalse("button: T.NEW_NOTE" in swift("Notes/NotesScreen.swift"))
    }
}
