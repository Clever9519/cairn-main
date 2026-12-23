package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.format.ObjectId

/**
 * Decrypted thumbnails kept in memory for the gallery grid, wiped on lock
 * (docs/VAULT_FORMAT.md §6.4, P4.4). Nothing here ever touches the disk.
 *
 * Generic over what it holds: decrypted bytes today, decoded bitmaps once the
 * grid exists. [sizeOf] measures an entry and [wipe] destroys it; the cache
 * calls [wipe] exactly once for every value it was given, whether that value
 * was cached, evicted, replaced, refused or left over at [close].
 *
 * - **Least recently used goes first** once the entries add up to more than
 *   [maxBytes]. An entry bigger than [maxBytes] is used once and wiped.
 * - **A value in use is never wiped under its reader.** [use] pins the entry
 *   for the length of its block; evicting a pinned entry takes it out of the
 *   cache at once and wipes it when the last block using it returns.
 * - **[leaseIfCached] never loads** (P22 B2): a hit is leased at once, on any
 *   thread; a miss, or a closed cache, is null.
 * - **[close] waits for every block in flight**, so once it returns nothing
 *   it held is left unwiped. Called from inside a block (on that thread), it
 *   cannot wait; it closes, and the pinned entries are wiped as their blocks
 *   end.
 * - **A load that races [remove] or [clear] is not cached.** A thumbnail read
 *   just before its item was deleted is shown once and wiped, not kept.
 * - **A [Lease] pins an entry until it is closed** (P6.1): the grid holds one
 *   for each tile on screen, since drawing happens after any block would have
 *   returned. Trimming skips leased entries. **[close] wipes leased values at
 *   once**, without waiting for the leases: the screen goes away after the
 *   lock, and the plaintext must not outlive it. A leased value is wiped
 *   exactly once, then; closing the lease later does not wipe it again.
 */
/** A pin on one cached thumbnail, held until [close] (P6.1). Idempotent; any thread. */
interface ThumbnailLease<T> : AutoCloseable {
    /** Belongs to the cache: do not keep it past [close], wipe it, or recycle it. Wiped at once if the cache closes. */
    val value: T
}

