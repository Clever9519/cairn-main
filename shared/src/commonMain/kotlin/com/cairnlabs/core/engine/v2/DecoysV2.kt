package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.BackupReminder
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnlockPath
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.engine.RollbackDetectedException
import com.cairnlabs.core.format.Commit
import com.cairnlabs.core.format.VaultStateRecord
import com.cairnlabs.core.format.v2.AnchorV2
import com.cairnlabs.core.format.v2.AreaSettings
import com.cairnlabs.core.format.v2.BackupV2
import com.cairnlabs.core.format.v2.ChildArea
import com.cairnlabs.core.format.v2.ContainerContext
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.HeaderV2
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.format.v2.KeyRegionOpener
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.SlotPayload
import com.cairnlabs.core.format.v2.SlotRole
import com.cairnlabs.core.format.v2.SlotTable
import com.cairnlabs.core.format.v2.SlotsV2
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.VaultFileSystem

/** This area already has its decoy: one is wanted (D2b). */
class DecoyExistsException internal constructor() : Exception("This vault already has a decoy.")

/** No free area is left for a decoy: the area two levels down, or after a repair that lost the index (§2, §10.4). */
class NoFreeAreaException internal constructor() : Exception("A decoy can't be set up here.")

/** The secret already opens a slot of some area (§2): refused by a parent, never by an area with no decoy. */
class SecretInUseException internal constructor() : Exception("Choose another pattern or PIN.")

/**
 * A decoy cannot be set up now: this area's duress erase is still pending (§13; P15.2 fix
 * round, I1). The app shows its ordinary failure, which says nothing of the erase; once the
 * erase is spent, setting one up works.
 */
class DecoySetupNotNowException internal constructor() : Exception("The decoy could not be set up.")

/** This area has no decoy to change. */
class NoDecoyException internal constructor() : Exception("There is no decoy.")

/**
 * The containers a duress erase still has to delete (§13 step 5). Holds
 * names and no key, so it may run after the vault has locked; the session
 * runs it **only once the app has left the screen** (V-5).
 */
class EraseList internal constructor(val paths: List<String>, private val vaultPaths: PathsV2) {
    val isEmpty: Boolean get() = paths.isEmpty()

    /**
     * Destroys each (key region first, through `tmp/`). Can be stopped and run
     * again: [keepGoing] is asked before each container (P15.2: the session
     * stops when the app comes back on screen, V-5). A container already gone
     * is skipped.
     *
     * @return true when every container on the list is gone.
     */
    fun run(fs: VaultFileSystem, random: (Int) -> ByteArray = VaultCrypto::randomBytes, keepGoing: () -> Boolean = { true }): Boolean {
        for (p in paths) {
            if (!keepGoing()) return false
            UnlockedVaultV2.destroyContainer(fs, vaultPaths, p, random)
        }
        return true
    }
}

// ---- The parent's operations on its decoy (§2, §13) ----------------------------

/**
 * Sets up a decoy in the first of this area's `free_areas`, handing it the
 * rest (V-3). Three commits (§2, W-14): the index (both records, the child
 * "setting up"), the header (the child's row), the index again ("in use").
 * A crash before the last is undone at the next unlock of this area.
 *
 * @param phrase the decoy's recovery phrase, already shown to the owner.
 * @return the decoy's area number.
 * @throws DecoyExistsException, NoFreeAreaException, SecretInUseException
 */
