package com.cairnlabs.core.backup.drive

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Google's address that names the account a token belongs to (needs the `email` scope). */
const val USERINFO_URL = "https://www.googleapis.com/oauth2/v3/userinfo"

/**
 * The email of the Google account [token] was granted for, or null when it
 * cannot be had (P10.10, found on the S25).
 *
 * Google Play services' `AuthorizationClient` grants Drive access but never
 * says which account the owner chose: every field of its answer that could
 * name the account is empty, even with the `email` scope granted. The app
 * needs the email to keep the account (the silent token in the worker, the
 * masked line on the page, the revoke on a duress unlock), so it asks Google
 * once, right after the grant, through [http] (the one transport behind the
 * Drive gate; CLAUDE.md rule 3 as of 2026-11-19: "while the owner turns Drive
 * backup on").
 *
 * Never throws, and never puts [token] in a message: any failure, refusal or
 * odd answer is null, which the caller treats as a failed sign-in.
 */
fun fetchAccountEmail(http: HttpTransport, token: String): String? {
    val response = try {
        http.send(HttpRequest(method = "GET", url = USERINFO_URL, headers = mapOf("Authorization" to "Bearer $token")))
    } catch (e: Exception) {
        return null
    }
    if (response.code != 200) return null
    return try {
        Json.parseToJsonElement(response.body.decodeToString()).jsonObject["email"]
            ?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.length in 3..320 && it.indexOf('@') in 1 until it.length - 1 }
    } catch (e: Exception) {
        null
    }
}
