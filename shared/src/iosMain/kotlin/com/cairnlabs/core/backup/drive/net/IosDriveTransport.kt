@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.cairnlabs.core.backup.drive.net

import com.cairnlabs.core.backup.drive.HttpRequest
import com.cairnlabs.core.backup.drive.HttpResponse
import com.cairnlabs.core.backup.drive.HttpTransport
import com.cairnlabs.core.backup.drive.HttpWire
import com.cairnlabs.core.backup.drive.NETWORK_REFUSED
import com.cairnlabs.core.backup.drive.NetworkException
import com.cairnlabs.core.backup.drive.isDriveUrl
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSThread
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLSessionTaskDelegateProtocol
import platform.Foundation.create
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.setHTTPBody
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_SEC
import platform.darwin.NSObject
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_time
import platform.posix.memcpy

/**
 * The only code in the iPhone app that opens a network connection (CLAUDE.md rule 3; P33.14b, build 22), as Android's
 * `UrlConnectionTransport`. It is only ever called through `DriveHttp`, which refuses unless Drive backup is on and the
 * address is https on `www.googleapis.com`; this class repeats the check ([allowed]) and never trusts that alone. The
 * sign-in's token exchange is the one other caller, with its own address check (`IosDriveAuth`).
 *
 * - An ephemeral `URLSession`: no cache, no cookies, no stored credentials; a new one for each request, then let go.
 * - **No proxy**: the connection goes straight to Google, never through one the system or another app set.
 * - **No redirects are followed**: a 3xx comes back as the answer, so a request never ends up at another host.
 * - Waits at most [WAIT_S] seconds; never on the main thread (it blocks the thread it is called on).
 * - 4xx and 5xx answers come back with their body: the client reads Google's reason from it.
 * - Header names come back lower case ([HttpWire.lowerCaseHeaders]).
 * - Any failure becomes a [NetworkException] with a fixed message and no cause: Apple's error can hold the address.
 *   Nothing here logs.
 * - PATCH goes as POST with `X-HTTP-Method-Override: PATCH` ([HttpWire.wireMethod]), as on Android.
 */
class IosDriveTransport(private val allowed: (String) -> Boolean = ::isDriveUrl) : HttpTransport {

    override fun send(request: HttpRequest): HttpResponse {
        check(!NSThread.isMainThread) { "network use on the main thread" }
        val (method, extra) = HttpWire.wireMethod(request.method)
        val address = HttpWire.withQuery(request.url, request.query, ::percentEncode)
        // A fixed message: the address is never echoed.
        if (!allowed(address)) throw IllegalStateException(NETWORK_REFUSED)
        val url = NSURL.URLWithString(address) ?: throw IllegalStateException(NETWORK_REFUSED)

        val wire = NSMutableURLRequest.requestWithURL(url)
        wire.setHTTPMethod(method)
        wire.setCachePolicy(NSURLRequestReloadIgnoringLocalCacheData)
        wire.setTimeoutInterval(WAIT_S)
        for ((name, value) in request.headers + extra) wire.setValue(value, forHTTPHeaderField = name)
        request.body?.let { wire.setHTTPBody(it.toNSData()) }

        val config = NSURLSessionConfiguration.ephemeralSessionConfiguration
        config.connectionProxyDictionary = emptyMap<Any?, Any?>()
        config.URLCache = null
        config.HTTPCookieStorage = null
        config.URLCredentialStorage = null
        config.HTTPShouldSetCookies = false
        config.timeoutIntervalForRequest = WAIT_S
        config.timeoutIntervalForResource = WAIT_S * 2
        val session = NSURLSession.sessionWithConfiguration(config, NoRedirects(), null)

        val done = dispatch_semaphore_create(0)
        var answer: HttpResponse? = null
        var failed = false
        val task = session.dataTaskWithRequest(wire, completionHandler = { data: NSData?, response: NSURLResponse?, error: NSError? ->
            val http = response as? NSHTTPURLResponse
            if (error != null || http == null) {
                failed = true
            } else {
                val fields = HashMap<String?, List<String?>?>()
                for ((name, value) in http.allHeaderFields) fields[name as? String] = listOf(value as? String)
                answer = HttpResponse(http.statusCode.toInt(), HttpWire.lowerCaseHeaders(fields), data?.toByteArray() ?: ByteArray(0))
            }
            dispatch_semaphore_signal(done)
        })
        task.resume()
        val waited = dispatch_semaphore_wait(done, dispatch_time(DISPATCH_TIME_NOW, (WAIT_S * 2 + 5).toLong() * NSEC_PER_SEC.toLong()))
        if (waited != 0L) task.cancel()
        session.finishTasksAndInvalidate()
        if (waited != 0L || failed) throw NetworkException(Exception("request failed"))
        return answer ?: throw NetworkException(Exception("request failed"))
    }

    /** Refuses every redirect: the 3xx itself comes back. */
    private class NoRedirects : NSObject(), NSURLSessionTaskDelegateProtocol {
        override fun URLSession(
            session: NSURLSession,
            task: NSURLSessionTask,
            willPerformHTTPRedirection: NSHTTPURLResponse,
            newRequest: NSURLRequest,
            completionHandler: (NSURLRequest?) -> Unit,
        ) = completionHandler(null)
    }

    private companion object {
        const val WAIT_S = 60.0
    }
}

/** UTF-8 percent-encoding of everything but RFC 3986's unreserved characters (a space as `%20`). */
internal fun percentEncode(text: String): String = buildString {
    for (b in text.encodeToByteArray()) {
        val c = b.toInt() and 0xFF
        val ch = c.toChar()
        if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '.' || ch == '_' || ch == '~') {
            append(ch)
        } else {
            append('%')
            append("0123456789ABCDEF"[c shr 4])
            append("0123456789ABCDEF"[c and 0xF])
        }
    }
}

internal fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }

internal fun NSData.toByteArray(): ByteArray {
    val n = length.toInt()
    if (n == 0) return ByteArray(0)
    val out = ByteArray(n)
    out.usePinned { memcpy(it.addressOf(0), bytes, length) }
    return out
}
