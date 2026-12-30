package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.format.v2.textReadingOn
import com.cairnlabs.core.format.v2.carriesSmart
import com.cairnlabs.core.format.v2.textForBackup

import com.cairnlabs.core.backup.set.BackupSetSource
import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnlockPath
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.engine.InsufficientSpaceException
import com.cairnlabs.core.engine.VaultAlreadyExistsException
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.format.Commit
import com.cairnlabs.core.format.MalformedManifestException
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.VaultStateRecord
import com.cairnlabs.core.format.WrongRecoveryPhraseException
import com.cairnlabs.core.format.v2.AnchorV2
import com.cairnlabs.core.format.v2.AttemptsV2
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.BackupV2
import com.cairnlabs.core.format.v2.BackupV2Writer
import com.cairnlabs.core.format.v2.ContainerContext
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.ContainerV2Writer
import com.cairnlabs.core.format.v2.DamagedV2Exception
import com.cairnlabs.core.format.v2.HeaderV2
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.format.v2.KeyRegionSealer
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.OpenedBackupSet
import com.cairnlabs.core.format.v2.OpenedBackupV2
import com.cairnlabs.core.format.v2.SlotPayload
import com.cairnlabs.core.format.v2.SlotRole
import com.cairnlabs.core.format.v2.SlotTable
import com.cairnlabs.core.format.v2.SlotsV2
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.RandomAccessSource

/** A backup was asked for while a capture was still being folded in (§15.3); the next unlock finishes it. */
class FoldPendingException internal constructor() : Exception("Unlock the vault again, then make the backup.")

/** P19.5: the owner skipped saving the 12 words, and a backup opens only with them; none is made until they are saved. */
class WordsNotSavedException internal constructor() : Exception("Save your recovery words first.")

/**
 * Writes this area to [sink] as one v2 backup (spec v2 §15) and returns its
 * size. Nothing is decrypted: the index is sealed afresh **without
 * `children`** (§15.3), and every container is copied byte for byte, each
 * item's then its thumbnail's. One consistent snapshot, under the change lock.
 *
 * @throws FoldPendingException if an entry still holds `pending_fold`.
 * @throws WordsNotSavedException if the owner has not saved the recovery words (P19.5).
 * @throws DamagedV2Exception if a container is missing or the wrong size.
 */
fun UnlockedVaultV2.exportBackup(sink: ByteSink, createdAt: Long): Long = makeBackupFile(sink, createdAt).bytes

/** What [makeBackupFile] wrote: [bytes] long, without [leftOut] items whose content is only in another backup (§8.4). */
class BackupFileMade(val bytes: Long, val leftOut: Int)

/** [exportBackup], which also says how many items it had to leave out, so that the owner can be told. */
fun UnlockedVaultV2.makeBackupFile(sink: ByteSink, createdAt: Long): BackupFileMade = change {
    if (manifest.items.any { it.pendingFold != null }) throw FoldPendingException()
    // P19.5: a backup no one can open is never made.
    if (manifest.wordsNotSaved) throw WordsNotSavedException()
    val slot = manifest.backupSlot ?: error("every v2 area has a backup slot")
    val fs = fsForDecoys
    // §8.4: a listed item with no file here has nothing to put in. One that is here all the same goes in.
    val away = manifest.listedItems().filterTo(HashSet()) { !hasContainer(it) }
    val (items, albums) = withoutItems(manifest.items, manifest.albums, away)
    val whole = manifestForBackup(if (away.isEmpty()) manifest else manifest.copy(items = items, albums = albums, backupOnly = emptyList()))
    for (item in whole.items) {
        requireSize(paths.blob(item.id), ContainerV2.containerSize(ItemKind.BLOB, item.plaintextSize))
        requireSize(paths.thumb(item.thumbId), ContainerV2.containerSize(ItemKind.THUMBNAIL, 0))
    }
    // P19.1: a backup never holds the words (the phrase opens it) nor the "not saved" flag. §27.7: of the smart index,
    // only text reading's switch and the words read from photos, each shard whose file is here. Never one that a delete on
    // a full phone left something in (§27.3).
    val text = whole.smart.textForBackup()?.let { t -> t.copy(shards = t.shards.filter { fs.exists(paths.blob(it.id)) && (it.containerSize > 0 || holdsOnlyItems(it)) }) }?.takeIf { !it.isEmpty }
    val forBackup = whole.copy(children = emptyList(), recoveryEntropy = null, wordsNotSaved = false, smart = text)
    val record = IndexFileV2.sealRecord(forBackup, area, keys.indexKey, vaultId, random)
    val writer = BackupV2Writer(sink, slot, keys.backupInfoKey, vaultId, createdAt, forBackup.items.size, record, random)
    for (item in forBackup.items) {
        fs.openRead(paths.blob(item.id)).use { writer.section(1, it) }
        fs.openRead(paths.thumb(item.thumbId)).use { writer.section(2, it) }
    }
    // §27.7: after every item, so an older reader, which skips type 3, restores the items as before.
    for (shard in text?.shards.orEmpty()) fs.openRead(paths.blob(shard.id)).use { writer.section(com.cairnlabs.core.format.v2.Sections.TYPE_SMART, it) }
    BackupFileMade(writer.finish(), away.size)
}

