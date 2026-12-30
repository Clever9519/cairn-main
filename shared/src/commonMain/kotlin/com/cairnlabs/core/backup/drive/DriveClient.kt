package com.cairnlabs.core.backup.drive

import com.cairnlabs.core.backup.auto.PendingUpload
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.io.RandomAccessSource
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Where the client gets the access token (P10.8, decision 5). The token lives
 * in memory for one run and is never stored. Both calls throw
 * [DestinationException] with SIGNED_OUT or UNREACHABLE.
 */
interface DriveTokens {
    fun get(): String

    /** A new token after [old] was refused with a 401. */
    fun refresh(old: String): String
}

/** [sha256]: Drive's own SHA-256 of the file's bytes, 64 lower-case hex digits (§26.14); null when Drive gave none. */
class DriveFile(val id: String, val name: String, val size: Long, val modifiedTime: String, val sha256: String? = null)

/**
 * The few Drive v3 calls the backup needs, over [http] (CLAUDE.md rule 3: only
 * the gate-checked transport). Everything is in the app's hidden appDataFolder.
 *
 * Every request carries `Authorization: Bearer <token>`. Errors map as
 * decision 8 says and only [DestinationException] leaves; its messages are
 * fixed strings and it never carries a cause, so no token, URL, session
 * address or response body can end up in a log (rule 2).
 *
 * Uploads are resumable, in [CHUNK] pieces. [sleep] takes milliseconds.
 * Not thread safe: one run uses one client.
 */