fun UnlockedVaultV2.setUpDecoy(
    secret: ByteArray,
    phrase: RecoveryPhrase,
    hardwareSecret: HardwareSecret,
    wordsNotSaved: Boolean = false,
    /** P19.8: false for "Don't keep them on this phone": the decoy's index keeps no words (and they count as saved). */
    keepWords: Boolean = true,
    /** P23.6: as a new vault's, so the decoy looks ordinary: the starter folders made at this time, or none. */
    starterFoldersAt: Long? = null,
): Int = change {
    if (manifest.children.isNotEmpty()) throw DecoyExistsException()
    // P15.2 I1: the pending erase deletes every container this area cannot open, a new decoy's too.
    if (manifest.erasePending) throw DecoySetupNotNowException()
    val free = manifest.freeAreas
    if (free.isEmpty()) throw NoFreeAreaException()
    val decoys = Decoys(this, fsForDecoys)
    if (decoys.secretInUse(secret, hardwareSecret)) throw SecretInUseException()
    val area = free.first()
    val header = currentHeader()
    val childKeys = AreaKeys(SecretBytes.adopt(random(32)), area)
    // P19.6: the copy sealed into the decoy's index; wiped here once it is written (the record holds it encrypted).
    val childEntropy = phrase.entropyForIndex()
    // What this vault's own index keeps of the decoy, once it is in there.
    val childVmk = childKeys.copyVmk()
    // A lock wipes them too, at once: the derivations below take a while.
    val secrets = AutoCloseable {
        childKeys.close()
        childEntropy.close()
        if (manifest.children.none { it.vmk === childVmk }) childVmk.close()
    }
    untilLock(secrets) {
        val backupSlot = childKeys.useVmk { BackupV2.makeBackupSlot(phrase, it, area, header.recoveryParameters.opsLimit, header.recoveryParameters.memLimit, random) }
        // P15.1 D2: a decoy reminds about backups like any new vault (BackupReminder.turnOnByDefault),
        // so its Settings and its reminder card match a first vault's.
        val childManifest = ManifestV2(
            1, emptyList(),
            albums = starterFoldersAt?.let { com.cairnlabs.core.files.StarterFolders.albums(it, random) }.orEmpty(),
            areaSettings = AreaSettings(backupReminderDays = BackupReminder.DEFAULT_DAYS),
            freeAreas = free.drop(1),
            backupSlot = backupSlot,
            // P19.6: the decoy keeps its own words in its own index, and the flag if they were skipped.
            recoveryEntropy = if (keepWords) childEntropy else null, wordsNotSaved = wordsNotSaved && keepWords,
        )
        val childRecord = IndexFileV2.sealRecord(childManifest, area, childKeys.indexKey, vaultId, random)
        val childAnchor = AnchorV2.sealRecord(
            VaultStateRecord(Commit(1, childRecord.hash(), AnchorV2.headerHash(header, area)), null), area, childKeys.stateKey, vaultId, random,
        )
        // 1. One index commit: both records, the parent's list handed over.
        commitIndex(
            manifest.copy(
                generation = manifest.generation + 1,
                children = listOf(ChildArea(area, childVmk, duressSet = false, state = ChildArea.STATE_SETTING_UP)),
                freeAreas = emptyList(),
            ),
            others = mapOf(area to childRecord),
            otherAnchors = mapOf(area to childAnchor),
        )
        // 2. One header commit: the child's row, under the child's anchor.
        decoys.withChild(manifest.children.single()) { child ->
            val h = child.currentHeader()
            val unlockKey = UnlockPath.deriveUnlockKey(secret, vaultId, h.unlockSalt, h.unlockParameters.opsLimit, h.unlockParameters.memLimit, hardwareSecret)
            val unlockSlot = try {
                SlotsV2.sealA(unlockKey, SlotPayload(childKeys.copyVmk(), area, false),
                    V2.slotAd(vaultId, SlotTable.index(area, SlotRole.UNLOCK), h.unlockSalt, h.unlockParameters.opsLimit, h.unlockParameters.memLimit), random)
            } finally {
                unlockKey.close()
            }
            val recoveryKey = phrase.deriveRecoveryKey(h.recoverySalt, h.recoveryParameters)
            val recoverySlot = try {
                SlotsV2.sealA(recoveryKey, SlotPayload(childKeys.copyVmk(), area, false),
                    V2.slotAd(vaultId, SlotTable.index(area, SlotRole.RECOVERY), h.recoverySalt, h.recoveryParameters.opsLimit, h.recoveryParameters.memLimit), random)
            } finally {
                recoveryKey.close()
            }
            child.commitHeader(
                h.withSlot(SlotTable.index(area, SlotRole.UNLOCK), unlockSlot)
                    .withSlot(SlotTable.index(area, SlotRole.RECOVERY), recoverySlot)
                    .withSlot(SlotTable.index(area, SlotRole.DURESS), SlotsV2.random(random)),
            )
        }
        // 3. In use.
        commitIndex(manifest.copy(generation = manifest.generation + 1, children = manifest.children.map { it.withState(ChildArea.STATE_IN_USE) }))
        settleAreasHeld(changed = true)
        area
    }
}

