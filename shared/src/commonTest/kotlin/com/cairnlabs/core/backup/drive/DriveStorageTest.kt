package com.cairnlabs.core.backup.drive

import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Step 7a: Google's storage numbers and the size of a backup, through the real gate and client. */
class DriveStorageTest {
    private val fake = FakeDrive().also { it.validToken = TOKEN }
    private val asked = mutableListOf<HttpRequest>()

    /** What `about` answers: the body, or a code for a failure. */
    private var about = quota("\"limit\":\"16106127360\",\"usage\":\"9000\",\"usageInDrive\":\"8000\"")
    private var gateOpen = true
    private var refreshed = TOKEN

    private fun quota(inside: String) = "{\"storageQuota\":{$inside}}"

    /** [FakeDrive] with Google's `about` beside it. */
    private val drive = HttpTransport { request ->
        asked += request
        when {
            !request.url.endsWith("/drive/v3/about") -> fake.send(request)
            fake.offline -> throw NetworkException()
            request.headers["Authorization"] != "Bearer ${fake.validToken}" -> HttpResponse(401, emptyMap(), ByteArray(0))
            else -> HttpResponse(200, emptyMap(), about.encodeToByteArray())
        }
    }
    private val tokens = object : DriveTokens {
        override fun get() = TOKEN
        override fun refresh(old: String) = refreshed
    }
    private val access = ClientDriveStorage(DriveClient(DriveHttp(drive) { gateOpen }, tokens, { }, { 0.5 }))

    private fun problem(block: () -> Unit) = assertFailsWith<DestinationException> { block() }.problem

    // ---- Google's numbers -------------------------------------------------------------------

    @Test
    fun theNumbersComeWithOneSmallRequest() {
        assertEquals(DriveQuota(limit = 16_106_127_360, used = 9000), access.quota())
        val request = asked.single()
        assertEquals("GET", request.method)
        assertEquals("https://www.googleapis.com/drive/v3/about", request.url)
        assertEquals(listOf("fields" to "storageQuota(limit,usage)"), request.query, "nothing of the owner's name, photo or address")
        assertNull(request.body)
    }

    @Test
    fun anAccountWithoutALimitHasNone() {
        about = quota("\"usage\":\"9000\"")
        assertEquals(DriveQuota(limit = null, used = 9000), access.quota())
        about = quota("\"limit\":null,\"usage\":\"9000\"")
        assertEquals(DriveQuota(limit = null, used = 9000), access.quota())
    }

    /** An answer that cannot be read must not look like an empty account, nor like one without a limit. */
    @Test
    fun anAnswerThatCannotBeReadIsNoAnswer() {
        for (odd in listOf("{}", quota(""), quota("\"limit\":\"100\""), quota("\"limit\":\"much\",\"usage\":\"1\""), quota("\"limit\":\"100\",\"usage\":\"-1\""), "<html>", "")) {
            about = odd
            assertEquals(Problem.FAILED, problem { access.quota() }, odd)
        }
    }

    @Test
    fun noInternetAndSignedOutAreToldApart() {
        fake.offline = true
        assertEquals(Problem.UNREACHABLE, problem { access.quota() })
        assertEquals(Problem.UNREACHABLE, problem { access.bytesOf(MINE) })
        fake.offline = false
        fake.validToken = "another"
        assertEquals(Problem.SIGNED_OUT, problem { access.quota() })
        refreshed = "another"
        assertEquals(9000, access.quota().used, "a token that only ran out is made anew")
    }

    @Test
    fun nothingGoesOutWhileTheGateIsShut() {
        gateOpen = false
        assertEquals(Problem.FAILED, problem { access.quota() })
        assertEquals(Problem.FAILED, problem { access.bytesOf(MINE) })
        assertTrue(asked.isEmpty(), "rule 3")
    }

    // ---- What the backup takes ----------------------------------------------------------------

    @Test
    fun everyFileOfTheSetCountsAndNothingElse() {
        val folder = fake.seedFolder(MINE)
        for (i in 1..5) fake.seed(folder, "piece$i", ByteArray(i * 10))
        fake.seed(folder, "piece5", ByteArray(7)) // Drive allows two of one name, and both take room
        fake.seed(fake.seedFolder(MINE), "log", ByteArray(1000)) // two folders of one name too
        fake.seed(fake.seedFolder("b".repeat(32)), "piece1", ByteArray(5000))
        fake.pageCap = 2
        assertEquals(1157, access.bytesOf(MINE))
        val files = asked.filter { it.query.toMap()["fields"] == "nextPageToken,files(size)" }
        assertEquals(4, files.size, "three pages and one")
        assertTrue(files.all { it.query.toMap()["pageSize"] == "1000" })
        assertTrue(asked.all { it.method == "GET" }, "it only reads")
    }

    @Test
    fun anEmptyFirstPageIsNotAnEmptyBackup() {
        fake.seed(fake.seedFolder(MINE), "piece", ByteArray(42))
        fake.firstPageEmpty = true
        assertEquals(42, access.bytesOf(MINE))
    }

    @Test
    fun aBackupThatHasNotBegunTakesNothingAndNoFolderIsMade() {
        assertEquals(0, access.bytesOf(MINE))
        assertTrue(fake.allIds().isEmpty())
    }

    // ---- The parts of the bar -------------------------------------------------------------------

    private fun bar(limit: Long?, used: Long, mine: Long?) = DriveStorage(DriveQuota(limit, used), mine, askedAt = 1)

    @Test
    fun thePartsAreTheWholeBar() {
        val normal = bar(limit = 100, used = 60, mine = 25)
        assertEquals(listOf<Long?>(25, 35, 40), listOf(normal.byBackup, normal.byOthers, normal.free))
        assertFalse(normal.full)
        // Google has not counted the newest files yet.
        val early = bar(limit = 100, used = 10, mine = 30)
        assertEquals(listOf<Long?>(30, 0, 70), listOf(early.byBackup, early.byOthers, early.free))
        assertEquals(30, early.used)
        for (b in listOf(normal, early)) assertEquals(100, b.byBackup!! + b.byOthers!! + b.free!!)
    }

    @Test
    fun aFullAccountHasNothingFree() {
        assertTrue(bar(limit = 100, used = 100, mine = 100).full)
        assertFalse(bar(limit = 100, used = 99, mine = 1).full)
        // More than the limit, as after a smaller plan: never less than nothing free.
        val over = bar(limit = 100, used = 130, mine = 30)
        assertEquals(listOf<Long?>(30, 100, 0), listOf(over.byBackup, over.byOthers, over.free))
        assertTrue(over.full)
        assertTrue(bar(limit = 0, used = 0, mine = 0).full, "an account that was given no storage")
    }

    @Test
    fun withoutALimitNothingIsFreeAndNothingFull() {
        val none = bar(limit = null, used = 60, mine = 25)
        assertNull(none.free)
        assertFalse(none.full)
        assertEquals(35, none.byOthers)
    }

    @Test
    fun whatIsNotCountedYetIsNotNothing() {
        val counting = bar(limit = 100, used = 60, mine = null)
        assertNull(counting.byBackup)
        assertNull(counting.byOthers)
        assertEquals(listOf<Long?>(60, 40), listOf(counting.used, counting.free))
    }

    private companion object {
        const val TOKEN = "tok-7a"
        val MINE = "a".repeat(32)
    }
}
