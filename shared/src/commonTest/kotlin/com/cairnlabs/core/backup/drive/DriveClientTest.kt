package com.cairnlabs.core.backup.drive

import com.cairnlabs.core.backup.auto.PendingUpload
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.io.RandomAccessSource
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P10.8d: the Drive REST client against an in-memory Drive. The requests go
 * through the real [DriveHttp] gate, so a URL the gate would refuse fails here.
 */
class DriveClientTest {

    private val mib = 1024 * 1024

    /** Bytes made on the fly, so a 20 MiB source costs nothing until it is read. */
    private class PatternSource(override val size: Long) : RandomAccessSource {
        override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
            require(position + length <= size)
            for (i in 0 until length) into[offset + i] = ((position + i) % 251).toByte()
        }

        fun bytes() = ByteArray(size.toInt()).also { readFully(0, it, 0, it.size) }
    }

    private class Tokens(var current: String) : DriveTokens {
        var refreshes = 0
        override fun get() = current
        override fun refresh(old: String): String {
            refreshes++
            current = NEW_TOKEN
            return current
        }
    }

    private val fake = FakeDrive().also { it.validToken = TOKEN }
    private val tokens = Tokens(TOKEN)
    private val sleeps = mutableListOf<Long>()
    private val client = DriveClient(DriveHttp(fake) { true }, tokens, { sleeps += it }, { 0.5 })
    private val thrown = mutableListOf<DestinationException>()
    private val sessions = mutableListOf<PendingUpload?>()

    private fun failure(block: () -> Unit): DestinationException {
        val e = assertFailsWith<DestinationException> { block() }
        thrown += e
        return e
    }

    private fun upload(folder: String, name: String, source: RandomAccessSource, resume: PendingUpload? = null, stop: () -> Boolean = { false }) =
        client.upload(folder, name, source, resume, { sessions += it }, stop)

    // ---- P10.9c: reading sets back ----

    @Test
    fun listSetFoldersFollowsEveryPage() {
        fake.pageCap = 2
        val made = (1..5).map { fake.seedFolder("f$it") }
        val other = fake.seedFolder("nested")
        fake.seed(other, "a file")
        val found = client.listSetFolders()
        assertEquals(made + other, found.map { it.id })
        val first = fake.requests("GET", "/drive/v3/files").first()
        assertEquals("appDataFolder", first.query["spaces"])
        assertEquals("mimeType = 'application/vnd.google-apps.folder' and 'appDataFolder' in parents and trashed = false", first.query["q"])
        assertEquals("nextPageToken,files(id,name,size,modifiedTime)", first.query["fields"])
        assertEquals(3, fake.requests("GET", "/drive/v3/files").size, "five folders and one more at two a page")
    }

    @Test
    fun downloadRangeTakes206AndAWholeShortFile() {
        val folder = fake.seedFolder("ab12")
        val id = fake.seed(folder, "p", ByteArray(100) { it.toByte() })
        assertContentEquals(ByteArray(10) { (it + 20).toByte() }, client.downloadRange(id, 20, 29))
        assertEquals("bytes=20-29", fake.sent.last().headers["Range"])
        assertEquals("media", fake.sent.last().query["alt"])

        // A server that ignores Range and answers 200 with the whole file: fine from 0 when the file is no longer than asked.
        val whole = DriveClient(DriveHttp({ r -> fake.send(HttpRequest(r.method, r.url, r.query, r.headers - "Range", r.body)) }) { true }, tokens, { }, { 0.5 })
        assertEquals(100, whole.downloadRange(id, 0, 199).size)
        assertEquals(Problem.FAILED, failure { whole.downloadRange(id, 0, 49) }.problem, "more bytes than asked")
        assertEquals(Problem.FAILED, failure { whole.downloadRange(id, 20, 199) }.problem, "not from the start")
        assertEquals(Problem.FAILED, failure { client.downloadRange("missing", 0, 9) }.problem)
    }

    @Test
    fun createsFindsAndListsAFolder() {
        assertNull(client.findFolder("ab12"))
        val folder = client.createFolder("ab12")
        assertEquals(folder, client.findFolder("ab12"))
        assertNull(client.findFolder("cd34"))

        val find = fake.requests("GET", "/drive/v3/files").first()
        assertEquals("appDataFolder", find.query["spaces"])
        assertEquals(
            "name = 'ab12' and mimeType = 'application/vnd.google-apps.folder' and 'appDataFolder' in parents and trashed = false",
            find.query["q"],
        )
        assertEquals("files(id,name,createdTime)", find.query["fields"])
        assertEquals("id", fake.requests("POST", "/drive/v3/files").single().query["fields"])

        for (i in 1..5) fake.seed(folder, "piece$i", ByteArray(i))
        // P35.21: one file by name, in this folder alone, with one request.
        fake.sent.clear()
        assertTrue(client.hasFile(folder, "piece2"))
        assertFalse(client.hasFile(folder, "piece9"))
        assertFalse(client.hasFile("other", "piece2"))
        assertEquals(3, fake.sent.size)
        fake.pageCap = 2
        fake.sent.clear()
        val files = client.list(folder)
        assertEquals(listOf("piece1", "piece2", "piece3", "piece4", "piece5"), files.map { it.name })
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), files.map { it.size })
        assertTrue(files.all { it.modifiedTime.isNotEmpty() })
        assertEquals(3, fake.sent.size)
        val first = fake.sent.first()
        assertEquals("'$folder' in parents and trashed = false", first.query["q"])
        assertEquals("nextPageToken,files(id,name,size,modifiedTime,sha256Checksum)", first.query["fields"])
        assertEquals("1000", first.query["pageSize"])
        assertEquals("2", fake.sent[1].query["pageToken"])
        assertEquals("4", fake.sent[2].query["pageToken"])
    }

    @Test
    fun aCreateThatDriveAnswered503AfterCreatingDoesNotMakeASecondFolder() {
        fake.failCreateAfterStoring(1, 503)

        val folder = client.createFolder("ab12")

        assertEquals(1, fake.requests("POST", "/drive/v3/files").size, "the folder was found, not posted again")
        assertEquals(listOf(folder), client.findFolders("ab12"))
        assertEquals(1, sleeps.size)
    }

    @Test
    fun aCreateThatFailsBeforeCreatingIsPostedAgain() {
        fake.failNext(1, 503)

        val folder = client.createFolder("ab12")

        assertEquals(listOf(folder), client.findFolders("ab12"))
        assertEquals(2, fake.requests("POST", "/drive/v3/files").size)
    }

    @Test
    fun aCreateThatKeepsFailingGivesUp() {
        fake.failNext(1000, 503)

        assertEquals(Problem.FAILED, failure { client.createFolder("ab12") }.problem)
    }

    @Test
    fun severalFoldersOfOneNameAreAnsweredOldestFirstWhateverOrderDriveGives() {
        val first = fake.seedFolder("ab12")
        val second = fake.seedFolder("ab12")
        val third = fake.seedFolder("ab12")
        fake.newestFirst = true

        assertEquals(listOf(first, second, third), client.findFolders("ab12"))
        assertEquals(first, client.findFolder("ab12"))
        assertEquals(emptyList(), client.findFolders("cd34"))
    }

    @Test
    fun uploadsInChunksAndTheFileAppearsOnlyWhenWhole() {
        val folder = client.createFolder("ab12")
        val source = PatternSource(20L * mib)
        val listedBetweenChunks = mutableListOf<Int>()
        val file = upload(folder, "piece", source, stop = {
            listedBetweenChunks += client.list(folder).size
            false
        })

        assertEquals(listOf(0, 0), listedBetweenChunks)
        val puts = fake.requests("PUT")
        assertEquals(3, puts.size)
        assertEquals(
            listOf("bytes 0-${8 * mib - 1}/${20 * mib}", "bytes ${8 * mib}-${16 * mib - 1}/${20 * mib}", "bytes ${16 * mib}-${20 * mib - 1}/${20 * mib}"),
            puts.map { it.contentRange },
        )
        assertEquals(listOf(8 * mib, 8 * mib, 4 * mib), puts.map { it.bodySize })
        assertEquals("piece", file.name)
        assertEquals(20L * mib, file.size)
        assertContentEquals(source.bytes(), fake.bytesOf(file.id))
        assertEquals(listOf("piece"), client.list(folder).map { it.name })

        val open = fake.requests("POST", "/upload/drive/v3/files").single()
        assertEquals("resumable", open.query["uploadType"])
        assertEquals("id,name,size,modifiedTime,sha256Checksum", open.query["fields"])
        assertEquals((20 * mib).toString(), open.headers["X-Upload-Content-Length"])
        assertEquals("application/octet-stream", open.headers["X-Upload-Content-Type"])
        assertTrue(sessions.isEmpty(), "no resume was given, so there is nothing to clear")
    }

    @Test
    fun aStoppedUploadResumesWhereDriveSaysItIs() {
        val folder = client.createFolder("ab12")
        val source = PatternSource(20L * mib)
        val e = failure { upload(folder, "piece", source, stop = { fake.requests("PUT").isNotEmpty() }) }
        assertEquals(Problem.FAILED, e.problem)
        val pending = assertNotNull(sessions.single())
        assertEquals("piece", pending.name)
        assertEquals(20L * mib, pending.total)
        assertEquals(8 * mib, fake.received(0).size)
        assertTrue(client.list(folder).isEmpty())

        sessions.clear()
        fake.sent.clear()
        val file = upload(folder, "piece", source, resume = pending)

        val puts = fake.requests("PUT")
        assertEquals(1, puts.count { it.contentRange == "bytes */${20 * mib}" })
        assertEquals("bytes */${20 * mib}", puts.first().contentRange)
        assertEquals(0, puts.first().bodySize)
        assertEquals(3, puts.size)
        assertEquals(12 * mib, puts.drop(1).sumOf { it.bodySize })
        assertTrue(fake.requests("POST", "/upload").isEmpty(), "the session is reused")
        assertContentEquals(source.bytes(), fake.bytesOf(file.id))
        assertEquals(listOf<PendingUpload?>(null), sessions, "a finished upload clears the saved session")
    }

    /** P35.18: Wi-Fi goes while a part is on its way. */
    @Test
    fun aConnectionLostDuringAPartGoesOnFromTheLastByteDriveHas() {
        val folder = client.createFolder("ab12")
        val source = PatternSource(20L * mib)
        fake.dropInPut = 2 to 3 * mib
        val e = failure { upload(folder, "piece", source) }
        assertEquals(Problem.UNREACHABLE, e.problem)
        val pending = assertNotNull(sessions.single())
        assertEquals("piece" to 20L * mib, pending.name to pending.total)

        // Still offline: nothing is asked and the saved place stays.
        failure { upload(folder, "piece", source, resume = pending) }
        assertEquals(1, sessions.size)

        fake.offline = false
        sessions.clear()
        fake.sent.clear()
        val file = upload(folder, "piece", source, resume = pending)

        val puts = fake.requests("PUT")
        assertEquals("bytes */${20 * mib}", puts.first().contentRange)
        assertEquals("bytes ${11 * mib}-${19 * mib - 1}/${20 * mib}", puts[1].contentRange)
        assertEquals(9 * mib, puts.drop(1).sumOf { it.bodySize })
        assertTrue(fake.requests("POST", "/upload").isEmpty(), "the session is reused")
        assertContentEquals(source.bytes(), fake.bytesOf(file.id))
        assertEquals(listOf<PendingUpload?>(null), sessions)
    }

    @Test
    fun aFinishedSessionGivesTheFileWithoutSendingAnything() {
        val folder = client.createFolder("ab12")
        val source = PatternSource(1000)
        val first = upload(folder, "piece", source)
        val pending = PendingUpload("piece", "https://$DRIVE_HOST/upload/drive/v3/files?uploadType=resumable&upload_id=sess-1", 1000)
        fake.sent.clear()

        val again = upload(folder, "piece", source, resume = pending)

        assertEquals(first.id, again.id)
        assertEquals(1, fake.sent.size)
        assertEquals(listOf<PendingUpload?>(null), sessions)
    }

    @Test
    fun anExpiredSessionStartsAgain() {
        val folder = client.createFolder("ab12")
        val source = PatternSource(10L * mib)
        failure { upload(folder, "piece", source, stop = { true }) }
        val pending = assertNotNull(sessions.single())
        fake.expireSessions()
        sessions.clear()
        fake.sent.clear()

        val file = upload(folder, "piece", source, resume = pending)

        val puts = fake.requests("PUT")
        assertEquals("bytes */${10 * mib}", puts.first().contentRange)
        assertEquals(1, fake.requests("POST", "/upload").size, "a new session was opened")
        assertEquals(10 * mib, puts.drop(1).sumOf { it.bodySize }, "everything is sent again")
        assertContentEquals(source.bytes(), fake.bytesOf(file.id))
        assertEquals(listOf<PendingUpload?>(null), sessions)
    }

    @Test
    fun aSessionForAnotherNameIsLeftAlone() {
        val folder = client.createFolder("ab12")
        val source = PatternSource(1000)
        val other = PendingUpload("other", "https://$DRIVE_HOST/upload/drive/v3/files?uploadType=resumable&upload_id=sess-9", 1000)

        upload(folder, "piece", source, resume = other)

        assertTrue(fake.requests("PUT").none { it.contentRange?.startsWith("bytes */") == true })
        assertTrue(sessions.isEmpty(), "the other piece's session is not cleared")
    }

    @Test
    fun updateContentReplacesTheBytes() {
        val folder = client.createFolder("ab12")
        val file = upload(folder, "head", PatternSource(1000))
        val replacement = PatternSource(2500)

        val updated = client.updateContent(file.id, replacement, null, { sessions += it }, { false })

        assertEquals(file.id, updated.id)
        assertEquals(2500L, updated.size)
        assertContentEquals(replacement.bytes(), fake.bytesOf(file.id))
        assertContentEquals(replacement.bytes(), client.download(file.id))
        assertEquals(1, client.list(folder).size)
        val open = fake.requests("PATCH").single()
        assertEquals("/upload/drive/v3/files/${file.id}", open.path)
        assertEquals("resumable", open.query["uploadType"])
    }

    @Test
    fun aStoppedUpdateIsResumedByTheFileId() {
        val folder = client.createFolder("ab12")
        val file = upload(folder, "head", PatternSource(1000))
        val replacement = PatternSource(10L * mib)
        failure { client.updateContent(file.id, replacement, null, { sessions += it }, { true }) }
        val pending = assertNotNull(sessions.last())
        assertEquals(file.id, pending.name)
        fake.sent.clear()

        client.updateContent(file.id, replacement, pending, { sessions += it }, { false })

        assertEquals(2, fake.requests("PUT").size, "one status query and the last 2 MiB")
        assertContentEquals(replacement.bytes(), fake.bytesOf(file.id))
    }

    @Test
    fun deleteOfAMissingFileIsDone() {
        val folder = client.createFolder("ab12")
        val id = fake.seed(folder, "piece")
        client.delete(id)
        assertFalse(fake.exists(id))
        client.delete(id)
        client.delete("neverExisted")
        assertEquals(3, fake.requests("DELETE").size)
    }

    @Test
    fun a401RefreshesOnce() {
        tokens.current = "stale-token"
        fake.validToken = NEW_TOKEN
        assertTrue(client.list("any").isEmpty())

        assertEquals(1, tokens.refreshes)
        assertEquals(2, fake.sent.size)
        assertEquals("Bearer stale-token", fake.sent[0].headers["Authorization"])
        assertEquals("Bearer $NEW_TOKEN", fake.sent[1].headers["Authorization"])
        client.list("any")
        assertEquals(1, tokens.refreshes, "the new token is kept for the rest of the run")
    }

    @Test
    fun a401TwiceIsSignedOut() {
        fake.failNext(2, 401)
        val e = failure { client.list("any") }
        assertEquals(Problem.SIGNED_OUT, e.problem)
        assertEquals(1, tokens.refreshes)
        assertEquals(2, fake.sent.size)
    }

    @Test
    fun quotaIsFull() {
        fake.failNext(1, 403, "storageQuotaExceeded")
        val e = failure { upload("folder", "piece", PatternSource(10)) }
        assertEquals(Problem.FULL, e.problem)
        assertTrue(sleeps.isEmpty())
    }

    @Test
    fun rateLimitsAreRetriedThenFail() {
        fake.failNext(100, 429)
        val e = failure { client.list("any") }
        assertEquals(Problem.FAILED, e.problem)
        assertEquals(6, fake.sent.size)
        assertEquals(5, sleeps.size)
        sleeps.forEachIndexed { i, ms ->
            val base = 1000L shl i
            assertTrue(ms in base..base + 1000, "wait $i was $ms ms")
        }
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 16000L), sleeps.map { it - it % 1000 })
    }

    @Test
    fun aRateLimitThatPassesSucceeds() {
        fake.failNext(2, 403, "userRateLimitExceeded")
        assertTrue(client.list("any").isEmpty())
        fake.failNext(1, 503)
        assertTrue(client.list("any").isEmpty())
        assertEquals(3, sleeps.size)
        assertEquals(listOf(1000L, 2000L, 1000L), sleeps.map { it - it % 1000 })
    }

    @Test
    fun otherErrorsFailAtOnce() {
        fake.failNext(1, 403, "forbidden")
        assertEquals(Problem.FAILED, failure { client.list("any") }.problem)
        fake.failNext(1, 400)
        assertEquals(Problem.FAILED, failure { client.list("any") }.problem)
        assertTrue(sleeps.isEmpty())
    }

    @Test
    fun noConnectionIsUnreachable() {
        fake.offline = true
        val e = failure { client.list("any") }
        assertEquals(Problem.UNREACHABLE, e.problem)
        assertEquals(0, fake.sent.size)
        assertTrue(sleeps.isEmpty(), "no retry without a connection")
    }

    @Test
    fun noTokenInAnyExceptionMessage() {
        fake.failNext(2, 401)
        failure { client.list("any") }
        fake.validToken = null
        fake.failNext(1, 403, "storageQuotaExceeded")
        failure { client.createFolder("ab12") }
        fake.failNext(100, 429)
        failure { client.list("any") }
        fake.failNext(1, 400)
        failure { client.list("any") }
        fake.offline = true
        failure { client.list("any") }
        fake.offline = false
        failure { upload("folder", "piece", PatternSource(10L * mib), stop = { true }) }
        failure { DriveClient(DriveHttp(fake) { false }, tokens, { }, { 0.0 }).list("any") }

        assertEquals(7, thrown.size)
        for (e in thrown) {
            var cause: Throwable? = e
            while (cause != null) {
                val text = "${cause.message} $cause"
                for (secret in listOf(TOKEN, NEW_TOKEN, "stale", "sess-", "upload_id", "googleapis")) {
                    assertFalse(secret in text, "\"$secret\" is in: $text")
                }
                cause = cause.cause
            }
        }
    }

    private companion object {
        const val TOKEN = "ya29.SECRET-token-value"
        const val NEW_TOKEN = "ya29.OTHER-token-value"
    }
}