/**
 * A duress PIN for this area's decoy (§13): the third place of the decoy's
 * row, flag 1, wrapping the decoy's VMK. Set up in the kind the unlock
 * screen shows (§2).
 */
fun UnlockedVaultV2.setDuressSecret(secret: ByteArray, hardwareSecret: HardwareSecret): Unit = change {
    val childArea = manifest.children.singleOrNull() ?: throw NoDecoyException()
    val decoys = Decoys(this, fsForDecoys)
    val index = SlotTable.index(childArea.area, SlotRole.DURESS)
    // P15.2: the duress place itself does not count as "in use". Setting the same secret there
    // again (a change to the same one, or a retry after a set cut short between its two commits,
    // which left the slot written) rewrites one slot and makes no secret open two places (§2).
    if (decoys.secretInUse(secret, hardwareSecret, except = index)) throw SecretInUseException()
    // P15.2 fix round M1, D4's rule for a first set too: never an armed slot the index calls off.
    // So `duress_set` first, then the slot. Cut short between the two, the row says "On" while
    // nothing is armed: no erase can follow, and the owner can change or remove it. A change
    // (already "On") writes the slot alone.
    if (!childArea.duressSet) {
        commitIndex(manifest.copy(generation = manifest.generation + 1, children = manifest.children.map { it.withDuress(true) }))
    }
    decoys.withChild(manifest.children.single()) { child ->
        val h = child.currentHeader()
        val key = UnlockPath.deriveUnlockKey(secret, vaultId, h.unlockSalt, h.unlockParameters.opsLimit, h.unlockParameters.memLimit, hardwareSecret)
        val slot = try {
            SlotsV2.sealA(key, SlotPayload(child.keys.copyVmk(), childArea.area, true),
                V2.slotAd(vaultId, index, h.unlockSalt, h.unlockParameters.opsLimit, h.unlockParameters.memLimit), random)
        } finally {
            key.close()
        }
        child.commitHeader(h.withSlot(index, slot))
    }
}

/**
 * Removes the duress PIN of this area's decoy (P15.2, plan D4): the decoy's
 * duress place becomes random (one header commit under the decoy's anchor),
 * then `duress_set` false (one index commit). A change is [setDuressSecret]
 * again, which overwrites.
 *
 * The order is the safe one: cut short between the two, the index still says
 * "on" while the slot opens nothing, and removing again finishes it. The other
 * order could leave a duress secret armed that the owner was told is gone.
 * Every step can be done twice.
 *
 * @throws NoDecoyException
 */
fun UnlockedVaultV2.removeDuressSecret(): Unit = change {
    val childArea = manifest.children.singleOrNull() ?: throw NoDecoyException()
    Decoys(this, fsForDecoys).withChild(childArea) { child ->
        val h = child.currentHeader()
        child.commitHeader(h.withSlot(SlotTable.index(childArea.area, SlotRole.DURESS), SlotsV2.random(random)))
    }
    commitIndex(manifest.copy(generation = manifest.generation + 1, children = manifest.children.map { it.withDuress(false) }))
}

/**
 * Deletes this area's decoy, and the decoy's own decoy with it (§2): state
 * "deleting", both rows random, every container either can open destroyed,
 * then their records random and their areas back in this area's list.
 *
 * @return true when this call made slot 2 random because it opened the decoy
 *   or its decoy (§3.4): the platform then deletes the fingerprint's key, as
 *   turning it off does (P15.1 review M5).
 */
