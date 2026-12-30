package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.auto.AutoBackupStateStore
import com.cairnlabs.core.backup.auto.BackupRun
import com.cairnlabs.core.backup.auto.DestinationKind
import com.cairnlabs.core.backup.auto.DeviceSync
import com.cairnlabs.core.backup.auto.DriveDestinationState
import com.cairnlabs.core.backup.auto.LocalPieces
import com.cairnlabs.core.backup.auto.PhoneConditions
import com.cairnlabs.core.backup.auto.RunOutcome
import com.cairnlabs.core.backup.auto.syncRetryDelay
import com.cairnlabs.core.backup.set.BackupDestination
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * P36.18: a first backup of a real library, with the app open for a minute or three a few times a day. Time is counted, not
 * waited for: a request, a decode and a long video cost what they do on a phone. The copies made ahead run beside an upload,
 * as on the phone, one decode at a time.
 */
class BackupMovesTest {
    private var ms = 1_765_000_000_000L
    private val now = { ms }

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private inner class World(
        val quality: PhotoQuality,
        photos: Int,
        videos: Int,
        /** False: Android holds back every job, as for an app it lets sleep. */
        val jobs: Boolean = true,
        /** A request fails this long after each opening; 0: none does. */
        val failsAfterMs: Long = 0,
        /** Less than that is free for copies made ahead of a sync. */
        val roomAhead: Boolean = true,
        val openMs: (Int) -> Long,
    ) {
        val files = LinkedHashMap<String, Long>()
        val base = MemoryFileSystem()
        val noBackup = MemoryFileSystem()
        val bundles = BackupSetStore(noBackup)
        val states = AutoBackupStateStore(noBackup)
        val sets = BackupSets(bundles, now, VaultCrypto::randomBytes)
        var vault = TestVaultsV2.create(base).also { it.syncClock = now }
        val slow = HashSet<String>()
        var lockAt = 0L
        var open = true
        var credit = 0L
        var ahead = false
        var originals = 0
        var failAt = 0L
        val photoBlobs = HashSet<String>()
        val periods = mutableListOf<String>()

        /** Time goes by. [beside]: another thread could be making copies meanwhile. */
        fun tick(cost: Long, beside: Boolean) {
            ms += cost
            if (open && ms >= lockAt) lock()
            if (!beside || !open || quality == PhotoQuality.ORIGINAL) return
            credit += cost
            while (roomAhead && open && credit >= DECODE) {
                credit -= DECODE
                ahead = true
                val made = sync.prepareCopies(vault, limit = 1) { true }
                ahead = false
                if (made == 0) { credit = 0; break }
            }
        }

        val maker = PhotoJpegMaker { _, _, _, _, _ ->
            if (!ahead) tick(DECODE, beside = false)
            EditedPhoto(ByteArray(300), null, 2048, 1536)
        }

        val drive = object : SyncStore {
            private fun ask(name: String, cost: Long = REQUEST) {
                tick(cost, beside = true)
                if (open && failAt in 1..ms) {
                    failAt = 0
                    throw DestinationException(Problem.UNREACHABLE)
                }
            }
            val bytes = HashMap<String, ByteArray>()
            override fun list(): Map<String, Long> { ask(""); return files.toMap() }
            override fun isThere(name: String): Boolean { ask(name); return name in files }
            override fun read(name: String): ByteArray { ask(name); return bytes.getValue(name).copyOf() }
            override fun readRange(name: String, from: Long, toInclusive: Long): ByteArray { ask(name); return bytes.getValue(name).let { it.copyOfRange(from.toInt(), minOf(it.size, toInclusive.toInt() + 1)) } }
            override fun write(name: String, bytes: ByteArray) { ask(name, 2 * REQUEST); this.bytes[name] = bytes.copyOf(); files[name] = bytes.size.toLong() }
            override fun upload(name: String, source: RandomAccessSource) {
                ask(name, 2 * REQUEST + if (name in slow) VIDEO else 0)
                if (quality != PhotoQuality.ORIGINAL && name in photoBlobs) originals++
                bytes[name] = ByteArray(source.size.toInt()).also { source.readFully(0, it, 0, it.size) }
                files[name] = source.size
            }
            override fun delete(name: String) { ask(name); files.remove(name); bytes.remove(name) }
        }

        val sync = DeviceSync(
            sets, states, { _, _, goOn -> if (goOn()) drive else null }, { SyncDevice("A", SyncDevice.ANDROID, 0, 0) }, now, copies = maker,
            network = { PhoneConditions(connected = true, unmetered = true, batteryLow = false) },
        )

        init {
            repeat(photos + videos) { i ->
                ms += 1000
                val video = videos > 0 && i % ((photos + videos) / videos) == 0
                val item = vault.addItem(
                    NewItemV2(if (video) ItemV2.MEDIA_VIDEO else ItemV2.MEDIA_PHOTO, if (video) "video/mp4" else "image/jpeg", createdAt = 1, addedAt = ms, width = 4000, height = 3000, originalName = "$i"),
                    TestVaultsV2.source(TestVaultsV2.content(400, seed = i)), TestVaultsV2.content(20),
                )
                (if (video) slow else photoBlobs) += SyncNames.blob(item.id)
            }
            sets.startSet(vault)
            states.update { it.copy(drive = DriveDestinationState("a@b.c", qualityAsked = true, qualityToApply = quality.level, bySyncOnly = quality != PhotoQuality.ORIGINAL)) }
            sync.applyChoice(vault)
        }

        private fun lock() {
            open = false
            val task = sets.sealAtLock(vault)
            val box = sets.outboxAtLock(vault)
            vault.lock()
            task?.invoke()
            box?.invoke()
            sets.locked(vault)
        }

        private fun job(): RunOutcome = BackupRun(
            DestinationKind.DRIVE, bundles, states, { s, _, _ -> if (s.drive == null) null else V1() }, LocalPieces(base)::open,
            openSet = { _, _, _ -> drive }, vaultIsOpen = { false }, now = now,
        ).run({ false }) { _, _ -> }

        private inner class V1 : BackupDestination {
            override fun list(): Set<String> = drive.list().keys
            override fun put(name: String, piece: RandomAccessSource) = drive.upload(name, piece)
            override fun putHead(head: RandomAccessSource) = drive.write(SyncNames.HEAD, ByteArray(head.size.toInt()).also { head.readFully(0, it, 0, it.size) })
            override fun delete(name: String) = drive.delete(name)
        }

        /** How many items a record on Drive names, with their file there. */
        fun named(): Int = vault.manifest.sync?.let { s ->
            val unsent = s.unsentItems()
            val copies = vault.manifest.driveCopies()
            vault.manifest.items.count { it.id !in unsent && SyncNames.blob(copies[it.id]?.id ?: it.id) in files }
        } ?: 0

        val done get() = states.read().drive!!.lastSuccessAt > 0

        /** Opens and closes the app until the whole library is there. Returns how many times that took. */
        fun run(most: Int = 60): Int {
            var n = 0
            while (!done && n < most) {
                val start = ms
                lockAt = ms + openMs(n)
                failAt = if (failsAfterMs > 0) ms + failsAfterMs else 0
                if (n > 0) {
                    vault = TestVaultsV2.open(base).also { it.syncClock = now }
                    sets.afterUnlock(vault)
                }
                open = true
                credit = 0
                sync.run(vault)
                val syncMs = ms - start
                var tries = 0
                // As the app does: the sync goes again a while after it left something.
                while (open && sync.owesRetry) {
                    if (sync.gotOn) tries = 0
                    val at = ms + syncRetryDelay(tries++)
                    while (open && ms < at) tick(1_000, beside = true)
                    if (open) sync.run(vault)
                }
                while (open) tick(DECODE, beside = true)
                val d = states.read().drive!!
                val outcome = if (done || !jobs) null else job()
                n++
                assertTrue(d.itemsThere <= named(), "says ${d.itemsThere} of ${named()}")
                if (quality != PhotoQuality.ORIGINAL && n == 2) assertTrue(d.itemsThere > 0, "still as if nothing were there")
                periods += "$n: open ${(lockAt - start) / 1000} s, sync ran ${syncMs / 1000} s, on Drive ${named()}, state says ${d.itemsThere}, job $outcome, blobs ${files.keys.count { it.endsWith(".blob") }}"
                ms += 3 * 3_600_000L
            }
            return n
        }
    }

