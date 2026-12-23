package com.cairnlabs.core.sync

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.ItemMeta
import com.cairnlabs.core.format.v2.SyncChange
import com.cairnlabs.core.format.v2.SyncMeta
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.SyncOp
import com.cairnlabs.core.format.v2.SyncState
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** P34.6: a local commit of an attached area becomes pending ops; nothing else does. */
class LocalRecordTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val t0 = 1_765_000_000_000L
    private fun oid(b: Int) = ObjectId.of(ByteArray(16) { i -> if (i < 12) 0x33 else ((b shr ((15 - i) * 8)) and 0xFF).toByte() })
    private fun item(b: Int, caption: String = "") = ItemV2(
        id = oid(b), thumbId = oid(b + 100_000), mediaType = ItemV2.MEDIA_PHOTO, mimeType = "image/jpeg",
        plaintextSize = 1000L + b, createdAt = t0 - b, addedAt = t0, width = 400, height = 300, caption = caption,
    )
    private val state = SyncState(oid(900_001), oid(900_002), clock = Hlc.of(t0))
    private fun attached(vararg items: ItemV2) = ManifestV2(generation = 3, items = items.toList(), sync = state)

    @Test
    fun anAddACaptionAndADeleteBecomeOpsInOrder() {
        val old = attached(item(1), item(2))
        val next = old.copy(generation = 4, items = listOf(item(1, caption = "beach"), item(3)))
        val out = LocalRecord.apply(old, next, t0 + 5_000)
        val ops = out.sync!!.pending!!.ops
        assertEquals(setOf(SyncOp.SET_FIELDS, SyncOp.PUT_ITEM, SyncOp.PURGE), ops.map { it.kind }.toSet())
        assertTrue(out.sync!!.clock > state.clock)
        assertTrue(ops.all { it.clock == out.sync!!.clock })
        assertEquals(oid(2), ops.single { it.kind == SyncOp.PURGE }.itemId)
    }

    @Test
    fun aSecondCommitAddsToWhatIsPending() {
        val old = attached(item(1))
        val one = LocalRecord.apply(old, old.copy(generation = 4, items = listOf(item(1), item(2))), t0 + 1)
        val two = LocalRecord.apply(one, one.copy(generation = 5, items = one.items + item(3)), t0 + 2)
        assertEquals(2, two.sync!!.pending!!.ops.size)
        assertTrue(two.sync!!.clock > one.sync!!.clock)
    }

    @Test
    fun aCommitThatChangesNothingSyncedRecordsNothing() {
        val old = attached(item(1))
        val next = old.copy(generation = 4, lastBackupAt = t0)
        // P35.28: but the clock moves, since the v1 head shows that date too.
        val out = LocalRecord.apply(old, next, t0 + 1)
        assertNull(out.sync!!.pending)
        assertTrue(out.sync!!.clock > state.clock)
        assertEquals(state, out.sync!!.copy(clock = state.clock), "only the clock")
        assertSame(next.items, out.items)
        assertEquals(listOf<Any?>(next.generation, next.lastBackupAt, next.albums), listOf<Any?>(out.generation, out.lastBackupAt, out.albums))
    }

    @Test
    fun anAreaWithoutASetAndTheAttachingCommitRecordNothing() {
        val plain = ManifestV2(generation = 3, items = listOf(item(1)))
        val decoyNext = plain.copy(generation = 4, items = emptyList())
        assertNull(LocalRecord.apply(plain, decoyNext, t0).sync)
        val attaching = plain.copy(generation = 4, items = listOf(item(1), item(2)), sync = state)
        assertSame(attaching, LocalRecord.apply(plain, attaching, t0))
    }

    @Test
    fun aQualityChoiceIsOneOpForTheSet() {
        val m = attached(item(1))
        val out = LocalRecord.setQuality(m, SyncMeta.QUALITY_SAVER, t0 + 10)!!
        val s = out.sync!!
        assertEquals(SyncMeta.QUALITY_SAVER, s.meta.quality)
        assertEquals(s.clock, s.meta.backupQualityClock)
        val op = s.pending!!.ops.single()
        assertEquals(SyncOp.QUALITY, op.kind)
        assertEquals(SyncMeta.QUALITY_SAVER, op.quality)
        // The same level again records nothing; an area with no set has nothing to record.
        assertSame(out, LocalRecord.setQuality(out, SyncMeta.QUALITY_SAVER, t0 + 20))
        assertNull(LocalRecord.setQuality(ManifestV2(generation = 1, items = emptyList()), SyncMeta.QUALITY_HIGH, t0))
    }

    @Test
    fun aNewCopyWritesTheItemWholeAndDroppingItDoesToo() {
        val m = attached(item(1), item(2))
        val copy = DriveCopy(oid(500), SyncMeta.QUALITY_HIGH, 400, 400, 300)
        val one = LocalRecord.setCopies(m, mapOf(oid(1) to ItemMeta(oid(1), driveCopy = copy)), t0 + 10)
        assertEquals(copy, one.sync!!.meta.item(oid(1))!!.driveCopy)
        val put = one.sync!!.pending!!.ops.single()
        assertEquals(SyncOp.PUT_ITEM, put.kind)
        assertEquals(copy, put.meta!!.driveCopy)
        val two = LocalRecord.setCopies(one, mapOf(oid(1) to ItemMeta(oid(1), driveCopy = null)), t0 + 20)
        assertNull(two.sync!!.meta.item(oid(1))?.driveCopy)
        assertEquals(2, two.sync!!.pending!!.ops.size)
        // Nothing to change: the manifest as it was.
        assertSame(two, LocalRecord.setCopies(two, emptyMap(), t0 + 30))
    }

    private fun withHeld(vararg items: ItemV2): ManifestV2 {
        val purge = SyncOp.purge(oid(2), Hlc.of(t0 + 1_000))
        return ManifestV2(generation = 3, items = items.toList(), sync = state.copy(heldDeletes = SyncChange(listOf(purge))))
    }

    @Test
    fun keepingHeldDeletesSendsTheItemBackAndClearsThem() {
        val m = withHeld(item(1), item(2))
        val out = LocalRecord.keepHeld(m, t0 + 5_000)
        assertNull(out.sync!!.heldDeletes)
        assertEquals(2, out.items.size)
        val put = out.sync!!.pending!!.ops.single()
        assertEquals(SyncOp.PUT_ITEM, put.kind)
        assertEquals(oid(2), put.item!!.id)
        assertTrue(put.clock > Hlc.of(t0 + 1_000))
    }

    @Test
    fun lettingHeldDeletesThroughRemovesTheItemAndRecordsNothing() {
        val m = withHeld(item(1), item(2))
        val out = LocalRecord.applyHeld(m, t0 + 5_000)
        assertNull(out.sync!!.heldDeletes)
        assertEquals(listOf(oid(1)), out.items.map { it.id })
        assertNull(out.sync!!.pending)
        assertTrue(out.sync!!.meta.tombstone(oid(2)) != null)
        // Nothing held: as it was.
        assertSame(out, LocalRecord.applyHeld(out, t0 + 6_000))
        assertSame(out, LocalRecord.keepHeld(out, t0 + 6_000))
    }
}
