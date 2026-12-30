package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.drive.ClientDriveStorage
import com.cairnlabs.core.backup.drive.DriveBackupsProblem
import com.cairnlabs.core.backup.drive.DriveClient
import com.cairnlabs.core.backup.drive.DriveHttp
import com.cairnlabs.core.backup.drive.DriveQuota
import com.cairnlabs.core.backup.drive.DriveStorageAccess
import com.cairnlabs.core.backup.drive.DriveTokens
import com.cairnlabs.core.backup.drive.FakeDrive
import com.cairnlabs.core.backup.drive.HttpResponse
import com.cairnlabs.core.backup.drive.HttpTransport
import com.cairnlabs.core.backup.drive.NetworkException
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.activeSync
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.SyncState
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Step 7a: the storage bar's numbers for the open vault, from the Backup page's model down to the requests. */
class StorageBarTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val c by lazy { CloudVault() }
    private val fake = FakeDrive().also { it.validToken = "t" }

    /** Every address asked for, in order. */
    private val asked = mutableListOf<String>()
    private var limit: String? = "1000"
    private var usage = 600L

    /** Runs right before each request. */
    private var before: (String) -> Unit = { }

    /** The thread of the counting: runs at once, or waits for [go]. */
    private var hold = false
    private val waiting = ArrayDeque<() -> Unit>()
    private fun go() { while (waiting.isNotEmpty()) waiting.removeFirst()() }

    private val google = HttpTransport { request ->
        val what = request.url.substringAfterLast('/')
        before(what)
        asked += what
        when {
            what != "about" -> fake.send(request)
            fake.offline -> throw NetworkException()
            request.headers["Authorization"] != "Bearer ${fake.validToken}" -> HttpResponse(401, emptyMap(), ByteArray(0))
            else -> HttpResponse(200, emptyMap(), "{\"storageQuota\":{${limit?.let { "\"limit\":\"$it\"," }.orEmpty()}\"usage\":\"$usage\"}}".encodeToByteArray())
        }
    }

    private open inner class Phone : AutoBackupPlatform {
        override fun pickFolder(onResult: (PickedFolder?) -> Unit) = onResult(null)
        override fun probe(folder: PickedFolder) = true
        override fun release(treeUri: String) = Unit
        override fun authorizeDrive(account: String?, onFailed: () -> Unit, onResult: (String?) -> Unit) = onResult(null)
        override fun revokeDrive(account: String) = Unit
        override fun schedule(state: AutoBackupState) = Unit
        override fun runNow(kind: DestinationKind) = Unit
        override fun cancel(kind: DestinationKind) = Unit
        override fun cancelAll() = Unit
        override fun askNotifications() = Unit
        override fun now() = c.ms

        /** As the app's own ([theAppAsksBehindTheGateOnAThreadOfItsOwn]). */
        override fun askDriveStorage(account: String, goOn: () -> Boolean, then: (DriveStorageAccess?) -> Unit) {
            val tokens = object : DriveTokens {
                override fun get() = "t"
                override fun refresh(old: String) = "t"
            }
            val task = { then(ClientDriveStorage(DriveClient(DriveHttp(google) { c.states.read().drive != null && goOn() }, tokens, { }, { 0.5 }))) }
            if (hold) waiting += task else task()
        }
    }

    private fun page(vault: UnlockedVaultV2 = c.vault, phone: AutoBackupPlatform = Phone()) =
        AutoBackupModel(vault, c.sets, c.states, phone, worker = { it() }, main = { it() })

    /** The backup's own folder on Drive, with [bytes] in it, beside another backup's. */
    private fun backup(bytes: Int = 250): String {
        val folder = fake.seedFolder(assertNotNull(c.sets.setIdHex()))
        fake.seed(folder, "piece", ByteArray(bytes))
        fake.seed(fake.seedFolder("b".repeat(32)), "piece", ByteArray(90))
        return folder
    }

    private fun StorageBar.parts() = storage?.let { listOf(it.byBackup, it.byOthers, it.free) }

    @Test
    fun itSaysHowFullTheAccountIsAndWhatThisBackupTakes() {
        backup()
        val bar = page().storageBar
        assertNull(bar.storage)
        assertTrue(asked.isEmpty(), "nothing is asked before the page does")
        bar.load()
        assertEquals(listOf<Long?>(250, 350, 400), bar.parts())
        assertEquals(c.ms, bar.storage?.askedAt)
        assertNull(bar.problem)
        assertFalse(bar.asking)
        assertEquals("about", asked.first())
        c.vault.lock()
    }

    // ---- Owner's four cases --------------------------------------------------------------------

    @Test
    fun noInternet() {
        backup()
        val bar = page().storageBar
        fake.offline = true
        bar.load()
        assertEquals(DriveBackupsProblem.UNREACHABLE, bar.problem)
        assertNull(bar.storage, "nothing known is not an empty account")
        assertFalse(bar.asking)
        fake.offline = false
        bar.load()
        assertNull(bar.problem)
        assertEquals(listOf<Long?>(250, 350, 400), bar.parts())
        // Gone again: the last numbers stay, with their age.
        val then = c.ms
        c.ms += 3_600_000
        fake.offline = true
        bar.load()
        assertEquals(DriveBackupsProblem.UNREACHABLE, bar.problem)
        assertEquals(listOf<Long?>(250, 350, 400), bar.parts())
        assertEquals(then, bar.storage?.askedAt)
        c.vault.lock()
    }

    @Test
    fun theInternetGoesWhileTheBackupIsCounted() {
        backup()
        val bar = page().storageBar
        before = { if (it == "files") fake.offline = true }
        bar.load()
        assertEquals(DriveBackupsProblem.UNREACHABLE, bar.problem)
        assertEquals(listOf<Long?>(null, null, 400), bar.parts(), "Google's own numbers are there, and the backup's part is not taken for nothing")
        c.vault.lock()
    }

    @Test
    fun signedOut() {
        backup()
        val bar = page().storageBar
        fake.validToken = "another"
        bar.load()
        assertEquals(DriveBackupsProblem.SIGNED_OUT, bar.problem)
        assertNull(bar.storage)
        c.vault.lock()
    }

    /** P35.16: the owner has to choose the account again. */
    @Test
    fun withNoAccountOnlyASignInHelps() {
        c.states.update { it.copy(drive = DriveDestinationState("")) }
        val bar = page().storageBar
        bar.load()
        assertEquals(DriveBackupsProblem.SIGNED_OUT, bar.problem)
        assertFalse(bar.asking)
        assertTrue(asked.isEmpty())
        c.vault.lock()
    }

    @Test
    fun storageFull() {
        backup()
        usage = 1000
        val bar = page().storageBar
        bar.load()
        assertNull(bar.problem, "a full account still answers")
        assertEquals(listOf<Long?>(250, 750, 0), bar.parts())
        assertTrue(assertNotNull(bar.storage).full)
        c.vault.lock()
    }

    @Test
    fun noStorageLimit() {
        backup()
        limit = null
        val bar = page().storageBar
        bar.load()
        assertNull(bar.problem)
        assertEquals(listOf<Long?>(250, 350, null), bar.parts())
        assertFalse(assertNotNull(bar.storage).full)
        c.vault.lock()
    }

    // ---- Who is asked, and when --------------------------------------------------------------------

    @Test
    fun googlesNumbersDoNotWaitForTheCount() {
        backup()
        val bar = page().storageBar
        var meanwhile: List<Long?>? = null
        before = { if (it == "files") meanwhile = bar.parts().also { assertTrue(bar.asking) } }
        bar.load()
        assertEquals(listOf<Long?>(null, null, 400), meanwhile)
        c.vault.lock()
    }

    @Test
    fun aCountHoldsWhileTheBackupStandsAsItDid() {
        val folder = backup()
        val bar = page().storageBar
        bar.load()
        fake.seed(folder, "from another phone", ByteArray(50))
        usage = 700
        asked.clear()
        c.ms += 60_000
        bar.load()
        assertEquals(listOf("about"), asked)
        assertEquals(listOf<Long?>(250, 450, 300), bar.parts())
        // This phone sent something.
        c.states.update { it.copy(drive = it.drive!!.copy(itemsThere = 1)) }
        bar.load()
        assertEquals(listOf<Long?>(300, 400, 300), bar.parts())
        // Or the count is old.
        fake.seed(folder, "one more", ByteArray(10))
        c.ms += StorageBar.COUNT_AGAIN_MS
        bar.load()
        assertEquals(listOf<Long?>(310, 390, 300), bar.parts())
        c.vault.lock()
    }

    @Test
    fun aSecondAskWhileOneIsOnIsIgnored() {
        backup()
        hold = true
        val bar = page().storageBar
        bar.load()
        bar.load()
        assertEquals(1, waiting.size)
        go()
        assertFalse(bar.asking)
        assertNotNull(bar.storage)
        c.vault.lock()
    }

    @Test
    fun withDriveOffNothingIsAskedAndNothingShown() {
        backup()
        val page = page()
        val bar = page.storageBar
        bar.load()
        assertNotNull(bar.storage)
        c.states.update { it.copy(drive = null, folder = FolderDestinationState(CloudVault.TREE, "Backups")) }
        page.refresh()
        assertNull(bar.storage)
        asked.clear()
        bar.load()
        assertTrue(asked.isEmpty())
        assertNull(bar.problem)
        // Nor while its copy is being deleted.
        c.states.update { it.copy(drive = DriveDestinationState(CloudVault.ACCOUNT, deleting = true, deletingSetHex = "a".repeat(32))) }
        page.refresh()
        bar.load()
        assertTrue(asked.isEmpty())
        assertNull(bar.storage)
        c.vault.lock()
    }

    @Test
    fun driveTurnedOffWhileItIsAskedEndsItAndIsNoProblem() {
        backup()
        val page = page()
        before = { if (it == "about") c.states.update { s -> s.copy(drive = null) } }
        page.storageBar.load()
        assertEquals(listOf("about"), asked, "the request that was on its way, and none after it")
        assertNull(page.storageBar.problem)
        assertFalse(page.storageBar.asking)
        page.refresh()
        assertNull(page.storageBar.storage)
        c.vault.lock()
    }

    @Test
    fun anotherAccountStartsWithNothing() {
        backup()
        val page = page()
        page.storageBar.load()
        c.states.update { it.copy(drive = DriveDestinationState("b@example.com")) }
        page.refresh()
        assertNull(page.storageBar.storage, "never the old account's numbers")
        var first: List<Long?>? = null
        before = { if (it == "files") first = page.storageBar.parts() }
        page.storageBar.load()
        assertEquals(listOf<Long?>(null, null, 400), first, "nor its count")
        assertEquals(250, page.storageBar.storage?.byBackup)
        c.vault.lock()
    }

    @Test
    fun aDecoyAndAnotherAreaGetNothing() {
        backup()
        TestVaultsV2.otherPhrase().use { p -> c.vault.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
        val other = CloudVault()
        for (vault in listOf(c.reopen(TestVaultsV2.otherPin), other.vault)) {
            val page = page(vault)
            page.storageBar.load()
            // Not even if its page were to name the account.
            val asIfShown = StorageBar(vault, c.sets, c.states, Phone(), worker = { it() }, main = { it() }) { CloudVault.ACCOUNT }
            asIfShown.load()
            for (bar in listOf(page.storageBar, asIfShown)) {
                assertNull(bar.storage)
                assertNull(bar.problem)
                assertFalse(bar.asking)
            }
        }
        assertTrue(asked.isEmpty(), "and Google hears nothing")
        // The owner's again.
        val bar = page(c.reopen()).storageBar
        bar.load()
        assertEquals(250, bar.storage?.byBackup)
        c.vault.lock()
        other.vault.lock()
    }

    /** Its index names a set, as after a join, but this phone's backup is another area's. */
    @Test
    fun anAreaThatNamesASetGetsNothingWhileTheBackupIsAnothers() {
        TestVaultsV2.otherPhrase().use { p -> c.vault.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
        val decoy = c.reopen(TestVaultsV2.otherPin)
        c.save { it.copy(sync = SyncState(ObjectId.random(), ObjectId.random())) }
        assertNotNull(decoy.activeSync)
        val bar = StorageBar(decoy, c.sets, c.states, Phone(), worker = { it() }, main = { it() }) { CloudVault.ACCOUNT }
        bar.load()
        assertTrue(asked.isEmpty())
        assertNull(bar.storage)
        c.vault.lock()
    }

    @Test
    fun aPhoneThatJoinedCountsTheSetItSyncsWith() {
        backup()
        val joined = ObjectId.random()
        fake.seed(fake.seedFolder(joined.toHex()), "piece", ByteArray(77))
        c.save { it.copy(sync = SyncState(ObjectId.random(), joined)) }
        val bar = page().storageBar
        bar.load()
        assertEquals(77, bar.storage?.byBackup)
        c.vault.lock()
    }

    @Test
    fun aLockEmptiesItAndEndsTheCount() {
        backup()
        val page = page()
        val bar = page.storageBar
        bar.load()
        assertNotNull(bar.storage)
        c.ms += StorageBar.COUNT_AGAIN_MS
        asked.clear()
        before = { if (it == "about") { c.vault.lock(); page.locked() } }
        bar.load()
        assertEquals(listOf("about"), asked, "nothing more goes out")
        assertNull(bar.storage)
        assertNull(bar.problem)
        assertFalse(bar.asking)
        bar.load()
        assertFalse(bar.asking)
    }

    @Test
    fun whateverGoesWrongTheAskEnds() {
        backup()
        val said = "secret text"
        val phones = listOf(
            object : Phone() {
                override fun askDriveStorage(account: String, goOn: () -> Boolean, then: (DriveStorageAccess?) -> Unit) = error(said)
            },
            object : Phone() {
                override fun askDriveStorage(account: String, goOn: () -> Boolean, then: (DriveStorageAccess?) -> Unit) = then(object : DriveStorageAccess {
                    override fun quota(): DriveQuota = error(said)
                    override fun bytesOf(setHex: String) = 0L
                })
            },
            object : Phone() {
                override fun askDriveStorage(account: String, goOn: () -> Boolean, then: (DriveStorageAccess?) -> Unit) = then(object : DriveStorageAccess {
                    override fun quota() = DriveQuota(1, 1)
                    override fun bytesOf(setHex: String): Long = throw DestinationException(Problem.FAILED)
                })
            },
        )
        for (phone in phones) {
            val bar = page(phone = phone).storageBar
            bar.load()
            assertFalse(bar.asking)
            assertEquals(DriveBackupsProblem.FAILED, bar.problem)
        }
        c.vault.lock()
    }

    // ---- The app's own code, read as text -----------------------------------------------------------

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private fun code(path: String) = root.resolve(path).readText()

    @Test
    fun theAppAsksBehindTheGateOnAThreadOfItsOwn() {
        val body = code("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").substringAfter("override fun askDriveStorage(").substringBefore("\n            }\n")
        assertTrue("= cloudIo.execute {" in body, body)
        assertTrue("{ states.read().drive != null && goOn() }" in body, body)
    }

    /** The storage numbers come with the permission that Cairn has. Another one is Owner's to decide. */
    @Test
    fun noNewGooglePermission() {
        val auth = code("shared/src/androidMain/kotlin/com/cairnlabs/core/backup/drive/AndroidDriveAuth.kt")
        assertEquals(listOf("listOf(Scope(DRIVE_APPDATA_SCOPE), Scope(EMAIL_SCOPE))"), Regex("setRequestedScopes\\((.*?\\)\\))\\)").findAll(auth).map { it.groupValues[1] }.toList())
        assertTrue("const val DRIVE_APPDATA_SCOPE = \"https://www.googleapis.com/auth/drive.appdata\"" in auth)
        assertTrue("const val EMAIL_SCOPE = \"email\"" in auth)
    }
}
