package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.auto.CLOUD_ITEMS
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnlockPath
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.engine.RepairNeedsConsentException
import com.cairnlabs.core.engine.VaultNotFoundException
import com.cairnlabs.core.engine.VaultUnrepairableException
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.format.Commit
import com.cairnlabs.core.format.MediaSniffer
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.VaultStateRecord
import com.cairnlabs.core.format.v2.AnchorV2
import com.cairnlabs.core.format.v2.AttemptsV2
import com.cairnlabs.core.format.v2.BackupV2
import com.cairnlabs.core.format.v2.ContainerContext
import com.cairnlabs.core.format.v2.ContainerV2Reader
import com.cairnlabs.core.format.v2.DamagedV2Exception
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.HeaderV2
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.KeyRegionOpener
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.SlotPayload
import com.cairnlabs.core.format.v2.SmartState
import com.cairnlabs.core.format.v2.SlotRole
import com.cairnlabs.core.format.v2.SlotTable
import com.cairnlabs.core.format.v2.SlotsV2
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.sync.LocalRecord

/** What a repair did (§10.4). */
class RepairResultV2 internal constructor(
    val vault: UnlockedVaultV2,
    val adoptedItems: List<ObjectId>,
    val droppedItems: List<ObjectId>,
    /** The index did not open: albums, names and the decoy's key are gone, and `free_areas` is empty (W-12). */
    val rebuiltIndex: Boolean,
    /** The `index` file could not even be parsed: the other areas' records were written as random bytes. */
    val otherAreasMayBeLost: Boolean,
)

/**
 * Repair with the recovery phrase, **for one area**, the one whose recovery
 * slot opens (spec v2 §10.4, V-10): it never touches another area's slots,
 * index record or anchor record, except to copy them, and the header's
 * prefix is kept as it is (W-12).
 */
internal class RepairV2(private val fs: VaultFileSystem, private val random: (Int) -> ByteArray, private val store: VaultStoreV2) {
    private val paths = store.paths

    fun run(
        phrase: RecoveryPhrase, newSecret: ByteArray, hardwareSecret: HardwareSecret, dropUnreadable: Boolean, now: Long, cloudItems: Boolean,
        beforeLeavingOut: (Set<ObjectId>) -> Unit,
    ): RepairResultV2 {
        if (!fs.isDirectory(paths.base)) throw VaultNotFoundException()
        if (!fs.exists(paths.header)) throw VaultUnrepairableException(VaultUnrepairableException.Reason.HEADER_MISSING)
        val (header, intact) = salvage(fs.readBytes(paths.header))
        val vaultId = header.vaultId

        val recoveryKey = phrase.deriveRecoveryKey(header.recoverySalt, header.recoveryParameters)
        val trial = try {
            SlotsV2.tryAll(recoveryKey, header.slotTable, vaultId, header.recoverySalt,
                header.recoveryParameters.opsLimit, header.recoveryParameters.memLimit, SlotsV2.Path.RECOVERY)
        } catch (e: Throwable) {
            recoveryKey.close()
            throw e
        }
        val found = trial.opened.firstOrNull()
        if (found == null) {
            trial.close()
            recoveryKey.close()
            if (intact) throw WrongCredentialException(WrongCredentialException.Credential.RECOVERY_PHRASE)
            throw VaultUnrepairableException(VaultUnrepairableException.Reason.HEADER_TOO_DAMAGED)
        }
        val area = found.payload.area
        val keys = AreaKeys(SecretBytes.adopt(found.payload.vmk.copyToUnmanagedByteArray()), area)
        trial.close()
        var unlockKey: SecretBytes? = null
        try {
            // Before anything is written, a placeholder too: a new pattern or PIN that opens something else here is refused.
            unlockKey = newUnlockKey(newSecret, header, area, hardwareSecret)
            return rebuild(keys, header, recoveryKey, unlockKey, phrase, dropUnreadable, now, cloudItems, beforeLeavingOut)
        } catch (e: Throwable) {
            keys.close()
            throw e
        } finally {
            unlockKey?.close()
            recoveryKey.close()
        }
    }

