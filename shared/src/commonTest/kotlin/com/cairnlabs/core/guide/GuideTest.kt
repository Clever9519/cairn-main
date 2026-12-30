package com.cairnlabs.core.guide

import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P23.6: the `guide` file and Get started's ticks. */
class GuideTest {

    private val fs = MemoryFileSystem()

    private fun model() = GuideModel(GuideStore(fs), io = { it() })

    @Test
    fun theTasksInOrderAreTheBits() {
        // The order is the bit in the file: it only ever grows at the end.
        assertEquals(listOf("WORDS", "PHOTO", "SCAN", "SHORTCUTS", "BACKUP", "SMART"), GuideTask.entries.map { it.name })
        assertEquals(
            listOf("Save your recovery words", "Take a private photo", "Scan a document", "Add Camera to home screen", "Turn on automatic backup", "Check out Smart search"),
            GuideTask.entries.map { it.title },
        )
        assertEquals("Find photos, text and recordings by what is in them. It stays off until you switch it on.", GuideTask.SMART.about)
        assertEquals(32, GuideStore.encode(GuideState(setOf(GuideTask.SMART)))[4].toInt())
    }

    /** Owner 2026-12-27: Smart search is shown after Scan, and not at all where the app has none. */
    @Test
    fun theyAreShownInAnOrderOfTheirOwn() {
        val six = listOf(GuideTask.WORDS, GuideTask.PHOTO, GuideTask.SCAN, GuideTask.SMART, GuideTask.SHORTCUTS, GuideTask.BACKUP)
        assertEquals(six, GuideTask.shown(smart = true))
        assertEquals(six - GuideTask.SMART, GuideTask.shown(smart = false))
        assertEquals(GuideTask.entries.toSet(), six.toSet())
        // Opened once on a phone that has it: not counted where it is not shown.
        assertEquals(emptySet(), guideTicks(GuideState(setOf(GuideTask.SMART)), GuideDone(), GuideTask.shown(smart = false)))
    }

    @Test
    fun aFinishedListStaysGoneAndAnOpenOneKeepsTheSixthStep() {
        fun from(state: GuideState) = GuideStore(fs).write(state).let { model() }
        val five = GuideTask.shown(smart = false).toSet()
        assertTrue(from(GuideState(five, finished = true)).state.finished)
        assertFalse(from(GuideState(five)).state.finished, "ticked in this version: Smart search is still to be looked at")
        // In the middle: six steps now.
        val middle = from(GuideState(five - GuideTask.BACKUP))
        assertFalse(middle.state.finished)
        assertEquals(4, guideTicks(middle.state, GuideDone()).size)
        assertFalse(from(GuideState(five + GuideTask.SMART)).state.finished, "all six: the last card is still to be seen")
        // The fifth ticked now, in this version: the sixth stays open.
        middle.tick(GuideTask.BACKUP)
        assertFalse(middle.state.finished)
        assertFalse(model().state.finished, "nor at the next start")
    }

    @Test
    fun everyStateRoundTrips() {
        for (bits in 0 until 64) {
            for (tip in listOf(false, true)) {
                for (gone in listOf(false, true)) {
                    val state = GuideState(GuideTask.entries.filter { bits and (1 shl it.ordinal) != 0 }.toSet(), tip, gone)
                    assertEquals(state, GuideStore.decode(GuideStore.encode(state)))
                }
            }
        }
    }

    @Test
    fun aMissingOrDamagedFileReadsAsNothingTicked() {
        assertEquals(GuideState(), GuideStore(fs).read())
        val good = GuideStore.encode(GuideState(setOf(GuideTask.PHOTO)))
        for (i in good.indices) {
            val bad = good.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertNull(GuideStore.decode(bad), "byte $i")
        }
        assertNull(GuideStore.decode(good.copyOf(good.size - 1)))
    }

    @Test
    fun ticksAreKeptAndShared() {
        val m = model()
        m.tick(GuideTask.SCAN)
        m.tick(GuideTask.SCAN)
        m.closeFilesTip()
        assertEquals(GuideState(setOf(GuideTask.SCAN), filesTipClosed = true), model().state, "the next area reads the same")
        assertFalse(m.state.finished)
        GuideTask.entries.forEach(m::tick)
        assertFalse(m.state.finished, "the last tick is seen before the button goes")
        m.finish()
        assertTrue(model().state.finished, "gone for good")
        m.reset()
        assertEquals(GuideState(), model().state, "a new vault starts afresh")
    }

