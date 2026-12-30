package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.dateForChoice
import com.cairnlabs.core.backup.set.ArrivingFiles
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.HeldItem
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.sync.SyncNames

/*
 * docs/DESIGN_CLOUD_2.md, part C: which files of its own backup this phone wants, and how those that arrived come into the vault. The queue itself is
 * [com.cairnlabs.core.backup.auto.DownloadQueue]; the job's half, which has no key, is [com.cairnlabs.core.backup.auto.LockedQueue].
 */

/** The items that the list says are in the set [setId] on [account], each with the form that is there. */
internal fun ManifestV2.heldIn(setId: ObjectId, account: String): Map<ObjectId, HeldItem> =
    backupOnly.filter { it.kind == BackupHold.DRIVE && it.setId == setId && it.place.equals(account, ignoreCase = true) }.flatMap { it.items }.associateBy { it.id }

/**
 * The names of what is to be fetched from the set [setId] on [account], in this order: the notes, the journal and the history, which are read without asking;
 * the previews; the files that are [chosen]. Each newest first. Only what [lacks] says is not here. Nothing of Recently deleted, unless [alsoDeleted]: before
 * a set goes, every item that it alone has must be here.
 */
internal fun ManifestV2.filesToFetch(
    setId: ObjectId,
    account: String,
    alsoDeleted: Boolean = false,
    lacks: (name: String) -> Boolean = { true },
    chosen: (ItemV2) -> Boolean,
): List<String> {
    val held = heldIn(setId, account)
    val live = items.filter { (alsoDeleted || it.deletedAt == 0L) && it.pendingFold == null }.sortedByDescending(::dateForChoice)
    fun file(item: ItemV2) = held[item.id]?.let { SyncNames.blob(it.copy?.id ?: it.id) }
    val (notes, others) = live.partition { it.mediaType == ItemV2.MEDIA_NOTE || it.isHistoryItem }
    return (notes.mapNotNull(::file) + live.map { SyncNames.thumb(it.thumbId) } + others.filter(chosen).mapNotNull(::file)).distinct().filter(lacks)
}

/** Whether a file of the backup is still to be fetched, by its name there: the preview of an item, or a file that the list names, and not here. Asked of the index and the folders as they are now. */
internal fun UnlockedVaultV2.stillWanted(): (String) -> Boolean {
    val index = manifest
    val previews = index.items.mapTo(HashSet()) { SyncNames.thumb(it.thumbId) }
    fsForSync.list(paths.thumbs).forEach { previews -= it }
    val listed = index.listedItems()
    val formsOf = index.formsOfAll()
    val files = HashSet<String>()
    for (item in index.items) if (item.id in listed && !hasContainer(item.id)) for (form in formsOf(item.id)) files += SyncNames.blob(form?.id ?: item.id)
    return { it in previews || it in files }
}

/** Items whose files only a backup has, and how large those are as they are stored there. */
data class OnlyThere(val items: Int, val bytes: Long)

/**
 * What cannot be opened any more once Drive backup is off, or on another account: the items on the list that are not here, in the Drive holds that [which]
 * names (a set and its account), and that the folder [folder], the one that is on now, does not have by the list. Recently deleted counts too, unless [alsoDeleted] is off:
 * it may be put back.
 */
internal fun UnlockedVaultV2.onlyOnDrive(folder: String?, alsoDeleted: Boolean = true, which: (BackupHold) -> Boolean): OnlyThere {
    val index = manifest
    val drive = index.backupOnly.filter { it.kind == BackupHold.DRIVE }
    // Another Drive hold that stays within reach has it as well.
    val elsewhere = index.heldAt(BackupHold.FOLDER, folder) + drive.filterNot(which).flatMap { h -> h.items.map { it.id } }
    val sizes = index.items.filter { alsoDeleted || it.deletedAt == 0L }.associate { it.id to it.plaintextSize }
    val only = drive.filter(which).flatMap { it.items }.filter { it.id !in elsewhere && it.id in sizes }.associateBy { it.id }.filterKeys { !hasContainer(it) }
    return OnlyThere(only.size, only.values.sumOf { ContainerV2.containerSize(ItemKind.BLOB, it.copy?.plaintextSize ?: sizes.getValue(it.id)) })
}

/**
 * Which item a file of the backup is for, by the file's name there: a preview, or a file that the list, or a photo's record, names. For one round of many
 * files: it goes through the index once, and again only when that is another one.
 */
internal class FilesByName {
    class Of(val item: ItemV2, val form: com.cairnlabs.core.format.v2.DriveCopy?)

    private var made: ManifestV2? = null
    private val previews = HashMap<ObjectId, ItemV2>()
    private val files = HashMap<String, Of>()

    fun preview(index: ManifestV2, id: ObjectId): ItemV2? = of(index).previews[id]

    fun file(index: ManifestV2, name: String): Of? = of(index).files[name]

    private fun of(index: ManifestV2): FilesByName {
        if (made === index) return this
        previews.clear()
        files.clear()
        val listed = index.listedItems()
        val formsOf = index.formsOfAll()
        for (item in index.items) {
            if (item.thumbId !in previews) previews[item.thumbId] = item
            // In the order in which they would be looked for, so the first that names a file has it.
            if (item.id in listed) for (form in formsOf(item.id)) SyncNames.blob(form?.id ?: item.id).let { if (it !in files) files[it] = Of(item, form) }
        }
        made = index
        return this
    }
}