    /**
     * The key of the new pattern or PIN, for the caller to close, or [SecretInUseException] if it opens any slot but [area]'s own
     * unlock place (spec §2): another vault here, or a duress place, whose next unlock would erase (Owner, 2026-12-29). The
     * owner's old one stays allowed, unless it also opens another slot. A slot that cannot be read opens nothing and refuses nobody.
     */
    private fun newUnlockKey(newSecret: ByteArray, header: HeaderV2, area: Int, hardwareSecret: HardwareSecret): SecretBytes {
        val up = header.unlockParameters
        val key = UnlockPath.deriveUnlockKey(newSecret, header.vaultId, header.unlockSalt, up.opsLimit, up.memLimit, hardwareSecret)
        try {
            val own = SlotTable.index(area, SlotRole.UNLOCK)
            val inUse = SlotsV2.tryAll(key, header.slotTable, header.vaultId, header.unlockSalt, up.opsLimit, up.memLimit, SlotsV2.Path.UNLOCK)
                .use { t -> t.opened.any { it.index != own } }
            if (inUse) throw SecretInUseException()
            return key
        } catch (e: Throwable) {
            key.close()
            throw e
        }
    }

    /** v1 §7.4's lenient read, with the bounds still enforced on both parameter pairs. */
    private fun salvage(bytes: ByteArray): Pair<HeaderV2, Boolean> {
        try {
            return HeaderV2.decode(bytes) to true
        } catch (e: UnsupportedFormatVersionException) {
            throw e
        } catch (e: DamagedV2Exception) {
            // Read at the fixed offsets below.
        }
        if (bytes.size != HeaderV2.SIZE) throw VaultUnrepairableException(VaultUnrepairableException.Reason.HEADER_TOO_DAMAGED)
        val unlock = HeaderV2.bounded(VaultCrypto.readU32(bytes, 68), VaultCrypto.readU64(bytes, 72))
        val recovery = HeaderV2.bounded(VaultCrypto.readU32(bytes, 80), VaultCrypto.readU64(bytes, 84))
        if (unlock == null || recovery == null) throw VaultUnrepairableException(VaultUnrepairableException.Reason.PARAMETERS_OUT_OF_BOUNDS)
        return HeaderV2(bytes.copyOfRange(20, 36), bytes.copyOfRange(36, 52), bytes.copyOfRange(52, 68), unlock, recovery, bytes.copyOfRange(96, 2144)) to false
    }

