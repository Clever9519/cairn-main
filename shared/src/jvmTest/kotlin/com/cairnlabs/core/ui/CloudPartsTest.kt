package com.cairnlabs.core.ui

import com.cairnlabs.core.backup.auto.AutoBackupStateStore
import com.cairnlabs.core.backup.auto.CloudOpen
import com.cairnlabs.core.backup.auto.CloudState
import com.cairnlabs.core.backup.auto.DeviceSync
import com.cairnlabs.core.backup.auto.DownloadQueue
import com.cairnlabs.core.backup.auto.DriveDestinationState
import com.cairnlabs.core.backup.auto.FolderHolds
import com.cairnlabs.core.backup.auto.PhoneConditions
import com.cairnlabs.core.backup.set.ArrivingFiles
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultSyncOutcome
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.engine.v2.TestDrive
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** docs/PLAN_CLOUD_3.md, 3.12: the item on the screen and several, over the real [CloudOpen]. The switch is on here only. */
class CloudPartsTest {
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private val noBackup = MemoryFileSystem()
    private val bundles = BackupSetStore(noBackup)
    private val states = AutoBackupStateStore(noBackup)
    private val sets = BackupSets(bundles, clock = now, folderNow = { states.read().folder?.treeUri }, driveNow = { states.read().drive?.deleting == false })
    private val drive = TestDrive()

    /** The pieces that were asked for, in order. */
    private val asked = mutableListOf<String>()
    private var net = PhoneConditions(connected = true, unmetered = true, batteryLow = false)
    private val sync = DeviceSync(sets, states, { _, _, _ -> drive }, { SyncDevice("A", SyncDevice.ANDROID, 0, 0) }, now, network = { net })
    private val disk = MemoryFileSystem()
    private val contents = HashMap<ObjectId, ByteArray>()
    private lateinit var v: UnlockedVaultV2
    private lateinit var parts: CloudParts
    private lateinit var a: ItemV2
    private lateinit var b: ItemV2

    /** Its file is on the phone. */
    private lateinit var home: ItemV2

    private val jobs = ArrayDeque<() -> Unit>()
    private val here = mutableListOf<ObjectId>()
    private var queue: DownloadQueue? = null

