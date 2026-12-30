package com.cairnlabs.core.backup.drive

/**
 * An in-memory Google Drive, answering as Drive v3 does for exactly the calls
 * [DriveClient] makes. It records every request, can fail the next N requests
 * with a code, can go offline, and keeps what each upload session has received.
 * It insists on what the real gate does: no `?` in a URL and a Bearer header.
 */
class FakeDrive : HttpTransport {

    class Sent(
        val method: String,
        val url: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
        val bodySize: Int,
    ) {
        val path: String get() = url.removePrefix("https://$DRIVE_HOST")
        val contentRange: String? get() = headers["Content-Range"]
    }

    private class Stored(val id: String, var name: String, val parent: String, val folder: Boolean, var bytes: ByteArray, var modified: String, val created: String)

    private class Session(val fileId: String?, val name: String, val parent: String, val total: Long, val fields: String?) {
        var received = ByteArray(0)
        var done: Stored? = null
    }

    /** Requests with another token get a 401. Null accepts any. */
    var validToken: String? = null

    /** No answer comes at all while true. */
    var offline = false

    /** The connection goes (and [offline] stays true) during the content PUT of this number, from 1, once Drive holds this many of its bytes. */
    var dropInPut: Pair<Int, Int>? = null
    var contentPutsSoFar = 0
        private set

    /** The most files a page of a listing holds, whatever `pageSize` says. */
    var pageCap = Int.MAX_VALUE

    /** The first page of a listing is empty, and names a next one: Google says that this can happen. */
    var firstPageEmpty = false

    /** A by-name listing comes back newest first while true, as an unordered Drive may answer. */
    var newestFirst = false

    /** Whether an answer that asks for `sha256Checksum` gets one, as for a file whose bytes Drive stores (§26.14). */
    var givesSha256 = false

    /** Set for a file whose bytes are not what [bytesOf] says Drive was sent: the checksum is of these. */
    val storedAs = HashMap<String, ByteArray>()

    val sent = mutableListOf<Sent>()

    /** How many media downloads (`alt=media`) were asked for, each try counted, failed ones too (P10.9). */
    var downloads = 0
        private set

    /** The media downloads, counted as [downloads] counts them (1 is the first), that get no answer at all (P10.9). */
    val dropDownloads = mutableSetOf<Int>()

    /** Every media download asked for, as (file id, Range header or null), failed ones too (P10.9). */
    val downloadLog = mutableListOf<Pair<String, String?>>()

    private val files = LinkedHashMap<String, Stored>()
    private val sessions = HashMap<String, Session>()
    private var nextId = 1
    private var clock = 0
    private var failCount = 0
    private var failCode = 0
    private var failReason: String? = null
    private var lastAuth = ""
    private var createFailCount = 0
    private var createFailCode = 0

    /** The next [count] requests fail with [code] (and a body with [reason]); replaces an earlier plan. */
    fun failNext(count: Int, code: Int, reason: String? = null) {
        failCount = count
        failCode = code
        failReason = reason
    }

    /**
     * The next [count] folder creations succeed on Drive but the answer is [code]
     * (a lost or late answer): the caller sees a failure, Drive holds the folder.
     */
    fun failCreateAfterStoring(count: Int, code: Int) {
        createFailCount = count
        createFailCode = code
    }

    fun expireSessions() = sessions.clear()

    /** A folder put straight in, as if an earlier run had made it. Returns its id. */
    fun seedFolder(name: String): String = store(null, name, "appDataFolder", true, ByteArray(0)).id

    /** The ids of every stored file and folder. */
    fun allIds(): Set<String> = files.keys.toSet()

    /** A file put straight in, as if an earlier run had made it. Returns its id. */
    fun seed(parent: String, name: String, bytes: ByteArray = ByteArray(0)): String =
        store(null, name, parent, false, bytes).id

    fun bytesOf(id: String): ByteArray = files.getValue(id).bytes

    fun exists(id: String) = id in files

    fun requests(method: String, pathPrefix: String = "") = sent.filter { it.method == method && it.path.startsWith(pathPrefix) }

    /** How many bytes the session [index] (0 is the first opened) holds so far. */
    fun received(index: Int): ByteArray = sessions.getValue("sess-${index + 1}").received

