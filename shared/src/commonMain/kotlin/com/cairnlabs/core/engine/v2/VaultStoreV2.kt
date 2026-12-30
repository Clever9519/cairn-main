package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnlockPath
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.engine.RollbackDetectedException
import com.cairnlabs.core.engine.VaultAlreadyExistsException
import com.cairnlabs.core.engine.VaultNotFoundException
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.format.Commit
import com.cairnlabs.core.format.VaultStateRecord
import com.cairnlabs.core.format.v2.AnchorV2
import com.cairnlabs.core.format.v2.AttemptsV2
import com.cairnlabs.core.format.v2.BackupV2
import com.cairnlabs.core.format.v2.DamagedV2Exception
import com.cairnlabs.core.format.v2.DamagedV2Exception.Part
import com.cairnlabs.core.format.v2.DamagedV2Exception.Reason
import com.cairnlabs.core.format.v2.HeaderV2
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.SlotPayload
import com.cairnlabs.core.format.v2.SlotRole
import com.cairnlabs.core.format.v2.SlotTable
import com.cairnlabs.core.format.v2.SlotsV2
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.VaultFileSystem

/**
 * A v2 vault on disk, before it is unlocked (spec v2): create one, unlock
 * one, sweep, and read or write the lockout counter. Unlocking returns an
 * [UnlockedVaultV2] for the one area that opened.
 *
 * Secrets are the caller's: this reads them and never keeps them.
 */
