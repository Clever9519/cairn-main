package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.ArrivingFiles
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.OpenedFiles
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.engine.v2.opensWhole
import com.cairnlabs.core.session.LockManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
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

/**
 * Review of the seven fixes after the second review of the cache (f289306b). Every test here fails on 697d0d75 for the reason that its name and comment give.
 * The set-up is that of [OpenedFilesTest], copied.
 */
class SevenFixesReviewTest {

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
        OpenedFiles.appIsOnScreen = false
    }

    @AfterTest
    fun tearDown() {
        AutoBackupStateStore.placeGone = { {} }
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

    // ---- 1. The lock ----------------------------------------------------------------------------------------------------

    /**
     * Fix 2. The page of a photo or video closed, and its player (or a decoder) still has the file open: at a lock that reader is the last one to hold it, so closing the reader moves the file,
     * in the way of a page that closes ([com.cairnlabs.core.engine.v2.ViewCopies.letGo]), before the other keys, the recovery words and the decoy's key are wiped, and before the player's own decrypted piece is.
     */
    @Test
    fun aLockWipesEverythingFirstAlsoWhenAReaderIsTheLastToHoldTheFile() {
        val v = vault()
        TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
        val c = cloud(v)
        val a = v.photos[0]
        c.open(a)
        var pieceWiped = false
        v.openItem(a.id).addCloseListener { pieceWiped = true } // what a player does with the piece it has in memory
        c.close()
        val decoysKey = v.manifest.children.single().vmk
        val words = assertNotNull(v.manifest.recoveryEntropy)
        assertFalse(decoysKey.isClosed || words.isClosed || pieceWiped)
        var moved = 0
        var there = emptyList<String>()
        phone.onRename = { to ->
            if (to.startsWith(OPENED)) {
                moved++
                there = listOfNotNull("the decoy's key".takeIf { !decoysKey.isClosed }, "the recovery words".takeIf { !words.isClosed }, "the player's piece".takeIf { !pieceWiped })
            }
        }
        v.lock()
        phone.onRename = {}
        assertEquals(1, moved)
        assertTrue(decoysKey.isClosed && words.isClosed && pieceWiped)
        assertEquals(emptyList(), there, "still in memory while the lock worked on the disk")
    }

    /**
     * Fix 2. A file of the cache is being deleted and the disk is slow: the keys are gone at once, but what the app does at a lock beside the vault (the screens leave it, shown pictures are erased, another
     * app may no longer read a shared copy, the share folder is swept) waits for the cache.
     */
    @Test
    fun theAppLocksWithoutWaitingForTheCache() {
        val v = vault(1)
        val c = cloud(v)
        val swept = CountDownLatch(1)
        val told = CountDownLatch(1)
        val manager = LockManager(clock = { 0L }, background = { it() }, onLocked = { swept.countDown() }).also { m -> m.addLockListener { told.countDown() } }
        manager.unlocked(v)
        c.open(v.photos[0])
        phone.createDirectories(OPENED)
        phone.writeDurably("$OPENED/0000000001-${ObjectId.random().toHex()}.blob", ByteArray(1))
        val deleting = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        phone.onDelete = { if (it.startsWith(OPENED)) { deleting.countDown(); goOn.await(20, TimeUnit.SECONDS) } }
        val cleaner = thread { OpenedFiles(phone, most = 0).makeRoom(0) }
        assertTrue(deleting.await(5, TimeUnit.SECONDS))
        val locker = thread { manager.lockNow() }
        val inTime = told.await(3, TimeUnit.SECONDS) && swept.await(1, TimeUnit.SECONDS)
        val keysGone = v.isLocked
        goOn.countDown()
        cleaner.join()
        locker.join()
        phone.onDelete = {}
        assertTrue(keysGone, "the vault's keys do not wait")
        assertTrue(told.await(1, TimeUnit.SECONDS), "it does come, once the disk is done")
        assertTrue(inTime, "the rest of the app's lock waited for the disk")
    }

    /**
     * Question 1, "can a video keep a key after the lock": a file that is looked through (from the cache, or a download that is whole) has its own key in a reader that the vault does not know of, so a lock
     * does not wipe it. Shown by a piece that is damaged: with the key gone the answer is "locked"; with the key there it is "damaged".
     */
    @Test
    fun aLockWipesTheKeyOfAFileThatIsBeingChecked() {
        val v = vault(0, video = true)
        val film = v.theVideo
        val sealed = drive.files.getValue(SyncNames.blob(film.id))
        var reads = 0
        val source = object : FileSource {
            override val size = sealed.size.toLong()
            override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
                sealed.copyInto(into, offset, position.toInt(), position.toInt() + length)
                if (++reads == 3) { // the head, the first piece, the second
                    thread { v.lock() }.join()
                    assertTrue(v.isLocked)
                    into[offset] = (into[offset] + 1).toByte()
                }
            }
            override fun close() = Unit
        }
        val answer = runCatching { v.opensWhole(source, film.id, film.plaintextSize) }
        assertEquals(3, reads)
        assertIs<VaultLockedException>(answer.exceptionOrNull(), "it was opened with its key after the lock, and said ${answer.getOrNull()}")
    }

    // ---- 2. A decoy ------------------------------------------------------------------------------------------------------

    /** Fix 1. The owner's vault frees space for the phone, and locks on the way: the rest goes on being deleted, in front of whoever opens the decoy next. */
    @Test
    fun nothingIsFreedAnyMoreOnceTheOwnersVaultIsLocked() {
        val v = vault(4)
        val c = cloud(v)
        for (item in v.photos) c.look(v, item)
        assertEquals(4, kept().size)
        phone.capacity = phone.taken + GB // less than the 2 GB that are to stay free: all four would go
        var locked = false
        phone.onDelete = {
            if (it.startsWith(OPENED) && !locked) {
                locked = true
                thread { v.lock(); sets.locked(v) }.join()
            }
        }
        CloudOpen.useCache(v, sync, states, OpenedFiles(phone), on = true)
        phone.onDelete = {}
        assertTrue(locked && v.isLocked)
        assertEquals(3, kept().size, "only the one that was being deleted may go after the lock")
    }

    /**
     * Fix 1. `App.onCreate` makes the host in every process, also in one that only a backup job started, and the host says at once that the app is on the screen; nothing says otherwise until a page was opened
     * and left. So such a job never frees anything ([OpenedFiles.trimOffScreen]), and "short of space gets it back" does not work while the app is not opened. Read as text: the host needs Android.
     */
    @Test
    fun aProcessThatAJobStartedDoesNotCountAsOnTheScreen() {
        var root = java.io.File("").absoluteFile
        while (!root.resolve("androidApp/src/main").isDirectory) root = root.parentFile
        val app = root.resolve("androidApp/src/main/kotlin/app/fl/App.kt").readText()
        assertTrue("host = AndroidAppHost(" in app.substringAfter("override fun onCreate()").substringBefore("\n    }\n"), "made at every start of the process")
        val host = root.resolve("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").readText()
        val foreground = host.substringAfter("addForegroundListener {").substringBefore("\n        }")
        assertTrue("OpenedFiles.appIsOnScreen = true" in foreground, "the first page that starts says it")
        // What it means for the job.
        val v = vault()
        val c = cloud(v)
        for (item in v.photos) c.look(v, item)
        v.lock()
        phone.capacity = phone.taken
        OpenedFiles.appIsOnScreen = "OpenedFiles.appIsOnScreen = true" in host.replace(foreground, "")
        OpenedFiles(phone).trimOffScreen()
        assertEquals(emptyList(), kept(), "a phone that is full, and a job in a process without a page")
    }

    // ---- 3. The other five -----------------------------------------------------------------------------------------------

    /** Fix 6, and the rule of fix 4: "Download to this phone" for one that is in the cache asks for room for all of it, and throws it out of the cache to make some. */
    @Test
    fun theQueueDoesNotThrowOutWhatItIsAskedFor() {
        val v = vault()
        val a = v.photos[0]
        cloud(v).look(v, a)
        assertEquals(names(a), kept())
        phone.under.total = 1_000
        offline()
        // One byte less than the file and what stays free; the file is here already, and coming out of the cache takes nothing.
        phone.capacity = phone.taken + sealed(a) + 100 - 1
        val q = assertNotNull(DownloadQueue.of(v, sync, BackupSetStore(noBackup), ArrivingFiles(phone), states, { it() }, { it() }, on = true))
        q.these(listOf(a))
        assertTrue(v.hasContainer(a.id), "it was in the cache, whole; now the cache has ${kept().size} files and the queue says ${q.state}")
        v.lock()
    }

    /** Fix 3 and an auto-wipe: the wipe has to wait until the whole cache is deleted, before it destroys the first key. It was one file at the most before. */
    @Test
    fun aWipeWaitsForOneFileOfTheCacheAtTheMost() {
        val v = vault(1)
        cloud(v)
        phone.createDirectories(OPENED)
        val many = 30
        repeat(many) { phone.writeDurably("$OPENED/${it.toString().padStart(10, '0')}-${ObjectId.random().toHex()}.blob", ByteArray(1)) }
        val begun = CountDownLatch(1)
        // A slow disk: a tenth of a second for each file, whether it goes alone or with its folder.
        phone.onDelete = { path ->
            if ("opened-" in path) {
                begun.countDown()
                Thread.sleep(100L * if (phone.isDirectory(path)) phone.list(path).size else 1)
            }
        }
        val rest = OpenedFiles(phone).setAside()
        val cleaner = thread { rest() }
        assertTrue(begun.await(5, TimeUnit.SECONDS))
        val from = System.nanoTime()
        var waited = 0L
        ArrivingFiles(phone).closedWhile { waited = (System.nanoTime() - from) / 1_000_000 }
        cleaner.join()
        phone.onDelete = {}
        v.lock()
        assertTrue(waited < 1_000, "the wipe waited $waited ms for $many files")
    }
}
