package com.cairnlabs.core.backup.drive

import com.cairnlabs.core.backup.set.ArraySource
import com.cairnlabs.core.crypto.VaultCrypto
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** docs/DESIGN_CLOUD_2.md, part A, 2: one file is asked for by its name, and the set is never listed for it. */
class DriveFindFileTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private class Tokens : DriveTokens {
        override fun get() = "t"
        override fun refresh(old: String) = "t"
    }

    private val fake = FakeDrive().also { it.givesSha256 = true }
    private val client = DriveClient(DriveHttp(fake) { true }, Tokens(), { }, { 0.5 })
    private val setHex = "ab".repeat(16)
    private fun store() = DriveSyncStore(client, setHex, { null }, { }, { false })
    private val name = "0".repeat(32) + ".blob"
    private fun sha(bytes: ByteArray): String =
        VaultCrypto.streamingSha256().also { it.update(bytes) }.finish().joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    @Test
    fun oneFileIsFoundWithOneRequestWhateverTheSetHolds() {
        val folder = fake.seedFolder(setHex)
        repeat(30) { fake.seed(folder, "other$it", byteArrayOf(1)) }
        val bytes = ByteArray(5_000) { it.toByte() }
        val id = fake.seed(folder, name, bytes)
        fake.pageCap = 5
        val found = assertNotNull(client.findFile(folder, name))
        assertEquals(listOf(id, name, "5000", sha(bytes)), listOf(found.id, found.name, found.size.toString(), found.sha256))
        assertEquals(1, fake.sent.size)
        assertNull(client.findFile(folder, "0".repeat(32) + ".thumb"))
        assertNull(client.findFile("elsewhere", name))
        assertEquals(3, fake.sent.size)
        assertTrue(fake.sent.all { it.query.getValue("q").startsWith("name = '") })
    }

    @Test
    fun theStoreReadsWhatItFoundWithoutAList() {
        val folder = fake.seedFolder(setHex)
        val old = byteArrayOf(9, 9)
        val bytes = ByteArray(5_000) { (it * 3).toByte() }
        fake.seed(folder, name, old)
        val id = fake.seed(folder, name, bytes)
        val s = store()
        assertNull(s.fingerprint(name))
        assertEquals(5_000L, s.find(name), "the newest of that name, as every read takes")
        assertEquals(sha(bytes), s.fingerprint(name))
        assertContentEquals(bytes.copyOfRange(100, 200), s.readRange(name, 100, 199))
        // The folder, the file, the part. And the folder is known from then on.
        assertEquals(3, fake.sent.size)
        assertEquals(5_000L, s.find(name))
        assertEquals(4, fake.sent.size)
        assertEquals(listOf(id to "bytes=100-199"), fake.downloadLog.toList())
        // Asked afresh each time.
        fake.setBytes(id, ByteArray(7))
        assertEquals(7L, s.find(name))
        fake.remove(id)
        assertEquals(2L, s.find(name))
    }

    /** Looking makes nothing on Drive, as a list does. */
    @Test
    fun aSetWithoutAFolderHasNothingAndGetsNone() {
        assertNull(store().find(name))
        assertEquals(emptySet(), fake.allIds())
    }

    /** Two files of one name: a write or a delete after a find still takes both. */
    @Test
    fun aFindHidesNoSecondFileFromADelete() {
        val folder = fake.seedFolder(setHex)
        fake.seed(folder, name, byteArrayOf(1))
        fake.seed(folder, name, byteArrayOf(2))
        val s = store()
        assertEquals(1L, s.find(name))
        s.delete(name)
        assertEquals(emptyList(), fake.idsOf(folder, name))
        assertNull(s.fingerprint(name))
        s.upload(name, ArraySource(byteArrayOf(3, 4)))
        assertEquals(2L, s.find(name))
        assertEquals(sha(byteArrayOf(3, 4)), s.fingerprint(name))
    }

    /** Step 2, part B: by its id and its time a job tells whether a file is the one that it fetched before, without fetching it. */
    @Test
    fun aListingTellsWhichFileItIs() {
        val folder = fake.seedFolder(setHex)
        val id = fake.seed(folder, name, byteArrayOf(1))
        val s = store()
        assertNull(s.mark(name), "not listed yet")
        s.list()
        val mark = assertNotNull(s.mark(name))
        assertEquals(id, mark.id)
        assertTrue(mark.modified.isNotEmpty())
        val asked = fake.sent.size
        assertNull(s.mark("0".repeat(32) + ".thumb"))
        assertEquals(asked, fake.sent.size, "it asks nobody")
        // Written anew, it is the same file with another time, and that is known without a listing.
        s.write(name, byteArrayOf(2))
        assertEquals(id, assertNotNull(s.mark(name)).id)
        assertTrue(s.mark(name)!!.modified != mark.modified)
        s.delete(name)
        assertNull(s.mark(name))
    }

    /** docs/PLAN_CLOUD_3.md, job 5: a phone asks this way whether it was removed. An empty first page would have told it that it was not. */
    @Test
    fun anEmptyFirstPageIsNoAnswer() {
        val folder = fake.seedFolder(setHex)
        val revoked = "d/${"cd".repeat(16)}/revoked"
        fake.seed(folder, revoked, byteArrayOf(1))
        fake.firstPageEmpty = true
        assertTrue(client.hasFile(folder, revoked))
        assertEquals(2, fake.sent.size)
        assertFalse(client.hasFile(folder, name), "no page has it")
        assertEquals(4, fake.sent.size, "asked to the end")
        assertNotNull(client.findFile(folder, revoked))
    }

    @Test
    fun aDriveThatGivesNoFingerprintSaysSo() {
        fake.givesSha256 = false
        val folder = fake.seedFolder(setHex)
        fake.seed(folder, name, byteArrayOf(1))
        assertNull(assertNotNull(client.findFile(folder, name)).sha256)
    }
}
