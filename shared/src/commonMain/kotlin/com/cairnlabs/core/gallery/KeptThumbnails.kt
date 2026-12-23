package com.cairnlabs.core.gallery

import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.format.ObjectId

/**
 * One thumbnail source per open vault (P22 B2). The gallery is built again each
 * time it comes back from a Vault page; its thumbnails are not: [borrow] gives
 * every gallery of the same vault the same source, wrapped so that closing the
 * gallery leaves it.
 *
 * Nothing here wipes at the lock: **the vault closes the source's cache when it
 * locks**, as every cache made from it, and [forget] then drops the reference.
 * A different vault object (the next unlock, a decoy) never sees the last one's
 * source: that is closed, and a new one made. Any thread.
 */
class KeptThumbnails<V : Any, I>(private val make: (V) -> ThumbnailSource<I>) {

    private val guard = UseGuard()
    private var vault: V? = null
    private var source: ThumbnailSource<I>? = null

    /** The source for [open], made on first use. Closing what is returned does nothing. */
    fun borrow(open: V): ThumbnailSource<I> {
        val kept = guard.exclusive {
            source?.takeIf { vault === open } ?: run {
                val last = source
                source = null
                vault = null
                last?.close()
                make(open).also {
                    source = it
                    vault = open
                }
            }
        }
        return Borrowed(kept)
    }

    /** Memory pressure: drops what is not on screen, whether or not a gallery exists now. */
    fun trim() {
        guard.exclusive { source }?.clear()
    }

    /** The vault locked (it closes the source's cache itself): holds neither it nor the vault. */
    fun forget() {
        guard.exclusive {
            source = null
            vault = null
        }
    }

    private class Borrowed<I>(private val source: ThumbnailSource<I>) : ThumbnailSource<I> {
        override fun lease(id: ObjectId): ThumbnailLease<I>? = source.lease(id)
        override fun leaseIfCached(id: ObjectId): ThumbnailLease<I>? = source.leaseIfCached(id)
        override fun clear() = source.clear()
        override fun close() {}
    }
}
