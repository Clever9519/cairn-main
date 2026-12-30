@file:OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)

package com.cairnlabs.core.backup.drive

import com.cairnlabs.core.backup.auto.IOS_DRIVE_SYNC
import com.cairnlabs.core.backup.drive.net.IosDriveTransport
import com.cairnlabs.core.backup.drive.net.percentEncode
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.KeychainCodes
import com.cairnlabs.core.crypto.KeychainStore
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import platform.AuthenticationServices.ASPresentationAnchor
import platform.AuthenticationServices.ASWebAuthenticationPresentationContextProvidingProtocol
import platform.AuthenticationServices.ASWebAuthenticationSession
import platform.CoreCrypto.CC_SHA256
import platform.Foundation.NSBundle
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSURL
import platform.Foundation.NSURLComponents
import platform.Foundation.NSURLQueryItem
import platform.Foundation.timeIntervalSince1970
import platform.Security.SecRandomCopyBytes
import platform.Security.kSecRandomDefault
import platform.UIKit.UIApplication
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.darwin.NSObject
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** Google's sign-in address the app itself calls (build 22): the token exchange and the revoke. Nothing else of it. */
private const val TOKEN_URL = "https://oauth2.googleapis.com/token"
private const val REVOKE_URL = "https://oauth2.googleapis.com/revoke"

/** Google's sign-in page, opened in Apple's sheet (never by the app's own network code). */
private const val AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth"

/** The app's own hidden folder on Drive, and the account's email for the page; nothing else of the account. */
private const val SCOPES = "https://www.googleapis.com/auth/drive.appdata email"

/** True only for the two sign-in addresses, exactly: the token transport's whole list (rule 3 as of build 22). */
internal fun isGoogleSignInUrl(url: String): Boolean = url == TOKEN_URL || url == REVOKE_URL

/** The Info.plist key that holds the iPhone client ID, filled from `GOOGLE_IOS_CLIENT_ID` in iosApp/project.yml. */
internal const val CLIENT_ID_KEY = "CairnGoogleClientID"

private const val CLIENT_SUFFIX = ".apps.googleusercontent.com"

/**
 * Google sign-in for Drive backup on iPhone (build 22, P33.14b; Owner 2026-12-24: "the feature is called automatic
 * backup", so it signs in once and never asks again). iPhone has no Play services, so:
 *
 * - **Connecting**: Google's own page in Apple's `ASWebAuthenticationSession` sheet (Google's code, not ours, sees the
 *   password), with PKCE and a `state` check. Only `drive.appdata` and `email` are asked for.
 * - **The renewal key** (Google's refresh token) goes to the iPhone Keychain, this device only, readable after the
 *   phone's first unlock so a background backup can run while it is locked (`PROTECTION_AFTER_FIRST_UNLOCK`). It never
 *   reaches iCloud or an iPhone backup. Turning Drive off, a new account, or erasing the vault deletes it.
 * - **The access token** lives in memory only, for an hour at most, and is never stored, logged or put in a message.
 * - **Google refusing the renewal key** (password changed, access removed): [DriveTokens] throws `SIGNED_OUT`, so the
 *   backup pauses and the page offers Sign In Again. No prompt opens by itself.
 *
 * The token exchange and the revoke go through their own [IosDriveTransport], which allows exactly two addresses
 * ([isGoogleSignInUrl]). The account's email comes from Drive's own host ([fetchAccountEmail]).
 */
