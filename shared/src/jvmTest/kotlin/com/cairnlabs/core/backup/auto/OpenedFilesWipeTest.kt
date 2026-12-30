package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.ArrivingFiles
import com.cairnlabs.core.backup.set.OpenedFiles
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.VaultEraser
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.VaultFileSystem
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val OPENED = "vault/opened"

/**
 * A wipe that ends while the cache is being cleared leaves no folder behind (Owner, 2026-12-30, choice 16). Each case holds the clearing at one exact point, so nothing here depends on how
 * fast the computer is. Only the clearing stops: the wipe waits for the one step that is going on, as before.
 */
class OpenedFilesWipeTest {
    private class Phone(val under: MemoryFileSystem = MemoryFileSystem()) : VaultFileSystem by under {
        /** After the names were read, before whoever asked has them. */
        var onList: (path: String) -> Unit = {}
        override fun list(path: String): List<String> = under.list(path).also { onList(path) }
        var onCreate: (path: String) -> Unit = {}
        override fun createDirectories(path: String) {
            onCreate(path)
            under.createDirectories(path)
        }
        var onRename: (to: String) -> Unit = {}
        override fun rename(from: String, to: String) {
            onRename(to)
            under.rename(from, to)
        }
        var full = false
        override fun writeDurably(path: String, bytes: ByteArray) {
            check(!full) { "no space left" }
            under.writeDurably(path, bytes)
        }
        var onSync: (path: String) -> Unit = {}
        override fun syncDirectory(path: String) {
            onSync(path)
            under.syncDirectory(path)
        }
    }