    private fun rebuild(
        keys: AreaKeys,
        header: HeaderV2,
        recoveryKey: SecretBytes,
        unlockKey: SecretBytes,
        phrase: RecoveryPhrase,
        dropUnreadable: Boolean,
        now: Long,
        cloudItems: Boolean,
        beforeLeavingOut: (Set<ObjectId>) -> Unit,
    ): RepairResultV2 {
        val area = keys.area
        val vaultId = header.vaultId
        val ctx = ContainerContext.Vault(vaultId, area)
        val parsedIndex = runCatching { IndexFileV2.parse(fs.readBytes(paths.index)) }.getOrNull()
        val old: ManifestV2? = parsedIndex?.let { p ->
            try {
                IndexFileV2.openRecord(p.record(area), area, keys.indexKey, vaultId).manifest
            } catch (e: VaultTamperedException) {
                null
            }
        }

        // ---- What the index names, and what it does not ------------------------
        val vault = UnlockedVaultV2(fs, paths, keys, header, Commit(1, ByteArray(32), ByteArray(32)), ManifestV2(1, emptyList()), random)
        val unreadable = mutableListOf<ObjectId>()
        val kept = mutableListOf<ItemV2>()
        val onlyCopy = mutableListOf<ObjectId>()
        // §8.4: kept without asking when nothing readable is here: a backup has them, and the list says which.
        val listed = old?.listedItems().orEmpty()
        val away = mutableListOf<String>()
        // Step 2: heard of from another phone, and its file not here yet. A file that is here and does not open is asked about as ever.
        val unsent = old?.sync?.takeIf { cloudItems && !it.takenOver }?.unsentItems()
        fun mayCome(item: ItemV2, copy: DriveCopy?) = unsent != null && item.id !in unsent && item.pendingFold == null &&
            listOfNotNull(item.id, copy?.id).none { fs.exists(paths.blob(it)) }
        for (item in old?.items.orEmpty()) {
            // §26.10: a photo received as its Drive copy has no file of its own.
            val copy = old?.sync?.meta?.item(item.id)?.driveCopy
            if (!opens(ItemKind.BLOB, keys, ctx, item.id, item.plaintextSize)) {
                if (copy != null && opens(ItemKind.BLOB, keys, ctx, copy.id, copy.plaintextSize)) {
                    onlyCopy += item.id
                } else if (item.id in listed) {
                    away += listOfNotNull(paths.blob(item.id), copy?.let { paths.blob(it.id) })
                } else if (!mayCome(item, copy)) {
                    unreadable += item.id
                    continue
                }
                // Step 2: its preview may be on its way too, and finds it only by this name. Without one it is a plain tile.
                if (cloudItems && item.id !in onlyCopy && !fs.exists(paths.thumb(item.thumbId))) {
                    kept += item
                    continue
                }
            }
            kept += if (opens(ItemKind.THUMBNAIL, keys, ctx, item.thumbId, null)) item else item.copy(thumbId = placeholder(vault))
        }
        val named = old?.items.orEmpty().flatMap { listOf(it.id, it.thumbId) }.toHashSet()
        old?.sync?.meta?.items?.forEach { m -> m.driveCopy?.let { named += it.id } }
        // §27.4: a shard stays only if it is good and speaks of nothing this repair drops.
        val keptItems = kept.mapTo(HashSet()) { it.id }
        val shards = old?.smart?.shards.orEmpty().filter { shard ->
            readSmartShard(fs, paths, keys, ctx, shard)?.use { b -> b.entries.all { it.itemId in keptItems } } == true
        }
        val adopted = mutableListOf<ItemV2>()
        for (name in fs.list(paths.files)) {
            val id = vault.idFromName(name, ItemKind.BLOB) ?: continue
            // §26.8: deleted for good, and stopped before its file was destroyed. The next unlock sweeps it.
            if (old?.sync?.meta?.isPurged(id) == true) continue
            if (id in named || !vault.opensAsKind1(paths.blob(id), ItemKind.BLOB, id)) continue
            // §27.4: never taken in as a file. One the new index does not list goes at the next sweep.
            if (isSmartShard(fs, paths, keys, ctx, id)) continue
            adopt(keys, ctx, id, now, vault)?.let { adopted += it }
        }
        if (unreadable.isNotEmpty() && !dropUnreadable) throw RepairNeedsConsentException(unreadable.toList())
        // Before anything is written: a backup may have the only good copy, and its next run goes by the new index. If it cannot be noted, nothing is repaired.
        // The same for a photo that stays as its smaller copy: its list names that copy, and the folder may have the good original.
        val notGood = unreadable + onlyCopy
        if (notGood.isNotEmpty()) beforeLeavingOut(notGood.flatMapTo(LinkedHashSet()) { id -> listOfNotNull(id, old?.sync?.meta?.item(id)?.driveCopy?.id) })

        // ---- The new header: this area's unlock and recovery slots only -----------
        val up = header.unlockParameters
        val rp = header.recoveryParameters
        val unlockIndex = SlotTable.index(area, SlotRole.UNLOCK)
        val recoveryIndex = SlotTable.index(area, SlotRole.RECOVERY)
        val unlockSlot = SlotsV2.sealA(unlockKey, SlotPayload(keys.copyVmk(), area, false), V2.slotAd(vaultId, unlockIndex, header.unlockSalt, up.opsLimit, up.memLimit), random)
        val recoverySlot = SlotsV2.sealA(recoveryKey, SlotPayload(keys.copyVmk(), area, false), V2.slotAd(vaultId, recoveryIndex, header.recoverySalt, rp.opsLimit, rp.memLimit), random)
        var newHeader = header.withSlot(unlockIndex, unlockSlot).withSlot(recoveryIndex, recoverySlot)
        if (old?.fingerprintSlotHash != null) newHeader = newHeader.withSlot(V2.FINGERPRINT_SLOT, SlotsV2.random(random))

        // ---- The new index record ------------------------------------------------
        val keptIds = kept.mapTo(HashSet()) { it.id }
        val backupSlot = keys.useVmk { BackupV2.makeBackupSlot(phrase, it, area, rp.opsLimit, rp.memLimit, random) }
        val manifest = ManifestV2(
            generation = (old?.generation ?: 0) + 1,
            items = kept + adopted,
            albums = old?.albums.orEmpty().map { if (it.coverItemId != null && it.coverItemId !in keptIds) it.copy(coverItemId = null) else it },
            areaSettings = old?.areaSettings,
            children = old?.children.orEmpty(),
            lastBackupAt = old?.lastBackupAt ?: 0,
            erasePending = old?.erasePending ?: false,
            freeAreas = old?.freeAreas.orEmpty(), // W-12: empty when the index was lost
            backupSlot = backupSlot,
            duressSpent = old?.duressSpent ?: false,
            // P19.1: the phrase was typed for the repair, so it is kept and counts as saved.
            recoveryEntropy = phrase.entropyForIndex(),
            smart = SmartState(shards, old?.smart?.memoriesOff == true, textOn = old?.smart?.textOn == true, coloursOn = old?.smart?.coloursOn == true,
                photoSearchOn = old?.smart?.photoSearchOn == true, categories = old?.smart?.categories.orEmpty(),
                categoriesChosen = old?.smart?.categoriesChosen == true, speechOn = old?.smart?.speechOn == true,
                facesOn = old?.smart?.facesOn == true, people = old?.smart?.people.orEmpty(),
                hiddenPlaces = old?.smart?.hiddenPlaces ?: 0)
                // §27.3: nothing names an item this repair drops.
                .namingOnly { it in keptItems }.takeIf { !it.isEmpty },
            // §26.5: key-free. The phone stays in its set, and the Drive copies stay named.
            // P35.28: the clock moves, as the head on Drive (§26.11) no longer says what this index does.
            backupOnly = old?.backupOnly.orEmpty(),
            sync = old?.sync?.let { s ->
                s.copy(
                    contentAbsent = (s.contentAbsent + onlyCopy).distinct().sortedWith(com.cairnlabs.core.sync.Hlc::compareIds),
                    clock = com.cairnlabs.core.sync.Hlc.next(s.clock, now),
                )
            },
        )
            // §26.5: what a repair takes in is new to the set, as far as this index knows, and is sent like any other new item. But below every other clock: a sync
            // may have brought the file and been stopped before its commit, and then the set knows its name and date, or that it was deleted since.
            .let { m -> if (m.sync?.takenOver == false) LocalRecord.putAgain(m, adopted.mapTo(HashSet()) { it.id }, now, unheardBelow = true) { null } else m }
        val sealed = IndexFileV2.sealRecord(manifest, area, keys.indexKey, vaultId, random)
        val indexBytes = IndexFileV2.write(parsedIndex, area, sealed, random = random)
        val commit = Commit(manifest.generation, sealed.hash(), AnchorV2.headerHash(newHeader, area))
        val anchor = AnchorV2.sealRecord(VaultStateRecord(commit, null), area, keys.stateKey, vaultId, random)
        val currentState = runCatching { fs.readBytes(paths.state).also { AnchorV2.parse(it) } }.getOrNull()
        val stateBytes = AnchorV2.write(currentState, mapOf(area to anchor), random)

        // ---- Write: index, header, anchor, each durable before the next (as v1 §7.4) ----
        fs.createDirectories(paths.tmp)
        // §8.4: a damaged file of a listed item goes first, or the next unlock would take it for the file and forget the backup.
        val whole = kept.filter { it.id !in listed }.mapTo(HashSet()) { paths.blob(it.id) }
        for (path in away) if (path !in whole && fs.exists(path)) vault.destroy(path)
        replace(paths.tmpIndex, paths.index, indexBytes)
        replace(paths.tmpHeader, paths.header, newHeader.encode())
        replace(paths.tmpState, paths.state, stateBytes)
        replace(paths.tmpAttempts, paths.attempts, AttemptsV2.encode(0))
        // A damaged original beside its good copy would still be the one opened. The index names the copy now.
        for (id in onlyCopy) runCatching { vault.destroy(paths.blob(id)) }
        old?.close()
        manifest.recoveryEntropy?.close() // P19.1: sealed in the index now; the area reopens from disk below.

        val opened = store.openArea(keys, newHeader, newHeader.encode(), duress = false)
        opened.indexWasLost = old == null
        return RepairResultV2(opened, adopted.map { it.id }, unreadable.toList(), rebuiltIndex = old == null, otherAreasMayBeLost = parsedIndex == null)
    }

