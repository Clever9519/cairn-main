package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.ChosenFiles
import com.cairnlabs.core.backup.WhatKind
import com.cairnlabs.core.backup.WhatPeriod
import com.cairnlabs.core.backup.auto.AutoBackupModel
import com.cairnlabs.core.backup.auto.AutoBackupPlatform
import com.cairnlabs.core.backup.auto.AutoBackupState
import com.cairnlabs.core.backup.auto.AutoBackupStateStore
import com.cairnlabs.core.backup.auto.BackupRun
import com.cairnlabs.core.backup.auto.DestinationKind
import com.cairnlabs.core.backup.auto.DeviceSync
import com.cairnlabs.core.backup.auto.DownloadQueue
import com.cairnlabs.core.backup.auto.DriveDeleteAnswer
import com.cairnlabs.core.backup.auto.DriveDestinationState
import com.cairnlabs.core.backup.auto.FolderDestinationState
import com.cairnlabs.core.backup.auto.FolderHolds
import com.cairnlabs.core.backup.auto.LocalPieces
import com.cairnlabs.core.backup.auto.LockedFetch
import com.cairnlabs.core.backup.auto.LockedQueue
import com.cairnlabs.core.backup.auto.LookEnd
import com.cairnlabs.core.backup.auto.OutboxEnd
import com.cairnlabs.core.backup.auto.OutboxRun
import com.cairnlabs.core.backup.auto.PickedFolder
import com.cairnlabs.core.backup.auto.RemovedPhones
import com.cairnlabs.core.backup.auto.RunOutcome
import com.cairnlabs.core.backup.set.ArrivingFiles
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.LockedLists
import com.cairnlabs.core.backup.set.Outbox
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.backup.set.SetStatus
import com.cairnlabs.core.backup.set.Wanted
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHeader
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.ContainerContext
import com.cairnlabs.core.format.v2.ContainerV2Reader
import com.cairnlabs.core.format.v2.DamagedV2Exception
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.KeyRegionOpener
import com.cairnlabs.core.format.v2.OpenedBackupSet
import com.cairnlabs.core.format.v2.OpenedBackupV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.format.v2.SyncOp
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.sync.AskedMeanwhile
import com.cairnlabs.core.sync.LocalPieces as SyncPieces
import com.cairnlabs.core.sync.PullResult
import com.cairnlabs.core.sync.SetSync
import com.cairnlabs.core.sync.SyncKeys
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore
import com.cairnlabs.core.sync.UntilAsked
import java.util.IdentityHashMap
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFailsWith

/**
 * docs/DESIGN_CLOUD_1.md, part I: phones of one vault do what an owner can do, in any order, with a stop anywhere and with another
 * phone in the middle of it, and after every step every file is still to be had. Two phones start out in one set, a third joins;
 * a made-up Google Drive with two accounts.
 *
 * A failure names its seed and the last actions. `-Pvault.longRandom=<n>` runs n seeds that nobody ran before,
 * `-Pvault.longRandom=seed:<seed>+<seed>` those again.
 *
 * Everything goes the way the app goes: [DeviceSync] and [FolderHolds] for files that leave and come back, [AutoBackupModel] for a
 * folder that is let go of, [BackupRun] for the folder's run. The first phone may have a folder too.
 */
class BackupOnlyRandomTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun noFileIsEverLost() = run(cloud = false, SEEDS, MUST_HAPPEN)

    /**
     * docs/DESIGN_CLOUD_2.md, part B: the same with the switch on. Other phones' files go on the list, a job fetches lists while the vault is locked, and
     * the vault opens without network. The job is the app's own, [OutboxRun] and then [LockedFetch], from what the lock sealed: `seen`, `info` and the files to remove too.
     */
    @Test
    fun noFileIsEverLostWithCloudItems() = run(cloud = true, CLOUD_SEEDS, CLOUD_MUST_HAPPEN)

    private fun run(cloud: Boolean, first: Int, must: List<String>) = runSeeds("BackupOnlyRandomTest", cloud, first, must)

    private companion object {
        const val SEEDS = 12
        const val CLOUD_SEEDS = 24
        val MUST_HAPPEN = listOf("freed", "brought back", "freed a copy", "kept", "let through", "stopped", "died", "in between", "joined", "removed", "locked upload", "missing on the other account", "old app",
            "folder run", "freed to a folder", "back from a folder", "folder refused", "folder off", "drive off", "delete refused", "deleted on Drive", "drive on",
            "repaired", "lost its index", "backup file", "left out of a file", "30 days pass")
        val CLOUD_MUST_HAPPEN = listOf("fetched the lists", "opened without network", "listed, never here", "taken as sent", "freed", "brought back", "stopped", "died", "in between", "joined", "joined with a choice", "30 days pass")
    }
}

/** Beside [BackupOnlyRandomTest], and by the same rules: `-Pvault.longRandom` counts for both. */
class RemovedPhoneBackupOnlyRandomTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    /**
     * Step 4 of cloud storage: phones are removed more often, and where such a phone backs up on the other account the owner answers in every way: shares the backup with it, keeps
     * it removed, or leaves the question. In [BackupOnlyRandomTest] the owner always keeps it removed. (Owner's yes to an owner who answers, 2026-12-27.)
     * Since 2026-12-28 both also check that nothing crosses while the question is open ([World.mustWait]), that nothing runs out then, and that after "Share" the deletes from
     * before it count on both phones ([World.mustGo]).
     */
    @Test
    fun noFileIsEverLostWhateverTheOwnerSaysOfARemovedPhone() = run(cloud = false, SHARE_SEEDS, SHARE_MUST_HAPPEN, shares = true)

    @Test
    fun noFileIsEverLostWhateverTheOwnerSaysOfARemovedPhoneWithCloudItems() = run(cloud = true, SHARE_SEEDS, SHARE_MUST_HAPPEN, shares = true)

    private fun run(cloud: Boolean, first: Int, must: List<String>, shares: Boolean) = runSeeds("RemovedPhoneBackupOnlyRandomTest", cloud, first, must, shares)

    private companion object {
        const val SHARE_SEEDS = 14
        val SHARE_MUST_HAPPEN = listOf("removed", "asked about a removed phone", "shared with a removed phone", "kept it removed", "left the question", "stopped", "died", "in between",
            "waited for the answer", "a job waited for the answer", "nothing ran out while asked", "a delete from before Share")
    }
}

private const val ACTIONS = 150

private fun runSeeds(name: String, cloud: Boolean, first: Int, must: List<String>, shares: Boolean = false) {
    val more = System.getProperty("vault.longRandom")
    val seeds = when {
        more == null -> List(first) { it + 1 }
        more.startsWith("seed:") -> more.substringAfter(':').split('+').map { it.toInt() }
        else -> List(more.toInt()) { Random.nextInt(1_000, Int.MAX_VALUE) }
    }
    val started = System.currentTimeMillis()
    val done = HashMap<String, Int>()
    val failures = mutableListOf<AssertionError>()
    for (seed in seeds) {
        val world = World(seed, cloud, shares)
        try {
            world.run(ACTIONS)
        } catch (e: Throwable) {
            failures += AssertionError("seed $seed, action ${world.count}: ${e.message}\n  ${world.log.takeLast(200).joinToString("\n  ")}", e)
        } finally {
            world.close()
        }
        for ((what, n) in world.did) done[what] = (done[what] ?: 0) + n
    }
    println("$name${if (cloud) ", cloud items" else ""}${if (shares) ", any answer" else ""}: ${seeds.size} seeds in ${System.currentTimeMillis() - started} ms: ${done.toSortedMap()}")
    if (failures.isNotEmpty()) throw AssertionError("${failures.size} of ${seeds.size} seeds failed: ${failures.joinToString("\n\n") { it.message.orEmpty() }}", failures[0])
    if (more == null) for (what in must) if ((done[what] ?: 0) == 0) throw AssertionError("no seed did this: $what, only $done")
}

private class World(seed: Int, private val cloud: Boolean = false, private val shares: Boolean = false) : AutoCloseable {

    val log = mutableListOf<String>()
    val did = HashMap<String, Int>()
    var count = 0

    private val random = Random(seed)

    /** What the owner says of a removed phone. Of its own, so that the seeds from before that question go on as they went. */
    private val says = Random(seed + 2)

    /** While all settle no question is left open. */
    private var settles = false

    /** Ids and keys too, or a seed would not show the same thing twice. */
    private val bytes: (Int) -> ByteArray = Random(seed + 1).let { r -> { n -> r.nextBytes(n) } }
    private val setId = ObjectId.of(ByteArray(16) { (it + 50).toByte() })
    /** With the switch on: up to which size a file comes by itself. Every file here is small, so half of the seeds have none that does. */
    private val small = if (seed % 2 == 0) SetSync.SMALL_FILE_BYTES else 0L
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private val drives = linkedMapOf("a@example.com" to TestDrive(), "b@example.com" to TestDrive())
    private val home = drives.keys.first()
    private val phones = mutableListOf<Phone>()

    /** Every item ever added, with its bytes; that of its smaller copy follows from its id. */
    private val contents = HashMap<ObjectId, ByteArray>()

    /** Deleted for good by the owner on some phone: it need not be anywhere any more. */
    private val deleted = HashSet<ObjectId>()

    /** Only a phone that was removed knew of it, and then its set was deleted. */
    private val mayBeGone = HashSet<ObjectId>()

    /** Those of [deleted] that may be back all the same: kept, or changed on another phone at about the same time. */
    private val mayReturn = HashSet<ObjectId>()

    /** What each phone changed since all phones last agreed, and the phones that put all of their items anew. */
    private val touched = HashMap<ObjectId, MutableSet<Phone>>()
    private val touchedAll = HashSet<Phone>()

    /**
     * Those the owner may have left in Recently deleted: 30 days empty it, and then they are gone by the owner's own doing. Taken off only
     * once a phone of the set took one out again and nothing cut that short: that one has to stay. When what a phone did may
     * never be heard of (it was removed, or lost its index) every one that was ever in there is back in here.
     */
    private val binned = HashSet<ObjectId>()
    private val everBinned = HashSet<ObjectId>()

    /**
     * Freed to Drive by a phone that was removed, or turned Drive off (seed 1572747816), before the others heard of the photo, and that then lost
     * its index: no list names it any more. The names of its file, which has to be on Drive, whole, all the same. Not settled yet: nothing in the app finds it there.
     */
    private val leftOnDrive = HashMap<ObjectId, Set<ObjectId>>()

    /** What the step at hand added on a phone, and took into or out of Recently deleted: a stop may undo it. */
    private val addedNow = HashSet<Pair<Phone, ObjectId>>()
    private val movedNow = HashSet<ObjectId>()

    /** Pieces found whole, by the very array that is on Drive. */
    private val whole = IdentityHashMap<ByteArray, ObjectId>()

    private fun did(what: String) { did[what] = (did[what] ?: 0) + 1 }
    private fun chance(percent: Int) = random.nextInt(100) < percent
    private fun fail(message: String): Nothing = throw AssertionError(message)

    private fun copyOf(id: ObjectId) = ByteArray(150) { (id.toByteArray()[it % 16] + it).toByte() }
    private val maker = PhotoJpegMaker { _, item, _, _, _ -> EditedPhoto(copyOf(item.id), null, 2048, 1536) }

