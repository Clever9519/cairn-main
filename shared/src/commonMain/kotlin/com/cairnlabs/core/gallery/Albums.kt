package com.cairnlabs.core.gallery

import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.ObjectId

/** One album as the album row shows it (P16.1). */
data class AlbumTile(
    val album: Album,
    /** How many items in the vault are in it. */
    val count: Int,
    /** The item whose thumbnail stands for it, or null when it is empty. */
    val cover: ItemV2?,
)

/**
 * The screens' rules for album names (P16.1, decision 9). The spec allows any
 * UTF-8 string; these are a screen rule only, so the engine does not check them.
 */
object AlbumNames {
    /** Characters as the person sees them: an emoji counts as one. */
    const val MAX_LENGTH = 40

    enum class Problem { EMPTY, TOO_LONG, TAKEN }

    /** Counts code points, so a character outside the BMP (an emoji) is one, not two. */
    fun length(text: String): Int = text.count { !it.isLowSurrogate() }

    /** [input] cut to [MAX_LENGTH] characters, for the text field; never splits a surrogate pair. */
    fun clip(input: String): String {
        var seen = 0
        for (i in input.indices) {
            if (input[i].isLowSurrogate()) continue
            if (seen == MAX_LENGTH) return input.substring(0, i)
            seen++
        }
        return input
    }

    /**
     * Null if [name] (trimmed) may be used, else why not. A name another album
     * in [albums] has, ignoring case, is taken; [renaming] is the album being
     * renamed, whose own name does not count.
     */
    fun check(name: String, albums: List<Album>, renaming: ObjectId? = null): Problem? {
        val trimmed = name.trim()
        return when {
            trimmed.isEmpty() -> Problem.EMPTY
            length(trimmed) > MAX_LENGTH -> Problem.TOO_LONG
            albums.any { it.id != renaming && it.name.trim().equals(trimmed, ignoreCase = true) } -> Problem.TAKEN
            else -> null
        }
    }

    /** [noun] is "album", or "folder" on the Files tab (P20.4). */
    fun message(problem: Problem, noun: String = "album"): String = when (problem) {
        Problem.EMPTY -> "Give the $noun a name."
        Problem.TOO_LONG -> "At most $MAX_LENGTH characters."
        Problem.TAKEN -> "Another $noun has this name."
    }
}

object AlbumCovers {
    /**
     * The chosen cover if it is still in the album, otherwise the newest item
     * in it by the grid's order, otherwise none (decision 9).
     */
    fun coverOf(album: Album, items: List<ItemV2>): ItemV2? {
        val inAlbum = items.filter { album.id in it.albumIds }
        album.coverItemId?.let { chosen -> inAlbum.firstOrNull { it.id == chosen }?.let { return it } }
        return GalleryOrder.sort(inAlbum).firstOrNull()
    }

    /** Every album as a tile, newest album first. */
    fun tiles(albums: List<Album>, items: List<ItemV2>): List<AlbumTile> =
        albums
            .sortedWith(compareByDescending<Album> { it.createdAt }.thenBy { it.id.toHex() })
            .map { album -> AlbumTile(album, items.count { album.id in it.albumIds }, coverOf(album, items)) }
}
