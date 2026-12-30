package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.ItemContainerFormat
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.TestVaults.content
import com.cairnlabs.core.engine.TestVaults.photo
import com.cairnlabs.core.engine.TestVaults.source
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.PowerCutFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** P4.6: `UnlockedVault.setThumbnail`, including a crash and a power cut at every step. */
class SetThumbnailTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val bytes = content(70_000)
    private val oldThumb = content(500, seed = 2)
    private val newThumb = content(800, seed = 3)

    @Test
    fun anItemWithoutAThumbnailGetsOne() {
        val fs = MemoryFileSystem()
        val item = TestVaults.create(fs).use { it.addItem(photo(), source(bytes), null) }
        TestVaults.open(fs).use { it.setThumbnail(item.id, newThumb) }
        TestVaults.open(fs).use { vault ->
            assertContentEquals(newThumb, vault.readThumbnail(item.id))
            assertEquals(1, fs.list("vault/thumbs").size)
        }
    }

    @Test
    fun replacingAThumbnailRemovesTheOldOneAndRefreshesCaches() {
        val fs = MemoryFileSystem()
        val vault = TestVaults.create(fs)
        val item = vault.addItem(photo(), source(bytes), oldThumb)
        val cache = vault.thumbnailBytes()
        assertContentEquals(oldThumb, cache.use(item.id) { it.copyOf() })

        vault.setThumbnail(item.id, newThumb)
        val updated = vault.manifest.items.single()
        assertNotEquals(item.thumbId, updated.thumbId, "a fresh thumbnail id")
        assertEquals(listOf("${updated.thumbId!!.toHex()}.thumb"), fs.list("vault/thumbs"), "the old file is gone")
        assertContentEquals(newThumb, cache.use(item.id) { it.copyOf() }, "the cache dropped the old one")
        vault.close()
        TestVaults.open(fs).use { assertContentEquals(newThumb, it.readThumbnail(item.id)) }
    }

    @Test
    fun tooLargeOrUnknownIsRefused() {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).use { vault ->
            val item = vault.addItem(photo(), source(bytes), null)
            assertFailsWith<IllegalArgumentException> { vault.setThumbnail(item.id, ByteArray(ItemContainerFormat.CHUNK_SIZE + 1)) }
            assertFailsWith<ItemNotFoundException> { vault.setThumbnail(ObjectId.random(), newThumb) }
        }
    }

    /** After a crash: the item, its content, and the old thumbnail or the new one; nothing else on disk. */
    private fun checkAfter(disk: MemoryFileSystem, itemId: ObjectId, where: String, returned: Boolean) {
        val items = CrashChecks.recoverAndCheck(disk, mapOf(itemId.toHex() to bytes), where = where)
        assertEquals(1, items.size, where)
        val thumb = TestVaults.open(disk).use { it.readThumbnail(itemId) }!!
        assertTrue(thumb.contentEquals(oldThumb) || thumb.contentEquals(newThumb), "$where: old or new thumbnail")
        if (returned) assertContentEquals(newThumb, thumb, "$where: the new thumbnail survives")
    }

    @Test
    fun aCrashAtAnyStepLeavesTheOldThumbnailOrTheNew() {
        val before = MemoryFileSystem()
        val item = TestVaults.create(before).use { it.addItem(photo(), source(bytes), oldThumb) }
        val operation = { fs: VaultFileSystem -> TestVaults.open(fs).use { it.setThumbnail(item.id, newThumb) } }
        val counter = CrashingFileSystem(before.copy())
        operation(counter)
        for (step in 1..counter.steps) {
            val disk = before.copy()
            assertFailsWith<SimulatedCrash> { operation(CrashingFileSystem(disk, step)) }
            checkAfter(disk, item.id, "crash before step $step", returned = false)
        }
    }

    @Test
    fun aPowerCutAtAnyStepLeavesTheOldThumbnailOrTheNewAndAFinishedOneSurvives() {
        val before = MemoryFileSystem()
        val item = TestVaults.create(before).use { it.addItem(photo(), source(bytes), oldThumb) }
        val operation = { fs: VaultFileSystem -> TestVaults.open(fs).use { it.setThumbnail(item.id, newThumb) } }
        val counter = CrashingFileSystem(PowerCutFileSystem.startingFrom(before.copy()))
        operation(counter)
        for (step in 1..counter.steps) {
            val live = PowerCutFileSystem.startingFrom(before.copy())
            assertFailsWith<SimulatedCrash> { operation(CrashingFileSystem(live, step)) }
            checkAfter(live.afterPowerCut(), item.id, "power cut before step $step", returned = false)
        }
        val live = PowerCutFileSystem.startingFrom(before.copy())
        operation(live)
        checkAfter(live.afterPowerCut(), item.id, "power cut after it returned", returned = true)
    }
}
