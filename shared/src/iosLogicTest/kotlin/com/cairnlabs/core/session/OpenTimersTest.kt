package com.cairnlabs.core.session

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.TimerActions
import com.cairnlabs.core.gallery.Timers
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.notes.NoteEditorModel
import com.cairnlabs.core.notes.NoteReader
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Final review, finding 1: a photo could be deleted for good right after "Remove Timer", and while it was open. On real
 * vaults, with the vault's worker run by hand. As in the app: the shared screens' loop sweeps with the timers it was given,
 * the SwiftUI screens change them.
 */
class OpenTimersTest {
    private var now = 1_800_000_000_000L
    private val queue = ArrayDeque<() -> Unit>()
    private lateinit var vault: UnlockedVaultV2
    private lateinit var open: OpenTimers
    private lateinit var loop: TimerActions
    private var camera = false

    /** What waits for the main thread while it is [busy]: a lock holds it. */
    private val late = ArrayDeque<() -> Unit>()
    private var busy = false

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = TestVaultsV2.create(MemoryFileSystem())
        open = OpenTimers(worker = { queue += it }, main = { if (busy) late += it else it() }, now = { now }, zoneOffsetMs = { 0 }, alsoHeld = { camera })
        loop = open.of(vault)
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun drain() {
        while (queue.isNotEmpty()) queue.removeFirst()()
    }

    /** The worker goes on while the main thread locks; what it had to say comes after the lock. */
    private fun lockWhileTheWorkerGoesOn() {
        busy = true
        drain()
        vault.lock()
        open.forget()
        busy = false
        while (late.isNotEmpty()) late.removeFirst()()
    }

    private fun photo(seed: Int, due: Boolean): ItemV2 {
        val item = vault.addItem(TestVaultsV2.photo(addedAt = seed.toLong()), TestVaultsV2.source(TestVaultsV2.content(60, seed)), null)
        vault.setDeleteAfter(listOf(item.id), if (due) now - 1 else now + Timers.DAY_MS)
        return vault.manifest.items.single { it.id == item.id }
    }

    private fun there(item: ItemV2) = vault.items.any { it.id == item.id }

    private fun minute(): Int? {
        var swept: Int? = -1
        open.sweep(vault, loop, minute = true) {
            swept = it
            loop.reportSwept(it)
        }
        drain()
        return swept
    }

    @Test
    fun aTimerRemovedWhileTheWorkerIsBusyIsNotSweptBeforeItIsWritten() {
        val item = photo(1, due = false)
        val screen = TimerHand(open.of(vault), held = { false }) {}
        now += 2 * Timers.DAY_MS
        screen.keep(listOf(item)) // waits behind the worker's other jobs
        assertEquals(1, queue.size)
        assertEquals(0, minute())
        assertTrue(there(item), "the owner had removed its timer")
        assertNull(screen.timerOf(item.id))
    }

    /** The change was tapped after the sweep was queued but before it ran. */
    @Test
    fun aTimerRemovedBehindAWaitingSweepIsKeptToo() {
        val item = photo(1, due = true)
        val screen = TimerHand(open.of(vault), held = { false }) {}
        var swept: Int? = -1
        open.sweep(vault, loop, minute = true) { swept = it }
        assertEquals(-1, swept, "the sweep runs on the vault's worker, not on the main thread")
        screen.keep(listOf(item))
        drain()
        assertEquals(0, swept)
        assertTrue(there(item))
    }

    @Test
    fun aDueItemThatIsOpenWaitsAndGoesOnceItIsClosed() {
        val item = photo(1, due = true)
        val letGo = open.hold(vault)
        assertEquals(0, minute())
        assertTrue(there(item), "it is on the screen")
        letGo()
        letGo()
        assertEquals(1, minute())
        assertFalse(there(item))
    }

    @Test
    fun theSweepWaitsForEveryOpenItemAShareAndTheCamera() {
        val item = photo(1, due = true)
        val first = open.hold(vault)
        val second = open.hold(vault)
        first()
        assertEquals(0, minute())
        second()
        var sharing = true
        val screen = TimerHand(open.of(vault), held = { sharing }) {}
        assertEquals(0, minute())
        sharing = false
        camera = true
        assertEquals(0, minute())
        assertTrue(there(item))
        camera = false
        sharing = true
        screen.close() // a closed screen holds nothing
        assertEquals(1, minute())
    }

    @Test
    fun anOrdinaryDueItemGoesAndEveryScreenHearsOfIt() {
        val due = photo(1, due = true)
        val later = photo(2, due = false)
        var photos = 0
        var files = 0
        var shared = 0
        loop.onChanged = { shared++ }
        val one = TimerHand(open.of(vault), held = { false }) { photos++ }
        val two = TimerHand(open.of(vault), held = { false }) { files++ }
        assertEquals(1, minute())
        assertFalse(there(due))
        assertTrue(there(later))
        assertEquals(listOf(1, 1, 1), listOf(shared, photos, files))
        one.keep(listOf(later))
        drain()
        assertEquals(listOf(2, 2, 2), listOf(shared, photos, files))
        two.close()
        one.set(listOf(later), Timers.Preset.DAY)
        drain()
        assertEquals(listOf(3, 3, 2), listOf(shared, photos, files))
    }

