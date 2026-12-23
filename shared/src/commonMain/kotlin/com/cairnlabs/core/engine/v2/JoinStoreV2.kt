package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.sync.SyncStore

/**
 * §26.12 (P34.5): this phone joins the set [source] opened, with [newSecret]
 * as its unlock secret, and opens the joined vault. [replace] is the
 * "Replace" choice (a restore: every other device of the set stops); false is
 * "Keep both". Replaces §15.4's new-vault restore for Drive sets: the joined
 * vault keeps the set's `vault_id`, area and VMK, so nothing is encrypted or
 * uploaded again. A `.vault` file and a folder set still restore with
 * [restoreFromBackup] and [restoreFromSet].
 *
 * Refused when a vault exists, as a restore is. A decoy never joins: only an
 * area opened by its own secret attaches a set ([mayUseDriveSync]), and a
 * joined vault is that area on this phone.
 *
 * @throws com.cairnlabs.core.engine.VaultAlreadyExistsException if a vault exists.
 */
fun VaultStoreV2.joinFromSet(
    store: SyncStore,
    source: JoinSource,
    phrase: RecoveryPhrase,
    newSecret: ByteArray,
    hardwareSecret: HardwareSecret,
    parameters: Argon2idParameters,
    device: SyncDevice,
    replace: Boolean,
    now: () -> Long,
): Pair<UnlockedVaultV2, JoinedSet> {
    val fs = fsForRepair
    if (fs.exists(paths.base)) throw com.cairnlabs.core.engine.VaultAlreadyExistsException()
    val postponeAt = now()
    val built = joinIntoStage(
        fs, randomForRepair, PathsV2(PathsV2.STAGING), store, source, phrase, newSecret, hardwareSecret, parameters,
        com.cairnlabs.core.format.v2.AttemptsV2.encode(0), device, replace, now,
        // A Replace is a restore: a timer already past moves a day ahead (P12.3c case 1.6). Keep both leaves timers to the set.
        adjustItems = if (!replace) ({ it }) else ({ items ->
            items.map { if (it.isTimerDue(postponeAt + RESTORE_RUN_MARGIN_MS)) it.copy(deleteAfter = postponeAt + RESTORE_TIMER_GRACE_MS) else it }
        }),
    )
    try {
        fs.rename(PathsV2.STAGING, paths.base)
        fs.syncDirectory("")
        val vault = openArea(built.keys, built.files.header, built.files.header.encode(), duress = false)
        return vault to built.joined
    } catch (e: Throwable) {
        built.keys.close()
        throw e
    }
}

/**
 * P35.16: this area's own index, or how it was opened, proves it is a decoy, so it never backs up by itself. Only a
 * duress slot leads to any of the three (§13), and only a decoy's row ever gets one, so a main vault never has them.
 *
 * A decoy opened by its own secret is known by [holdsADecoysAreas] instead, which is asked only where this area has no
 * backup of its own ([com.cairnlabs.core.backup.auto.closedTo]).
 */
val UnlockedVaultV2.isDecoyForBackup: Boolean get() = openedByDuress || manifest.erasePending || manifest.duressSpent

/** [UnlockedVaultV2.areasHeld] where the indexes cannot tell. */
internal const val AREAS_UNSURE = -1

/**
 * P35.27: works out [UnlockedVaultV2.areasHeld], once for an unlock and again when [changed] (a decoy set up, deleted or taken
 * back, or the areas claimed). On `vaultIo`, under the change lock: it may open the decoy's index. What cannot be told
 * leaves an earlier answer as it was.
 */
internal fun UnlockedVaultV2.settleAreasHeld(changed: Boolean = false): Unit = change {
    if (changed || areasHeld == null) areasHeld = Decoys(this, fsForDecoys).areasHeld() ?: areasHeld ?: AREAS_UNSURE
}

/**
 * P35.27: this area is a decoy by the areas it accounts for. There are three. A main vault accounts for both others in every
 * whole state: free, its decoy's, or its decoy's decoy's. A decoy accounts for one, the area above it never being named in
 * its index. False until [settleAreasHeld] ran, where it could not tell, and for an area that syncs, which no decoy does.
 *
 * Two kinds it does not catch, as before P35.27: a decoy's decoy and an area repaired without its index, which account for
 * none. And it takes a main vault for a decoy if an area was lost to it for good: a delete cut short by an older build, or
 * a decoy deleted after its index was lost. So it never outweighs a backup the area already has.
 */
internal val UnlockedVaultV2.holdsADecoysAreas: Boolean get() = areasHeld == 1 && activeSync == null

/** Plan decision (P34): a decoy never attaches to a Drive set or syncs with one ([isDecoyForBackup]). */
val UnlockedVaultV2.mayUseDriveSync: Boolean get() = !isDecoyForBackup

/**
 * P34.5: what a Drive restore joins. The set's `keys` when it has one (a v2
 * set); otherwise its newest head that opens (an older app's set, which the
 * join turns into a v2 set). Wrong words leave as
 * [com.cairnlabs.core.engine.WrongCredentialException], as a restore's do.
 */
fun joinSourceFor(store: SyncStore, set: com.cairnlabs.core.backup.set.BackupSetSource, setId: com.cairnlabs.core.format.ObjectId, phrase: RecoveryPhrase): JoinSource {
    val fromKeys = try {
        JoinSource.fromKeys(store, setId, phrase)
    } catch (_: com.cairnlabs.core.format.WrongRecoveryPhraseException) {
        throw com.cairnlabs.core.engine.WrongCredentialException(com.cairnlabs.core.engine.WrongCredentialException.Credential.RECOVERY_PHRASE)
    }
    if (fromKeys != null) return fromKeys
    val opened = openFirstHead(set, phrase)
    try {
        return JoinSource.fromHead(opened)
    } finally {
        opened.close()
    }
}
