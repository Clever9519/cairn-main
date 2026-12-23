package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.crypto.BiometricSlot
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.KeySlots
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnlockPath
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultKeys
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.format.Commit
import com.cairnlabs.core.format.DamagedVaultException
import com.cairnlabs.core.format.Manifest
import com.cairnlabs.core.format.ManifestContainer
import com.cairnlabs.core.format.VaultAttemptsCodec
import com.cairnlabs.core.format.VaultHeader
import com.cairnlabs.core.format.VaultStateCodec
import com.cairnlabs.core.format.VaultStateRecord
import com.cairnlabs.core.io.VaultFileSystem

/**
 * The vault on disk, before it is unlocked: create one, open one, sweep, and
 * read or write the lockout counter. Opening returns an [UnlockedVault], which
 * holds the keys until it is locked.
 *
 * Everything follows docs/VAULT_FORMAT.md: §9 for crash ordering, §7.1 for the
 * open procedure, §2.1 for what counts as a wrong guess.
 *
 * **Pattern bytes are the caller's.** This class reads them and never keeps
 * them; the caller wipes its own array.
 */
class VaultStore(private val fs: VaultFileSystem) {

    private val live = VaultPaths.live

    /** True once a complete vault exists. A leftover `vault.new/` is not one. */
    fun exists(): Boolean = fs.isDirectory(VaultPaths.LIVE)

    /**
     * The launch half of the §9 sweep, before any unlock: deletes everything
     * in `vault/tmp/` and any half-made `vault.new/`. Run at every app start.
     * Orphaned containers need the manifest, so [UnlockedVault.sweepOrphans]
     * does those after unlock. The `rec/` and `share/` folders live elsewhere;
     * see [sweepTemporaryDirectory].
     */
    fun launchSweep() {
        fs.deleteRecursively(VaultPaths.STAGING)
        for (name in fs.list(live.tmp)) fs.deleteRecursively("${live.tmp}/$name")
    }

    // ---- Lockout counter (spec §8) -----------------------------------------

    /** Never throws. Absent or damaged is [AttemptsState.Damaged]: it fails closed. */
    fun readAttempts(): AttemptsState {
        val bytes = if (fs.exists(live.attempts)) fs.readBytes(live.attempts) else null
        return VaultAttemptsCodec.decode(bytes)
    }

    /**
     * Written with the same tmp → fsync → rename → fsync `vault/` as
     * everything else, outside §7.2. Durable when this returns, so a counted
     * guess survives a power cut.
     */
    fun writeAttempts(state: AttemptsState.Known) {
        fs.writeDurably(live.tmpAttempts, VaultAttemptsCodec.encode(state))
        fs.rename(live.tmpAttempts, live.attempts)
        fs.syncDirectory(live.base)
        fs.setModifiedTime(live.attempts, VaultPaths.FIXED_MTIME)
    }

    // ---- Create (spec §9, clarified in §16) -----------------------------------