class ThumbnailCache<T : Any>(
    val maxBytes: Long,
    private val sizeOf: (T) -> Long,
    private val wipe: (T) -> Unit,
) : AutoCloseable {

    init {
        require(maxBytes >= 0) { "maxBytes must not be negative" }
    }

    private class Entry<T>(val value: T, val size: Long) {
        /** Blocks and leases using it. */
        var pins = 0

        /** Of [pins], how many are leases. */
        var leases = 0
        var evicted = false
        var wiped = false
    }

    private inner class LeaseImpl(private val entry: Entry<T>) : ThumbnailLease<T> {
        override val value: T get() = entry.value
        private var closed = false

        override fun close() {
            val first = state.exclusive {
                if (closed) false else {
                    closed = true
                    true
                }
            }
            if (first) unpin(entry, lease = true)
        }
    }

    /** Every entry with a lease open, cached or evicted, so [close] can wipe them at once. */
    private val leased = LinkedHashSet<Entry<T>>()

    /** Held shared by every [use]; [close] takes it exclusively to wait them out. */
    private val inFlight = UseGuard()

    /** A mutex around everything below. Never held while a caller's code runs. */
    private val state = UseGuard()

    // Insertion-ordered; a hit moves its entry to the end, so the head is the least recent.
    private val entries = LinkedHashMap<ObjectId, Entry<T>>()
    private var totalBytes = 0L
    private var closed = false

    /** Bumped by [remove] and [clear], so a load that started before either is not cached. */
    private var invalidations = 0L

    /** Total size of the cached entries. Entries evicted but still pinned are not counted. */
    val sizeBytes: Long get() = state.exclusive { totalBytes }

    val count: Int get() = state.exclusive { entries.size }

    val isClosed: Boolean get() = state.exclusive { closed }

    /**
     * Runs [block] with the entry for [id], loading it with [load] on a miss.
     * Returns null, without calling [block], if [load] returns null.
     *
     * The value passed to [block] belongs to the cache: [block] must not keep
     * it, wipe it, or hand it to anything that outlives the call.
     *
     * [load] runs outside the cache's mutex, so two threads missing the same id
     * may both load it; the later one replaces the earlier one, which is wiped.
     *
     * @throws IllegalStateException if the cache is closed, before or during the call.
     */
    fun <R> use(id: ObjectId, load: () -> T?, block: (T) -> R): R? = inFlight.shared {
        val entry = pin(id) ?: run {
            val startedAt = state.exclusive {
                check(!closed) { CLOSED }
                invalidations
            }
            val loaded = load() ?: return@shared null
            insertPinned(id, loaded, startedAt)
        }
        try {
            block(entry.value)
        } finally {
            unpin(entry)
        }
    }

    /**
     * Pins the entry for [id], loading it with [load] on a miss, until the
     * returned [Lease] is closed. Null if [load] returns null.
     *
     * @throws IllegalStateException if the cache is closed.
     */
    fun lease(id: ObjectId, load: () -> T?): ThumbnailLease<T>? {
        val entry = pin(id, lease = true) ?: run {
            val startedAt = state.exclusive {
                check(!closed) { CLOSED }
                invalidations
            }
            val loaded = load() ?: return null
            insertPinned(id, loaded, startedAt, lease = true)
        }
        return LeaseImpl(entry)
    }

    /**
     * Pins the entry for [id] only if it is already cached, until the returned
     * lease is closed (P22 B2): for a tile coming back on screen, with no wait
     * for the worker. Null on a miss and once the cache is closed; never loads
     * and never throws. The check and the pin are one step, so [close] cannot
     * slip between them: it wipes a lease returned here like any other.
     */
    fun leaseIfCached(id: ObjectId): ThumbnailLease<T>? {
        val entry = state.exclusive { if (closed) null else pinHeld(id, lease = true) } ?: return null
        return LeaseImpl(entry)
    }

    /** Takes [id] out of the cache and wipes it (once no block is using it). */
    fun remove(id: ObjectId) {
        state.exclusive {
            invalidations++
            entries.remove(id)?.let { evict(it) }
        }
    }

    /**
     * Wipes everything and stays open; for memory pressure. Does not wait for
     * blocks in flight: their entries are wiped as the blocks end.
     */
    fun clear() {
        state.exclusive {
            invalidations++
            evictAll()
        }
    }

    /**
     * Wipes everything and refuses every later [use]. Idempotent. Waits for
     * blocks in flight unless called from inside one.
     */
    override fun close() {
        state.exclusive {
            closed = true
            invalidations++
            evictAll()
            // Leases are not waited for: their values are wiped now (P6.1).
            for (entry in leased) wipeOnce(entry)
        }
        // Every pinned entry is now evicted and is wiped by its last unpin. Taking
        // the guard exclusively waits for those unpins. From inside a block the
        // wait would deadlock, so that case relies on the unpin alone.
        if (!inFlight.heldSharedByCurrentThread) inFlight.exclusive { }
    }

    // ---- Internals -------------------------------------------------------------

    private fun pin(id: ObjectId, lease: Boolean = false): Entry<T>? = state.exclusive {
        check(!closed) { CLOSED }
        pinHeld(id, lease)
    }

    /** The entry for [id], pinned, or null on a miss. Caller holds [state] and has checked [closed]. */
    private fun pinHeld(id: ObjectId, lease: Boolean): Entry<T>? {
        val entry = entries.remove(id) ?: return null
        entries[id] = entry // most recently used
        entry.pins++
        if (lease) {
            entry.leases++
            leased += entry
        }
        return entry
    }

    private fun insertPinned(id: ObjectId, value: T, startedAt: Long, lease: Boolean = false): Entry<T> {
        val size = try {
            sizeOf(value)
        } catch (e: Throwable) {
            wipe(value)
            throw e
        }
        return state.exclusive {
            if (closed) {
                wipe(value)
                throw IllegalStateException(CLOSED)
            }
            val entry = Entry(value, size)
            entry.pins = 1
            if (lease) {
                entry.leases = 1
                leased += entry
            }
            if (invalidations != startedAt || size > maxBytes) {
                // Used once by this block, then wiped; never visible to anyone else.
                entry.evicted = true
            } else {
                entries.remove(id)?.let { evict(it) }
                entries[id] = entry
                totalBytes += size
                trim()
            }
            entry
        }
    }

    private fun unpin(entry: Entry<T>, lease: Boolean = false) {
        state.exclusive {
            entry.pins--
            if (lease) {
                entry.leases--
                if (entry.leases == 0) leased -= entry
            }
            if (entry.evicted && entry.pins == 0) wipeOnce(entry)
        }
    }

    /** Caller holds [state]. */
    private fun wipeOnce(entry: Entry<T>) {
        if (entry.wiped) return
        entry.wiped = true
        wipe(entry.value)
    }

    /** Evicts least recently used entries until the total fits, skipping leased ones (on screen). Caller holds [state]. */
    private fun trim() {
        val iterator = entries.values.iterator()
        while (totalBytes > maxBytes && iterator.hasNext()) {
            val oldest = iterator.next()
            if (oldest.leases > 0) continue
            iterator.remove()
            evict(oldest)
        }
    }

    private fun evictAll() {
        val all = entries.values.toList()
        entries.clear()
        for (entry in all) evict(entry)
    }

    /** The entry is already out of [entries]. Caller holds [state]. */
    private fun evict(entry: Entry<T>) {
        if (entry.evicted) return
        entry.evicted = true
        totalBytes -= entry.size
        if (entry.pins == 0) wipeOnce(entry)
    }

    private companion object {
        const val CLOSED = "The thumbnail cache is closed."
    }
}