    override fun send(request: HttpRequest): HttpResponse {
        if (offline) throw NetworkException()
        check('?' !in request.url && '#' !in request.url) { "the query belongs in HttpRequest.query" }
        if (request.method == "GET" && request.query.toMap()["alt"] == "media") {
            downloads++
            downloadLog += request.url.substringAfterLast('/') to request.headers["Range"]
            if (downloads in dropDownloads) throw NetworkException()
        }
        val auth = request.headers["Authorization"]
        lastAuth = auth ?: ""
        sent += Sent(request.method, request.url, request.query.toMap(), request.headers, request.body?.size ?: 0)
        if (failCount > 0) {
            failCount--
            return error(failCode, failReason)
        }
        val token = validToken
        if (auth == null || !auth.startsWith("Bearer ") || (token != null && auth != "Bearer $token")) return error(401, null)

        val path = request.url.removePrefix("https://$DRIVE_HOST")
        val query = request.query.toMap()
        return when {
            request.method == "GET" && path == "/drive/v3/files" -> listFiles(query)
            request.method == "POST" && path == "/drive/v3/files" -> createFolder(request)
            request.method == "GET" && path.startsWith("/drive/v3/files/") -> download(path.substringAfterLast('/'), request.headers["Range"])
            request.method == "DELETE" && path.startsWith("/drive/v3/files/") -> delete(path.substringAfterLast('/'))
            request.method == "POST" && path == "/upload/drive/v3/files" -> openSession(request, null)
            request.method == "PATCH" && path.startsWith("/upload/drive/v3/files/") -> openSession(request, path.substringAfterLast('/'))
            request.method == "PUT" && path == "/upload/drive/v3/files" -> put(request, query)
            else -> error(400, null)
        }
    }

    private fun listFiles(query: Map<String, String>): HttpResponse {
        check(query["spaces"] == "appDataFolder")
        val q = query.getValue("q")
        val byParent = Regex("^'(.*)' in parents and trashed = false$").find(q)
        val byName = Regex("^name = '(.*)' and mimeType = 'application/vnd.google-apps.folder' and 'appDataFolder' in parents and trashed = false$").find(q)
        val allFolders = q == "mimeType = 'application/vnd.google-apps.folder' and 'appDataFolder' in parents and trashed = false"
        val file = Regex("^name = '([^']*)' and '([^']*)' in parents and trashed = false$").find(q)
        val matches = when {
            file != null -> files.values.filter { it.parent == file.groupValues[2] && it.name == file.groupValues[1] }
            allFolders -> files.values.filter { it.folder && it.parent == "appDataFolder" }
            byParent != null -> files.values.filter { it.parent == byParent.groupValues[1] }
            byName != null -> files.values.filter { it.folder && it.parent == "appDataFolder" && it.name == byName.groupValues[1] }
                .let { if (newestFirst) it.reversed() else it }
            else -> return error(400, null)
        }
        if (firstPageEmpty && "pageToken" !in query) return json(200, "{\"files\":[],\"nextPageToken\":\"0\"}")
        val start = query["pageToken"]?.toInt() ?: 0
        val size = minOf(query["pageSize"]?.toInt() ?: 100, pageCap)
        val page = matches.drop(start).take(size)
        val next = if (start + size < matches.size) ",\"nextPageToken\":\"${start + size}\"" else ""
        return json(200, "{\"files\":[${page.joinToString(",") { it.json(query["fields"]) }}]$next}")
    }

    private fun createFolder(request: HttpRequest): HttpResponse {
        val body = request.body!!.decodeToString()
        val name = Regex("\"name\":\"([^\"]*)\"").find(body)!!.groupValues[1]
        check("\"parents\":[\"appDataFolder\"]" in body)
        val made = store(null, name, "appDataFolder", true, ByteArray(0))
        if (createFailCount > 0) {
            createFailCount--
            return error(createFailCode, null)
        }
        return json(200, made.json())
    }

    private fun download(id: String, range: String?): HttpResponse {
        val file = files[id] ?: return error(404, "notFound")
        if (range == null) return HttpResponse(200, emptyMap(), file.bytes.copyOf())
        val (from, to) = Regex("^bytes=(\\d+)-(\\d+)$").find(range)!!.destructured.let { it.component1().toInt() to it.component2().toInt() }
        if (from >= file.bytes.size) return error(416, null)
        val end = minOf(to, file.bytes.size - 1)
        return HttpResponse(206, mapOf("content-range" to "bytes $from-$end/${file.bytes.size}"), file.bytes.copyOfRange(from, end + 1))
    }

    /** A file's modified time set straight, as Drive would show it (P10.9). */
    fun setModified(id: String, modified: String) {
        files.getValue(id).modified = modified
    }

    /** Removes a file straight, as if someone deleted it on Drive (P10.9). */
    fun remove(id: String) {
        files.remove(id)
    }