    @Test
    fun onlyTheScreenThatAskedSaysThatItCouldNotBeDone() {
        val item = photo(1, due = false)
        val one = TimerHand(open.of(vault), held = { false }) {}
        val two = TimerHand(open.of(vault), held = { false }) {}
        one.keep(listOf(item))
        vault.deleteForGood(item.id)
        drain()
        assertEquals(TimerActions.ALREADY_GONE, one.problem)
        assertNull(two.problem)
        assertNull(loop.problem, "the hidden shared screens would show their own dialog")
    }

    /**
     * An open note whose timer runs out: `NoteEditorModel.save` replaces the note it was opened from, which fails for good
     * once a sweep deleted it. The editor holds the sweep, so what is typed is saved.
     */
    @Test
    fun anOpenNoteIsHeldSoWhatIsTypedInItIsSaved() {
        val inline: (() -> Unit) -> Unit = { it() }
        NoteEditorModel(vault, null, NoteKind.TEXT, worker = inline, main = inline, clock = { now }).apply {
            body = "One"
            close {}
        }
        val note = vault.items.single { it.mediaType == ItemV2.MEDIA_NOTE }
        vault.setDeleteAfter(listOf(note.id), now - 1)
        val editor = NoteEditorModel(vault, vault.items.single(), NoteKind.TEXT, worker = inline, main = inline, clock = { now })
        val letGo = open.hold(vault)
        editor.body = "One, and more"
        assertEquals(0, minute())
        var closed = false
        editor.close { closed = true }
        assertTrue(closed, "${editor.problem}")
        assertEquals("One, and more", NoteReader.read(vault, vault.items.single()).body)
        letGo()
        assertEquals(1, minute())
        assertTrue(vault.items.isEmpty())
    }

    /** Its card would show over whichever vault opens next, a decoy too. */
    @Test
    fun aSweepThatEndsAsTheVaultLocksSaysNothingAfterwards() {
        photo(1, due = true)
        val told = mutableListOf<Int>()
        var heard = 0
        var answered = 0
        loop.onSwept = { told += it }
        loop.onChanged = { heard++ }
        open.sweep(vault, loop, minute = true) {
            answered++
            loop.reportSwept(it)
        }
        lockWhileTheWorkerGoesOn()
        assertEquals(emptyList(), told)
        assertEquals(0 to 1, heard to answered, "always answered, with nothing")
    }

    @Test
    fun aTimerThatCouldNotBeChangedIsNotSaidAfterALock() {
        val item = photo(1, due = false)
        var heard = 0
        val screen = TimerHand(open.of(vault), held = { false }) { heard++ }
        screen.keep(listOf(item))
        vault.deleteForGood(item.id)
        lockWhileTheWorkerGoesOn()
        assertNull(screen.problem)
        assertEquals(0, heard, "no screen reads a locked vault's list again")
    }

    /** A viewer made but never shown: the next one, or the end of its tab, lets go of it. */
    @Test
    fun aViewerThatWasNeverShownDoesNotHoldTheSweepForLong() {
        val item = photo(1, due = true)
        val viewers = LastGiven<() -> Unit> { it() }
        viewers.give(open.hold(vault))
        val shown = viewers.give(open.hold(vault))
        shown()
        assertEquals(1, minute(), "the one on the screen was closed")
        assertFalse(there(item))
        val next = photo(2, due = true)
        val last = viewers.give(open.hold(vault))
        assertEquals(0, minute(), "it is open")
        viewers.close()
        viewers.close()
        last()
        assertEquals(1, minute())
        assertFalse(there(next))
    }

    @Test
    fun aLockForgetsAllOfIt() {
        open.hold(vault)
        TimerHand(open.of(vault), held = { true }) { error("a locked vault's screen hears nothing of the next one") }
        assertSame(loop, open.of(vault), "one for the open vault")
        val before = loop
        vault.lock()
        open.forget()
        assertNotSame(open.of(vault), open.of(vault), "a locked vault's are never kept")
        val other = TestVaultsV2.create(MemoryFileSystem())
        try {
            val next = open.of(other)
            assertNotSame(before, next)
            assertFalse(next.held(), "no hold of the first vault is left")
            val item = other.addItem(TestVaultsV2.photo(addedAt = 1), TestVaultsV2.source(TestVaultsV2.content(60, 1)), null)
            other.setDeleteAfter(listOf(item.id), now - 1)
            var swept: Int? = null
            open.sweep(other, next, minute = true) {
                swept = it
                next.reportSwept(it)
            }
            drain()
            assertEquals(1, assertNotNull(swept))
        } finally {
            other.close()
        }
    }
}