    /**
     * Makes a new vault and returns it unlocked.
     *
     * Every file is written and fsynced into `vault.new/`, which is then renamed
     * to `vault/`, so a crash leaves no vault or a whole one. Slot 0 is the
     * unlock slot, slot 1 the recovery slot, slots 2–7 random (§2.2).
     *
     * @param hardwareSecret the device key; on Android, `getOrCreate()`'s result.
     * @param unlockParameters from the P3.2 calibration on this phone.
     * @throws VaultAlreadyExistsException if a vault exists. It is never replaced.
     */
    fun create(
        pattern: ByteArray,
        recoveryPhrase: RecoveryPhrase,
        hardwareSecret: HardwareSecret,
        unlockParameters: Argon2idParameters,
        recoveryParameters: Argon2idParameters,
        random: (Int) -> ByteArray = VaultCrypto::randomBytes,
    ): UnlockedVault {
        if (fs.exists(VaultPaths.LIVE)) throw VaultAlreadyExistsException()
        val stage = VaultPaths.staging
        fs.deleteRecursively(VaultPaths.STAGING)
        fs.createDirectories(stage.files)
        fs.createDirectories(stage.thumbs)
        fs.createDirectories(stage.tmp)

        val vaultId = random(VaultCrypto.VAULT_ID_BYTES)
        val unlockSalt = random(VaultCrypto.SALT_BYTES)
        val recoverySalt = random(VaultCrypto.SALT_BYTES)
        val keys = VaultKeys.create(random)
        try {
            val table = ByteArray(KeySlots.TABLE_BYTES)
            val unlockKey = UnlockPath.deriveUnlockKey(
                pattern, vaultId, unlockSalt, unlockParameters.opsLimit, unlockParameters.memLimit, hardwareSecret,
            )
            sealSlot(table, 0, unlockKey, keys, vaultId, unlockSalt, unlockParameters, random)
            val recoveryKey = recoveryPhrase.deriveRecoveryKey(recoverySalt, recoveryParameters)
            sealSlot(table, UnlockedVault.RECOVERY_SLOT_INDEX, recoveryKey, keys, vaultId, recoverySalt, recoveryParameters, random)
            for (i in 2 until KeySlots.SLOT_COUNT) {
                KeySlots.unused(random).copyInto(table, i * KeySlots.SLOT_BYTES)
            }

            val headerBytes = VaultHeader(
                vaultId, unlockSalt, recoverySalt, unlockParameters, recoveryParameters, table,
            ).encode()
            val manifest = Manifest(generation = 1, items = emptyList(), albums = emptyList())
            val manifestBytes = ManifestContainer.seal(manifest, keys.indexKey, vaultId, random)
            val commit = Commit(1, VaultCrypto.hash(manifestBytes), VaultCrypto.hash(headerBytes))
            val stateBytes = VaultStateCodec.seal(VaultStateRecord(commit, pending = null), keys.stateKey, vaultId, random)

            fs.writeDurably(stage.header, headerBytes)
            fs.writeDurably(stage.manifest, manifestBytes)
            fs.writeDurably(stage.state, stateBytes)
            fs.writeDurably(stage.attempts, VaultAttemptsCodec.encode(VaultAttemptsCodec.ZERO))
            for (path in listOf(stage.header, stage.manifest, stage.state, stage.attempts,
                stage.files, stage.thumbs, stage.tmp, stage.base)) {
                fs.setModifiedTime(path, VaultPaths.FIXED_MTIME)
            }
            // §9: vault.new/'s entries reach storage before it is renamed, and
            // the rename before this returns; otherwise a power cut could leave
            // vault.new/, which the launch sweep deletes.
            fs.syncDirectory(stage.base)
            fs.rename(VaultPaths.STAGING, VaultPaths.LIVE)
            fs.syncDirectory(VaultPaths.ROOT)

            return UnlockedVault(fs, keys, vaultId, VaultCrypto.hash(headerBytes), commit, manifest, random)
        } catch (e: Exception) {
            keys.close()
            throw e
        }
    }

    // ---- Restore (spec §10, corrected in §16) ------------------------------------

    /**
     * Rebuilds a vault from a `.vault` backup and returns it unlocked.
     *
     * Opens the backup with [phrase], then builds a new vault in `vault.new/`
     * under a fresh `vault_id`, re-encrypting every chunk, and renames it to
     * `vault/`. The same phrase opens the restored vault; [newPattern] and this
     * phone's [hardwareSecret] make its unlock slot.
     *
     * Refuses before writing anything if a vault exists, if the backup does
     * not verify or lacks any item or thumbnail (unless [allowPartial]), or if
     * there is not enough free space.
     *
     * @param allowPartial true only after the user has agreed to restore just
     *   the readable items, having seen an [IncompleteBackupException].
     * @param onProgress called after each item, for a progress bar.
     * @throws WrongCredentialException if the phrase does not open the backup.
     * @throws IncompleteBackupException if the backup is not whole and [allowPartial] is false.
     * @throws InsufficientSpaceException if the restored vault would not fit.
     * @throws com.cairnlabs.core.format.DamagedBackupException if the file is not a readable backup at all.
     */
    fun restoreFromBackup(
        backup: com.cairnlabs.core.io.RandomAccessSource,
        phrase: RecoveryPhrase,
        newPattern: ByteArray,
        hardwareSecret: HardwareSecret,
        unlockParameters: Argon2idParameters,
        allowPartial: Boolean = false,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        random: (Int) -> ByteArray = VaultCrypto::randomBytes,
    ): RestoreResult =
        VaultRestore(fs, random).run(backup, phrase, newPattern, hardwareSecret, unlockParameters, allowPartial, onProgress)

    // ---- Biometric unlock (spec §2.2 layout B) ------------------------------------

    /**
     * Phase 1 of a biometric unlock: the header's §2.1 checks, then slot
     * [BiometricSlot.INDEX]'s IV and sealed VMK and its associated data. The
     * platform sets up its decrypting cipher with these *before* the
     * fingerprint prompt, as a per-use key requires. Any slot parses; only the
     * Keystore can tell if it opens.
     *
     * @throws DamagedVaultException if the header is damaged; never a wrong guess.
     */
    fun readBiometricSlot(): BiometricUnlockInput {
        if (!exists()) throw VaultNotFoundException()
        val header = VaultHeader.decode(readOrDamaged(live.header, DamagedVaultException.Part.HEADER))
        val slot = header.slotTable.copyOfRange(
            BiometricSlot.INDEX * KeySlots.SLOT_BYTES,
            (BiometricSlot.INDEX + 1) * KeySlots.SLOT_BYTES,
        )
        return BiometricUnlockInput(BiometricSlot.decode(slot), BiometricSlot.associatedData(header.vaultId))
    }

