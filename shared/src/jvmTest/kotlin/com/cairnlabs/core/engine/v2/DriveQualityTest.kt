package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.auto.AutoBackupStateStore
import com.cairnlabs.core.backup.auto.BackupRun
import com.cairnlabs.core.backup.auto.DestinationKind
import com.cairnlabs.core.backup.auto.DeviceSync
import com.cairnlabs.core.backup.auto.DriveDestinationState
import com.cairnlabs.core.backup.auto.LocalPieces
import com.cairnlabs.core.backup.auto.PhoneConditions
import com.cairnlabs.core.backup.auto.RunOutcome
import com.cairnlabs.core.backup.auto.RunProgress
import com.cairnlabs.core.backup.auto.keylessRunIsOwed
import com.cairnlabs.core.backup.auto.sealWhileOpen
import com.cairnlabs.core.backup.auto.syncRetryDelay
import com.cairnlabs.core.backup.set.BackupDestination
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.sync.PullResult
import com.cairnlabs.core.sync.SetSync
import com.cairnlabs.core.sync.SyncKeys
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore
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

/** P36.18, VAULT_FORMAT 26.10: photos go to Drive at the owner's quality or wait, and nothing is done twice. */
class DriveQualityTest {

    private class Drive : SyncStore {
        val files = LinkedHashMap<String, ByteArray>()
        val uploads = mutableListOf<String>()
        var calls = 0
        var before: (call: String, name: String) -> Unit = { _, _ -> }
        private fun ask(call: String, name: String) { calls++; before(call, name) }

        override fun list(): Map<String, Long> { ask("list", ""); return files.mapValues { it.value.size.toLong() } }
        override fun isThere(name: String): Boolean { ask("isThere", name); return name in files }
        override fun read(name: String): ByteArray { ask("read", name); return files.getValue(name).copyOf() }
        override fun readRange(name: String, from: Long, toInclusive: Long): ByteArray =
            files.getValue(name).let { it.copyOfRange(from.toInt(), minOf(it.size, toInclusive.toInt() + 1)) }
        override fun write(name: String, bytes: ByteArray) { ask("write", name); files[name] = bytes.copyOf() }
        override fun upload(name: String, source: RandomAccessSource) {
            ask("upload", name)
            uploads += name
            files[name] = ByteArray(source.size.toInt()).also { source.readFully(0, it, 0, it.size) }
        }
        override fun delete(name: String) { ask("delete", name); files.remove(name) }
    }

    private var drive = Drive()
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private var made = mutableListOf<String>()
    private val copyBytes = TestVaultsV2.content(700, seed = 8)
    private val maker = PhotoJpegMaker { _, item, _, _, _ ->
        made += item.originalName
        when {
            item.originalName.startsWith("bigger") -> EditedPhoto(ByteArray(20_000), null, 2048, 1536)
            item.originalName.startsWith("broken") -> throw IllegalStateException("cannot be decoded")
            item.originalName.startsWith("huge") -> throw OutOfMemoryError()
            else -> EditedPhoto(copyBytes.copyOf(), null, 2048, 1536)
        }
    }

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    /** A phone as the app wires it. [base] outlives the app; [fs] is what this process sees of it. */
    private inner class Phone(val base: MemoryFileSystem = MemoryFileSystem(), val noBackup: MemoryFileSystem = MemoryFileSystem(), var fs: VaultFileSystem = base, new: Boolean = true) {
        /** Asked before a file of the backup's own folder is deleted. */
        var beforeDelete: (String) -> Unit = {}
        val bundles = BackupSetStore(object : VaultFileSystem by noBackup {
            override fun delete(path: String) { beforeDelete(path); noBackup.delete(path) }
        })
        val states = AutoBackupStateStore(noBackup)
        var wifi = true
        lateinit var sets: BackupSets
        lateinit var sync: DeviceSync
        var vault: UnlockedVaultV2 = if (new) TestVaultsV2.create(fs) else TestVaultsV2.open(fs)

        init { process(); if (!new) sets.afterUnlock(vault) }

        private fun process() {
            vault.syncClock = now
            sets = BackupSets(bundles, now, VaultCrypto::randomBytes)
            sync = DeviceSync(
                sets, states, { _, _, goOn -> if (goOn()) drive else null }, { SyncDevice("A", SyncDevice.ANDROID, 0, 0) }, now, copies = maker,
                network = { PhoneConditions(connected = true, unmetered = wifi, batteryLow = false) },
            )
        }

        /** As the model does once Google's sign-in is through: the set starts here, and the choice is in the state before anything goes up. */
        fun turnDriveOn(quality: PhotoQuality) {
            sets.startSet(vault)
            states.update {
                it.copy(
                    drive = DriveDestinationState(
                        "a@b.c", qualityAsked = true, qualityToApply = if (quality == PhotoQuality.ORIGINAL) 0 else quality.level,
                        bySyncOnly = quality != PhotoQuality.ORIGINAL,
                    ),
                )
            }
            sync.applyChoice(vault)
        }

        fun sync(): VaultSyncOutcome? { ms += 1000; return sync.run(vault) }

        fun lock(): Boolean {
            ms += 1000
            val task = sets.sealAtLock(vault)
            val box = sets.outboxAtLock(vault)
            vault.lock()
            task?.invoke()
            val waiting = box?.invoke() ?: false
            sets.locked(vault)
            return waiting
        }

        fun unlock() {
            ms += 1000
            vault = TestVaultsV2.open(fs)
            vault.syncClock = now
            sets.afterUnlock(vault)
        }

        /** The process is gone: nothing it had in memory is there for the next one. */
        fun killed(): Phone { ms += 1000; runCatching { vault.lock() }; return Phone(base, noBackup, base, new = false) }

        fun job(stop: () -> Boolean = { false }): RunOutcome = BackupRun(
            DestinationKind.DRIVE, bundles, states, { s, _, _ -> if (s.drive == null) null else V1Drive() },
            LocalPieces(base)::open, openSet = { _, _, _ -> drive }, vaultIsOpen = { false }, now = now,
        ).run(stop) { _, _ -> }

        fun add(name: String = "IMG.heic", mime: String = "image/heic", type: Long = ItemV2.MEDIA_PHOTO): ItemV2 {
            ms += 1000
            return vault.addItem(
                NewItemV2(type, mime, createdAt = 1, addedAt = ms, width = 4000, height = 3000, originalName = name),
                TestVaultsV2.source(TestVaultsV2.content(9_000, seed = seeds++)), TestVaultsV2.content(300),
            )
        }

        val setId: ObjectId get() = sets.setIdHex()!!.let { hex -> ObjectId.of(ByteArray(16) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }) }