private fun UnlockedVaultV2.requireSize(path: String, size: Long) {
    val fs = fsForDecoys
    if (!fs.exists(path) || fs.size(path) != size) com.cairnlabs.core.format.v2.damaged(DamagedV2Exception.Part.ITEM, DamagedV2Exception.Reason.WRONG_SIZE)
}

/**
 * Restores a v2 backup into a **new vault** (§15.4): a fresh `vault_id`, the
 * area picked at random, the other two unused, every chunk re-encrypted under
 * the new keys (the padding kept). The restored index has no `children`,
 * `free_areas` the other two, no `erase_pending`, `duress_spent` or
 * `fingerprint_slot_hash`, and a new backup slot. Built in `vault.new/` and
 * renamed, so a crash leaves no vault or a whole one.
 *
 * @throws VaultAlreadyExistsException if a vault exists: restoring into an existing vault is not in v2 (D5).
 * @throws WrongCredentialException if the phrase does not open the backup.
 * @throws InsufficientSpaceException if it would not fit.
 * @throws DamagedV2Exception if the file is not a whole, readable backup.
 */
fun VaultStoreV2.restoreFromBackup(
    backup: RandomAccessSource,
    phrase: RecoveryPhrase,
    newSecret: ByteArray,
    hardwareSecret: HardwareSecret,
    parameters: Argon2idParameters,
    onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    /** P12.3c case 1.6: timers already past at this time are moved [RESTORE_TIMER_GRACE_MS] ahead, in the build. Null: none moved. */
    postponeTimersAt: Long? = null,
    /** How many timers were moved; called before the vault is returned. */
    onTimersPostponed: (Int) -> Unit = {},
    /** P12.3b K8: the backup's `created_at`; called before the vault is returned. */
    onBackupDate: (Long) -> Unit = {},
): UnlockedVaultV2 {
    if (fsForRepair.exists(paths.base)) throw VaultAlreadyExistsException()
    if (!BackupV2.verify(backup)) com.cairnlabs.core.format.v2.damaged(DamagedV2Exception.Part.BACKUP, DamagedV2Exception.Reason.WRONG_HASH)
    val opened = try {
        OpenedBackupV2.open(backup, phrase)
    } catch (e: WrongRecoveryPhraseException) {
        throw WrongCredentialException(WrongCredentialException.Credential.RECOVERY_PHRASE)
    }
    opened.use { b ->
        val (contents, moved) = restoredContents(
            b.manifest, b.createdAt, postponeTimersAt,
            writeItem = { i, sink -> b.openItem(i).use { it.readAll(sink) } },
            writeThumbnail = { i, sink -> b.openThumbnail(i).use { it.readAll(sink) } },
        )
        val vault = buildAndOpen(contents, phrase, newSecret, hardwareSecret, parameters, onProgress).vault
        // §27.7: the words the backup carried, under the new vault's keys.
        vault.takeTextFrom(b.manifest.smart) { add -> b.eachTextShard(add) }
        onTimersPostponed(moved.size)
        onBackupDate(b.createdAt)
        return vault
    }
}

/**
 * What [restoreFromSet] made: the new [vault], open; how many items it holds
 * ([restored]); and how many the set named but were left out because a piece
 * was missing or damaged ([leftOutIds], and [leftOut] is how many).
 */
class RestoredFromSet(
    val vault: UnlockedVaultV2,
    val restored: Int,
    val leftOutIds: List<ObjectId>,
    /** Timers already past that the restore moved a day ahead (P12.3c case 1.6). */
    val postponedTimers: Int = 0,
    /** P12.3b K8: when the set's head was made (its `created_at`). */
    val backupCreatedAt: Long = 0,
) {
    val leftOut: Int get() = leftOutIds.size
}