fun UnlockedVaultV2.deleteDecoy(): Boolean = change {
    val child = manifest.children.singleOrNull() ?: throw NoDecoyException()
    val slot2Before = VaultCrypto.hash(currentHeader().slot(V2.FINGERPRINT_SLOT))
    if (child.state != ChildArea.STATE_DELETING) {
        commitIndex(manifest.copy(generation = manifest.generation + 1, children = manifest.children.map { it.withState(ChildArea.STATE_DELETING) }))
    }
    Decoys(this, fsForDecoys).continueDelete(manifest.children.single())
    settleAreasHeld(changed = true)
    val slot2After = VaultCrypto.hash(HeaderV2.decode(fsForDecoys.readBytes(paths.header)).slot(V2.FINGERPRINT_SLOT))
    !VaultCrypto.constantTimeEquals(slot2Before, slot2After)
}

/**
 * True if [secret] opens any slot of any area (§2): one Argon2id and the 16
 * slots, as an unlock. Writes nothing. Every place that takes a new pattern
 * or PIN calls it **through the attempt counter** (P15.1 fix round,
 * [com.cairnlabs.core.unlock.NewSecretCheck]), so a refusal costs what an
 * unlock guess costs.
 */
fun UnlockedVaultV2.secretOpensAnySlot(secret: ByteArray, hardwareSecret: HardwareSecret): Boolean = change {
    Decoys(this, fsForDecoys).secretInUse(secret, hardwareSecret)
}

/**
 * Runs [test] with the area number, index key and backup info key of this
 * area's decoy and of the decoy's own decoy, until one answers true (P15.1
 * fix round, I3: does a decoy about to be deleted own the backup set?). The
 * keys are closed when this returns. False with no decoy.
 */
fun UnlockedVaultV2.anyDecoyArea(test: (area: Int, indexKey: SecretBytes, backupInfoKey: SecretBytes) -> Boolean): Boolean = change {
    val child = manifest.children.singleOrNull()
    if (child == null) {
        false
    } else {
        val keys = mutableListOf(AreaKeys(SecretBytes.adopt(child.vmk.copyToUnmanagedByteArray()), child.area))
        untilLock(AutoCloseable { keys.toList().forEach { it.close() } }) {
            runCatching {
                Decoys(this, fsForDecoys).withChild(child) { c ->
                    for (g in c.manifest.children) keys += AreaKeys(SecretBytes.adopt(g.vmk.copyToUnmanagedByteArray()), g.area)
                }
            }
            keys.any { test(it.area, it.indexKey, it.backupInfoKey) }
        }
    }
}

/**
 * A setup or delete this session left part-way (an error, not a crash) is
 * undone or finished now, as the next unlock would do it (§2), so the parent
 * may try again at once (P15.1). Says nothing: the screen that failed has
 * said it already, so [UnlockedVaultV2.decoySetupUndone] is left as it was.
 */
fun UnlockedVaultV2.finishDecoyStates(): Unit = change {
    val before = decoySetupUndone
    Decoys(this, fsForDecoys).finishChildStates()
    settleAreasHeld(changed = true)
    decoySetupUndone = before
}

/**
 * After a repair that lost the index (§10.4): a decoy is taken back by
 * entering its secret. Returns its area.
 *
 * "A repair of a decoy cannot reach its parent" (§10.4): an area whose own
 * index reaches this one through `children` (an area above it) is never
 * adopted; that, like no slot opening, is [NoDecoyException], so the screen
 * says nothing more (P15.1 review I1). If two other areas open, the one that
 * is no other's decoy is taken.
 */
