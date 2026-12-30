package com.cairnlabs.core.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P21.2: the shared pieces' logic: the Undo bar's time, the notice cards' list, and why a list is empty. */
class SharedPiecesTest {

    private var now = 0L
    private fun countdown() = UndoCountdown { now }

    @Test
    fun theUndoBarLastsFiveSeconds() {
        assertEquals(5_000L, UNDO_MS)
        val bar = countdown()
        assertTrue(bar.open)
        assertEquals(1f, bar.fraction)
        now = 2_500
        assertEquals(2_500L, bar.remainingMs)
        assertEquals(0.5f, bar.fraction)
    }

    @Test
    fun undoInsideFiveSecondsWorks() {
        var undone = 0
        val bar = countdown()
        now = 4_999
        assertTrue(bar.undo { undone++ })
        assertEquals(1, undone)
    }

    @Test
    fun undoAfterFiveSecondsDoesNothing() {
        var undone = 0
        val bar = countdown()
        now = 5_000
        assertFalse(bar.open)
        assertFalse(bar.undo { undone++ })
        now = 60_000
        assertFalse(bar.undo { undone++ })
        assertEquals(0, undone)
        assertEquals(0L, bar.remainingMs)
        assertEquals(0f, bar.fraction)
    }

    @Test
    fun oneDeleteIsUndoneOnce() {
        var undone = 0
        val bar = countdown()
        assertTrue(bar.undo { undone++ })
        assertFalse(bar.undo { undone++ }, "a second tap does nothing")
        assertFalse(bar.open)
        assertEquals(1, undone)
    }

    private fun NoticeStack<String>.cards() = entries.map { Triple(it.key, it.content, it.phase) }

    @Test
    fun aNoticeSlidesInOnceAtTheEnd() {
        val stack = NoticeStack<String>()
        stack.add("words", "Save your recovery words")
        stack.add("backup", "No backup yet")
        assertEquals(listOf("words", "backup"), stack.entries.map { it.key })
        assertTrue(stack.entries.all { it.phase == NoticePhase.ARRIVING })
        stack.arrived("words")
        assertEquals(NoticePhase.SHOWN, stack.entries.first().phase)
        stack.add("words", "Save your recovery words")
        assertEquals(NoticePhase.SHOWN, stack.entries.first().phase, "saying it again does not slide it in again")
        assertEquals(2, stack.entries.size)
    }

    @Test
    fun aDismissedNoticeFoldsAwayThenLeaves() {
        val stack = NoticeStack<String>()
        stack.add("a", "one")
        stack.add("b", "two")
        stack.arrived("a")
        stack.folded("a")
        assertEquals(2, stack.entries.size, "only a dismissed card leaves")
        stack.dismiss("a")
        assertEquals(NoticePhase.LEAVING, stack.entries.first().phase, "still listed while it folds")
        stack.arrived("a")
        assertEquals(NoticePhase.LEAVING, stack.entries.first().phase)
        stack.folded("a")
        assertEquals(listOf(Triple("b", "two", NoticePhase.ARRIVING)), stack.cards())
        stack.dismiss("gone")
        stack.folded("gone")
        assertEquals(1, stack.entries.size)
    }

    @Test
    fun anImportTurnsIntoAddedInTheSamePlace() {
        val stack = NoticeStack<String>()
        stack.add("import", "Importing 1 of 42")
        stack.add("backup", "No backup yet")
        stack.arrived("import")
        stack.add("import", "Importing 30 of 42")
        stack.add("import", "42 added")
        assertEquals(
            listOf(Triple("import", "42 added", NoticePhase.SHOWN), Triple("backup", "No backup yet", NoticePhase.ARRIVING)),
            stack.cards(),
        )
    }

    @Test
    fun aNoticeThatComesBackWhileFoldingStays() {
        val stack = NoticeStack<String>()
        stack.add("import", "42 added")
        stack.arrived("import")
        stack.dismiss("import")
        stack.add("import", "Importing 1 of 3")
        stack.folded("import")
        assertEquals(listOf(Triple("import", "Importing 1 of 3", NoticePhase.ARRIVING)), stack.cards())
    }

    @Test
    fun anEmptyListSaysWhy() {
        assertEquals(NoMatch.SEARCH, noMatch(searching = true, favouritesOnly = false, otherFilter = false))
        assertEquals(NoMatch.FAVOURITES, noMatch(searching = false, favouritesOnly = true, otherFilter = false))
        assertEquals(NoMatch.FILTER, noMatch(searching = false, favouritesOnly = false, otherFilter = true))
        // Two causes at once: neither "no favourites" nor "no name has it" would be true.
        assertEquals(NoMatch.FILTER, noMatch(searching = true, favouritesOnly = true, otherFilter = false))
        assertEquals(NoMatch.FILTER, noMatch(searching = true, favouritesOnly = false, otherFilter = true))
        assertEquals(NoMatch.FILTER, noMatch(searching = false, favouritesOnly = true, otherFilter = true))
        assertEquals(NoMatch.FILTER, noMatch(searching = false, favouritesOnly = false, otherFilter = false))
    }
}
