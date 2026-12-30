package com.cairnlabs.core.session

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.VaultEraser
import com.cairnlabs.core.engine.VaultPaths
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.VaultFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P33.5: the launch order on iPhone (CLAUDE.md, rules 2, 6 and 7 on iPhone), with both roots in memory. */
class IosLaunchTest {

    private lateinit var files: MemoryFileSystem
    private lateinit var noBackup: MemoryFileSystem
    private val steps = mutableListOf<String>()

    /** The vault's serial worker and the low-priority queue, run by hand, so a test sees what runs when. */
    private val worker = ArrayDeque<() -> Unit>()
    private val low = ArrayDeque<() -> Unit>()

    private var protectedData = true

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        files = MemoryFileSystem()
        noBackup = MemoryFileSystem()
    }

    private fun realSweep() {
        steps += "sweep"
        Housekeeping(files, noBackup).atLaunch()
    }

    private fun launch(
        files: VaultFileSystem = this.files,
        sweep: () -> Unit = ::realSweep,
        protectedDataAvailable: () -> Boolean = { protectedData },
        marks: List<() -> Unit> = listOf({ steps += "mark files" }, { steps += "mark noBackup" }),
        forget: (() -> Unit)? = { steps += "keychain" },
    ): IosLaunch = IosLaunch(
        files = files,
        worker = { worker += it },
        lowPriority = { low += it },
        startLocking = { steps += "start" },
        sweep = sweep,
        protectedDataAvailable = protectedDataAvailable,
        keepOutOfSystemBackup = marks,
        finishEraseCutShort = { steps += "erase" },
        forgetOldKeychainItems = forget,
    ).also { it.launch() }

    private fun runAll(queue: ArrayDeque<() -> Unit>) {
        while (queue.isNotEmpty()) queue.removeFirst()()
    }

    private fun put(fs: MemoryFileSystem, path: String) {
        fs.createDirectories(path.substringBeforeLast('/'))
        fs.writeDurably(path, byteArrayOf(1, 2, 3))
    }

    @Test
    fun stepsRunInOrder() {
        launch()
        assertEquals(listOf("start", "erase"), steps, "the main thread's part, before any window")
        worker += { steps += "unlock" } // an unlock asked for straight after launch
        runAll(low)
        assertEquals(listOf("start", "erase", "mark files", "mark noBackup"), steps, "on its own queue: never waited for")
        runAll(worker)
        assertEquals(
            listOf("start", "erase", "mark files", "mark noBackup", "sweep", "keychain", "unlock"),
            steps,
            "the unlock waits behind the sweep and the Keychain place",
        )
    }

    @Test
    fun aSecondLaunchDoesNothing() {
        val launch = launch()
        launch.launch()
        assertEquals(listOf("start", "erase"), steps)
        assertEquals(1, worker.size)
        assertEquals(1, low.size)
    }

    @Test
    fun leftoverShareAndRecordingFilesGo() {
        put(files, "${VaultPaths.SHARE}/a/photo.jpg")
        put(files, "${VaultPaths.CAPTURE}/x.jpg")
        put(noBackup, "${VaultPaths.REC}/r.mp4")
        put(noBackup, "${VaultPaths.REC_LOCKED}/l.mp4")
        launch()
        runAll(worker)
        assertEquals(emptyList(), files.allFiles())
        assertEquals(emptyList(), noBackup.allFiles())
    }

    @Test
    fun restoreCopyGoes() {
        put(noBackup, "${VaultPaths.RESTORE}/backup.copy")
        launch()
        runAll(worker)
        assertEquals(emptyList(), noBackup.allFiles())
    }

    @Test
    fun keychainPlaceRunsAfterTheSweep() {
        put(files, "${VaultPaths.STAGING}/index") // a restore the app was killed in: the sweep removes it
        launch()
        runAll(worker)
        assertFalse(files.exists(VaultPaths.STAGING))
        assertEquals(listOf("start", "erase", "sweep", "keychain"), steps)
    }

    @Test
    fun keychainPlaceNotWhenAVaultIsThere() {
        AppVaults.create(files).close()
        launch()
        runAll(worker)
        assertEquals(listOf("start", "erase", "sweep"), steps)
    }

    @Test
    fun keychainPlaceNotWhenStagingIsThere() {
        put(files, "${VaultPaths.STAGING}/index")
        launch(sweep = { steps += "sweep" }) // a sweep that left it
        runAll(worker)
        assertEquals(listOf("start", "erase", "sweep"), steps)
    }

    @Test
    fun keychainPlaceNotWhenAnUpgradesFolderIsLeft() {
        for (folder in listOf(VaultEraser.UPGRADE, VaultEraser.UPGRADED_FROM)) {
            steps.clear()
            files = MemoryFileSystem()
            files.createDirectories(folder)
            launch(sweep = { steps += "sweep" })
            runAll(worker)
            assertEquals(listOf("start", "erase", "sweep"), steps, folder)
        }
    }

    @Test
    fun keychainPlaceNotWhenProtectedDataIsUnavailable() {
        protectedData = false // the phone is locked: an absent file proves nothing
        launch()
        runAll(worker)
        assertEquals(listOf("start", "erase", "sweep"), steps)
    }

    @Test
    fun keychainPlaceNotWhenTheCheckFails() {
        val failing = object : VaultFileSystem by files {
            override fun exists(path: String): Boolean = error("unreadable")
        }
        launch(files = failing)
        runAll(worker)
        assertEquals(listOf("start", "erase", "sweep"), steps, "an error counts as a vault")

        steps.clear()
        launch(protectedDataAvailable = { error("unknown") })
        runAll(worker)
        assertEquals(listOf("start", "erase", "sweep"), steps)
    }

    @Test
    fun aFailedSweepStillMarksAndQueues() {
        var marked = 0
        launch(
            sweep = {
                steps += "sweep"
                error("disk")
            },
            marks = listOf({ error("gone") }, { marked++ }),
        )
        worker += { steps += "unlock" }
        runAll(worker) // nothing escapes: on the worker it would end the app at every launch
        runAll(low)
        assertEquals(listOf("start", "erase", "sweep", "keychain", "unlock"), steps, "the place decides from the disk")
        assertEquals(1, marked, "a root that cannot be marked does not stop the other")
    }

    @Test
    fun theEmptyPlaceRunsNothing() {
        put(files, "${VaultPaths.SHARE}/x.jpg")
        launch(forget = null)
        runAll(worker)
        assertEquals(listOf("start", "erase", "sweep"), steps)
        assertTrue(files.allFiles().isEmpty())
    }
}