    /** A set as an app before P35 read and wrote it: it has no use for a `seen` of version 3, and does not list again before it removes. */
    private inner class OldApp(private val p: Phone, private val on: SyncStore) : SyncStore by on {
        private var listing: Map<String, Long>? = null
        private var readSeen = false
        override fun list() = listing?.takeIf { readSeen } ?: on.list().also { listing = it }
        override fun read(name: String): ByteArray = on.read(name).also { if (name.endsWith("/seen") && name != SyncNames.seen(p.me)) readSeen = true }
            .let { if (name.endsWith("/seen") && it[4].toInt() != 1) ByteArray(it.size) else it }
        override fun write(name: String, bytes: ByteArray) = on.write(name, if (name == SyncNames.info(p.me)) asOld(bytes) else bytes)
        private fun asOld(bytes: ByteArray): ByteArray = with(p.vault) {
            val (n, d) = DeviceRecordV1.openInfo(bytes, keys.syncKey, vaultId, area, p.me)
            DeviceRecordV1.sealInfo(d.copy(knowsBackupOnly = false, reliesOn = 0), keys.syncKey, vaultId, area, p.me, n)
        }
    }

    private inner class Phone(val name: String, var disk: MemoryFileSystem) {
        lateinit var fs: CrashingFileSystem
        lateinit var vault: UnlockedVaultV2
        var account = home
        var old = false

        /** What the app keeps beside the vault, on the same disk, and its parts. */
        lateinit var states: AutoBackupStateStore
        lateinit var sets: BackupSets
        lateinit var bundles: BackupSetStore
        lateinit var ofDrive: DeviceSync
        lateinit var ofFolder: FolderHolds
        lateinit var lists: LockedLists
        lateinit var arriving: ArrivingFiles

        /**
         * The items whose files left this very phone. One it has only ever heard of may be on its list too: nothing was destroyed for that, so no
         * proof and no note came first (§8.4), and its set may still go. Whoever has the file sends it again.
         */
        val freedHere = HashSet<ObjectId>()
        fun mustStay(id: ObjectId) = !cloud || id in freedHere
        val driveIsOn get() = states.read().drive?.deleting == false
        val folder get() = states.read().folder?.treeUri

        /** The folders the owner has chosen so far, and in each this vault's sets. */
        val trees = LinkedHashMap<String, LinkedHashMap<String, TestFolder>>()
        fun setIn(tree: String, setId: ObjectId) = trees.getOrPut(tree) { LinkedHashMap() }.getOrPut(setId.toHex()) { TestFolder() }

        /** Another phone removed it, whether it knows or not: what it deletes from now on is its own business. */
        var removed = false

        /** Step 4: the accounts it was removed on. On the other one it is in the set until the owner says so there. */
        val removedOn = HashSet<String>()

        /** Items whose file a sync brought as another item's smaller copy (a repair made one of it), since this unlock. */
        val cameAsAnother = HashSet<ObjectId>()

        /** Joined again on one account, it has no note yet on the other, where it was removed: nobody waits for it there (reported). */
        var joinedAgain = false
        fun hasNoNoteOn(account: String) = account in removedOn || SyncNames.revoked(me) in drives.getValue(account).files || joinedAgain && SyncNames.info(me) !in drives.getValue(account).files

        /**
         * Items this phone heard of from a record that is younger than the listing of the same sync, their files too: the next
         * sync that ends, with an account that has the file, brings it. Only ones that were new to it, so never one that it freed.
         */
        fun isLate(id: ObjectId) = (id !in had || id in lateBefore) && (!ended || SyncNames.blob(vault.manifest.sync!!.meta.item(id)?.driveCopy?.id ?: id) !in there)
        /** §26.7: the phones that this one's owner removed elsewhere, by its index, and that back up on [account] too, where nobody removed them. By what is there, not by what the app says. */
        fun openQuestion(): Set<ObjectId> {
            val s = vault.activeSync ?: return emptySet()
            val there = drive.files.keys
            if (SyncNames.revoked(me) in there || there.any { SyncNames.parse(it).let { n -> n is SyncNames.Revoke && n.target == me } }) return emptySet()
            return s.revoked.map { it.deviceId }.filterTo(HashSet()) { id ->
                id != me && there.any { SyncNames.deviceFolder(it) == id } && there.none { SyncNames.parse(it).let { n -> n is SyncNames.Revoke && n.target == id } }
            }
        }

        /** [openQuestion] as the last lock found it, for the job. */
        var openAtLock = emptySet<ObjectId>()
            private set

        /** Its last look found the question open, and its owner has not answered since. */
        var isAsked = false

        /** As [DeviceSync] does after a look: for a repair without the index, for the job and for the next unlock. */
        private fun notes(asks: Boolean) {
            isAsked = asks
            val s = vault.activeSync ?: return
            states.update { it.copy(removed = RemovedPhones(s.revoked.filter { m -> m.deviceId != me }.associate { m -> m.deviceId.toHex() to m.upto }, if (asks) account else "")) }
        }

        fun recallsRemoved() = vault.rememberRemoved(states.read().removed.phones.mapKeys { (hex, _) -> ObjectId.of(ByteArray(16) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }) })

        fun shown() = items.associate { it.id to it.deletedAt }

        /** What it deleted, and took into or out of Recently deleted, since the owner said "Share" of it on one account while it was removed on the other. Null: nobody did. */
        var sinceShare: HashSet<ObjectId>? = null

        private var had = emptySet<ObjectId>()
        private var lateBefore = emptySet<ObjectId>()
        private var there = emptySet<String>()
        private var ended = true

        fun forgetOutbox() { outbox = null }

        fun joined() { had = items.mapTo(HashSet()) { it.id } }
        private var frozen: MemoryFileSystem? = null
        private var outbox: Outbox? = null
        val drive get() = drives.getValue(account)
        val store: SyncStore get() = if (old) OldApp(this, drive) else drive
        val me get() = vault.manifest.sync!!.deviceId
        val device get() = SyncDevice(name, SyncDevice.ANDROID, 0, 0)
        val inSet get() = vault.activeSync != null
        val items get() = vault.manifest.items
        fun listed() = vault.manifest.listedItems()

        /** It died at a file, and what is on the disk since then never happened. */
        val isGone get() = frozen != null

        fun open() {
            fs = CrashingFileSystem(disk, null) { frozen = disk.copy(); throw SimulatedCrash() }
            VaultStoreV2(fs, bytes).launchSweep()
            states = AutoBackupStateStore(fs)
            bundles = BackupSetStore(fs)
            sets = BackupSets(bundles, now, bytes, folderNow = { folder }, driveNow = { driveIsOn }, asksNow = { states.read().mayHaveToAsk(it) })
            lists = LockedLists(fs)
            arriving = ArrivingFiles(fs)
            ofDrive = DeviceSync(sets, states, { _, _, goOn -> if (goOn()) store else null }, { device }, now, lists = lists, cloudItems = cloud, smallFiles = small)
            ofFolder = FolderHolds(sets, states) { tree, id -> setIn(tree, ObjectId.of(id)) }
            vault = VaultStoreV2(fs, bytes).unlock(TestVaultsV2.pin, TestVaultsV2.hardware)
            opened()
        }

        fun opened() {
            vault.syncClock = now
            sets.afterUnlock(vault)
            vault.goesOnFrom(outbox)
            // As [BackupSets.afterUnlock]: what the last lock left is not to go any more.
            if (cloud) bundles.takeBackNotes(setId.toByteArray())?.let { vault.lookFromNotes(it, account) }
            vault.sweepOrphans()
            cameAsAnother.clear()
        }

        /** The app is gone; what is on the disk is what was there at that moment. */
        fun die() {
            runCatching { vault.lock() }
            disk = frozen ?: disk.copy()
            frozen = null
            try {
                open()
            } catch (e: Exception) {
                // It died in the middle of a repair: the vault asks for the words again.
                if (!repairing) throw e
                TestVaultsV2.phrase().use { words -> VaultStoreV2(fs, bytes).repairWithPhrase(words, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms, dropUnreadable = false, cloudItems = cloud) }
                    .also { mayReturn += it.adoptedItems }.vault.lock()
                open()
            }
            repairing = false
            // What was chosen last may not have reached the disk.
            states.read().drive?.let { account = it.account }
            // Nor a delete that died before its save.
            for (item in items) if (item.id in deleted) mayReturn += item.id
            // Nor what it took out of Recently deleted.
            for (item in items) if (item.id in movedNow && item.deletedAt != 0L) binned += item.id
            // An add that never reached the disk never was.
            for ((p, id) in addedNow) if (p === this && items.none { it.id == id } && !disk.exists(vault.paths.blob(id))) contents -= id
        }

        /** Its index or header may be from half a repair. */
        var repairing = false

        /** Its sync runs now, and nothing else of it can: the app has one turn at Drive at a time. */
        var syncs = false
            private set

        fun sync() {
            if (!inSet || !driveIsOn) return
            val quality = vault.manifest.sync!!.meta.quality
            lateBefore = items.map { it.id }.filterTo(HashSet()) { isLate(it) && !disk.exists(vault.paths.blob(it)) }
            had = items.mapTo(HashSet()) { it.id }
            there = drive.files.keys.toSet()
            ended = false
            val at = ms
            val queued = if (cloud) bundles.readWanted()?.takeIf { it.isOf(setId, account) }?.names.orEmpty().toHashSet() else emptySet()
            syncs = true
            val r = try {
                mustWait(this, "sync") { mine ->
                    vault.syncWithSet(mine, device, now, maker, onQuality = { outbox = null }, place = account, cloudItems = cloud, smallFiles = small, later = { it in queued })
                }
            } finally {
                syncs = false
            }
            notes(asks = r is VaultSyncOutcome.AsksFirst)
            // Another phone's choice of quality puts photos anew here.
            if (vault.manifest.sync!!.meta.quality != quality) touchAll(this)
            // Shared on the other account since, it finds out on this one.
            if (r is VaultSyncOutcome.Revoked) {
                // As in [remove]: what it did meanwhile on the account that was shared with it, and nobody had read there, is nobody's now. (Only after a "Share".)
                if (!removed) sinceShare?.let { own -> mayReturn += own.filter { it in deleted }; binned += own.filter { it in everBinned }; mustGo.keys -= own }
                mustGo.values.removeAll { it.startsWith("$name ") }
                removed = true
                removedOn += account
                if (drive.files.keys.none { SyncNames.parse(it).let { n -> n is SyncNames.Revoke && n.target == me } || it == SyncNames.revoked(me) }) fail("$name was told that it is removed, and nothing on $account says so")
            }
            if (r is VaultSyncOutcome.AsksFirst) return answers(r.about.map { it.id })
            if (r is VaultSyncOutcome.Synced && r.elsewhere > 0) did("missing on the other account")
            if (r is VaultSyncOutcome.Synced && r.missingFromBackup > 0) {
                val gone = vault.manifest.backupOnly.filter { it.place == account }.flatMap { it.items }.filter { SyncNames.blob(it.copy?.id ?: it.id) !in drive.files }.map { it.id }
                // One that was out of the set may have it on the other account still.
                val nowhere = gone.filter { id -> vault.manifest.backupOnly.none { h -> h.items.any { it.id == id && fileIn(this, h, it.copy?.id ?: id) != null } } }.filter(::mustStay)
                if (nowhere.isNotEmpty() && !removed) fail("$name: $gone, listed, are not in the backup\n${gone.joinToString("\n") { whoNames(drive, it) }}")
            }
            if (r is VaultSyncOutcome.Synced && r.oldAppSeen) log += "$count    $name stops for an older app's head"
            ended = true
            if (r is VaultSyncOutcome.Synced) sets.synced(vault, r.oldAppSeen)
            // As [DeviceSync.run] and [BackupSets.synced].
            if (cloud && r is VaultSyncOutcome.Synced) {
                bundles.dropNotes()
                lists.empty()
                sayWhatIsRead()
                lists.knows(setId, account, at, r.smallOnSet)
            }
            if (r is VaultSyncOutcome.Synced && r.lost > items.count { isLate(it.id) && !disk.exists(vault.paths.blob(it.id)) }) fail("$name: ${r.lost} items are lost")
            if (r is VaultSyncOutcome.Synced && r.askAbout.isNotEmpty()) answers(r.askAbout.map { it.id })
        }

