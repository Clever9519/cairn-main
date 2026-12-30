package com.cairnlabs.core.find

import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2

/**
 * The vault's items by their key, made once for each state of the vault: a page asks for every tile as it draws, and for
 * every chosen key. Main thread.
 */
class IphoneItemIndex(private val vault: UnlockedVaultV2) {
    private var madeFor = -1L
    private var made: Map<String, ItemV2> = emptyMap()

    internal var built = 0
        private set

    fun get(key: String): ItemV2? {
        if (vault.isLocked) {
            clear()
            return null
        }
        val now = vault.manifest.generation
        if (now != madeFor) {
            made = vault.items.associateBy { it.id.toHex() }
            madeFor = now
            built++
        }
        return made[key]
    }

    fun clear() {
        made = emptyMap()
        madeFor = -1L
    }
}

/** The items of [vault] under [keys], in their order: what Share and Delete act on. None once it is locked; one that has gone is left out. */
internal fun itemsUnder(vault: UnlockedVaultV2, keys: List<String>): List<ItemV2> {
    if (vault.isLocked) return emptyList()
    val byKey = vault.items.associateBy { it.id.toHex() }
    return keys.mapNotNull { byKey[it] }
}