    /** The id of every file named [name] in [parent] (P10.9). */
    fun idsOf(parent: String, name: String): List<String> = files.values.filter { it.parent == parent && it.name == name }.map { it.id }

    /** Overwrites a stored file's bytes straight (P10.9). */
    fun setBytes(id: String, bytes: ByteArray) {
        files.getValue(id).bytes = bytes
    }

    private fun delete(id: String): HttpResponse {
        if (files.remove(id) == null) return error(404, "notFound")
        return HttpResponse(204, emptyMap(), ByteArray(0))
    }

    private fun openSession(request: HttpRequest, fileId: String?): HttpResponse {
        val query = request.query.toMap()
        check(query["uploadType"] == "resumable")
        check(request.headers["X-Upload-Content-Type"] == "application/octet-stream")
        val total = request.headers.getValue("X-Upload-Content-Length").toLong()
        val body = request.body!!.decodeToString()
        val name = if (fileId == null) Regex("\"name\":\"([^\"]*)\"").find(body)!!.groupValues[1] else files.getValue(fileId).name
        val parent = if (fileId == null) Regex("\"parents\":\\[\"([^\"]*)\"\\]").find(body)!!.groupValues[1] else files.getValue(fileId).parent
        val id = "sess-${sessions.size + 1}"
        sessions[id] = Session(fileId, name, parent, total, query["fields"])
        return HttpResponse(200, mapOf("location" to "https://$DRIVE_HOST/upload/drive/v3/files?uploadType=resumable&upload_id=$id"), ByteArray(0))
    }

    private fun put(request: HttpRequest, query: Map<String, String>): HttpResponse {
        val session = sessions[query["upload_id"]] ?: return error(404, "notFound")
        val range = request.headers.getValue("Content-Range")
        session.done?.let { return json(200, it.json(session.fields)) }
        if (range.startsWith("bytes */")) return incomplete(session)
        val (start, end) = Regex("^bytes (\\d+)-(\\d+)/(\\d+)$").find(range)!!.destructured.let { it.component1().toInt() to it.component2().toInt() }
        val body = request.body!!
        check(end - start + 1 == body.size)
        if (start != session.received.size) return incomplete(session)
        contentPutsSoFar++
        dropInPut?.takeIf { it.first == contentPutsSoFar }?.let { (_, kept) ->
            session.received += body.copyOf(kept)
            if (session.received.size.toLong() == session.total) session.done = store(session.fileId, session.name, session.parent, false, session.received)
            offline = true
            throw NetworkException()
        }
        session.received += body
        if (session.received.size.toLong() < session.total) return incomplete(session)
        val stored = store(session.fileId, session.name, session.parent, false, session.received)
        session.done = stored
        return json(if (session.fileId == null) 201 else 200, stored.json(session.fields))
    }

    private fun incomplete(session: Session): HttpResponse {
        val headers = if (session.received.isEmpty()) emptyMap() else mapOf("range" to "bytes=0-${session.received.size - 1}")
        return HttpResponse(308, headers, ByteArray(0))
    }

    private fun store(id: String?, name: String, parent: String, folder: Boolean, bytes: ByteArray): Stored {
        val modified = "2026-11-18T10:00:${(clock++).toString().padStart(2, '0')}.000Z"
        val existing = id?.let { files[it] }
        if (existing != null) {
            existing.bytes = bytes
            existing.modified = modified
            return existing
        }
        val made = Stored("id${nextId++}", name, parent, folder, bytes, modified, modified)
        files[made.id] = made
        return made
    }

    private fun Stored.json(fields: String? = null): String {
        val sha = if (givesSha256 && !folder && fields != null && "sha256Checksum" in fields) {
            val hash = com.cairnlabs.core.crypto.VaultCrypto.streamingSha256().also { it.update(storedAs[id] ?: bytes) }.finish()
            ",\"sha256Checksum\":\"${hash.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }}\""
        } else {
            ""
        }
        val size = if (folder) "" else ",\"size\":\"${bytes.size}\""
        return "{\"id\":\"$id\",\"name\":\"$name\"$size$sha,\"modifiedTime\":\"$modified\",\"createdTime\":\"$created\"}"
    }

    private fun json(code: Int, body: String) = HttpResponse(code, mapOf("content-type" to "application/json"), body.encodeToByteArray())

    /** Like Google, the body names a reason; like a careless server, it also echoes the token. */
    private fun error(code: Int, reason: String?): HttpResponse {
        val errors = if (reason == null) "[]" else "[{\"reason\":\"$reason\"}]"
        return json(code, "{\"error\":{\"code\":$code,\"message\":\"Bad credentials $lastAuth\",\"errors\":$errors}}")
    }
}
