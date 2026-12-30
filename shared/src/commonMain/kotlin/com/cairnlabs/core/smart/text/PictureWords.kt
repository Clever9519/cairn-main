package com.cairnlabs.core.smart.text

import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId

/**
 * The words read from one open area's pictures, folded ([TextFold]) and held in byte arrays for search, one array per line,
 * so a word never matches across two lines. Filled from the text shards after an unlock and after each indexing commit;
 * [wipe] at the lock zero-fills every array. Any thread.
 */
class PictureWords : com.cairnlabs.core.find.FoundWords {
    private val guard = UseGuard()
    private var lines: Map<ObjectId, List<ByteArray>> = emptyMap()
    /** [DocumentKinds] of each photo, from its lines. */
    private var kinds: Map<ObjectId, Int> = emptyMap()

    /** Replaces everything with what [entries] (item id to a shard's `data`) hold. Wipes the old arrays; leaves [entries] to the caller. */
    fun load(entries: Map<ObjectId, ByteArray>) {
        val next = HashMap<ObjectId, List<ByteArray>>(entries.size)
        for ((id, data) in entries) {
            val read = TextData.decode(data)
            if (read.isEmpty()) continue
            next[id] = read.map { line -> TextFold.fold(line.text).also { line.wipe() } }
        }
        val nextKinds = HashMap<ObjectId, Int>()
        for ((id, folded) in next) DocumentKinds.of(folded).takeIf { it != 0 }?.let { nextKinds[id] = it }
        val old = guard.exclusive { lines.also { lines = next; kinds = nextKinds } }
        old.values.forEach { list -> list.forEach(VaultCrypto::wipe) }
    }

    /** True when a line read from [item] holds [foldedWord], or [item] is a document of the kind it names ([DocumentKinds]). */
    override fun has(item: ObjectId, foldedWord: ByteArray): Boolean = guard.exclusive {
        lines[item]?.any { TextFold.contains(it, foldedWord) } == true ||
            DocumentKinds.asked(foldedWord).let { k -> k != 0 && ((kinds[item] ?: 0) and k) != 0 }
    }

    /** [DocumentKinds] of [item], 0 for none. */
    fun kindsOf(item: ObjectId): Int = guard.exclusive { kinds[item] ?: 0 }

    /** Zero-fills and forgets what was read from any item not in [live]. */
    fun retain(live: Set<ObjectId>) {
        val gone = guard.exclusive {
            val drop = lines.filterKeys { it !in live }
            if (drop.isNotEmpty()) {
                lines = lines.filterKeys { it in live }
                kinds = kinds.filterKeys { it in live }
            }
            drop
        }
        gone.values.forEach { list -> list.forEach(VaultCrypto::wipe) }
    }

    /** True when any line was read from [item]: its viewer offers Copy text. */
    fun hasText(item: ObjectId): Boolean = guard.exclusive { lines[item]?.isNotEmpty() == true }

    override val isEmpty: Boolean get() = guard.exclusive { lines.isEmpty() }

    fun wipe() = load(emptyMap())
}
