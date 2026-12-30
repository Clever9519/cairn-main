package com.cairnlabs.core.smart

import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.Proxy
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * The model downloader's connection (CLAUDE.md rule 3, third exception, decided by Owner 2026-12-25): with the Drive
 * transport, the only code in the app that opens one. `VerifyNetworkUse` in androidApp's build allows exactly these two
 * files. It is only ever called by [ModelDownloader], which calls it only after the owner turned a Smart feature on (or
 * pressed Download or Retry there).
 *
 * - It refuses any address but one of [ModelList]'s files or their pieces ([ModelList.addresses]): https, the one fixed host and folder.
 * - A redirect is followed by hand, at most [MAX_REDIRECTS]
 *   times, and only to an https address on the model host itself; anything else is refused. The file's SHA-256 decides whether it is used,
 *   so no host is trusted for what it sends.
 * - Nothing about the owner, the phone or the vault: a fixed User-Agent (Android's own names the phone's model), no
 *   cookies (the app sets no cookie handler), no caches, no proxy (`Proxy.NO_PROXY`), plain bytes (`identity`), and a
 *   Range header only to resume.
 * - Connect timeout 30 s, read timeout 60 s. An [IOException] keeps only its class name: a message can hold the address.
 */
class ModelHttp : ModelFetch {

    override fun get(address: String, from: Long): ModelResponse {
        if (address !in ModelList.addresses()) throw IllegalStateException(REFUSED)
        var at = address
        var hops = 0
        while (true) {
            if (!at.startsWith("https://")) throw IllegalStateException(REFUSED)
            val connection = try {
                URL(at).openConnection(Proxy.NO_PROXY) as? HttpsURLConnection ?: throw IllegalStateException(REFUSED)
            } catch (e: IOException) {
                throw IOException(e.javaClass.name)
            }
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = READ_TIMEOUT_MS
                connection.requestMethod = "GET"
                connection.setRequestProperty("User-Agent", USER_AGENT)
                connection.setRequestProperty("Accept-Encoding", "identity")
                if (from > 0) connection.setRequestProperty("Range", "bytes=$from-")
                val code = connection.responseCode
                if (code in REDIRECTS) {
                    val next = connection.getHeaderField("Location")
                    connection.disconnect()
                    if (next.isNullOrEmpty() || ++hops > MAX_REDIRECTS) throw IOException("redirect")
                    at = URL(URL(at), next).toString()
                    // Only within the model host: the listed address is the one place files come from.
                    if (URL(at).host != URL(address).host) throw IllegalStateException(REFUSED)
                    continue
                }
                val body = if (code in 200..299) connection.inputStream else ByteArrayInputStream(ByteArray(0))
                return ModelResponse(
                    code,
                    ModelDownloader.rangeStart(connection.getHeaderField("Content-Range")),
                    if (code in 200..299) connection.contentLengthLong else -1L,
                    body,
                ) { connection.disconnect() }
            } catch (e: IOException) {
                connection.disconnect()
                throw IOException(e.javaClass.name)
            } catch (e: RuntimeException) {
                connection.disconnect()
                if (e.message == REFUSED) throw e
                throw IOException("request failed")
            }
        }
    }

    private companion object {
        const val REFUSED = "Refused: not a model file address"
        const val CONNECT_TIMEOUT_MS = 30_000
        const val READ_TIMEOUT_MS = 60_000
        const val MAX_REDIRECTS = 5
        const val USER_AGENT = "Cairn"
        val REDIRECTS = setOf(301, 302, 303, 307, 308)
    }
}