    private val phone = Phone()

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        // Somebody looks and no owner's vault is open: nothing may be freed now, so every file is let go of, which makes the folder anew.
        OpenedFiles.appIsOnScreen = true
        OpenedFiles.vaultIsOpen = { false }
        OpenedFiles.ownerOpened().over = true
        filled()
    }

    @AfterTest
    fun tearDown() {
        OpenedFiles.appIsOnScreen = false
    }

    private fun filled() {
        for (folder in listOf("vault/tmp", "vault/blobs", OPENED)) phone.under.createDirectories(folder)
        phone.under.writeDurably("vault/vault.hdr", ByteArray(2000) { 7 })
        phone.under.writeDurably("vault/index", ByteArray(100))
        for (n in 1..3) phone.under.writeDurably("$OPENED/000000000$n-${"$n".repeat(32)}.blob", ByteArray(10))
    }

    private var keysGone = false
    private fun wipe() = ArrivingFiles(phone).closedWhile { assertTrue(VaultEraser(phone, deleteKeys = { keysGone = true }).erase()) }

    private fun nothingIsLeft(why: String) {
        assertEquals(emptyList(), phone.under.allFiles(), why)
        assertFalse(phone.under.exists("vault") || phone.under.exists(VaultEraser.PENDING), why)
        assertTrue(keysGone, why)
    }

    private fun isAside(path: String) = path.startsWith("vault/tmp/opened-")

    /** It has read what is still to be moved, and a whole wipe comes and ends before its next step. */
    @Test
    fun aWipeBetweenItsListingAndItsNextStep() {
        for (listing in 1..2) {
            filled()
            keysGone = false
            var seen = 0
            phone.onList = { if (isAside(it) && ++seen == listing) wipe() }
            OpenedFiles(phone).clear()
            phone.onList = {}
            nothingIsLeft("listing $listing")
        }
    }

    /** It has just checked that nobody wipes, and makes the folder, or moves a file into it: the wipe comes at that moment, and ends right after that step. */
    @Test
    fun aWipeRightAfterItsLastLook() {
        for (step in listOf("makes the folder", "moves the first file", "moves the last file")) {
            filled()
            keysGone = false
            var moved = 0
            lateinit var wiping: Thread
            val held = {
                wiping = thread { wipe() }
                val until = System.nanoTime() + 5_000_000_000L
                while (wiping.state != Thread.State.WAITING) {
                    assertTrue(System.nanoTime() < until, "$step: ${wiping.state}")
                    Thread.sleep(2)
                }
                assertTrue(keysGone, "$step: the keys wait for nothing")
                assertFalse(phone.under.exists("vault/vault.hdr") || phone.under.exists("vault/index"), "$step: nor does the vault")
            }
            phone.onCreate = { if (it == OPENED && step == "makes the folder") held() }
            phone.onRename = { to ->
                if (to.startsWith("$OPENED/")) {
                    moved++
                    if (moved == 1 && step == "moves the first file" || moved == 3 && step == "moves the last file") held()
                }
            }
            OpenedFiles(phone).clear()
            wiping.join(5_000)
            assertFalse(wiping.isAlive, step)
            phone.onCreate = {}
            phone.onRename = {}
            nothingIsLeft(step)
        }
    }

    /** Its last step, that the disk has it, is not one a wipe waits for: the wipe ends there, and the clearing with it, without an error. */
    @Test
    fun aWipeDuringItsVeryLastStepDoesNotWait() {
        var once = true
        phone.onSync = {
            if (it == "vault" && once && phone.under.isDirectory(OPENED) && phone.under.list("vault/tmp").isEmpty()) {
                once = false
                val done = CountDownLatch(1)
                thread { wipe(); done.countDown() }
                assertTrue(done.await(5, TimeUnit.SECONDS), "the wipe ends while the clearing still waits for the disk")
            }
        }
        OpenedFiles(phone).clear()
        assertFalse(once)
        nothingIsLeft("last step")
    }

    /** The same at a start of the app, which takes back what an earlier clearing left in `tmp/`. */
    @Test
    fun aWipeWhileAStartTakesTheFilesBack() {
        phone.under.rename(OPENED, "vault/tmp/opened-00")
        phone.onList = { if (isAside(it)) wipe() }
        assertTrue(OpenedFiles(phone).takeBack("vault/tmp/opened-00"))
        nothingIsLeft("start")
    }

    /** A second "Clear cache", or the end of a fetch, is no wipe: the first goes on to its end and leaves nothing in `tmp/`. */
    @Test
    fun aSecondClearingDoesNotStopTheFirst() {
        var once = true
        phone.onList = {
            if (isAside(it) && once) {
                once = false
                OpenedFiles.end()
                OpenedFiles(phone).clear()
            }
        }
        OpenedFiles(phone).clear()
        assertFalse(once)
        assertEquals(emptyList(), phone.under.list("vault/tmp"))
        assertEquals(3, phone.under.list(OPENED).size, "let go of, for whoever may delete them")
        assertTrue(phone.under.exists("vault/vault.hdr"))
    }

    /** A wipe that could not even begin has destroyed nothing, and stops nothing. */
    @Test
    fun aWipeThatFailedDoesNotStopIt() {
        var once = true
        phone.onList = {
            if (isAside(it) && once) {
                once = false
                phone.full = true
                assertFalse(ArrivingFiles(phone).closedWhile { VaultEraser(phone, deleteKeys = { keysGone = true }).erase() })
                phone.full = false
            }
        }
        OpenedFiles(phone).clear()
        assertFalse(once || keysGone)
        assertEquals(emptyList(), phone.under.list("vault/tmp"))
        assertEquals(3, phone.under.list(OPENED).size)
    }

    /** After a wipe the next vault's cache is cleared as ever. */
    @Test
    fun afterAWipeANewCacheIsClearedAsEver() {
        wipe()
        filled()
        OpenedFiles.appIsOnScreen = false
        OpenedFiles(phone).clear()
        assertEquals(emptyList(), phone.under.list("vault/tmp"))
        assertFalse(phone.under.exists(OPENED) && phone.under.list(OPENED).isNotEmpty())
        assertTrue(phone.under.exists("vault/vault.hdr"))
    }
}
