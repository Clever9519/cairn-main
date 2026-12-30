package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2Codec
import com.cairnlabs.core.format.v2.SmartEntry
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.format.v2.SmartState
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.smart.SmartFile
import com.cairnlabs.core.smart.SmartIndexer
import com.cairnlabs.core.smart.SmartLook
import com.cairnlabs.core.smart.SmartModel
import com.cairnlabs.core.smart.SmartProgress
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** §27.1 `text_on` (Owner 2026-12-24): reading text in photos is off until the owner turns it on, and off keeps the words unseen (2026-12-26). */
class TextReadingSwitchTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val text = SmartShard.KIND_TEXT
    private val now = 1_800_000_000_000L

    private fun UnlockedVaultV2.addPhoto(seed: Int): ItemV2 = addItem(photo(), source(content(3_000, seed)), null)
    private fun words(item: ItemV2, s: String) = SmartEntry(item.id, s.encodeToByteArray())

    @Test
    fun offByDefaultSoNoWordsAreKept() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            assertFalse(v.textReadingOn)
            val a = v.addPhoto(1)
            assertEquals(0, v.addSmartEntries(text, "m1", listOf(words(a, "alpha"))))
            assertNull(v.manifest.smart)
            // Other kinds have no switch.
            assertEquals(1, v.addSmartEntries(9L, "v1", listOf(words(a, "vec"))))
        }
    }

    @Test
    fun offKeepsTheWordsUnseenAndOnAgainUsesThem() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val a = v.addPhoto(1)
            v.setTextReadingOn(true)
            assertEquals(1, v.addSmartEntries(text, "m1", listOf(words(a, "alpha"))))
            assertEquals(1, v.addSmartEntries(9L, "v1", listOf(words(a, "vec"))))
            assertContentEquals("alpha".encodeToByteArray(), v.smartEntry(text, "m1", a.id, now))
        }
        TestVaultsV2.open(fs).use { v ->
            assertTrue(v.textReadingOn, "kept in the index")
            val textShard = v.manifest.smart!!.shards.single { it.kind == text }
            v.setTextReadingOn(false)
            assertFalse(v.textReadingOn)
            val file = "vault/files/${textShard.id.toHex()}.blob"
            assertTrue(textShard in v.manifest.smart!!.shards && fs.exists(file), "kept")
            assertNull(v.smartEntry(text, "m1", v.manifest.items.single().id, now), "but shown nowhere")
            assertTrue(v.smartEntries(text, "m1", now).isEmpty())
            assertEquals(1, v.smartSaved(text))
        }
        TestVaultsV2.open(fs).use { v ->
            assertFalse(v.textReadingOn, "a shard is not a switch")
            v.setTextReadingOn(true)
            val item = v.manifest.items.single()
            assertContentEquals("alpha".encodeToByteArray(), v.smartEntry(text, "m1", item.id, now), "used at once")
            assertEquals(setOf(item.id), v.smartIndexed(text, "m1"), "so nothing is read twice")
        }
    }

    @Test
    fun deletingTheSavedWordsTakesOnlyThatKindOutAndTurnsItOff() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val a = v.addPhoto(1)
            v.setTextReadingOn(true)
            v.setColoursOn(true)
            v.addSmartEntries(text, "m1", listOf(words(a, "alpha")))
            v.addSmartEntries(SmartShard.KIND_COLOURS, "c1", listOf(SmartEntry(a.id, ByteArray(12) { 1 })))
            // The same from off as from on.
            for (first in listOf(true, false)) {
                val shard = v.manifest.smart!!.shards.single { it.kind == text }
                if (!first) v.setTextReadingOn(false)
                val generation = v.manifest.generation
                v.deleteSmartResults(text)
                assertEquals(generation + 1, v.manifest.generation, "one commit")
                assertFalse(v.textReadingOn)
                assertEquals(listOf(SmartShard.KIND_COLOURS), v.manifest.smart!!.shards.map { it.kind })
                assertFalse(fs.exists("vault/files/${shard.id.toHex()}.blob"), "its container is destroyed")
                assertEquals(0, v.smartSaved(text))
                v.deleteSmartResults(text)
                assertEquals(generation + 1, v.manifest.generation, "nothing left, no commit")
                v.setTextReadingOn(true)
                assertEquals(1, v.addSmartEntries(text, "m1", listOf(words(a, "alpha"))), "read again")
            }
            assertEquals(1, v.smartSaved(SmartShard.KIND_COLOURS))
        }
    }

    @Test
    fun aPhotoDeletedWhileOffTakesItsKeptWordsWithIt() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = v.addPhoto(1)
            val b = v.addPhoto(2)
            v.setTextReadingOn(true)
            v.addSmartEntries(text, "m1", listOf(words(a, "alpha"), words(b, "beta")))
            v.setTextReadingOn(false)
            v.deleteForGood(a.id)
            assertEquals(1, v.smartSaved(text))
            v.setTextReadingOn(true)
            assertEquals(setOf(b.id), v.smartEntries(text, "m1", now).keys)
        }
    }

    @Test
    fun theSwitchIsField4OfSmart() {
        val on = SmartState(textOn = true)
        assertFalse(on.isEmpty, "a Smart with only the switch is written")
        val bytes = ManifestV2Codec.encode(com.cairnlabs.core.format.v2.ManifestV2(3, emptyList(), smart = on))
        val back = ManifestV2Codec.decode(bytes)
        assertTrue(back.smart!!.textOn)
        assertEquals(9, back.let { ManifestV2Codec.encode(it) }[1].toInt(), "schema 9, as any Smart")
        assertNull(ManifestV2Codec.decode(ManifestV2Codec.encode(com.cairnlabs.core.format.v2.ManifestV2(3, emptyList(), smart = SmartState()))).smart)
    }

    private class Words : SmartModel {
        override val kind = SmartShard.KIND_TEXT
        override val modelId = "m1"
        var looked = 0
        override fun wants(item: ItemV2) = true
        override fun isOn(vault: UnlockedVaultV2) = vault.textReadingOn
        override fun look(file: SmartFile, keepGoing: () -> Boolean): SmartLook {
            looked++
            return SmartLook.Found("w".encodeToByteArray())
        }
    }

    @Test
    fun theLoopReadsOnlyWhileOnAndSaysHowFarItIs() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            repeat(3) { v.addPhoto(it + 1) }
            val queue = ArrayDeque<() -> Unit>()
            val seen = mutableListOf<SmartProgress>()
            val model = Words()
            fun run() { while (queue.isNotEmpty()) queue.removeFirst()() }
            val loop = SmartIndexer(v, listOf(model), { queue += it }, now = { now }, onProgress = { seen += it })
            loop.start()
            run()
            assertEquals(0, model.looked, "off: nothing is read")
            assertTrue(seen.isEmpty())

            v.setTextReadingOn(true)
            loop.start()
            run()
            assertEquals(3, model.looked)
            assertEquals(SmartProgress(text, 0, 3, running = true), seen.first())
            assertEquals(SmartProgress(text, 3, 3, running = false), seen.last())
            assertEquals(3, v.smartIndexed(text, "m1").size)

            // Again: everything read, so it says so and reads nothing.
            seen.clear()
            loop.start()
            run()
            assertEquals(3, model.looked)
            assertEquals(SmartProgress(text, 3, 3, running = false), seen.single())

            // Off, a new photo, on again: only the new one is read (Owner 2026-12-26: one photo is read only once).
            v.setTextReadingOn(false)
            v.addPhoto(9)
            loop.start()
            run()
            v.setTextReadingOn(true)
            loop.start()
            run()
            assertEquals(4, model.looked)
            loop.stop()
        }
    }
}
