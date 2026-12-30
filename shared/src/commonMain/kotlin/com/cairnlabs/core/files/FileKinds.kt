package com.cairnlabs.core.files

import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.MediaSniffer

enum class FileKind { SCAN, PDF, TEXT, OTHER }

fun fileKindOf(item: ItemV2): FileKind {
    if (item.source == ItemV2.SOURCE_SCANNER) return FileKind.SCAN
    return when (normalizedMime(item.mimeType)) {
        "application/pdf" -> FileKind.PDF
        "text/plain", "text/markdown", "text/csv" -> FileKind.TEXT
        else -> FileKind.OTHER
    }
}

/** Where something the user adds goes: the photo and video library, or Files. */
sealed interface AddedRoute {
    data object Media : AddedRoute
    data class File(val mimeType: String) : AddedRoute
}

private const val OCTET_STREAM = "application/octet-stream"

/** The longest type kept: RFC 6838's limit for each half, applied to the whole. */
private const val MAX_MIME_CHARS = 127

/** RFC 6838 restricted names, lower case: `type/subtype`, each starting with a letter or digit. */
private val MIME_TOKEN = Regex("[a-z0-9][a-z0-9!#$&^_.+-]*/[a-z0-9][a-z0-9!#$&^_.+-]*")

/**
 * A file type as the vault keeps and hands it on: no parameters, lower case,
 * a plain `type/subtype` of at most 127 characters. Null for anything else
 * (junk, a type with no subtype, a provider's 10 KB string), so the caller
 * falls back to what it knows.
 */
fun normalizedMime(raw: String?): String? {
    val type = raw?.substringBefore(';')?.trim()?.lowercase() ?: return null
    return type.takeIf { it.length <= MAX_MIME_CHARS && MIME_TOKEN.matches(it) }
}

/** The type put on an intent for a stored file: [normalizedMime], or `application/octet-stream`. */
fun outgoingMime(stored: String?): String = normalizedMime(stored) ?: OCTET_STREAM

private val EXTENSION_TYPES = mapOf(
    "txt" to "text/plain",
    "md" to "text/markdown",
    "csv" to "text/csv",
    "pdf" to "application/pdf",
    "doc" to "application/msword",
    "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "xls" to "application/vnd.ms-excel",
    "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "ppt" to "application/vnd.ms-powerpoint",
    "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    "odt" to "application/vnd.oasis.opendocument.text",
    "ods" to "application/vnd.oasis.opendocument.spreadsheet",
    "odp" to "application/vnd.oasis.opendocument.presentation",
)

private val AUDIO_EXTENSIONS = mapOf(
    "mp3" to "audio/mpeg",
    "m4a" to "audio/mp4",
    "aac" to "audio/aac",
    "wav" to "audio/wav",
    "ogg" to "audio/ogg",
    "oga" to "audio/ogg",
    "opus" to "audio/opus",
    "flac" to "audio/flac",
    "amr" to "audio/amr",
    "3gp" to "audio/3gpp",
)

/**
 * The type to keep for a sound file the Audio tab imports (P18.1 follow-up, FEEDBACK 2026-11-17):
 * the provider's own `audio/...` type, or, when it gives none or only "octet-stream" or
 * "application/ogg", the one the file's extension names. Null for anything that is not sound.
 */
fun audioMimeFor(declaredMime: String?, name: String?): String? {
    val declared = normalizedMime(declaredMime)
    if (declared != null && declared.startsWith("audio/")) return declared
    if (declared != null && declared != OCTET_STREAM && declared != "application/ogg") return null
    val ext = name?.substringAfterLast('.', "")?.lowercase().orEmpty()
    return AUDIO_EXTENSIONS[ext]
}

/** An MP4 or 3GP that may hold only sound. [certain]: its own brand says so (`M4A `); else only its type or its name does. */
class MaybeSound(val mimeType: String, val certain: Boolean)

/** The major brands of an MP4 made for sound alone: Apple's song or voice memo, audiobook and bought song. */
private val SOUND_BRANDS = setOf("M4A ", "M4B ", "M4P ")

/**
 * What a file picked in Files or shared in may be instead of a video, from its first bytes; null for everything else.
 * [MediaSniffer] calls every MP4 a video, also in a repair (spec §7.4), and stays so: only an import asks this. The
 * caller looks for a picture in the file before it believes it ([com.cairnlabs.core.imports.ItemPipeline]).
 */
fun maybeSound(head: ByteArray, declaredMime: String?, name: String?): MaybeSound? {
    val type = when (MediaSniffer.sniff(head).mimeType) {
        "video/mp4" -> "audio/mp4"
        "video/3gpp" -> "audio/3gpp"
        else -> return null
    }
    if (head.copyOfRange(8, 12).decodeToString() in SOUND_BRANDS) return MaybeSound(type, certain = true)
    return if (audioMimeFor(declaredMime, name) != null) MaybeSound(type, certain = false) else null
}