        /** §26.7: phones that were removed on the other account back up here. The owner says the same of all of them; then the next sync goes on. */
        private fun answers(about: List<ObjectId>) {
            did("asked about a removed phone")
            val roll = if (shares) says.nextInt(100) else 0
            if (roll in 40..64 && !settles) {
                log += "$count    $name leaves the question about $about"
                did("left the question")
                return
            }
            val share = roll >= 40
            for (id in about) {
                val target = phones.firstOrNull { it.vault.manifest.sync?.deviceId == id }
                log += "$count    $name ${if (share) "shares ${this.account} with" else "keeps out of ${this.account}"} ${target ?: id}"
                if (share) {
                    // By what each knew before the answer, which must forget none of it.
                    val before = listOfNotNull(this, target).associateWith { it.vault.manifest.sync?.meta?.purged.orEmpty() }
                    vault.shareWithRemoved(id)
                    did("shared with a removed phone")
                    // A phone of the set again, with all that it did meanwhile; on the account where it was removed it has no say.
                    if (target != null) {
                        target.removed = false
                        target.joinedAgain = true
                        target.sinceShare = HashSet()
                        touchAll(target)
                        expectDeletesOnBoth(this, target, before)
                    }
                } else {
                    try {
                        vault.keepRemovedHere(store, id, now)
                    } finally {
                        if (SyncNames.revoke(me, id) in drive.files) {
                            did("kept it removed"); target?.removed = true; target?.removedOn?.add(this.account)
                            // As in [remove]: its deletes that nobody read yet are nobody's now.
                            mayReturn += deleted
                            binned += everBinned
                            mustGo.clear()
                        }
                    }
                }
            }
            sync()
            // What its owner deleted for good on this very phone is not back on it by the answer, unless somebody said something later.
            val back = items.filter { i -> mustGo[i.id]?.startsWith("$name ") == true && (vault.manifest.sync?.meta?.item(i.id)?.clocks?.maxOfOrNull { it.clock } ?: 0L) < mustGoAt.getValue(i.id) }
            if (back.isNotEmpty()) fail("$name has ${back.map { it.id }} back after its owner's answer")
        }

        private fun sayWhatIsRead() = lists.writeRead(setId, account, vault.activeSync?.seen.orEmpty().associate { it.deviceId to it.upto })

        /** The background job, after it sent: with its keys away it leaves what the lock sealed, removes what that cleared, and fetches. */
        private fun look(on: SyncStore) {
            val notes = bundles.readNotes()?.takeIf { it.isOf(setId.toByteArray(), account) } ?: return
            val pieces = drive.files.keys.count { SyncNames.PIECE.matches(it) }
            val end = LockedFetch(
                on, lists, bundles, holds = { disk.exists("vault/${if (it.endsWith(".thumb")) "thumbs" else "files"}/$it") }, stop = { false }, mayStill = { driveIsOn }, now = now,
                smallUpTo = small, outbox = { outbox }, queue = LockedQueue(bundles, arriving, { Long.MAX_VALUE }, { Long.MAX_VALUE }),
            ).look(notes, account)
            if (end == LookEnd.LOOKED) did("fetched the lists")
            if (drive.files.keys.count { SyncNames.PIECE.matches(it) } < pieces) did("removed by a job")
        }

        /** The opening: what the job sent counts as sent, and the lists it fetched are merged. Drive is not asked. */
        fun opensWithoutNetwork() {
            val quality = vault.manifest.sync!!.meta.quality
            val listedBefore = listed()
            val late = items.map { it.id }.filterTo(HashSet()) { isLate(it) && !disk.exists(vault.paths.blob(it)) }
            val before = items.mapTo(HashSet()) { it.id }
            outbox?.let { if (vault.takeSentRecord(it)) { outbox = null; did("taken as sent") } }
            val onDrive = lists.read(setId, account)?.names
            val hooks = drives.values.map { it.before }
            drives.values.forEach { d -> d.before = { call, name -> fail("$this asks Drive at its opening: $call $name") } }
            vault.waitForLists()
            val asked = isAsked && openQuestion().isNotEmpty()
            val was = shown()
            val opening = ofDrive.openFromLists(vault) {}!!
            if (asked && shown() != was) fail("$this took in ${shown().entries - was.entries} or let go of ${was.entries - shown().entries} at its opening, and its owner has not answered")
            drives.values.forEachIndexed { i, d -> d.before = hooks[i] }
            // What it heard of now, and what it was still waiting for: by the listing that it read, not by what is on Drive now.
            lateBefore = late
            if (opening.merged) {
                had = before
                there = onDrive.orEmpty().keys
                ended = true
                did("opened without network")
                if ((listed() - listedBefore).any { !freedHere.contains(it) }) did("listed, never here")
            }
            // Another phone's choice of quality puts photos anew here, and what was sealed at the old one does not go.
            if (vault.manifest.sync!!.meta.quality != quality) {
                touchAll(this)
                outbox = outbox?.let { if (it.sent) it else if (it.before > 0) it.recordBefore() else null }
            }
            // The app turns Drive off then; here the phone goes on as after a sync that found it so.
            if (opening.revoked) states.update { it.copy(drive = DriveDestinationState(account, qualityAsked = true)) }
        }

        /** The app's queue: it goes on with what is wanted, or takes everything. */
        fun downloads(all: Boolean) {
            val before = items.count { vault.hasContainer(it.id) }
            val queue = DownloadQueue.of(vault, ofDrive, bundles, arriving, states, { it() }, { it() }, smallFiles = small, on = true) ?: return
            if (all) queue.everything() else queue.opened(vault.notesAway())
            if (items.count { vault.hasContainer(it.id) } > before) did("downloaded")
        }

        /** As [BackupSets.forgetOutbox]. */
        fun letsGoOfDrive() {
            bundles.forgetOutbox()
            arriving.forget()
        }

        /** Another phone's choice of quality came outside of a sync: photos may be put anew, and what was sealed at the old one does not go. */
        fun qualityMayHaveChanged(before: Int?) {
            if (vault.manifest.sync?.meta?.quality == before) return
            touchAll(this)
            outbox = outbox?.let { if (it.sent) it else if (it.before > 0) it.recordBefore() else null }
        }

        fun goTo(other: String) {
            if (cloud) letsGoOfDrive()
            account = other
            states.update { it.copy(drive = DriveDestinationState(other, qualityAsked = true)) }
            outbox = null
            vault.forgetWhatDriveHolds()
            isAsked = false
            touchAll(this)
        }

        /** Locks, lets the job without keys send what it can, unless something keeps it from that ([sends]), and with the switch on look at the set; then unlocks. */
        fun lockedUpload(sends: Boolean = true) {
            val box = vault.sealOutbox(outbox, bytes)
            val notes = if (cloud && driveIsOn && !old) vault.sealNotes(outbox, box, account, needsSync = false, ms, bytes) else null
            val task = sets.sealAtLock(vault)
            openAtLock = openQuestion()
            vault.lock()
            try {
                task?.invoke()
                if (box != null && driveIsOn) outbox = box
                val looks = notes != null && bundles.keepNotes(notes)
                if (driveIsOn && (box != null || looks)) jobRuns(box, sends, looks)
            } finally {
                vault = VaultStoreV2(fs, bytes).unlock(TestVaultsV2.pin, TestVaultsV2.hardware)
                opened()
            }
        }

