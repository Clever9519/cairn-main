package com.cairnlabs.core.session

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.scan.FakeScanPlatform
import com.cairnlabs.core.scan.ScanModel
import com.cairnlabs.core.scan.Signature
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Final review, finding 5: a scan goes inside the lock, not with a later redraw that
 * iOS may never run. On a real vault behind the real `LockManager`, with the workers run by hand.
 */
class AtTheLockTest {
    private val fs = MemoryFileSystem()
    private lateinit var vault: UnlockedVaultV2
    private val manager = LockManager(clock = { 0L }, background = {})
    private val platform = FakeScanPlatform()
    private val io = ArrayDeque<() -> Unit>()
    private val drawing = ArrayDeque<() -> Unit>()
    private val saved = mutableListOf<ItemV2>()
    private var held = 0
    private val listen: (() -> Unit) -> (() -> Unit) = { heard -> manager.addLockListener { heard() } }

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(fs)
        manager.unlocked(vault)
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun runDrawing() {
        while (drawing.isNotEmpty()) drawing.removeFirst()()
    }

    private fun run() {
        while (io.isNotEmpty() || drawing.isNotEmpty()) {
            runDrawing()
            while (io.isNotEmpty()) io.removeFirst()()
        }
    }

    /** As the iPhone host's `newScan`. */
    private fun scan(pages: Int): ScanModel {
        val model = ScanModel(
            vault, platform,
            worker = { io += it },
            main = { it() },
            now = { 1_795_267_500_000L },
            zoneOffsetMs = { 0 },
            onSaved = { saved += it },
            scanWorker = { drawing += it },
            holdIdle = {
                held++
                ({ held-- })
            },
        )
        model.oneWindow = true
        atTheLock(listen, model::end)
        repeat(pages) {
            model.addJpeg(ByteArray(16) { 7 }) {}
            run()
        }
        return model
    }

    private fun files() = AppVaults.open(fs).use { v -> v.items.count { it.mediaType == ItemV2.MEDIA_FILE } }

    @Test
    fun thePagesAndTheSignatureAreWipedInsideTheLock() {
        val model = scan(pages = 2)
        model.useSignature(Signature.fromDrawing(listOf(floatArrayOf(0f, 0f, 40f, 30f, 80f, 0f)), 2f))
        var wiped = false
        manager.addLockListener { wiped = platform.decoded.all { it.wiped } && platform.thumbnails.all { it.wiped } }
        manager.lockNow()
        assertTrue(wiped, "nothing has been redrawn yet")
        assertEquals(0, model.pageCount)
        assertNull(model.signature)
        model.end()
        assertEquals(0, held)
    }

    @Test
    fun aScanWhosePdfIsBeingMadeIsLostAtTheLockAsBefore() {
        val model = scan(pages = 3)
        platform.afterPage = { n -> if (n == 1) manager.lockNow() }
        model.save()
        run()
        assertTrue(saved.isEmpty() && !model.saving)
        assertTrue(platform.decoded.all { it.wiped }, "wiped by the lock itself")
        model.end()
        model.end()
        assertEquals(0, held)
        assertEquals(0, files())
    }

    @Test
    fun aScanThatIsAlreadyInTheVaultStaysThere() {
        val model = scan(pages = 1)
        model.save()
        runDrawing()
        while (io.isNotEmpty()) io.removeFirst()()
        assertEquals(1, saved.size)
        manager.lockNow()
        run()
        model.end()
        assertEquals(1, files())
        assertFalse(model.saving)
        assertEquals(0, held)
        assertTrue(platform.decoded.all { it.wiped })
    }

    @Test
    fun aScanQueuedForTheVaultAtTheLockIsRefusedAsBefore() {
        val model = scan(pages = 1)
        model.save()
        runDrawing()
        assertEquals(1, io.size)
        manager.lockNow()
        run()
        assertTrue(platform.decoded.all { it.wiped } && saved.isEmpty() && !model.saving)
        assertEquals(0, held)
        assertEquals(0, files())
    }

    @Test
    fun itRunsOnceAndNotForTheNextVault() {
        var ends = 0
        atTheLock(listen) { ends++ }
        manager.lockNow()
        vault = AppVaults.open(fs)
        manager.unlocked(vault)
        manager.lockNow()
        assertEquals(1, ends)
    }
}