        fun copyOf(item: ItemV2): DriveCopy? = vault.manifest.sync?.meta?.item(item.id)?.driveCopy
        fun holds(id: ObjectId) = base.exists("vault/files/${SyncNames.blob(id)}")
        fun ready() = vault.photosForDrive()
    }

    private var seeds = 20

    /** The keyless run's view of the folder: it may put anything here, so that a test sees it if it does. */
    private inner class V1Drive : BackupDestination {
        override fun list(): Set<String> = drive.list().keys
        override fun put(name: String, piece: RandomAccessSource) = drive.upload(name, piece)
        override fun putHead(head: RandomAccessSource) = drive.write(SyncNames.HEAD, ByteArray(head.size.toInt()).also { head.readFully(0, it, 0, it.size) })
        override fun delete(name: String) = drive.delete(name)
    }

    private fun onDrive(item: ItemV2) = SyncNames.blob(item.id) in drive.files

    /** What the records on Drive tell a new phone, read with [p]'s keys. Every piece they name must be there (rule 3 of the brief). */
    private fun told(p: UnlockedVaultV2): List<ItemV2> {
        if (SyncNames.KEYS !in drive.files) return emptyList()
        val quiet = drive.before
        drive.before = { _, _ -> }
        val nothingHere = object : com.cairnlabs.core.sync.LocalPieces {
            override fun has(name: String) = false
            override fun open(name: String): FileSource? = null
            override fun receive(name: String, size: Long, read: (from: Long, toInclusive: Long) -> ByteArray) = Unit
        }
        val sync = SetSync(drive, SyncKeys(p.keys.syncKey, p.keys.backupInfoKey, p.vaultId, p.area), nothingHere, now)
        val r = assertIs<PullResult.Merged>(sync.joinPull(sync.newDevice(p.manifest.sync!!.setId)))
        drive.before = quiet
        assertEquals(emptyList(), r.missing, "a record names a file that is not on Drive")
        return r.shared.items
    }

    private fun join(p: Phone): UnlockedVaultV2 = TestVaultsV2.phrase().use { words ->
        ms += 1000
        assertNotNull(JoinSource.fromKeys(drive, p.vault.manifest.sync!!.setId, words)).use { source ->
            VaultStoreV2(MemoryFileSystem()).joinFromSet(
                drive, source, words, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, SyncDevice("B", SyncDevice.ANDROID, 0, 0), replace = false, now = now,
            ).first
        }
    }

    // ---- Rule 1: never the original ------------------------------------------------------------

    /** The bug: past the 25 copies a sync made, the originals went. */
    @Test
    fun aSyncOfManyPhotosSendsNoOriginal() {
        val a = Phone()
        a.turnDriveOn(PhotoQuality.ORIGINAL)
        a.sync()
        a.vault.setDriveQuality(PhotoQuality.SAVER, ms)
        val photos = List(30) { a.add("IMG_$it.heic") }
        assertIs<VaultSyncOutcome.Synced>(a.sync())
        assertEquals(0, photos.count(::onDrive), "originals on Drive")
        assertEquals(30, told(a.vault).size)
        assertEquals(PhotosForDrive(30, 0, phoneFull = false), a.ready())
    }

    @Test
    fun theFirstBackupKeepsToTheChoice() {
        val a = Phone()
        val photos = List(60) { a.add("IMG_$it.heic") }
        val video = a.add("clip.mp4", "video/mp4", ItemV2.MEDIA_VIDEO)
        val png = a.add("bigger.png", "image/png")
        a.turnDriveOn(PhotoQuality.HIGH)
        drive.before = { call, name -> if (call == "write") assertTrue(photos.none(::onDrive), name) }
        assertEquals(PhotosForDrive(61, 61, phoneFull = false), a.ready())
        assertIs<VaultSyncOutcome.Synced>(a.sync())
        assertTrue(photos.none(::onDrive))
        assertTrue(onDrive(video) && onDrive(png), "these go as they are")
        assertEquals(62, told(a.vault).size)
        assertTrue(a.states.read().drive!!.lastSuccessAt > 0)
        assertTrue(photos.all { a.copyOf(it)?.level == PhotoQuality.HIGH.level && !a.holds(a.copyOf(it)!!.id) && a.holds(it.id) }, "copies leave, originals stay")
        join(a).use { b ->
            assertEquals(62, b.manifest.items.size)
            assertContentEquals(copyBytes, TestVaultsV2.readAll(b, b.manifest.items.single { it.id == photos[59].id }))
        }
        assertEquals(RunOutcome.HELD, a.job(), "the keyless run has a list of originals, and leaves it")
        assertTrue(photos.none(::onDrive))
    }

    /** Before the first sync, between any two requests of it, and after: a lock, then the job. */
    @Test
    fun aLockAtAnyMomentOfTheFirstBackupSendsNoOriginalAndNothingThatIsMissing() {
        var at = 0
        while (true) {
            drive = Drive()
            val a = Phone()
            val photos = List(28) { a.add("IMG_$it.heic") }
            val video = a.add("clip.mp4", "video/mp4", ItemV2.MEDIA_VIDEO)
            a.turnDriveOn(PhotoQuality.SAVER)
            var box = false
            var stopped = false
            val from = drive.calls
            drive.before = { _, _ -> if (!stopped && drive.calls - from > at) { stopped = true; box = a.lock() } }
            runCatching { a.sync() }
            drive.before = { _, _ -> }
            if (!stopped) break
            // The sync wrote its record and the lock came before the commit: as ever, only a sync can go on from there.
            val between = a.bundles.readOutbox()?.let { SyncNames.log(it.deviceId, it.n) in drive.files } ?: false
            val sent = a.job()
            if (box && SyncNames.KEYS in drive.files) assertEquals(if (between) RunOutcome.HELD else RunOutcome.SENT, sent, "stopped at $at")
            assertTrue(photos.none(::onDrive), "stopped at $at")
            TestVaultsV2.open(a.base).use { told(it) }
            if (sent == RunOutcome.SENT) assertTrue(onDrive(video), "what is ready goes on while locked, at $at")
            a.unlock()
            a.sync()
            assertEquals(29, told(a.vault).size, "stopped at $at")
            assertTrue(photos.none(::onDrive), "stopped at $at")
            assertEquals(28, photos.count { a.holds(it.id) })
            at += if (at < 12) 1 else 9
        }
        assertTrue(at > 12)
    }

    @Test
    fun onMobileDataTheChoiceHoldsAndFinishedCopiesWait() {
        val a = Phone()
        val photos = List(8) { a.add("IMG_$it.heic") }
        a.wifi = false
        a.turnDriveOn(PhotoQuality.SAVER)
        assertNull(a.sync())
        assertTrue(drive.files.isEmpty())
        assertEquals(5, a.sync.prepareCopies(a.vault) { true })
        assertEquals(PhotosForDrive(8, 3, phoneFull = false), a.ready())
        a.lock()
        assertEquals(RunOutcome.HELD, a.job(), "this phone has no place in the set yet")
        assertTrue(drive.files.isEmpty())
        a.unlock()
        a.wifi = true
        a.sync()
        assertTrue(photos.none(::onDrive))
        assertEquals(8, told(a.vault).size)
    }

    /** What the lock leaves goes on, and what came after a photo that waits is not held up by it. */
    @Test
    fun whileLockedWhatIsReadyGoesAndTheRestIsCounted() {
        val a = Phone()
        a.turnDriveOn(PhotoQuality.SAVER)
        a.sync()
        List(3) { a.add("IMG_$it.heic") }
        a.sync.prepareCopies(a.vault, limit = 1) { true }
        val video = a.add("clip.mp4", "video/mp4", ItemV2.MEDIA_VIDEO)
        val before = a.states.read().drive!!.lastSuccessAt
        assertEquals(PhotosForDrive(3, 2, phoneFull = false), a.ready())
        assertTrue(a.lock())
        assertEquals(RunOutcome.SENT, a.job())
        assertTrue(onDrive(video))
        assertEquals(before, a.states.read().drive!!.lastSuccessAt, "not everything is there")
        a.unlock()
        assertEquals(2, told(a.vault).size)
        a.sync()
        assertEquals(4, told(a.vault).size)
        assertEquals(0, a.ready().waiting)
    }

    /** The list of originals was on its way when the owner chose smaller copies. */
    @Test
    fun aKeylessRunStopsWhenTheOwnerChoosesSmallerCopies() {
        val a = Phone()
        val photos = List(6) { a.add("IMG_$it.heic") }
        a.turnDriveOn(PhotoQuality.ORIGINAL)
        drive.before = { call, _ ->
            if (call == "upload" && drive.uploads.size == 4) a.states.update { it.copy(drive = it.drive!!.copy(qualityToApply = 3, bySyncOnly = true)) }
        }
        a.job()
        drive.before = { _, _ -> }
        val gone = photos.filter(::onDrive)
        assertTrue(gone.size in 1..3)
        a.sync()
        assertEquals(gone, photos.filter(::onDrive), "what is there stays, and the rest goes as copies")
        assertEquals(6 - gone.size, photos.count { a.copyOf(it) != null })
        assertEquals(6, told(a.vault).size)
    }

    /** Rule 2 of the brief's structure: with no readable state nothing goes. */
    @Test
    fun aStateThatCannotBeReadSendsNothing() {
        val a = Phone()
        a.add()
        a.turnDriveOn(PhotoQuality.SAVER)
        a.noBackup.writeDurably("backupset/state", ByteArray(40) { -1 })
        assertNull(a.sync())
        a.lock()
        assertEquals(RunOutcome.NOTHING, a.job())
        assertTrue(drive.files.isEmpty())
    }

    // ---- What goes as it is ----------------------------------------------------------------------

    @Test
    fun aPhotoThatCannotBecomeSmallerGoesAsItIsAndIsNotTriedAgain() {
        val a = Phone()
        val as_is = listOf(a.add("bigger.heic"), a.add("broken.heic"), a.add("huge.heic"), a.add("a.gif", "image/gif"))
        a.turnDriveOn(PhotoQuality.SAVER)
        a.sync()
        assertTrue(as_is.all(::onDrive))
        assertEquals(3, made.size)
        for (level in listOf(PhotoQuality.HIGH, PhotoQuality.SAVER, PhotoQuality.ORIGINAL, PhotoQuality.HIGH)) {
            a.vault.setDriveQuality(level, ms)
            a.sync()
        }
        val b = a.killed()
        b.sync()
        assertEquals(3, made.size, "once on Drive it is settled, also for a new process")
    }

    /** Owner's rule 8: no question is asked about the clip inside; the copy is the still picture. */
    @Test
    fun aMotionPhotoGoesAsItsPicture() {
        val a = Phone()
        val photo = a.add("PXL_1.MP.jpg", "image/jpeg")
        a.turnDriveOn(PhotoQuality.HIGH)
        a.sync()
        assertFalse(onDrive(photo))
        assertNotNull(a.copyOf(photo))
        assertEquals(9_000, TestVaultsV2.readAll(a.vault, photo).size, "the phone keeps its clip")
    }

    // ---- Rule 12: nothing twice ------------------------------------------------------------------

    @Test
    fun aChangeOfQualityIsForNewPhotosOnly() {
        val a = Phone()
        val first = a.add("one.heic")
        a.turnDriveOn(PhotoQuality.ORIGINAL)
        a.sync()
        assertTrue(onDrive(first))
        fun change(to: PhotoQuality, name: String): ItemV2 {
            assertTrue(a.vault.setDriveQuality(to, ms))
            drive.uploads.clear()
            made.clear()
            a.sync()
            assertEquals(emptyList(), drive.uploads, "to $to: nothing goes again")
            assertEquals(emptyList(), made, "to $to: nothing is made again")
            return a.add(name).also { a.sync() }
        }
        val saver = change(PhotoQuality.SAVER, "two.heic")
        val high = change(PhotoQuality.HIGH, "three.heic")
        val plain = change(PhotoQuality.ORIGINAL, "four.heic")
        assertEquals(listOf(null, 3, 2, null), listOf(first, saver, high, plain).map { a.copyOf(it)?.level })
        assertEquals(listOf(true, false, false, true), listOf(first, saver, high, plain).map(::onDrive))
        change(PhotoQuality.SAVER, "five.heic")
        assertEquals(5, told(a.vault).size)
    }

    /** Photos not sent yet follow the new choice, whether they had a copy or not. */
    @Test
    fun aPhotoNotSentYetFollowsTheNewChoice() {
        val a = Phone()
        a.turnDriveOn(PhotoQuality.SAVER)
        a.sync()
        val photos = List(3) { a.add("IMG_$it.heic") }
        a.sync.prepareCopies(a.vault, limit = 2) { true }
        val old = photos.mapNotNull { a.copyOf(it)?.id }
        assertEquals(2, old.size)
        a.vault.setDriveQuality(PhotoQuality.HIGH, ms)
        assertEquals(3, a.ready().waiting)
        assertFalse(a.lock(), "none is ready at the new level")
        a.unlock()
        a.sync()
        assertTrue(photos.all { a.copyOf(it)?.level == PhotoQuality.HIGH.level })
        assertTrue(old.none { a.holds(it) || SyncNames.blob(it) in drive.files })

        val last = a.add("last.heic")
        a.sync.prepareCopies(a.vault) { true }
        val copy = a.copyOf(last)!!.id
        a.vault.setDriveQuality(PhotoQuality.ORIGINAL, ms)
        a.sync()
        assertTrue(onDrive(last))
        assertNull(a.copyOf(last))
        assertFalse(a.holds(copy) || SyncNames.blob(copy) in drive.files)
        assertEquals(4, told(a.vault).size)
    }

    /** The copy went up while the vault was locked, and its record did not: it stays, whatever the choice is by then. */
    @Test
    fun aCopyTheJobSentCountsAsOnDrive() {
        val a = Phone()
        a.turnDriveOn(PhotoQuality.SAVER)
        a.sync()
        val photo = a.add()
        a.sync.prepareCopies(a.vault) { true }
        val copy = a.copyOf(photo)!!.id
        a.lock()
        drive.before = { call, name -> if (call == "write" && "log" in name) throw DestinationException(Problem.UNREACHABLE) }
        assertEquals(RunOutcome.UNREACHED, a.job())
        drive.before = { _, _ -> }
        assertTrue(SyncNames.blob(copy) in drive.files)
        a.unlock()
        a.vault.setDriveQuality(PhotoQuality.ORIGINAL, ms)
        made.clear()
        a.sync()
        assertEquals(copy, a.copyOf(photo)?.id)
        assertFalse(onDrive(photo))
        assertEquals(1, told(a.vault).size)
    }

    // ---- Rule 10: a copy leaves the phone --------------------------------------------------------

    @Test
    fun aCopyLeavesOnceItIsOnDriveAndNothingMissesIt() {
        val a = Phone()
        val photo = a.add()
        a.turnDriveOn(PhotoQuality.SAVER)
        a.sync()
        val copy = a.copyOf(photo)!!
        assertFalse(a.holds(copy.id))
        made.clear(); drive.uploads.clear()
        repeat(2) { a.sync() }
        a.lock(); a.unlock()
        a.sync()
        val again = a.killed()
        assertIs<VaultSyncOutcome.Synced>(again.sync())
        assertNull(again.states.read().drive!!.lastProblem)
        assertTrue(made.isEmpty() && drive.uploads.isEmpty(), "not made or sent again")
        val vault = again.vault
        assertEquals(copy.id, again.copyOf(photo)?.id, "its record stays")
        assertEquals(0, vault.sweepOrphans())
        assertEquals(9_000, TestVaultsV2.readAll(vault, vault.manifest.items.single()).size)

        // Backups made on the phone take the original.
        val sink = MemorySink().also { vault.exportBackup(it, createdAt = 77) }
        TestVaultsV2.phrase().use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromBackup(MemorySource(sink.toByteArray()), p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS)
        }.use { r -> assertEquals(9_000, TestVaultsV2.readAll(r, r.manifest.items.single()).size) }
        val folder = BackupSets(BackupSetStore(MemoryFileSystem()), now, VaultCrypto::randomBytes).startSet(vault)
        assertEquals(SyncNames.blob(photo.id), folder.pieces.first().name)

        // A repair with the 12 words finds nothing wrong, and the phone goes on in its set.
        vault.lock()
        TestVaultsV2.phrase().use { p -> VaultStoreV2(again.base).repairWithPhrase(p, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms) }.let { r ->
            r.vault.use {
                assertTrue(r.droppedItems.isEmpty() && r.adoptedItems.isEmpty())
                assertEquals(9_000, TestVaultsV2.readAll(it, it.manifest.items.single()).size)
            }
        }
        val last = Phone(again.base, again.noBackup, again.base, new = false)
        last.vault.deleteForGood(photo.id)
        assertTrue(last.base.allFiles().none { it.endsWith(".blob") })
        last.sync(); last.sync()
        assertTrue(drive.files.keys.none { it.endsWith(".blob") }, "its copy leaves Drive with it")
    }

    @Test
    fun aCopyMissingFromDriveIsMadeAgain() {
        val a = Phone()
        val photos = List(2) { a.add("IMG_$it.heic") }
        a.turnDriveOn(PhotoQuality.SAVER)
        a.sync()
        drive.files.remove(SyncNames.blob(a.copyOf(photos[0])!!.id))
        made.clear()
        a.sync()
        assertEquals(listOf("IMG_0.heic"), made)
        assertFalse(onDrive(photos[0]))
        assertEquals(2, told(a.vault).size)
        assertFalse(a.holds(a.copyOf(photos[0])!!.id))

        // At Original by then: its original goes, since it is not on Drive in any form.
        drive.files.remove(SyncNames.blob(a.copyOf(photos[1])!!.id))
        a.vault.setDriveQuality(PhotoQuality.ORIGINAL, ms)
        a.sync()
        assertTrue(onDrive(photos[1]))
        assertEquals(2, told(a.vault).size)
    }

    /** A phone that joined holds the copy alone: it is the photo. */
    @Test
    fun aCopyThatIsTheOnlyOneStays() {
        val a = Phone()
        val photo = a.add()
        a.turnDriveOn(PhotoQuality.SAVER)
        a.sync()
        join(a).use { b ->
            b.syncClock = now
            val copy = b.manifest.sync!!.meta.item(photo.id)!!.driveCopy!!
            repeat(2) { ms += 1000; b.syncWithSet(drive, SyncDevice("B", 1, 0, 0), now, maker) }
            assertContentEquals(copyBytes, TestVaultsV2.readAll(b, b.manifest.items.single()))
            // Gone from Drive too: it goes back up from here.
            drive.files.remove(SyncNames.blob(copy.id))
            ms += 1000
            b.syncWithSet(drive, SyncDevice("B", 1, 0, 0), now, maker)
            assertTrue(SyncNames.blob(copy.id) in drive.files)
            assertContentEquals(copyBytes, TestVaultsV2.readAll(b, b.manifest.items.single()))
        }
    }

    // ---- Rule 9: a full phone --------------------------------------------------------------------

    @Test
    fun onAFullPhoneThePhotoWaits() {
        val a = Phone()
        val photos = List(3) { a.add("IMG_$it.heic") }
        val video = a.add("clip.mp4", "video/mp4", ItemV2.MEDIA_VIDEO)
        a.base.usable = 1_000_000
        a.turnDriveOn(PhotoQuality.SAVER)
        val outcome = assertIs<VaultSyncOutcome.Synced>(a.sync())
        assertEquals(3, outcome.waiting)
        assertEquals(PhotosForDrive(3, 3, phoneFull = true), a.ready())
        assertTrue(photos.none(::onDrive))
        assertTrue(onDrive(video), "what needs no copy goes")
        assertEquals(1, told(a.vault).size)
        val drive1 = a.states.read().drive!!
        assertEquals(0L, drive1.lastSuccessAt, "not a whole backup")
        assertEquals(1, drive1.itemsThere)
        assertNull(drive1.lastProblem)
        a.lock()
        a.job()
        assertTrue(photos.none(::onDrive))
        a.unlock()
        a.base.usable = Long.MAX_VALUE
        a.sync()
        assertEquals(PhotosForDrive(3, 0, phoneFull = false), a.ready())
        assertEquals(4, told(a.vault).size)
        assertTrue(photos.none(::onDrive))
    }

    /** Never more than a few copies at a time on the phone, however many photos there are. */
    @Test
    fun aFirstBackupTakesLittleRoom() {
        val a = Phone()
        repeat(60) { a.add("IMG_$it.heic") }
        a.turnDriveOn(PhotoQuality.SAVER)
        val before = a.base.list("vault/files").size
        var most = 0
        drive.before = { _, _ -> most = maxOf(most, a.base.list("vault/files").size - before) }
        a.sync()
        assertTrue(most in 1..25, "$most")
        assertEquals(before, a.base.list("vault/files").size)
    }

    // ---- Killed anywhere -------------------------------------------------------------------------

    @Test
    fun killedBetweenAnyTwoStepsNothingIsLost() {
        fun prepared(): Phone {
            drive = Drive()
            val a = Phone()
            repeat(2) { a.add("IMG_$it.heic") }
            a.add("bigger.heic")
            a.add("clip.mp4", "video/mp4", ItemV2.MEDIA_VIDEO)
            a.turnDriveOn(PhotoQuality.SAVER)
            return a
        }

        fun check(b: Phone, case: String) {
            val photos = b.vault.manifest.items.filter { it.originalName.startsWith("IMG") }
            assertTrue(photos.none(::onDrive), case)
            told(b.vault)
            repeat(2) { assertIs<VaultSyncOutcome.Synced>(b.sync(), case) }
            assertTrue(photos.none(::onDrive), case)
            assertEquals(4, told(b.vault).size, case)
            assertEquals(4, b.vault.manifest.items.count { b.holds(it.id) }, "$case: every original is here")
            for (item in b.vault.manifest.items) assertEquals(9_000, TestVaultsV2.readAll(b.vault, item).size, case)
            b.vault.sweepOrphans()
            assertEquals(4, b.base.list("vault/files").size, "$case: no copy is left behind")
        }

        // Drive's side.
        val all = prepared().let { a -> val from = drive.calls; a.sync(); drive.calls - from }
        assertTrue(all > 15)
        for (at in 0 until all) {
            val a = prepared()
            val from = drive.calls
            drive.before = { _, _ -> if (drive.calls - from > at) throw SimulatedCrash() }
            assertFailsWith<SimulatedCrash> { a.sync() }
            drive.before = { _, _ -> }
            check(a.killed(), "request $at")
        }

        // The phone's side.
        val steps = prepared().let { a ->
            a.vault.lock()
            val counted = CrashingFileSystem(a.base)
            val p = Phone(a.base, a.noBackup, counted, new = false)
            val from = counted.steps
            p.sync()
            from to counted.steps
        }
        var at = steps.first + 1
        while (at <= steps.second) {
            val a = prepared()
            a.vault.lock()
            val p = Phone(a.base, a.noBackup, CrashingFileSystem(a.base, at), new = false)
            runCatching { p.sync() }
            check(p.killed(), "step $at of ${steps.second}")
            at += if (steps.second > 150) 5 else 1
        }
    }

    // ---- The review of 2026-12-24 -----------------------------------------------------------------

    private fun UnlockedVaultV2.pulls() { ms += 1000; assertIs<VaultSyncOutcome.Synced>(syncWithSet(drive, SyncDevice("B", 1, 0, 0), now, maker)) }

    private fun videos(a: Phone, n: Int) = List(n) { a.add("clip_$it.mp4", "video/mp4", ItemV2.MEDIA_VIDEO) }

    private fun assertSame(a: Phone, b: UnlockedVaultV2) {
        fun of(v: UnlockedVaultV2) = v.manifest.items.associate { it.id to listOf(it.favourite, it.caption, it.deletedAt, it.albumIds) }
        assertEquals(of(a.vault), of(b))
    }

    /** The changes of an item that a step leaves out must not come before the change that puts it: a reader drops them for good. */
    @Test
    fun whatChangedOnAnItemThatWaitsComesAfterIt() {
        for (alone in listOf(false, true)) {
            drive = Drive()
            val a = Phone()
            a.add()
            a.turnDriveOn(PhotoQuality.SAVER)
            a.sync()
            join(a).use { b ->
                b.syncClock = now
                val clips = videos(a, 30)
                val album = a.vault.createAlbum("Trip", ms)
                a.vault.setFavourite(clips[27].id, true)
                a.vault.moveToRecentlyDeleted(listOf(clips[28].id), ms)
                a.vault.addToAlbum(album.id, listOf(clips[29].id))
                a.vault.setCaption(clips[0].id, "first")
                var records = 0
                if (!alone) drive.before = { call, name ->
                    if (call == "write" && "/log" in "/$name" && ++records == 2) {
                        val hook = drive.before
                        drive.before = { _, _ -> }
                        b.pulls()
                        assertEquals(26, b.manifest.items.size, "between two steps")
                        drive.before = hook
                    }
                }
                a.sync()
                assertTrue(alone || records == 2, "$records records")
                drive.before = { _, _ -> }
                b.pulls()
                assertSame(a, b)
                assertTrue(b.manifest.items.single { it.id == clips[27].id }.favourite)
            }
        }
    }

    /** The same where a snapshot takes the place of the records so far: it leaves out what waits. */
    @Test
    fun aSnapshotBetweenTwoStepsLosesNoChange() {
        val a = Phone()
        val photo = a.add()
        a.turnDriveOn(PhotoQuality.SAVER)
        a.sync()
        join(a).use { b ->
            b.syncClock = now
            repeat(SetSync.SNAP_EVERY - 3) { a.vault.setCaption(photo.id, "$it"); a.sync() }
            val clips = videos(a, 60)
            a.vault.setFavourite(clips.takeLast(3).map { it.id }, true)
            a.vault.moveToRecentlyDeleted(listOf(clips[40].id), ms)
            a.sync()
            val records = drive.files.keys.count { SyncNames.parse(it) is SyncNames.Log }
            assertTrue(records < 10, "a snapshot came: $records records left")
            b.pulls()
            assertSame(a, b)
            join(a).use { c -> assertSame(a, c) }
        }
    }

    @Test
    fun aPhotoThatWaitedAndThenGoesAsItIsKeepsItsChanges() {
        val a = Phone()
        a.turnDriveOn(PhotoQuality.SAVER)
        a.sync()
        join(a).use { b ->
            b.syncClock = now
            val photo = a.add("bigger.heic")
            val other = a.add()
            a.wifi = false
            a.base.usable = 1000
            a.wifi = true
            // Too full for the copy of the second one; the first is found to go as it is only once its turn comes.
            a.sync()
            a.vault.setFavourite(photo.id, true)
            a.vault.setFavourite(other.id, true)
            a.vault.setCaption(other.id, "beach")
            a.sync()
            b.pulls()
            assertNull(b.manifest.items.find { it.id == other.id })
            a.base.usable = Long.MAX_VALUE
            val asItIs = PhotoJpegMaker { _, _, _, _, _ -> EditedPhoto(ByteArray(20_000), null, 2048, 1536) }
            ms += 1000
            a.vault.syncWithSet(drive, SyncDevice("A", 1, 0, 0), now, asItIs)
            assertTrue(onDrive(other))
            b.pulls()
            assertSame(a, b)
        }
    }

    /** What an earlier Drive held says nothing of this one: the account was changed, or the backup deleted and turned on again. */
    @Test
    fun anEmptiedDriveGetsCopiesAgainNotOriginals() {
        val a = Phone()
        a.turnDriveOn(PhotoQuality.SAVER)
        a.sync()
        val photo = a.add()
        a.sync.prepareCopies(a.vault) { true }
        a.lock()
        assertEquals(RunOutcome.SENT, a.job())
        a.unlock()
        a.sync()
        assertFalse(a.holds(a.copyOf(photo)!!.id))
        drive.files.clear()
        a.sync()
        assertFalse(onDrive(photo), "the original")
        assertTrue(SyncNames.blob(a.copyOf(photo)!!.id) in drive.files)
        assertEquals(1, told(a.vault).size)
    }

    /** Between the change of account and the first sync with it, a lock must not send what the old one held as an original. */
    @Test
    fun aChangeOfAccountForgetsWhatTheOldOneHeld() {
        val a = Phone()
        a.turnDriveOn(PhotoQuality.ORIGINAL)
        a.sync()
        val photo = a.add()
        a.lock()
        drive.before = { call, name -> if (call == "write" && "log" in name) throw DestinationException(Problem.UNREACHABLE) }
        a.job()
        assertTrue(onDrive(photo))
        a.unlock()
        a.vault.setDriveQuality(PhotoQuality.SAVER, ms)
        a.sync()
        assertEquals(0, a.ready().waiting, "it is there, as its original")
        drive.before = { _, _ -> }
        a.vault.forgetWhatDriveHolds()
        a.sets.forgetOutbox()
        assertEquals(1, a.ready().waiting)
        a.lock()
        assertNull(a.bundles.readOutbox()?.pieces?.find { it == SyncNames.blob(photo.id) })
    }

    /** What a lock sealed at Original must not go up as originals after the owner chose a smaller size. */
    @Test
    fun anOlderLocksOriginalsDoNotGoAfterTheChoice() {
        for (earlier in listOf(false, true)) {
            drive = Drive()
            val a = Phone()
            a.turnDriveOn(PhotoQuality.ORIGINAL)
            a.sync()
            if (earlier) { // a record the job sent before it, whose number must not be used again
                a.add("first.heic")
                a.lock()
                assertEquals(RunOutcome.SENT, a.job())
                a.unlock()
            }
            val photo = a.add()
            a.lock()
            a.unlock()
            a.states.update { it.copy(drive = it.drive!!.copy(qualityToApply = PhotoQuality.SAVER.level)) }
            a.sync.applyChoice(a.vault)
            a.lock()
            a.job()
            assertFalse(onDrive(photo))
            a.unlock()
            a.sync()
            a.sync()
            assertFalse(onDrive(photo))
            assertTrue(SyncNames.blob(a.copyOf(photo)!!.id) in drive.files)
            assertEquals(if (earlier) 2 else 1, told(a.vault).size)
            join(a).use { b -> assertSame(a, b) }
        }
    }

    private fun Phone.choose(q: PhotoQuality) = states.update { it.copy(drive = it.drive!!.copy(qualityToApply = q.level, bySyncOnly = true)) }

    /** The choice is in the index, and then the app is killed, or an error comes, before the older outbox is taken back. */
    @Test
    fun aChoiceStoppedHalfWaySendsNoOriginal() {
        for (killed in listOf(false, true)) {
            drive = Drive()
            val a = Phone()
            a.turnDriveOn(PhotoQuality.ORIGINAL)
            a.sync()
            val photo = a.add()
            a.lock()
            a.unlock()
            a.choose(PhotoQuality.SAVER)
            a.beforeDelete = { if (it.endsWith("outbox")) throw IllegalStateException("stopped") }
            runCatching { a.sync.applyChoice(a.vault) }
            assertEquals(PhotoQuality.SAVER.level, a.vault.manifest.sync!!.meta.quality)
            val p = if (killed) a.killed() else a.also { it.lock() }
            assertEquals(RunOutcome.HELD, p.job())
            assertFalse(onDrive(photo), "the job right after it")
            p.beforeDelete = {}
            if (!killed) p.unlock()
            p.sync.applyChoice(p.vault)
            assertEquals(0, p.states.read().drive!!.qualityToApply)
            p.lock()
            p.job()
            assertFalse(onDrive(photo), "after the next unlock")
            p.unlock()
            p.sync()
            assertFalse(onDrive(photo))
            assertTrue(SyncNames.blob(p.copyOf(photo)!!.id) in drive.files)
        }
    }

    /** It holds everything up, so the page has to say so, and it is over once it works. */
    @Test
    fun aChoiceThatCannotBeTakenInIsAProblemOnThePage() {
        val a = Phone()
        a.turnDriveOn(PhotoQuality.ORIGINAL)
        a.sync()
        val photo = a.add()
        a.lock()
        a.unlock()
        a.choose(PhotoQuality.SAVER)
        a.beforeDelete = { if (it.endsWith("outbox")) throw IllegalStateException("stopped") }
        drive.uploads.clear()
        assertNull(a.sync())
        assertEquals(Problem.FAILED, a.states.read().drive!!.lastProblem)
        assertTrue(a.states.read().drive!!.qualityToApply != 0)
        assertEquals(0, a.sync.prepareCopies(a.vault) { true })
        assertEquals(emptyList(), drive.uploads)
        a.beforeDelete = {}
        assertIs<VaultSyncOutcome.Synced>(a.sync())
        assertNull(a.states.read().drive!!.lastProblem)
        assertFalse(onDrive(photo))
    }

    /** Sealed before the choice, written after it. */
    @Test
    fun whatWasSealedBeforeTheChoiceIsNotKeptAfterIt() {
        for (open in listOf(false, true)) {
            val a = Phone()
            a.turnDriveOn(PhotoQuality.ORIGINAL)
            a.sync()
            a.add()
            val box = assertNotNull(if (open) a.sets.outboxWhileOpen(a.vault) else a.sets.outboxAtLock(a.vault))
            a.choose(PhotoQuality.SAVER)
            a.sync.applyChoice(a.vault)
            assertFalse(box())
            assertNull(a.bundles.readOutbox())
        }
    }

    /** What the job sent is known from its outbox after an unlock, with no listing of Drive. */
    @Test
    fun aPhotoTheJobSentGetsNoCopyAfterAnUnlockWithoutWifi() {
        for (killed in listOf(false, true)) {
            drive = Drive()
            val a = Phone()
            a.turnDriveOn(PhotoQuality.ORIGINAL)
            a.sync()
            val photo = a.add()
            a.lock()
            assertEquals(RunOutcome.SENT, a.job())
            assertTrue(onDrive(photo))
            a.unlock()
            val p = if (killed) a.killed() else a
            p.wifi = false
            p.choose(PhotoQuality.HIGH)
            val later = p.add("later.heic")
            drive.uploads.clear()
            p.sync.prepareCopies(p.vault) { true }
            p.lock()
            p.job()
            assertNull(p.copyOf(photo), "a copy of what is there")
            assertEquals(listOf(SyncNames.blob(p.copyOf(later)!!.id)), drive.uploads.filter { it.endsWith(".blob") })
            p.unlock()
            p.wifi = true
            p.sync()
            assertEquals(2, told(p.vault).size)
            assertFalse(onDrive(later))
            assertTrue(p.holds(photo.id))
        }
    }

    /** Drive has them all as originals, and only a sync can tell which: nothing is compressed for nothing before it. */
    @Test
    fun noCopiesAheadBeforeTheFirstSyncOfAnOlderBackup() {
        val a = Phone()
        val photos = List(4) { a.add("IMG_$it.heic") }
        a.turnDriveOn(PhotoQuality.ORIGINAL)
        assertEquals(RunOutcome.DONE, a.job())
        a.wifi = false
        a.choose(PhotoQuality.HIGH)
        val later = a.add("later.heic")
        assertEquals(0, a.sync.prepareCopies(a.vault) { true })
        assertEquals(emptyList(), made)
        a.lock()
        a.job()
        assertFalse(onDrive(later))
        a.unlock()
        a.wifi = true
        a.sync()
        assertEquals(listOf("later.heic"), made)
        assertTrue(photos.all { a.copyOf(it) == null })
        assertEquals(5, told(a.vault).size)
        // From now on they are made ahead again.
        a.wifi = false
        val next = a.add("next.heic")
        assertEquals(1, a.sync.prepareCopies(a.vault) { true })
        assertNotNull(a.copyOf(next))
    }

    /** A first backup has nothing on Drive, and one that synced at Original knows what is there: both get copies ahead. */
    @Test
    fun copiesAreMadeAheadOfAFirstBackupAndAfterASyncAtOriginal() {
        val first = Phone()
        List(3) { first.add("IMG_$it.heic") }
        first.wifi = false
        first.turnDriveOn(PhotoQuality.HIGH)
        assertEquals(3, first.sync.prepareCopies(first.vault) { true })

        drive = Drive()
        val synced = Phone()
        val old = synced.add("old.heic")
        synced.turnDriveOn(PhotoQuality.ORIGINAL)
        assertEquals(RunOutcome.DONE, synced.job())
        synced.sync()
        synced.wifi = false
        synced.choose(PhotoQuality.HIGH)
        val new = synced.add("new.heic")
        assertEquals(1, synced.sync.prepareCopies(synced.vault) { true })
        assertNotNull(synced.copyOf(new))
        assertNull(synced.copyOf(old))
    }

    /** The other phone's choice came in, and a lock ended the sync before it sent anything. */
    @Test
    fun anOlderLocksOriginalsDoNotGoAfterAnotherPhonesChoice() {
        val a = Phone()
        a.turnDriveOn(PhotoQuality.ORIGINAL)
        a.sync()
        join(a).use { b ->
            b.syncClock = now
            val photo = a.add()
            a.lock()
            assertTrue(a.bundles.readOutbox()!!.pieces.contains(SyncNames.blob(photo.id)))
            a.unlock()
            assertTrue(b.setDriveQuality(PhotoQuality.SAVER, ms))
            b.pulls()
            var lists = 0
            drive.before = { call, _ -> if (call == "list" && ++lists == 2) a.lock() } // the push's own listing
            a.sync()
            drive.before = { _, _ -> }
            assertEquals(2, lists)
            a.job()
            assertFalse(onDrive(photo), "the job after that lock")
            a.unlock()
            assertEquals(PhotoQuality.SAVER.level, a.vault.manifest.sync!!.meta.quality)
            a.wifi = false
            a.sync()
            a.lock()
            a.job()
            assertFalse(onDrive(photo), "after the next unlock")
            a.unlock()
            a.wifi = true
            a.sync()
            assertFalse(onDrive(photo))
            b.pulls()
            assertSame(a, b)
        }
    }

    /** Sent as its original while locked; then the owner chose High with no Wi-Fi, so a copy was made without knowing. */
    @Test
    fun aPhotoTheJobSentAsItsOriginalGetsNoCopyToo() {
        val a = Phone()
        a.turnDriveOn(PhotoQuality.ORIGINAL)
        a.sync()
        val photo = a.add()
        a.lock()
        drive.before = { call, name -> if (call == "write" && "log" in name) throw DestinationException(Problem.UNREACHABLE) }
        a.job()
        drive.before = { _, _ -> }
        assertTrue(onDrive(photo))
        a.unlock()
        a.wifi = false
        a.vault.setDriveQuality(PhotoQuality.HIGH, ms)
        a.sync.prepareCopies(a.vault) { true }
        val copy = a.copyOf(photo)!!.id
        a.wifi = true
        a.sync()
        assertFalse(SyncNames.blob(copy) in drive.files, "sent a second time, as a copy")
        assertNull(a.copyOf(photo))
        assertFalse(a.holds(copy))
        assertTrue(a.holds(photo.id))
        assertEquals(1, told(a.vault).size)
        made.clear()
        a.sync()
        a.sync.prepareCopies(a.vault) { true }
        assertEquals(emptyList(), made)
    }

    /** The whole backup is there from the version before, and the first answer comes without Wi-Fi. */
    @Test
    fun aBackupOfOriginalsFromBeforeIsNotSentAgain() {
        val a = Phone()
        val photos = List(4) { a.add("IMG_$it.heic") }
        a.turnDriveOn(PhotoQuality.ORIGINAL)
        a.job()
        assertTrue(photos.all(::onDrive))
        a.wifi = false
        a.states.update { it.copy(drive = it.drive!!.copy(qualityToApply = PhotoQuality.HIGH.level, bySyncOnly = true)) }
        a.sync.applyChoice(a.vault)
        a.sync.prepareCopies(a.vault) { true }
        a.wifi = true
        drive.uploads.clear()
        a.sync()
        assertEquals(emptyList(), drive.uploads)
        assertEquals(4, told(a.vault).size)
        assertTrue(photos.all { a.copyOf(it) == null && a.holds(it.id) })
        assertEquals(4, a.base.list("vault/files").size)
    }

    /** A sync takes an older choice in just as the owner taps another: the newer one is the one kept. */
    @Test
    fun theNewestChoiceWins() {
        val a = Phone()
        a.turnDriveOn(PhotoQuality.ORIGINAL)
        a.sync()
        fun choose(q: PhotoQuality) = a.states.update { it.copy(drive = it.drive!!.copy(qualityToApply = q.level)) }
        choose(PhotoQuality.HIGH)
        var tap: Thread? = null
        val slow = {
            if (tap == null) {
                tap = kotlin.concurrent.thread {
                    choose(PhotoQuality.SAVER)
                    com.cairnlabs.core.backup.auto.applyDriveChoice(a.vault, a.sets, a.states, now)
                }
                tap!!.join(300)
            }
            ms
        }
        com.cairnlabs.core.backup.auto.applyDriveChoice(a.vault, a.sets, a.states, slow)
        tap!!.join()
        assertEquals(PhotoQuality.SAVER.level, a.vault.manifest.sync!!.meta.quality)
        assertEquals(0, a.states.read().drive!!.qualityToApply)
    }

    /** Runs [onRename] when a file leaves `files/`, which is how a file is destroyed. A listing takes a moment, as on a phone. */
    private class Watched(private val inner: VaultFileSystem) : VaultFileSystem by inner {
        var destroyed = 0
        var onRename: () -> Unit = {}
        override fun rename(from: String, to: String) {
            inner.rename(from, to)
            if (from.startsWith("vault/files/")) { destroyed++; onRename() }
        }
        override fun list(path: String): List<String> = inner.list(path).also { Thread.sleep(20) }
    }

    /** 60 copies went up while the vault was locked, so the next sync frees them all at once. */
    private fun sixtySentCopies(): Pair<Phone, Watched> {
        val base = MemoryFileSystem()
        val fs = Watched(base)
        val a = Phone(base, fs = fs)
        a.turnDriveOn(PhotoQuality.SAVER)
        a.sync()
        val photos = List(60) { a.add("IMG_$it.heic") }
        a.sync.prepareCopies(a.vault, limit = 60) { true }
        a.lock()
        assertEquals(RunOutcome.SENT, a.job())
        a.unlock()
        assertTrue(photos.all { a.holds(a.copyOf(it)!!.id) })
        fs.destroyed = 0
        return a to fs
    }

    @Test
    fun aLockStopsTheFreeingOfCopies() {
        val (a, fs) = sixtySentCopies()
        fs.onRename = { if (fs.destroyed == 3) a.vault.lock() }
        a.sync()
        assertEquals(3, fs.destroyed)
        fs.onRename = {}
        a.unlock()
        a.sync()
        assertEquals(60, fs.destroyed, "the rest at the next sync")
        assertEquals(60, a.base.list("vault/files").size)
    }

    @Test
    fun whileCopiesAreFreedOthersGetTheirTurn() {
        val (a, fs) = sixtySentCopies()
        var done = 0
        val waiting = java.util.concurrent.CountDownLatch(1)
        val star = kotlin.concurrent.thread(start = false) {
            waiting.countDown()
            a.vault.change { done = fs.destroyed }
        }
        fs.onRename = { if (fs.destroyed == 1) { star.start(); waiting.await(); Thread.sleep(50) } }
        a.sync()
        star.join()
        assertEquals(60, fs.destroyed)
        assertTrue(done <= 25, "a change waited for $done files")
    }

    /**
     * The original here is damaged and its copy is on Drive alone: a repair lists it, changes nothing without the owner's yes,
     * and Drive keeps its record and its file.
     */
    @Test
    fun aRepairAsksBeforeItLeavesOutAPhotoThatDriveHasACopyOf() {
        val a = Phone()
        val photo = a.add()
        a.add("two.heic")
        a.turnDriveOn(PhotoQuality.SAVER)
        a.sync()
        val copy = a.copyOf(photo)!!.id
        a.vault.lock()
        val path = "vault/files/${SyncNames.blob(photo.id)}"
        a.base.overwriteDurably(path, 0, ByteArray(200))
        val before = a.base.allFiles().associateWith { a.base.readBytes(it).toList() }
        val asked = assertFailsWith<com.cairnlabs.core.engine.RepairNeedsConsentException> {
            TestVaultsV2.phrase().use { p -> VaultStoreV2(a.base).repairWithPhrase(p, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms) }
        }
        assertEquals(listOf(photo.id), asked.unreadable)
        assertEquals(before, a.base.allFiles().associateWith { a.base.readBytes(it).toList() })
        a.unlock()
        repeat(2) { a.sync() }
        assertTrue(SyncNames.blob(copy) in drive.files)
        assertEquals(2, told(a.vault).size)
        join(a).use { b -> assertContentEquals(copyBytes, TestVaultsV2.readAll(b, b.manifest.items.single { it.id == photo.id })) }
    }

    // ---- Beside it ------------------------------------------------------------------------------

    @Test
    fun aNoteStillOpensItsPhotoAfterARestore() {
        for (quality in listOf(PhotoQuality.HIGH, PhotoQuality.SAVER)) {
            drive = Drive()
            val a = Phone()
            val photo = a.add()
            val note = a.vault.addItem(TestVaultsV2.note(), TestVaultsV2.source(TestVaultsV2.content(50)), null)
            a.vault.setLinks(note.id, listOf(photo.id))
            a.turnDriveOn(quality)
            a.sync()
            join(a).use { b ->
                val linked = b.manifest.items.single { it.id == note.id }.linkedIds.single()
                assertContentEquals(copyBytes, TestVaultsV2.readAll(b, b.manifest.items.single { it.id == linked }))
            }
        }
    }

    /** The word of what was edited while a photo waited comes with it. */
    @Test
    fun editsOfAWaitingPhotoArrive() {
        val a = Phone()
        a.turnDriveOn(PhotoQuality.SAVER)
        a.sync()
        val photo = a.add()
        a.vault.setCaption(photo.id, "beach")
        val gone = a.add("gone.heic")
        a.vault.deleteForGood(gone.id)
        a.lock(); a.job(); a.unlock()
        a.sync()
        assertEquals(listOf("beach"), told(a.vault).map { it.caption })
    }

    /** A decoy has no Drive: the choice changes nothing in it, in the state or on the phone. */
    @Test
    fun aDecoyTakesNoChoice() {
        val a = Phone()
        a.turnDriveOn(PhotoQuality.ORIGINAL)
        TestVaultsV2.otherPhrase().use { p -> a.vault.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
        a.states.update { it.copy(drive = it.drive!!.copy(qualityToApply = PhotoQuality.SAVER.level)) }
        a.vault.lock()
        TestVaultsV2.open(a.base, TestVaultsV2.otherPin).use { decoy ->
            val before = a.noBackup.allFiles().associateWith { a.noBackup.readBytes(it).toList() }
            a.sync.applyChoice(decoy)
            assertEquals(0, a.sync.prepareCopies(decoy) { true })
            assertNull(a.sync.run(decoy))
            assertNull(decoy.manifest.sync)
            assertEquals(before, a.noBackup.allFiles().associateWith { a.noBackup.readBytes(it).toList() })
        }
    }

    @Test
    fun theOpenVaultsEarlySealNamesNoOriginalEither() {
        val a = Phone()
        a.turnDriveOn(PhotoQuality.SAVER)
        a.sync()
        val photo = a.add()
        assertFalse(sealWhileOpen(a.sets, a.vault, a.states))
        a.sync.prepareCopies(a.vault) { true }
        assertTrue(sealWhileOpen(a.sets, a.vault, a.states))
        assertFalse(a.bundles.readOutbox()!!.pieces.contains(SyncNames.blob(photo.id)))
    }

    // ---- How far a backup is, and going on with it -----------------------------------------------

    private fun Phone.counted() = states.read().drive!!.let { vault.driveCount(it.itemsThere, it.originalsThere) }

    /** Never more than what a record on Drive names with its file there. */
    private fun Phone.assertNotTooMuch() {
        val count = counted()
        val copies = vault.manifest.driveCopies()
        val files = vault.manifest.items.count { SyncNames.blob(copies[it.id]?.id ?: it.id) in drive.files }
        assertTrue(count.onDrive <= minOf(files, told(vault).size), "$count, $files there, ${told(vault).size} named")
    }

    /** The page can tell a half-done first backup from none, while it runs, after a stop, and in a new process. */
    @Test
    fun aHalfDoneFirstBackupIsCountedStepByStep() {
        val a = Phone()
        repeat(90) { a.add("IMG_$it.heic") }
        a.turnDriveOn(PhotoQuality.SAVER)
        assertEquals(DriveCount(0, 90), a.counted())
        val shown = LinkedHashSet<Pair<Int, Int>?>()
        drive.before = { call, _ ->
            if (call == "upload") {
                shown += RunProgress.copying(DestinationKind.DRIVE)
                if (drive.uploads.size >= 110) throw DestinationException(Problem.UNREACHABLE)
            }
        }
        assertNull(a.sync())
        assertEquals(listOf<Pair<Int, Int>?>(0 to 90, 25 to 90, 50 to 90), shown.toList(), "the open vault's own sync shows how far it is")
        assertNull(RunProgress.copying(DestinationKind.DRIVE))
        assertEquals(DriveCount(50, 90), a.counted())
        a.assertNotTooMuch()
        assertEquals(0L, a.states.read().drive!!.lastSuccessAt)
        assertTrue(a.sync.owesRetry && a.sync.gotOn)
        drive.before = { _, _ -> }
        val b = a.killed()
        assertEquals(DriveCount(50, 90), b.counted())
        // What the job sends counts too, once its record is there: the 25 copies made before the stop.
        assertTrue(b.lock())
        assertEquals(RunOutcome.SENT, b.job())
        assertEquals(75, b.states.read().drive!!.itemsThere)
        b.unlock()
        assertEquals(DriveCount(75, 90), b.counted())
        b.assertNotTooMuch()
        b.sync()
        assertEquals(DriveCount(90, 90), b.counted())
        assertFalse(b.sync.owesRetry)
        assertTrue(b.states.read().drive!!.lastSuccessAt > 0)
        // Added since, and one gone for good: still never too much.
        b.add("new.heic")
        assertEquals(DriveCount(90, 91), b.counted())
        b.vault.deleteForGood(b.vault.items.first { it.originalName == "IMG_0.heic" }.id)
        assertEquals(DriveCount(89, 90), b.counted())
    }

    /** At Original the keyless run makes the first backup: it counts as it goes, and a stopped one is not "none". */
    @Test
    fun aFirstBackupOfOriginalsIsCountedByTheJob() {
        val a = Phone()
        repeat(30) { a.add("IMG_$it.heic") }
        a.turnDriveOn(PhotoQuality.ORIGINAL)
        a.sets.sealNow(a.vault)
        a.lock()
        assertEquals(RunOutcome.STOPPED, a.job(stop = { drive.uploads.size >= 24 }))
        a.unlock()
        assertEquals(DriveCount(12, 30), a.counted())
        assertTrue(a.states.keylessRunIsOwed(), "the next lock goes on with it, though nothing new was sealed")
        a.lock()
        assertEquals(RunOutcome.DONE, a.job())
        a.unlock()
        assertEquals(DriveCount(30, 30), a.counted())
        assertFalse(a.states.keylessRunIsOwed())
    }

    /** Many added at once at Original: a record after every step, so a stop loses no more than one, and it counts. */
    @Test
    fun aLaterBackupOfManyOriginalsGoesInSteps() {
        val a = Phone()
        a.add()
        a.turnDriveOn(PhotoQuality.ORIGINAL)
        a.sync()
        repeat(40) { a.add("IMG_$it.heic") }
        val before = drive.uploads.size
        drive.before = { call, _ -> if (call == "upload" && drive.uploads.size - before >= 60) throw DestinationException(Problem.UNREACHABLE) }
        a.sync()
        assertEquals(DriveCount(26, 41), a.counted())
        a.assertNotTooMuch()
        drive.before = { _, _ -> }
        a.sync()
        assertEquals(DriveCount(41, 41), a.counted())
    }

    /** What the owner has to put right is not tried again and again; what passes by itself is. */
    @Test
    fun aSyncCutOffIsOwedAgainWhileTheVaultIsOpen() {
        val a = Phone()
        a.add()
        a.turnDriveOn(PhotoQuality.SAVER)
        for ((problem, again) in listOf(Problem.UNREACHABLE to true, Problem.FAILED to true, Problem.SIGNED_OUT to false, Problem.FULL to false)) {
            drive.before = { _, _ -> throw DestinationException(problem) }
            assertNull(a.sync())
            assertEquals(problem, a.states.read().drive!!.lastProblem)
            assertEquals(again, a.sync.owesRetry, "$problem")
            assertFalse(a.sync.gotOn)
        }
        drive.before = { _, _ -> }
        a.sync()
        assertFalse(a.sync.owesRetry)
        assertEquals(listOf(5_000L, 15_000L, 30_000L, 60_000L, 120_000L, 300_000L, 300_000L), (0..6).map(::syncRetryDelay))
    }

    /** What is ready goes up at once; copies are only made by the sync when nothing is. */
    @Test
    fun aSyncSendsWhatIsReadyBeforeItMakesMore() {
        val a = Phone()
        repeat(12) { a.add("IMG_$it.heic") }
        a.turnDriveOn(PhotoQuality.SAVER)
        a.sync.prepareCopies(a.vault, limit = 5) { true }
        assertEquals(5, made.size)
        var atFirst = -1
        drive.before = { call, _ -> if (call == "upload" && atFirst < 0) atFirst = made.size }
        a.sync()
        assertEquals(5, atFirst)
        assertEquals(DriveCount(12, 12), a.counted())
    }

    /** A lock between a sync's record and its commit: the job may not write that record again, but the files need not wait. */
    @Test
    fun aLockRightAfterTheRecordLosesNoTime() {
        val a = Phone()
        a.add("IMG_first.heic")
        a.turnDriveOn(PhotoQuality.SAVER)
        a.sync()
        val one = a.add("IMG_one.heic")
        val two = a.add("clip.mp4", "video/mp4", ItemV2.MEDIA_VIDEO)
        a.sync.prepareCopies(a.vault) { true }
        val n = a.vault.manifest.sync!!.nextN
        val me = a.vault.manifest.sync!!.deviceId
        drive.files[SyncNames.log(me, n)] = byteArrayOf(1)
        val copy = a.copyOf(one)!!.id
        a.lock()
        assertEquals(RunOutcome.HELD, a.job())
        assertTrue(SyncNames.blob(copy) in drive.files && onDrive(two))
        assertFalse(onDrive(one))
        assertContentEquals(byteArrayOf(1), drive.files[SyncNames.log(me, n)], "never over another record")
    }

    // ---- A file that is gone from the phone --------------------------------------------------------

    private fun Phone.lose(item: ItemV2) = base.delete("vault/files/${SyncNames.blob(item.id)}")

    /** It can never go up, so nothing waits for it; but it is not on Drive, and nothing says it is: no count, no record, no head. */
    @Test
    fun aFileThatIsGoneHoldsNothingUpAndIsNotCalledBackedUp() {
        for (quality in listOf(PhotoQuality.SAVER, PhotoQuality.ORIGINAL)) {
            drive = Drive()
            val a = Phone()
            val lost = a.add("IMG_lost.heic")
            val clip = a.add("lost.mp4", "video/mp4", ItemV2.MEDIA_VIDEO)
            a.add("IMG_1.heic")
            a.turnDriveOn(quality)
            a.lose(lost)
            a.lose(clip)
            assertEquals(0, assertIs<VaultSyncOutcome.Synced>(a.sync()).waiting)
            assertEquals(DriveCount(1, 3), a.counted(), "$quality")
            assertEquals(listOf("IMG_1.heic"), told(a.vault).map { it.originalName }, "$quality")
            assertFalse(a.sync.owesRetry, "nothing another try could send")
            assertTrue(a.states.read().drive!!.lastSuccessAt > 0, "all there is to send is there: the count says the rest")

            // The next process finds the same, and writes nothing about it.
            val n = a.vault.manifest.sync!!.nextN
            val b = a.killed()
            val wrote = mutableListOf<String>()
            drive.before = { call, name -> if (call == "write" || call == "upload") wrote += name }
            b.sync()
            drive.before = { _, _ -> }
            assertEquals(emptyList(), wrote, "$quality")
            assertEquals(n, b.vault.manifest.sync!!.nextN)
            assertEquals(DriveCount(1, 3), b.counted())
            assertFalse(b.lock(), "nothing for the job")
            b.unlock()
            // Only now: a phone that joins is news, which the next sync writes down.
            join(b).use { other -> assertEquals(1, other.manifest.items.size) }
            b.sync()
            drive.before = { call, name -> if (call == "write" || call == "upload") wrote += name }
            b.sync()
            drive.before = { _, _ -> }
            assertEquals(emptyList(), wrote, "$quality, once the new phone is known")

            // What the owner does to it waits with it; deleted for good, all is there.
            b.vault.renameItem(clip.id, "x.mp4")
            b.add("IMG_2.heic")
            b.sync()
            assertEquals(listOf("IMG_1.heic", "IMG_2.heic"), told(b.vault).map { it.originalName }.sorted())
            b.vault.deleteForGood(listOf(lost.id, clip.id))
            b.sync()
            assertEquals(DriveCount(2, 2), b.counted())
            assertNull(b.vault.manifest.sync!!.pending)
        }
    }

    /** Without keys nothing can be left out of a record: what is not on the phone may not be in one. */
    @Test
    fun aFileThatIsGoneDoesNotStopTheJob() {
        val a = Phone()
        a.add("IMG_0.heic")
        a.turnDriveOn(PhotoQuality.SAVER)
        a.sync()
        val lost = a.add("IMG_lost.heic")
        val clip = a.add("lost.mp4", "video/mp4", ItemV2.MEDIA_VIDEO)
        val ready = a.add("IMG_ready.heic")
        val noThumb = a.add("IMG_noThumb.heic")
        a.lose(lost)
        a.lose(clip)
        a.base.delete("vault/thumbs/${SyncNames.thumb(noThumb.thumbId)}")
        a.sync.prepareCopies(a.vault) { true }
        assertTrue(a.lock())
        assertEquals(RunOutcome.SENT, a.job())
        a.unlock()
        assertEquals(DriveCount(3, 5), a.counted())
        assertTrue(SyncNames.blob(a.copyOf(ready)!!.id) in drive.files && SyncNames.blob(a.copyOf(noThumb)!!.id) in drive.files)
        assertFalse(onDrive(lost) || onDrive(clip))
    }

    /** A record that went up before its commit, of a file that is nowhere by now: a snapshot can still be written, and every later sync ends. */
    @Test
    fun aRecordOfAFileThatIsGoneSinceStopsNoLaterSync() {
        val a = Phone()
        a.add("IMG_0.heic")
        a.turnDriveOn(PhotoQuality.ORIGINAL)
        // With a head (§26.2), the sync still has something to write after its record.
        drive.files[SyncNames.KEYS] = TestVaultsV2.oldKeys(a.vault, a.setId, ms)
        a.sync()
        val lost = a.add("IMG_lost.heic")
        val me = a.vault.manifest.sync!!.deviceId
        val record = SyncNames.log(me, a.vault.manifest.sync!!.nextN)
        drive.before = { call, _ -> if (call == "write" && record in drive.files) throw DestinationException(Problem.UNREACHABLE) }
        assertNull(a.sync())
        drive.before = { _, _ -> }
        assertTrue(record in drive.files && onDrive(lost))
        a.lose(lost)
        drive.files.remove(SyncNames.blob(lost.id))
        drive.files.remove(SyncNames.snap(me))
        assertIs<VaultSyncOutcome.Synced>(a.sync())
        assertEquals(DriveCount(1, 2), a.counted())
        a.add("IMG_1.heic")
        assertIs<VaultSyncOutcome.Synced>(a.sync())
        assertEquals(DriveCount(2, 3), a.counted())
    }

    /** Rule 5: a lock lists no folder, whoever has looked before it or not; and what is ready goes all the same. */
    @Test
    fun aLockListsNoFolder() {
        val inner = MemoryFileSystem()
        var listed = 0
        val a = Phone(inner, fs = object : VaultFileSystem by inner {
            override fun list(path: String): List<String> { listed++; return inner.list(path) }
        })
        a.turnDriveOn(PhotoQuality.ORIGINAL)
        a.sync()
        a.lock()
        a.unlock()
        val item = a.add()
        assertNull(a.vault.driveFiles, "nobody has looked")
        listed = 0
        val box = assertNotNull(a.sets.outboxAtLock(a.vault))
        assertEquals(0, listed)
        a.vault.lock()
        assertTrue(box())
        a.sets.locked(a.vault)
        assertEquals(RunOutcome.SENT, a.job())
        assertTrue(onDrive(item))
    }

    /** A folder that cannot be listed looks empty: its files are not taken for gone. */
    @Test
    fun aFolderThatCannotBeListedLosesNothing() {
        val inner = MemoryFileSystem()
        var broken = false
        val a = Phone(inner, fs = object : VaultFileSystem by inner {
            override fun list(path: String): List<String> = if (broken) emptyList() else inner.list(path)
        })
        repeat(3) { a.add("IMG_$it.heic") }
        a.turnDriveOn(PhotoQuality.SAVER)
        broken = true
        assertEquals(0, a.vault.lookForFiles().lost.size)
        assertEquals(0, assertIs<VaultSyncOutcome.Synced>(a.sync()).lost)
        assertEquals(DriveCount(3, 3), a.counted())
    }

    // ---- Nothing moves -----------------------------------------------------------------------------

    /** On a full phone a sync that moves nothing is no progress, or the next one follows 5 s later for ever, each with a full decode. */
    @Test
    fun aFullPhoneIsNotTriedAgainAndAgain() {
        val a = Phone()
        repeat(3) { a.add("IMG_$it.heic") }
        a.turnDriveOn(PhotoQuality.SAVER)
        a.sync.prepareCopies(a.vault, limit = 1) { true }
        a.sync.prepareCopies(a.vault, limit = 1) { true }
        a.base.usable = 1_000_000
        assertEquals(1, assertIs<VaultSyncOutcome.Synced>(a.sync()).waiting)
        assertTrue(a.sync.gotOn, "two were ready")
        made.clear()
        repeat(5) {
            assertEquals(1, assertIs<VaultSyncOutcome.Synced>(a.sync()).waiting)
            assertFalse(a.sync.gotOn)
        }
        assertEquals(0, made.size, "decoded for nothing")
        // Room for the margin, not for the copy: found out once.
        a.base.usable = COPY_SPACE_LEFT + 100
        repeat(5) { a.sync() }
        assertEquals(1, made.size)
        a.base.usable = Long.MAX_VALUE
        a.sync()
        assertEquals(DriveCount(3, 3), a.counted())
    }

    // ---- Never more than is named --------------------------------------------------------------------

    /** A capture of the locked camera is no part of any backup until the open vault has taken it in. */
    @Test
    fun aCaptureNotTakenInYetIsNotCounted() {
        val a = Phone()
        a.add()
        a.turnDriveOn(PhotoQuality.SAVER)
        a.sync()
        val two = a.add("IMG_2.heic")
        a.sync()
        assertEquals(DriveCount(2, 2), a.counted())
        a.vault.change {
            a.vault.commitIndex(
                a.vault.manifest.copy(
                    generation = a.vault.manifest.generation + 1,
                    items = a.vault.manifest.items.map { if (it.id == two.id) it.copy(pendingFold = com.cairnlabs.core.crypto.SecretBytes.of(ByteArray(ItemV2.PENDING_FOLD_BYTES) { 3 })) else it },
                ),
                recordSync = false,
            )
        }
        assertEquals(DriveCount(1, 2), a.counted())
        assertEquals(1, a.vault.itemsRecorded())
    }

    /** The head there names what an earlier run knew; the files of a newer one count once its own head is there. */
    @Test
    fun theJobCountsNothingAnOldHeadDoesNotName() {
        val a = Phone()
        a.add("IMG_0.heic")
        a.turnDriveOn(PhotoQuality.ORIGINAL)
        a.lock()
        assertEquals(RunOutcome.DONE, a.job())
        a.unlock()
        // No sync: the set stays one of the keyless run's.
        repeat(20) { a.add("IMG_new_$it.heic") }
        a.lock()
        val from = drive.uploads.size
        assertEquals(RunOutcome.STOPPED, a.job(stop = { drive.uploads.size - from >= 24 }))
        assertEquals(1, a.states.read().drive!!.itemsThere)
        assertEquals(RunOutcome.DONE, a.job())
        assertEquals(21, a.states.read().drive!!.itemsThere)
    }

    /** At Original, the first push: a head is there, but nobody can say that it names what was added since. */
    @Test
    fun aFirstPushCountsNothingBeforeItsRecord() {
        val a = Phone()
        repeat(4) { a.add("IMG_$it.heic") }
        a.turnDriveOn(PhotoQuality.ORIGINAL)
        a.sets.sealNow(a.vault)
        a.lock()
        assertEquals(RunOutcome.STOPPED, a.job(stop = { drive.uploads.size >= 4 }))
        assertEquals(2, a.states.read().drive!!.itemsThere)
        a.unlock()
        repeat(20) { a.add("IMG_new_$it.heic") }
        val from = drive.uploads.size
        drive.before = { call, _ -> if (call == "upload" && drive.uploads.size - from >= 40) throw DestinationException(Problem.UNREACHABLE) }
        assertNull(a.sync())
        assertEquals(DriveCount(2, 24), a.counted())
        drive.before = { _, _ -> }
        a.sync()
        assertEquals(DriveCount(24, 24), a.counted())
    }
}
