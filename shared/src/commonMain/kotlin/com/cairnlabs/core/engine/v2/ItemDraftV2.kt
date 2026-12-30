package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ContainerV2Writer
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.FileSink

/**
 * An item written while it is being made (v1's `ItemDraft`, P18.1, for v2):
 * a sound recording or a camera video is encrypted chunk by chunk as it is
 * recorded, so it never touches storage unencrypted, and its length is not
 * known until it ends. The container is padded at [commit] (§6.3), when the
 * length is known.
 *
 * Made by [UnlockedVaultV2.beginItem]. [write] appends plaintext from one
 * thread at a time; [commit] finishes the container and adds the item in one
 * index commit; [discard] throws it away. Until [commit] the container sits
 * in `tmp/`, encrypted, and **no change lock is held**. Only the commit's
 * last step (the rename into `files/`, the thumbnail and the index commit)
 * takes the lock.
 *
 * **A lock wipes it** (CLAUDE.md rule 2): [UnlockedVaultV2.lock] waits for a
 * [write] in flight, wipes the container's content key and buffered
 * plaintext, and deletes the file. A crash leaves the file in `tmp/`, which
 * the launch sweep destroys.
 */
class ItemDraftV2 internal constructor(
    private val owner: UnlockedVaultV2,
    /** The item's id, fixed now: it is in every chunk's associated data. */
    val id: ObjectId,
    private val tmpPath: String,
    private val sink: FileSink,
    private val writer: ContainerV2Writer,
    private val sha: VaultCrypto.StreamingSha256,
    private val delete: (String) -> Unit,
) : AutoCloseable {
    private val guard = UseGuard()
    private var state = State.OPEN

    private enum class State { OPEN, COMMITTING, COMMITTED, GONE }

    /** Plaintext bytes written so far. */
    var length: Long = 0
        private set

    /**
     * Appends plaintext; full chunks are sealed and written at once.
     *
     * @throws VaultLockedException if the vault locked, or this draft was discarded.
     */
    fun write(bytes: ByteArray, offset: Int = 0, count: Int = bytes.size): Unit = guard.exclusive {
        if (state != State.OPEN || owner.isLocked) throw VaultLockedException()
        try {
            writer.write(bytes, offset, count)
            sha.update(bytes, offset, count)
        } catch (e: Exception) {
            dropLocked()
            throw e
        }
        length += count
    }

    /**
     * Pads and seals the container, makes it durable, then (under the change
     * lock) moves it into `files/`, writes [thumbnail] (or a placeholder for
     * null; at most 65,520 bytes) and commits the index. The caller wipes
     * [thumbnail]. A failure leaves no item.
     */
    fun commit(item: NewItemV2, thumbnail: ByteArray?): ItemV2 {
        thumbnail?.let { require(it.size <= V2.THUMB_PLAINTEXT_BYTES) { "a thumbnail is at most 65,520 bytes" } }
        val (size, digest) = guard.exclusive {
            if (state != State.OPEN || owner.isLocked) throw VaultLockedException()
            try {
                val finished = writer.finish()
                writer.close()
                sink.sync()
                sink.close()
                state = State.COMMITTING
                finished to sha.finish()
            } catch (e: Exception) {
                dropLocked()
                throw e
            }
        }
        try {
            val entry = owner.commitDraft(id, tmpPath, size, digest, item, thumbnail)
            guard.exclusive { state = State.COMMITTED }
            return entry
        } catch (e: Exception) {
            guard.exclusive { state = State.GONE }
            runCatching { delete(tmpPath) }
            throw e
        } finally {
            owner.forgetDraft(this)
        }
    }

    /** Throws the draft away: key and buffer wiped, file deleted. Idempotent; a committed draft is left alone. */
    fun discard() {
        guard.exclusive { if (state == State.OPEN) dropLocked() }
        owner.forgetDraft(this)
    }

    /** Same as [discard]. */
    override fun close() = discard()

    /** [UnlockedVaultV2.lock]: as [discard], waiting for a [write] in flight. */
    internal fun dropForLock(): Unit = guard.exclusive { if (state == State.OPEN) dropLocked() }

    /** Under [guard]. */
    private fun dropLocked() {
        state = State.GONE
        writer.close()
        runCatching { sha.finish() }
        runCatching { sink.close() }
        runCatching { delete(tmpPath) }
    }
}
