package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P23.4: the streaming inbox draft (spec v2 §14.2), the locked recorder's writer. */
class InboxDraftV2Test {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val recording = InboxCapture(ItemV2.MEDIA_AUDIO, "audio/aac", ItemV2.SOURCE_RECORDER, 1_763_000_000_000, durationMs = 61_250)

    private fun locked(): MemoryFileSystem = MemoryFileSystem().also { TestVaultsV2.create(it).close() }

    /** Writes [bytes] in small, uneven pieces, as the encoder hands over AAC frames. */
    private fun InboxDraftV2.feed(bytes: ByteArray) {
        var at = 0
        var step = 0
        while (at < bytes.size) {
            val n = minOf(300 + (step++ % 7) * 97, bytes.size - at)
            write(bytes, at, n)
            at += n
        }
    }

    /** Every file under vault/, by path, with its bytes. */
    private fun everyFile(fs: VaultFileSystem, dir: String = "vault"): Map<String, ByteArray> {
        val out = mutableMapOf<String, ByteArray>()
        for (name in fs.list(dir)) {
            val path = "$dir/$name"
            if (fs.isDirectory(path)) out += everyFile(fs, path) else out[path] = fs.readBytes(path)
        }
        return out
    }

    /** True if any 48 bytes of [plain] (at a few places) appear in [bytes]. */
    private fun containsPlaintext(bytes: ByteArray, plain: ByteArray): Boolean {
        val probes = listOf(0, plain.size / 3, plain.size / 2, plain.size - 48).map { plain.copyOfRange(it, it + 48) }
        return probes.any { probe ->
            (0..bytes.size - probe.size).any { i -> probe.indices.all { j -> bytes[i + j] == probe[j] } }
        }
    }

    @Test
    fun aRecordingWrittenAsItGoesFoldsInWholeAtTheNextUnlock() {
        val fs = locked()
        val frames = content(150_000, 3)
        val thumb = content(900, 4)
        val draft = InboxWriterV2(fs).begin()
        draft.feed(frames)
        assertEquals(frames.size.toLong(), draft.length)
        assertTrue(fs.list("vault/inbox").isEmpty(), "nothing reaches inbox/ while it records")
        assertEquals(1, fs.list("vault/tmp").size, "it is in tmp/, encrypted, as it goes")
        val id = draft.commit(recording, thumb)
        assertFalse(draft.isOpen)
        assertEquals(setOf("${id.toHex()}.blob", "${draft.thumbId.toHex()}.thumb"), fs.list("vault/inbox").toSet())
        assertTrue(fs.list("vault/tmp").isEmpty())
        assertTrue(fs.list("vault/files").isEmpty(), "nothing readable is written while locked")

        TestVaultsV2.open(fs).use { v ->
            val item = v.manifest.items.single()
            assertEquals(id, item.id)
            assertEquals(ItemV2.MEDIA_AUDIO, item.mediaType)
            assertEquals("audio/aac", item.mimeType)
            assertEquals(ItemV2.SOURCE_RECORDER, item.source)
            assertEquals(61_250L, item.durationMs)
            assertEquals(1_763_000_000_000, item.createdAt)
            assertEquals("", item.originalName, "no name while locked: the list shows the automatic one")
            assertEquals(frames.size.toLong(), item.plaintextSize)
            assertContentEquals(frames, TestVaultsV2.readAll(v, item))
            assertContentEquals(thumb, v.readThumbnail(item.id))
            assertContentEquals(VaultCrypto.sha256(frames), item.captureSha256)
            assertNull(item.pendingFold)
        }
        assertTrue(fs.list("vault/inbox").isEmpty(), "inbox/ is empty after every unlock")
    }

    @Test
    fun itsContainersAreTheBytesASaveWouldWrite() {
        // No byte-format change (plan §4): same sizes as InboxWriterV2.save for the same content, at the edges too.
        for (size in listOf(0, 1, 65_536, 65_537, 200_000)) {
            val bytes = content(size, 5)
            val streamed = locked()
            InboxWriterV2(streamed).begin().apply { feed(bytes) }.commit(recording, null)
            val saved = locked()
            InboxWriterV2(saved).save(recording, source(bytes), null)
            fun sizes(fs: MemoryFileSystem) = fs.list("vault/inbox").map { it.substringAfter('.') to fs.size("vault/inbox/$it") }.sortedBy { it.first }
            assertEquals(sizes(saved), sizes(streamed), "size $size")
            TestVaultsV2.open(streamed).use { v -> assertContentEquals(bytes, TestVaultsV2.readAll(v, v.manifest.items.single()), "size $size") }
        }
    }