    /** [most]: the openings it may take. */
    private fun trace(name: String, w: World, most: Int) {
        val n = w.run()
        println("TRACE $name: $n periods, done ${w.done}")
        w.periods.forEach { println("TRACE   $it") }
        assertEquals(0, w.originals, "an original on Drive")
        assertTrue(w.done && n <= most, "$name: $n openings, done ${w.done}")
    }

    private val minutes: (Int) -> Long = { listOf(60_000L, 120_000L, 180_000L)[it % 3] }

    @Test
    fun aFirstBackupAtSaver() { trace("saver", World(PhotoQuality.SAVER, PHOTOS, VIDEOS, openMs = minutes), most = 4) }

    @Test
    fun aFirstBackupAtSaverWithNoJobs() { trace("saver, no jobs", World(PhotoQuality.SAVER, PHOTOS, VIDEOS, jobs = false, openMs = minutes), most = 6) }

    @Test
    fun aFirstBackupAtSaverWithALostRequestEachTime() { trace("saver, a request lost", World(PhotoQuality.SAVER, PHOTOS, VIDEOS, failsAfterMs = 10_000, openMs = minutes), most = 4) }

    @Test
    fun aFirstBackupAtSaverWithNoJobsAndALostRequest() { trace("saver, no jobs, a request lost", World(PhotoQuality.SAVER, PHOTOS, VIDEOS, jobs = false, failsAfterMs = 10_000, openMs = minutes), most = 7) }

    @Test
    fun aFirstBackupAtSaverOnAFullerPhoneWithALostRequest() { trace("saver, no room ahead, a request lost", World(PhotoQuality.SAVER, PHOTOS, VIDEOS, failsAfterMs = 10_000, roomAhead = false, openMs = minutes), most = 8) }

    @Test
    fun aFirstBackupAtOriginal() { trace("original", World(PhotoQuality.ORIGINAL, PHOTOS, VIDEOS, openMs = minutes), most = 1) }

    private companion object {
        /** A fifth of the 1,200 photos and 40 videos the numbers of P36.18 are from, to keep this quick. */
        const val PHOTOS = 240
        const val VIDEOS = 8
        const val REQUEST = 300L
        const val DECODE = 900L
        const val VIDEO = 20_000L
    }
}
