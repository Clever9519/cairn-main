package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.auto.AutoBackupModel
import com.cairnlabs.core.backup.auto.AutoBackupPlatform
import com.cairnlabs.core.backup.auto.AutoBackupState
import com.cairnlabs.core.backup.auto.AutoBackupStateStore
import com.cairnlabs.core.backup.auto.BackupInterval
import com.cairnlabs.core.backup.auto.BackupRun
import com.cairnlabs.core.backup.auto.BackupTurn
import com.cairnlabs.core.backup.auto.DestinationKind
import com.cairnlabs.core.backup.auto.IosBackupRunner
import com.cairnlabs.core.backup.auto.LocalPieces
import com.cairnlabs.core.backup.auto.NowJob
import com.cairnlabs.core.backup.auto.PhoneConditions
import com.cairnlabs.core.backup.auto.PickedFolder
import com.cairnlabs.core.backup.auto.PowerWait
import com.cairnlabs.core.backup.auto.autoBackupTroubleFor
import com.cairnlabs.core.backup.auto.iphoneBackupSets
import com.cairnlabs.core.backup.auto.mayTurnAFolderOn
import com.cairnlabs.core.backup.set.BackupDestination
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.FolderHeadSwap
import com.cairnlabs.core.backup.set.FolderOps
import com.cairnlabs.core.backup.set.FolderSetSource
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.backup.set.SetStatus
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.session.BackgroundTime
import com.cairnlabs.core.session.LockManager
import com.cairnlabs.core.ui.BackupPageView
import com.cairnlabs.core.ui.IphoneBackupTop
import com.cairnlabs.core.ui.VaultWords
import com.cairnlabs.core.ui.backupChanges
import com.cairnlabs.core.ui.backupPageView
import com.cairnlabs.core.ui.iphoneBackupCard
import com.cairnlabs.core.ui.iphoneBackupTop
import com.cairnlabs.core.ui.iphoneBackupView
import java.util.concurrent.ConcurrentLinkedDeque

/** The decoys an open iPhone may meet (spec §2, `holdsADecoysAreas`); the app does not know the last three as one. */
internal enum class FolderDecoy(val pin: ByteArray) {
    KNOWN(TestVaultsV2.otherPin),
    A_DECOYS_DECOY("8642".encodeToByteArray()),

    /** The decoy's own part of the index does not open, and its 12 words made it anew. */
    INDEX_DAMAGED(TestVaultsV2.otherPin),

    /** The same with the whole file gone, so for the main vault too. */
    INDEX_MISSING(TestVaultsV2.otherPin),
}

/**
 * One iPhone with the backup to a folder: real vaults, backup set, page model, runner, [BackupTurn], battery wait and lock, wired as IosBackups, IosBackup and
 * IosAppHost do (`IosFolderTurnSourceTest` holds those to it). The folder is in memory and does what IosFolderDestination does, one step after the other.
 */
internal class FolderIphone {
    companion object {
        const val OWNERS = "Owner's Backups"
        const val DAY = 86_400_000L
    }

    var ms = 1_765_000_000_000L
    val disk = MemoryFileSystem()
    val noBackup = MemoryFileSystem()
    val states = AutoBackupStateStore(noBackup)
    val bundles = BackupSetStore(noBackup)

    /** What the Files app has: each set's files, by the place and the set's name there. */
    val inFiles = LinkedHashMap<String, LinkedHashMap<String, ByteArray>>()
    var reachable = true
    var picks = PickedFolder("place 1", OWNERS)

    /** Whether the open vault may have a folder at all, before the folder is tried. */
    var mayHaveIt: (UnlockedVaultV2) -> Boolean = { mayTurnAFolderOn(it, sets.standing(it), states.readIfIntact()) }

    /** Called before each single step in a folder: a look, a chunk, a rename, a delete. */
    var onStep: (String) -> Unit = {}

    private val onMain = ConcurrentLinkedDeque<() -> Unit>()
    private val onWorker = ConcurrentLinkedDeque<() -> Unit>()
    private val onRuns = ConcurrentLinkedDeque<() -> Unit>()

