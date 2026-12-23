package com.cairnlabs.core.backup.drive.net

import com.cairnlabs.core.backup.drive.HttpRequest
import com.cairnlabs.core.backup.drive.HttpResponse
import com.cairnlabs.core.backup.drive.HttpTransport
import com.cairnlabs.core.backup.drive.HttpWire
import com.cairnlabs.core.backup.drive.NETWORK_REFUSED
import com.cairnlabs.core.backup.drive.NetworkException
import com.cairnlabs.core.backup.drive.isDriveUrl
import java.io.IOException
import java.net.Proxy
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

/**
 * The only code in the app that opens a network connection (CLAUDE.md rule 3,
 * decided 2026-11-17). `VerifyNetworkUse` in androidApp's build fails the
 * build if any other source file uses `java.net`, a socket, a web view or an
 * HTTP library. It is only ever called through `DriveHttp`, which refuses
 * unless Drive backup is on and the address is https on `www.googleapis.com`;
 * this class repeats the check ([isDriveUrl]) and never trusts that alone.
 *
 * - `HttpsURLConnection`, connect timeout 30 s, read timeout 60 s.
 * - **No redirects are followed** (`instanceFollowRedirects = false`): a 3xx
 *   comes back as the response, so a request can never end up at another host.
 * - **No proxy** (`Proxy.NO_PROXY`): the connection goes straight to Google and
 *   never through a proxy the system or another app configured.
 * - The query is percent-encoded here, UTF-8 (a space as `%20`, not `+`).
 * - The body is written as a fixed-length stream: nothing is buffered twice.
 * - 4xx and 5xx answers are returned, with the body from the error stream,
 *   because the client reads Google's error reason from it.
 * - Response header names are lower case ([HttpWire.lowerCaseHeaders]).
 * - Every [IOException] becomes a [NetworkException] carrying a fresh
 *   exception with only the class name: the original message can hold the
 *   address. Any other [RuntimeException] (Android can quote a header value,
 *   i.e. the Bearer token, in an `IllegalArgumentException`) becomes one with
 *   a fixed message and no cause. The deliberate https refusal is thrown
 *   before this and passes through. Nothing here logs.
 * - PATCH goes as POST with `X-HTTP-Method-Override: PATCH` ([HttpWire.wireMethod]),
 *   the way Google's own clients handle transports without PATCH; to be
 *   confirmed on a phone.
 * - The connection is always disconnected.
 */
class UrlConnectionTransport : HttpTransport {

    override fun send(request: HttpRequest): HttpResponse {
        val (method, extra) = HttpWire.wireMethod(request.method)
        val address = HttpWire.withQuery(request.url, request.query, ::encode)
        // A fixed message: the address is never echoed. Same https, exact-host, port 443 check as DriveHttp (P12-10).
        if (!isDriveUrl(address)) throw IllegalStateException(NETWORK_REFUSED)

        var connection: HttpsURLConnection? = null
        try {
            connection = URL(address).openConnection(Proxy.NO_PROXY) as HttpsURLConnection
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.requestMethod = method
            for ((name, value) in request.headers + extra) connection.setRequestProperty(name, value)

            val body = request.body
            if (body != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }

            val code = connection.responseCode
            val stream = if (code >= 400) connection.errorStream else connection.inputStream
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            return HttpResponse(code, HttpWire.lowerCaseHeaders(connection.headerFields), bytes)
        } catch (e: IOException) {
            throw NetworkException(IOException(e.javaClass.name))
        } catch (e: RuntimeException) {
            // Android can quote a header value (the Bearer token) in an
            // IllegalArgumentException's message: drop the original, fixed text only.
            throw NetworkException(IOException("request failed"))
        } finally {
            connection?.disconnect()
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 30_000
        const val READ_TIMEOUT_MS = 60_000

        /** UTF-8 percent-encoding. `URLEncoder` writes a space as `+`; `%20` is unambiguous in a query. */
        fun encode(text: String): String = URLEncoder.encode(text, "UTF-8").replace("+", "%20")
    }
}