    @Test
    fun noPlaintextIsEverOnDisk() {
        val fs = locked()
        val frames = content(400_000, 7)
        val draft = InboxWriterV2(fs).begin()
        draft.feed(frames.copyOf(250_000))
        everyFile(fs).forEach { (path, bytes) -> assertFalse(containsPlaintext(bytes, frames.copyOf(250_000)), "mid-recording: $path") }
        draft.feed(frames.copyOfRange(250_000, frames.size))
        draft.commit(recording, content(500, 8))
        everyFile(fs).forEach { (path, bytes) ->
            assertFalse(containsPlaintext(bytes, frames), "sealed: $path")
            assertFalse(containsPlaintext(bytes, content(500, 8)), "sealed thumbnail: $path")
        }
    }

    @Test
    fun aKillMidRecordingLeavesNothingThatOpensAndTheSweepTakesIt() {
        val fs = locked()
        val draft = InboxWriterV2(fs).begin()
        draft.feed(content(200_000, 9))
        // The process dies here: the draft object is simply gone, its file left as it was.
        val left = fs.list("vault/tmp").single()
        assertTrue(fs.readBytes("vault/tmp/$left").copyOfRange(48, 608).all { it == 0.toByte() }, "its key region was never written: it opens under no key")
        assertTrue(fs.list("vault/inbox").isEmpty())
        TestVaultsV2.open(fs).use { v -> assertTrue(v.manifest.items.isEmpty(), "an unlock before the sweep folds nothing") }
        VaultStoreV2(fs).launchSweep()
        assertTrue(fs.list("vault/tmp").isEmpty(), "the launch sweep destroys it")
        TestVaultsV2.open(fs).use { v ->
            assertTrue(v.manifest.items.isEmpty())
            assertEquals(0, v.sweepOrphans())
        }
    }

    private fun crashEverywhere(before: MemoryFileSystem, op: (VaultFileSystem) -> Unit, check: (MemoryFileSystem, String) -> Unit) {
        val counter = CrashingFileSystem(before.copy())
        op(counter)
        for (step in 1..counter.steps) {
            val disk = before.copy()
            assertFailsWith<SimulatedCrash> { op(CrashingFileSystem(disk, step)) }
            check(disk, "crash before step $step of ${counter.steps}")
        }
        val done = before.copy()
        op(done)
        check(done, "no crash")
    }

    @Test
    fun aRecordingCutShortAnywhereLeavesAWholeOneOrNone() {
        val fs = locked()
        val frames = content(140_000, 10)
        crashEverywhere(fs, { d -> InboxWriterV2(d).begin().apply { feed(frames) }.commit(recording, content(300, 11)) }) { disk, where ->
            VaultStoreV2(disk).launchSweep()
            TestVaultsV2.open(disk).use { v ->
                v.manifest.items.singleOrNull()?.let {
                    assertContentEquals(frames, TestVaultsV2.readAll(v, it), where)
                    assertEquals(61_250L, it.durationMs, where)
                }
            }
            assertTrue(disk.list("vault/inbox").isEmpty(), where)
            assertTrue(disk.list("vault/tmp").isEmpty(), where)
            assertEquals(disk.list("vault/files").size, disk.list("vault/thumbs").size, "$where: no stray thumbnail")
        }
    }

    @Test
    fun discardKeepsNothingAndAnEndedDraftTakesNoMore() {
        val fs = locked()
        val draft = InboxWriterV2(fs).begin()
        draft.feed(content(90_000))
        draft.discard()
        draft.discard()
        assertFalse(draft.isOpen)
        assertTrue(fs.list("vault/tmp").isEmpty() && fs.list("vault/inbox").isEmpty())
        assertFailsWith<IllegalStateException> { draft.write(ByteArray(10)) }
        assertFailsWith<IllegalStateException> { draft.commit(recording, null) }

        val kept = InboxWriterV2(fs).begin()
        kept.feed(content(1_000))
        kept.commit(recording, null)
        kept.discard()
        assertEquals(2, fs.list("vault/inbox").size, "a committed draft is left alone")
        assertFailsWith<IllegalStateException> { kept.commit(recording, null) }
        TestVaultsV2.open(fs).use { assertEquals(1, it.manifest.items.size) }
    }

