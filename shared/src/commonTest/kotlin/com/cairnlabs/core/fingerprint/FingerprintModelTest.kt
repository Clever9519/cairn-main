package com.cairnlabs.core.fingerprint

import androidx.compose.runtime.derivedStateOf
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P18.8: Check and Copy on a Details sheet. */
class FingerprintModelTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val content = AppVaults.content(300_000, seed = 6)
    private val copied = ArrayList<String>()
    private var idleHolds = 0

    /** A worker that holds its task until [runAll], as the vault's thread does; the main thread runs at once. */
    private class Queue {
        val tasks = ArrayList<() -> Unit>()
        fun runAll() {
            while (tasks.isNotEmpty()) tasks.removeAt(0)()
        }
    }

    private fun model(vault: UnlockedVaultV2, queue: Queue) =
        FingerprintModel(vault, worker = { queue.tasks += it }, main = { it() }, copier = { copied += it }, holdIdle = { idleHolds++; ({ idleHolds-- }) })

    private fun item(vault: UnlockedVaultV2): ItemV2 = vault.addItem(AppVaults.photo(), AppVaults.source(content), null)

    @Test
    fun checkRunsOnTheWorkerShowsProgressAndEndsUnchanged() {
        AppVaults.create(MemoryFileSystem()).use { vault ->
            val queue = Queue()
            val m = model(vault, queue)
            val it = item(vault)
            assertEquals(CheckState.Idle, m.stateFor(it.id))
            m.check(it)
            assertEquals(CheckState.Running(0), m.stateFor(it.id), "at once, before the worker has begun")
            assertEquals(1, queue.tasks.size)
            queue.runAll()
            assertEquals(CheckState.Done(CheckOutcome.Unchanged), m.stateFor(it.id))
        }
    }

    /** P21.11 F1: the sheet asks before any Check; what it read then must change when the Check begins and ends. */
    @Test
    fun aSheetThatAskedBeforeTheFirstCheckSeesItsProgressAndAnswerWithNothingElseRedrawing() {
        AppVaults.create(MemoryFileSystem()).use { vault ->
            val queue = Queue()
            val m = model(vault, queue)
            val it = item(vault)
            val watched = derivedStateOf { m.stateFor(it.id) }
            assertEquals(CheckState.Idle, watched.value)
            m.check(it)
            assertEquals(CheckState.Running(0), watched.value)
            queue.runAll()
            assertEquals(CheckState.Done(CheckOutcome.Unchanged), watched.value)
        }
    }

    @Test
    fun theStateBelongsToTheItemShownOnly() {
        AppVaults.create(MemoryFileSystem()).use { vault ->
            val queue = Queue()
            val m = model(vault, queue)
            val a = item(vault)
            val b = item(vault)
            m.check(a)
            queue.runAll()
            assertEquals(CheckState.Idle, m.stateFor(b.id))
            assertTrue(m.stateFor(a.id) is CheckState.Done)
        }
    }

    @Test
    fun aSecondTapWhileRunningDoesNotStartAnotherCheck() {
        AppVaults.create(MemoryFileSystem()).use { vault ->
            val queue = Queue()
            val m = model(vault, queue)
            val it = item(vault)
            m.check(it)
            m.check(it)
            assertEquals(1, queue.tasks.size)
        }
    }

    @Test
    fun stoppingBeforeTheWorkerBeginsReadsNothingAndGoesBackToTheButton() {
        AppVaults.create(MemoryFileSystem()).use { vault ->
            val queue = Queue()
            val m = model(vault, queue)
            val it = item(vault)
            m.check(it)
            m.cancel()
            assertEquals(CheckState.Idle, m.stateFor(it.id))
            queue.runAll()
            assertEquals(CheckState.Idle, m.stateFor(it.id), "the late result is dropped, not shown as a verdict")
        }
    }

    @Test
    fun leavingTheSheetDropsALateResultAndTheNextSheetStartsClean() {
        AppVaults.create(MemoryFileSystem()).use { vault ->
            val queue = Queue()
            val m = model(vault, queue)
            val it = item(vault)
            m.check(it)
            m.copy(it)
            m.reset()
            queue.runAll()
            assertEquals(CheckState.Idle, m.stateFor(it.id))
            assertFalse(m.copiedFor(it.id))
        }
    }

    @Test
    fun aSecondCheckAfterAnAnswerRunsAgain() {
        AppVaults.create(MemoryFileSystem()).use { vault ->
            val queue = Queue()
            val m = model(vault, queue)
            val it = item(vault)
            m.check(it)
            queue.runAll()
            m.check(it)
            assertEquals(CheckState.Running(0), m.stateFor(it.id))
            queue.runAll()
            assertEquals(CheckState.Done(CheckOutcome.Unchanged), m.stateFor(it.id))
        }
    }

    @Test
    fun copyPutsTheSixtyFourCharacterHexOnTheClipboardWithoutSpaces() {
        AppVaults.create(MemoryFileSystem()).use { vault ->
            val m = model(vault, Queue())
            val it = item(vault)
            assertFalse(m.copiedFor(it.id))
            m.copy(it)
            assertEquals(listOf(CaptureFingerprint.hex(VaultCrypto.sha256(content))), copied)
            assertEquals(64, copied.single().length)
            assertFalse(copied.single().any { c -> c == ' ' || c.isUpperCase() })
            assertTrue(m.copiedFor(it.id))
        }
    }

    @Test
    fun theIdleLockIsHeldOffWhileACheckRunsAndReleasedWhenItEndsIsStoppedOrTheSheetGoes() {
        AppVaults.create(MemoryFileSystem()).use { vault ->
            val queue = Queue()
            val m = model(vault, queue)
            val it = item(vault)
            assertEquals(0, idleHolds)
            m.check(it)
            assertEquals(1, idleHolds, "held from the tap")
            queue.runAll()
            assertEquals(0, idleHolds, "released when it ends")
            m.check(it)
            m.cancel()
            assertEquals(0, idleHolds, "released on Stop")
            queue.runAll()
            assertEquals(0, idleHolds, "and not released twice")
            m.check(it)
            m.reset()
            assertEquals(0, idleHolds, "released when the sheet goes")
            queue.runAll()
            assertEquals(0, idleHolds)
            // A second check begun while a stale one is queued holds exactly once.
            m.check(it)
            m.cancel()
            m.check(it)
            assertEquals(1, idleHolds)
            queue.runAll()
            assertEquals(0, idleHolds)
        }
    }
}