/**
 * Restores a backup set (§24.7) into a **new vault**, as [restoreFromBackup]
 * does (§15.4): the same fields, the same new keys, built in `vault.new/` and
 * renamed.
 *
 * **The head** (plan decision 7): each of [BackupSetSource.heads] in turn
 * (`head.new` if it verifies, then `head`, §24.6). A head that is damaged,
 * whose sealed parts do not open ([DamagedV2Exception], [VaultTamperedException]),
 * or whose index opens but does not decode ([MalformedManifestException]; the
 * phrase is proven by then) is passed over for the next; the last one's
 * exception is thrown. A phrase
 * that does not open a head's slot stops at once, as does a head from a newer
 * app.
 *
 * **The pieces** (plan decision 6): each is read whole first, decrypted to
 * nothing (no byte is written anywhere, rule 6), then opened again and
 * streamed into the new vault. Its item is **left out** (and album covers and
 * links naming it are cleared) when the piece is missing, or when either pass
 * finds its bytes at fault: [DamagedV2Exception], [VaultTamperedException], or
 * [UnsupportedFormatVersionException] (a container's version byte). **Anything
 * else aborts the whole restore**, as [restoreFromBackup] would: an I/O error
 * reading the source, running out of memory, a write to the new vault failing.
 * So a piece the source cannot read fails the restore instead of being left
 * out, and the user can try again.
 *
 * Every source the restore opens is closed, and the set's key is wiped
 * before returning.
 *
 * @throws VaultAlreadyExistsException if a vault exists.
 * @throws WrongCredentialException if the phrase does not open the set's head.
 * @throws InsufficientSpaceException if it would not fit.
 * @throws DamagedV2Exception if [BackupSetSource.heads] is empty (`BACKUP`,
 *   `TRUNCATED`) or the last head is damaged.
 * @throws VaultTamperedException if the last head's sealed parts do not open.
 * @throws MalformedManifestException if the last head's index opens but does not decode.
 * @throws UnsupportedFormatVersionException if a newer app wrote the head.
 */
fun VaultStoreV2.restoreFromSet(
    source: BackupSetSource,
    phrase: RecoveryPhrase,
    newSecret: ByteArray,
    hardwareSecret: HardwareSecret,
    parameters: Argon2idParameters,
    onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    /** As for [restoreFromBackup] (P12.3c case 1.6); the count is [RestoredFromSet.postponedTimers]. */
    postponeTimersAt: Long? = null,
): RestoredFromSet {
    if (fsForRepair.exists(paths.base)) throw VaultAlreadyExistsException()
    openFirstHead(source, phrase).use { set ->
        val (contents, moved) = restoredContents(
            set.manifest, set.createdAt, postponeTimersAt,
            writeItem = { i, sink -> copyPiece(set, source, i, ItemKind.BLOB, sink) },
            writeThumbnail = { i, sink -> copyPiece(set, source, i, ItemKind.THUMBNAIL, sink) },
        )
        val made = buildAndOpen(contents, phrase, newSecret, hardwareSecret, parameters, onProgress)
        // §27.7: the words the set carried, for the items that came back.
        made.vault.takeTextFrom(set.manifest.smart) { add -> set.eachTextShard(source::openPiece, add) }
        // P12.1b review: an item left out (a piece missing) is not on the card's count.
        return RestoredFromSet(
            made.vault, made.restored, made.leftOutIds,
            postponedTimers = (moved - made.leftOutIds.toSet()).size, backupCreatedAt = set.createdAt,
        )
    }
}

/**
 * P18.9 M1, made durable by P12.3c (case 1.6): a timer already past when a backup is restored is moved this far
 * ahead, not carried out at the first unlock. It used to be moved by a commit after the restore, held only in memory,
 * so a kill or a restore finishing in the background let the next unlock's sweep delete those items for good.
 */
const val RESTORE_TIMER_GRACE_MS: Long = 24L * 60 * 60 * 1000

/** P12.3b review: how long a restore may run after its time is read; a timer due within it is moved with the past ones. */
const val RESTORE_RUN_MARGIN_MS: Long = 60L * 60 * 1000

/**
 * §15.4's restored index fields, from a backup's or a set head's [manifest] and its `created_at`, and how many timers
 * were past at [postponeAt] and moved [RESTORE_TIMER_GRACE_MS] ahead (same `delete_after` field, no format change).
 * They are written by the build itself, so they are on disk the moment the restored vault is.
 */