/** What [takeInArrived] did. [items]: those whose file is here now. [bad]: files that do not open; asking for them again would bring the same. */
internal class TookIn(val items: Set<ObjectId>, val bad: Set<String>)

/** So many files are moved into place before the list is saved: a save is the whole index. What a stop leaves on the list is taken off at the next unlock (§8.4). */
private const val TAKE_IN_AT_ONCE = FREE_AT_ONCE

/**
 * The files that wait in [arriving], one at a time: each opened whole with this vault's key, renamed into `files/`, and then taken off the list, in the order of
 * §26.14. A file that is not all here yet stays while [wanted] names it. One that nothing on the list names any more, or that is here already, goes.
 *
 * [ask] runs before every part of a file and may throw to end it: the rest waits. [onIn] hears of the items after every save. Never on the main thread; the change
 * lock is held for the moves and the save alone, so whoever opens an item meanwhile does not wait for the others.
 */
internal fun UnlockedVaultV2.takeInArrived(arriving: ArrivingFiles, wanted: Set<String>, account: String?, ask: () -> Unit = {}, onIn: (Set<ObjectId>) -> Unit = {}): TookIn {
    val names = arriving.names()
    val came = HashSet<ObjectId>()
    val bad = HashSet<String>()
    if (names.isEmpty()) return TookIn(came, bad)
    ensureUnlocked()

    val index = manifest
    val byName = FilesByName()

    val whole = ArrayList<Pair<String, FilesByName.Of>>()
    fun save() {
        if (whole.isEmpty()) return
        val some = whole.toList()
        whole.clear()
        val now = change {
            // A sync may have said meanwhile that the set has the original.
            val (behind, still) = some.partition { (_, of) -> standsBehindTheOriginal(of.item.id, of.form, account) }
            behind.forEach { (name, _) -> arriving.drop(name) }
            val here = still.filter { (name, of) -> arriving.moveTo(name, paths.blob(of.form?.id ?: of.item.id)) }.map { it.second }
            for (of in here) {
                val named = manifest.sync?.meta?.item(of.item.id)?.driveCopy
                // One that only the list names, not the photo's record: the same save names it.
                if (of.form != null && of.form != named) takeOffWithPiece(of.item.id, of.form.id, asNow = HeldItem(of.item.id, of.form))
            }
            takeOffWhatIsHere()
            here.mapTo(HashSet()) { it.item.id }
        }
        came += now
        if (now.isNotEmpty()) onIn(now)
    }
    for (name in names) {
        ensureUnlocked()
        ask()
        val of = byName.file(index, name)
        if (of == null || hasContainer(of.item.id) || standsBehindTheOriginal(of.item.id, of.form, account, index)) {
            arriving.drop(name)
            continue
        }
        val piece = of.form?.id ?: of.item.id
        val size = of.form?.plaintextSize ?: of.item.plaintextSize
        val total = ContainerV2.containerSize(ItemKind.BLOB, size)
        val here = arriving.size(name)
        if (here < total) {
            if (name !in wanted) arriving.drop(name)
            continue
        }
        val opens = here == total && try {
            arriving.open(name)?.use { opensWhole(it, piece, size, ask) } == true
        } catch (e: UnsupportedFormatVersionException) {
            continue // of a newer app: it waits for this one's update
        }
        if (opens) whole += name to of else {
            arriving.drop(name)
            bad += name
        }
        if (whole.size >= TAKE_IN_AT_ONCE) save()
    }
    save()
    arriving.tidy()
    return TookIn(came, bad)
}

/**
 * A preview or a small file of this vault, [bytes] as the backup has them: opened whole, then in its place. False: it does not open. Null: no item names it any
 * more, or it is here. A file's item is still on the list then: the caller saves that for several at once ([takeOffWhatIsHere]). [byName]: the caller's own, one
 * for all the files of a round.
 */
internal fun UnlockedVaultV2.takeInPiece(name: String, bytes: ByteArray, account: String?, byName: FilesByName = FilesByName()): Boolean? {
    val piece = SyncNames.parse(name) as? SyncNames.Piece ?: return null
    val source = {
        object : com.cairnlabs.core.io.FileSource {
            override val size: Long get() = bytes.size.toLong()
            override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
                bytes.copyInto(into, offset, position.toInt(), position.toInt() + length)
            }
            override fun close() = Unit
        }
    }
    val index = manifest
    if (piece.thumb) {
        val item = byName.preview(index, piece.id) ?: return null
        if (fsForSync.exists(paths.thumb(piece.id))) return null
        if (!putPreview(name, piece.id, source())) return false
        forgetCached(item.id)
        return true
    }
    val of = byName.file(index, SyncNames.blob(piece.id)) ?: return null
    val (item, form) = of.item to of.form
    if (hasContainer(item.id) || standsBehindTheOriginal(item.id, form, account, index)) return null
    if (fetch(name, piece.id, form?.plaintextSize ?: item.plaintextSize) { source() } != true) return false
    val named = index.sync?.meta?.item(item.id)?.driveCopy
    if (form != null && form != named) takeOffWithPiece(item.id, piece.id, asNow = HeldItem(item.id, form))
    return true
}
