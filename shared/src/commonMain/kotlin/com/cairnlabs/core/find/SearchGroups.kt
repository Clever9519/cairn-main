package com.cairnlabs.core.find

import com.cairnlabs.core.format.v2.ItemV2

/**
 * The groups of the new look's search page (Owner 2026-12-27), in the order they stand, each with its own "See all". A person
 * who fits comes before them, under their own key ([ResultRun.person]).
 */
enum class SearchGroup(val key: String, val title: String) {
    TEXT("text", "Text in photos"),
    OBJECTS("objects", "Objects in photos"),

    /** Its title has the word that was typed. */
    COLOURS("colours", ""),
    NAME("name", "Photos by name"),
    NOTES("notes", "Notes"),
    FILES("files", "Files"),
    AUDIO("audio", "Audio"),
    ;

    companion object {
        /** Whether [key] is a group of photos: its "See all" is the Photos grid. That of any other is on the search page itself. */
        fun ofPhotos(key: String?): Boolean = key == TEXT.key || key == OBJECTS.key || key == COLOURS.key || key == NAME.key
    }
}

object OtherResults {
    /** The groups that are not photos: what fits [terms] among [items], newest first. Empty groups are left out. */
    fun of(items: List<ItemV2>, terms: List<String>, audioLabel: (ItemV2) -> String): Map<SearchGroup, List<ItemV2>> {
        if (terms.isEmpty()) return emptyMap()
        val found = LinkedHashMap<SearchGroup, MutableList<ItemV2>>()
        for (item in items) {
            val group = when (item.mediaType) {
                ItemV2.MEDIA_NOTE -> SearchGroup.NOTES
                ItemV2.MEDIA_FILE -> SearchGroup.FILES
                ItemV2.MEDIA_AUDIO -> SearchGroup.AUDIO
                else -> continue
            }
            if (ItemSearch.matches(item, terms, if (group == SearchGroup.AUDIO) audioLabel(item) else "")) found.getOrPut(group) { ArrayList() } += item
        }
        return found.mapValues { (_, list) -> list.sortedByDescending { it.addedAt } }
    }
}
