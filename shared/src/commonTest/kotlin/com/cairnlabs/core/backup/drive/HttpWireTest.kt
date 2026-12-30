package com.cairnlabs.core.backup.drive

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * P10.8f: the network-free parts of the Android transport. The transport
 * itself ([com.cairnlabs.core.backup.drive.net.UrlConnectionTransport]) is
 * Android only and needs a real TLS connection, so it is checked on a phone.
 */
class HttpWireTest {

    @Test
    fun patchGoesAsAPostWithTheOverrideHeader() {
        assertEquals("POST" to mapOf("X-HTTP-Method-Override" to "PATCH"), HttpWire.wireMethod("PATCH"))
    }

    @Test
    fun otherMethodsGoAsTheyAre() {
        for (method in listOf("GET", "POST", "PUT", "DELETE")) {
            assertEquals(method to emptyMap(), HttpWire.wireMethod(method))
        }
    }

    @Test
    fun noQueryAddsNoQuestionMark() {
        assertEquals("https://www.googleapis.com/drive/v3/files", HttpWire.withQuery("https://www.googleapis.com/drive/v3/files", emptyList()) { it })
    }

    @Test
    fun theQueryIsJoinedAndEveryNameAndValueIsEncoded() {
        val seen = mutableListOf<String>()
        val url = HttpWire.withQuery("https://h/p", listOf("a b" to "c&d", "q" to "x=y")) { text ->
            seen += text
            text.uppercase()
        }
        assertEquals("https://h/p?A B=C&D&Q=X=Y", url)
        assertEquals(listOf("a b", "c&d", "q", "x=y"), seen, "each name and value goes through the encoder once, in order")
    }

    @Test
    fun responseHeaderNamesAreLowerCaseAndTheStatusLineIsDropped() {
        val headers = HttpWire.lowerCaseHeaders(
            mapOf(
                null to listOf("HTTP/1.1 308 Resume Incomplete"),
                "Range" to listOf("bytes=0-42"),
                "Location" to listOf("https://www.googleapis.com/upload/x?upload_id=1"),
            ),
        )
        assertEquals(mapOf("range" to "bytes=0-42", "location" to "https://www.googleapis.com/upload/x?upload_id=1"), headers)
        assertEquals("bytes=0-42", HttpResponse(308, headers, ByteArray(0)).header("Range"))
    }

    @Test
    fun aRepeatedHeaderIsJoinedAndNullValuesAreSkipped() {
        val headers = HttpWire.lowerCaseHeaders(
            mapOf("Set-Cookie" to listOf("a=1", "b=2"), "X-Gone" to null, "x-gone2" to listOf(null)),
        )
        assertEquals("a=1, b=2", headers["set-cookie"])
        assertEquals(null, headers["x-gone"])
        assertEquals("", headers["x-gone2"])
    }
}
