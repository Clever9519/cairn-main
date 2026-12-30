package com.cairnlabs.core.backup.drive

import com.cairnlabs.core.backup.auto.PendingUpload
import com.cairnlabs.core.backup.set.ArraySource
import com.cairnlabs.core.crypto.VaultCrypto
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/** §26.14: Drive's own SHA-256 of a piece, asked for with every list and every upload, and never guessed. */
class DriveFingerprintTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private class Tokens : DriveTokens {
        override fun get() = "t"
        override fun refresh(old: String) = "t"
    }

    private val fake = FakeDrive().also { it.givesSha256 = true }
    private val client = DriveClient(DriveHttp(fake) { true }, Tokens(), { }, { 0.5 })
    private var pending: PendingUpload? = null
    private fun store() = DriveSyncStore(client, "ab".repeat(16), { pending }, { pending = it }, { false })
    private val name = "0".repeat(32) + ".blob"
    private fun sha(bytes: ByteArray): String =
        VaultCrypto.streamingSha256().also { it.update(bytes) }.finish().joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    @Test
    fun itComesWithTheUploadAndWithTheList() {
        val bytes = Random(3).nextBytes(9_000_000) // more than one part
        val s = store()
        s.list()
        assertNull(s.fingerprint(name), "not there")
        s.upload(name, ArraySource(bytes))
        assertEquals(sha(bytes), s.fingerprint(name))
        val sent = fake.sent.size
        assertEquals(sha(bytes), s.fingerprint(name))
        assertEquals(sent, fake.sent.size, "it asks nothing itself")
        s.write("keys", byteArrayOf(1, 2))
        assertEquals(sha(byteArrayOf(1, 2)), s.fingerprint("keys"))

        val later = store()
        assertNull(later.fingerprint(name), "known from a list only")
        later.list()
        assertEquals(sha(bytes), later.fingerprint(name))
        // What Drive holds is not what it was sent.
        fake.storedAs[fake.idsOf(fake.idsOf("appDataFolder", "ab".repeat(16)).single(), name).single()] = byteArrayOf(9)
        later.list()
        assertNotEquals(sha(bytes), later.fingerprint(name))
        later.delete(name)
        assertNull(later.fingerprint(name))
    }

    /** Of two files of one name, the one every read goes to. */
    @Test
    fun itIsOfTheNewestFileOfThatName() {
        val s = store()
        s.list()
        val folder = fake.idsOf("appDataFolder", "ab".repeat(16)).single()
        fake.seed(folder, name, byteArrayOf(1))
        fake.seed(folder, name, byteArrayOf(2))
        s.list()
        assertEquals(sha(byteArrayOf(2)), s.fingerprint(name))
    }

    @Test
    fun aDriveThatGivesNoneSaysSo() {
        fake.givesSha256 = false
        val s = store()
        s.upload(name, ArraySource(byteArrayOf(1)))
        assertNull(s.fingerprint(name))
        s.list()
        assertNull(s.fingerprint(name))
    }
}
