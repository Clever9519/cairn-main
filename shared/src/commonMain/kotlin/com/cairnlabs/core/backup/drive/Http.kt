package com.cairnlabs.core.backup.drive

/** The one host the app may talk to (CLAUDE.md rule 3). */
const val DRIVE_HOST = "www.googleapis.com"

/**
 * One request. [url] has no query part; [query] is not yet encoded, the
 * transport encodes it. [toString] names the method and URL only, so a log
 * line or exception can never carry a token (header) or content (body).
 */
class HttpRequest(
    val method: String,
    val url: String,
    val query: List<Pair<String, String>> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
) {
    override fun toString(): String = "$method $url"
}

/** One answer. Header names are lower case. */
class HttpResponse(val code: Int, val headers: Map<String, String>, val body: ByteArray) {
    fun header(name: String): String? = headers[name.lowercase()]

    override fun toString(): String = "HttpResponse($code)"
}

/** No answer came: no connection, DNS failure, timeout. */
class NetworkException(cause: Throwable? = null) : Exception("network unavailable", cause)

/** Sends one request. Throws [NetworkException] when no answer came. */
fun interface HttpTransport {
    fun send(request: HttpRequest): HttpResponse
}

/**
 * The gate in front of every Drive request (CLAUDE.md rule 3). It sends
 * nothing, and throws [IllegalStateException] with a fixed message, unless
 * all three hold, checked in this order:
 *
 * 1. [driveOn]: Drive backup is on (read at every request);
 * 2. the URL starts with `https://`;
 * 3. its host is exactly [DRIVE_HOST].
 *
 * The URL is read by a small parser that refuses anything ambiguous rather
 * than guessing what the real transport would make of it: whitespace, control
 * characters, backslashes and non-ASCII anywhere; userinfo (`@`) in the
 * authority; any port other than none or 443; a different case or trailing dot
 * in the host or scheme. A refusal never echoes the URL.
 */
class DriveHttp(
    private val transport: HttpTransport,
    private val driveOn: () -> Boolean,
) : HttpTransport {

    override fun send(request: HttpRequest): HttpResponse {
        if (!driveOn() || !isDriveUrl(request.url)) throw IllegalStateException(NETWORK_REFUSED)
        return transport.send(request)
    }
}

/** The fixed refusal text; a refusal never echoes the URL. */
const val NETWORK_REFUSED = "network use refused"

private const val HTTPS_SCHEME = "https://"

/**
 * True only for an `https` URL whose host is exactly [DRIVE_HOST], port none or
 * 443, as [DriveHttp] requires. The Drive transport repeats this check itself
 * (P12-10), so it never trusts its callers alone.
 */
fun isDriveUrl(url: String): Boolean {
    if (!url.startsWith(HTTPS_SCHEME)) return false
    // Printable ASCII only: no whitespace, control characters or Unicode
    // lookalikes, and no backslash, which parsers disagree about.
    if (url.any { it.code <= 0x20 || it.code >= 0x7f || it == '\\' }) return false
    val rest = url.substring(HTTPS_SCHEME.length)
    val authorityEnd = rest.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) rest.length else it }
    val authority = rest.substring(0, authorityEnd)
    // Userinfo is never needed, and it is how "good.host@evil.host" tricks work.
    if ('@' in authority) return false
    val colon = authority.indexOf(':')
    val host = if (colon < 0) authority else authority.substring(0, colon)
    if (colon >= 0 && authority.substring(colon + 1) != "443") return false
    return host == DRIVE_HOST
}
