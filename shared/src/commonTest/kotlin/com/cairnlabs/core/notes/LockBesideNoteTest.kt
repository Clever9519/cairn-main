package com.cairnlabs.core.notes

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.session.LockManager
import com.cairnlabs.core.ui.LockBeside
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P36.14: Lock beside an open note covers at once, saves the note behind the cover, and locks after 1 s at most. */
class LockBesideNoteTest {
    /** A phone that cannot write any more, once [failing]. */
    private class Disk(private val inner: MemoryFileSystem = MemoryFileSystem()) : VaultFileSystem by inner {
        var failing = false
        override fun openWrite(path: String) = if (failing) error("disk") else inner.openWrite(path)
        override fun writeDurably(path: String, bytes: ByteArray) = if (failing) error("disk") else inner.writeDurably(path, bytes)
    }

    private val fs = Disk()
    private lateinit var vault: UnlockedVaultV2
    private val work = ArrayDeque<() -> Unit>()
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    private var now = 1_000L
    private val manager = LockManager(clock = { now }, background = {})
    private var locks = 0
    private var lost = 0
    private val beside = LockBeside(manager::lockNow) { ms, then -> timers += ms to then }

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(fs)
        manager.unlocked(vault)
        manager.addLockListener { locks++; beside.locked() }
    }

    private fun editor(kind: Long = NoteKind.TEXT, item: ItemV2? = null) =
        NoteEditorModel(vault, item, kind, worker = { work += it }, main = { it() }, clock = { now }, onLost = { lost++ })

    private fun reopened() = AppVaults.open(fs)

    private fun notes(v: UnlockedVaultV2) = v.items.filter { it.mediaType == ItemV2.MEDIA_NOTE }

    @Test
    fun theCoverIsUpBeforeTheSaveAndTheLockComesRightAfterIt() {
        for ((n, kind) in listOf(NoteKind.TEXT, NoteKind.CHECKLIST, NoteKind.JOURNAL).withIndex()) {
            if (n > 0) { vault = reopened(); manager.unlocked(vault) }
            val open = editor(kind).apply {
                title = "Kept $n"
                if (kind == NoteKind.CHECKLIST) rows[0].text = "Row" else body = "Typed"
            }
            beside.tap(open)
            assertTrue(beside.up && manager.isUnlocked && work.size == 1, "covered, and the save is on the worker")
            work.removeFirst()()
            assertFalse(beside.up || manager.isUnlocked)
            assertEquals("" to "", open.title to open.body, "nothing typed stays in memory")
            reopened().use { v -> assertTrue(notes(v).any { it.title == "Kept $n" }) }
        }
    }

    @Test
    fun withNothingToSaveItIsTheLockItAlwaysWas() {
        beside.tap(null)
        assertTrue(locks == 1 && !beside.up && timers.isEmpty())
        vault = reopened()
        manager.unlocked(vault)
        beside.tap(editor())
        assertTrue(locks == 2 && !beside.up && timers.isEmpty() && work.isEmpty())
    }

    @Test
    fun aSlowSaveIsNotWaitedForLongerThanASecond() {
        beside.tap(editor().apply { body = "Typed" })
        assertEquals(1_000L, timers.single().first)
        timers.single().second()
        assertTrue(locks == 1 && !beside.up)
        // The save ends too late: said after the next unlock, as when leaving the app was too fast.
        work.removeFirst()()
        assertTrue(lost == 1 && locks == 1)
    }

    @Test
    fun anyOtherLockRunsAtOnceBehindTheCover() {
        for (other in listOf(LockManager::onBackground, LockManager::lockdownNow, LockManager::panicNow)) {
            val before = locks
            val open = editor().apply { body = "Typed" }
            beside.tap(open)
            other(manager)
            assertTrue(locks == before + 1 && !beside.up && open.body.isEmpty())
            // What ends late changes nothing: not a vault that was opened again meanwhile either.
            vault = reopened()
            manager.onForeground()
            manager.unlocked(vault)
            while (work.isNotEmpty()) work.removeFirst()()
            timers.forEach { it.second() }
            assertTrue(manager.isUnlocked && locks == before + 1)
        }
    }

    @Test
    fun whatWasTypedWhileAnEarlierSaveRanIsSavedToo() {
        val open = editor().apply { body = "One" }
        open.saveNow {}
        open.body = "One two"
        beside.tap(open)
        assertTrue(beside.up)
        work.removeFirst()()
        assertTrue(manager.isUnlocked && work.size == 1, "the rest is saved first")
        work.removeFirst()()
        assertFalse(manager.isUnlocked)
        reopened().use { v -> assertEquals("One two", NoteReader.read(v, notes(v).single()).body) }
    }

    @Test
    fun aSaveThatFailsStillLocks() {
        val open = editor().apply { body = "Typed" }
        beside.tap(open)
        fs.failing = true
        work.removeFirst()()
        assertTrue(!manager.isUnlocked && !beside.up)
        assertEquals(1, lost)
    }

    @Test
    fun aSecondTapDoesNothing() {
        val open = editor().apply { body = "Typed" }
        beside.tap(open)
        beside.tap(open)
        assertTrue(work.size == 1 && timers.size == 1 && locks == 0)
    }

    /** [NoteEditorModel.closeFully]: a linked item that left the vault while the note was open counted as a change for ever. */
    @Test
    fun aLinkToAnItemThatLeftTheVaultDoesNotSaveForEver() {
        var given = false
        val file = vault.addItem(
            NewItemV2(mediaType = ItemV2.MEDIA_FILE, mimeType = "text/plain", createdAt = 1, addedAt = 1, originalName = "a.txt"),
            ByteSource { into -> if (given) -1 else { given = true; into[0] = 65; 1 } },
            null,
        )
        val open = editor().apply { body = "Typed"; attach(listOf(file.id)) }
        vault.moveToRecentlyDeleted(listOf(file.id), 2)
        vault.deleteForGood(file.id)
        var closed = 0
        open.closeFully({ vault.isLocked }) { closed++ }
        var saves = 0
        while (work.isNotEmpty() && saves < 5) { work.removeFirst()(); saves++ }
        assertEquals(1 to 1, saves to closed)
        assertTrue(open.links.isEmpty())
        vault.close()
    }
}