internal class IosDriveAuth(
    private val keychain: KeychainStore,
    /** Runs on the network worker (never the main thread). */
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    /** Rule 5: Google's screens may need a code from another app; the vault waits 180 s. Returns the release. */
    private val grace: () -> (() -> Unit),
) {
    /**
     * The client ID from Info.plist, or null while it is the placeholder (Drive then shows as not set up), and always while [IOS_DRIVE_SYNC] is off: the
     * one place that reads it, so without it nothing of Google Drive exists.
     */
    val clientId: String? = if (!IOS_DRIVE_SYNC) null else (NSBundle.mainBundle.objectForInfoDictionaryKey(CLIENT_ID_KEY) as? String)
        ?.trim()?.takeIf { it.endsWith(CLIENT_SUFFIX) && it.length > CLIENT_SUFFIX.length && it.all { c -> c.isLetterOrDigit() || c == '-' || c == '.' } }

    val configured: Boolean get() = clientId != null

    private val signIn = IosDriveTransport(allowed = ::isGoogleSignInUrl)
    private val drive = IosDriveTransport()

    /** The sheet under way: kept, or iOS lets it go before it answers. Main thread. */
    private var sheet: ASWebAuthenticationSession? = null
    private var anchor: Anchor? = null

    /** The access token from the last exchange, so the first upload needs no second one. */
    private val cached = AtomicReference<Cached?>(null)

    private class Cached(val account: String, val token: String, val until: Double)

    /**
     * Main thread. Opens Google's page for [account] (or any account when null). Exactly one callback, once, on the main
     * thread: [onResult] with the account's email, or null when the owner backed out or refused; [onFailed] when it could
     * not be done (no client ID, no window, Google's answer unreadable, no network). [withGrace] false for a restore.
     */
    fun authorize(account: String?, onFailed: () -> Unit, onResult: (String?) -> Unit, withGrace: Boolean = true) {
        val id = clientId ?: return onFailed()
        if (sheet != null) return onFailed()
        val window = keyWindow() ?: return onFailed()
        val scheme = "com.googleusercontent.apps." + id.removeSuffix(CLIENT_SUFFIX)
        val redirect = "$scheme:/oauth2redirect"
        val verifier = randomText(64)
        val state = randomText(32)
        val query = buildList {
            add("client_id" to id)
            add("redirect_uri" to redirect)
            add("response_type" to "code")
            add("scope" to SCOPES)
            add("code_challenge" to base64Url(sha256(verifier.encodeToByteArray())))
            add("code_challenge_method" to "S256")
            add("state" to state)
            if (!account.isNullOrEmpty()) add("login_hint" to account)
        }
        val url = NSURL.URLWithString(AUTH_URL + "?" + query.joinToString("&") { (k, v) -> percentEncode(k) + "=" + percentEncode(v) })
            ?: return onFailed()

        var answered = false
        // A restore on the first screens has no vault to keep open: no grace then, as on Android.
        val release = if (withGrace) grace() else ({})
        fun finish(block: () -> Unit) {
            if (answered) return
            answered = true
            sheet = null
            anchor = null
            release()
            block()
        }

        val session = ASWebAuthenticationSession(uRL = url, callbackURLScheme = scheme) { callback: NSURL?, error: NSError? ->
            main {
                if (error != null || callback == null) return@main finish { onResult(null) }
                val items = NSURLComponents(uRL = callback, resolvingAgainstBaseURL = false).queryItems
                    ?.filterIsInstance<NSURLQueryItem>()?.associate { it.name to it.value }.orEmpty()
                val code = items["code"]
                if (items["state"] != state || code.isNullOrEmpty()) return@main finish { onResult(null) }
                worker {
                    val email = runCatching { exchange(id, code, verifier, redirect) }.getOrNull()
                    main { finish { if (email == null) onFailed() else onResult(email) } }
                }
            }
        }
        val provider = Anchor(window)
        session.presentationContextProvider = provider
        // Nothing of Google's sign-in is left in Safari: connecting is a one-time step.
        session.prefersEphemeralWebBrowserSession = true
        sheet = session
        anchor = provider
        if (!session.start()) finish(onFailed)
    }

    /** On the worker: the code for tokens, the email, the renewal key into the Keychain. The email, or null. */
    private fun exchange(id: String, code: String, verifier: String, redirect: String): String? {
        val answer = post(
            TOKEN_URL,
            listOf("client_id" to id, "code" to code, "code_verifier" to verifier, "redirect_uri" to redirect, "grant_type" to "authorization_code"),
        ) ?: return null
        val access = answer.access ?: return null
        val renewal = answer.refresh ?: return null
        val email = fetchAccountEmail(drive, access) ?: return null
        val stored = "$email\n$renewal".encodeToByteArray()
        try {
            if (keychain.write(KeychainCodes.ACCOUNT_DRIVE_REFRESH, stored, KeychainCodes.PROTECTION_AFTER_FIRST_UNLOCK) != KeychainCodes.SUCCESS) return null
        } finally {
            stored.fill(0)
        }
        cached.store(Cached(email, access, now() + answer.seconds - 60))
        return email
    }

    /** The tokens for [account]'s runs: memory only, renewed from the Keychain. Any thread but the main one. */
    fun tokens(account: String): DriveTokens = object : DriveTokens {
        override fun get(): String {
            cached.load()?.takeIf { it.account == account && it.until > now() }?.let { return it.token }
            return renew()
        }

        override fun refresh(old: String): String {
            cached.load()?.takeIf { it.token == old }?.let { cached.compareAndSet(it, null) }
            return renew()
        }

        private fun renew(): String {
            val id = clientId ?: throw DestinationException(Problem.SIGNED_OUT)
            val renewal = renewalFor(account) ?: throw DestinationException(Problem.SIGNED_OUT)
            val answer = try {
                post(TOKEN_URL, listOf("client_id" to id, "refresh_token" to renewal, "grant_type" to "refresh_token"), refused = true)
            } catch (_: NetworkException) {
                throw DestinationException(Problem.UNREACHABLE)
            }
            val access = answer?.access ?: throw DestinationException(Problem.SIGNED_OUT)
            cached.store(Cached(account, access, now() + answer.seconds - 60))
            return access
        }
    }

    /** True while the Keychain holds a renewal key for [account]. Any thread. */
    fun signedIn(account: String): Boolean = renewalFor(account) != null

    /**
     * Fire and forget: the renewal key goes from the Keychain at once, then Google is asked to take back this iPhone's
     * access (the grant is this app's on iPhone, not Android's). Never throws.
     */
    fun revoke(account: String) {
        val renewal = renewalFor(account)
        cached.store(null)
        runCatching { keychain.delete(KeychainCodes.ACCOUNT_DRIVE_REFRESH) }
        if (renewal != null) worker { runCatching { post(REVOKE_URL, listOf("token" to renewal)) } }
    }

    /** Erasing the vault, or Drive turned off: everything forgotten here, no network. Any thread. */
    fun forget() {
        cached.store(null)
        runCatching { keychain.delete(KeychainCodes.ACCOUNT_DRIVE_REFRESH) }
    }

    private fun renewalFor(account: String): String? {
        val status = IntArray(1)
        val bytes = runCatching { keychain.read(KeychainCodes.ACCOUNT_DRIVE_REFRESH, null, status) }.getOrNull() ?: return null
        return try {
            val text = bytes.decodeToString()
            val cut = text.indexOf('\n')
            if (cut <= 0 || text.substring(0, cut) != account) null else text.substring(cut + 1).takeIf { it.isNotEmpty() }
        } finally {
            bytes.fill(0)
        }
    }

    private class Answer(val access: String?, val refresh: String?, val seconds: Long)

    /**
     * One form POST to a sign-in address. Null for a refusal (4xx) when [refused], or any unreadable answer; throws
     * [NetworkException] when no answer came. Nothing of the answer or the request is ever logged.
     */
    private fun post(url: String, form: List<Pair<String, String>>, refused: Boolean = false): Answer? {
        val body = form.joinToString("&") { (k, v) -> percentEncode(k) + "=" + percentEncode(v) }.encodeToByteArray()
        val response = signIn.send(
            HttpRequest(method = "POST", url = url, headers = mapOf("Content-Type" to "application/x-www-form-urlencoded"), body = body),
        )
        body.fill(0)
        if (response.code !in 200..299) {
            if (refused && response.code in 500..599) throw NetworkException()
            return null
        }
        if (url == REVOKE_URL) return Answer(null, null, 0)
        val json = runCatching { Json.parseToJsonElement(response.body.decodeToString()).jsonObject }.getOrNull() ?: return null
        return Answer(
            access = json["access_token"]?.jsonPrimitive?.contentOrNull,
            refresh = json["refresh_token"]?.jsonPrimitive?.contentOrNull,
            seconds = json["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600L,
        )
    }

    private class Anchor(private val window: UIWindow) : NSObject(), ASWebAuthenticationPresentationContextProvidingProtocol {
        override fun presentationAnchorForWebAuthenticationSession(session: ASWebAuthenticationSession): ASPresentationAnchor = window
    }

    private fun keyWindow(): UIWindow? =
        UIApplication.sharedApplication.connectedScenes.filterIsInstance<UIWindowScene>().firstNotNullOfOrNull { it.keyWindow }

    private companion object {
        fun now(): Double = NSDate().timeIntervalSince1970

        const val UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"

        /** [n] characters from PKCE's set, from the system's secure random source. */
        fun randomText(n: Int): String {
            val raw = ByteArray(n)
            raw.usePinned { SecRandomCopyBytes(kSecRandomDefault, n.convert(), it.addressOf(0)) }
            return buildString { for (b in raw) append(UNRESERVED[(b.toInt() and 0xFF) % UNRESERVED.length]) }
        }

        fun sha256(data: ByteArray): ByteArray {
            val out = ByteArray(32)
            data.usePinned { src -> out.usePinned { dst -> CC_SHA256(src.addressOf(0), data.size.convert(), dst.addressOf(0).reinterpret<kotlinx.cinterop.UByteVar>()) } }
            return out
        }

        fun base64Url(bytes: ByteArray): String {
            val table = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
            val sb = StringBuilder()
            var i = 0
            while (i < bytes.size) {
                val b0 = bytes[i].toInt() and 0xFF
                val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else -1
                val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else -1
                sb.append(table[b0 shr 2])
                sb.append(table[((b0 and 3) shl 4) or (if (b1 < 0) 0 else b1 shr 4)])
                if (b1 >= 0) sb.append(table[((b1 and 15) shl 2) or (if (b2 < 0) 0 else b2 shr 6)])
                if (b2 >= 0) sb.append(table[b2 and 63])
                i += 3
            }
            return sb.toString()
        }
    }
}
