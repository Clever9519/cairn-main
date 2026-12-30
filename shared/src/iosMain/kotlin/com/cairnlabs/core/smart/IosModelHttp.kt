@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.cairnlabs.core.smart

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
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionResponseAllow
import platform.Foundation.NSURLSessionResponseCancel
import platform.Foundation.NSURLSessionResponseDisposition
import platform.Foundation.NSURLSessionTask
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.darwin.DISPATCH_TIME_FOREVER
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_SEC
import platform.darwin.NSObject
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_time
import platform.posix.memcpy

/**
 * The model downloader's connection on iPhone (CLAUDE.md rule 3, third exception; iPhone rule 3), as Android's
 * `ModelHttp`: with the Drive client (`IosDriveTransport`), the only code in the iPhone app that opens a connection; the
 * build check allows exactly these two. Only ever called by [IosModelDownloader], which runs only on the owner's word.
 *
 * - **Only the listed files:** an address that is not one of [ModelList]'s iPhone addresses is refused before anything
 *   is sent ([open]); every one of them is https on the one model host, at one fixed commit.
 * - **Nothing about the owner or the vault:** an ephemeral `URLSession` (no cache, no cookies, no stored credentials), a
 *   new one for each request, no proxy; the only headers are a fixed User-Agent (`Cairn`, never the phone's name or
 *   version), `Accept-Encoding: identity` (the bytes as listed, so the size check holds), and a Range to resume.
 * - **Redirects** are followed only to https on the same host, at most [MAX_REDIRECTS]; any other comes back as the
 *   answer, which the downloader does not take.
 * - **Mobile data and hotspots** only where the owner said yes to it for this download ([MobileData]).
 * - The body is handed to the downloader as it comes, in Apple's pieces, on the session's own queue; nothing is kept
 *   here. Waits at most [WAIT_S] seconds for each piece and [WHOLE_S] for the whole file; never on the main thread.
 * - Nothing here logs; a failure is only `false`.
 */
internal class IosModelHttp : IosModelFetch {
    override fun open(address: String, from: Long): ModelCall = open(address, from, mobileData = false)

    override fun open(address: String, from: Long, mobileData: Boolean): ModelCall {
        check(!NSThread.isMainThread) { "network use on the main thread" }
        if (address !in ModelList.addresses(ModelPlatform.IOS)) throw IllegalStateException(REFUSED)
        if (!address.startsWith("https://")) throw IllegalStateException(REFUSED)
        require(from >= 0) { "a byte before the first" }
        val url = NSURL.URLWithString(address) ?: throw IllegalStateException(REFUSED)
        val host = url.host ?: throw IllegalStateException(REFUSED)
        return Call(url, host, from, mobileData)
    }

    private class Call(private val url: NSURL, private val host: String, private val from: Long, private val mobileData: Boolean) : ModelCall {
        @kotlin.concurrent.Volatile private var task: NSURLSessionTask? = null
        @kotlin.concurrent.Volatile private var stopped = false

        override fun run(receiver: ModelReceiver): Boolean {
            if (stopped) return false
            val request = NSMutableURLRequest.requestWithURL(url)
            request.setHTTPMethod("GET")
            request.setCachePolicy(NSURLRequestReloadIgnoringLocalCacheData)
            request.setTimeoutInterval(WAIT_S)
            request.setValue(USER_AGENT, forHTTPHeaderField = "User-Agent")
            request.setValue("identity", forHTTPHeaderField = "Accept-Encoding")
            // iOS would add the owner's languages and its own Accept: fixed values instead, the same on every phone.
            request.setValue("en", forHTTPHeaderField = "Accept-Language")
            request.setValue("application/octet-stream", forHTTPHeaderField = "Accept")
            if (from > 0) request.setValue("bytes=$from-", forHTTPHeaderField = "Range")

            val config = NSURLSessionConfiguration.ephemeralSessionConfiguration
            config.connectionProxyDictionary = emptyMap<Any?, Any?>()
            config.URLCache = null
            config.HTTPCookieStorage = null
            config.URLCredentialStorage = null
            config.HTTPShouldSetCookies = false
            // iOS itself keeps it off mobile data and hotspots without the owner's yes, also when Wi-Fi goes halfway.
            config.allowsCellularAccess = mobileData
            config.allowsExpensiveNetworkAccess = mobileData
            config.timeoutIntervalForRequest = WAIT_S
            config.timeoutIntervalForResource = WHOLE_S

            val done = dispatch_semaphore_create(0)
            val delegate = Delegate(receiver, host) { dispatch_semaphore_signal(done) }
            // The session holds its delegate until it is let go of below.
            val session = NSURLSession.sessionWithConfiguration(config, delegate, null)
            val t = session.dataTaskWithRequest(request)
            task = t
            if (stopped) t.cancel()
            t.resume()
            val waited = dispatch_semaphore_wait(done, dispatch_time(DISPATCH_TIME_NOW, (WHOLE_S + 30.0).toLong() * NSEC_PER_SEC.toLong()))
            if (waited != 0L) {
                // Past even the session's own limit: stopped here, and waited for until it says so (a cancel always ends
                // in didCompleteWithError), so no late byte reaches a sink the caller has closed.
                t.cancel()
                dispatch_semaphore_wait(done, DISPATCH_TIME_FOREVER)
            }
            session.invalidateAndCancel()
            task = null
            return waited == 0L && delegate.whole && !stopped
        }