class VaultStoreV2(
    private val fs: VaultFileSystem,
    private val random: (Int) -> ByteArray = VaultCrypto::randomBytes,
    base: String = PathsV2.LIVE,
) {
    internal val paths = PathsV2(base)
    internal val fsForRepair: VaultFileSystem get() = fs
    internal val randomForRepair: (Int) -> ByteArray get() = random

    fun exists(): Boolean = fs.isDirectory(paths.base) && fs.exists(paths.index)

    /** Which format the folder holds (P14.7): a v1 vault here is opened by the v1 engine, then upgraded. */
    fun folder(): com.cairnlabs.core.engine.VaultFolder = com.cairnlabs.core.engine.VaultFolder.detect(fs, paths.base)

    /**
     * At every app start: empties `tmp/` and deletes a half-made `vault.new/`
     * (v1 §9). A container in `tmp/` may be one a crash stopped destroying
     * ([UnlockedVaultV2.destroy]), so its key region is overwritten before it
     * goes; that needs no key.
     *
     * Not `arriving/`: what a job without keys fetched of a restore waits there for the next opening, and a file that was cut off goes on
     * where it was (docs/DESIGN_CLOUD_2.md, part C). Nor `opened/`, the cache (§26.14), and what was on its way out of it goes back there, to be deleted later.
     */
    fun launchSweep() {
        fs.deleteRecursively(PathsV2.STAGING)
        val opened = com.cairnlabs.core.backup.set.OpenedFiles(fs, paths.base)
        for (name in fs.list(paths.tmp)) {
            val path = "${paths.tmp}/$name"
            if (opened.takeBack(path)) continue
            if (!fs.isDirectory(path) && (name.endsWith(".blob") || name.endsWith(".thumb"))) {
                UnlockedVaultV2.destroyTmp(fs, path, random)
            } else {
                fs.deleteRecursively(path)
            }
        }
        // A save that the end of the app cut short left the time of now on a file: it would say when something was changed.
        runCatching { paths.usualTimes(fs) }
    }

    // ---- Lockout (§11) -------------------------------------------------------

    /** Never throws; absent or damaged fails closed. */
    fun readAttempts(): AttemptsState = AttemptsV2.decode(if (fs.exists(paths.attempts)) fs.readBytes(paths.attempts) else null)

    /** Durable when this returns, so a counted guess survives a power cut. */
    fun writeAttempts(state: AttemptsState.Known) {
        fs.writeDurably(paths.tmpAttempts, AttemptsV2.encode(state))
        fs.rename(paths.tmpAttempts, paths.attempts)
        fs.syncDirectory(paths.base)
        fs.setModifiedTime(paths.attempts, PathsV2.FIXED_MTIME)
    }

    // ---- Create (§2) ------------------------------------------------------------

    /**
     * Makes a new vault with three areas and returns the owner's, unlocked.
     * The owner's vault takes an area at random (W-17); the other two are
     * random bytes. Everything is written into `vault.new/` and renamed, so a
     * crash leaves no vault or a whole one.
     *
     * @throws VaultAlreadyExistsException if a vault (of either format) exists.
     */
    fun create(
        secret: ByteArray,
        phrase: RecoveryPhrase,
        hardwareSecret: HardwareSecret,
        unlockParameters: Argon2idParameters,
        recoveryParameters: Argon2idParameters,
        /** P19.1: the owner skipped saving the words at setup; backups stay off until they do. */
        wordsNotSaved: Boolean = false,
        /** P19.8: false when the owner chose "Don't keep them on this phone": the index keeps no words (and they count as saved). */
        keepWords: Boolean = true,
        /** P23.6: when set, the vault starts with [com.cairnlabs.core.files.StarterFolders] made at this time; null makes none. */
        starterFoldersAt: Long? = null,
        /**
         * P24.2: which starters, from setup's picks; nothing is made when [starterFoldersAt] is null. They are ordinary
         * folders, known by name only (schema 7): no format change.
         */
        starterFolders: List<com.cairnlabs.core.files.StarterFolder> = com.cairnlabs.core.files.StarterFolders.DEFAULT,
    ): UnlockedVaultV2 {
        if (fs.exists(paths.base)) throw VaultAlreadyExistsException()
        val stage = PathsV2(PathsV2.STAGING)
        fs.deleteRecursively(stage.base)
        for (dir in stage.newDirs()) fs.createDirectories(dir)

        val vaultId = random(16)
        val unlockSalt = random(16)
        val recoverySalt = random(16)
        val area = randomArea()
        val keys = AreaKeys(SecretBytes.adopt(random(32)), area)
        try {
            val table = ByteArray(HeaderV2.TABLE_BYTES)
            for (i in 0 until V2.SLOT_COUNT) SlotsV2.random(random).copyInto(table, i * V2.SLOT_BYTES)
            val unlockKey = UnlockPath.deriveUnlockKey(
                secret, vaultId, unlockSalt, unlockParameters.opsLimit, unlockParameters.memLimit, hardwareSecret,
            )
            sealInto(table, SlotTable.index(area, SlotRole.UNLOCK), unlockKey, keys, false, vaultId, unlockSalt, unlockParameters)
            val recoveryKey = phrase.deriveRecoveryKey(recoverySalt, recoveryParameters)
            sealInto(table, SlotTable.index(area, SlotRole.RECOVERY), recoveryKey, keys, false, vaultId, recoverySalt, recoveryParameters)
            val header = HeaderV2(vaultId, unlockSalt, recoverySalt, unlockParameters, recoveryParameters, table)
            val headerBytes = header.encode()

            val backupSlot = keys.useVmk { vmk ->
                BackupV2.makeBackupSlot(phrase, vmk, area, recoveryParameters.opsLimit, recoveryParameters.memLimit, random)
            }
            val manifest = ManifestV2(
                generation = 1, items = emptyList(),
                albums = starterFoldersAt?.let { com.cairnlabs.core.files.StarterFolders.albums(it, random, starterFolders) }.orEmpty(),
                freeAreas = (0 until V2.AREA_COUNT).filter { it != area }, backupSlot = backupSlot,
                // P19.1: the words, sealed in the index, so they can be shown again later.
                recoveryEntropy = if (keepWords) phrase.entropyForIndex() else null, wordsNotSaved = wordsNotSaved && keepWords,
            )
            val record = IndexFileV2.sealRecord(manifest, area, keys.indexKey, vaultId, random)
            val indexBytes = IndexFileV2.write(null, area, record, random = random)
            val commit = Commit(1, record.hash(), AnchorV2.headerHash(header, area))
            val anchor = AnchorV2.sealRecord(VaultStateRecord(commit, null), area, keys.stateKey, vaultId, random)
            val stateBytes = AnchorV2.write(null, mapOf(area to anchor), random)

            fs.writeDurably(stage.header, headerBytes)
            fs.writeDurably(stage.index, indexBytes)
            fs.writeDurably(stage.state, stateBytes)
            fs.writeDurably(stage.attempts, AttemptsV2.encode(0))
            fs.writeDurably(stage.inboxPub, keys.inbox.publicKey)
            for (p in listOf(stage.header, stage.index, stage.state, stage.attempts, stage.inboxPub) + stage.newDirs() + stage.base) {
                fs.setModifiedTime(p, PathsV2.FIXED_MTIME)
            }
            fs.syncDirectory(stage.base)
            fs.rename(stage.base, paths.base)
            fs.syncDirectory("")
            return UnlockedVaultV2(fs, paths, keys, header, commit, manifest, random)
        } catch (e: Throwable) {
            keys.close()
            throw e
        }
    }

    /** An area number with no bias: bytes of 255 are drawn again. */
    internal fun randomArea(): Int {
        while (true) {
            val b = random(1)[0].toInt() and 0xFF
            if (b < 255) return b % V2.AREA_COUNT
        }
    }

    private fun sealInto(
        table: ByteArray,
        index: Int,
        wrappingKey: SecretBytes,
        keys: AreaKeys,
        duress: Boolean,
        vaultId: ByteArray,
        salt: ByteArray,
        parameters: Argon2idParameters,
    ) {
        try {
            val slot = SlotsV2.sealA(
                wrappingKey, SlotPayload(keys.copyVmk(), keys.area, duress),
                V2.slotAd(vaultId, index, salt, parameters.opsLimit, parameters.memLimit), random,
            )
            slot.copyInto(table, index * V2.SLOT_BYTES)
        } finally {
            wrappingKey.close()
        }
    }

    // ---- Unlock (§3.5) -------------------------------------------------------------

    /**
     * Unlocks with a pattern or PIN: one Argon2id, one hardware call, all 16
     * slots tried. Opens the area §3.5 picks; a duress slot is reported in
     * [UnlockedVaultV2.openedByDuress] and its erase run by the caller (§13).
     *
     * @throws WrongCredentialException when the header is sound, no slot is damaged, and nothing opens.
     * @throws DamagedV2Exception for a broken file, or a damaged slot when nothing opens: never a guess.
     * @throws RollbackDetectedException per v1 §7.1 step 4.
     */
    fun unlock(secret: ByteArray, hardwareSecret: HardwareSecret): UnlockedVaultV2 {
        val (headerBytes, header) = readHeader()
        val key = UnlockPath.deriveUnlockKey(
            secret, header.vaultId, header.unlockSalt,
            header.unlockParameters.opsLimit, header.unlockParameters.memLimit, hardwareSecret,
        )
        try {
            val trial = SlotsV2.tryAll(key, header.slotTable, header.vaultId, header.unlockSalt,
                header.unlockParameters.opsLimit, header.unlockParameters.memLimit, SlotsV2.Path.UNLOCK)
            // The key stays open through the unlock so a spent duress slot can be rewritten (§13).
            return openChosen(trial, header, headerBytes, WrongCredentialException.Credential.PATTERN) { index, area, duress, vmk ->
                SlotsV2.sealA(
                    key, SlotPayload(vmk, area, duress),
                    V2.slotAd(header.vaultId, index, header.unlockSalt, header.unlockParameters.opsLimit, header.unlockParameters.memLimit),
                    random,
                )
            }
        } finally {
            key.close()
        }
    }

    /** Unlocks with the recovery phrase: only recovery places count. */
    fun unlockWithPhrase(phrase: RecoveryPhrase): UnlockedVaultV2 {
        val (headerBytes, header) = readHeader()
        val key = phrase.deriveRecoveryKey(header.recoverySalt, header.recoveryParameters)
        val trial = try {
            SlotsV2.tryAll(key, header.slotTable, header.vaultId, header.recoverySalt,
                header.recoveryParameters.opsLimit, header.recoveryParameters.memLimit, SlotsV2.Path.RECOVERY)
        } finally {
            key.close()
        }
        return openChosen(trial, header, headerBytes, WrongCredentialException.Credential.RECOVERY_PHRASE)
    }

    /**
     * True only when [phrase] is **certainly** not this vault's (F28): the header reads intact, and no recovery
     * place opens or is damaged. Then the repair would refuse it too ([repairWithPhrase] reads the same header
     * fields and tries the same slots), so the reset can refuse it before asking for a new PIN. The first half of
     * [unlockWithPhrase] and nothing more: it opens no area and **writes nothing**. Anything it cannot read throws;
     * the caller then goes on to the repair, which decides as before.
     */
    fun recoveryPhraseIsWrong(phrase: RecoveryPhrase): Boolean {
        val (_, header) = readHeader()
        val key = phrase.deriveRecoveryKey(header.recoverySalt, header.recoveryParameters)
        val trial = try {
            SlotsV2.tryAll(key, header.slotTable, header.vaultId, header.recoverySalt,
                header.recoveryParameters.opsLimit, header.recoveryParameters.memLimit, SlotsV2.Path.RECOVERY)
        } finally {
            key.close()
        }
        return trial.use { it.opened.isEmpty() && it.damaged.isEmpty() }
    }

    /**
     * Phase 1 of a fingerprint unlock (§3.4): slot 2's IV, GCM output and
     * associated data, for the platform's cipher before the prompt.
     */
    fun readFingerprintSlot(): FingerprintSlotInput {
        val (_, header) = readHeader()
        val slot = header.slot(V2.FINGERPRINT_SLOT)
        if (!SlotsV2.isIntact(slot)) damaged(Part.SLOT, Reason.BAD_CHECKSUM)
        return FingerprintSlotInput(slot.copyOfRange(0, 12), slot.copyOfRange(12, 76), V2.bioSlotAd(header.vaultId))
    }

    /**
     * Lockdown (P15.3, spec §3.4): slot 2 becomes random bytes, **with no area open**, so a Lock button's
     * long press can lock first and clear the slot after. Slot 2 is in no area's row and no anchor's header
     * hash (§10), so nothing else is written: no index changes, and **every area keeps the
     * `fingerprint_slot_hash` it holds**, which is how the question "Turn fingerprint unlock back on?"
     * finds the area the fingerprint used to open. Written like the engine's own slot 2 write
     * (tmp, fsync, rename). Run on the vault's worker, so it never overlaps another header write; it does
     * nothing if there is no vault, and throws if the header is damaged (the caller ignores that: the
     * Keystore key is deleted as well).
     */
    fun clearFingerprintSlot() {
        if (!exists()) return
        val (_, header) = readHeader()
        val next = header.withSlot(V2.FINGERPRINT_SLOT, SlotsV2.random(random))
        fs.writeDurably(paths.tmpHeader, next.encode())
        fs.rename(paths.tmpHeader, paths.header)
        fs.syncDirectory(paths.base)
        fs.setModifiedTime(paths.header, PathsV2.FIXED_MTIME)
    }

    /**
     * Phase 2: the 48 bytes the Keystore decrypted (`VMK ‖ area ‖ reserved`).
     * Takes ownership of [plaintext]. **Accepted only if the area it opens
     * holds the hash of slot 2 as it is now** (W-5); otherwise
     * [FingerprintRefusedException], and the caller turns the fingerprint off.
     */
    fun unlockWithFingerprint(plaintext: SecretBytes): UnlockedVaultV2 {
        val (vmk, area) = plaintext.use { p ->
            require(p.size == SlotsV2.BIO_PLAINTEXT_BYTES) { "the fingerprint slot holds 48 bytes" }
            SecretBytes.adopt(p.copyOfRange(0, 32)) to (p[32].toInt() and 0xFF)
        }
        plaintext.close()
        if (area >= V2.AREA_COUNT) {
            vmk.close()
            throw FingerprintRefusedException()
        }
        val (headerBytes, header) = readHeader()
        val vault = openArea(AreaKeys(vmk, area), header, headerBytes, duress = false)
        val stored = vault.manifest.fingerprintSlotHash
        if (stored == null || !VaultCrypto.constantTimeEquals(stored, VaultCrypto.hash(header.slot(V2.FINGERPRINT_SLOT)))) {
            vault.lock()
            throw FingerprintRefusedException()
        }
        return vault
    }

    private fun readHeader(): Pair<ByteArray, HeaderV2> {
        if (!exists()) throw VaultNotFoundException()
        val bytes = readOrDamaged(paths.header, Part.HEADER)
        return bytes to HeaderV2.decode(bytes)
    }

    /**
     * §3.5 steps 4–6. One area: its duress slot counts over its unlock slot.
     * Several areas (one secret given to two): the one that is no other's
     * ancestor opens, so a secret set inside a decoy never opens the vault
     * above it.
     */
    private fun openChosen(
        trial: SlotsV2.TrialResult,
        header: HeaderV2,
        headerBytes: ByteArray,
        credential: WrongCredentialException.Credential,
        reseal: ((index: Int, area: Int, duress: Boolean, vmk: SecretBytes) -> ByteArray)? = null,
    ): UnlockedVaultV2 {
        if (trial.opened.isEmpty()) {
            if (trial.damaged.isNotEmpty()) damaged(Part.SLOT, Reason.BAD_CHECKSUM)
            throw WrongCredentialException(credential)
        }
        try {
            val byArea = trial.opened.groupBy { it.payload.area }
            val area = if (byArea.size == 1) byArea.keys.single() else pickNonAncestor(byArea, header)
            val chosen = byArea.getValue(area).let { slots -> slots.firstOrNull { it.payload.duress } ?: slots.first() }
            val duress = chosen.payload.duress
            val keys = AreaKeys(SecretBytes.adopt(chosen.payload.vmk.copyToUnmanagedByteArray()), area)
            val resealOpened = reseal?.let { r -> { d: Boolean -> chosen.index to r(chosen.index, area, d, keys.copyVmk()) } }
            return openArea(keys, header, headerBytes, duress, resealOpened)
        } finally {
            trial.close()
        }
    }

    private fun pickNonAncestor(byArea: Map<Int, List<SlotsV2.Opened>>, header: HeaderV2): Int {
        val index = IndexFileV2.parse(readOrDamaged(paths.index, Part.INDEX))
        // descendants[a] = every area a's index reaches through `children`, transitively.
        fun descendants(area: Int, vmk: SecretBytes, seen: MutableSet<Int>): Set<Int> {
            val out = mutableSetOf<Int>()
            val indexKey = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.INDEX)
            try {
                IndexFileV2.openRecord(index.record(area), area, indexKey, header.vaultId).use { opened ->
                    for (child in opened.manifest.children) {
                        if (!seen.add(child.area)) continue
                        out += child.area
                        out += descendants(child.area, child.vmk, seen)
                    }
                }
            } catch (e: VaultTamperedException) {
                // An index that does not open names no children.
            } finally {
                indexKey.close()
            }
            return out
        }
        val reach = byArea.mapValues { (area, slots) -> descendants(area, slots.first().payload.vmk, mutableSetOf(area)) }
        // The area that is no other opened area's ancestor: the one deepest down.
        return byArea.keys.sorted().firstOrNull { a -> byArea.keys.none { o -> o != a && o in reach.getValue(a) } }
            ?: byArea.keys.sorted().first()
    }

    /**
     * Opens [keys]'s area as v1 §7.1 does, per area (§10.2): its anchor
     * record, its index record, both hashes against `committed`, then
     * `pending` (finished if it matches), else damage or a rollback.
     */
    /** A vault [buildNewVault] made and the caller renamed into this store's folder, opened with its keys (no Argon2id). */
    internal fun openBuilt(keys: AreaKeys, header: HeaderV2): UnlockedVaultV2 = openArea(keys, header, header.encode(), duress = false)

    internal fun openArea(
        keys: AreaKeys,
        header: HeaderV2,
        headerBytes: ByteArray,
        duress: Boolean,
        resealOpened: ((Boolean) -> Pair<Int, ByteArray>)? = null,
    ): UnlockedVaultV2 {
        try {
            val area = keys.area
            val vaultId = header.vaultId
            val stateBytes = readOrDamaged(paths.state, Part.STATE)
            val record = try {
                AnchorV2.openRecord(stateBytes, area, keys.stateKey, vaultId)
            } catch (e: DamagedV2Exception) {
                throw e
            } catch (e: VaultTamperedException) {
                damaged(Part.STATE, Reason.FAILED_TO_OPEN)
            }
            val parsed = IndexFileV2.parse(readOrDamaged(paths.index, Part.INDEX))
            val opened = try {
                IndexFileV2.openRecord(parsed.record(area), area, keys.indexKey, vaultId)
            } catch (e: DamagedV2Exception) {
                throw e
            } catch (e: VaultTamperedException) {
                damaged(Part.INDEX, Reason.FAILED_TO_OPEN)
            }
            val indexHash = opened.sealed.hash()
            val headerHash = AnchorV2.headerHash(header, area)
            val commit = when {
                record.committed.matches(indexHash, headerHash) -> record.committed
                record.pending?.matches(indexHash, headerHash) == true -> {
                    val pending = record.pending!!
                    val sealed = AnchorV2.sealRecord(VaultStateRecord(pending, null), area, keys.stateKey, vaultId, random)
                    fs.writeDurably(paths.tmpState, AnchorV2.write(stateBytes, mapOf(area to sealed), random))
                    fs.rename(paths.tmpState, paths.state)
                    fs.syncDirectory(paths.base)
                    fs.setModifiedTime(paths.state, PathsV2.FIXED_MTIME)
                    pending
                }
                else -> {
                    opened.close()
                    throw RollbackDetectedException()
                }
            }
            if (opened.manifest.generation != commit.generation) {
                opened.close()
                throw RollbackDetectedException()
            }
            val vault = UnlockedVaultV2(fs, paths, keys, header, commit, opened.manifest, random, openedByDuress = duress, resealOpenedSlot = resealOpened)
            vault.afterUnlock()
            return vault
        } catch (e: Throwable) {
            keys.close()
            throw e
        }
    }

    private fun readOrDamaged(path: String, part: Part): ByteArray {
        if (!fs.exists(path) || fs.isDirectory(path)) damaged(part, Reason.TRUNCATED)
        return fs.readBytes(path)
    }

    private fun damaged(part: Part, reason: Reason): Nothing = com.cairnlabs.core.format.v2.damaged(part, reason)
}

/** What a fingerprint unlock needs before the prompt (§3.2 layout B). */
class FingerprintSlotInput internal constructor(iv: ByteArray, ciphertextAndTag: ByteArray, associatedData: ByteArray) {
    private val ivBytes = iv.copyOf()
    private val ct = ciphertextAndTag.copyOf()
    private val ad = associatedData.copyOf()
    val iv: ByteArray get() = ivBytes.copyOf()
    val ciphertextAndTag: ByteArray get() = ct.copyOf()
    val associatedData: ByteArray get() = ad.copyOf()
}

/**
 * The fingerprint opened an area that does not hold the hash of slot 2 as
 * it is now (§3.4, W-5): it was pointed elsewhere, or switched off and the
 * old slot put back. The caller turns the fingerprint off; the pattern or
 * PIN still opens the vault. Never a wrong guess.
 */
class FingerprintRefusedException internal constructor() :
    Exception("The fingerprint no longer opens this vault. Use the pattern or PIN.")
