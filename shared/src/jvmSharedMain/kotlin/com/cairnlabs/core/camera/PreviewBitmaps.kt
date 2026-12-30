package com.cairnlabs.core.camera

/**
 * The locked camera's decoded previews (P17.2, review I2): **at most [capacity] images held at once**, each
 * decoded once while in use and erased as soon as no [Lease] on it is open. Two places showing the same preview
 * (the corner and a viewer page) share one image. Past the cap, the least recently asked-for is erased even if a
 * lease on it is still open (a page far off screen; it is decoded again on return). [close] erases everything,
 * and nothing is held after it. [I] is the platform image. Any thread; [decode] runs outside the lock.
 */
class PreviewBitmaps<I : Any>(
    private val capacity: Int,
    private val decode: (ByteArray, Int) -> I?,
    private val erase: (I) -> Unit,
) {
    internal class Entry<I>(val image: I, var users: Int)

    /** One user's hold on an image. [close] is idempotent and safe from any thread. */
    inner class Lease internal constructor(private val key: String, private val entry: Entry<I>) {
        val image: I get() = entry.image
        private var closed = false

        fun close() {
            val gone = synchronized(this@PreviewBitmaps) {
                if (closed) return
                closed = true
                entry.users--
                if (entry.users <= 0 && entries[key] === entry) entries.remove(key)?.image else null
            }
            gone?.let(erase)
        }
    }

    /** In access order: the first is the least recently asked for. */
    private val entries = LinkedHashMap<String, Entry<I>>(8, 0.75f, true)
    private var closed = false

    /** A hold on the image for [key], decoded from [bytes] to fit [longEdge] if it is not held; null if it will not decode. */
    fun acquire(key: String, bytes: ByteArray, longEdge: Int): Lease? {
        synchronized(this) {
            if (closed) return null
            entries[key]?.let {
                it.users++
                return Lease(key, it)
            }
        }
        val image = runCatching { decode(bytes, longEdge) }.getOrNull() ?: return null
        val gone = ArrayList<I>()
        val lease: Lease? = synchronized(this) {
            val existing = entries[key]
            when {
                closed -> {
                    gone += image
                    null
                }
                existing != null -> {
                    // Decoded twice at once: keep the first.
                    gone += image
                    existing.users++
                    Lease(key, existing)
                }
                else -> {
                    val entry = Entry(image, 1)
                    entries[key] = entry
                    while (entries.size > capacity) {
                        val oldest = entries.keys.first()
                        gone += entries.remove(oldest)!!.image
                    }
                    Lease(key, entry)
                }
            }
        }
        gone.forEach(erase)
        return lease
    }

    /** How many images are held now. */
    val held: Int get() = synchronized(this) { entries.size }

    /** The session ended: every image is erased, and nothing is decoded again. */
    fun close() {
        val all = synchronized(this) {
            closed = true
            entries.values.map { it.image }.also { entries.clear() }
        }
        all.forEach(erase)
    }
}