fun UnlockedVaultV2.adoptDecoy(secret: ByteArray, hardwareSecret: HardwareSecret): Int = change {
    if (manifest.children.isNotEmpty()) throw DecoyExistsException()
    val h = currentHeader()
    val key = UnlockPath.deriveUnlockKey(secret, vaultId, h.unlockSalt, h.unlockParameters.opsLimit, h.unlockParameters.memLimit, hardwareSecret)
    val trial = try {
        SlotsV2.tryAll(key, h.slotTable, vaultId, h.unlockSalt, h.unlockParameters.opsLimit, h.unlockParameters.memLimit, SlotsV2.Path.UNLOCK)
    } finally {
        key.close()
    }
    trial.use { t ->
        val decoys = Decoys(this, fsForDecoys)
        val others = t.opened.filter { it.payload.area != area && !it.payload.duress }.distinctBy { it.payload.area }
        val reach = others.associate { it.payload.area to decoys.descendantsOf(it.payload.area, it.payload.vmk) }
        val found = others.firstOrNull { o ->
            area !in reach.getValue(o.payload.area) &&
                others.none { p -> p.payload.area != o.payload.area && o.payload.area in reach.getValue(p.payload.area) }
        } ?: throw NoDecoyException()
        val child = ChildArea(found.payload.area, SecretBytes.adopt(found.payload.vmk.copyToUnmanagedByteArray()), duressSet = false, state = ChildArea.STATE_IN_USE)
        commitIndex(manifest.copy(generation = manifest.generation + 1, children = listOf(child), freeAreas = manifest.freeAreas - child.area))
        settleAreasHeld(changed = true)
        child.area
    }
}

/** After a repair that lost the index (§10.4), "start again": the other areas become this area's to use; what is in them is erased at the next decoy setup. */
fun UnlockedVaultV2.claimAllAreas(): Unit = change {
    val taken = manifest.children.map { it.area }.toSet() + area
    commitIndex(manifest.copy(generation = manifest.generation + 1, freeAreas = (0 until V2.AREA_COUNT).filter { it !in taken }))
    settleAreasHeld(changed = true)
}

/**
 * P15.3 review I2: when this area turns the fingerprint on or off, slot 2 no longer matches any hash a decoy of
 * its own holds from before, so each is cleared (one index commit under the decoy's own anchor, as any
 * change inside it), down the chain. Then "an area that holds a `fingerprint_slot_hash`" means the area the
 * fingerprint was last pointed at, which is how lockdown's question finds it (spec Â§3.4). A decoy that
 * cannot be opened just now (its index unreadable) keeps its hash, as before this existed. An area opened
 * as a decoy cannot reach the one above it, so a stale hash up there stays until that one turns the
 * fingerprint on or off.
 */
internal fun UnlockedVaultV2.clearDescendantFingerprintHashes() {
    val decoys = Decoys(this, fsForDecoys)
    for (c in manifest.children) {
        try {
            decoys.withChild(c) { child ->
                val m = child.manifest
                if (m.fingerprintSlotHash != null) child.commitIndex(m.copy(generation = m.generation + 1, fingerprintSlotHash = null))
                child.clearDescendantFingerprintHashes()
            }
        } catch (_: Exception) {
            // Only exceptions: a simulated crash (an Error) must still stop the operation, as a real one would.
        }
    }
}

private fun ChildArea.withState(state: Long) = ChildArea(area, vmk, duressSet, state)
private fun ChildArea.withDuress(set: Boolean) = ChildArea(area, vmk, set, state)

/** The engine's work on other areas, with the parent's keys or the duress slot's. */
internal class Decoys(private val vault: UnlockedVaultV2, private val fs: VaultFileSystem) {
    private val paths = vault.paths

    /** True if [secret] opens any slot of any area (§2), slot [except] aside. One Argon2id, as an unlock. */
    fun secretInUse(secret: ByteArray, hardwareSecret: HardwareSecret, except: Int? = null): Boolean {
        val h = HeaderV2.decode(fs.readBytes(paths.header))
        val key = UnlockPath.deriveUnlockKey(secret, vault.vaultId, h.unlockSalt, h.unlockParameters.opsLimit, h.unlockParameters.memLimit, hardwareSecret)
        try {
            return SlotsV2.tryAll(key, h.slotTable, vault.vaultId, h.unlockSalt, h.unlockParameters.opsLimit, h.unlockParameters.memLimit, SlotsV2.Path.UNLOCK)
                .use { t -> t.opened.any { it.index != except } }
        } finally {
            key.close()
        }
    }

