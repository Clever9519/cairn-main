package com.cairnlabs.core.backup.drive

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * P10.8c: the gate every Drive request goes through (CLAUDE.md rule 3). A
 * refusal throws and the transport never sees the request, so no byte leaves.
 */
class DriveHttpTest {

    private class Recording : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        val answer = HttpResponse(200, mapOf("x" to "y"), byteArrayOf(1, 2, 3))
        override fun send(request: HttpRequest): HttpResponse {
            sent += request
            return answer
        }
    }

    private val good = "https://www.googleapis.com/drive/v3/files"

    private fun get(url: String) = HttpRequest("GET", url)

    private fun assertRefused(url: String, driveOn: Boolean = true) {
        val transport = Recording()
        val e = assertFailsWith<IllegalStateException>("should refuse: $url") {
            DriveHttp(transport) { driveOn }.send(get(url))
        }
        assertEquals("network use refused", e.message)
        assertTrue(transport.sent.isEmpty(), "nothing may be sent for: $url")
    }

    @Test
    fun refusesWhenDriveIsOff() {
        assertRefused(good, driveOn = false)
        // The state is read at every request, not once when the gate is built.
        var on = true
        val transport = Recording()
        val http = DriveHttp(transport) { on }
        http.send(get(good))
        on = false
        assertFailsWith<IllegalStateException> { http.send(get(good)) }
        assertEquals(1, transport.sent.size)
    }

    @Test
    fun refusesOtherHosts() {
        listOf(
            "https://evil.example/drive/v3/files",
            "https://www.googleapis.com.evil.example/drive/v3/files",
            "https://evil.www.googleapis.com/drive/v3/files",
            "https://googleapis.com/drive/v3/files",
            "https://oauth2.googleapis.com/token",
            "https://user@www.googleapis.com/drive/v3/files",
            "https://user:pw@www.googleapis.com/drive/v3/files",
            "https://www.googleapis.com@evil.example/drive/v3/files",
            "https://www.googleapis.com:443@evil.example/drive/v3/files",
            "https://evil.example/www.googleapis.com",
            "https://evil.example?www.googleapis.com",
            "https://evil.example#www.googleapis.com",
            "https://evil.example/@www.googleapis.com/",
            "https://www.googleapis.com.",
            "https://www.googleapis.com%2eevil.example/",
            "https://www.googleapis.com%40evil.example/",
            "https://",
            "https:///www.googleapis.com/",
        ).forEach { assertRefused(it) }
    }

    @Test
    fun refusesPlainHttp() {
        assertRefused("http://www.googleapis.com/drive/v3/files")
        assertRefused("ftp://www.googleapis.com/drive/v3/files")
        assertRefused("//www.googleapis.com/drive/v3/files")
        assertRefused("www.googleapis.com/drive/v3/files")
        assertRefused("")
    }

    @Test
    fun refusesAmbiguousUrls() {
        listOf(
            // Backslash: some parsers read it as a slash, others as part of the host.
            "https://evil.example\\@www.googleapis.com/",
            "https://www.googleapis.com\\.evil.example/",
            "https://evil.example\\www.googleapis.com/",
            // Whitespace and control characters, anywhere.
            " https://www.googleapis.com/drive",
            "https://www.googleapis.com/drive ",
            "https://www.googleapis.com /drive",
            "https://www.googleapis.com\t.evil.example/",
            "https://www.googleapis.com\n.evil.example/",
            "https://www.googleapis.com\r\n/",
            "https://www.googleapis.com\u0000.evil.example/",
            "https://www.googleapis.com/dr\u0007ive",
            "https://www.googleapis.com/drive\u007f",
            // Non-ASCII, which a transport may fold into a different host.
            "https://www.googleapis.com。evil.example/",
            "https://www.gоogleapis.com/",
            // Case: the host is matched exactly, so a different spelling is refused.
            "https://WWW.GOOGLEAPIS.COM/drive",
            "https://www.GoogleApis.com/drive",
            "HTTPS://www.googleapis.com/drive",
            "Https://www.googleapis.com/drive",
            // Ports: only none or 443 is allowed.
            "https://www.googleapis.com:80/drive",
            "https://www.googleapis.com:8443/drive",
            "https://www.googleapis.com:0443/drive",
            "https://www.googleapis.com:4430/drive",
            "https://www.googleapis.com:/drive",
            "https://www.googleapis.com:443:443/drive",
            "https://www.googleapis.com:abc/drive",
            "https://www.googleapis.com:443.evil.example/",
            // Not a host at all.
            "https://[::1]/drive",
            "https://www.googleapis.com:443@/",
        ).forEach { assertRefused(it) }
    }

    @Test
    fun passesAGoodRequestThrough() {
        val transport = Recording()
        val request = HttpRequest(
            method = "POST",
            url = good,
            query = listOf("uploadType" to "resumable"),
            headers = mapOf("Authorization" to "Bearer t0ken"),
            body = byteArrayOf(9),
        )
        val response = DriveHttp(transport) { true }.send(request)
        assertSame(request, transport.sent.single())
        assertSame(transport.answer, response)
    }

    @Test
    fun allowsTheUsualShapesOfAGoodUrl() {
        listOf(
            "https://www.googleapis.com",
            "https://www.googleapis.com/",
            "https://www.googleapis.com/upload/drive/v3/files",
            "https://www.googleapis.com:443/drive/v3/files",
            "https://www.googleapis.com/drive/v3/files/abc?x=1",
            "https://www.googleapis.com?x=1",
            "https://www.googleapis.com#frag",
            // A name that merely contains the host elsewhere is still on the right host.
            "https://www.googleapis.com/evil.example/@x",
        ).forEach { url ->
            val transport = Recording()
            DriveHttp(transport) { true }.send(get(url))
            assertEquals(1, transport.sent.size, "should allow: $url")
        }
    }

    @Test
    fun theGateChecksDriveFirst() {
        // All three failures give the same message, and nothing is sent.
        val transport = Recording()
        val http = DriveHttp(transport) { false }
        val e = assertFailsWith<IllegalStateException> { http.send(get("http://evil.example/")) }
        assertEquals("network use refused", e.message)
        assertTrue(transport.sent.isEmpty())
    }

    @Test
    fun aRefusalNeverEchoesTheRequest() {
        val http = DriveHttp(Recording()) { true }
        val e = assertFailsWith<IllegalStateException> {
            http.send(
                HttpRequest(
                    "GET", "https://evil.example/secret-path",
                    headers = mapOf("Authorization" to "Bearer t0ken"),
                ),
            )
        }
        assertEquals("network use refused", e.message)
        assertNull(e.cause)
    }

    @Test
    fun aRequestsTextHoldsNoHeaders() {
        val request = HttpRequest(
            method = "PUT",
            url = good,
            query = listOf("access_token" to "queryT0ken"),
            headers = mapOf("Authorization" to "Bearer t0ken"),
            body = "bodyText".encodeToByteArray(),
        )
        val text = request.toString()
        assertEquals("PUT $good", text)
        assertFalse(text.contains("Authorization"))
        assertFalse(text.contains("t0ken"))
        assertFalse(text.contains("queryT0ken"))
        assertFalse(text.contains("bodyText"))
    }

    @Test
    fun aResponseFindsHeadersByLowerCaseName() {
        val response = HttpResponse(308, mapOf("range" to "bytes=0-9"), ByteArray(0))
        assertEquals("bytes=0-9", response.header("Range"))
        assertEquals("bytes=0-9", response.header("range"))
        assertNull(response.header("location"))
        assertContentEquals(ByteArray(0), response.body)
    }

    @Test
    fun noNetworkIsANetworkException() {
        val cause = RuntimeException("x")
        val e = NetworkException(cause)
        assertEquals("network unavailable", e.message)
        assertSame(cause, e.cause)
        assertNull(NetworkException().cause)
    }

    // P12-10: the transport repeats the gate's check with this function, so it is pinned here.
    @Test
    fun isDriveUrlIsTheTransportsOwnHostCheck() {
        assertTrue(isDriveUrl("https://www.googleapis.com/oauth2/v3/userinfo")) // the email request
        assertTrue(isDriveUrl("https://www.googleapis.com:443/drive/v3/files?q=a%20b"))
        listOf(
            "http://www.googleapis.com/drive/v3/files",
            "https://oauth2.googleapis.com/token",
            "https://googleapis.com/drive/v3/files",
            "https://www.googleapis.com.evil.example/",
            "https://www.googleapis.com@evil.example/",
            "https://www.googleapis.com:8443/",
            "https://evil.example/?www.googleapis.com",
            "https://www.googleapis.com\\@evil.example/",
        ).forEach { assertFalse(isDriveUrl(it), "should refuse: $it") }
    }
}
