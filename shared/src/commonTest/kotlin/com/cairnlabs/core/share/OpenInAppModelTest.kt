package com.cairnlabs.core.share

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.session.GraceKind
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P16.5: a file opened in another app goes through one temp copy in `share/`, gone once that app is done. */
class OpenInAppModelTest {

    private lateinit var fs: MemoryFileSystem
    private lateinit var vault: UnlockedVaultV2
    private val queued = ArrayDeque<() -> Unit>()
    private var inline = true
    private var mainInline = true
    private val mainQueued = ArrayDeque<() -> Unit>()
    private val launcher = FakeLauncher()
    private var holds = 0
    private var folders = 0

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        vault = AppVaults.create(fs)
        launcher.fs = fs
    }

    @AfterTest
    fun tearDown() = vault.close()

    private class FakeLauncher : ShareLauncher {
        var answer = ViewStart.OPENED
        var viewed: SharedFile? = null
        var content: ByteArray? = null
        var returned: (() -> Unit)? = null
        var revokes = 0
        lateinit var fs: MemoryFileSystem

        override fun launch(files: List<SharedFile>, onReturned: () -> Unit): Boolean = error("open-in-app never uses the share sheet")

        override fun view(file: SharedFile, onReturned: () -> Unit): ViewStart {
            if (answer != ViewStart.OPENED) return answer
            viewed = file
            content = fs.readBytes(file.path)
            returned = onReturned
            return ViewStart.OPENED
        }

        override fun revokeAll() {
            revokes++
        }
    }

    private fun model(with: ShareLauncher = launcher, newFolder: () -> String = { "f1" }) = OpenInAppModel(
        vault, fs, with, { if (inline) it() else queued += it }, { if (mainInline) it() else mainQueued += it },
        holdIdle = { holds++; ({ holds-- }) },
        newFolderName = newFolder,
    )

    private fun file(name: String, mime: String, bytes: ByteArray = "%PDF-1.7 a lease".encodeToByteArray()): ItemV2 =
        vault.addItem(
            NewItemV2(ItemV2.MEDIA_FILE, mime, createdAt = 1, addedAt = 1, originalName = name, source = ItemV2.SOURCE_IMPORT),
            AppVaults.source(bytes),
            null,
        )

    @Test
    fun theCopyHasTheSafeNameAndIsGoneAfterReturn() {
        val m = model()
        m.open(file("Lease.pdf", "application/pdf"))
        val viewed = assertNotNull(launcher.viewed)
        assertEquals("share/f1/Lease.pdf", viewed.path)
        assertEquals("application/pdf", viewed.mimeType)
        assertTrue(fs.exists("share/f1/Lease.pdf"), "the copy exists while the other app has it")
        assertTrue(m.viewing)
        assertFalse(m.running)
        assertEquals(0, holds, "the idle hold ends once the copy is made")

        launcher.returned!!()
        assertFalse(m.viewing)
        assertEquals(1, launcher.revokes, "the grant is taken back on return")
        assertFalse(fs.exists("share/f1"), "the copy and its folder are deleted on return")
        assertFalse(m.noApp)

        // A name that tries to leave the folder stays inside it.
        model().open(file("../../vault/manifest", "application/octet-stream"))
        val hostile = assertNotNull(launcher.viewed).path
        assertTrue(hostile.startsWith("share/f1/"), hostile)
        assertFalse(hostile.removePrefix("share/f1/").contains('/'), hostile)
        assertTrue(fs.exists(hostile))
    }

    @Test
    fun aStoredTypeIsHandedOnNormalised() {
        model().open(file("Lease.pdf", "Application/PDF; version=1.7"))
        assertEquals("application/pdf", assertNotNull(launcher.viewed).mimeType)
        model().open(file("x", "application/" + "x".repeat(10 * 1024)))
        assertEquals("application/octet-stream", assertNotNull(launcher.viewed).mimeType)
    }

    @Test
    fun noAppLeavesNothingBehind() {
        launcher.answer = ViewStart.NO_APP
        val m = model()
        m.open(file("Notes.pages", "application/x-iwork-pages-sffpages"))
        assertTrue(m.noApp)
        assertNull(m.failure)
        assertFalse(m.viewing)
        assertFalse(m.running)
        assertFalse(fs.exists("share/f1"), "the copy is deleted when no app takes it")
        assertEquals(1, launcher.revokes)
        assertEquals(0, holds)
        m.dismiss()
        assertFalse(m.noApp)
    }

    @Test
    fun aLockBeforeReturnDeletesTheCopy() {
        val m = model()
        m.open(file("Lease.pdf", "application/pdf"))
        assertTrue(fs.exists("share/f1/Lease.pdf"))
        vault.lock()
        m.onLocked()
        assertFalse(fs.exists("share/f1"), "the lock deletes the copy")
        assertEquals(1, launcher.revokes, "and takes back the grant")
        assertFalse(m.viewing)
        // The other app coming back later changes nothing.
        launcher.returned?.invoke()
        assertEquals(1, launcher.revokes)
        assertFalse(m.viewing)
        assertNull(m.failure)
    }

    @Test
    fun aLockWhileCopyingOpensNothingAndLeavesNothing() {
        inline = false
        val m = model()
        m.open(file("Lease.pdf", "application/pdf"))
        assertTrue(m.running)
        assertEquals(1, holds)
        vault.lock()
        queued.removeFirst()()
        assertNull(launcher.viewed)
        assertFalse(m.running)
        assertFalse(m.noApp)
        assertNull(m.failure, "the lock ends the screen; nothing to say")
        assertFalse(fs.exists("share/f1"))
        assertEquals(0, holds)
    }

    @Test
    fun aLockAfterTheCopyButBeforeTheLaunchOpensNothing() {
        // P16.5 final review: the copy is made, the vault locks, then the main thread runs.
        mainInline = false
        val m = model()
        m.open(file("Lease.pdf", "application/pdf"))
        assertTrue(fs.exists("share/f1/Lease.pdf"), "copied while the vault was open")
        vault.lock()
        while (mainQueued.isNotEmpty()) mainQueued.removeFirst()()
        assertNull(launcher.viewed, "nothing is launched after a lock")
        assertFalse(m.viewing)
        assertFalse(m.running)
        assertNull(m.failure)
        assertFalse(fs.exists("share/f1"), "and the copy is deleted")
        assertEquals(0, holds)
    }

    @Test
    fun aScreenGoneBeforeTheLaunchOpensNothing() {
        mainInline = false
        val m = model()
        m.open(file("Lease.pdf", "application/pdf"))
        m.dispose()
        while (mainQueued.isNotEmpty()) mainQueued.removeFirst()()
        assertNull(launcher.viewed)
        assertFalse(fs.exists("share/f1"))
    }

    @Test
    fun theCopyIsByteForByteTheFile() {
        // Several chunks, so the copy is streamed, not one read.
        val bytes = AppVaults.content(300_000, seed = 7)
        val m = model()
        val item = file("Archive.zip", "application/zip", bytes)
        m.open(item)
        assertContentEquals(bytes, launcher.content)
        // The item in the vault is untouched.
        assertContentEquals(bytes, AppVaults.readAll(vault, item))
    }

    @Test
    fun notEnoughSpaceIsSaidAndNothingOpens() {
        fs.usable = ShareModel.SPARE_BYTES
        val m = model()
        m.open(file("Lease.pdf", "application/pdf"))
        assertNull(launcher.viewed)
        assertEquals("there is not enough free space on the phone", m.failure)
        assertFalse(fs.exists("share/f1"))
        m.dismiss()
        assertNull(m.failure)
    }

    @Test
    fun oneCopyAtATime() {
        inline = false
        val m = model()
        val item = file("Lease.pdf", "application/pdf")
        m.open(item)
        m.open(item) // still copying the first
        assertEquals(1, queued.size)
        queued.removeFirst()()
        assertNotNull(launcher.viewed)
    }

    @Test
    fun anotherAppStillOpenIsSaidAndItsGrantIsKept() {
        launcher.answer = ViewStart.BUSY
        val m = model()
        m.open(file("Lease.pdf", "application/pdf"))
        assertEquals(OpenInAppModel.STILL_OPEN, m.failure)
        assertFalse(m.noApp, "not the same as no app")
        assertFalse(fs.exists("share/f1"), "the copy nobody got is deleted")
        assertEquals(0, launcher.revokes, "what the other app was given is not taken from it")

        launcher.answer = ViewStart.FAILED
        val failed = model()
        failed.open(file("Lease.pdf", "application/pdf"))
        assertEquals(OpenInAppModel.NOT_OPENED, failed.failure)
        assertFalse(failed.noApp)
        assertFalse(fs.exists("share/f1"))
    }

    // ---- When that app is done: the platform launcher's rules (LaunchWatch) ---------------

    /** A launcher on [LaunchWatch], as Android's is, with a hand-run timer. */
    private class WatchedLauncher : ShareLauncher {
        val graces = ArrayList<GraceKind>()
        var ended = 0
        var revokes = 0
        var timer: (() -> Unit)? = null
        /** Ends of each launch's own clean-up (Android: the chosen-target receiver unregistered). */
        var cleanups = 0
        val watch = LaunchWatch(
            beginGrace = { kind -> graces += kind; ({ ended++ }) },
            schedule = { _, task -> timer = task; ({ timer = null }) },
        )

        override fun launch(files: List<SharedFile>, onReturned: () -> Unit): Boolean = watch.begin(GraceKind.SHARE_SHEET, onReturned = onReturned)

        override fun view(file: SharedFile, onReturned: () -> Unit): ViewStart =
            if (watch.begin(GraceKind.OPEN_IN_APP, onEnd = { cleanups++ }, onReturned = onReturned)) ViewStart.OPENED else ViewStart.BUSY

        override fun revokeAll() {
            revokes++
        }
    }

    @Test
    fun anImmediateResultIsNotTheReturnLeavingAndComingBackIs() {
        val l = WatchedLauncher()
        val m = model(l)
        m.open(file("Lease.pdf", "application/pdf"))
        assertEquals(listOf(GraceKind.OPEN_IN_APP), l.graces)
        // A viewer in a task of its own: Android answers at once, before it has read the file.
        l.watch.onChosen()
        l.watch.onResult()
        assertTrue(fs.exists("share/f1/Lease.pdf"), "the copy is still there for that app")
        assertTrue(m.viewing)
        assertEquals(0, l.ended, "the grace still holds")
        assertEquals(0, l.revokes)
        // The vault left the screen for that app, then came back.
        l.watch.onAppStopped()
        assertTrue(fs.exists("share/f1/Lease.pdf"))
        l.watch.onAppStarted()
        assertFalse(fs.exists("share/f1"), "deleted once the vault is back")
        assertEquals(1, l.ended, "and the grace released")
        assertEquals(1, l.revokes)
        assertFalse(m.viewing)
        assertNull(l.timer, "the 60 s timer is cancelled")
        // A late result changes nothing.
        l.watch.onResult()
        assertEquals(1, l.ended)
    }

    @Test
    fun aResultWithNoChosenTargetEndsTheViewAtOnce() {
        // P16.5 final review: the chooser was cancelled, or no app could take the file.
        val l = WatchedLauncher()
        val m = model(l)
        m.open(file("Lease.pdf", "application/pdf"))
        assertTrue(m.viewing)
        l.watch.onResult()
        assertFalse(m.viewing, "ended")
        assertFalse(fs.exists("share/f1"), "the copy is deleted")
        assertEquals(1, l.ended, "the grace is released at once, not after 60 s")
        assertEquals(1, l.revokes)
        assertEquals(1, l.cleanups, "the chosen-target listener is gone")
        assertNull(l.timer, "the 60 s timer is cancelled")
        assertFalse(l.watch.busy)
        // A late report of a target, or a second result, changes nothing.
        l.watch.onChosen()
        l.watch.onResult()
        assertEquals(1, l.ended)
        assertEquals(1, l.cleanups)
    }

    @Test
    fun aChosenTargetThenAnImmediateResultIsStillOpen() {
        val l = WatchedLauncher()
        val m = model(l)
        m.open(file("Lease.pdf", "application/pdf"))
        l.watch.onChosen()
        l.watch.onResult()
        assertTrue(m.viewing, "still open")
        assertTrue(fs.exists("share/f1/Lease.pdf"))
        assertEquals(0, l.ended)
        assertEquals(0, l.cleanups)
        assertNotNull(l.timer, "the 60 s limit still holds")
        // It ends as before: back in the vault after leaving it.
        l.watch.onAppStopped()
        l.watch.onAppStarted()
        assertFalse(m.viewing)
        assertEquals(1, l.ended)
        assertEquals(1, l.cleanups)
    }

    @Test
    fun aTargetChosenForAnEarlierLaunchDoesNotCountForTheNext() {
        val l = WatchedLauncher()
        val m = model(l) { "f${++folders}" }
        m.open(file("Lease.pdf", "application/pdf"))
        l.watch.onChosen()
        l.watch.onResult() // stays open; the vault never left
        m.open(file("Deed.pdf", "application/pdf")) // replaces it
        l.watch.onResult() // this chooser was cancelled
        assertFalse(m.viewing)
        assertFalse(fs.exists("share/f2"))
        assertEquals(2, l.ended)
        assertEquals(2, l.cleanups)
    }

    @Test
    fun aLockAndAFailedStartAlsoCleanUp() {
        val l = WatchedLauncher()
        val m = model(l)
        m.open(file("Lease.pdf", "application/pdf"))
        l.watch.onLock()
        assertEquals(1, l.cleanups)
        assertTrue(l.watch.begin(GraceKind.OPEN_IN_APP, onEnd = { l.cleanups++ }) {})
        l.watch.failed()
        assertEquals(2, l.cleanups)
    }

    @Test
    fun theShareSheetIgnoresAChosenTarget() {
        val l = WatchedLauncher()
        var returned = 0
        assertTrue(l.watch.begin(GraceKind.SHARE_SHEET) { returned++ })
        l.watch.onChosen()
        assertEquals(0, returned)
        l.watch.onResult()
        assertEquals(1, returned)
    }

    @Test
    fun comingBackWithoutHavingLeftIsNotTheReturn() {
        val l = WatchedLauncher()
        val m = model(l)
        m.open(file("Lease.pdf", "application/pdf"))
        l.watch.onAppStarted()
        assertTrue(fs.exists("share/f1/Lease.pdf"))
        assertTrue(m.viewing)
        assertEquals(0, l.ended)
    }

    @Test
    fun sixtySecondsEndIt() {
        val l = WatchedLauncher()
        val m = model(l)
        m.open(file("Lease.pdf", "application/pdf"))
        l.watch.onChosen()
        l.watch.onResult()
        l.timer!!()
        assertFalse(fs.exists("share/f1"))
        assertEquals(1, l.ended)
        assertFalse(m.viewing)
    }

    @Test
    fun aNewOpenWhileTheVaultNeverLeftReplacesTheFirst() {
        val l = WatchedLauncher()
        val m = model(l) { "f${++folders}" }
        m.open(file("Lease.pdf", "application/pdf"))
        // An app was chosen but never covered the vault (a dialog, say); the owner taps another file.
        l.watch.onChosen()
        l.watch.onResult()
        m.open(file("Deed.pdf", "application/pdf"))
        assertFalse(fs.exists("share/f1"), "the first copy is gone")
        assertTrue(fs.exists("share/f2/Deed.pdf"))
        assertEquals(listOf(GraceKind.OPEN_IN_APP, GraceKind.OPEN_IN_APP), l.graces)
        assertEquals(1, l.ended, "the first grace ended, the second holds")
        assertTrue(m.viewing)
        assertNull(m.failure)
    }

    @Test
    fun whileThatAppHasTheScreenAnotherOpenIsRefused() {
        val l = WatchedLauncher()
        val m = model(l) { "f${++folders}" }
        m.open(file("Lease.pdf", "application/pdf"))
        l.watch.onAppStopped() // that app has the screen; the vault is not back yet
        m.open(file("Deed.pdf", "application/pdf"))
        assertEquals(OpenInAppModel.STILL_OPEN, m.failure)
        assertTrue(fs.exists("share/f1/Lease.pdf"), "the first is untouched")
        assertFalse(fs.exists("share/f2"))
        assertEquals(0, l.revokes)
        assertTrue(m.viewing)
    }

    @Test
    fun aLockEndsTheGraceWithoutAReturn() {
        val l = WatchedLauncher()
        val m = model(l)
        m.open(file("Lease.pdf", "application/pdf"))
        vault.lock()
        l.watch.onLock()
        m.onLocked()
        assertEquals(1, l.ended)
        assertFalse(fs.exists("share/f1"))
        assertNull(l.timer)
        l.watch.onAppStopped()
        l.watch.onAppStarted()
        assertEquals(1, l.ended, "nothing ends twice")
    }

    @Test
    fun theShareSheetStillEndsAtItsResult() {
        val l = WatchedLauncher()
        var returned = 0
        assertTrue(l.watch.begin(GraceKind.SHARE_SHEET) { returned++ })
        assertNull(l.timer, "no timer for the share sheet")
        l.watch.onResult()
        assertEquals(1, returned)
        assertEquals(1, l.ended)
        assertTrue(l.watch.begin(GraceKind.SHARE_SHEET) { returned++ })
        assertFalse(l.watch.begin(GraceKind.OPEN_IN_APP) {}, "one at a time")
        l.watch.failed()
        assertEquals(2, l.ended)
        assertEquals(1, returned, "a failed start is not reported")
        assertFalse(l.watch.busy)
    }
}
