package com.cairnlabs.core.engine

import com.cairnlabs.core.format.ObjectId

/**
 * The vault's thumbnails through a [ThumbnailCache] (P4.4). Made by
 * [UnlockedVault.thumbnails] or [UnlockedVault.thumbnailBytes]; the photo
 * viewer's decoded photos use the same class ([UnlockedVault.decodedItems],
 * P6.3).
 *
 * The vault closes every one of these when it locks, after wiping its keys,
 * and drops an item's entry from each when the item is deleted. So nothing
 * decrypted outlives the lock, and the caller has nothing to remember.
 *
 * A miss decrypts the thumbnail and passes the bytes to `decode`. Unless
 * `decode` returns that same array, the bytes are wiped as soon as it
 * returns, or throws.
 */
class VaultThumbnails<T : Any> internal constructor(
    /** True once the vault that made this cache has locked. */
    private val isLocked: () -> Boolean,
    private val cache: ThumbnailCache<T>,
    /** Decrypts and decodes one item's entry, or null if there is none. Wipes any plaintext it makes. */
    private val load: (ObjectId) -> T?,
    private val onClose: (VaultThumbnails<*>) -> Unit,
) : AutoCloseable {

    val maxBytes: Long get() = cache.maxBytes

    /** Size of what is cached now. */
    val sizeBytes: Long get() = cache.sizeBytes

    val count: Int get() = cache.count

    /**
     * Runs [block] with item [id]'s thumbnail, decrypting it on a miss.
     * Returns null, without calling [block], if the item has no thumbnail.
     *
     * The value belongs to the cache: [block] must not keep it, wipe it, or
     * hand it to anything that outlives the call. Locking the vault waits for
     * [block] to return, then wipes the value.
     *
     * @throws ItemNotFoundException if the item is not in the vault.
     * @throws VaultLockedException if the vault is locked, before or during the call.
     * @throws IllegalStateException if this cache was closed by its owner.
     */
    fun <R> use(id: ObjectId, block: (T) -> R): R? {
        if (isLocked()) throw VaultLockedException()
        return try {
            cache.use(id, { load(id) }, block)
        } catch (e: IllegalStateException) {
            if (isLocked()) throw VaultLockedException()
            throw e
        }
    }

    /**
     * Item [id]'s thumbnail, decrypting it on a miss, pinned until the lease
     * is closed: for a grid tile while it is on screen (P6.1). Null if the
     * item has no thumbnail. Locking the vault wipes the value at once, lease
     * or not; close the lease anyway when the tile goes.
     *
     * @throws ItemNotFoundException if the item is not in the vault.
     * @throws VaultLockedException if the vault is locked.
     */
    fun lease(id: ObjectId): ThumbnailLease<T>? {
        if (isLocked()) throw VaultLockedException()
        return try {
            cache.lease(id) { load(id) }
        } catch (e: IllegalStateException) {
            if (isLocked()) throw VaultLockedException()
            throw e
        }
    }

    /**
     * Item [id]'s thumbnail only if it is already decrypted here, leased as by
     * [lease] (P22 B2). Never decrypts. Null on a miss, once this cache is
     * closed, and once the vault is locked.
     */
    fun leaseIfCached(id: ObjectId): ThumbnailLease<T>? = if (isLocked()) null else cache.leaseIfCached(id)

    /** Wipes everything cached and stays usable; for memory pressure. */
    fun clear() = cache.clear()

    /** Wipes everything cached; later uses throw. The vault stays unlocked. */
    override fun close() {
        try {
            cache.close()
        } finally {
            onClose(this)
        }
    }

    internal fun remove(id: ObjectId) = cache.remove(id)

    /** Closes for the lock. Waits for blocks in flight; see [ThumbnailCache.close]. */
    internal fun closeForLock() = cache.close()
}