    /**
     * Opens a child the parent holds the key of, as its own area, for one
     * operation: its anchor and index checked as at any open (§10.2). Locked
     * when [block] returns.
     */
    fun <R> withChild(child: ChildArea, block: (UnlockedVaultV2) -> R): R {
        // The decoy's key and its words are in here: a lock of this vault wipes them too, whatever is still being done.
        return vault.untilLock(AreaKeys(SecretBytes.adopt(child.vmk.copyToUnmanagedByteArray()), child.area)) { keys ->
            val header = HeaderV2.decode(fs.readBytes(paths.header))
            val state = fs.readBytes(paths.state)
            val record = AnchorV2.openRecord(state, child.area, keys.stateKey, vault.vaultId)
            val opened = IndexFileV2.openRecord(IndexFileV2.parse(fs.readBytes(paths.index)).record(child.area), child.area, keys.indexKey, vault.vaultId)
            val hashes = opened.sealed.hash() to AnchorV2.headerHash(header, child.area)
            val commit = when {
                record.committed.matches(hashes.first, hashes.second) -> record.committed
                record.pending?.matches(hashes.first, hashes.second) == true -> record.pending!!
                else -> {
                    opened.close()
                    throw RollbackDetectedException()
                }
            }
            val handle = UnlockedVaultV2(fs, paths, keys, header, commit, opened.manifest, vault.random)
            vault.untilLock(AutoCloseable { handle.lock() }) { block(handle) }
        }
    }

    /**
     * P35.27: what [block] reads in the index of a [child] that is being undone or deleted; null if it does not open. Once
     * the child's row is random (§2), its anchor no longer matches and [withChild] refuses it, but its index record stays
     * as it was until the one commit that also takes it out of `children`. So it is then opened by its own key alone, and a
     * delete cut short anywhere still finds every area to hand back and the decoy's own decoy.
     */
    private fun <R : Any> readGoing(child: ChildArea, block: (ManifestV2) -> R): R? =
        runCatching { withChild(child) { block(it.manifest) } }.getOrNull() ?: runCatching {
            vault.untilLock(AreaKeys(SecretBytes.adopt(child.vmk.copyToUnmanagedByteArray()), child.area)) { k ->
                IndexFileV2.openRecord(IndexFileV2.parse(fs.readBytes(paths.index)).record(child.area), child.area, k.indexKey, vault.vaultId)
                    .use { block(it.manifest) }
            }
        }.getOrNull()

    /**
     * P35.27: how many of the other areas this one accounts for: its `free_areas`, its child, and what the child's own index
     * holds, down the chain. Null when that is not certain: a child whose index does not open, or a last one that looks
     * rebuilt without its index (§10.4), which forgot the area it held. Every setup gives a decoy a backup reminder and a
     * rebuild gives none, so one without a reminder is not taken for a decoy that never had an area to give.
     */
    fun areasHeld(): Int? = heldBelow(setOf(vault.area))?.minus(vault.area)?.size

    private fun heldBelow(above: Set<Int>): Set<Int>? {
        val out = vault.manifest.freeAreas.toMutableSet()
        for (child in vault.manifest.children) {
            if (child.area in above) return null
            val below = try {
                withChild(child) { c ->
                    Decoys(c, fs).heldBelow(above + child.area)
                        ?.takeIf { it.isNotEmpty() || (c.manifest.areaSettings?.backupReminderDays ?: 0L) > 0L }
                }
            } catch (_: Exception) {
                null
            } ?: return null
            out += child.area
            out += below
        }
        return out
    }

    /**
     * Every area [area]'s own index reaches through `children`, transitively,
     * opened with [vmk] (as the unlock's §3.5 rule walks them). An index that
     * does not open names none.
     */
    fun descendantsOf(area: Int, vmk: SecretBytes): Set<Int> {
        val index = IndexFileV2.parse(fs.readBytes(paths.index))
        val out = mutableSetOf<Int>()
        fun walk(a: Int, key: SecretBytes, seen: MutableSet<Int>) {
            val indexKey = VaultCrypto.deriveSubKey(key, VaultCrypto.SubKey.INDEX)
            try {
                IndexFileV2.openRecord(index.record(a), a, indexKey, vault.vaultId).use { opened ->
                    for (c in opened.manifest.children) {
                        if (!seen.add(c.area)) continue
                        out += c.area
                        walk(c.area, c.vmk, seen)
                    }
                }
            } catch (e: VaultTamperedException) {
                // Names no children.
            } finally {
                indexKey.close()
            }
        }
        walk(area, vmk, mutableSetOf(area))
        return out
    }