    /**
     * Phase 2: the VMK the Keystore decrypted after the prompt opens the vault
     * exactly as any slot's would (§7.1). Takes ownership of [vmk]. It is
     * authentic: AES-GCM checked its tag over this vault's associated data.
     *
     * @throws DamagedVaultException, RollbackDetectedException as for [openWithPattern].
     */
    fun openWithBiometric(vmk: SecretBytes): UnlockedVault {
        val keys = VaultKeys.fromVmk(vmk)
        try {
            if (!exists()) throw VaultNotFoundException()
            val headerBytes = readOrDamaged(live.header, DamagedVaultException.Part.HEADER)
            val header = VaultHeader.decode(headerBytes)
            return openWithKeys(keys, header.vaultId, headerBytes)
        } catch (e: Exception) {
            keys.close()
            throw e
        }
    }

    // ---- Repair (spec §7.4) ----------------------------------------------------

    /**
     * Repairs the vault with the recovery phrase and returns it unlocked with
     * [newPattern] (spec §7.4, finding N-2). For a vault refused as damaged
     * (`vault.state`, `vault.hdr` or `manifest`) or as a possible rollback; on a
     * healthy vault it is the "forgot my pattern" reset.
     *
     * Rebuilds the index, header and `vault.state` in place; nothing is
     * re-encrypted. Items the index names that do not open, and orphaned
     * files that do not open, are left out only with [dropUnreadable]; other
     * orphaned files that open are taken back in. The biometric slot is
     * dropped, and the lockout counter reset.
     *
     * @param now milliseconds since the epoch, the `added_at` of adopted items.
     * @throws WrongCredentialException if the header is intact and the phrase opens no slot.
     * @throws VaultUnrepairableException if the header is missing, or too damaged to tell.
     * @throws RepairNeedsConsentException if something will not open and [dropUnreadable] is false.
     */
    fun repairWithRecoveryPhrase(
        phrase: RecoveryPhrase,
        newPattern: ByteArray,
        hardwareSecret: HardwareSecret,
        unlockParameters: Argon2idParameters,
        dropUnreadable: Boolean = false,
        now: Long,
        random: (Int) -> ByteArray = VaultCrypto::randomBytes,
    ): RepairResult = VaultRepair(fs, random).run(phrase, newPattern, hardwareSecret, unlockParameters, dropUnreadable, now)

    private fun sealSlot(
        table: ByteArray,
        index: Int,
        wrappingKey: SecretBytes,
        keys: VaultKeys,
        vaultId: ByteArray,
        salt: ByteArray,
        parameters: Argon2idParameters,
        random: (Int) -> ByteArray,
    ) {
        try {
            val slot = keys.useVmk { vmk ->
                KeySlots.seal(wrappingKey, vmk, vaultId, index, salt, parameters.opsLimit, parameters.memLimit, random)
            }
            slot.copyInto(table, index * KeySlots.SLOT_BYTES)
        } finally {
            wrappingKey.close()
        }
    }

    // ---- Open (spec §7.1) ------------------------------------------------------

    /**
     * Unlocks with the pattern.
     *
     * @throws WrongCredentialException only when the header is structurally
     *   sound and no slot opens. Only this counts toward lockout (§2.1).
     * @throws DamagedVaultException for a broken or missing file; offer the
     *   recovery phrase, and never count it as a guess.
     * @throws RollbackDetectedException per §7.1 step 4.
     * @throws com.cairnlabs.core.crypto.HardwareSecretUnavailableException if the
     *   device key is gone (factory reset, cleared Keystore): only the recovery
     *   phrase can open this vault now, and it is not a wrong pattern.
     * @throws com.cairnlabs.core.crypto.HardwareSecretTemporarilyUnavailableException if the
     *   device key exists but could not be used just now (phone locked, chip busy):
     *   try again; not a wrong pattern either.
     */
    fun openWithPattern(pattern: ByteArray, hardwareSecret: HardwareSecret): UnlockedVault =
        open(WrongCredentialException.Credential.PATTERN) { header ->
            val key = UnlockPath.deriveUnlockKey(
                pattern, header.vaultId, header.unlockSalt,
                header.unlockParameters.opsLimit, header.unlockParameters.memLimit, hardwareSecret,
            )
            Triple(key, header.unlockSalt, header.unlockParameters)
        }

    /** Unlocks with the recovery phrase. Same exceptions as [openWithPattern], minus the hardware one. */
    fun openWithRecoveryPhrase(phrase: RecoveryPhrase): UnlockedVault =
        open(WrongCredentialException.Credential.RECOVERY_PHRASE) { header ->
            val key = phrase.deriveRecoveryKey(header.recoverySalt, header.recoveryParameters)
            Triple(key, header.recoverySalt, header.recoveryParameters)
        }

