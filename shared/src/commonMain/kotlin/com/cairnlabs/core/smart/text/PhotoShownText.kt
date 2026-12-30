package com.cairnlabs.core.smart.text

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.smartEntry
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartShard

/** One line read from a photo, as shown: its text and its four corners (§27.2.1: x and y from 0 to 65535). */
class PhotoTextLine(val text: String, val corners: IntArray)

/**
 * The lines text reading saved for a photo, for its text view. Strings, since a screen and the clipboard take only
 * those: they live while the text view is open, and are made only while the vault is open. Worker thread; a lock
 * mid-read throws.
 */
object PhotoShownText {
    fun load(vault: UnlockedVaultV2, item: ItemV2, now: Long): List<PhotoTextLine> {
        val saved = vault.smartEntry(SmartShard.KIND_TEXT, TEXT_MODEL_ID, item.id, now) ?: return emptyList()
        val lines = try { TextData.decode(saved) } finally { VaultCrypto.wipe(saved) }
        try {
            check(!vault.isLocked) { "locked" }
            return lines.map { PhotoTextLine(it.text.decodeToString(), it.corners.copyOf()) }
        } finally {
            lines.forEach { it.wipe() }
        }
    }
}