    /** Everything that waits, and what comes of it, with the screen hearing of each step. */
    private fun run() { while (jobs.isNotEmpty()) jobs.removeFirst()() }

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        v = TestVaultsV2.create(disk)
        v.syncClock = now
        sets.afterUnlock(v)
        repeat(3) { n ->
            val bytes = TestVaultsV2.content(2_000, n + 1)
            val new = NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", 1, ms, width = 4000, height = 3000, originalName = "$n.jpg")
            v.addItem(new, TestVaultsV2.source(bytes), TestVaultsV2.content(300)).also { contents[it.id] = bytes }
        }
        states.update { it.copy(drive = DriveDestinationState(ACCOUNT, qualityAsked = true)) }
        sets.startSet(v)
        assertIs<VaultSyncOutcome.Synced>(sync.run(v))
        ms += 1000
        a = v.manifest.items[0]; b = v.manifest.items[1]; home = v.manifest.items[2]
        assertEquals(setOf(a.id, b.id), sync.takeOffPhone(v, listOf(a.id, b.id)).freed)
        drive.before = { _, name -> if (SyncNames.PIECE.matches(name)) asked += name }
        val worker: (() -> Unit) -> Unit = { jobs.addLast(it) }
        val main: (() -> Unit) -> Unit = { it(); if (::parts.isInitialized) parts.changed() }
        val open = assertNotNull(CloudOpen.of(v, sync, FolderHolds(sets, states) { _, _ -> null }, states, worker, main, on = true))
        parts = CloudParts(v, open, { queue }, worker, main)
        parts.onHere = { here += it.id }
        parts.listed = { id -> v.manifest.backupOnly.any { h -> h.items.any { it.id == id } } }
    }

    private fun tmp() = disk.list("vault/tmp")
    private fun assertShows(item: ItemV2) {
        assertIs<CloudState.Shown>(parts.state)
        assertEquals(item.id, parts.state?.item?.id)
        assertContentEquals(contents.getValue(item.id), TestVaultsV2.readAll(v, item))
    }

    private fun offline() { net = PhoneConditions(connected = false, unmetered = false, batteryLow = false) }
    private fun online() { net = PhoneConditions(connected = true, unmetered = true, batteryLow = false) }

    // ---- The item on the screen ------------------------------------------------------------------------

    @Test
    fun onlyTheItemOnTheScreenIsFetchedAndItIsShownByItself() {
        assertTrue(parts.waits(a.id) && parts.mark(a.id), "the lists say it before anyone looked")
        parts.show(a)
        parts.show(b) // swiped on
        run()
        assertEquals(setOf(SyncNames.blob(b.id)), asked.toSet(), "nothing of the one that was passed, nor of a neighbour")
        assertShows(b)
        assertEquals(listOf(b.id), here)
        assertFalse(parts.waits(b.id))
        assertTrue(parts.waits(a.id) && parts.mark(b.id))
        assertNull(parts.bar, "once it is open there is no bar")
        // The same page again asks for nothing.
        asked.clear()
        parts.show(b)
        parts.show(b.copy(favourite = true))
        run()
        assertTrue(asked.isEmpty())
        assertEquals(1, tmp().size)

        parts.show(null)
        run()
        assertEquals(emptyList(), tmp(), "leaving it removes the copy")
        assertNull(parts.state)
        assertTrue(parts.listed(b.id), "and it is still only in the backup")
        v.lock()
    }

    @Test
    fun whatIsOnThePhoneIsAsItAlwaysWas() {
        parts.show(home)
        assertFalse(parts.waits(home.id) || parts.mark(home.id), "not even for a moment")
        run()
        assertFalse(parts.waits(home.id) || parts.mark(home.id))
        assertNull(parts.state)
        assertNull(parts.bar)
        var edits = 0
        parts.edit(home) { edits++ }
        assertEquals(1, edits)
        parts.keep()
        run()
        assertTrue(asked.isEmpty())
        v.lock()
    }

    @Test
    fun cancelLeavesThePreviewAndOpenGoesOn() {
        parts.show(a)
        jobs.removeFirst()() // the look
        var stoppedAt: CloudBar? = null
        drive.before = { _, name -> if (stoppedAt == null && SyncNames.PIECE.matches(name)) { stoppedAt = parts.bar; parts.act(CloudAction.CANCEL) } }
        run()
        assertEquals(CloudAction.CANCEL, stoppedAt?.action)
        assertEquals("Small preview" to CloudAction.OPEN, parts.bar?.let { it.title to it.action })
        assertTrue(parts.waits(a.id))
        assertEquals(emptyList(), tmp())
        parts.act(CloudAction.OPEN)
        run()
        assertShows(a)
        v.lock()
    }

    @Test
    fun downloadToThisPhoneKeepsIt() {
        parts.show(a)
        parts.keep()
        run()
        parts.keep() // it was asked for before anyone had looked: now it counts
        run()
        assertIs<CloudState.Kept>(parts.state)
        assertEquals("Downloaded to this phone", parts.bar?.title)
        assertFalse(parts.mark(a.id) || parts.waits(a.id))
        assertTrue(v.hasContainer(a.id))
        parts.show(null)
        run()
        parts.show(a)
        run()
        assertNull(parts.bar, "from now on it is as any other")
        v.lock()
    }

    // ---- Edit -------------------------------------------------------------------------------------------

    @Test
    fun anEditStartsOnceTheFileIsKeptHere() {
        var edits = 0
        parts.show(a)
        run()
        assertShows(a)
        parts.edit(a) { assertTrue(v.hasContainer(a.id)); edits++ }
        assertEquals(0, edits, "a copy to look at is not enough")
        run()
        assertEquals(1, edits)
        parts.changed()
        assertEquals(1, edits)
        parts.edit(a) { edits++ }
        assertEquals(2, edits, "at once now")
        // Before anyone looked at the page.
        parts.show(b)
        parts.edit(b) { edits++ }
        run()
        assertEquals(3, edits)
        assertTrue(v.hasContainer(b.id))
        v.lock()
    }

    @Test
    fun anEditIsDroppedWithThePageTheFetchAndTheLock() {
        var edits = 0
        val edit = { edits++; Unit }
        parts.show(a); run()
        parts.edit(a, edit)
        parts.show(b)
        run()
        assertEquals(0, edits, "another page")
        assertTrue(v.hasContainer(a.id), "but it was asked to stay, and does")

        offline()
        parts.show(null); parts.show(b)
        parts.edit(b, edit)
        run()
        assertEquals("No internet", parts.bar?.title)
        online()
        parts.act(CloudAction.TRY_AGAIN)
        run()
        assertEquals(0, edits, "it is a new tap now")

        assertEquals(setOf(home.id), sync.takeOffPhone(v, listOf(home.id)).freed)
        parts.show(home); run()
        assertShows(home)
        parts.edit(home, edit)
        v.lock()
        parts.close()
        run()
        assertEquals(0, edits)
    }

    // ---- The buttons that lead elsewhere ------------------------------------------------------------------

    @Test
    fun onceTheOwnerDidWhatTheBarAsksForItOpensByItself() {
        net = PhoneConditions(connected = true, unmetered = false, batteryLow = false)
        var said = 0
        parts.actions = CloudActions(useMobileData = { said++; states.update { it.copy(driveOnMobileData = true) } })
        parts.show(a)
        run()
        assertEquals(CloudAction.USE_MOBILE_DATA, parts.bar?.action)
        assertTrue(asked.isEmpty())
        parts.backupChanged()
        run()
        assertTrue(asked.isEmpty(), "nobody tapped")
        parts.act(CloudAction.USE_MOBILE_DATA)
        assertEquals(1, said)
        parts.backupChanged()
        run()
        assertShows(a)
        v.lock()
    }

    @Test
    fun theOtherButtonsGoWhereTheyShould() {
        val went = mutableListOf<String>()
        parts.actions = CloudActions({ went += "data" }, { went += "sign" }, { went += "on" }, { went += "folder" }, { went += "storage" }, { went += "delete ${it.originalName}" })
        for (action in listOf(CloudAction.SIGN_IN, CloudAction.TURN_ON, CloudAction.CHOOSE_FOLDER, CloudAction.SEE_STORAGE, CloudAction.DELETE)) parts.act(action)
        assertTrue(went.isEmpty(), "no page is up")
        parts.show(a)
        for (action in listOf(CloudAction.SIGN_IN, CloudAction.TURN_ON, CloudAction.CHOOSE_FOLDER, CloudAction.SEE_STORAGE, CloudAction.DELETE)) parts.act(action)
        assertEquals(listOf("sign", "on", "folder", "storage", "delete 0.jpg"), went)
        parts.show(null)
        parts.close()
        run()
        v.lock()
    }

    // ---- Several ---------------------------------------------------------------------------------------------

    private val used = mutableListOf<List<ObjectId>>()
    private var done: (() -> Unit)? = null
    private val take: (List<ItemV2>, () -> Unit) -> Unit = { ready, over ->
        used += ready.map { it.id }
        ready.forEach { assertContentEquals(contents.getValue(it.id), TestVaultsV2.readAll(v, it)) }
        done = over
    }

    @Test
    fun aShareGetsWhatItNeedsAndLetsItGo() {
        parts.use(listOf(home), take)
        run()
        assertEquals(listOf(listOf(home.id)), used)
        assertTrue(asked.isEmpty(), "all of it was here")
        used.clear()

        val counted = mutableListOf<String?>()
        drive.before = { _, _ -> counted += parts.getting }
        parts.use(listOf(a, home, b), take)
        assertTrue(used.isEmpty())
        run()
        assertEquals(listOf(listOf(a.id, home.id, b.id)), used)
        assertTrue("Getting 1 of 2" in counted && "Getting 2 of 2" in counted, "$counted")
        assertNull(parts.getting)
        assertNull(parts.said)
        assertEquals(2, tmp().size)
        done!!(); done!!()
        run()
        assertEquals(emptyList(), tmp())
        assertTrue(parts.listed(a.id))
        v.lock()
    }

    @Test
    fun whatCannotBeHadIsSaidAndTheRestIsShared() {
        val file = drive.files.getValue(SyncNames.blob(b.id))
        file[file.size / 2] = (file[file.size / 2] + 1).toByte()
        parts.use(listOf(a, b), take)
        run()
        assertEquals(listOf(listOf(a.id)), used)
        assertEquals("1 ready. 1 couldn't be opened.", parts.said)
        parts.dismissSaid()
        done!!()
        used.clear()
        parts.use(listOf(b), take)
        run()
        assertTrue(used.isEmpty())
        assertEquals("This copy can't be opened.", parts.said)
        assertEquals(emptyList(), tmp())

        val bytes = 2 * ContainerV2.containerSize(ItemKind.BLOB, a.plaintextSize)
        disk.usable = bytes
        asked.clear()
        parts.use(listOf(a, b), take)
        run()
        assertTrue(used.isEmpty() && asked.isEmpty())
        assertTrue(parts.said!!.startsWith("Not enough space for all of them. Needs "), parts.said)
        assertNull(parts.several)
        v.lock()
    }

    @Test
    fun stopAndALockEndAShareThatIsOnItsWay() {
        drive.before = { _, _ -> parts.stop() }
        parts.use(listOf(a, b), take)
        run()
        assertTrue(used.isEmpty())
        assertNull(parts.several)
        assertEquals(emptyList(), tmp())

        drive.before = { _, _ -> if (!v.isLocked) { v.lock(); parts.close() } }
        parts.use(listOf(a, b), take)
        run()
        assertTrue(used.isEmpty())
        assertNull(parts.said)
        assertEquals(emptyList(), tmp())
        // Nothing begins after it.
        drive.before = { _, name -> asked += name }
        parts.show(a)
        parts.use(listOf(a), take)
        parts.download(listOf(a))
        run()
        assertTrue(asked.isEmpty() && used.isEmpty())
        assertNull(parts.said)
    }

    @Test
    fun aLockEndsWhatIsBeingOpened() {
        parts.show(a)
        drive.before = { _, _ -> if (!v.isLocked) { v.lock(); parts.close() } }
        run()
        assertNull(parts.state)
        assertNull(parts.bar)
        assertNull(parts.page)
        assertTrue(here.isEmpty())
        assertEquals(emptyList(), tmp())
    }

    @Test
    fun downloadingTheChosenIsSaid() {
        parts.download(listOf(a))
        assertEquals("Couldn't download. Try again.", parts.said, "the lists are still being merged")
        queue = assertNotNull(DownloadQueue.of(v, sync, bundles, ArrivingFiles(disk), states, { it() }, { it(); parts.changed() }, on = true))
        parts.download(listOf(a, home))
        assertEquals("1 item is downloading.", parts.said)
        parts.dismissSaid()
        parts.changed()
        assertNull(parts.said, "once")
        assertTrue(v.hasContainer(a.id))
        v.lock()
    }

    private companion object {
        const val ACCOUNT = "a@example.com"
    }
}