    private fun replace(tmp: String, final: String, bytes: ByteArray) {
        fs.writeDurably(tmp, bytes)
        fs.rename(tmp, final)
        fs.syncDirectory(paths.base)
        fs.setModifiedTime(final, PathsV2.FIXED_MTIME)
    }

    private fun opens(kind: ItemKind, keys: AreaKeys, ctx: ContainerContext, id: ObjectId, size: Long?): Boolean {
        val path = if (kind == ItemKind.BLOB) paths.blob(id) else paths.thumb(id)
        if (!fs.exists(path)) return false
        return try {
            fs.openRead(path).use { s ->
                ContainerV2Reader.open(s, kind, ctx, id.toByteArray(), KeyRegionOpener.Wrapped(keys.wrappingKeyFor(kind))).use { r ->
                    if (size != null && r.trueLength != size) return false
                    r.readAll(ByteSink { b, o, l -> VaultCrypto.wipe(b.copyOfRange(o, o + l)) })
                    true
                }
            }
        } catch (e: VaultTamperedException) {
            false
        } catch (e: IllegalStateException) {
            false
        }
    }

    /** An own orphan taken back in (v1 §7.4): its type sniffed from its first bytes, a placeholder thumbnail. */
    private fun adopt(keys: AreaKeys, ctx: ContainerContext, id: ObjectId, now: Long, vault: UnlockedVaultV2): ItemV2? {
        var head = ByteArray(0)
        val length = try {
            fs.openRead(paths.blob(id)).use { s ->
                ContainerV2Reader.open(s, ItemKind.BLOB, ctx, id.toByteArray(), KeyRegionOpener.Wrapped(keys.fileKey)).use { r ->
                    r.readAll(ByteSink { b, o, l -> if (head.size < 32) head += b.copyOfRange(o, o + minOf(l, 32 - head.size)) })
                    r.trueLength
                }
            }
        } catch (e: VaultTamperedException) {
            return null
        }
        val guess = MediaSniffer.sniff(head)
        VaultCrypto.wipe(head)
        return ItemV2(id, placeholder(vault), guess.mediaType, guess.mimeType, length, 0, now)
    }

