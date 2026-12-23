package com.cairnlabs.core.find

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.ui.VaultTab

/**
 * Search over notes and names (P16.3, decisions 5 and 6). Case-insensitive,
 * every word typed must appear somewhere, accents are not folded. It reads
 * only what the manifest holds: the note, a file's or recording's name, a
 * note item's title and its short preview, never decrypted content.
 */
object ItemSearch {
    private val spaces = Regex("\\s+")

    /** Lower-cased words of [query]; empty when it is blank. */
    fun terms(query: String): List<String> =
        query.lowercase().split(spaces).filter { it.isNotEmpty() }

    /**
     * True if every term is in [item]'s note, name, title or preview, or in
     * [label] (a name shown on screen but not stored, such as a recording's
     * automatic name). No terms: true.
     */
    fun matches(item: ItemV2, terms: List<String>, label: String = ""): Boolean {
        if (terms.isEmpty()) return true
        // Joined by a new line, so a word cannot match across two fields.
        val haystack = listOf(item.caption, item.originalName, item.title, item.preview, label).joinToString("\n").lowercase()
        return terms.all { it in haystack }
    }

    /** How many of [items] match in each tab, by the tabs' own scopes: photos and videos, audio, files, notes. */
    fun counts(items: List<ItemV2>, terms: List<String>, audioLabel: (ItemV2) -> String): Map<VaultTab, Int> {
        // The Vault tab holds no items (P21.3), so it has no count.
        val counts = VaultTab.entries.filter { it != VaultTab.VAULT }.associateWithTo(LinkedHashMap()) { 0 }
        for (item in items) {
            val tab = when (item.mediaType) {
                ItemV2.MEDIA_PHOTO, ItemV2.MEDIA_VIDEO -> VaultTab.PHOTOS
                ItemV2.MEDIA_AUDIO -> VaultTab.AUDIO
                ItemV2.MEDIA_FILE -> VaultTab.FILES
                ItemV2.MEDIA_NOTE -> VaultTab.NOTES
                else -> continue
            }
            val label = if (tab == VaultTab.AUDIO) audioLabel(item) else ""
            if (matches(item, terms, label)) counts[tab] = counts.getValue(tab) + 1
        }
        return counts
    }
}

/** The search text, one per open vault, shared by the four tabs (decision 5). Main thread. */
class VaultSearch {
    var query by mutableStateOf("")

    /** The search field is open (on whichever tab). Stays open across tabs; closing clears the text. */
    var open by mutableStateOf(false)
        private set

    val terms: List<String> get() = ItemSearch.terms(query)
    val active: Boolean get() = terms.isNotEmpty()

    fun openSearch() {
        open = true
    }

    /** Closes the field and forgets the text, for every tab. */
    fun close() {
        open = false
        query = ""
    }
}