private fun restoredContents(
    manifest: ManifestV2,
    createdAt: Long,
    postponeAt: Long?,
    writeItem: (index: Int, sink: ByteSink) -> Unit,
    writeThumbnail: (index: Int, sink: ByteSink) -> Unit,
): Pair<NewVaultContents, Set<ObjectId>> {
    val passed = mutableSetOf<ObjectId>()
    val items = manifest.items.map { item ->
        val clean = item.copy(pendingFold = null)
        // P12.1b review: [postponeAt] is read before the download, Argon2id and the build, so a timer due while they
        // run (within [RESTORE_RUN_MARGIN_MS]) is moved too, and counted with the ones already past. A timer due later
        // keeps its own time (P12.3b review).
        if (postponeAt != null && clean.isTimerDue(postponeAt + RESTORE_RUN_MARGIN_MS)) {
            passed += clean.id
            clean.copy(deleteAfter = postponeAt + RESTORE_TIMER_GRACE_MS)
        } else clean
    }
    return restoredFields(manifest, createdAt, items, writeItem, writeThumbnail) to passed
}

private fun restoredFields(
    manifest: ManifestV2,
    createdAt: Long,
    items: List<ItemV2>,
    writeItem: (index: Int, sink: ByteSink) -> Unit,
    writeThumbnail: (index: Int, sink: ByteSink) -> Unit,
) = NewVaultContents(
    generation = manifest.generation,
    items = items,
    albums = manifest.albums,
    areaSettings = manifest.areaSettings,
    // P10.4 decision 4: the later of the backup's own date and when it was made, so no card straight after a restore.
    lastBackupAt = maxOf(manifest.lastBackupAt, createdAt),
    writeItem = writeItem,
    writeThumbnail = writeThumbnail,
)

/** Builds [contents] in `vault.new/`, renames it into place and opens it. A failure after the build wipes its keys. */
private fun VaultStoreV2.buildAndOpen(
    contents: NewVaultContents,
    phrase: RecoveryPhrase,
    newSecret: ByteArray,
    hardwareSecret: HardwareSecret,
    parameters: Argon2idParameters,
    onProgress: (done: Int, total: Int) -> Unit,
): RestoredFromSet {
    val fs = fsForRepair
    // P17.5 review M6: "N of M" counts the owner's items, not the hidden history item.
    val hidden = contents.items.count { it.isHistoryItem }
    val visibleProgress: (Int, Int) -> Unit = { done, total -> (total - hidden).coerceAtLeast(0).let { t -> onProgress(minOf(done, t), t) } }
    val built = buildNewVault(
        fs, randomForRepair, randomArea(), PathsV2.STAGING, contents, phrase, newSecret, hardwareSecret, parameters, parameters,
        AttemptsV2.encode(0), visibleProgress,
    )
    try {
        fs.rename(PathsV2.STAGING, paths.base)
        fs.syncDirectory("")
        val vault = openArea(built.keys, built.header, built.header.encode(), duress = false)
        // The items buildNewVault skipped, in the set's order: the ones asked for that its index does not hold.
        val kept = built.manifest.items.map { it.id }.toSet()
        val leftOutIds = contents.items.map { it.id }.filter { it !in kept }
        // P17.5 review M6: the hidden history item is not an item the owner restored.
        return RestoredFromSet(vault, built.manifest.items.count { !it.isHistoryItem }, leftOutIds)
    } catch (e: Throwable) {
        built.keys.close()
        throw e
    }
}

/**
 * True only when [phrase] is **certainly** not [source]'s (P21.30): [restoreFromSet]'s own first step, which opens
 * the first head that opens, refused the phrase at a head's slot. The opened head is closed at once and every head
 * source with it; nothing is written. Anything else (no head, every head damaged, a newer format, a source that cannot
 * be read) is thrown; the caller then goes on to the restore, which decides as before. A set on Google Drive downloads
 * its heads here, so the caller holds the network permit.
 */
fun backupSetPhraseIsWrong(source: BackupSetSource, phrase: RecoveryPhrase): Boolean {
    try {
        openFirstHead(source, phrase).close()
    } catch (_: WrongCredentialException) {
        return true
    }
    return false
}

/**
 * Opens the first of [source]'s heads that opens (plan decision 7), and
 * closes every head before returning: [OpenedBackupSet.open] keeps no
 * reference to its source.
 */