        override fun stop() {
            stopped = true
            task?.cancel()
        }
    }

    /** The session's callbacks, on its own serial queue, one at a time. Nothing here throws. */
    private class Delegate(
        private val receiver: ModelReceiver,
        private val host: String,
        private val ended: () -> Unit,
    ) : NSObject(), NSURLSessionDataDelegateProtocol {
        @kotlin.concurrent.Volatile var whole = false
            private set
        private var refused = false
        private var redirects = 0

        override fun URLSession(
            session: NSURLSession,
            dataTask: NSURLSessionDataTask,
            didReceiveResponse: NSURLResponse,
            completionHandler: (NSURLSessionResponseDisposition) -> Unit,
        ) {
            val http = didReceiveResponse as? NSHTTPURLResponse
            val go = http != null && runCatching {
                receiver.head(
                    ModelHead(
                        http.statusCode.toInt(),
                        IosModelDownloader.rangeStart(http.valueForHTTPHeaderField("Content-Range")),
                        http.expectedContentLength,
                    ),
                )
            }.getOrDefault(false)
            if (!go) refused = true
            completionHandler(if (go) NSURLSessionResponseAllow else NSURLSessionResponseCancel)
        }

        override fun URLSession(session: NSURLSession, dataTask: NSURLSessionDataTask, didReceiveData: NSData) {
            if (refused) return
            val taken = runCatching {
                val n = didReceiveData.length.toInt()
                if (n == 0) return@runCatching true
                val bytes = ByteArray(n)
                val from = didReceiveData.bytes ?: return@runCatching false
                bytes.usePinned { memcpy(it.addressOf(0), from, didReceiveData.length) }
                receiver.bytes(bytes, n)
            }.getOrDefault(false)
            if (!taken) {
                refused = true
                dataTask.cancel()
            }
        }

        override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) {
            whole = didCompleteWithError == null && !refused
            ended()
        }

        /** Only https on the model host itself, a few times; anything else is refused and comes back as the answer. */
        override fun URLSession(
            session: NSURLSession,
            task: NSURLSessionTask,
            willPerformHTTPRedirection: NSHTTPURLResponse,
            newRequest: NSURLRequest,
            completionHandler: (NSURLRequest?) -> Unit,
        ) {
            val to = newRequest.URL
            // Only to another of the listed addresses: the one fixed place files come from.
            val ok = to != null && to.scheme == "https" && to.host == host && to.absoluteString?.let { it in LISTED } == true && ++redirects <= MAX_REDIRECTS
            completionHandler(if (ok) newRequest else null)
        }
    }

    private companion object {
        const val USER_AGENT = "Cairn"
        const val REFUSED = "not a listed model file"
        const val MAX_REDIRECTS = 5
        val LISTED: Set<String> by lazy { ModelList.addresses(ModelPlatform.IOS) }

        /** Longest wait for the next piece of an answer. */
        const val WAIT_S = 60.0

        /** Longest for one whole file (70 MB on a slow line). */
        const val WHOLE_S = 3600.0
    }
}