    private fun open(
        credential: WrongCredentialException.Credential,
        derive: (VaultHeader) -> Triple<SecretBytes, ByteArray, Argon2idParameters>,
    ): UnlockedVault {
        if (!exists()) throw VaultNotFoundException()
        val headerBytes = readOrDamaged(live.header, DamagedVaultException.Part.HEADER)
        // §2.1: every structural check before Argon2id; a failure here is never a guess.
        val header = VaultHeader.decode(headerBytes)

        val (key, salt, parameters) = derive(header)
        val found = try {
            KeySlots.findSlot(key, header.slotTable, header.vaultId, salt, parameters.opsLimit, parameters.memLimit)
        } finally {
            key.close()
        } ?: throw WrongCredentialException(credential)

        val keys = VaultKeys.fromVmk(found.vmk)
        try {
            return openWithKeys(keys, header.vaultId, headerBytes)
        } catch (e: Exception) {
            keys.close()
            throw e
        }
    }

    private fun openWithKeys(keys: VaultKeys, vaultId: ByteArray, headerBytes: ByteArray): UnlockedVault {
        val stateBytes = readOrDamaged(live.state, DamagedVaultException.Part.STATE)
        val record = try {
            VaultStateCodec.open(stateBytes, keys.stateKey, vaultId)
        } catch (e: DamagedVaultException) {
            throw e
        } catch (e: VaultTamperedException) {
            throw DamagedVaultException(DamagedVaultException.Part.STATE, DamagedVaultException.Reason.FAILED_TO_OPEN)
        }

        val manifestBytes = readOrDamaged(live.manifest, DamagedVaultException.Part.MANIFEST)
        val headerHash = VaultCrypto.hash(headerBytes)
        val manifestHash = VaultCrypto.hash(manifestBytes)

        val commit = when {
            record.committed.matches(manifestHash, headerHash) -> record.committed
            record.pending?.matches(manifestHash, headerHash) == true -> {
                // §7.1 step 3: a crash mid-commit. Finish it; this is not an error.
                val pending = record.pending!!
                val finished = VaultStateCodec.seal(VaultStateRecord(pending, pending = null), keys.stateKey, vaultId)
                fs.writeDurably(live.tmpState, finished)
                fs.rename(live.tmpState, live.state)
                fs.syncDirectory(live.base)
                fs.setModifiedTime(live.state, VaultPaths.FIXED_MTIME)
                pending
            }
            else -> {
                // §7.1 step 4, but tell damage from a rollback first: a manifest
                // that does not even open is corruption, which the user should
                // be told as such (both lead to the repair of §7.4).
                try {
                    ManifestContainer.open(manifestBytes, keys.indexKey, vaultId)
                } catch (e: VaultTamperedException) {
                    throw DamagedVaultException(DamagedVaultException.Part.MANIFEST, DamagedVaultException.Reason.FAILED_TO_OPEN)
                }
                throw RollbackDetectedException()
            }
        }

        val manifest = try {
            ManifestContainer.open(manifestBytes, keys.indexKey, vaultId)
        } catch (e: VaultTamperedException) {
            throw DamagedVaultException(DamagedVaultException.Part.MANIFEST, DamagedVaultException.Reason.FAILED_TO_OPEN)
        }
        if (manifest.generation != commit.generation) throw RollbackDetectedException()

        return UnlockedVault(fs, keys, vaultId, headerHash, commit, manifest, VaultCrypto::randomBytes)
    }

    private fun readOrDamaged(path: String, part: DamagedVaultException.Part): ByteArray {
        if (!fs.exists(path) || fs.isDirectory(path)) {
            throw DamagedVaultException(part, DamagedVaultException.Reason.MISSING)
        }
        return fs.readBytes(path)
    }
}

/**
 * Empties a temp folder that lives outside `vault/`: `noBackupFilesDir/rec/`
 * for video recording and `filesDir/share/` for the share sheet (CLAUDE.md
 * rule 6; spec §1). Run at launch and on lock.
 */
fun sweepTemporaryDirectory(fs: VaultFileSystem, path: String) {
    for (name in fs.list(path)) fs.deleteRecursively("$path/$name")
}

/**
 * What a biometric unlock needs before the prompt (spec §2.2 layout B): the
 * slot's IV and sealed VMK, and the associated data the platform must pass to
 * its AES-GCM cipher.
 */
class BiometricUnlockInput internal constructor(
    val sealed: com.cairnlabs.core.crypto.BiometricSlot.Sealed,
    associatedData: ByteArray,
) {
    private val ad = associatedData.copyOf()
    val associatedData: ByteArray get() = ad.copyOf()
}