    private inner class Folder(place: String, setHex: String, private val stop: () -> Boolean) : BackupDestination, FolderOps {
        private val files = inFiles.getOrPut("$place/$setHex") { LinkedHashMap() }

        private fun goOn() {
            if (stop()) throw DestinationException(Problem.FAILED)
        }

        private fun <T> guarded(what: String, block: () -> T): T {
            goOn()
            onStep(what)
            if (!reachable) throw DestinationException(Problem.UNREACHABLE)
            return block()
        }

        override fun list(): Set<String> = guarded("list") {
            files.keys.removeAll { it.endsWith(".part") }
            files.keys.toSet()
        }
        override fun put(name: String, piece: RandomAccessSource) = writeSynced(name, piece)
        override fun putHead(head: RandomAccessSource) = FolderHeadSwap.replace(this, head)
        override fun holdsHead(head: ByteArray) = FolderHeadSwap.holds(this, head)
        override fun exists(name: String) = guarded("look for $name") { name in files }
        override fun open(name: String): FileSource = guarded("read $name") {
            val bytes = files.getValue(name)
            object : FileSource {
                override val size = bytes.size.toLong()
                override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
                    bytes.copyInto(into, offset, position.toInt(), position.toInt() + length)
                }
                override fun close() = Unit
            }
        }
        override fun delete(name: String) = guarded("delete $name") { files.remove(name); Unit }
        override fun rename(from: String, to: String) = guarded("rename $from") {
            goOn()
            files[to] = files.remove(from)!!
        }
        override fun writeSynced(name: String, source: RandomAccessSource) = guarded("begin $name") {
            val part = "$name.part"
            try {
                val all = bytesOf(source)
                val half = all.size / 2
                for ((from, to) in listOf(0 to half, half to all.size)) {
                    goOn()
                    onStep("write $name from $from")
                    files[part] = (files[part] ?: ByteArray(0)) + all.copyOfRange(from, to)
                }
                onStep("move $name")
                goOn()
                files[name] = files.remove(part)!!
            } catch (e: Throwable) {
                files.remove(part)
                throw e
            }
        }
    }

    // ---- As IosBackups ----

    var batteryIsLow = false
    private val power = PowerWait(low = { batteryIsLow }, watch = { })
    private val turn = BackupTurn(openNow = { lock.vault }, owns = { sets.owns(it) })
    var plans = 0
        private set

    val runner: IosBackupRunner = IosBackupRunner(
        states, headHere = { bundles.read()?.headGeneration },
        copy = { stop ->
            BackupRun(
                DestinationKind.FOLDER, bundles, states,
                open = { s, setId, _ -> s.folder?.let { Folder(it.treeUri, BackupSetV1.folderName(setId), stop) } },
                pieces = LocalPieces(disk)::open, openVaultIsAhead = { sets.bundleIsBehind() }, now = { ms },
            ).run(stop) { _, _ -> }
        },
        interrupt = { }, queue = onRuns::addLast, post = onMain::addLast, later = { _, _ -> }, backgroundTime = BackgroundTime { { } },
        plan = { at -> if (at != null) plans++ }, clock = { ms },
        batteryLow = power::isLow, waitForPower = { then -> power.until("folder", then) }, mayRun = { turn.mayRun(it) },
    )
    val sets: BackupSets = iphoneBackupSets(
        bundles, states, { ms },
        beforeForget = {
            runner.cancel()
            onRuns.addLast { if (bundles.read() == null && states.read().drive == null) bundles.forget() }
        },
    )
    val lock: LockManager = LockManager(
        clock = { 0L }, background = onWorker::addLast,
        beforeLock = { v ->
            turn.locking(v)
            val seal = sets.sealAtLock(v)
            onWorker.addLast {
                if (seal != null) runCatching(seal)
                runCatching { sets.locked(v) }
                runner.ifDue()
            }
        },
        onLocked = { page?.locked() },
        afterUnlock = { v ->
            runCatching { sets.afterUnlock(v) }
            runner.ifDue()
        },
    )
    private var page: AutoBackupModel? = null
    lateinit var auto: AutoBackupModel

    // ---- As IosAppHost ----

    private fun newAutoBackup(v: UnlockedVaultV2) = AutoBackupModel(
        v, sets, states,
        object : AutoBackupPlatform {
            override fun pickFolder(onResult: (PickedFolder?) -> Unit) = onResult(picks)
            override fun probe(folder: PickedFolder): Boolean = mayHaveIt(v) && reachable
            override fun release(treeUri: String) = Unit
            override fun authorizeDrive(account: String?, onFailed: () -> Unit, onResult: (String?) -> Unit) = onFailed()
            override fun revokeDrive(account: String) = Unit
            override fun schedule(state: AutoBackupState) = runner.planNext()
            override fun runNow(kind: DestinationKind) = if (kind == DestinationKind.FOLDER) runner.now() else Unit
            override fun cancel(kind: DestinationKind) = if (kind == DestinationKind.FOLDER) runner.cancel() else Unit
            override fun cancelAll() = runner.cancel()
            override fun nowJob(kind: DestinationKind) = if (kind == DestinationKind.FOLDER) runner.nowJob() else NowJob.NONE
            override fun conditions() = PhoneConditions(connected = true, unmetered = true, batteryLow = false)
            override fun askNotifications() = Unit
            override fun now() = ms
        },
        worker = onWorker::addLast, main = onMain::addLast,
    )

    /** What the main thread does in one go as a vault is opened (`vaultReady`). Nothing that it queued has run yet. */
    fun comesIn(v: UnlockedVaultV2): UnlockedVaultV2 {
        v.syncClock = { ms }
        runner.vaultOpened()
        lock.unlocked(v)
        auto = newAutoBackup(v).also { page = it }
        return v
    }

    fun arrives(v: UnlockedVaultV2): UnlockedVaultV2 = comesIn(v).also { settle() }

    fun locks() {
        lock.lockNow()
        settle()
    }

    fun settle() = settle(listOf(onMain, onWorker, onRuns))

    /** From inside a copy: everybody else gets on, while that one has still not ended. */
    fun settleMeanwhile() = settle(listOf(onMain, onWorker))

    private fun settle(queues: List<ConcurrentLinkedDeque<() -> Unit>>) {
        var left = 5_000
        while (true) {
            ms += 100
            val block = queues.firstNotNullOfOrNull { it.pollFirst() } ?: return
            block()
            check(left-- > 0)
        }
    }

    /** iPhone gives time in the background. What it is told, null when it is never told. */
    fun backgroundTime(): Boolean? {
        var told: Boolean? = null
        runner.inBackground { check(told == null); told = it }
        settle()
        return told
    }

    /** iPhone says that the battery changed. */
    fun charging() {
        batteryIsLow = false
        power.changed()
        settle()
    }

    // ---- As IosBackup: what the page has, and what it lets anybody tap ----

    private val v: UnlockedVaultV2 get() = lock.vault!!
    val folderOn: Boolean get() = auto.state.folder != null
    private val ready: Boolean get() = auto.visible && !auto.busy
    fun chooseFolder(place: String, label: String) {
        picks = PickedFolder(place, label)
        if (ready && v.wordsSaved) if (folderOn) auto.chooseFolderAgain() else auto.turnFolderOn()
        settle()
    }
    fun tapsBackUpNow() {
        if (ready && folderOn && v.wordsSaved) auto.backUpNow()
    }
    fun backUpNow() {
        tapsBackUpNow()
        settle()
    }
    fun turnFolderOff() {
        if (ready && folderOn) auto.turnFolderOff()
        settle()
    }
    fun setInterval(to: BackupInterval) {
        if (ready && folderOn) auto.setInterval(to)
        settle()
    }

    private fun IphoneBackupTop.words() = iphoneBackupCard(this).let { c ->
        listOf(title, line, part, whole, running, problem, cat, mainButton, mainStep, mainReady, secondButton, switchesGrey, c.title, c.line, c.warns, c.button, c.step)
    }

    private fun top(view: BackupPageView, ready: Boolean, backingUp: Boolean) = iphoneBackupTop(view, ready, backingUp, false, v.manifest.lastBackupAt).words()

    /** Everything that the page, its ring, the Vault tab's card and row, Photos' card and Get Started have to say of a backup. */
    fun shown(): List<Any?> {
        auto.refresh()
        settle()
        val status = sets.status(v)
        val view = backupPageView(auto, ms, v.wordsSaved, changes = backupChanges(v, ms))
        val saved = states.read()
        return listOf(
            "ring and card ${top(view, ready, auto.backingUp)}", "row ${if (folderOn) VaultWords.ON else VaultWords.OFF}", "folder ${auto.state.folder?.label}",
            "account ${view.state.drive?.account}", "old backup ${view.oldBackup}", "copying ${auto.copying(DestinationKind.FOLDER)}",
            "asked ${auto.requestedLine(DestinationKind.FOLDER)}", "says ${auto.message}",
            "trouble ${autoBackupTroubleFor(status, { saved }, ms)?.detail}", "last ${if (status == SetStatus.OWNED) saved.lastSuccessAt else 0}", "guide ${status == SetStatus.OWNED && saved.folder != null}",
        )
    }

    /** What a vault says on a phone where no backup was ever set up. "How Often" is not drawn while no place is on. */
    fun nothing(): List<Any?> {
        val blank = BackupPageView(known = true, state = AutoBackupState(), now = ms, wordsSaved = v.wordsSaved, changes = backupChanges(v, ms))
        return listOf(
            "ring and card ${top(iphoneBackupView(blank), true, false)}", "row ${VaultWords.OFF}", "folder null", "account null", "old backup null",
            "copying null", "asked null", "says null", "trouble null", "last 0", "guide false",
        )
    }

    fun files(): Map<String, String> = inFiles.flatMap { (set, f) -> f.map { (name, bytes) -> "$set/$name" to shaOf(bytes) } }.toMap()

    fun hasAll(v: UnlockedVaultV2): Boolean = v.manifest.items.all { item -> inFiles.values.any { BackupSetV1.pieceName(item.id, ItemKind.BLOB) in it && ("head" in it || "head.new" in it) } }

    /** What a new phone gets from the folder with the owner's 12 words: every item's bytes. Fails when a copy is not whole. A repair without the index starts a new set beside the old one: the newest counts. */
    fun restored(): Set<String> = inFiles.entries.filter { (_, f) -> "head" in f || "head.new" in f }.map(::restoredFrom).onEach { (_, leftOut) -> check(leftOut == 0) { "$leftOut left out" } }.last().first

    /** The same where the only copy there is may lack files: what comes back, and how many the new phone is told are missing. Null: it finds no backup. */
    fun restoredPart(): Pair<Set<String>, Int>? = if (hasAHead()) restoredFrom(inFiles.entries.single()) else null

    /** What a new phone takes for a backup. */
    fun hasAHead() = inFiles.values.any { "head" in it || "head.new" in it }

    private fun restoredFrom(entry: Map.Entry<String, Map<String, ByteArray>>): Pair<Set<String>, Int> {
        val there = MemoryFileSystem()
        val (set, files) = entry
        val dir = "sets/${set.substringAfter('/')}"
        there.createDirectories(dir)
        for ((name, bytes) in files) there.writeDurably("$dir/$name", bytes)
        val made = TestVaultsV2.phrase().use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromSet(FolderSetSource(there, dir), p, "5555".encodeToByteArray(), TestVaultsV2.hardware, TestVaultsV2.PARAMETERS)
        }
        return made.vault.use { v -> contents(v) to made.leftOut }
    }

    fun contents(v: UnlockedVaultV2): Set<String> = v.manifest.items.map { shaOf(TestVaultsV2.readAll(v, it)) }.toSet()

    // ---- The vaults ----

    fun addPhoto(v: UnlockedVaultV2, seed: Int) = v.addItem(TestVaultsV2.photo(ms), TestVaultsV2.source(TestVaultsV2.content(500, seed)), null)

    /** The owner's vault, its decoy, and that one's own. */
    fun vaults(): UnlockedVaultV2 {
        val v = TestVaultsV2.create(disk)
        repeat(2) { addPhoto(v, it) }
        TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
        TestVaultsV2.open(disk, TestVaultsV2.otherPin).use { decoy ->
            addPhoto(decoy, 9)
            RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 3 + 2).toByte() }).use { p -> decoy.setUpDecoy(FolderDecoy.A_DECOYS_DECOY.pin, p, TestVaultsV2.hardware) }
        }
        TestVaultsV2.open(disk, FolderDecoy.A_DECOYS_DECOY.pin).use { addPhoto(it, 11) }
        return v
    }

    /** The owner backs up to a folder, "after changes", and it is all there. */
    fun ownerBacksUp(v: UnlockedVaultV2) {
        chooseFolder("place 1", OWNERS)
        check(sets.status(v) == SetStatus.OWNED && hasAll(v))
    }

    /** The phone's list of the backup, which says whose it is, is lost or damaged. The settings stay. */
    fun loseTheList(damaged: Boolean) {
        if (!damaged) return bundles.forgetBundle()
        val b = noBackup.readBytes("backupset/sealed")
        b[b.size / 2] = (b[b.size / 2].toInt() xor 1).toByte()
        noBackup.writeDurably("backupset/sealed", b)
    }

    /** That decoy, opened; for one that has to be repaired first, after its repair. */
    fun decoy(decoy: FolderDecoy): UnlockedVaultV2 {
        when (decoy) {
            FolderDecoy.KNOWN, FolderDecoy.A_DECOYS_DECOY -> return TestVaultsV2.open(disk, decoy.pin)
            FolderDecoy.INDEX_DAMAGED -> damageIndexOf(TestVaultsV2.otherPin)
            FolderDecoy.INDEX_MISSING -> disk.delete("vault/index")
        }
        return TestVaultsV2.otherPhrase().use { p -> repaired(p, decoy.pin) }
    }

    fun damageIndexOf(pin: ByteArray) {
        val area = TestVaultsV2.open(disk, pin).use { it.area }
        val index = disk.readBytes("vault/index")
        val at = 16 + area * IndexFileV2.parse(index).recordLength
        for (i in at until at + 200) index[i] = (index[i].toInt() xor 0x55).toByte()
        disk.writeDurably("vault/index", index)
    }

    fun repaired(words: RecoveryPhrase, pin: ByteArray): UnlockedVaultV2 =
        VaultStoreV2(disk).repairWithPhrase(words, pin, TestVaultsV2.hardware, now = ms).also { check(it.rebuiltIndex) }.vault

    /** The owner's vault again after [decoy] was. */
    fun mainAfter(decoy: FolderDecoy): UnlockedVaultV2 =
        if (decoy == FolderDecoy.INDEX_MISSING) TestVaultsV2.phrase().use { repaired(it, TestVaultsV2.pin) } else TestVaultsV2.open(disk)
}
