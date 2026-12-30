package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.engine.v2.UnlockedVaultV2

/**
 * When the copy to the folder may run on iPhone (decided by Owner 2026-12-29): never while a vault is open that the set on the phone is not surely for, a decoy
 * above all. Nor right after such a vault locked, when new files in the folder would tell that there is another one: then it waits for the owner's next opening,
 * or for background time that iPhone gives while no vault is open.
 *
 * An owner who opens the vault and locks it again before the set was looked at ([owns]) counts as another one: the copy then waits for the next opening too.
 *
 * It keeps nothing but one yes or no, in memory: no file and no page says that a copy waits. **Main thread only**, but for [owns].
 *
 * @param openNow the vault that is open now.
 * @param owns whether the set on the phone is that vault's own, by its keys (`BackupSets.owns`). It is not known yet right after an unlock: no, until then.
 */
class BackupTurn(private val openNow: () -> UnlockedVaultV2?, private val owns: (UnlockedVaultV2) -> Boolean) {
    /** The vault that locked last was not the owner. */
    private var afterAnother = false

    /** Inside the lock of [vault], before the set lets go of it. */
    fun locking(vault: UnlockedVaultV2) {
        afterAnother = !owns(vault)
    }

    /** @param inBackgroundTime iPhone gave the time by itself, at a moment that only iPhone picks. */
    fun mayRun(inBackgroundTime: Boolean): Boolean = openNow()?.let(owns) ?: (inBackgroundTime || !afterAnother)
}