    @Test
    fun anEmptyRecordingIsStillAWholeCapture() {
        val fs = locked()
        InboxWriterV2(fs).begin().commit(recording.copy(durationMs = 0), null)
        TestVaultsV2.open(fs).use { v ->
            val item = v.manifest.items.single()
            assertEquals(0L, item.plaintextSize)
            assertEquals(0, v.readThumbnail(item.id).size, "a placeholder thumbnail")
        }
    }

    @Test
    fun withoutInboxPubNothingIsBegun() {
        val fs = locked()
        fs.delete("vault/inbox.pub")
        assertFailsWith<InboxUnavailableException> { InboxWriterV2(fs).begin() }
        fs.writeDurably("vault/inbox.pub", ByteArray(31))
        assertFailsWith<InboxUnavailableException> { InboxWriterV2(fs).begin() }
        assertFailsWith<InboxUnavailableException> { InboxWriterV2(fs).begin(ByteArray(16)) }
        assertTrue(fs.list("vault/tmp").isEmpty() && fs.list("vault/inbox").isEmpty())
    }

    @Test
    fun itIsSealedToTheKeyReadWhenItBegan() {
        val fs = locked()
        val draft = InboxWriterV2(fs).begin()
        draft.feed(content(70_000, 12))
        // inbox.pub changes mid-recording (root, T9; or another area unlocked): the recording keeps the key it began with.
        val stranger = SecretBytes.random(32).let { s -> AreaKeys.inboxPairOf(s).also { s.close() } }
        val own = fs.readBytes("vault/inbox.pub")
        fs.writeDurably("vault/inbox.pub", stranger.publicKey)
        draft.commit(recording, null)
        fs.writeDurably("vault/inbox.pub", own)
        TestVaultsV2.open(fs).use { v -> assertContentEquals(content(70_000, 12), TestVaultsV2.readAll(v, v.manifest.items.single())) }
        stranger.close()
    }

    @Test
    fun itFoldsInBesideOtherLockedCaptures() {
        val fs = locked()
        val photo = content(80_000, 13)
        val frames = content(120_000, 14)
        val draft = InboxWriterV2(fs).begin()
        draft.feed(frames.copyOf(60_000))
        // The locked camera saves a photo while the recording goes on.
        InboxWriterV2(fs).save(InboxCapture(ItemV2.MEDIA_PHOTO, "image/jpeg", ItemV2.SOURCE_VAULT_CAMERA, 5, 8, 6), source(photo), content(100))
        draft.feed(frames.copyOfRange(60_000, frames.size))
        draft.commit(recording, content(200))
        TestVaultsV2.open(fs).use { v ->
            assertEquals(2, v.manifest.items.size)
            val audio = v.manifest.items.single { it.mediaType == ItemV2.MEDIA_AUDIO }
            val pic = v.manifest.items.single { it.mediaType == ItemV2.MEDIA_PHOTO }
            assertContentEquals(frames, TestVaultsV2.readAll(v, audio))
            assertContentEquals(photo, TestVaultsV2.readAll(v, pic))
        }
        assertEquals(listOf(2, 2), listOf(fs.list("vault/files").size, fs.list("vault/thumbs").size))
    }

    @Test
    fun aThumbnailTooLargeIsRefusedAndTheRecordingCanStillBeSealed() {
        val fs = locked()
        val draft = InboxWriterV2(fs).begin()
        draft.feed(content(1_000))
        assertFailsWith<IllegalArgumentException> { draft.commit(recording, ByteArray(70_000)) }
        assertTrue(draft.isOpen, "a wrong thumbnail is the caller's mistake, refused before anything changes")
        draft.commit(recording, null)
        TestVaultsV2.open(fs).use { assertEquals(1, it.manifest.items.size) }
    }

    @Test
    fun aKillBetweenTheThumbnailAndTheBlobLeavesNoCaptureAndNoStrayThumbnail() {
        val fs = locked()
        val draft = InboxWriterV2(fs).begin()
        draft.feed(content(90_000, 15))
        val id = draft.commit(recording, content(300))
        // As if the process died after the thumbnail's rename and before the blob's: the blob is still in tmp/.
        fs.rename("vault/inbox/${id.toHex()}.blob", "vault/tmp/${id.toHex()}.blob")
        VaultStoreV2(fs).launchSweep()
        TestVaultsV2.open(fs).use { assertTrue(it.manifest.items.isEmpty()) }
        assertTrue(fs.list("vault/inbox").isEmpty() && fs.list("vault/thumbs").isEmpty() && fs.list("vault/files").isEmpty())
    }
}