        /** As [BackupRun] does: neither the outbox nor the look goes on where the owner has to be asked first. */
        private fun jobRuns(box: Outbox?, sends: Boolean, looks: Boolean) = mustWait(this, "job") { mine ->
            val removed = states.read().removed.phones.keys.map { hex -> ObjectId.of(ByteArray(16) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }) }
            val on = UntilAsked(mine, removed)
            try {
                if (box != null && sends && OutboxRun(on, LocalPieces(fs)::open, { false }, { true }).send(box) == OutboxEnd.SENT) {
                    outbox = box.asSent()
                    did("locked upload")
                }
                if (looks) look(on)
            } catch (e: AskedMeanwhile) {
                states.update { it.copy(removed = it.removed.copy(askedOn = account)) }
                isAsked = true
                did("a job waited for the answer")
            }
        }

        override fun toString() = name
    }

    // ---- While the owner has not answered ----------------------------------------------------

    /** What one phone writes and deletes, apart from what the others do meanwhile. */
    private class Counted(private val on: SyncStore) : SyncStore by on {
        val did = mutableListOf<String>()
        override fun write(name: String, bytes: ByteArray) { did += "writes $name"; on.write(name, bytes) }
        override fun upload(name: String, source: RandomAccessSource) { did += "sends $name"; on.upload(name, source) }
        // What is left of a "Keep it removed" that failed is taken back at every look.
        override fun delete(name: String) { if (SyncNames.parse(name) !is SyncNames.Revoked) did += "deletes $name"; on.delete(name) }
    }

    /** §26.7: with a question open on [p] from the start of [what] to its end, nothing goes to the account or leaves it by [p], and nothing on [p] changes by what is there. */
    private fun <T> mustWait(p: Phone, what: String, run: (SyncStore) -> T): T {
        val locked = p.vault.isLocked
        val open = if (locked) p.openAtLock else p.openQuestion()
        val was = if (locked) emptyMap() else p.shown()
        val mine = Counted(p.store)
        fun check() {
            // Another phone may have answered in the middle of it.
            val still = if (locked) open.filter { id -> p.drive.files.keys.none { SyncNames.parse(it).let { n -> n is SyncNames.Revoke && n.target == id } } } else open.intersect(p.openQuestion())
            if (still.isEmpty()) return
            did("waited for the answer")
            if (mine.did.isNotEmpty()) fail("$p has not heard its owner's answer about $still, and its $what ${mine.did.take(5)} on ${p.account}")
            if (!locked && p.shown() != was) fail("$p has not heard its owner's answer about $still, and its $what took in ${p.shown().entries - was.entries} or let go of ${was.entries - p.shown().entries}")
        }
        val end = try {
            run(mine)
        } catch (e: DestinationException) {
            check()
            throw e
        }
        check()
        return end
    }

    /** What the owner deleted for good on one of two phones before "Share", and the other still shows with nothing said later of it: gone from both once all agree. */
    private val mustGo = HashMap<ObjectId, String>()

    /** The clock of each of those deletes. */
    private val mustGoAt = HashMap<ObjectId, Long>()

    private fun expectDeletesOnBoth(p: Phone, q: Phone, purged: Map<Phone, List<com.cairnlabs.core.format.v2.Tombstone>>) {
        for ((from, to) in listOf(p to q, q to p)) for (gone in purged.getValue(from)) {
            // One that had stopped by then, for it was told of its removal, says nothing any more, and hears nothing: "Share" does not start its backup again
            // (seed 1618822107). What it had said there before counts.
            if (!to.inSet || !from.inSet && !saidGone(p.drive, from, gone)) continue
            if (gone.id !in deleted || to.items.none { it.id == gone.id } || from.items.any { it.id == gone.id }) continue
            // Nor where any phone that has it said something later.
            if (phones.any { x ->
                val m = x.vault.manifest.sync?.meta?.item(gone.id)
                x.items.any { it.id == gone.id } && maxOf(m?.clocks?.maxOfOrNull { it.clock } ?: 0L, m?.albumClocks?.maxOfOrNull { it.clock } ?: 0L) >= gone.clock
            }) continue
            mustGoAt[gone.id] = gone.clock
            mustGo[gone.id] = "$from deleted it before ${this.count}, when $p shared with $q"
            did("a delete from before Share")
        }
    }

    // ---- The owner --------------------------------------------------------------------------

    private fun touch(p: Phone, ids: Collection<ObjectId>) {
        p.sinceShare?.addAll(ids)
        for (id in ids) {
            mustGo -= id
            touched.getOrPut(id) { HashSet() } += p
            if (id in deleted) mayReturn += id
        }
    }

    /** [p] may put anything it has anew from now on, at a later clock than a delete it has not heard of. */
    private fun touchAll(p: Phone) {
        touchedAll += p
        for (i in p.items) mustGo -= i.id
        p.items.mapNotNullTo(mayReturn) { i -> i.id.takeIf { it in deleted } }
    }

    private fun delete(p: Phone, ids: Collection<ObjectId>) {
        p.sinceShare?.addAll(ids)
        for (id in ids) {
            deleted += id
            if (p.removed || !p.inSet || touched[id].orEmpty().any { it !== p } || touchedAll.any { it !== p }) mayReturn += id
        }
    }

    /** What was being added: a stop may leave it there, whole, with nobody told its id. */
    private var cutOff = ByteArray(0)

    /** What [p] has that this test did not add: an add that a stop cut off, or after a lost index a smaller copy, by now an item of its own. */
    private fun learn(p: Phone) {
        for (item in p.items) if (item.id !in contents) {
            val file = p.disk.readBytes(p.vault.paths.blob(item.id))
            contents[item.id] = contents.keys.map(::copyOf).firstOrNull { opens(p.vault, item.id, file, it) } ?: cutOff
        }
    }

    private fun content(): ByteArray = random.nextBytes(400 + random.nextInt(600))

    private fun new(p: Phone, bytes: ByteArray, make: (NewItemV2) -> ItemV2): ItemV2 {
        ms += 1000
        val photo = chance(80)
        cutOff = bytes
        return make(
            NewItemV2(
                if (photo) ItemV2.MEDIA_PHOTO else ItemV2.MEDIA_FILE, if (photo) "image/jpeg" else "application/zip", createdAt = 1, addedAt = ms,
                width = if (photo) 4000 else 0, height = if (photo) 3000 else 0, originalName = "f$count",
            ),
        ).also { contents[it.id] = bytes; addedNow += p to it.id }
    }

    private fun add(p: Phone) {
        val bytes = content()
        new(p, bytes) { p.vault.addItem(it, TestVaultsV2.source(bytes), random.nextBytes(40)) }
    }

    private fun some(p: Phone, of: Collection<ItemV2> = p.items): List<ItemV2> = of.shuffled(random).take(1 + random.nextInt(3))

    private fun ids(of: List<ItemV2>) = of.map { it.id }

    /** One thing the owner does on [p]. True if there was anything to do it with. */
    private fun act(p: Phone, simple: Boolean = false): Boolean {
        val v = p.vault
        val alive = p.items.filter { it.deletedAt == 0L }
        ms += random.nextInt(1, 5_000)
        if (shares && !simple && says.nextInt(100) < 8) return removedElsewhere(p)
        if (cloud && !simple && chance(25)) return lockedOrOpened(p)
        val roll = random.nextInt(if (simple) 78 else if (p.folder != null) 136 else 116)
        when {
            roll < 24 -> { say(p, "syncs with ${p.account}"); p.sync() }
            roll < 32 -> { say(p, "adds"); add(p) }
            roll < 44 -> {
                if (p.old || !p.inSet || !p.driveIsOn) return false
                val which = ids(some(p, alive))
                say(p, "frees $which")
                val copies = which.filter { v.manifest.sync!!.meta.item(it)?.driveCopy != null }
                val gone = p.ofDrive.takeOffPhone(v, which).freed
                p.freedHere += gone
                if (gone.isNotEmpty()) did("freed")
                if (gone.any { it in copies }) did("freed a copy")
            }
            roll < 49 -> {
                if (!p.driveIsOn) return false
                val which = p.items.filter { it.id in p.listed() }.randomOrNull(random) ?: return false
                say(p, "brings back ${which.id}")
                if (p.ofDrive.bringBack(v, which.id) == BroughtBack.HERE) did("brought back")
            }
            roll < 53 -> { val i = alive.randomOrNull(random) ?: return false; say(p, "marks ${i.id}"); touch(p, listOf(i.id)); v.setFavourite(i.id, !i.favourite) }
            roll < 57 -> { val i = alive.randomOrNull(random) ?: return false; say(p, "captions ${i.id}"); touch(p, listOf(i.id)); v.setCaption(i.id, "c$count") }
            roll < 60 -> {
                val which = ids(some(p, alive.filter { it.mediaType == ItemV2.MEDIA_PHOTO })).ifEmpty { return false }
                say(p, "puts $which into an album")
                touch(p, which)
                val album = v.manifest.albums.randomOrNull(random) ?: v.createAlbum("album $count", ms)
                v.addToAlbum(album.id, which)
            }
            roll < 63 -> {
                val old = alive.filter { it.id !in p.listed() }.randomOrNull(random) ?: return false
                say(p, "edits ${old.id}")
                delete(p, listOf(old.id))
                val bytes = content()
                new(p, bytes) { v.replaceItem(old.id, it, TestVaultsV2.source(bytes), random.nextBytes(40)) }
            }
            roll < 66 -> {
                val which = ids(some(p, alive)).ifEmpty { return false }
                say(p, "bins $which"); touch(p, which); binned += which; everBinned += which; movedNow += which
                v.moveToRecentlyDeleted(which, ms)
            }
            roll < 69 -> {
                val which = ids(some(p, p.items.filter { it.deletedAt != 0L })).ifEmpty { return false }
                say(p, "restores $which"); touch(p, which); movedNow += which; v.restore(which)
                if (p.inSet && !p.removed) binned -= which.toSet()
            }
            roll < 73 -> { val i = p.items.randomOrNull(random) ?: return false; say(p, "deletes ${i.id}"); delete(p, listOf(i.id)); v.deleteForGood(i.id) }
            roll < 75 -> {
                val which = ids(p.items.shuffled(random).take(p.items.size / 2)).ifEmpty { return false }
                say(p, "deletes many: $which"); delete(p, which); v.deleteForGood(which)
            }
            roll < 78 -> return answer(p)
            // From here on not in the middle of another phone's sync.
            roll < 85 -> { if (!p.inSet) return false; say(p, "locks"); p.lockedUpload() }
            roll < 88 -> {
                if (!p.inSet || !p.driveIsOn) return false
                val to = PhotoQuality.entries.random(random)
                say(p, "wants $to"); touchAll(p); v.setDriveQuality(to, ms)
            }
            roll < 92 -> { if (!p.driveIsOn) return false; val to = drives.keys.first { it != p.account }; say(p, "goes to $to"); p.goTo(to); p.sync() }
            roll < 94 -> return join()
            roll < 96 -> {
                val others = phones.filter { it !== p && it.inSet }
                if (!p.inSet || others.size < 2) return false
                remove(p, others.random(random))
            }
            roll < 97 -> {
                if (p.inSet || p.vault.manifest.sync == null || !p.driveIsOn || p.folder != null) return false
                say(p, "joins again as a new phone")
                // Part G: while it was out nobody waited for it. What the others deleted since is gone, and its owner lets go of it.
                val gone = p.vault.manifest.backupOnly.flatMap { h -> h.items.map { h to it } }.groupBy { it.second.id }.filterValues { all ->
                    all.none { (h, held) -> fileIn(p, h, held.copy?.id ?: held.id) != null }
                }.keys
                // One that is whole on another phone is not lost: only this phone's entry was without a file (seed 423874820).
                val lost = gone.filter { it !in deleted && !isOnAnotherPhone(p, it) }
                if (lost.isNotEmpty()) fail("$p lost $lost while it was out")
                if (gone.isNotEmpty()) { delete(p, gone); mayReturn += gone; v.deleteForGood(gone) }
                touchAll(p)
                binned += everBinned
                p.vault.attachToSet(p.drive, setId, now)
                p.removed = false
                p.removedOn.clear()
                p.joinedAgain = true
                p.sync()
            }
            roll < 98 -> anOlderAppTriesToJoin(p)
            roll < 100 -> {
                // An app that was in the set already goes on with its old version, or is updated.
                if (p.listed().isNotEmpty()) return false
                p.old = !p.old
                say(p, if (p.old) "has an old app" else "is updated")
                did("old app")
                p.sync()
                if (p.old && chance(50)) p.writesItsHead()
            }
            roll < 104 -> forgotPin(p, indexLost = false)
            roll < 105 -> { if (count < 40 || p.folder == null && phones.count { it.inSet } < 3) return false; forgotPin(p, indexLost = true) }
            roll < 108 -> backupFile(p)
            roll < 113 -> {
                if (!p.driveIsOn || !p.inSet || p.old) return false
                if (chance(70)) deleteOnDrive(p) else {
                    say(p, "turns Drive off")
                    p.states.update { it.copy(drive = null) }
                    if (cloud) p.letsGoOfDrive()
                    did("drive off")
                }
            }
            roll < 116 -> { if (p.driveIsOn || !p.inSet) return false; driveOnAgain(p) }
            // Only with a folder.
            roll < 123 -> { say(p, "runs its folder ${p.folder}"); folderRun(p) }
            roll < 130 -> {
                if (p.old) return false
                val which = ids(some(p, alive))
                say(p, "frees to its folder $which")
                if (chance(80)) folderRun(p)
                if (p.ofFolder.takeOffPhone(v, which).freed.also { p.freedHere += it }.isNotEmpty()) {
                    did("freed to a folder")
                    // The case that must be refused, unless Drive has them too: by itself it comes up too seldom.
                    if (chance(40)) letFolderGo(p)
                }
            }
            roll < 133 -> {
                val which = p.items.filter { it.id in p.listed() }.randomOrNull(random) ?: return false
                say(p, "brings back from its folder ${which.id}")
                if (p.ofFolder.bringBack(v, which.id) == BroughtBack.HERE) did("back from a folder")
            }
            else -> letFolderGo(p)
        }
        return true
    }

    /** [p] removes a phone, and one of the two goes to the other account, or did before. */
    private fun removedElsewhere(p: Phone): Boolean {
        val target = phones.filter { it !== p && it.inSet && !it.removed && it.driveIsOn }.randomOrNull(says) ?: return false
        if (!p.inSet || p.removed || !p.driveIsOn) return false
        fun goes(q: Phone) { val to = drives.keys.first { it != q.account }; say(q, "goes to $to"); q.goTo(to); q.sync() }
        // Mostly it is on the other account before it can hear of its removal: one that heard of it backs up nowhere.
        val first = says.nextInt(100) < 80
        if (first && target.account == p.account) goes(target)
        if (!p.inSet || !target.inSet) return true
        remove(p, target)
        // Each owner deletes something the other phone does not hear of before the answer.
        for (q in listOf(p, target)) if (says.nextInt(100) < 80) q.items.randomOrNull(says)?.let { say(q, "deletes ${it.id} meanwhile"); delete(q, listOf(it.id)); q.vault.deleteForGood(it.id) }
        for (q in listOf(p, target)) if (says.nextInt(100) < 50) q.items.filter { it.deletedAt == 0L }.randomOrNull(says)?.let {
            say(q, "bins ${it.id} meanwhile")
            touch(q, listOf(it.id)); binned += it.id; everBinned += it.id; movedNow += it.id
            q.vault.moveToRecentlyDeleted(listOf(it.id), ms)
        }
        // Told where each is now, a delete reaches the other account only by what the phone knows, not by a change that still waits.
        if (says.nextInt(100) < 85) p.sync()
        if (target.account != p.account && says.nextInt(100) < 70) target.sync()
        if (target.account != p.account) goes(p) else { goes(p); if (target.driveIsOn && target.inSet && target.account != p.account) goes(target); p.sync() }
        // With the question open, or as good as: something new, and a delete, which only its job could send.
        if (p.inSet && p.driveIsOn && !p.old && says.nextInt(100) < 50) {
            say(p, "adds, deletes and locks")
            add(p)
            p.items.randomOrNull(says)?.let { delete(p, listOf(it.id)); p.vault.deleteForGood(it.id) }
            p.lockedUpload()
        }
        return true
    }

    /** Only with the switch on: what happens around a lock. */
    private fun lockedOrOpened(p: Phone): Boolean {
        if (!p.inSet || !p.driveIsOn || p.old) return false
        when (random.nextInt(5)) {
            4 -> {
                val all = chance(30)
                if (!all && !p.bundles.hasWanted()) return false
                say(p, if (all) "downloads everything" else "goes on downloading")
                p.downloads(all)
            }
            0 -> { say(p, "locks, and its job sends and fetches"); p.lockedUpload() }
            1 -> { say(p, "locks, and its job fetches and could not send"); p.lockedUpload(sends = false) }
            else -> { say(p, "opens without network"); p.opensWithoutNetwork() }
        }
        return true
    }

    // ---- The folder, Forgot PIN, Drive off, a `.vault` file --------------------------------------------------

    private fun folderRun(p: Phone) {
        p.sets.sealNow(p.vault)
        val end = BackupRun(
            DestinationKind.FOLDER, p.bundles, p.states, { s, id, _ -> s.folder?.let { p.setIn(it.treeUri, ObjectId.of(id)) } }, LocalPieces(p.fs)::open,
            { p.sets.bundleIsBehind() }, vaultIsOpen = { true },
        ) { ms }.run({ false }) { _, _ -> }
        if (end == RunOutcome.DONE) did("folder run")
    }

    /** The page's own model: the folder is turned off, or another one chosen. */
    private fun letFolderGo(p: Phone) {
        val from = p.folder ?: return
        val to = if (chance(50)) null else FOLDERS.first { it != from }
        say(p, "goes from $from to $to")
        val platform = object : AutoBackupPlatform {
            override fun pickFolder(onResult: (PickedFolder?) -> Unit) = onResult(to?.let { PickedFolder(it, "") })
            override fun probe(folder: PickedFolder) = true
            override fun release(treeUri: String) = Unit
            override fun authorizeDrive(account: String?, onFailed: () -> Unit, onResult: (String?) -> Unit) = onResult(null)
            override fun revokeDrive(account: String) = Unit
            override fun schedule(state: AutoBackupState) = Unit
            override fun runNow(kind: DestinationKind) = Unit
            override fun cancel(kind: DestinationKind) = Unit
            override fun cancelAll() = Unit
            override fun askNotifications() = Unit
            override fun now() = ms
            override fun alsoOnDrive(vault: UnlockedVaultV2) = p.ofFolder.alsoOnDrive(vault)
        }
        val m = AutoBackupModel(p.vault, p.sets, p.states, platform, worker = { it() }, main = { it() })
        if (to == null) m.turnFolderOff() else m.turnFolderOn()
        if (p.folder == from) { did("folder refused"); return }
        did("folder off")
        // What was only there would be out of reach. Asked of the lists: Drive's file is asked for by [check] too.
        val v = p.vault.manifest
        val out = v.heldAt(BackupHold.FOLDER, from) - v.heldAt(BackupHold.DRIVE, p.account)
        if (out.isNotEmpty()) fail("$p let go of $from with $out only there")
        if (to == null && chance(60)) {
            // Chosen again another day: the same set goes on, or a new one.
            p.states.update { it.copy(folder = FolderDestinationState(from, "")) }
            if (p.sets.status(p.vault) == SetStatus.NONE) p.sets.startSet(p.vault)
        }
    }

    private fun forgotPin(p: Phone, indexLost: Boolean): Boolean {
        // One that never came is not here and not on the list: a repair asks about it, as it always did.
        if (p.items.any { !p.vault.hasContainer(it.id) && it.id !in p.listed() }) return false
        say(p, if (indexLost) "lost its index and forgot its PIN" else "forgot its PIN")
        val area = p.vault.area
        val listed = p.listed()
        if (indexLost && (p.removed || !p.driveIsOn)) for (h in p.vault.manifest.backupOnly) if (h.kind == BackupHold.DRIVE) for (held in h.items) {
            leftOnDrive[held.id] = leftOnDrive[held.id].orEmpty() + setOfNotNull(held.id, held.copy?.id, p.vault.manifest.sync?.meta?.item(held.id)?.driveCopy?.id)
        }
        val before = p.items.map { it.id }.toSet()
        if (indexLost) {
            // The changes of this phone that nobody heard of are gone with it, and what it deletes is another phone's to say.
            touchAll(p)
            mayReturn += deleted
            binned += everBinned
            mustGo.clear()
        }
        val task = p.sets.sealAtLock(p.vault)
        p.vault.lock()
        task?.invoke()
        if (indexLost) p.disk.writeDurably("vault/index", p.disk.readBytes("vault/index").also { b ->
            val record = IndexFileV2.parse(b).recordLength
            for (i in 0 until 200) b[16 + area * record + i] = (b[16 + area * record + i].toInt() xor 0x55).toByte()
        })
        p.repairing = true
        val r = TestVaultsV2.phrase().use { words -> VaultStoreV2(p.fs, bytes).repairWithPhrase(words, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms, dropUnreadable = false, cloudItems = cloud) }
        p.vault = r.vault
        p.repairing = false
        learn(p)
        if (r.rebuiltIndex != indexLost || r.droppedItems.isNotEmpty()) fail("$p: rebuilt ${r.rebuiltIndex}, dropped ${r.droppedItems}")
        val lost = before - p.items.map { it.id }.toSet()
        if (!indexLost && lost.isNotEmpty()) fail("$p: the repair lost $lost")
        // A file that no item names yet, or no more (a sync brought it as its item was deleted), becomes an item of its own, as ever.
        mayReturn += r.adoptedItems
        // One that is here all the same (a smaller copy that is another item too) is taken off as at every unlock.
        val off = listed.filter { it !in p.listed() && !p.vault.hasContainer(it) }
        if (!indexLost && off.isNotEmpty()) fail("$p: the repair took $off off the list")
        p.forgetOutbox()
        p.opened()
        did(if (indexLost) "lost its index" else "repaired")
        if (indexLost) {
            if (p.driveIsOn) {
                // The same set goes on, with a folder too: the phone takes a new place in it and everything comes back (part G).
                p.vault.attachToSet(p.drive, setId, now)
                p.recallsRemoved()
                p.removed = false
                p.removedOn.clear()
                p.joinedAgain = true
                p.sync()
            } else {
                // A new set begins for the folder (BackupSets); this drive has only the one, so the phone is on its own from now on.
            }
        }
        return true
    }

    private fun backupFile(p: Phone): Boolean {
        // Neither while a file or a preview is still on its way here: then no file is made, as ever.
        if (p.items.any { it.id !in p.listed() && (!p.vault.hasContainer(it.id) || !p.disk.exists(p.vault.paths.thumb(it.thumbId))) }) return false
        say(p, "makes a backup file")
        val sink = MemorySink()
        val made = p.vault.makeBackupFile(sink, ms)
        // One whose smaller copy is all there is goes in under the copy's id, as in every backup.
        val left = p.items.filter { it.id in p.listed() && !p.vault.hasContainer(it.id) }
        val here = (p.items - left.toSet()).map { p.vault.standIn(it.id)?.id ?: it.id }.toSet()
        TestVaultsV2.phrase().use { words ->
            OpenedBackupV2.open(MemorySource(sink.toByteArray()), words).use { b ->
                if (b.manifest.backupOnly.isNotEmpty()) fail("a backup file holds a list")
                if (b.manifest.items.distinctBy { it.id }.size != b.manifest.items.size) fail("$p: the backup file names an id twice")
                if (made.leftOut != left.size || b.manifest.items.map { it.id }.toSet() != here) fail("$p: the backup file says ${made.leftOut} left out, and has ${b.manifest.items.size}")
            }
        }
        did("backup file")
        if (made.leftOut > 0) did("left out of a file")
        return true
    }

    /** "Turn off and delete": asked now, deleted by a job later ([deletesOnDrive]). */
    private fun deleteOnDrive(p: Phone) {
        say(p, "turns Drive off and deletes ${p.account}")
        // What others wrote that this phone has not heard of, it hears before it is asked whether it needs the set. Sometimes right after a sync.
        if (cloud && chance(50)) p.sync()
        val quality = p.vault.manifest.sync?.meta?.quality
        val answer = p.ofDrive.beforeDelete(p.vault, p.ofFolder.stillThere(p.vault)) { p.states.update { s -> s.copy(drive = s.drive!!.copy(deleting = true)) } }
        p.qualityMayHaveChanged(quality)
        if (answer != DriveDeleteAnswer.Marked) did("delete refused")
        log += "$count    ${if (answer is DriveDeleteAnswer.No) "no: ${answer.because.map { it::class.simpleName }}" else answer::class.simpleName}"
    }

    /** The job that deletes, whenever it comes. It has no keys and asks nobody. */
    private fun deletesOnDrive(p: Phone) {
        if (p.states.read().drive?.deleting != true) return
        log += "$count  $p's job deletes ${p.account}"
        for (name in p.drive.files.keys) {
            val by = phones.firstOrNull { q -> q.inSet && !q.hasNoNoteOn(p.account) && name in q.needs(p.account, onlyFreed = true) && !isThereInAnotherForm(q, name, p.account) }
            // One that came to this account after the owner's yes has them on the other one still.
            if (by != null && !hasElsewhere(by, name, p.account)) fail("$name is deleted from ${p.account} with the set, and $by has it only there")
        }
        // Decision 3: one that was removed holds nothing up, so what it had only there goes with the set.
        for (q in phones) if (q.removed || q.inSet && q.hasNoNoteOn(p.account)) for (h in q.vault.manifest.backupOnly) if (h.place == p.account) h.items.mapTo(mayBeGone) { it.id }
        // Nor does one that this phone's owner deletes before anybody else than a removed phone has the file.
        if (cloud) for (q in phones) for (h in q.vault.manifest.backupOnly) if (h.place == p.account) for (held in h.items) {
            if (!q.mustStay(held.id) && phones.none { it.inSet && !it.removed && it.vault.hasContainer(held.id) }) mayBeGone += held.id
        }
        p.drive.files.clear()
        p.states.update { it.copy(drive = null) }
        if (cloud) p.letsGoOfDrive()
        did("deleted on Drive")
    }

    private fun hasElsewhere(q: Phone, name: String, account: String): Boolean =
        q.vault.manifest.backupOnly.filter { it.place != account }.any { h -> h.items.any { held ->
            q.vault.manifest.backupOnly.any { it.place == account && it.items.any { i -> i.id == held.id && SyncNames.blob(i.copy?.id ?: i.id) == name } } &&
                (held.copy?.id ?: held.id).let { isWhole(it, held.id, fileIn(q, h, it)) }
        } }

    private fun driveOnAgain(p: Phone) {
        say(p, "turns Drive on")
        p.goTo(p.account)
        did("drive on")
        p.sync()
    }

    private fun answer(p: Phone, keep: Boolean = chance(50)): Boolean {
        val held = p.vault.activeSync?.heldDeletes ?: return false
        say(p, if (keep) "keeps ${held.ops.map { it.targetItem }}" else "lets the deletes through")
        if (keep) for (op in held.ops) op.targetItem?.let { touch(p, listOf(it)); mayReturn += it }
        p.vault.decideHeldDeletes(keep, ms)
        // Kept is taken out again, for every phone.
        if (keep) for (id in held.ops.mapNotNull { it.targetItem }) if (p.items.any { it.id == id && it.deletedAt == 0L }) {
            movedNow += id
            if (p.inSet && !p.removed) binned -= id
        }
        did(if (keep) "kept" else "let through")
        return true
    }

    private fun remove(p: Phone, target: Phone) {
        val it = target.me
        say(p, "removes $target")
        try {
            p.vault.removeSyncDevice(p.store, it, p.vault.activeSync!!.seen.firstOrNull { m -> m.deviceId == it }?.upto ?: 0, now)
        } finally {
            // It counts from its record on, also when the answer was lost; one that was removed itself has no say any more.
            if (SyncNames.revoke(p.me, it) in p.drive.files) {
                // Its deletes that nobody read yet are nobody's now.
                mayReturn += deleted
                binned += everBinned
                target.removed = true
                target.removedOn += p.account
                target.sinceShare = null
                mustGo.clear()
                did("removed")
            }
        }
    }

    /** [newest]: a new phone as step 2 has it, which opens with everything on the list and then fetches only what its owner chose; else one that has everything first. */
    private fun join(newest: Boolean = cloud && chance(50)): Boolean {
        // None after "turn off and delete".
        val account = drives.entries.filter { SyncNames.KEYS in it.value.files }.randomOrNull(random)?.key ?: return false
        if (phones.size >= 4) return false
        val drive = drives.getValue(account)
        val p = Phone("P${phones.size}", MemoryFileSystem())
        log += "$count  ${p.name} joins on $account${if (newest) ", only the newest" else ""}"
        val chosen = ChosenFiles(WhatPeriod.LastMonth(ms - 60_000), WhatKind.entries.toSet())
        p.fs = CrashingFileSystem(p.disk)
        fun made(asList: Boolean) = TestVaultsV2.phrase().use { words ->
            JoinSource.fromKeys(drive, setId, words)!!.use { source ->
                VaultStoreV2(p.disk, bytes).joinFromSet(
                    drive, source, words, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, p.device, replace = false, now = now,
                    asList = if (!asList) null else JoinAsList(account) { index ->
                        BackupSetStore(p.disk).writeWanted(Wanted(setId, LockedLists.tagOf(account), index.filesToFetch(setId, account, chosen = chosen::has)))
                    },
                ).first
            }
        }
        // As the restore goes on when another phone is about to delete the set: every file first.
        p.vault = try { made(newest) } catch (e: SetIsBeingDeletedException) { log += "$count    all of it, since the set goes"; made(false) }
        p.vault.lock()
        p.account = account
        AutoBackupStateStore(p.disk).write(AutoBackupState(drive = DriveDestinationState(account, qualityAsked = true), sharesSet = true))
        p.open()
        p.joined()
        phones += p
        did("joined")
        if (newest) {
            did("joined with a choice")
            if (chance(50)) p.downloads(all = false)
        }
        return true
    }

    private fun anOlderAppTriesToJoin(p: Phone) {
        val keys = p.drive.files[SyncNames.KEYS] ?: return
        assertFailsWith<UnsupportedFormatVersionException> {
            BackupHeader.parse(keys.copyOf(BackupHeader.BYTES), "VBK".encodeToByteArray(), V2.SET_KEYS_VERSION, DamagedV2Exception.Part.BACKUP)
        }
    }

    /** As an app from P35 on that keeps the head: its `info` says the number first. */
    private fun Phone.writesItsHead() {
        val s = vault.activeSync ?: return
        // Such an app knows of no question, so it would send its files first, which this one does not (seed 710438582).
        if (openQuestion().isNotEmpty()) return
        // A phone that was away reads the newer record of this very phone first.
        if (SyncNames.info(me) !in drive.files || SyncNames.snap(me) !in drive.files) return
        val generation = s.clock
        val info = DeviceRecordV1.openInfo(drive.files.getValue(SyncNames.info(me)), vault.keys.syncKey, vault.vaultId, vault.area, me)
        if (generation <= info.second.headGeneration || s.pending != null) return
        say(this, "writes its head")
        drive.write(
            SyncNames.info(me),
            DeviceRecordV1.sealInfo(info.second.copy(headGeneration = generation), vault.keys.syncKey, vault.vaultId, vault.area, me, info.first + 1),
        )
        drive.write(SyncNames.HEAD, headOf(this, generation))
    }

    private fun headOf(p: Phone, generation: Long) = with(p.vault) {
        BackupSetV1.writeHead(manifest.withCopies(manifest.driveCopies()), area, keys.indexKey, keys.backupInfoKey, vaultId, setId.toByteArray(), generation, ms)
    }

    private fun say(p: Phone, what: String) { log += "$count  $p $what" }

    // ---- Stops, and another phone in the middle ------------------------------------------------

    private fun quietly() {
        drives.values.forEach { it.before = { _, _ -> }; it.after = { _, _ -> } }
        phones.forEach { p -> p.trees.values.forEach { sets -> sets.values.forEach { it.before = { _, _ -> } } } }
    }

    /** The file [piece] where [hold] of [p]'s list says that it is. */
    private fun fileIn(p: Phone, hold: BackupHold, piece: ObjectId): ByteArray? =
        if (hold.kind == BackupHold.FOLDER) p.trees[hold.place]?.get(hold.setId.toHex())?.files?.get(SyncNames.blob(piece))
        else drives.getValue(hold.place!!).files[SyncNames.blob(piece)]

    private fun folderFiles(piece: ObjectId) = phones.flatMap { p -> p.trees.values.flatMap { sets -> sets.values.mapNotNull { it.files[SyncNames.blob(piece)] } } }

    /** Part I, 4. A phone another one removed is not in the set any more, also before it finds out: its note holds nothing up. */
    private fun guardDeletes() {
        for ((account, drive) in drives) {
            val was = drive.before
            drive.before = { call, name ->
                was(call, name)
                if (call == "delete" && name.endsWith(".blob")) {
                    log += "$count    ${name.take(4)} leaves $account"
                    // Not when the record names another form of the photo by now, and that one is there.
                    val by = phones.firstOrNull { p -> p.inSet && !p.hasNoNoteOn(account) && name in p.needs(account, onlyFreed = true) && !isThereInAnotherForm(p, name, account) }
                    // Nor one that was found here on the way in, before this phone's note, and is where it was as well.
                    if (by != null && !hasElsewhere(by, name, account)) fail("$name is deleted from $account, and $by has it only there\n${phones.flatMap { p -> p.vault.manifest.backupOnly.flatMap { it.items } + emptyList() }.map { it.id }.distinct().filter { SyncNames.blob(it) == name || phones.any { p -> p.vault.manifest.sync?.meta?.item(it)?.driveCopy?.id?.let(SyncNames::blob) == name } }.joinToString("\n") { whoNames(drive, it) }}\n${phones.joinToString("\n") { if (it.vault.manifest.sync == null) "$it" else state(it) }}")
                }
            }
        }
    }

    /** The same for a folder: its run takes away nothing that the phone's list names there. */
    private fun guardFolders() {
        for (p in phones) for ((tree, sets) in p.trees) for ((set, folder) in sets) {
            val was = folder.before
            folder.before = { call, name ->
                was(call, name)
                if (call == "delete") {
                    val by = p.vault.manifest.backupOnly.any { h -> h.kind == BackupHold.FOLDER && h.place == tree && h.setId.toHex() == set && h.items.any { SyncNames.blob(it.copy?.id ?: it.id) == name } }
                    if (by) fail("$name is deleted from $tree, and $p has it only there")
                }
            }
        }
    }

    private fun isThereInAnotherForm(p: Phone, name: String, account: String): Boolean {
        val id = p.vault.manifest.backupOnly.flatMap { it.items }.first { SyncNames.blob(it.copy?.id ?: it.id) == name }.id
        val forms = phones.filter { q -> q.items.any { it.id == id } }.map { q -> q.vault.manifest.sync?.meta?.item(id)?.driveCopy?.id ?: id }
        return forms.any { SyncNames.blob(it) != name && isWhole(it, id, drives.getValue(account).files[SyncNames.blob(it)]) }
    }

    /** The pieces on [account] that this phone's list names. */
    private fun Phone.needs(account: String, onlyFreed: Boolean = false): Set<String> =
        vault.manifest.backupOnly.filter { it.kind == BackupHold.DRIVE && it.place == account }.flatMap { it.items }.filter { !onlyFreed || mustStay(it.id) }
            .mapTo(HashSet()) { SyncNames.blob(it.copy?.id ?: it.id) }

    private fun step() {
        val p = phones.random(random)
        val stop = random.nextInt(100)
        val at = 1 + random.nextInt(if (chance(50)) 8 else 40)
        quietly()
        guardDeletes()
        guardFolders()
        for (q in phones) if (chance(20)) deletesOnDrive(q)
        val folders = p.trees.values.flatMap { it.values }
        addedNow.clear()
        movedNow.clear()
        var died = false
        fun onCall(at: Int, what: () -> Unit): (String, String) -> Unit {
            var calls = 0
            return { _, _ -> if (++calls == at) what() }
        }
        when {
            stop < 12 -> onCall(at) { log += "$count    no network"; did("stopped"); throw DestinationException(Problem.UNREACHABLE) }
                .let { cut -> drives.values.forEach { d -> val was = d.before; d.before = { c, n -> was(c, n); cut(c, n) } }; folders.forEach { d -> val was = d.before; d.before = { c, n -> was(c, n); cut(c, n) } } }
            stop < 20 -> onCall(1 + at / 3) { log += "$count    the answer is lost"; did("stopped"); throw DestinationException(Problem.UNREACHABLE) }
                .let { cut -> drives.values.forEach { d -> d.after = cut } }
            stop < 28 -> onCall(at) { log += "$count    dies at a call"; died = true; throw SimulatedCrash() }
                .let { cut -> drives.values.forEach { d -> val was = d.before; d.before = { c, n -> was(c, n); cut(c, n) } }; folders.forEach { d -> val was = d.before; d.before = { c, n -> was(c, n); cut(c, n) } } }
            stop < 40 -> p.fs.crashAtStep = p.fs.steps + at * 2
            stop < 60 -> {
                val other = phones.filter { it !== p }.random(random)
                var calls = 0
                for (d in drives.values) {
                    val was = d.before
                    d.before = { c, n ->
                        was(c, n)
                        if (++calls == at && !other.syncs) {
                            val hooks = drives.values.map { it.before }
                            quietly()
                            guardDeletes()
                            log += "$count    in the middle of it:"
                            did("in between")
                            act(other, simple = true)
                            other.sync()
                            drives.values.forEachIndexed { i, drive -> drive.before = hooks[i] }
                        }
                    }
                }
            }
        }
        try {
            while (!act(p)) Unit
        } catch (e: DestinationException) {
            // The app goes on; the owner tries again, or not.
        } catch (e: SimulatedCrash) {
            if (!died) log += "$count    dies at a file"
            died = true
        }
        quietly()
        p.fs.crashAtStep = null
        // Something may have caught the crash and gone on, which nothing can after a real one.
        if (p.isGone && !died) {
            log += "$count    dies at a file, unnoticed"
            died = true
        }
        if (died) {
            did("died")
            p.die()
            learn(p)
        }
    }

    // ---- What must always be true -------------------------------------------------------------

    private fun opens(v: UnlockedVaultV2, piece: ObjectId, bytes: ByteArray, expected: ByteArray): Boolean = runCatching {
        ContainerV2Reader.open(MemorySource(bytes), ItemKind.BLOB, ContainerContext.Vault(v.vaultId, v.area), piece.toByteArray(), KeyRegionOpener.Wrapped(v.keys.fileKey)).use { r ->
            val out = java.io.ByteArrayOutputStream()
            r.readAll(ByteSink { b, off, len -> out.write(b, off, len) })
            out.toByteArray().contentEquals(expected)
        }
    }.getOrDefault(false)

    private fun isWhole(piece: ObjectId, of: ObjectId, bytes: ByteArray?): Boolean {
        if (bytes == null) return false
        if (whole[bytes] == piece) return true
        val expected = if (piece == of) contents.getValue(of) else copyOf(of)
        return opens(phones.first().vault, piece, bytes, expected).also { if (it) whole[bytes] = piece }
    }

    /** Whether a phone but [p] has the file of [id] whole, in whatever form. */
    private fun isOnAnotherPhone(p: Phone, id: ObjectId): Boolean = (phones.mapNotNull { it.vault.manifest.sync?.meta?.item(id)?.driveCopy?.id } + id).any { form ->
        phones.any { q -> q !== p && q.vault.paths.blob(form).let { q.disk.exists(it) && isWhole(form, id, q.disk.readBytes(it)) } }
    }

    /** [settled]: every phone had its turn, on the home account. Before that a phone may still have to send again a file that it holds. */
    private fun check(settled: Boolean = false) {
        val alive = HashSet<ObjectId>()
        for (p in phones) if (p.isAsked && p.inSet && p.driveIsOn && p.openQuestion().isNotEmpty()) {
            // Asked with the clock far ahead, so whatever is in there is due. Nothing may go, so the seed goes on as it was.
            val gone = p.vault.purgeExpired(ms + 90L * 24 * 60 * 60 * 1000)
            if (gone > 0) fail("$p emptied $gone out of Recently deleted, and its owner has not answered")
            if (p.items.any { it.deletedAt != 0L }) did("nothing ran out while asked")
        }
        for (p in phones) {
            val listed = p.vault.manifest.backupOnly
            for (item in p.items) {
                val copy = p.vault.manifest.sync?.meta?.item(item.id)?.driveCopy
                val pieces = listOfNotNull(item.id, copy?.id)
                val here = pieces.any { p.disk.exists(p.vault.paths.blob(it)) }
                if (here) {
                    // 1. With its own bytes.
                    val piece = pieces.first { p.disk.exists(p.vault.paths.blob(it)) }
                    if (chance(10) && !opens(p.vault, piece, p.disk.readBytes(p.vault.paths.blob(piece)), if (piece == item.id) contents.getValue(item.id) else copyOf(item.id))) {
                        fail("$p: ${item.id} is here and does not open")
                    }
                    // A sync may bring what is another item too (a repair made one of a smaller copy): the next unlock sees it.
                    val another = piece != item.id && piece in contents || p.items.any { it.id != item.id && p.vault.manifest.sync?.meta?.item(it.id)?.driveCopy?.id == piece }
                    if (another) p.cameAsAnother += item.id
                    // It stays so until the next unlock, also when that other item is deleted meanwhile: it is here, whole, and on the list too.
                    if (item.id !in p.cameAsAnother && listed.any { h -> h.items.any { it.id == item.id } }) fail("$p: ${item.id} is here and on the list")
                    alive += item.id
                    // With its file on a phone of the set again it is no more than any other item.
                    if (p.inSet && !p.removed) mayBeGone -= item.id
                    p.freedHere -= item.id
                    continue
                }
                // 2. Not here: then the list says where, and it is there.
                val holds = listed.flatMap { h -> h.items.filter { it.id == item.id }.map { h to it } }
                // Or in the form that the record has by now, which the next sync puts on the list, or as the original, which a fetch tries first.
                val there = holds.any { (h, held) ->
                    listOf(held.copy?.id ?: item.id, copy?.id ?: item.id, item.id).any { form -> isWhole(form, item.id, fileIn(p, h, form)) }
                }
                // What only a folder has is in a set that a restore can read: its head names the file.
                for ((h, held) in holds) if (h.kind == BackupHold.FOLDER && p.lists(h).none { it == SyncNames.blob(held.copy?.id ?: item.id) }) fail("$p: the head in ${h.place} does not name ${item.id}")
                if (there) alive += item.id
                else if (cloud && (item.id in mayBeGone || !settled && !p.mustStay(item.id))) continue // the phone that has it sends it again
                else if (p.inSet && !p.removed && !p.isLate(item.id) && !(p.joinedAgain && (item.id in deleted || item.id in mayBeGone))) fail("$p: ${item.id} is not here, and ${if (holds.isEmpty()) "not on the list" else "not where the list says"}\n${drives.values.joinToString("\n") { d -> whoNames(d, item.id) }}")
            }
        }
        // 1. Nothing the owner did not delete is gone. What only a phone outside the set lists is asked of the accounts.
        for (id in contents.keys - deleted - alive - mayBeGone) {
            val copies = phones.mapNotNull { it.vault.manifest.sync?.meta?.item(id)?.driveCopy?.id } + id + leftOnDrive[id].orEmpty()
            if (folderFiles(id).any { isWhole(id, id, it) } || copies.any { c -> folderFiles(c).any { isWhole(c, id, it) } }) continue
            if (drives.values.none { d -> copies.any { isWhole(it, id, d.files[SyncNames.blob(it)]) } }) fail("$id is gone everywhere")
        }
        for ((account, drive) in drives) {
            // 5. Whoever joins gets a file for everything it is told of.
            if (SyncNames.KEYS in drive.files) told(drive).let { t -> t.missing.filter { (settled && account == home || !isSentAgain(it, account)) && !(cloud && it in mayBeGone) && !isDeleteOfARemovedPhone(it, account) && !lacksOnlyAPreview(it, t, drive) } }.let { if (it.isNotEmpty()) fail("$account names $it, and has no file for them\n${whoNames(drive, it.first())}") }
            drive.files[SyncNames.HEAD]?.let { head ->
                TestVaultsV2.phrase().use { words ->
                    OpenedBackupSet.open(MemorySource(head), words).use { set ->
                        if (set.manifest.backupOnly.isNotEmpty()) fail("a head holds a list")
                        val none = set.manifest.items.filter { SyncNames.blob(it.id) !in drive.files }
                        if (none.isNotEmpty()) fail("the head on $account names ${none.map { it.id }}, and has no file for them")
                    }
                }
            }
            // 6. No snapshot holds the list: one that does is refused when it is read.
            val v = phones.first().vault
            for ((name, bytes) in drive.files) {
                val parsed = SyncNames.parse(name)
                if (parsed is SyncNames.Snap) DeviceRecordV1.openSnapshot(bytes, v.keys.syncKey, v.vaultId, v.area, parsed.device).second.use { }
            }
        }
    }

    private fun Phone.lists(hold: BackupHold): Set<String> = with(vault) {
        trees[hold.place]?.get(hold.setId.toHex())?.files?.let { it["head.new"] ?: it["head"] }?.let { BackupSetV1.piecesNamed(MemorySource(it), area, keys.indexKey, keys.backupInfoKey, vaultId, hold.setId.toByteArray()) }.orEmpty()
    }

    /** Whether a record of [p] on [drive] says this delete, and not only an earlier one of the same item (seed 134916757). */
    private fun saidGone(drive: TestDrive, p: Phone, gone: com.cairnlabs.core.format.v2.Tombstone): Boolean = with(phones.first().vault) {
        drive.files.entries.any { (name, bytes) ->
            when (val n = SyncNames.parse(name)) {
                is SyncNames.Snap -> n.device == p.vault.manifest.sync?.deviceId && DeviceRecordV1.openSnapshot(bytes, keys.syncKey, vaultId, area, n.device).second.use { (it.meta.tombstone(gone.id)?.clock ?: 0L) >= gone.clock }
                is SyncNames.Log -> n.device == p.vault.manifest.sync?.deviceId &&
                    DeviceRecordV1.openChange(bytes, keys.syncKey, vaultId, area, n.device, n.n).ops.any { it.kind == SyncOp.PURGE && it.targetItem == gone.id && it.clock >= gone.clock }
                else -> false
            }
        }
    }

    /** Every record on [drive] about [id], for a failure. */
    private fun whoNames(drive: TestDrive, id: ObjectId): String = with(phones.first().vault) {
        drive.files.entries.mapNotNull { (name, bytes) ->
            val about = when (val n = SyncNames.parse(name)) {
                is SyncNames.Snap -> DeviceRecordV1.openSnapshot(bytes, keys.syncKey, vaultId, area, n.device).let { (at, s) ->
                    s.use { "n $at: ${if (it.manifest.items.any { i -> i.id == id }) "holds it" else "-"} ${it.meta.item(id)?.clocks?.maxOfOrNull { c -> c.clock }} copy ${it.meta.item(id)?.driveCopy?.id} purged ${it.meta.tombstone(id)?.clock}" }
                }
                is SyncNames.Log -> DeviceRecordV1.openChange(bytes, keys.syncKey, vaultId, area, n.device, n.n).ops.filter { it.targetItem == id }.joinToString { "op ${it.kind} at ${it.clock} copy ${it.meta?.driveCopy?.id}" }.ifEmpty { null }
                is SyncNames.Revoke -> DeviceRecordV1.openRevoke(bytes, keys.syncKey, vaultId, area, n.by).toString()
                else -> null
            }
            about?.let { "$name $it" }
        }.joinToString("\n") + "\n" + phones.joinToString("\n") { "$it ${it.vault.manifest.sync?.deviceId} has it: ${it.items.any { i -> i.id == id }}, removed ${it.removed}, copy ${it.vault.manifest.sync?.meta?.item(id)?.driveCopy?.id}, here ${it.disk.exists(it.vault.paths.blob(id))}, " +
            "drive ${it.states.read().drive?.let { d -> "${d.account} ${d.deleting}" }}, holds ${it.vault.manifest.backupOnly.flatMap { h -> h.items.filter { i -> i.id == id }.map { i -> "${h.place} ${i.copy?.id}" } }}, quality ${it.vault.manifest.sync?.meta?.quality}, " +
            "removals ${it.vault.manifest.sync?.removals?.filter { r -> id.toHex() in r.name }}" } +
            "\n" + drives.entries.joinToString { (a, d) -> "$a: original ${SyncNames.blob(id) in d.files}, copies ${phones.mapNotNull { it.vault.manifest.sync?.meta?.item(id)?.driveCopy?.id }.distinct().filter { SyncNames.blob(it) in d.files }}" }
    }

    /**
     * §26.9: a file that another phone took away while this one was on its way into the set, or was sending, is here, so the
     * next sync sends it again. That holds only for a phone of the set that has it. One that went to the other account, or has it only there, sends it here
     * when all are on one again, and one that has the original where the record names a copy says so: [settle] sees to both.
     */
    private fun isSentAgain(id: ObjectId, account: String) = phones.any { p ->
        p.inSet && !p.removed && p.items.any { it.id == id } && (p.vault.hasContainer(id) || p.vault.manifest.backupOnly.any { h -> h.place != account && h.items.any { it.id == id } })
    }

    /**
     * Known, and not part of this (reported): the others deleted an item, the last phone with its preview lost its index and gave
     * it a grey one, and "Keep" brings back the record that names the old preview. The photo is there, its preview nowhere.
     */
    private fun lacksOnlyAPreview(id: ObjectId, told: PullResult.Merged, drive: TestDrive): Boolean {
        val preview = told.shared.items.first { it.id == id }.thumbId
        return "lost its index" in did && SyncNames.blob(told.shared.meta.item(id)?.driveCopy?.id ?: id) in drive.files && phones.none { it.inSet && !it.removed && it.disk.exists(it.vault.paths.thumb(preview)) }
    }

    /**
     * Known, and not part of this (reported): when a phone deleted an item, folded that into a snapshot and is removed before the
     * others wrote one of their own, a phone that joins right then hears of the item and not of the delete. The same when that
     * phone's own snapshot has a later change of the item that nobody took over any more. And one that heard of the item and never
     * got its file keeps the entry, if it removes the phone that deleted it before it hears of that.
     */
    private fun isDeleteOfARemovedPhone(id: ObjectId, account: String) =
        id in deleted && phones.any { it.removed || it.joinedAgain } && phones.none { p -> p.inSet && !p.removed && p.account == account && p.items.any { it.id == id } && (p.vault.hasContainer(id) || p.vault.manifest.backupOnly.any { h -> h.place == account && h.items.any { it.id == id } }) }

    private fun told(drive: TestDrive): PullResult.Merged {
        val v = phones.first().vault
        val nothing = object : SyncPieces {
            override fun has(name: String) = false
            override fun open(name: String): FileSource? = null
            override fun receive(name: String, size: Long, read: (from: Long, toInclusive: Long) -> ByteArray) = Unit
        }
        val sync = SetSync(drive, SyncKeys(v.keys.syncKey, v.keys.backupInfoKey, v.vaultId, v.area), nothing, now)
        return sync.joinPull(sync.newDevice(setId)) as PullResult.Merged
    }

    private fun state(p: Phone) = with(p.vault.manifest.sync!!) { "$deviceId next $nextN seen $seen pending ${pending?.ops?.map { "${it.kind} ${it.targetItem}" }} listed ${p.vault.manifest.backupOnly.map { h -> h.place to h.items.map { it.id } }} held ${heldDeletes?.ops?.size} revoked $revoked" }

    /**
     * Known: a phone heard of a photo on one account, went to another before the file came, and so has nothing to send with its `put item`, which waits on
     * purpose: a record is not sent without its file. Nothing is missing by that only while the whole file is on another phone or on an account, so
     * that is asked here too (seed 538456739).
     */
    private fun waitsForItsFile(p: Phone, id: ObjectId): Boolean {
        if (!p.isLate(id)) return false
        val forms = (phones.mapNotNull { it.vault.manifest.sync?.meta?.item(id)?.driveCopy?.id } + id).distinct()
        fun onPhone(q: Phone, piece: ObjectId) = q.vault.paths.blob(piece).let { if (q.disk.exists(it)) q.disk.readBytes(it) else null }
        if (forms.any { onPhone(p, it) != null }) return false
        return forms.any { f -> phones.any { q -> q !== p && isWhole(f, id, onPhone(q, f)) } || drives.values.any { isWhole(f, id, it.files[SyncNames.blob(f)]) } }
    }

    /** All phones come home, are updated, answer what they are asked and sync until nothing moves: then they agree. */
    private fun settle() {
        log += "$count  all settle"
        settles = true
        for (p in phones) deletesOnDrive(p)
        for (p in phones.filter { it.inSet }) {
            p.old = false
            if (!p.driveIsOn) p.goTo(p.account)
            // What only the other account has can be on no other phone: its owner fetches it from there.
            // So does one whose set there another phone deleted meanwhile: its own hold is elsewhere, and that one just went.
            val away = p.vault.manifest.backupOnly.filter { it.place != home }.flatMap { h -> h.items.map { it.id } }.toSet() -
                p.vault.manifest.backupOnly.filter { it.place == home }.flatMap { h -> h.items.filter { SyncNames.blob(it.copy?.id ?: it.id) in drives.getValue(home).files }.map { it.id } }.toSet()
            for (id in away) {
                // None by now: it came back with another whose file is the same.
                val holds = p.vault.manifest.backupOnly.filter { h -> h.place != home && h.items.any { it.id == id } }.ifEmpty { null } ?: continue
                var end = BroughtBack.NOT_THERE
                for (hold in holds) if (end != BroughtBack.HERE) {
                    end = if (hold.kind == BackupHold.FOLDER) p.vault.bringBackFromFolder(p.setIn(hold.place!!, hold.setId), id) else p.vault.bringBackFromDrive(drives.getValue(hold.place!!), id)
                }
                // One that was removed has no say in when the set goes.
                // Nor has one that joined again on another account, which has no note on this one any more (open fault f), so the set may be deleted under
                // it. Only of a photo that the owner deleted meanwhile on the others: any other must still come (seed 781860355).
                val wentUnderIt = p.joinedAgain && id in deleted && id in mayBeGone
                if (end != BroughtBack.HERE && !p.removed && p.mustStay(id) && !wentUnderIt) fail("$p cannot bring $id back from ${holds.map { it.place }}: $end")
            }
            if (p.account != home) p.goTo(home)
        }
        repeat(5) { round ->
            for (p in phones) { // in the first round one may still wait for the turn of another
                ms += 1000
                p.sync()
                if (answer(p, keep = round == 0 && chance(50))) p.sync()
            }
            check(settled = round > 0)
        }
        val active = phones.filter { it.inSet }
        // An entry whose file never came and is deleted by now: known, see [isDeleteOfARemovedPhone].
        fun isBare(p: Phone, id: ObjectId) = id in deleted && !p.vault.hasContainer(id) && id !in p.listed()
        fun shown(p: Phone) = p.items.filterNot { isBare(p, it.id) }.associate { i ->
            i.id to listOf(i.caption, i.favourite, i.deletedAt, p.vault.manifest.albums.filter { it.id in i.albumIds }.map { it.name }.sorted())
        }
        val first = shown(active.firstOrNull() ?: return) // each removed another
        for (p in active) {
            // 7. They show the same.
            if (shown(p) != first) log += "$p: ${state(p)}, ${active.first()}: ${state(active.first())}"
            if (shown(p) != first) fail("$p and ${active.first()} differ: ${(shown(p).entries - first.entries)} / ${(first.entries - shown(p).entries)}\n" +
                ((shown(p).entries - first.entries) + (first.entries - shown(p).entries)).map { it.key }.distinct().joinToString("\n--\n") { whoNames(drives.getValue(home), it) })
            // 3. What was deleted for good stays away.
            val back = p.items.filter { it.id in deleted && it.id !in mayReturn }
            if (back.isNotEmpty()) fail("$p has ${back.map { it.id }} back")
            // Nor does "Share" bring back what was deleted before it.
            val stays = p.items.filter { i ->
                // Unless the other phone made its smaller copy before it could hear of the delete: a later change wins, as ever (seed 635648040).
                val m = p.vault.manifest.sync?.meta?.item(i.id)
                i.id in mustGo && !(m?.driveCopy != null && (m.clocks.maxOfOrNull { it.clock } ?: 0L) > mustGoAt.getValue(i.id))
            }
            if (stays.isNotEmpty()) fail("$p still has ${stays.map { "${it.id}: ${mustGo[it.id]}\n${whoNames(drives.getValue(home), it.id)}" }}")
            val waits = p.vault.activeSync!!.pending?.ops.orEmpty().filterNot { op -> op.targetItem?.let { isBare(p, it) || op.kind == SyncOp.PUT_ITEM && waitsForItsFile(p, it) } == true }
            if (waits.isNotEmpty()) fail("$p still has changes to send: ${state(p)}")
        }
        if (SyncNames.HEAD in drives.getValue(home).files) fail("a head is left")
        touched.clear()
        touchedAll.clear()
        mustGo.clear()
        settles = false
    }

    /**
     * Recently deleted is emptied on every phone, as the app does it when it opens: with the set read again first, since what a phone
     * read 31 days ago says nothing of today; one that is in no set, or has Drive off, asks nobody. All agreed just before, so
     * what goes is what the owner left in there; one that an owner took out again, and that a phone still shows in there, is lost now
     * for every phone. A restore that nobody heard of wins since 2026-12-26, but [binned] stays as wide as it is: a phone that
     * was removed, or that lost its index, tells nobody of its restore any more.
     */
    private fun thirtyDaysPass() {
        log += "$count  30 days pass"
        ms += 31L * 24 * 60 * 60 * 1000
        for (p in phones) {
            val due = p.items.filter { it.deletedAt != 0L }.map { it.id }
            val wrong = due.filter { it !in binned && it !in deleted }
            if (wrong.isNotEmpty() && p.inSet && !p.removed) fail("$p empties Recently deleted of $wrong, which the owner took out\n${wrong.joinToString("\n") { whoNames(drives.getValue(home), it) }}")
            delete(p, due - wrong.toSet())
            p.sync()
            p.vault.purgeExpired(ms)
        }
        did("30 days pass")
    }

    fun run(actions: Int) {
        val a = Phone("P0", MemoryFileSystem())
        TestVaultsV2.create(a.disk, bytes).lock()
        phones += a
        AutoBackupStateStore(a.disk).write(AutoBackupState(drive = DriveDestinationState(home, qualityAsked = true), folder = if (chance(60)) FolderDestinationState(FOLDERS[0], "") else null))
        a.open()
        repeat(4) { add(a) }
        // Some sets come from version 0.2.0: a head, every piece, no `keys`.
        if (chance(30)) {
            for (item in a.items) {
                a.drive.files[SyncNames.blob(item.id)] = a.disk.readBytes(a.vault.paths.blob(item.id))
                a.drive.files[SyncNames.thumb(item.thumbId)] = a.disk.readBytes(a.vault.paths.thumb(item.thumbId))
            }
            a.drive.files[SyncNames.HEAD] = headOf(a, 7)
        }
        a.vault.attachToSet(a.drive, setId, now)
        a.sync()
        if (a.folder != null) a.sets.startSet(a.vault)
        drives.values.forEach { it.givesSha = chance(80) }
        // Half of the seeds with the switch on begin with a new phone of step 2.
        join(newest = cloud && small == 0L)
        check()
        while (count < actions) {
            count++
            step()
            check()
            if (count % 50 == 0) {
                settle()
                // A purge is known for 180 days: not all of them in one run.
                if (chance(40)) { thirtyDaysPass(); settle() }
            }
        }
        settle()
        thirtyDaysPass()
        settle()
    }

    private companion object {
        val FOLDERS = listOf("content://tree/1", "content://tree/2")
    }

    override fun close() = phones.forEach { runCatching { it.vault.lock() } }
}
