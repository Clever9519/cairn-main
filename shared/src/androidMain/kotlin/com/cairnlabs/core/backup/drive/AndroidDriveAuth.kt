package com.cairnlabs.core.backup.drive

import android.accounts.Account
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import com.google.android.gms.auth.api.identity.AuthorizationClient
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Google sign-in for Drive backup (P10.8), through Google Play services'
 * `AuthorizationClient`. The sign-in, token and revoke traffic is Play
 * services' own, in another process: this class opens no connection (rule 3).
 *
 * Only the `drive.appdata` scope is asked for: the app's own hidden folder on
 * Drive, nothing else of the account. The access token is held in memory for
 * one run and is never saved, logged or put in an exception (rule 2): every
 * exception here is a [DestinationException] with a fixed message and no cause.
 *
 * @param lookupEmail finds the account's email for a fresh token when Play
 *   services' answer names none (P10.10: on the S25 it never does), and calls
 *   back on the main thread with it, or null. Null where no lookup is needed
 *   (revoking).
 */
class AndroidDriveAuth(
    context: Context,
    private val lookupEmail: ((token: String, onEmail: (String?) -> Unit) -> Unit)? = null,
) {

    private val context = context.applicationContext

    private val client: AuthorizationClient get() = Identity.getAuthorizationClient(context)

    /**
     * Main thread. Asks Play services to authorize [account] (or lets the owner
     * choose one when null). When Play services needs the owner, the pending
     * screen is started through [launch], which must call its second argument
     * with the screen's result code and its `Intent`, whatever the code (P29.1:
     * Google's error status comes in an intent too), or throw if the screen
     * cannot be opened. Exactly one callback is called, once: [onResult] with
     * the account's email, or with null when the owner backed out (cancelled
     * or did not grant the scope); [onFailed] when it could not be done
     * (Play services missing or failing, no screen, an unreadable answer, or a
     * grant that names no account).
     *
     * The caller holds the `GOOGLE_ACCOUNT` grace (rule 5) from before [launch]
     * until a callback.
     */
    fun authorize(
        account: String?,
        launch: (IntentSender, (resultCode: Int, data: Intent?) -> Unit) -> Unit,
        onFailed: () -> Unit,
        onResult: (String?) -> Unit,
    ) {
        var answered = false
        val answer: (String?) -> Unit = { email ->
            if (!answered) {
                answered = true
                onResult(email)
            }
        }
        val fail: () -> Unit = {
            if (!answered) {
                answered = true
                onFailed()
            }
        }
        // A grant needs the account's email, since the model keeps the account: a grant without one is a
        // failure the owner is told about, never a silent "backed out".
        val settle: (AuthorizationResult) -> Unit = { result ->
            if (DRIVE_APPDATA_SCOPE !in result.grantedScopes) {
                answer(null) // the scope was not granted: backed out
            } else {
                val email = emailOf(result, account)
                val token = result.accessToken
                when {
                    email != null -> answer(email)
                    // P10.10: Play services' answer names no account; ask Google once with the new token.
                    token != null && lookupEmail != null -> lookupEmail.invoke(token) { found ->
                        if (found == null) fail() else answer(found)
                    }
                    else -> fail()
                }
            }
        }
        try {
            client.authorize(request(account))
                .addOnSuccessListener { result ->
                    if (!result.hasResolution()) {
                        settle(result)
                        return@addOnSuccessListener
                    }
                    val sender = result.pendingIntent?.intentSender
                    if (sender == null) {
                        fail()
                        return@addOnSuccessListener
                    }
                    try {
                        launch(sender) { code, data ->
                            when (googleScreenAnswer(code, data != null)) {
                                GoogleScreenAnswer.BACKED_OUT -> {
                                    answer(null)
                                    return@launch
                                }
                                GoogleScreenAnswer.FAILED -> {
                                    fail()
                                    return@launch
                                }
                                GoogleScreenAnswer.READ -> {}
                            }
                            val authorized = try {
                                client.getAuthorizationResultFromIntent(data!!)
                            } catch (e: ApiException) {
                                // P29.1: only the owner's own cancel is silent; Google refusing (an app with no
                                // OAuth client, say) is a failure the page names.
                                if (googleStatusIsBackOut(e.statusCode)) null else {
                                    fail()
                                    return@launch
                                }
                            } catch (e: Exception) {
                                fail()
                                return@launch
                            }
                            if (authorized == null) answer(null) else settle(authorized)
                        }
                    } catch (e: Exception) {
                        fail()
                    }
                }
                .addOnFailureListener { fail() }
        } catch (e: Exception) {
            fail()
        }
    }

    /**
     * Worker thread. The tokens for one run of [account]: [DriveTokens.get]
     * asks Play services silently (waiting at most 30 s). A result that needs
     * the owner, or a sign-in-required answer, is [Problem.SIGNED_OUT]; no
     * answer in time, Play services missing or any other failure is
     * [Problem.UNREACHABLE]. [DriveTokens.refresh] first has Play services
     * forget the refused token.
     */
    fun tokens(account: String): DriveTokens = object : DriveTokens {
        override fun get(): String = fetch(account)

        override fun refresh(old: String): String {
            // Forgetting the refused token is a courtesy to the cache; a failure here must not stop the new ask.
            try {
                await(client.clearToken(ClearTokenRequest.builder().setToken(old).build()))
            } catch (e: DestinationException) {
                // Ignored: fetch below says whether Play services can be reached at all.
            }
            return fetch(account)
        }
    }

    /** Fire and forget: asks Play services to revoke the app's access to [account]'s Drive data. Never throws. */
    fun revoke(account: String) {
        try {
            val request = RevokeAccessRequest.builder()
                .setAccount(Account(account, GOOGLE_ACCOUNT_TYPE))
                .setScopes(listOf(Scope(DRIVE_APPDATA_SCOPE)))
                .build()
            client.revokeAccess(request).addOnFailureListener { }
        } catch (e: Throwable) {
            // Best effort by design.
        }
    }

    private fun fetch(account: String): String {
        val result = await(client.authorize(request(account)))
        if (result.hasResolution()) throw DestinationException(Problem.SIGNED_OUT)
        if (DRIVE_APPDATA_SCOPE !in result.grantedScopes) throw DestinationException(Problem.SIGNED_OUT)
        return result.accessToken ?: throw DestinationException(Problem.SIGNED_OUT)
    }

    private fun <T> await(task: Task<T>): T = try {
        Tasks.await(task, AWAIT_SECONDS, TimeUnit.SECONDS)
    } catch (e: ExecutionException) {
        val status = (e.cause as? ApiException)?.statusCode
        throw DestinationException(if (status == CommonStatusCodes.SIGN_IN_REQUIRED) Problem.SIGNED_OUT else Problem.UNREACHABLE)
    } catch (e: TimeoutException) {
        throw DestinationException(Problem.UNREACHABLE)
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw DestinationException(Problem.UNREACHABLE)
    } catch (e: java.util.concurrent.CancellationException) {
        throw DestinationException(Problem.UNREACHABLE)
    }

    private fun request(account: String?): AuthorizationRequest {
        val builder = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(DRIVE_APPDATA_SCOPE), Scope(EMAIL_SCOPE)))
        if (account != null) builder.setAccount(Account(account, GOOGLE_ACCOUNT_TYPE))
        return builder.build()
    }

    /** The granted account's email, or null when Play services names none and none was [asked] for. */
    private fun emailOf(result: AuthorizationResult, asked: String?): String? =
        result.toGoogleSignInAccount()?.email?.takeIf { it.isNotEmpty() } ?: asked

    companion object {
        const val DRIVE_APPDATA_SCOPE = "https://www.googleapis.com/auth/drive.appdata"

        /**
         * The account's email address (P10.10, found on the S25): Play services fills in
         * `toGoogleSignInAccount().email` only when this is asked for too, and the model
         * needs the email to keep the account. A basic scope; Google's consent screen names it.
         */
        const val EMAIL_SCOPE = "email"
        private const val GOOGLE_ACCOUNT_TYPE = "com.google"
        private const val AWAIT_SECONDS = 30L
    }
}
