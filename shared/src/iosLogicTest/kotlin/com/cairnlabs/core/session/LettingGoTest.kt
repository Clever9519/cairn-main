package com.cairnlabs.core.session

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * iOS may suspend the app after a lock only once every queue that can hold something decrypted has let go: the vault's
 * worker, then Smart features' queues, each with what it hands on (rules 5 and 6 on iPhone).
 */
class LettingGoTest {
    /** A serial queue that runs only when told; what it is asked to run goes to its end. */
    private class Queue(val name: String) {
        val tasks = ArrayDeque<() -> Unit>()

        fun post(task: () -> Unit) {
            tasks += task
        }

        fun runAll() {
            repeat(tasks.size) { tasks.removeFirst()() }
        }
    }

    private val main = Queue("main")
    private val worker = Queue("worker")
    private val smart = Queue("smart")
    private val faces = Queue("faces")
    private val meaning = Queue("meaning")
    private var held = 0
    private var ranOut: (() -> Unit)? = null
    private lateinit var driver: IosLockDriver
    private lateinit var fs: MemoryFileSystem

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        AppVaults.create(fs).close()
        driver = IosLockDriver(
            manager = LockManager(clock = { 1_000_000L }, background = { it() }),
            clock = { 1_000_000L },
            timer = object : LockTimer {
                override fun set(delayMs: Long, fire: () -> Unit) {}
                override fun cancel() {}
            },
            backgroundTime = { end ->
                held++
                ranOut = end
                var ended = false
                { if (!ended) { ended = true; held-- } }
            },
            post = { it() },
            afterWork = { block -> worker.post { main.post(block) } },
            onCover = {},
        )
        for (q in listOf(smart, faces, meaning)) driver.waitAlsoFor { done -> q.post { main.post(done) } }
        driver.active()
    }

    private fun leave() {
        driver.unlocked(AppVaults.open(fs))
        driver.background()
        assertFalse(driver.manager.isUnlocked)
        assertEquals(1, held)
    }

    @Test
    fun theTimeStaysUntilTheSlowestQueueHasLetGo() {
        for (slow in listOf(smart, faces, meaning, worker)) {
            leave()
            // Every other queue, and the main thread, as often as they like.
            repeat(6) {
                for (q in listOf(worker, smart, faces, meaning, main)) if (q !== slow) q.runAll()
            }
            assertEquals(1, held, "${slow.name} still holds something decrypted")
            repeat(6) { for (q in listOf(worker, smart, faces, meaning, main)) q.runAll() }
            assertEquals(0, held, "all have let go")
            driver.active()
        }
    }

    @Test
    fun whatAQueueHandsOnIsWaitedForToo() {
        var closed = false
        // A photo in hand at the lock: its queue ends with a step on the main thread, which closes a model on another queue.
        smart.post { main.post { meaning.post { closed = true } } }
        leave()
        repeat(12) {
            for (q in listOf(worker, smart, faces, main)) q.runAll()
            if (held == 0) assertTrue(closed, "the time went back before the last queue was done")
            if (meaning.tasks.isNotEmpty()) meaning.tasks.removeFirst()()
        }
        assertEquals(0, held)
    }

    @Test
    fun timeThatRunsOutIsGivenBackAtOnceAndOnlyOnce() {
        leave()
        ranOut!!.invoke()
        assertEquals(0, held, "or iOS ends the app")
        repeat(6) { for (q in listOf(worker, smart, faces, meaning, main)) q.runAll() }
        assertEquals(0, held)
    }

    @Test
    fun aLateFinishNeverEndsTheNextStaysTime() {
        leave()
        worker.runAll()
        main.runAll()
        driver.active()
        driver.unlocked(AppVaults.open(fs))
        driver.beginGrace(GraceKind.SHARE_SHEET)
        driver.background()
        repeat(6) { for (q in listOf(worker, smart, faces, meaning, main)) q.runAll() }
        assertEquals(1, held, "the vault is open under its grace")
        assertTrue(driver.manager.isUnlocked)
    }

    @Test
    fun typingMovesTheIdleLockAndNeverEndsAGrace() {
        var now = 0L
        val manager = LockManager(clock = { now }, background = { it() })
        val d = IosLockDriver(
            manager, { now },
            object : LockTimer {
                override fun set(delayMs: Long, fire: () -> Unit) {}
                override fun cancel() {}
            },
            { null }, { it() }, { it() }, {},
        )
        d.setIdleTimeout(60_000)
        d.active()
        d.unlocked(AppVaults.open(fs))
        now = 50_000
        d.used(OwnerUse.ACTIVE)
        assertEquals(110_000L, manager.nextDeadlineMs())
        now = 55_000
        d.used(OwnerUse.TOUCH)
        assertEquals(115_000L, manager.nextDeadlineMs())
        d.lockNow()
    }
}