/** The usual extension for a file type the vault knows by name ("pdf" for `application/pdf`), or null. */
fun extensionForMime(mimeType: String): String? {
    val type = mimeType.substringBefore(';').trim().lowercase()
    return EXTENSION_TYPES.entries.firstOrNull { it.value == type }?.key
}

fun routeAdded(head: ByteArray, declaredMime: String?, name: String?): AddedRoute {
    val guess = MediaSniffer.sniff(head)
    if (guess.mediaType == ItemV2.MEDIA_PHOTO || guess.mediaType == ItemV2.MEDIA_VIDEO) {
        return AddedRoute.Media
    }
    if (guess.mimeType == "application/pdf") return AddedRoute.File(guess.mimeType)
    val declared = normalizedMime(declaredMime)
    if (declared != null && declared != OCTET_STREAM) return AddedRoute.File(declared)
    val ext = name?.substringAfterLast('.', "")?.lowercase().orEmpty()
    return AddedRoute.File(EXTENSION_TYPES[ext] ?: OCTET_STREAM)
}

/** A name safe to show: trimmed, no control or bidi characters, at most 255 characters. */
fun displayName(raw: String?): String {
    val cleaned = cleanName(raw)
    if (cleaned.length <= 255) return cleaned
    var end = 255
    if (cleaned[end - 1].isHighSurrogate()) end--
    return cleaned.substring(0, end)
}

private fun cleanName(raw: String?): String =
    raw.orEmpty().filterNot(::isHiddenControl).trim().ifEmpty { "File" }

/**
 * C0 and C1 controls, DEL, and the bidi controls that could make a name show
 * other than it is ("invoice\u202Efdp.exe" shown as "invoiceexe.pdf"):
 * ALM, LRM, RLM, the embeddings and overrides, and the isolates.
 */
private fun isHiddenControl(c: Char): Boolean = when (c.code) {
    in 0x00..0x1F, in 0x7F..0x9F -> true
    0x061C, 0x200E, 0x200F -> true
    in 0x202A..0x202E, in 0x2066..0x2069 -> true
    else -> false
}

private const val MAX_NAME_BYTES = 120
private const val MAX_EXTENSION_CHARS = 10
private val UNSAFE = setOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

/** A name safe to use inside a private folder: no separators, never `.` or `..`, at most 120 UTF-8 bytes. */
fun safeFileName(name: String, fallbackExt: String): String {
    var s = cleanName(name).map { if (it in UNSAFE) '_' else it }.joinToString("")
    if (s.startsWith('.')) s = "_" + s.substring(1)
    val dot = s.lastIndexOf('.')
    val hasExt = dot > 0 && s.length - dot - 1 in 1..MAX_EXTENSION_CHARS
    var stem = if (hasExt) s.substring(0, dot) else s
    val ext = when {
        hasExt -> s.substring(dot)
        fallbackExt.isNotBlank() -> "." + fallbackExt.trimStart('.')
        else -> ""
    }
    val budget = (MAX_NAME_BYTES - ext.encodeToByteArray().size).coerceAtLeast(0)
    while (stem.isNotEmpty() && stem.encodeToByteArray().size > budget) {
        var cut = stem.length - 1
        if (cut > 0 && stem[cut].isLowSurrogate() && stem[cut - 1].isHighSurrogate()) cut--
        stem = stem.substring(0, cut)
    }
    if (stem.isEmpty()) stem = "_"
    return stem + ext
}

/**
 * The extension a photo, video or recording keeps when it leaves the vault as stored (P21.22): its own type's, so a
 * HEIC stays `.heic` and an MKV `.mkv`. "bin" for a type the vault does not name.
 */
fun sharedExtension(mimeType: String): String = when (mimeType.substringBefore(';').trim().lowercase()) {
    "image/jpeg", "image/jpg", "image/pjpeg" -> "jpg"
    "image/png" -> "png"
    "image/gif" -> "gif"
    "image/webp" -> "webp"
    "image/tiff" -> "tif"
    "image/heic", "image/heic-sequence" -> "heic"
    "image/heif", "image/heif-sequence" -> "heif"
    "image/avif" -> "avif"
    "video/mp4" -> "mp4"
    "video/quicktime" -> "mov"
    "video/3gpp" -> "3gp"
    "video/x-matroska" -> "mkv"
    "video/webm" -> "webm"
    "audio/aac", "audio/aacp" -> "aac"
    else -> extensionForMime(mimeType) ?: AUDIO_EXTENSIONS.entries.firstOrNull { it.value == mimeType.lowercase() }?.key ?: "bin"
}

/** The name suggested when a photo, video or recording with no name of its own is saved to the device (P21.22). */
fun mediaExportName(item: ItemV2): String = when (item.mediaType) {
    ItemV2.MEDIA_VIDEO -> "video"
    ItemV2.MEDIA_AUDIO -> "recording"
    else -> "photo"
}
