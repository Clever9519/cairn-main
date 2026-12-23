package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ContainerContext
import com.cairnlabs.core.format.v2.ContainerV2Writer
import com.cairnlabs.core.format.v2.InboxMeta
import com.cairnlabs.core.format.v2.KeyRegionSealer
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.FileSink
import com.cairnlabs.core.io.VaultFileSystem

/**
 * A capture for the locked inbox written while it is being made (P23.4, DECISIONS 2026-12-03 item 5): the locked
 * recorder's sound, encrypted chunk by chunk as it is recorded, as [ItemDraftV2] does inside the vault, but sealed to
 * `inbox.pub` like [InboxWriterV2.save]'s captures. **The bytes on disk are those of any other inbox capture**
 * (VAULT_FORMAT §6, §14.2): a fresh content key, the container's chunks written in `tmp/`, the kind 2 key region
 * written last, once the length, the hash and the metadata are known; then the thumbnail and the blob are renamed into
 * `inbox/`, **the thumbnail first**. It folds in at the next unlock like any capture.
 *
 * Made by [InboxWriterV2.begin]. [write] appends plaintext from one thread at a time; [commit] seals it into the
 * inbox; [discard] throws it away. No plaintext is ever written: the most held is one chunk, in memory, wiped on
 * [commit] or [discard].
 *
 * **What a crash or a kill leaves.** Before [commit] renames the blob, only `tmp/<id>.blob` (its key region still
 * zero, so it opens under no key) and perhaps `inbox/<thumb id>.thumb`: the launch sweep destroys the first, and the
 * next fold-in drops the second as a thumbnail no capture names (§12 rule 3). After the rename, a whole sealed capture.
 * Nothing in between opens as an item.
 *
 * It holds no vault, so no lock wipes it: whoever made it ends it ([commit] or [discard]) when its session ends. The
 * caller runs [commit] where an unlock's fold-in cannot run at the same time (the app's vault-io thread).
 */
class InboxDraftV2 private constructor(
    private val writerOfInbox: InboxWriterV2,
    private val fs: VaultFileSystem,
    private val paths: PathsV2,
    private val publicKey: ByteArray,
    private val context: ContainerContext.Vault,
    /** The blob's id, fixed now: it is in every chunk's associated data. */
    val id: ObjectId,
    /** The thumbnail's id, fixed now: the blob's sealed payload names it. */
    val thumbId: ObjectId,
    private val tmpPath: String,
    private val sink: FileSink,
    private val container: ContainerV2Writer,
    /** What the key region seals, set by [commit] just before the container is finished; the sealer reads it. */
    private val sealed: MetaSlot,
    private val sha: VaultCrypto.StreamingSha256,
) : AutoCloseable {
    private val guard = UseGuard()
    private var state = State.OPEN

    private enum class State { OPEN, COMMITTED, GONE }

    internal class MetaSlot {
        var meta: InboxMeta? = null
    }

    /** Plaintext bytes written so far. */
    var length: Long = 0
        private set

    /** True until [commit] or [discard]. */
    val isOpen: Boolean get() = guard.exclusive { state == State.OPEN }

    /**
     * Appends plaintext; full chunks are sealed and written at once. A failure throws the draft away (nothing is
     * kept) and is rethrown.
     *
     * @throws IllegalStateException if it was committed or discarded.
     */
    fun write(bytes: ByteArray, offset: Int = 0, count: Int = bytes.size): Unit = guard.exclusive {
        check(state == State.OPEN) { "this recording has ended" }
        try {
            container.write(bytes, offset, count)
            sha.update(bytes, offset, count)
        } catch (e: Exception) {
            dropLocked()
            throw e
        }
        length += count
    }

    /**
     * Seals what was written into the inbox, with [capture]'s metadata and [thumbnail] (or a placeholder for null; at
     * most 65,520 bytes; the caller wipes it). Pads the container, writes its key region last and makes it durable,
     * then renames the thumbnail and then the blob into `inbox/` (§14.2). Returns the blob's id. A failure keeps
     * nothing, and is rethrown.
     */
    fun commit(capture: InboxCapture, thumbnail: ByteArray?): ObjectId = guard.exclusive {
        thumbnail?.let { require(it.size <= V2.THUMB_PLAINTEXT_BYTES) { "a thumbnail is at most 65,520 bytes" } }
        check(state == State.OPEN) { "this recording has ended" }
        var thumbIn = false
        try {
            sealed.meta = InboxMeta(
                capture.mediaType, capture.source, capture.createdAt, capture.width, capture.height,
                capture.durationMs, thumbId, sha.finish(), capture.mimeType, capture.originalName,
            )
            container.finish()
            sink.sync()
            sink.close()
            writerOfInbox.writeThumbnail(publicKey, context, thumbId, thumbnail)
            thumbIn = true
            fs.rename(tmpPath, paths.inboxBlob(id))
            // The capture exists once its blob does (§14.2): from here on nothing is undone.
            state = State.COMMITTED
            VaultCrypto.wipe(publicKey)
            // An I/O failure now does not undo a capture that exists; an Error (the process dying) still goes up.
            try {
                fs.syncDirectory(paths.inbox)
                fs.setModifiedTime(paths.inboxBlob(id), PathsV2.FIXED_MTIME)
            } catch (_: Exception) {
            }
            id
        } catch (e: Throwable) {
            if (state == State.COMMITTED) throw e
            dropLocked()
            // A thumbnail renamed in without its blob is an orphan the next fold-in would drop; it goes now.
            if (thumbIn) runCatching { fs.delete(paths.inboxThumb(thumbId)) }
            throw e
        } finally {
            sealed.meta = null
        }
    }

    /** Throws the draft away: key and buffer wiped, its file deleted. Idempotent; a committed draft is left alone. */
    fun discard(): Unit = guard.exclusive { if (state == State.OPEN) dropLocked() }

    /** Same as [discard]. */
    override fun close() = discard()

    /** Under [guard]. */
    private fun dropLocked() {
        state = State.GONE
        container.close()
        runCatching { sha.finish() }
        runCatching { sink.close() }
        runCatching { fs.delete(tmpPath) }
        VaultCrypto.wipe(publicKey)
    }

    internal companion object {
        fun open(
            inbox: InboxWriterV2,
            fs: VaultFileSystem,
            paths: PathsV2,
            publicKey: ByteArray,
            context: ContainerContext.Vault,
            random: (Int) -> ByteArray,
        ): InboxDraftV2 {
            val id = ObjectId.random(random)
            val thumbId = ObjectId.random(random)
            val tmpPath = paths.tmpBlob(id)
            val sink = fs.openWrite(tmpPath)
            val slot = MetaSlot()
            val container = try {
                ContainerV2Writer(sink, ItemKind.BLOB, context, id.toByteArray(), KeyRegionSealer.Inbox(publicKey) { slot.meta }, random)
            } catch (e: Throwable) {
                runCatching { sink.close() }
                runCatching { fs.delete(tmpPath) }
                VaultCrypto.wipe(publicKey)
                throw e
            }
            return InboxDraftV2(inbox, fs, paths, publicKey, context, id, thumbId, tmpPath, sink, container, slot, VaultCrypto.streamingSha256())
        }
    }
}