    private fun placeholder(vault: UnlockedVaultV2): ObjectId {
        val thumbId = ObjectId.random(random)
        vault.writeContainer(ItemKind.THUMBNAIL, thumbId, paths.tmpThumb(thumbId), paths.thumb(thumbId)) { }
        fs.syncDirectory(paths.thumbs)
        return thumbId
    }
}

/**
 * Repairs one area with its recovery phrase and returns it unlocked with
 * [newSecret] (§10.4). On a healthy vault it is the "forgot my PIN" reset.
 *
 * Step 2, with [cloudItems]: an item of the set that this phone has no file of at all, and does not wait to send, is kept without
 * asking: it was heard of from another phone, and its file is still on its way ([com.cairnlabs.core.sync.PullResult.Merged.notHereYet]).
 *
 * [beforeLeavingOut] is told the ids of the files of every item that is about to be left out, or kept as its smaller copy only, under each name a backup
 * may have them, before anything is written ([com.cairnlabs.core.backup.set.BackupSets.keepInFolder]). If it throws, nothing is repaired.
 *
 * @throws WrongCredentialException if the header is intact and the phrase opens no recovery slot.
 * @throws VaultUnrepairableException if the header is missing or too damaged.
 * @throws SecretInUseException if [newSecret] opens any slot but this area's own unlock place; nothing is written.
 * @throws RepairNeedsConsentException if items the index names do not open and [dropUnreadable] is false.
 */
fun VaultStoreV2.repairWithPhrase(
    phrase: RecoveryPhrase,
    newSecret: ByteArray,
    hardwareSecret: HardwareSecret,
    now: Long,
    dropUnreadable: Boolean = false,
    cloudItems: Boolean = CLOUD_ITEMS,
    beforeLeavingOut: (Set<ObjectId>) -> Unit = {},
): RepairResultV2 = RepairV2(fsForRepair, randomForRepair, this).run(phrase, newSecret, hardwareSecret, dropUnreadable, now, cloudItems, beforeLeavingOut)
