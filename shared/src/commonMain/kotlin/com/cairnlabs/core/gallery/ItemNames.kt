package com.cairnlabs.core.gallery

import com.cairnlabs.core.files.displayName
import com.cairnlabs.core.files.sharedExtension

/** A photo's or video's name as it is renamed: the part the owner edits, and the [extension] (with its dot) that stays. */
data class EditableName(val stem: String, val extension: String)

/**
 * P21.24: renaming a photo or video. The extension is never typed away: it is the name's own, or, for a name without
 * one, the item's type's, so Save to device still suggests a file that opens.
 */
object ItemNames {

    private const val MAX_CHARS = 255
    private const val MAX_EXTENSION_CHARS = 5

    fun parts(originalName: String, mimeType: String): EditableName {
        val dot = originalName.lastIndexOf('.')
        val own = if (dot > 0) originalName.substring(dot + 1) else ""
        if (own.length in 1..MAX_EXTENSION_CHARS && own.all { it.isLetterOrDigit() }) {
            return EditableName(originalName.substring(0, dot), originalName.substring(dot))
        }
        val byType = sharedExtension(mimeType)
        return EditableName(originalName, if (byType == "bin") "" else ".$byType")
    }

    /** The name to keep for [typed] with [extension] (not added twice), at most 255 characters; blank means no name. */
    fun join(typed: String, extension: String): String {
        var stem = typed.trim()
        if (extension.isNotEmpty() && stem.endsWith(extension, ignoreCase = true)) stem = stem.dropLast(extension.length)
        if (stem.isBlank()) return ""
        var end = minOf(stem.length, MAX_CHARS - extension.length)
        if (stem[end - 1].isHighSurrogate()) end--
        return displayName(displayName(stem.substring(0, end)) + extension)
    }
}