internal fun openFirstHead(source: BackupSetSource, phrase: RecoveryPhrase): OpenedBackupSet {
    val heads = source.heads()
    val opened = try {
        if (heads.isEmpty()) com.cairnlabs.core.format.v2.damaged(DamagedV2Exception.Part.BACKUP, DamagedV2Exception.Reason.TRUNCATED)
        val setId = source.setId
        var set: OpenedBackupSet? = null
        for ((n, head) in heads.withIndex()) {
            try {
                set = OpenedBackupSet.open(head, phrase, setId)
                break
            } catch (e: WrongRecoveryPhraseException) {
                throw WrongCredentialException(WrongCredentialException.Credential.RECOVERY_PHRASE)
            } catch (e: VaultTamperedException) {
                if (n == heads.lastIndex) throw e // DamagedV2Exception too; otherwise the next head
            } catch (e: MalformedManifestException) {
                if (n == heads.lastIndex) throw e // the index opened, so the phrase is right; the next head
            }
        }
        checkNotNull(set)
    } catch (e: Throwable) {
        closeAll(heads, e)
        throw e
    }
    try {
        closeAll(heads, null)
    } catch (e: Throwable) {
        opened.close()
        throw e
    }
    return opened
}

/** Closes each source that is [AutoCloseable]. A failure is added to [failure] if there is one, else thrown after closing the rest. */
private fun closeAll(sources: List<RandomAccessSource>, failure: Throwable?) {
    var first: Throwable? = null
    for (s in sources) {
        try {
            (s as? AutoCloseable)?.close()
        } catch (e: Throwable) {
            val into = failure ?: first
            if (into != null) into.addSuppressed(e) else first = e
        }
    }
    if (first != null) throw first
}

/**
 * Item [index]'s [kind] piece into [sink], checked whole first (plan decision
 * 6): pass 1 decrypts it to nothing, pass 2 opens it again and streams it.
 *
 * @throws SkipItemException if the piece is missing, or its bytes are at fault, in either pass.
 */
/**
 * §27.7: after a restore, text reading as the backup had it, and the words it carried, written as this vault's own
 * shards. Never fails the restore: words that cannot be kept are read again from the photos.
 */
internal fun UnlockedVaultV2.takeTextFrom(smart: com.cairnlabs.core.format.v2.SmartState?, eachShard: ((com.cairnlabs.core.format.v2.SmartShardBody) -> Unit) -> Unit) {
    if (!smart.carriesSmart) return
    val text = smart.textReadingOn
    val colours = smart?.coloursOn == true
    // Never fails or stops the restore, also when the vault locks meanwhile: what is not taken is read again.
    class Locked : Exception()
    try {
        if (text) setTextReadingOn(true)
        if (colours) setColoursOn(true)
        if (smart?.photoSearchOn == true) setPhotoSearchOn(true)
        if (smart?.speechOn == true) setSpeechOn(true)
        // §27.9: the faces' switch, then the people named, before the shards that hold their faces.
        if (smart?.facesOn == true) {
            setFacesOn(true)
            if (smart.people.isNotEmpty()) setSmartPeople(smart.people)
        }
        if (smart?.categoriesChosen == true) restoreSmartCategories(smart.categories)
        // A shard of an older model is added too: at the next start each entry goes whose item's file is here (§27.3).
        eachShard { b ->
            try {
                addSmartEntries(b.kind, b.modelId, b.entries)
            } catch (e: com.cairnlabs.core.engine.VaultLockedException) {
                throw Locked()
            } catch (_: Exception) {
                // This shard is left out.
            }
        }
    } catch (_: Exception) {
        // Left out.
    }
}

private fun copyPiece(set: OpenedBackupSet, source: BackupSetSource, index: Int, kind: ItemKind, sink: ByteSink) {
    val item = set.manifest.items[index]
    val name = BackupSetV1.pieceName(if (kind == ItemKind.BLOB) item.id else item.thumbId, kind)
    readPiece(set, source, name, index, kind, ByteSink { _, _, _ -> })
    readPiece(set, source, name, index, kind, sink)
}

/**
 * One pass over a piece. Only a fault of the piece's own bytes becomes
 * [SkipItemException]; anything [sink] throws (the new vault's writer)
 * passes through unchanged.
 */
private fun readPiece(set: OpenedBackupSet, source: BackupSetSource, name: String, index: Int, kind: ItemKind, sink: ByteSink) {
    val piece = source.openPiece(name) ?: throw SkipItemException()
    piece.use {
        var sinkFailed = false
        val guarded = ByteSink { bytes, offset, length ->
            try {
                sink.write(bytes, offset, length)
            } catch (e: Throwable) {
                sinkFailed = true
                throw e
            }
        }
        try {
            val reader = if (kind == ItemKind.BLOB) set.openItem(index, piece) else set.openThumbnail(index, piece)
            reader.use { r -> r.readAll(guarded) }
        } catch (e: VaultTamperedException) {
            if (sinkFailed) throw e
            throw SkipItemException() // DamagedV2Exception too
        } catch (e: UnsupportedFormatVersionException) {
            if (sinkFailed) throw e
            throw SkipItemException()
        }
    }
}
