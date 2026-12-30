package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.ArrivingFiles
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.OpenedFiles
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.engine.VaultEraser
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.PhotoJpegMaker
import com.cairnlabs.core.engine.v2.TestDrive
import com.cairnlabs.core.engine.v2.TestFolder
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.VaultSyncOutcome
import com.cairnlabs.core.engine.v2.awayItems
import com.cairnlabs.core.engine.v2.listedItems
import com.cairnlabs.core.engine.v2.opensWhole
import com.cairnlabs.core.engine.v2.setDuressSecret
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.session.Housekeeping
import com.cairnlabs.core.storage.StorageModel
import com.cairnlabs.core.sync.SyncNames
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val ACCOUNT = "a@example.com"
private const val GB = 1024L * 1024 * 1024
private const val OPENED = "vault/opened"

/** docs/HANDOFF_STEP_6.md, "The cache": photos and videos that are only in the backup and were opened stay on the phone, sealed. The switch is on here only. */
class OpenedFilesTest {

    /** A phone whose free space is what its files leave. */
    private class Phone(val under: MemoryFileSystem = MemoryFileSystem()) : VaultFileSystem by under {
        /** Null: more than enough. */
        var capacity: Long? = null
        val taken: Long get() = under.allFiles().sumOf { under.size(it) }
        override fun usableSpace(): Long = capacity?.let { it - taken } ?: Long.MAX_VALUE
        val overwritten = mutableListOf<String>()
        override fun overwriteDurably(path: String, position: Long, bytes: ByteArray) {
            overwritten += path
            under.overwriteDurably(path, position, bytes)
        }
        var onDelete: (path: String) -> Unit = {}
        override fun delete(path: String) {
            onDelete(path)
            under.delete(path)
        }
        override fun deleteRecursively(path: String) {
            onDelete(path)
            under.deleteRecursively(path)
        }
        var onRename: (to: String) -> Unit = {}
        override fun rename(from: String, to: String) {
            onRename(to)
            under.rename(from, to)
        }
        var onRead: (path: String) -> Unit = {}
        override fun openRead(path: String): FileSource {
            val source = under.openRead(path)
            return object : FileSource by source {
                override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
                    onRead(path)
                    source.readFully(position, into, offset, length)
                }
            }
        }
    }

    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private val noBackup = MemoryFileSystem()
    private val states = AutoBackupStateStore(noBackup)
    private val phone = Phone()
    private val drive = TestDrive()
    private val folders = HashMap<String, TestFolder>()
    private val calls = mutableListOf<String>()
    private var net = PhoneConditions(connected = true, unmetered = true, batteryLow = false)
    private val sets = BackupSets(
        BackupSetStore(noBackup), clock = now, folderNow = { states.read().folder?.treeUri }, driveNow = { states.read().drive?.deleting == false }, arriving = ArrivingFiles(phone),
    )
    private val holds = FolderHolds(sets, states) { _, id -> folders.getOrPut(ObjectId.of(id).toHex()) { TestFolder() } }
    private val copyBytes = TestVaultsV2.content(700, seed = 8)
    private var copies: PhotoJpegMaker? = null
    private val sync by lazy { DeviceSync(sets, states, { _, _, _ -> drive }, { SyncDevice("A", SyncDevice.ANDROID, 0, 0) }, now, copies, network = { net }) }
    private val contents = HashMap<ObjectId, ByteArray>()
    private var seeds = 1

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        drive.before = { call, _ -> calls += call }
        // As App.kt does.
        AutoBackupStateStore.placeGone = { OpenedFiles(phone).setAside() }
        OpenedFiles.askedFor = { BackupSetStore(noBackup).readWanted()?.names.orEmpty().toHashSet() }
        OpenedFiles.appIsOnScreen = false
    }

    @AfterTest
    fun tearDown() {
        AutoBackupStateStore.placeGone = { {} }
        OpenedFiles.appIsOnScreen = false
        OpenedFiles.vaultIsOpen = { false }
        OpenedFiles.askedFor = { emptySet() }
    }

    private fun UnlockedVaultV2.add(size: Int, kind: Long): ItemV2 {
        val bytes = Random(seeds++).nextBytes(size)
        val video = kind == ItemV2.MEDIA_VIDEO
        return addItem(
            NewItemV2(kind, if (video) "video/mp4" else "image/jpeg", 1, ms, width = 4000, height = 3000, durationMs = if (video) 60_000 else 0, originalName = "a"),
            TestVaultsV2.source(bytes), TestVaultsV2.content(300),
        ).also { contents[it.id] = bytes }
    }

    /** A vault with [count] photos, a video of 300,000 bytes behind them if [video], all on Drive, and [away] of them only there. */
    private fun vault(count: Int = 3, away: Int = count, video: Boolean = false, quality: PhotoQuality = PhotoQuality.ORIGINAL): UnlockedVaultV2 = TestVaultsV2.create(phone).also { v ->
        v.syncClock = now
        sets.afterUnlock(v)
        repeat(count) { v.add(2_000, ItemV2.MEDIA_PHOTO) }
        if (video) v.add(300_000, ItemV2.MEDIA_VIDEO)
        states.update { it.copy(drive = DriveDestinationState(ACCOUNT, qualityAsked = true, qualityToApply = if (quality == PhotoQuality.ORIGINAL) 0 else quality.level)) }
        sets.startSet(v)
        assertIs<VaultSyncOutcome.Synced>(sync.run(v))
        ms += 1000
        val ids = v.manifest.items.filter { it.mediaType == ItemV2.MEDIA_VIDEO }.map { it.id } + v.manifest.items.filter { it.mediaType == ItemV2.MEDIA_PHOTO }.take(away).map { it.id }
        assertEquals(ids.toSet(), sync.takeOffPhone(v, ids).freed)
        calls.clear()
    }

    private fun cloud(v: UnlockedVaultV2, cache: OpenedFiles = OpenedFiles(phone)): CloudOpen =
        assertNotNull(CloudOpen.of(v, sync, holds, states, worker = { it() }, main = { it() }, on = true, cache = cache))

    private val UnlockedVaultV2.photos get() = manifest.items.filter { it.mediaType == ItemV2.MEDIA_PHOTO }
    private val UnlockedVaultV2.theVideo get() = manifest.items.single { it.mediaType == ItemV2.MEDIA_VIDEO }
    private fun sealed(item: ItemV2) = ContainerV2.containerSize(ItemKind.BLOB, item.plaintextSize)

    /** The names in the backup of what is in the cache, the oldest first. */
    private fun kept(on: VaultFileSystem = phone) = on.list(OPENED).sorted().map { it.substringAfter('-') }
    private fun names(vararg items: ItemV2) = items.map { SyncNames.blob(it.id) }
    private fun tmp() = phone.list("vault/tmp")
    private fun fileOf(item: ItemV2) = "$OPENED/" + phone.list(OPENED).single { it.endsWith(SyncNames.blob(item.id)) }

    private fun offline() { net = PhoneConditions(connected = false, unmetered = false, batteryLow = false) }
    private fun online() { net = PhoneConditions(connected = true, unmetered = true, batteryLow = false) }

    /** Opens [item], sees that it is right, and closes it. */
    private fun CloudOpen.look(v: UnlockedVaultV2, item: ItemV2) {
        if (item.mediaType == ItemV2.MEDIA_VIDEO) openToPlay(item) else open(item)
        assertIs<CloudState.Shown>(state)
        assertContentEquals(contents.getValue(item.id), TestVaultsV2.readAll(v, item))
        close()
    }

    private fun assertStillAway(v: UnlockedVaultV2, item: ItemV2) = assertTrue(item.id in v.manifest.listedItems() && item.id in v.awayItems() && !v.hasContainer(item.id))

    private fun reopen(): UnlockedVaultV2 = TestVaultsV2.open(phone).also {
        it.syncClock = now
        sets.afterUnlock(it)
    }

    // ---- Looking again -------------------------------------------------------------------------------------------------

    @Test
    fun whatWasOpenedOpensAgainWithoutInternet() {
        val v = vault(video = true)
        val (a, _, _) = v.photos
        val film = v.theVideo
        val index = v.manifest
        val c = cloud(v)
        c.look(v, a)
        c.look(v, film)
        assertEquals(names(a, film), kept())
        assertEquals(emptyList(), tmp())
        offline()
        calls.clear()
        c.look(v, a)
        c.look(v, film)
        assertEquals(emptyList(), calls, "nothing is asked of Drive")
        assertEquals(names(a, film), kept(), "and they stay")
        for (item in listOf(a, film)) assertStillAway(v, item)
        assertEquals(index, v.manifest, "the list knows nothing of it")
        c.open(v.photos[1])
        assertEquals(CloudState.Stopped(CloudItem.of(v.photos[1]), CloudReason.NoInternet), c.state, "one that was never opened")
        v.lock()
    }

    /** Owner: "keep only encrypted pieces in it, never an opened video". */
    @Test
    fun onlyTheBackupsOwnSealedBytesAreKept() {
        val v = vault(video = true)
        val c = cloud(v)
        for (item in v.manifest.items) c.look(v, item)
        val files = phone.list(OPENED)
        assertEquals(4, files.size)
        for (file in files) {
            assertTrue(file.matches(Regex("[0-9]{10}-[0-9a-f]{32}\\.blob")), file)
            assertContentEquals(drive.files.getValue(file.substringAfter('-')), phone.readBytes("$OPENED/$file"))
            assertEquals(946_684_800_000L, phone.under.modifiedTime("$OPENED/$file"), "it does not say when")
        }
        // Nothing of what was looked at is anywhere on the phone, while open and after.
        for (item in v.manifest.items) {
            c.open(item)
            val some = String(contents.getValue(item.id).copyOf(48), Charsets.ISO_8859_1)
            for (path in phone.under.allFiles()) assertFalse(some in String(phone.readBytes(path), Charsets.ISO_8859_1), path)
            c.close()
        }
        v.lock()
    }

    @Test
    fun aLockKeepsTheFileAndTakesTheKeys() {
        var v = vault(video = true)
        var c = cloud(v)
        c.openToPlay(v.theVideo)
        assertIs<CloudState.Shown>(c.state)
        assertEquals(1, tmp().size)
        v.lock()
        sets.locked(v)
        assertEquals(emptyList(), tmp())
        assertEquals(names(v.theVideo), kept())
        assertFailsWith<Exception> { v.openItem(v.theVideo.id) }
        VaultStoreV2(phone).launchSweep()
        assertEquals(1, kept().size, "a new start leaves it")
        v = reopen()
        c = cloud(v)
        offline()
        c.look(v, v.theVideo)
        v.lock()
    }

    @Test
    fun whatIsSharedOrSavedOutIsNotKeptAndWhatWasKeptStays() {
        val v = vault()
        val (a, b, d) = v.photos
        val c = cloud(v)
        c.look(v, a)
        c.openAll(listOf(a, b, d))
        assertEquals(CloudSeveral.Ready(3, emptyList()), c.several)
        for (item in listOf(a, b, d)) assertContentEquals(contents.getValue(item.id), TestVaultsV2.readAll(v, item))
        c.closeAll()
        assertEquals(names(a), kept())
        assertEquals(emptyList(), tmp())
        v.lock()
    }

    @Test
    fun aPhotosSmallerCopyIsKeptAsThat() {
        copies = PhotoJpegMaker { _, _, _, _, _ -> EditedPhoto(copyBytes.copyOf(), null, 2048, 1536) }
        val v = vault(quality = PhotoQuality.SAVER)
        val a = v.photos[0]
        val c = cloud(v)
        c.open(a)
        c.close()
        offline()
        c.open(a)
        assertEquals(CloudState.Shown(CloudItem.of(a), smallerCopy = true), c.state)
        assertContentEquals(copyBytes, TestVaultsV2.readAll(v, a))
        c.close()
        assertEquals(1, kept().size)
        v.deleteForGood(a.id)
        assertEquals(emptyList(), kept())
        v.lock()
    }

    // ---- How much ---------------------------------------------------------------------------------------------------------

    @Test
    fun itIsOneGigabyte() {
        assertEquals(GB, OpenedFiles.MOST_BYTES)
        assertEquals(2 * GB, OpenedFiles.LEAVES_FREE)
    }

    @Test
    fun theOneOpenedLongestAgoGoesFirst() {
        val v = vault(4)
        val (a, b, d, e) = v.photos
        val c = cloud(v, OpenedFiles(phone, most = 3 * sealed(a)))
        for (item in listOf(a, b, d)) c.look(v, item)
        assertEquals(names(a, b, d), kept())
        c.look(v, a)
        assertEquals(names(b, d, a), kept(), "looked at again")
        c.look(v, e)
        assertEquals(names(d, a, e), kept())
        // At a lock too, with the room made while it was open.
        c.open(b)
        v.lock()
        assertEquals(names(a, e, b), kept())
        assertEquals(4, drive.files.keys.count { it in names(a, b, d, e) }, "the backup has all of them")
    }

    @Test
    fun oneThatIsLargerThanTheCacheIsShownAndNotKept() {
        val v = vault(video = true)
        val a = v.photos[0]
        val c = cloud(v, OpenedFiles(phone, most = sealed(v.theVideo) - 1))
        c.look(v, a)
        c.look(v, v.theVideo)
        assertEquals(names(a), kept(), "nothing went for it")
        assertEquals(emptyList(), tmp())
        c.openToPlay(v.theVideo)
        v.lock()
        assertEquals(names(a), kept())
        assertEquals(emptyList(), tmp())
    }

    /** A lock does not count sizes; the next opening does. */
    @Test
    fun severalAtALockAreCutToSizeAtTheNextOpening() {
        val v = vault(3)
        val (a, b, d) = v.photos
        val small = OpenedFiles(phone, most = 2 * sealed(a))
        val first = cloud(v, small)
        val second = assertNotNull(CloudOpen.of(v, sync, holds, states, { it() }, { it() }, on = true, cache = small))
        val third = assertNotNull(CloudOpen.of(v, sync, holds, states, { it() }, { it() }, on = true, cache = small))
        first.open(a)
        second.open(b)
        third.open(d)
        v.lock()
        assertEquals(3, kept().size)
        sets.locked(v)
        val again = reopen()
        cloud(again, small)
        assertEquals(2, kept().size)
        again.lock()
        assertEquals(emptyList(), tmp())
    }

    // ---- Owner: "Free it by itself when the phone is short of space" --------------------------------------------------------------

    /** The phone has [bytes] less than the cache leaves free. */
    private fun shortBy(bytes: Long) { phone.capacity = phone.taken + OpenedFiles.LEAVES_FREE - bytes }

    @Test
    fun aPhoneThatIsShortOfSpaceGetsItBackByItself() {
        val v = vault(4)
        val (a, b, d, e) = v.photos
        val c = cloud(v)
        val size = sealed(a)
        fun fill() {
            phone.capacity = null
            for (item in listOf(a, b, d, e)) c.look(v, item)
            assertEquals(names(a, b, d, e), kept())
        }
        val moments = mapOf<String, () -> Unit>(
            "a backup job, with no key" to { OpenedFiles(phone).trimOffScreen() },
            "an opening" to { cloud(v) },
            "a change of the vault" to { v.setFavourite(e.id, !v.manifest.items.single { it.id == e.id }.favourite) },
        )
        for ((what, moment) in moments) {
            fill()
            moment()
            assertEquals(4, kept().size, "$what: enough space")
            shortBy(size + 1)
            moment()
            assertEquals(names(d, e), kept(), "$what: the oldest go, no more than needed")
            assertTrue(phone.usableSpace() >= OpenedFiles.LEAVES_FREE, what)
            shortBy(GB)
            moment()
            assertEquals(emptyList(), kept(), "$what: all of it, if that is not enough")
        }
        v.lock()
    }

    /** Space that comes back while somebody looks would say that there is something else in this vault. */
    @Test
    fun nothingIsFreedWhereADecoyCouldSeeIt() {
        val v = vault()
        TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
        val c = cloud(v)
        for (item in v.photos) c.look(v, item)
        v.lock()
        sets.locked(v)
        phone.capacity = phone.taken + OpenedFiles.LEAVES_FREE + 1_000
        OpenedFiles.appIsOnScreen = true
        fun free() = TestVaultsV2.open(phone, TestVaultsV2.otherPin).use { decoy -> assertNotNull(StorageModel(decoy, phone, { it() }, { it() }, now = now).also { it.load() }.report).free }
        val before = free()
        // It fills the phone, and looks again after each thing that the app does by itself.
        TestVaultsV2.open(phone, TestVaultsV2.otherPin).use { decoy ->
            sets.afterUnlock(decoy)
            CloudOpen.useCache(decoy, sync, states, OpenedFiles(phone), on = true)
            assertNull(decoy.viewCopies.cache)
            decoy.addItem(TestVaultsV2.photo(), TestVaultsV2.source(ByteArray(200_000)), null)
            sets.locked(decoy)
        }
        val filled = free()
        assertTrue(filled < before && filled < OpenedFiles.LEAVES_FREE)
        val housekeeping = Housekeeping(phone, noBackup)
        housekeeping.onLock()
        assertEquals(filled, free(), "a lock")
        VaultStoreV2(phone).launchSweep()
        housekeeping.atLaunch()
        assertEquals(filled, free(), "a start")
        OpenedFiles(phone).trimOffScreen()
        assertEquals(filled, free(), "a backup job while the app is on the screen")
        assertEquals(3, kept().size)
        // Off the screen, and it stops when the app comes back.
        OpenedFiles.appIsOnScreen = false
        phone.capacity = phone.taken + 1
        phone.onDelete = { if (it.startsWith(OPENED)) OpenedFiles.appIsOnScreen = true }
        OpenedFiles(phone).trimOffScreen()
        assertEquals(2, kept().size)
        phone.onDelete = {}
    }

    @Test
    fun withLittleSpaceNothingIsAdded() {
        val v = vault()
        val (a, b, _) = v.photos
        val c = cloud(v)
        c.look(v, a)
        // The new file itself counts: it is on the phone while it is looked at.
        phone.capacity = phone.taken + OpenedFiles.LEAVES_FREE + sealed(b) - 1
        c.look(v, b)
        assertEquals(names(a), kept())
        assertEquals(emptyList(), tmp())
        c.look(v, a)
        assertEquals(names(a), kept(), "one that was there already stays")
        v.lock()
    }

    @Test
    fun itGivesWayToADownloadThatWouldNotFit() {
        val v = vault()
        val (a, b, d) = v.photos
        val c = cloud(v)
        c.look(v, a)
        c.look(v, b)
        phone.capacity = phone.taken + GB + sealed(d) - 1
        c.look(v, d)
        assertEquals(names(b), kept(), "the oldest went for it")
        // Where that would not help, nothing goes.
        phone.capacity = phone.taken + 1
        c.open(d)
        assertIs<CloudReason.NoSpace>(assertIs<CloudState.Stopped>(c.state).why)
        assertEquals(names(b), kept())
        v.lock()
    }

    /** What is in the cache already needs no room, and is not thrown out to make some. */
    @Test
    fun aShareKeepsWhatTheCacheHasOfIt() {
        val v = vault()
        val (a, b, d) = v.photos
        val c = cloud(v)
        c.look(v, a)
        c.look(v, b)
        c.look(v, d)
        assertEquals(names(a, b, d), kept())
        OpenedFiles(phone).drop(names(d).single())
        calls.clear()
        // Room for the one that has to be fetched, and not for three.
        phone.capacity = phone.taken + GB + sealed(d)
        c.openAll(listOf(a, b, d))
        assertEquals(CloudSeveral.Ready(3, emptyList()), c.several)
        assertEquals(1, calls.count { it == "readRange" })
        c.closeAll()
        assertEquals(names(a, b).toSet(), kept().toSet())
        // Nothing to fetch: no room is asked for.
        phone.capacity = phone.taken + 1
        c.openAll(listOf(a, b))
        assertEquals(CloudSeveral.Ready(2, emptyList()), c.several)
        c.closeAll()
        // One byte short, with the third of no use to the share: that one goes.
        phone.capacity = null
        c.look(v, d)
        phone.capacity = phone.taken + GB
        val e = v.photos[0]
        OpenedFiles(phone).drop(names(e).single())
        phone.capacity = phone.taken + GB + sealed(e) - 1
        c.openAll(listOf(e, b))
        assertEquals(CloudSeveral.Ready(2, emptyList()), c.several)
        c.closeAll()
        assertEquals(names(b), kept())
        v.lock()
    }

    /** "Download to this phone" for one that was opened before: its file is taken from the cache. */
    @Test
    fun theDownloadQueueTakesWhatTheCacheHas() {
        val v = vault()
        val (a, b, _) = v.photos
        cloud(v).look(v, a)
        cloud(v).look(v, b)
        calls.clear()
        offline()
        val q = assertNotNull(DownloadQueue.of(v, sync, BackupSetStore(noBackup), ArrivingFiles(phone), states, { it() }, { it() }, on = true))
        q.these(listOf(a))
        assertTrue(v.hasContainer(a.id))
        assertContentEquals(contents.getValue(a.id), TestVaultsV2.readAll(v, a))
        assertTrue(a.id !in v.manifest.listedItems())
        assertEquals(emptyList(), calls)
        assertEquals(names(b), kept(), "not twice, and the other one stays")
        assertEquals(emptyList(), tmp())
        v.lock()
    }

    /**
     * Owner, 2026-12-28: "never throw out the file I asked for." One that is wanted and not in the vault yet stays, whoever needs room: a change or an opening on a full phone, one that is opened, a full
     * cache, a backup job. What nobody asked for goes in its place.
     */
    @Test
    fun whatWasAskedForStaysUntilItIsInTheVault() {
        val v = vault(5)
        val c = cloud(v)
        val a = v.photos[0]
        val b = v.photos[1]
        for (item in v.photos.take(4)) c.look(v, item)
        val setId = v.manifest.backupOnly.single().setId
        // Asked for, and the app was stopped before the queue came to it.
        assertTrue(BackupSetStore(noBackup).changeWanted(setId, ACCOUNT) { names(a, b) })
        phone.capacity = phone.taken
        v.setLastBackupAt(5)
        assertEquals(names(a, b), kept(), "a change")
        CloudOpen.useCache(v, sync, states, OpenedFiles(phone), on = true)
        assertEquals(names(a, b), kept(), "an opening")
        phone.capacity = phone.taken + GB
        c.open(v.photos[4])
        assertIs<CloudReason.NoSpace>(assertIs<CloudState.Stopped>(c.state).why)
        assertEquals(names(a, b), kept(), "one that is opened")
        assertFalse(OpenedFiles(phone, most = sealed(a) * 2).makeRoom(1), "a full cache takes nothing new")
        assertEquals(names(a, b), kept())
        v.lock()
        sets.locked(v)
        phone.capacity = phone.taken
        OpenedFiles(phone).trimOffScreen()
        assertEquals(names(a, b), kept(), "a backup job")
        // The next opening takes them from here, with no internet and no room.
        offline()
        val again = reopen()
        cloud(again)
        val q = assertNotNull(DownloadQueue.of(again, sync, BackupSetStore(noBackup), ArrivingFiles(phone), states, { it() }, { it() }, on = true))
        q.wake()
        assertTrue(again.hasContainer(a.id) && again.hasContainer(b.id))
        assertEquals(emptyList(), kept())
        // And only then, nothing holds them.
        OpenedFiles(phone).clear()
        again.lock()
    }

    /** Several are asked for on a full phone: those that the cache has come, and none of them makes room for the others. */
    @Test
    fun askedForTogetherNoneMakesRoomForTheOthers() {
        val v = vault(4)
        val c = cloud(v)
        val (a, b) = v.photos
        val d = v.photos[2]
        c.look(v, a)
        c.look(v, b)
        c.look(v, v.photos[3])
        phone.under.total = 1_000
        val q = assertNotNull(DownloadQueue.of(v, sync, BackupSetStore(noBackup), ArrivingFiles(phone), states, { it() }, { it() }, on = true))
        // One more file does not fit unless one goes, and only the one that nobody asked for may.
        phone.capacity = phone.taken + 100 + sealed(d) - 1
        q.these(listOf(a, b, d))
        assertTrue(v.hasContainer(a.id) && v.hasContainer(b.id) && v.hasContainer(d.id), "${q.state} ${kept()}")
        assertEquals(emptyList(), kept(), "the fourth made the room")
        // Now there is none to be had: the answer says so, and nothing went for it.
        v.lock()
    }

    /** Before Drive is turned off the owner is told whether what is only there fits on the phone: the cache would give way. */
    @Test
    fun whetherItFitsCountsTheCacheAsRoom() {
        val v = vault()
        val c = cloud(v)
        c.look(v, v.photos[0])
        phone.under.total = 1_000
        val needed = v.photos.sumOf(::sealed) + 100
        val platform = object : AutoBackupPlatform {
            override fun pickFolder(onResult: (PickedFolder?) -> Unit) = onResult(null)
            override fun probe(folder: PickedFolder) = true
            override fun release(treeUri: String) = Unit
            override fun authorizeDrive(account: String?, onFailed: () -> Unit, onResult: (String?) -> Unit) = onResult(ACCOUNT)
            override fun revokeDrive(account: String) = Unit
            override fun schedule(state: AutoBackupState) = Unit
            override fun runNow(kind: DestinationKind) = Unit
            override fun cancel(kind: DestinationKind) = Unit
            override fun cancelAll() = Unit
            override fun askNotifications() = Unit
            override fun now() = ms
        }
        fun fits(free: Long): Boolean {
            phone.capacity = phone.taken + free
            val m = AutoBackupModel(v, sets, states, platform, { it() }, { it() }, cloudItems = true).also { it.refresh() }
            m.turnDriveOff(deleteFromDrive = false)
            return assertNotNull(m.cloudQuestion).fits.also { m.leaveQuestion() }
        }
        val size = sealed(v.photos[0])
        assertTrue(fits(needed - size))
        assertFalse(fits(needed - size - 1))
        assertEquals(1, kept().size)
        v.lock()
    }

    // ---- Owner: "empty it when backup is turned off or the account changes" ----------------------------------------------------------

    @Test
    fun aBackupThatIsTurnedOffOrGetsAnotherAccountEmptiesIt() {
        val v = vault()
        val (a, b, _) = v.photos
        val c = cloud(v)
        val drives = DriveDestinationState(ACCOUNT, qualityAsked = true)
        val folder = FolderDestinationState("content://tree/1", "Backups")
        val both = states.read().copy(folder = folder, drive = drives)
        val ends = mapOf<String, () -> Unit>(
            "Drive off" to { states.update { it.copy(drive = null) } },
            "being deleted on Drive" to { states.update { it.copy(drive = it.drive!!.copy(deleting = true)) } },
            "another account" to { states.update { it.copy(drive = it.drive!!.copy(account = "b@example.com")) } },
            "nobody signed in after a restore" to { states.update { it.copy(drive = it.drive!!.copy(account = "")) } },
            "written as a whole" to { states.write(AutoBackupState(folder = folder)) },
            "the folder off" to { states.update { it.copy(folder = null) } },
            "another folder" to { states.update { it.copy(folder = folder.copy(treeUri = "content://tree/2")) } },
            "all of it forgotten" to { states.delete() },
            "what is on its way forgotten" to { sets.forgetWanted() },
            "the outbox forgotten" to { sets.forgetOutbox() },
        )
        for ((what, end) in ends) {
            states.write(both)
            c.look(v, a)
            c.open(b)
            assertEquals(names(a), kept(), what)
            end()
            assertFalse(phone.exists(OPENED), "$what: the folder too")
            c.close()
            assertEquals(emptyList(), kept(), "$what: one that was looked at does not come back")
            assertEquals(emptyList(), tmp(), what)
        }
        // What changes nothing about where the backup is leaves it.
        states.write(both)
        c.look(v, a)
        states.update { it.copy(driveOnMobileData = !it.driveOnMobileData) }
        states.update { it.copy(drive = it.drive!!.copy(lastProblem = Problem.SIGNED_OUT, account = ACCOUNT.uppercase())) }
        assertEquals(names(a), kept())
        v.lock()
    }

    /** As App.kt's hook would, had the app not stopped: the next opening looks for itself. */
    @Test
    fun withNoBackupOnAnOpeningEmptiesIt() {
        val v = vault()
        cloud(v).look(v, v.photos[0])
        AutoBackupStateStore.placeGone = { {} }
        states.update { it.copy(drive = null) }
        assertEquals(1, kept().size)
        cloud(v)
        assertEquals(emptyList(), kept())
        v.lock()
    }

    // ---- Owner: "Remove a video's pieces when that video is deleted for good" --------------------------------------------------------

    @Test
    fun deletedForGoodItsFileGoesWithIt() {
        val v = vault(6, video = true)
        val film = v.theVideo
        val all = v.photos
        val c = cloud(v)
        for (item in all) c.look(v, item)
        c.look(v, film)
        v.moveToRecentlyDeleted(listOf(film.id), ms)
        assertTrue(names(film).single() in kept(), "it can still come back")
        phone.overwritten.clear()
        v.deleteForGood(film.id)
        assertFalse(names(film).single() in kept())
        assertTrue(phone.overwritten.any { it.endsWith(names(film).single()) }, "its key goes first")
        v.deleteForGood(listOf(all[0].id, all[1].id))
        assertEquals(names(all[2], all[3], all[4], all[5]), kept())
        // Its days ran out.
        v.moveToRecentlyDeleted(listOf(all[2].id), ms)
        ms += 61L * 24 * 60 * 60 * 1000
        assertEquals(1, v.purgeExpired(ms))
        assertEquals(names(all[3], all[4], all[5]), kept())
        // As a sync takes one out that another phone deleted: a commit of its own.
        v.commitIndex(v.manifest.copy(generation = v.manifest.generation + 1, items = v.manifest.items.filter { it.id != all[3].id }), recordSync = false)
        assertEquals(names(all[4], all[5]), kept())
        // While it is looked at.
        c.open(all[4])
        v.deleteForGood(all[4].id)
        c.close()
        assertEquals(names(all[5]), kept())
        c.open(all[5])
        v.deleteForGood(all[5].id)
        v.lock()
        assertEquals(emptyList(), kept())
        assertEquals(emptyList(), tmp())
    }

    @Test
    fun whatAStopLeftOfADeletedItemGoesAtTheNextOpening() {
        val v = vault()
        val (a, b, _) = v.photos
        val c = cloud(v)
        c.look(v, a)
        c.look(v, b)
        val left = phone.readBytes(fileOf(a))
        v.deleteForGood(a.id)
        phone.writeDurably("$OPENED/0000000009-${names(a).single()}", left)
        // Another one came to this phone for good meanwhile, by the queue: not twice.
        val d = v.photos.last()
        c.look(v, d)
        val twice = phone.readBytes(fileOf(d))
        c.open(d)
        c.keep()
        c.close()
        phone.writeDurably("$OPENED/0000000010-${names(d).single()}", twice)
        cloud(v)
        assertTrue(v.hasContainer(d.id))
        assertEquals(names(b), kept())
        v.lock()
    }

    /** The app tells the vault of the cache at the opening, so a delete finds it though nothing of the backup was looked at since. */
    @Test
    fun deletedBeforeAnythingWasOpenedItGoesToo() {
        var v = vault()
        val (a, b, _) = v.photos
        cloud(v).look(v, a)
        cloud(v).look(v, b)
        v.lock()
        sets.locked(v)
        v = reopen()
        CloudOpen.useCache(v, sync, states, OpenedFiles(phone), on = true)
        assertEquals(names(a, b), kept())
        v.deleteForGood(a.id)
        assertEquals(names(b), kept())
        v.lock()
    }

    // ---- What a lock and the state may wait for ----------------------------------------------------------------------------------

    /** The keys, the pictures and the list with the recovery words are gone before the lock touches a file. */
    @Test
    fun aLockWipesEverythingBeforeItMovesTheFile() {
        val v = vault()
        TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
        val c = cloud(v)
        c.open(v.photos[0])
        val secret = v.manifest.children.single().vmk
        assertFalse(secret.isClosed)
        var moved = 0
        phone.onRename = { to -> if (to.startsWith(OPENED)) { moved++; assertTrue(v.isLocked && secret.isClosed) } }
        v.lock()
        phone.onRename = {}
        assertEquals(1, moved)
        assertEquals(1, kept().size)
    }

    /** Several are open, and the pages are gone: their readers are the last that hold the files. No file moves before each of the players' pieces is wiped. */
    @Test
    fun aLockMovesNoFileBeforeEveryPlayersPieceIsWiped() {
        val v = vault()
        val c = cloud(v)
        for (item in v.photos) c.look(v, item)
        val wiped = HashSet<ObjectId>()
        c.openAll(v.photos)
        assertIs<CloudSeveral.Ready>(c.several)
        for (item in v.photos) v.openItem(item.id).addCloseListener { wiped += item.id }
        c.closeAll()
        val at = ArrayList<Int>()
        phone.onRename = { to -> if (to.startsWith(OPENED)) at += wiped.size }
        phone.onDelete = { if (it.startsWith("vault/tmp/view-")) at += wiped.size }
        v.lock()
        phone.onRename = {}
        phone.onDelete = {}
        assertEquals(listOf(3, 3, 3), at)
        assertEquals(3, kept().size)
    }

    /** Many files being deleted, slowly, on another thread: a lock goes first, one file later at the most. */
    @Test
    fun aLockDoesNotWaitForAClean() {
        val v = vault(1)
        val c = cloud(v)
        val many = 60
        val small = OpenedFiles(phone, most = 0)
        for (round in 1..3) {
            c.open(v.photos[0])
            phone.createDirectories(OPENED)
            repeat(many) { phone.writeDurably("$OPENED/${it.toString().padStart(10, '0')}-${ObjectId.random().toHex()}.blob", ByteArray(1)) }
            var deleted = 0
            val going = java.util.concurrent.CountDownLatch(5)
            phone.onDelete = { path -> if (path.startsWith(OPENED)) { Thread.sleep(20); deleted++; going.countDown() } }
            val since = OpenedFiles(phone).moment()
            val cleaner = kotlin.concurrent.thread { small.makeRoom(0) }
            going.await()
            val copy = assertNotNull(v.viewCopies.of(v.photos[0].id))
            val before = deleted
            // What the lock does with the file, without the end of the vault, so that it can be done again.
            assertTrue(OpenedFiles(phone).keep(copy.path, names(v.photos[0]).single(), since, atLock = true))
            assertTrue(deleted - before <= 3, "it waited for ${deleted - before} of $many")
            cleaner.join()
            phone.onDelete = {}
            c.close()
            OpenedFiles(phone).clear()
        }
        v.lock()
    }

    /** The main thread reads the backup's state, so nobody may hold it while files are deleted. */
    @Test
    fun theStateCanBeReadWhileTheCacheIsEmptied() {
        val v = vault()
        val c = cloud(v)
        for (item in v.photos) c.look(v, item)
        var read = 0
        phone.onDelete = { path ->
            if ("opened-" in path) {
                assertFalse(phone.exists(OPENED), "empty for everybody already")
                val other = kotlin.concurrent.thread { states.read(); read++ }
                other.join(5_000)
                assertFalse(other.isAlive, "the state is held")
            }
        }
        states.update { it.copy(drive = it.drive!!.copy(account = "b@example.com")) }
        phone.onDelete = {}
        assertEquals(4, read, "three files and their folder, one at a time")
        assertEquals(emptyList(), tmp())
        v.lock()
    }

    /** The app stops after the cache was set aside and before its files are gone: nothing finds them any more, and the next start takes them out of `tmp/`. */
    @Test
    fun aStopWhileItIsEmptiedLeavesItToTheNextStart() {
        val v = vault()
        val c = cloud(v)
        c.look(v, v.photos[0])
        OpenedFiles(phone).setAside()
        assertEquals(emptyList(), kept())
        assertEquals(1, tmp().size)
        offline()
        c.open(v.photos[0])
        assertEquals(CloudState.Stopped(CloudItem.of(v.photos[0]), CloudReason.NoInternet), c.state)
        VaultStoreV2(phone).launchSweep()
        assertEquals(emptyList(), tmp())
        v.lock()
    }

    // ---- Clearing it ----------------------------------------------------------------------------------------------------------

    @Test
    fun clearingItTouchesNeitherTheBackupNorWhatWasDownloaded() {
        val v = vault()
        val (a, b, d) = v.photos
        val c = cloud(v)
        c.look(v, a)
        c.look(v, b)
        // "Download to this phone", from the cache: nothing is asked for.
        offline()
        c.open(a)
        c.keep()
        assertEquals(CloudState.Kept(CloudItem.of(a)), c.state)
        c.close()
        assertEquals(names(b), kept())
        online()
        c.open(d)
        val told = mutableListOf<Any>()
        c.cacheUsed { told += it }
        val before = drive.files.mapValues { it.value.copyOf() }
        drive.writes.clear()
        c.clearCache { told += it }
        c.cacheUsed { told += it }
        assertEquals(listOf<Any>(sealed(b), true, 0L), told)
        assertContentEquals(contents.getValue(d.id), TestVaultsV2.readAll(v, d), "the one on the screen can still be seen")
        c.close()
        assertEquals(emptyList(), kept(), "and does not come back to it")
        assertFalse(phone.exists(OPENED))
        assertTrue(v.hasContainer(a.id))
        assertContentEquals(contents.getValue(a.id), TestVaultsV2.readAll(v, a))
        assertEquals(before.keys, drive.files.keys)
        for ((name, bytes) in before) assertContentEquals(bytes, drive.files[name])
        assertEquals(emptyList(), drive.writes)
        v.lock()
    }

    // ---- Damage and stops ----------------------------------------------------------------------------------------------------------

    @Test
    fun aDamagedFileIsNeverShownAndIsFetchedAgain() {
        val v = vault(2, video = true)
        val film = v.theVideo
        val c = cloud(v)
        fun flipped(at: Int) = { bytes: ByteArray -> bytes.copyOf().also { it[at] = (it[at] + 1).toByte() } }
        val size = sealed(film).toInt()
        val faults = mapOf<String, (ByteArray) -> ByteArray>(
            "the head" to flipped(1), "the key" to flipped(ContainerV2.OFFSET_KEY_REGION + 5), "the first piece" to flipped(ContainerV2.HEADER_BYTES + 9),
            "a piece in the middle" to flipped(size / 2), "the end" to flipped(size - 1),
            "cut off" to { it.copyOf(size - 70_000) }, "longer" to { it + ByteArray(10) }, "empty" to { ByteArray(0) },
            "of another item" to { drive.files.getValue(SyncNames.blob(v.photos[0].id)) },
        )
        for ((what, fault) in faults) {
            online()
            c.look(v, film)
            val path = fileOf(film)
            phone.writeDurably(path, fault(phone.readBytes(path)))
            offline()
            c.openToPlay(film)
            assertEquals(CloudState.Stopped(CloudItem.of(film), CloudReason.NoInternet), c.state, what)
            assertEquals(emptyList(), kept(), "$what: it is gone")
            c.close()
        }
        online()
        c.look(v, film)
        assertEquals(names(film), kept())
        v.lock()
    }

    @Test
    fun aCacheThatCannotBeReadIsNotInTheWay() {
        val v = vault(1)
        val a = v.photos[0]
        val c = cloud(v)
        c.look(v, a)
        phone.onRead = { if (it.startsWith(OPENED)) throw java.io.IOException("bad disk") }
        c.look(v, a)
        phone.onRead = {}
        assertTrue("readRange" in calls, "fetched")
        assertEquals(names(a), kept(), "and in its place")
        assertEquals(emptyList(), tmp())
        v.lock()
    }

    @Test
    fun aHalfLoadedVideoIsNotKept() {
        val v = vault(1, video = true)
        val film = v.theVideo
        for (end in listOf<(CloudOpen) -> Unit>({ it.close() }, { it.cancel() }, { v.lock() })) {
            val c = cloud(v)
            var parts = 0
            drive.before = { call, _ -> if (call == "readRange" && ++parts == 2) end(c) }
            c.openToPlay(film)
            assertTrue(parts >= 2)
            assertEquals(emptyList(), kept())
            assertEquals(emptyList(), tmp())
            drive.before = { _, _ -> }
        }
    }

    /** A page that closes, or a lock, while the file is looked through leaves it where it is. */
    @Test
    fun aCloseOrALockDuringTheCheckLeavesIt() {
        val v = vault(1, video = true)
        val film = v.theVideo
        val c = cloud(v)
        c.look(v, film)
        for (end in listOf<() -> Unit>({ c.close() }, { v.lock() })) {
            var reads = 0
            phone.onRead = { path -> if (path.startsWith(OPENED) && ++reads == 3) end() }
            c.openToPlay(film)
            phone.onRead = {}
            assertTrue(reads >= 3)
            assertNull(c.state)
            assertEquals(names(film), kept())
            assertEquals(emptyList(), tmp())
        }
        assertContentEquals(drive.files.getValue(SyncNames.blob(film.id)), phone.readBytes(fileOf(film)))
    }

    /** A real stop at every step of a first look, a second one and a third that makes room: what is left opens right, or is fetched. */
    @Test
    fun aStopAtAnyStepLeavesNothingWrong() {
        val v = vault(2)
        val (a, b) = v.photos
        val most = sealed(a) + 10
        cloud(v, OpenedFiles(phone, most = most)).look(v, a)
        v.lock()
        sets.locked(v)
        val start = phone.under.copy()
        fun scenario(fs: VaultFileSystem) {
            val open = TestVaultsV2.open(fs).also { it.syncClock = now }
            sets.afterUnlock(open)
            val c = cloud(open, OpenedFiles(fs, most = most))
            c.look(open, a)
            c.look(open, b)
            c.look(open, b)
            open.lock()
            sets.locked(open)
        }
        val steps = CrashingFileSystem(start.copy()).also { scenario(it) }.steps
        assertTrue(steps > 8, "only $steps")
        for (at in 1..steps) {
            val disk = start.copy()
            // The cache swallows a failure of its own, as it should: the scenario may end by itself.
            try { scenario(CrashingFileSystem(disk, crashAtStep = at)) } catch (e: SimulatedCrash) { /* died */ } catch (e: AssertionError) { /* not shown */ }
            VaultStoreV2(disk).launchSweep()
            assertEquals(emptyList(), disk.list("vault/tmp"), "step $at")
            for (file in disk.list(OPENED)) assertContentEquals(drive.files.getValue(file.substringAfter('-')), disk.readBytes("$OPENED/$file"), "step $at")
            assertTrue(disk.list(OPENED).sumOf { disk.size("$OPENED/$it") } <= most, "step $at")
            scenario(disk)
        }
    }

    // ---- Owner, 2026-12-28: "a clean-up stops when the vault locks, and nothing frees cache space while a decoy is open, the backup job included" ----------------

    /** A file of the cache, wherever it is deleted. */
    private val fromTheCache = Regex("(vault/opened|vault/tmp/opened-[^/]*|vault/tmp)/[0-9]{10}-.*")

    /** At the first delete in the cache from here on, the vault locks on another thread, as from the Lock button. Says how many were deleted in all. */
    private fun lockAtTheFirstDelete(v: UnlockedVaultV2): () -> Int {
        var deleted = 0
        phone.onDelete = {
            if (fromTheCache.matches(it) && deleted++ == 0) kotlin.concurrent.thread { v.lock(); sets.locked(v) }.join()
        }
        return { phone.onDelete = {}; deleted }
    }

    private fun decoyOf(v: UnlockedVaultV2) = TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }

    /** Everything that can empty it or part of it, each with the lock in the middle: one file at the most goes after it, the one that was being deleted. */
    @Test
    fun everyCleanUpStopsWhenTheVaultLocks() {
        val ways = mapOf<String, (UnlockedVaultV2, CloudOpen) -> Unit>(
            "Clear cache" to { _, c -> c.clearCache() },
            "Drive turned off" to { _, _ -> states.update { it.copy(drive = null) } },
            "the list of what is wanted forgotten" to { _, _ -> sets.forgetWanted() },
            "an opening on a full phone" to { v, _ -> phone.capacity = phone.taken; CloudOpen.useCache(v, sync, states, OpenedFiles(phone), on = true) },
            "a change on a full phone" to { v, _ -> phone.capacity = phone.taken; runCatching { v.setLastBackupAt(5) } },
            "an opening with less in it" to { v, _ -> CloudOpen.useCache(v, sync, states, OpenedFiles(phone, most = 0), on = true) },
            "deleted for good" to { v, _ -> phone.onRename = {}; runCatching { v.deleteForGood(v.photos.take(4).map { it.id }) } },
            "room for one that is opened" to { v, c -> phone.capacity = phone.taken + GB; c.open(v.photos[5]) },
        )
        for ((what, way) in ways) {
            val v = vault(6)
            val c = cloud(v)
            for (item in v.photos.take(5)) c.look(v, item)
            assertEquals(5, kept().size, what)
            val deleted = lockAtTheFirstDelete(v)
            way(v, c)
            val n = deleted()
            phone.capacity = null
            assertEquals(1, n, "$what: the one that was being deleted, and no more")
            assertTrue(v.isLocked, what)
            val sealed = phone.under.allFiles().filter { it.startsWith(OPENED) }
            assertTrue(sealed.size >= 4, "$what: ${sealed.size} are left")
            assertEquals(emptyList(), tmp().filter { it.startsWith("opened-") }, what)
            // Nothing of the next vault.
            phone.under.allFiles().forEach { phone.under.delete(it) }
            phone.under.deleteRecursively("vault")
            noBackup.deleteRecursively("backupset")
            drive.files.clear()
        }
    }

    /** What was to go and could not is nowhere to be found, and the owner's next opening deletes it, whatever is free. */
    @Test
    fun whatALockLeftOfAClearGoesAtTheOwnersNextOpening() {
        var v = vault(4)
        decoyOf(v)
        val c = cloud(v)
        for (item in v.photos) c.look(v, item)
        val deleted = lockAtTheFirstDelete(v)
        c.clearCache()
        assertEquals(1, deleted())
        OpenedFiles.appIsOnScreen = true
        val cache = OpenedFiles(phone)
        assertEquals(3, phone.list(OPENED).size)
        assertTrue(phone.list(OPENED).all { it.startsWith("0000000000-") })
        assertEquals(0L, cache.used())
        assertEquals(emptySet(), cache.names())
        // A decoy in between: not one byte.
        val free = phone.taken
        TestVaultsV2.open(phone, TestVaultsV2.otherPin).use { decoy ->
            sets.afterUnlock(decoy)
            assertNull(CloudOpen.of(decoy, sync, holds, states, { it() }, { it() }, on = true, cache = cache))
            cache.trimOffScreen()
            assertEquals(free, phone.taken)
            sets.locked(decoy)
        }
        v = reopen()
        offline()
        val again = cloud(v)
        assertFalse(phone.exists(OPENED), "and the folder")
        again.open(v.photos[0])
        assertEquals(CloudState.Stopped(CloudItem.of(v.photos[0]), CloudReason.NoInternet), again.state)
        v.lock()
    }

    /** The vault locks right after the save that deletes [item] for good, before its file here could be deleted. */
    private fun lockBehindTheDelete(v: UnlockedVaultV2, item: ItemV2) {
        var saved = 0
        phone.onRename = { if (it == "vault/vault.state" && ++saved == 2) kotlin.concurrent.thread { v.lock(); sets.locked(v) }.join() }
        runCatching { v.deleteForGood(item.id) }
        phone.onRename = {}
        assertTrue(v.isLocked)
    }

    /** Owner, 2026-12-28: what a file that waits is, for VAULT_FORMAT 26.14. As it came, and only this vault's own key opens it, also that of a video that was deleted for good. */
    @Test
    fun aFileThatWaitsIsStillSealedAndTheVaultsKeyOpensIt() {
        var v = vault(video = true)
        decoyOf(v)
        val c = cloud(v)
        val (photo, film) = v.photos[0] to v.theVideo
        c.look(v, photo)
        c.look(v, film)
        val sealed = phone.readBytes(fileOf(film))
        lockBehindTheDelete(v, film)
        assertEquals(names(photo, film), kept())
        assertContentEquals(sealed, phone.readBytes(fileOf(film)), "not a byte changed")
        // Its plain bytes are not in it, nor in any other file here.
        val plain = contents.getValue(film.id).copyOfRange(1_000, 1_032)
        for (f in phone.under.allFiles()) assertFalse(phone.readBytes(f).asList().windowed(32).any { it == plain.asList() }, f)
        // The decoy's key does not open it.
        TestVaultsV2.open(phone, TestVaultsV2.otherPin).use { d -> assertFalse(phone.openRead(fileOf(film)).use { d.opensWhole(it, film.id, film.plaintextSize) }) }
        v = reopen()
        assertTrue(v.manifest.items.none { it.id == film.id }, "deleted for good")
        assertTrue(phone.openRead(fileOf(film)).use { v.opensWhole(it, film.id, film.plaintextSize) }, "and the vault's own key opens it")
        // The owner's opening makes its key useless first, as for every item that is deleted for good.
        phone.overwritten.clear()
        cloud(v)
        assertEquals(names(photo), kept())
        assertEquals(1, phone.overwritten.count { it.endsWith(names(film).single()) })
        v.lock()
    }

    /** The same, but a backup job comes first. It has no key, so it does not know whose file it deletes. */
    @Test
    fun aJobOnlyDeletesAFileThatWaits() {
        val v = vault(video = true)
        cloud(v).look(v, v.theVideo)
        lockBehindTheDelete(v, v.theVideo)
        phone.overwritten.clear()
        phone.capacity = phone.taken + GB
        OpenedFiles(phone).trimOffScreen()
        assertEquals(emptyList(), kept())
        assertEquals(emptyList(), phone.overwritten.toList())
    }

    /** Whatever happens while a decoy is open, on the screen or under a picker: the backup turned off by a job, the lists forgotten, a job on a full phone. */
    @Test
    fun nothingIsFreedWhileADecoyIsOpen() {
        val v = vault(4)
        decoyOf(v)
        val c = cloud(v)
        for (item in v.photos) c.look(v, item)
        v.lock()
        sets.locked(v)
        val both = states.read()
        phone.capacity = phone.taken
        val decoy = TestVaultsV2.open(phone, TestVaultsV2.otherPin)
        sets.afterUnlock(decoy)
        OpenedFiles.vaultIsOpen = { !decoy.isLocked }
        val sealed = { phone.under.allFiles().filter { it.startsWith(OPENED) || "/opened-" in it }.sumOf { phone.size(it) } }
        val before = sealed()
        assertTrue(before > 8_000)
        for (onScreen in listOf(true, false)) {
            OpenedFiles.appIsOnScreen = onScreen
            OpenedFiles(phone).trimOffScreen()
            assertEquals(before, sealed(), "a backup job, on the screen: $onScreen")
            assertEquals(if (onScreen) 4 else 0, OpenedFiles(phone).names().size)
            states.update { it.copy(drive = null) }
            sets.forgetWanted()
            OpenedFiles(phone).clear()
            decoy.setLastBackupAt(7)
            assertEquals(before, sealed(), "the backup turned off, on the screen: $onScreen")
            states.write(both)
        }
        decoy.lock()
        sets.locked(decoy)
        // Nobody looks any more.
        OpenedFiles(phone).trimOffScreen()
        assertEquals(0L, sealed())
    }

    /** A file that only waits to be deleted is still one of its item: when that is deleted for good, its key goes first. */
    @Test
    fun oneThatWasLetGoOfLosesItsKeyWithItsItem() {
        val v = vault(2)
        val (a, b) = v.photos
        val c = cloud(v)
        c.look(v, a)
        c.look(v, b)
        val file = fileOf(a)
        phone.under.rename(file, "$OPENED/0000000000-${names(a).single()}")
        phone.overwritten.clear()
        v.deleteForGood(a.id)
        assertTrue(phone.overwritten.any { it.endsWith(names(a).single()) })
        assertEquals(names(b), kept())
        // And it is the first to make room.
        phone.under.rename(fileOf(b), "$OPENED/0000000000-${names(b).single()}")
        OpenedFiles(phone, most = 0).makeRoom(0)
        assertEquals(emptyList(), kept())
        v.lock()
    }

    // ---- What the review of 2026-12-28 suspected -------------------------------------------------------------------------------

    /**
     * Suspected 1: the cache is emptied while the vault is being erased. A file that is moved into a folder that is just being deleted stops the erase halfway, so nothing is moved from its
     * first step to its last.
     */
    @Test
    fun nothingIsMovedWhileTheVaultIsErased() {
        for (at in listOf("the keys", "vault/files", "vault")) {
            val v = vault()
            val c = cloud(v)
            for (item in v.photos) c.look(v, item)
            v.lock()
            sets.locked(v)
            var emptied = 0
            var moved = 0
            fun empty() {
                emptied++
                phone.onRename = { moved++ }
                kotlin.concurrent.thread { OpenedFiles(phone).clear() }.join()
                phone.onRename = {}
            }
            phone.onDelete = { if (it == at) empty() }
            assertTrue(ArrivingFiles(phone).closedWhile { VaultEraser(phone, deleteKeys = { if (at == "the keys") empty() }).erase() })
            phone.onDelete = {}
            assertEquals(1, emptied, at)
            assertEquals(0, moved, "moved at: $at")
            assertFalse(phone.exists("vault"))
            sets.forget()
            drive.files.clear()
        }
    }

    /** Suspected 2: with little space, room is made for a download before anybody knows that it can begin. Nothing goes for one that does not. */
    @Test
    fun nothingGoesForADownloadThatNeverStarts() {
        val v = vault(4)
        val c = cloud(v)
        for (item in v.photos.take(3)) c.look(v, item)
        val before = kept()
        val d = v.photos[3]
        // It would fit if all of the others went.
        phone.capacity = phone.taken + GB
        offline()
        c.open(d)
        assertEquals(CloudState.Stopped(CloudItem.of(d), CloudReason.NoInternet), c.state)
        assertEquals(before, kept(), "no internet")
        online()
        drive.before = { _, _ -> throw com.cairnlabs.core.backup.set.DestinationException(Problem.UNREACHABLE) }
        c.open(d)
        assertEquals(CloudState.Stopped(CloudItem.of(d), CloudReason.DriveNotAnswering), c.state)
        assertEquals(before, kept(), "Drive does not answer")
        drive.before = { call, _ -> calls += call }
        val there = drive.files.remove(SyncNames.blob(d.id))!!
        c.open(d)
        assertIs<CloudState.Stopped>(c.state)
        assertEquals(before, kept(), "Drive does not have it")
        // And for a share of several.
        offline()
        c.close()
        c.openAll(listOf(d))
        assertIs<CloudSeveral.Ready>(c.several)
        assertEquals(before, kept(), "a share")
        c.closeAll()
        // Once it can begin they go, the oldest first.
        drive.files[SyncNames.blob(d.id)] = there
        online()
        phone.capacity = phone.taken + GB + sealed(d) - 1
        c.open(d)
        assertIs<CloudState.Shown>(c.state)
        assertEquals(before.drop(1), kept())
        v.lock()
    }

    /** And of a photo's own: its smaller copy in the cache is what can be shown when the original does not come after all, so it is not what makes the room. */
    @Test
    fun aPhotosOwnSmallerCopyMakesNoRoomForItsOriginal() {
        copies = PhotoJpegMaker { _, _, _, _, _ -> EditedPhoto(copyBytes.copyOf(), null, 2048, 1536) }
        val v = vault(quality = PhotoQuality.SAVER)
        val (a, b, _) = v.photos
        val c = cloud(v)
        for (item in listOf(a, b)) {
            c.open(item)
            assertEquals(CloudState.Shown(CloudItem.of(item), smallerCopy = true), c.state)
            c.close()
        }
        // The original is in a folder too, and turns out to be damaged there.
        val place = "content://tree/1"
        val set = ObjectId.random()
        v.commitIndex(
            v.manifest.copy(
                generation = v.manifest.generation + 1,
                backupOnly = v.manifest.backupOnly + com.cairnlabs.core.format.v2.BackupHold(com.cairnlabs.core.format.v2.BackupHold.FOLDER, set, place, listOf(com.cairnlabs.core.format.v2.HeldItem(a.id))),
            ),
            recordSync = false,
        )
        states.update { it.copy(folder = FolderDestinationState(place, "Backups")) }
        folders[set.toHex()] = TestFolder().also { it.files[names(a).single()] = ByteArray(sealed(a).toInt()) }
        offline()
        val (own, other) = kept()
        // One of the two is enough, and the photo's own was opened first.
        phone.capacity = phone.taken + GB + sealed(a) - 1
        c.open(a)
        assertEquals(CloudState.Shown(CloudItem.of(a), smallerCopy = true), c.state)
        assertContentEquals(copyBytes, TestVaultsV2.readAll(v, a))
        c.close()
        assertEquals(listOf(own), kept(), "and not $other")
        v.lock()
    }

    /** Suspected 3: the app stops while the cache is being emptied. Nothing of it is freed by the next start, in front of whoever opens the app; the owner's next opening does it. */
    @Test
    fun aStartOfTheAppFreesNothingOfTheCache() {
        var v = vault()
        cloud(v).look(v, v.photos[0])
        cloud(v).look(v, v.photos[1])
        val held = kept().size
        OpenedFiles(phone).setAside() // and the app is gone
        v.lock()
        sets.locked(v)
        assertEquals(0, kept().size)
        val taken = phone.taken
        VaultStoreV2(phone).launchSweep()
        assertEquals(taken, phone.taken, "up to 1 GB would come back at a start")
        assertEquals(emptyList(), tmp())
        assertEquals(emptySet(), OpenedFiles(phone).names(), "it is empty all the same")
        assertEquals(held, phone.list(OPENED).size)
        v = reopen()
        cloud(v)
        assertFalse(phone.exists(OPENED))
        v.lock()
    }

    // ---- A wipe, the duress PIN ------------------------------------------------------------------------------------------------------

    @Test
    fun aWipeTakesItAndNothingComesBackMeanwhile() {
        val v = vault()
        val c = cloud(v)
        c.look(v, v.photos[0])
        c.open(v.photos[1])
        ArrivingFiles(phone).closedWhile {
            assertTrue(VaultEraser(phone, deleteKeys = {}).erase())
            runCatching { c.close() }
        }
        assertEquals(emptyList(), phone.under.allFiles().filter { it.startsWith("vault") })
        assertFalse(phone.exists("vault"))
    }

    /** Owner, 2026-12-28: "wipe the keys and vault first. Clearing the cache comes after and can't delay it." The disk hangs on one file of the cache; a clean-up or "Clear cache" is at it. */
    @Test
    fun aWipeDestroysTheKeysAndTheVaultWhileAFileOfTheCacheHangs() {
        for (clearing in listOf(false, true)) {
            val v = vault()
            val c = cloud(v)
            for (item in v.photos) c.look(v, item)
            c.open(v.photos[0])
            v.lock()
            sets.locked(v)
            fun ofTheVault() = phone.under.allFiles().filter { it.startsWith("vault/") && !it.startsWith("$OPENED/") && !it.startsWith("vault/tmp/") }
            assertTrue(ofTheVault().size > 4)
            val hangs = java.util.concurrent.CountDownLatch(1)
            val goOn = java.util.concurrent.CountDownLatch(1)
            val onTheCache = Regex("$OPENED/.*|vault/tmp/opened-.*")
            phone.onDelete = { if (onTheCache.matches(it) && hangs.count > 0) { hangs.countDown(); goOn.await(20, java.util.concurrent.TimeUnit.SECONDS) } }
            val cleaner = kotlin.concurrent.thread { if (clearing) OpenedFiles(phone).clear() else OpenedFiles(phone, most = 0).makeRoom(0) }
            assertTrue(hangs.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val keysGone = java.util.concurrent.CountDownLatch(1)
            val header = phone.readBytes("vault/vault.hdr")
            val wipe = kotlin.concurrent.thread { ArrivingFiles(phone).closedWhile { assertTrue(VaultEraser(phone, deleteKeys = { keysGone.countDown() }).erase()) } }
            assertTrue(keysGone.await(5, java.util.concurrent.TimeUnit.SECONDS), "the keys do not wait for the cache")
            // It comes as far as it can, and waits: from then on nobody changes the files.
            val until = System.nanoTime() + 5_000_000_000L
            while (wipe.state != Thread.State.WAITING) {
                assertTrue(System.nanoTime() < until, "it waits for the cache at last: ${wipe.state}")
                Thread.sleep(5)
            }
            assertEquals(emptyList(), ofTheVault(), "the vault does not wait for the cache")
            assertTrue(wipe.isAlive && cleaner.isAlive)
            assertTrue(phone.overwritten.contains("vault/vault.hdr") && header.isNotEmpty())
            goOn.countDown()
            wipe.join(5_000)
            cleaner.join(5_000)
            phone.onDelete = {}
            assertFalse(wipe.isAlive || phone.exists("vault") || phone.exists(VaultEraser.PENDING))
            sets.forget()
            drive.files.clear()
        }
    }

    /** The order in which a wipe deletes: once it comes to the cache, or to where the cache moves files, nothing else is left. */
    @Test
    fun aWipeDeletesTheCacheLast() {
        val v = vault()
        val c = cloud(v)
        for (item in v.photos) c.look(v, item)
        v.lock()
        sets.locked(v)
        var left: List<String>? = null
        phone.onDelete = { path ->
            if (left == null && (path == "vault" || path.startsWith(OPENED) || path.startsWith("vault/tmp"))) left = phone.under.allFiles().filter { it.startsWith("vault/") && !it.startsWith("$OPENED/") }
        }
        assertTrue(ArrivingFiles(phone).closedWhile { VaultEraser(phone, deleteKeys = {}).erase() })
        phone.onDelete = {}
        assertEquals(emptyList(), left)
        assertFalse(phone.exists("vault"))
    }

    @Test
    fun theDuressPinErasesIt() {
        val duress = "4646".encodeToByteArray()
        val v = vault()
        TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
        v.setDuressSecret(duress, TestVaultsV2.hardware)
        val c = cloud(v)
        c.look(v, v.photos[0])
        c.look(v, v.photos[1])
        v.lock()
        sets.locked(v)
        assertEquals(2, kept().size)
        TestVaultsV2.open(phone, duress).use { decoy ->
            decoy.continueDuressErase()
            val list = decoy.eraseList()
            assertEquals(2, list.paths.count { it.startsWith(OPENED) })
            assertTrue(list.run(phone))
        }
        TestVaultsV2.open(phone, TestVaultsV2.otherPin).use { assertTrue(it.eraseList().isEmpty) }
        assertFalse(phone.exists(OPENED), "nor the folder")
    }

    // ---- Owner: "It must show nothing in a decoy" ----------------------------------------------------------------------------------------

    /** All that the app can be asked about it: in a decoy the answers are those of an owner who opened nothing. */
    @Test
    fun aDecoyShowsNothingOfIt() {
        val v = vault()
        TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
        val c = cloud(v)
        fun answers(of: CloudOpen?): List<Any> = buildList {
            of.cacheUsed { add(it) }
            of.clearCache { add(it) }
            of.cacheUsed { add(it) }
        }
        val ofAnEmptyOne = answers(c)
        assertEquals(listOf<Any>(0L, true, 0L), ofAnEmptyOne)

        /** What a decoy sees of the phone: its items, its lists and its storage page. */
        fun decoySees(): List<Any?> {
            sets.locked(v)
            return TestVaultsV2.open(phone, TestVaultsV2.otherPin).use { decoy ->
                sets.afterUnlock(decoy)
                val cache = OpenedFiles(phone)
                val none = CloudOpen.of(decoy, sync, holds, states, { it() }, { it() }, on = true, cache = cache)
                assertNull(none)
                assertNull(decoy.viewCopies.cache, "its engine is given no cache")
                val report = StorageModel(decoy, phone, { it() }, { it() }, now = now).also { it.load() }.report
                val errors = v.manifest.items.map { runCatching { decoy.openItem(it.id) }.exceptionOrNull()!!.let { e -> e::class to e.message } }
                // Its own changes leave the owner's alone.
                decoy.addItem(TestVaultsV2.photo(), TestVaultsV2.source(ByteArray(10)), null).let { decoy.deleteForGood(it.id) }
                (answers(none) + listOf(decoy.manifest.items, decoy.awayItems(), report, errors, decoy.sweepOrphans())).also { sets.locked(decoy) }
            }
        }
        val before = decoySees()
        sets.afterUnlock(v)
        for (item in v.photos) c.look(v, item)
        val files = kept()
        assertEquals(3, files.size)
        assertEquals(before, decoySees())
        assertEquals(before.take(3), ofAnEmptyOne)
        assertEquals(files, kept(), "clearing it there took nothing: the free space would tell")
        v.lock()
    }
}