    // ---- Child states (§2, W-14) ---------------------------------------------------

    fun finishChildStates() {
        for (child in vault.manifest.children.toList()) {
            when (child.state) {
                ChildArea.STATE_SETTING_UP -> undoSetup(child)
                ChildArea.STATE_DELETING -> continueDelete(child)
            }
        }
    }

    /**
     * "Setting up" found at an unlock: the secrets to finish are gone, so the decoy goes as a deleted one does. After the
     * header commit it already opened with its own PIN, so it may hold items (P15.1 review M3), and a decoy of its own.
     */
    private fun undoSetup(child: ChildArea) {
        continueDelete(child)
        vault.decoySetupUndone = true
    }

    /**
     * "Deleting": from the header commit on (§2). Every step can be done twice, and finds the same areas, decoy's decoy and
     * files each time ([readGoing]): the last commit, one rename, is the only one that changes what it reads.
     */
    fun continueDelete(child: ChildArea) {
        // The child's own index names its decoy, if it set one up.
        val info = readGoing(child) { m ->
            Triple(m.freeAreas, m.children.map { ChildArea(it.area, SecretBytes.adopt(it.vmk.copyToUnmanagedByteArray()), it.duressSet, it.state) },
                listOfNotNull(m.fingerprintSlotHash))
        }
        val grand = info?.second.orEmpty()
        val below = grand.mapNotNull { g -> readGoing(g) { it.freeAreas to listOfNotNull(it.fingerprintSlotHash) } }
        val grandFree = below.flatMap { it.first }
        val grandHashes = below.flatMap { it.second }
        val gone = listOf(child.area) + grand.map { it.area }
        try {
            // 2. Both rows random, and slot 2 if it opens either.
            randomRows(gone, dropFingerprintIfIn = info?.third.orEmpty() + grandHashes)
            // 3. Every container either can open, key region first.
            val keys = (listOf(child) + grand).map { AreaKeys(SecretBytes.adopt(it.vmk.copyToUnmanagedByteArray()), it.area) }
            // A lock wipes them at once, whatever file this is at: the next unlock goes on from here.
            vault.untilLock(AutoCloseable { (keys + grand.map { it.vmk }).forEach { it.close() } }) {
                for (path in containers()) if (keys.any { opensUnder(it, path) }) vault.destroy(path)
            }
            // 4. Their records and anchors random, the areas back in this area's list.
            vault.commitIndex(
                vault.manifest.copy(
                    generation = vault.manifest.generation + 1,
                    children = vault.manifest.children.filter { it.area != child.area },
                    freeAreas = (vault.manifest.freeAreas + gone + info?.first.orEmpty() + grandFree).distinct().filter { it != vault.area }.sorted(),
                ),
                randomAreas = gone.toSet(),
                otherAnchors = gone.associateWith { vault.random(AnchorV2.RECORD_BYTES) },
            )
        } finally {
            grand.forEach { it.vmk.close() }
        }
    }

    /** The rows of [areas] become random; slot 2 too if its hash is one of [dropFingerprintIfIn]. Those rows are in no anchor that survives, so the header is written on its own. */
    private fun randomRows(areas: List<Int>, dropFingerprintIfIn: List<ByteArray>) {
        var h = HeaderV2.decode(fs.readBytes(paths.header))
        for (a in areas) for (role in SlotRole.entries) h = h.withSlot(SlotTable.index(a, role), SlotsV2.random(vault.random))
        val slot2 = VaultCrypto.hash(h.slot(V2.FINGERPRINT_SLOT))
        if (dropFingerprintIfIn.any { VaultCrypto.constantTimeEquals(it, slot2) }) h = h.withSlot(V2.FINGERPRINT_SLOT, SlotsV2.random(vault.random))
        writeHeader(h)
    }