    @Test
    fun aTaskIsTickedWhenReadOrAlreadyDone() {
        assertEquals(emptySet(), guideTicks(GuideState(), GuideDone()))
        // Words saved at setup: 1 of 6 from the start.
        assertEquals(setOf(GuideTask.WORDS), guideTicks(GuideState(), GuideDone(wordsSaved = true)))
        assertEquals(setOf(GuideTask.WORDS), guideTicks(GuideState(setOf(GuideTask.WORDS)), GuideDone()), "read is enough")
        assertEquals(
            GuideTask.shown(smart = false).toSet(),
            guideTicks(GuideState(), GuideDone(wordsSaved = true, cameraPhoto = true, scan = true, shortcutPinned = true, backupOn = true)),
        )
    }

    /** P33.22: iPhone shows four; the file's bits stay where they are, so the shortcut's place is kept for P33.15. */
    @Test
    fun iphoneHasFourTasksInTheSameFile() {
        assertEquals(listOf(GuideTask.WORDS, GuideTask.PHOTO, GuideTask.SCAN, GuideTask.BACKUP), IphoneGuideWords.TASKS)
        val m = GuideModel(GuideStore(fs), io = { it() }, tasks = IphoneGuideWords.TASKS)
        m.tick(GuideTask.BACKUP)
        assertEquals(GuideState(setOf(GuideTask.BACKUP)), GuideStore(fs).read())
        assertEquals(16, fs.readBytes(GuideStore.PATH)[4].toInt(), "the fifth bit, as on Android")
        val all = GuideDone(wordsSaved = true, cameraPhoto = true, scan = true, shortcutPinned = true, backupOn = true)
        assertEquals(IphoneGuideWords.TASKS.toSet(), guideTicks(GuideState(GuideTask.entries.toSet()), all, IphoneGuideWords.TASKS))
        assertEquals(5, model().tasks.size, "Android keeps five")
    }

    @Test
    fun anErasedVaultLeavesNoGuideFile() {
        val m = model()
        GuideTask.entries.forEach(m::tick)
        m.finish()
        m.valueCardAnswered()
        m.forget()
        assertEquals(GuideState(), m.state)
        assertFalse(fs.exists(GuideStore.PATH) || fs.exists(GuideStore.TMP))
    }

    @Test
    fun iphonesWords() {
        val w = IphoneGuideWords
        assertEquals("Get Started", w.TITLE)
        assertEquals("You're all set" to "That was all four.", w.ALL_SET_TITLE to w.ALL_SET_LINE)
        assertEquals(listOf("Save", "Take", "Scan", "Turn On"), w.TASKS.map(w::button))
        assertEquals("Turn on automatic backup", GuideTask.BACKUP.title)
        assertEquals(
            listOf(
                "12 words that reset a forgotten PIN and open a backup.",
                "The vault camera never saves to Photos.",
                "An ID or a bill, saved so only you can open it.",
                "An encrypted copy to a folder you choose.",
            ),
            w.TASKS.map(w::line),
        )
        assertEquals(listOf("key.horizontal", "camera", "doc.viewfinder", "externaldrive"), w.TASKS.map(w::symbol))
        for (said in w.TASKS.flatMap { listOf(it.title, w.line(it), w.button(it)) }) {
            for (word in listOf("home screen", "Google", "Drive", "iCloud", "gallery", "this phone", "the phone", "shortcut")) {
                assertFalse(word in said, "$word in: $said")
            }
        }
    }

    /** P26.3 / P26.7: two once-only bits in the free flags, apart from the tasks; the format and size do not change. */
    @Test
    fun theOnceOnlyBitsRoundTripAndSurviveAReset() {
        for (card in listOf(false, true)) for (hint in listOf(false, true)) {
            val state = GuideState(setOf(GuideTask.PHOTO), true, false, valueCardSeen = card, keyboardHintSeen = hint)
            assertEquals(state, GuideStore.decode(GuideStore.encode(state)))
        }
        assertEquals(GuideStore.SIZE, GuideStore.encode(GuideState(valueCardSeen = true, keyboardHintSeen = true)).size)
        val m = model()
        m.tick(GuideTask.SCAN)
        m.valueCardAnswered()
        m.keyboardHintClosed()
        assertTrue(model().state.valueCardSeen && model().state.keyboardHintSeen, "kept in the guide file")
        m.reset()
        assertEquals(GuideState(valueCardSeen = true, keyboardHintSeen = true), m.state, "setup restarts Get started, not what was said once")
    }
}