class DriveClient(
    private val http: HttpTransport,
    private val tokens: DriveTokens,
    private val sleep: (Long) -> Unit,
    private val random: () -> Double,
) {
    private var token: String? = null

    /** The id of the oldest folder named [nameHex] (hex digits only) in appDataFolder, or null. */
    fun findFolder(nameHex: String): String? = findFolders(nameHex).firstOrNull()

    /**
     * The ids of every folder named [nameHex] in appDataFolder, oldest first
     * (by `createdTime`, then id). Drive allows two folders of one name and
     * answers a listing in no promised order, so the order is made here.
     */
    fun findFolders(nameHex: String): List<String> {
        val q = "name = '$nameHex' and mimeType = '$FOLDER_MIME' and '$APP_DATA' in parents and trashed = false"
        val response = call(
            "GET", FILES,
            query = listOf("spaces" to APP_DATA, "q" to q, "fields" to "files(id,name,createdTime)"),
            ok = SUCCESS,
        )
        return decode<FileList>(response).files
            .sortedWith(compareBy<FileDto>({ it.createdTime }, { it.id }))
            .map { it.id }
    }

    /**
     * Makes the folder, unless an earlier try already did. A create is never
     * re-posted blindly: if Drive made the folder and the answer was lost or
     * late (a 429 or 5xx), the next try would make a second folder of the same
     * name. So after such a failure the folder is looked up first, and used if
     * it is there.
     */
    fun createFolder(nameHex: String): String {
        val metadata = buildJsonObject {
            put("name", nameHex)
            put("mimeType", FOLDER_MIME)
            putJsonArray("parents") { add(JsonPrimitive(APP_DATA)) }
        }.toBytes()
        var retries = 0
        while (true) {
            try {
                val response = call(
                    "POST", FILES,
                    query = listOf("fields" to "id"),
                    headers = JSON_HEADERS,
                    body = metadata,
                    ok = SUCCESS,
                    retryTransient = false,
                )
                return decode<FileDto>(response).id
            } catch (e: TransientAnswer) {
                if (retries == RETRIES) throw DestinationException(Problem.FAILED)
                sleep(backoff(retries))
                retries++
                findFolder(nameHex)?.let { return it }
            }
        }
    }

    /**
     * Whether [folderId] holds a file named [name] now (P35.21): one small request, or a few where Drive answers in several pages. "No" only
     * after the last of them: a phone asks this way whether it was removed. [name] is ours: hex, slashes and letters.
     */
    fun hasFile(folderId: String, name: String): Boolean {
        val q = "name = '$name' and '$folderId' in parents and trashed = false"
        var pageToken: String? = null
        do {
            val query = mutableListOf("spaces" to APP_DATA, "q" to q, "fields" to "nextPageToken,files(id,name)")
            pageToken?.let { query += "pageToken" to it }
            val page = decode<FileList>(call("GET", FILES, query = query, ok = SUCCESS))
            if (page.files.isNotEmpty()) return true
            pageToken = page.nextPageToken
        } while (pageToken != null)
        return false
    }

    /**
     * The file named [name] in [folderId] now, the newest if there are several of that name, or null (step 2, part A): what [hasFile]
     * asks, with the file's id, size and, where Google gives it, SHA-256. One small request, whatever the folder holds.
     */
    fun findFile(folderId: String, name: String): DriveFile? {
        val files = mutableListOf<DriveFile>()
        var pageToken: String? = null
        do {
            val query = mutableListOf(
                "spaces" to APP_DATA,
                "q" to "name = '$name' and '$folderId' in parents and trashed = false",
                "fields" to "nextPageToken,files($FILE_FIELDS)",
            )
            pageToken?.let { query += "pageToken" to it }
            val page = decode<FileList>(call("GET", FILES, query = query, ok = SUCCESS))
            page.files.mapTo(files) { it.toDriveFile() }
            // Drive may answer with an empty page and a next one.
            pageToken = page.nextPageToken
        } while (pageToken != null)
        return files.maxWithOrNull(compareBy<DriveFile>({ it.modifiedTime }, { it.id }))
    }

    /** Every file in [folderId], following the pages to the end. */
    fun list(folderId: String): List<DriveFile> {
        val files = mutableListOf<DriveFile>()
        var pageToken: String? = null
        do {
            val query = mutableListOf(
                "spaces" to APP_DATA,
                "q" to "'$folderId' in parents and trashed = false",
                "fields" to "nextPageToken,files($FILE_FIELDS)",
                "pageSize" to "1000",
            )
            pageToken?.let { query += "pageToken" to it }
            val page = decode<FileList>(call("GET", FILES, query = query, ok = SUCCESS))
            page.files.mapTo(files) { it.toDriveFile() }
            pageToken = page.nextPageToken
        } while (pageToken != null)
        return files
    }

    /**
     * Creates the file [name] in [folderId] with [source]'s bytes. The file
     * appears on Drive only when the last chunk is in.
     *
     * [resume] is the session an earlier, stopped call reported through
     * [onSession]; it is used only if it is for [name] and the same size.
     * Between chunks, [stop] true makes this report the session and throw
     * [DestinationException] FAILED. A lost connection during a chunk reports
     * it too, then throws UNREACHABLE (P35.18). A finished upload that had a
     * [resume] for its name reports null, so the caller clears it. Only for a
     * file whose bytes never change under its name: the next call goes on from
     * what Drive already holds.
     */
    fun upload(
        folderId: String,
        name: String,
        source: RandomAccessSource,
        resume: PendingUpload?,
        onSession: (PendingUpload?) -> Unit,
        stop: () -> Boolean,
    ): DriveFile {
        val metadata = buildJsonObject {
            put("name", name)
            putJsonArray("parents") { add(JsonPrimitive(folderId)) }
        }
        return resumable(name, source, resume, onSession, stop) { total ->
            openSession("POST", UPLOAD_FILES, metadata, total)
        }
    }

    /**
     * Replaces the bytes of [fileId]. The same as [upload], except that the
     * [PendingUpload] is named by [fileId], since a session belongs to the file
     * it updates.
     */
    fun updateContent(
        fileId: String,
        source: RandomAccessSource,
        resume: PendingUpload?,
        onSession: (PendingUpload?) -> Unit,
        stop: () -> Boolean,
    ): DriveFile = resumable(fileId, source, resume, onSession, stop) { total ->
        openSession("PATCH", "$UPLOAD_FILES/$fileId", JsonObject(emptyMap()), total)
    }

    fun download(fileId: String): ByteArray =
        call("GET", "$FILES/$fileId", query = listOf("alt" to "media"), ok = SUCCESS_200).body

    /**
     * Every folder directly in appDataFolder, following the pages to the end
     * (P10.9): the backup sets on this account are among them. Only Drive's
     * own metadata comes back; nothing is downloaded.
     */
    fun listSetFolders(): List<DriveFile> {
        val files = mutableListOf<DriveFile>()
        var pageToken: String? = null
        do {
            val query = mutableListOf(
                "spaces" to APP_DATA,
                "q" to "mimeType = '$FOLDER_MIME' and '$APP_DATA' in parents and trashed = false",
                "fields" to "nextPageToken,files(id,name,size,modifiedTime)",
                "pageSize" to "1000",
            )
            pageToken?.let { query += "pageToken" to it }
            val page = decode<FileList>(call("GET", FILES, query = query, ok = SUCCESS))
            page.files.mapTo(files) { it.toDriveFile() }
            pageToken = page.nextPageToken
        } while (pageToken != null)
        return files
    }

    /**
     * Bytes [from] to [toInclusive] of [fileId] (P10.9), with `Range`. Drive
     * answers 206; a 200 (the whole file) is taken only when the request began
     * at 0 and the file is no longer than asked for. Anything else is FAILED.
     */
    fun downloadRange(fileId: String, from: Long, toInclusive: Long): ByteArray {
        require(from in 0..toInclusive) { "bad range" }
        val response = call(
            "GET", "$FILES/$fileId",
            query = listOf("alt" to "media"),
            headers = mapOf("Range" to "bytes=$from-$toInclusive"),
            ok = RANGE_OK,
        )
        if (response.code == 200 && (from != 0L || response.body.size > toInclusive + 1)) throw DestinationException(Problem.FAILED)
        return response.body
    }

    /**
     * Step 7a: how full the whole Google account is, by Google's own numbers. One small request, which the `drive.appdata` permission allows. An answer without
     * a number for what is used, or with one that cannot be read, is FAILED: it must not look like an empty account, nor like one without a limit.
     */
    fun quota(): DriveQuota {
        val quota = decode<AboutDto>(call("GET", ABOUT, query = listOf("fields" to "storageQuota(limit,usage)"), ok = SUCCESS_200)).storageQuota
        fun number(text: String?): Long = text?.toLongOrNull()?.takeIf { it >= 0 } ?: throw DestinationException(Problem.FAILED)
        return DriveQuota(limit = quota?.limit?.let(::number), used = number(quota?.usage))
    }

    /** Step 7a: the size of all files in [folderId] together, following the pages to the end. Asks for no name, so it is much smaller than [list]. */
    fun bytesIn(folderId: String): Long {
        var bytes = 0L
        var pageToken: String? = null
        do {
            val query = mutableListOf(
                "spaces" to APP_DATA,
                "q" to "'$folderId' in parents and trashed = false",
                "fields" to "nextPageToken,files(size)",
                "pageSize" to "1000",
            )
            pageToken?.let { query += "pageToken" to it }
            val page = decode<SizeList>(call("GET", FILES, query = query, ok = SUCCESS))
            bytes += page.files.sumOf { it.size?.toLongOrNull() ?: 0L }
            pageToken = page.nextPageToken
        } while (pageToken != null)
        return bytes
    }

    /** Done also when the file is already gone. */
    fun delete(fileId: String) {
        call("DELETE", "$FILES/$fileId", ok = DELETED)
    }

    // ---- resumable uploads ----

    private class Progress(val offset: Long, val file: DriveFile?)

    private fun resumable(
        key: String,
        source: RandomAccessSource,
        resume: PendingUpload?,
        onSession: (PendingUpload?) -> Unit,
        stop: () -> Boolean,
        open: (total: Long) -> String,
    ): DriveFile {
        val total = source.size
        val consumed = resume?.name == key
        var session: String? = null
        var offset = 0L
        if (resume != null && consumed && resume.total == total) {
            val progress = status(resume.sessionUri, total)
            if (progress?.file != null) {
                onSession(null)
                return progress.file
            }
            if (progress != null) {
                session = resume.sessionUri
                offset = progress.offset
            }
        }
        val uri = session ?: open(total)
        val (url, query) = splitSession(uri)
        var stalls = 0
        // One buffer for every full chunk of this upload. A request is finished
        // (sent and answered) before the next chunk is read into it, and nothing
        // keeps the array, so it is safe to reuse; the last, shorter chunk gets
        // an array of its own length.
        val buffer = ByteArray(minOf(CHUNK, total).toInt())
        while (true) {
            val length = minOf(CHUNK, total - offset).toInt()
            val body = if (length == buffer.size) buffer else ByteArray(length)
            if (length > 0) source.readFully(offset, body, 0, length)
            val headers = if (total == 0L) emptyMap() else mapOf("Content-Range" to "bytes $offset-${offset + length - 1}/$total")
            val response = try {
                call("PUT", url, query = query, headers = headers, body = body, ok = CHUNK_OK)
            } catch (e: DestinationException) {
                if (e.problem == Problem.UNREACHABLE) onSession(PendingUpload(key, uri, total))
                throw e
            }
            if (response.code != 308) {
                val file = decode<FileDto>(response).toDriveFile()
                if (consumed) onSession(null)
                return file
            }
            val next = receivedUpTo(response)
            stalls = if (next <= offset) stalls + 1 else 0
            if (stalls > RETRIES || next >= total) throw DestinationException(Problem.FAILED)
            offset = next
            if (stop()) {
                onSession(PendingUpload(key, uri, total))
                throw DestinationException(Problem.FAILED)
            }
        }
    }

    /** How much of the session Drive holds, the finished file, or null if the session is gone. */
    private fun status(sessionUri: String, total: Long): Progress? {
        val (url, query) = splitSession(sessionUri)
        val response = call(
            "PUT", url,
            query = query,
            headers = mapOf("Content-Range" to "bytes */$total"),
            body = ByteArray(0),
            ok = STATUS_OK,
        )
        return when (response.code) {
            308 -> Progress(receivedUpTo(response), null)
            404, 410 -> null
            else -> Progress(total, decode<FileDto>(response).toDriveFile())
        }
    }

    private fun openSession(method: String, url: String, metadata: JsonObject, total: Long): String {
        val response = call(
            method, url,
            query = listOf("uploadType" to "resumable", "fields" to FILE_FIELDS),
            headers = JSON_HEADERS + mapOf(
                "X-Upload-Content-Type" to "application/octet-stream",
                "X-Upload-Content-Length" to total.toString(),
            ),
            body = metadata.toBytes(),
            ok = SUCCESS_200,
        )
        return response.header("location") ?: throw DestinationException(Problem.FAILED)
    }

    /** The number of bytes Drive holds, from `Range: bytes=0-x`; none when there is no header. */
    private fun receivedUpTo(response: HttpResponse): Long {
        val range = response.header("range") ?: return 0
        val last = range.substringAfterLast('-').toLongOrNull() ?: throw DestinationException(Problem.FAILED)
        return last + 1
    }

    /**
     * The session address is Google's `Location` value. The gate wants no `?`
     * in the URL, so the query goes to the request's own list, decoded since
     * the transport encodes it again.
     */
    private fun splitSession(uri: String): Pair<String, List<Pair<String, String>>> {
        val url = uri.substringBefore('?')
        if (url == uri) return url to emptyList()
        val query = uri.substringAfter('?').split('&').filter { it.isNotEmpty() }.map {
            percentDecode(it.substringBefore('=')) to percentDecode(it.substringAfter('=', ""))
        }
        return url to query
    }

    // ---- one request, with the token, the refresh and the retries ----

    private fun call(
        method: String,
        url: String,
        query: List<Pair<String, String>> = emptyList(),
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        ok: Set<Int>,
        retryTransient: Boolean = true,
    ): HttpResponse {
        var refreshed = false
        var retries = 0
        while (true) {
            val current = token ?: tokens.get().also { token = it }
            val response = try {
                http.send(HttpRequest(method, url, query, headers + ("Authorization" to "Bearer $current"), body))
            } catch (e: NetworkException) {
                throw DestinationException(Problem.UNREACHABLE)
            } catch (e: IllegalStateException) {
                // The gate refused (Drive off, or not Google's address): nothing was sent.
                throw DestinationException(Problem.FAILED)
            }
            if (response.code in ok) return response
            if (response.code == 401) {
                if (refreshed) throw DestinationException(Problem.SIGNED_OUT)
                refreshed = true
                token = tokens.refresh(current)
                continue
            }
            val reason = if (response.code == 403) reasonOf(response) else null
            if (reason == QUOTA) throw DestinationException(Problem.FULL)
            val transient = response.code in TRANSIENT_CODES || (reason != null && reason in RATE_REASONS)
            if (transient && !retryTransient) throw TransientAnswer()
            if (!transient || retries == RETRIES) throw DestinationException(Problem.FAILED)
            sleep(backoff(retries))
            retries++
        }
    }

    /** 1, 2, 4, 8 and 16 s, plus up to 1 s of jitter. */
    private fun backoff(retries: Int): Long = (1000L shl retries) + (random() * 1000).toLong()

    /** A retryable answer to a call that asked not to be retried; never leaves this class. */
    private class TransientAnswer : RuntimeException()

    private fun reasonOf(response: HttpResponse): String? = runCatching {
        json.parseToJsonElement(response.body.decodeToString())
            .jsonObject["error"]?.jsonObject?.get("errors")?.jsonArray?.firstOrNull()
            ?.jsonObject?.get("reason")?.jsonPrimitive?.contentOrNull
    }.getOrNull()

    private inline fun <reified T> decode(response: HttpResponse): T = try {
        json.decodeFromString<T>(response.body.decodeToString())
    } catch (e: IllegalArgumentException) {
        // A SerializationException is one; the body is not echoed.
        throw DestinationException(Problem.FAILED)
    }

    private fun JsonObject.toBytes(): ByteArray = toString().encodeToByteArray()

    private fun percentDecode(text: String): String {
        if ('%' !in text) return text
        val bytes = ByteArray(text.length)
        var n = 0
        var i = 0
        while (i < text.length) {
            val hex = if (text[i] == '%' && i + 2 < text.length) text.substring(i + 1, i + 3).toIntOrNull(16) else null
            if (hex != null) {
                bytes[n++] = hex.toByte()
                i += 3
            } else {
                bytes[n++] = text[i].code.toByte()
                i++
            }
        }
        return bytes.decodeToString(0, n)
    }

    @Serializable
    private class FileDto(
        val id: String,
        val name: String = "",
        val size: String? = null,
        val modifiedTime: String = "",
        val createdTime: String = "",
        val sha256Checksum: String? = null,
    ) {
        fun toDriveFile() = DriveFile(id, name, size?.toLongOrNull() ?: 0L, modifiedTime, sha256Checksum?.lowercase()?.takeIf { SHA256.matches(it) })
    }

    @Serializable
    private class FileList(val files: List<FileDto> = emptyList(), val nextPageToken: String? = null)

    @Serializable
    private class SizeDto(val size: String? = null)

    @Serializable
    private class SizeList(val files: List<SizeDto> = emptyList(), val nextPageToken: String? = null)

    @Serializable
    private class QuotaDto(val limit: String? = null, val usage: String? = null)

    @Serializable
    private class AboutDto(val storageQuota: QuotaDto? = null)

    private companion object {
        const val ABOUT = "https://$DRIVE_HOST/drive/v3/about"
        const val FILES = "https://$DRIVE_HOST/drive/v3/files"
        const val UPLOAD_FILES = "https://$DRIVE_HOST/upload/drive/v3/files"
        const val APP_DATA = "appDataFolder"
        const val FOLDER_MIME = "application/vnd.google-apps.folder"
        const val FILE_FIELDS = "id,name,size,modifiedTime,sha256Checksum"
        const val QUOTA = "storageQuotaExceeded"

        /** A multiple of 256 KiB, as Drive requires (decision 7). */
        const val CHUNK = 8L * 1024 * 1024

        /** Waits of 1, 2, 4, 8 and 16 s, then give up (decision 8). */
        const val RETRIES = 5

        val SHA256 = Regex("^[0-9a-f]{64}$")
        val SUCCESS = setOf(200, 201)
        val SUCCESS_200 = setOf(200)
        val RANGE_OK = setOf(200, 206)
        val DELETED = setOf(204, 404)
        val CHUNK_OK = setOf(200, 201, 308)
        val STATUS_OK = setOf(200, 201, 308, 404, 410)
        val TRANSIENT_CODES = setOf(429, 500, 502, 503, 504)
        val RATE_REASONS = setOf("userRateLimitExceeded", "rateLimitExceeded")
        val JSON_HEADERS = mapOf("Content-Type" to "application/json; charset=UTF-8")
        val json = Json { ignoreUnknownKeys = true }
    }
}
