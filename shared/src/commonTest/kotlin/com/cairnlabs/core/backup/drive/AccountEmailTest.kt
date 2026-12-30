package com.cairnlabs.core.backup.drive

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P10.10: the account's email, asked of Google once after the grant. */
class AccountEmailTest {

    private class Recording(private val answer: (HttpRequest) -> HttpResponse) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        override fun send(request: HttpRequest): HttpResponse {
            sent += request
            return answer(request)
        }
    }

    private fun ok(json: String) = HttpResponse(200, emptyMap(), json.encodeToByteArray())

    @Test
    fun theEmailComesFromUserinfo() {
        val http = Recording { ok("""{"sub":"1","email":"someone@example.com","email_verified":true}""") }
        assertEquals("someone@example.com", fetchAccountEmail(http, "ya29.TOKEN"))
        val request = http.sent.single()
        assertEquals("GET", request.method)
        assertEquals(USERINFO_URL, request.url)
        assertEquals("Bearer ya29.TOKEN", request.headers["Authorization"])
    }

    @Test
    fun anythingElseIsNull() {
        assertNull(fetchAccountEmail(Recording { HttpResponse(401, emptyMap(), ByteArray(0)) }, "t"), "refused token")
        assertNull(fetchAccountEmail(Recording { ok("""{"sub":"1"}""") }, "t"), "no email field")
        assertNull(fetchAccountEmail(Recording { ok("""{"email":"not-an-address"}""") }, "t"), "not an address")
        assertNull(fetchAccountEmail(Recording { ok("""{"email":"@example.com"}""") }, "t"), "nothing before @")
        assertNull(fetchAccountEmail(Recording { ok("not json") }, "t"), "garbage")
        assertNull(fetchAccountEmail(Recording { throw NetworkException() }, "t"), "no connection")
    }

    @Test
    fun theGateStillDecides() {
        // Through the Drive gate with nothing open: refused, nothing sent, null.
        val inner = Recording { ok("""{"email":"someone@example.com"}""") }
        val permit = NetworkPermit()
        assertNull(fetchAccountEmail(DriveHttp(inner) { permit.isOpen }, "t"))
        assertTrue(inner.sent.isEmpty())
        permit.open()
        assertEquals("someone@example.com", fetchAccountEmail(DriveHttp(inner) { permit.isOpen }, "t"))
    }
}