    private fun writeHeader(h: HeaderV2) {
        fs.writeDurably(paths.tmpHeader, h.encode())
        fs.rename(paths.tmpHeader, paths.header)
        fs.syncDirectory(paths.base)
        fs.setModifiedTime(paths.header, PathsV2.FIXED_MTIME)
    }

    /**
     * `tmp/` too: a file that a stop left there half destroyed or half fetched (§26.14) can be another area's. One that is still
     * being written there has no key yet, so nobody can read it and it is left alone: this area may be the one writing it.
     * `arriving/` whole, a file that is not all there yet too, and `opened/`: only the owner's own area ever has some there.
     */
    private fun containers(): List<String> = paths.containerDirs().flatMap { dir ->
        fs.list(dir).filter { it.endsWith(".blob") || it.endsWith(".thumb") }.map { "$dir/$it" }
            .filter { dir != paths.tmp || vault.keyRegionOf(it)?.any { b -> b != 0.toByte() } == true }
    }

    /** Opens as kind 1 under [keys], or as kind 2 under its inbox pair. */
    private fun opensUnder(keys: AreaKeys, path: String): Boolean {
        val name = path.substringAfterLast('/')
        val kind = if (name.endsWith(".blob")) ItemKind.BLOB else ItemKind.THUMBNAIL
        val id = vault.idFromName(name, kind) ?: return false
        val region = vault.keyRegionOf(path) ?: return false
        val ctx = ContainerContext.Vault(vault.vaultId, keys.area)
        for (opener in listOf(KeyRegionOpener.Wrapped(keys.wrappingKeyFor(kind)), KeyRegionOpener.Inbox(keys.inbox))) {
            try {
                ContainerV2.openKeyRegion(region, opener, kind, ctx, id.toByteArray()).close()
                return true
            } catch (e: VaultTamperedException) {
                // Not this one.
            }
        }
        return false
    }

    // ---- The duress erase (§13) --------------------------------------------------------

    /** Step 1: every slot outside this area's row random, slot 2 too unless it is this area's. No anchor changes. */
    fun destroyOtherKeys() {
        val h = vault.currentHeader()
        val own = SlotTable.row(vault.area).toSet()
        var next = h
        for (i in 0 until V2.SLOT_COUNT) {
            if (i in own) continue
            if (i == V2.FINGERPRINT_SLOT && vault.fingerprintIsMine()) continue
            next = next.withSlot(i, SlotsV2.random(vault.random))
        }
        writeHeader(next)
        vault.currentHeader()
    }

    /** Step 3: `erase_pending`, every other record and anchor random, `record_length` what this area alone needs. */
    fun eraseIndexStep() {
        val others = (0 until V2.AREA_COUNT).filter { it != vault.area }
        vault.commitIndex(
            vault.manifest.copy(generation = vault.manifest.generation + 1, erasePending = true, children = emptyList(), freeAreas = others),
            shrink = true,
            randomAreas = others.toSet(),
            otherAnchors = others.associateWith { vault.random(AnchorV2.RECORD_BYTES) },
        )
    }

    /**
     * Step 5's list: every container this area cannot open. One its own index
     * names is never listed, without an open (P15.2 fix round M6): it is this
     * area's, damaged or not, as §12's sweep treats it.
     */
    fun eraseList(): EraseList {
        val own = vault.keys
        val named = vault.manifest.items.flatMap { listOf(paths.blob(it.id), paths.thumb(it.thumbId)) }.toHashSet()
        named += vault.shardFiles() // §27.4
        return EraseList(containers().filter { it !in named && !opensUnder(own, it) }, paths)
    }

    /** Step 6: once nothing is left, `erase_pending` cleared and `duress_spent` set. */
    fun markSpentIfDone() {
        if (!eraseList().isEmpty) return
        // Empty by now. That they were ever there says that a vault here had files in a backup.
        for (dir in listOf(paths.arriving, paths.opened)) if (fs.isDirectory(dir)) runCatching { fs.delete(dir) }
        vault.commitIndex(vault.manifest.copy(generation = vault.manifest.generation + 1, erasePending = false, duressSpent = true))
    }
}
