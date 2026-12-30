package com.cairnlabs.core.protection

import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ChildArea

/**
 * P12.1b part 2 (Owner, 2026-12-08; DECISIONS "Phase 12 scope cut for launch", P15.7 fix 1 as a warning only):
 * a forced fingerprint opens the area it points at, not that area's decoy. The owner is told so, in the area the
 * fingerprint opens and only when that area has a decoy in use. A decoy shows it only about a decoy of its own, so
 * the line never names a vault the area shown does not already know about.
 */
internal object FingerprintDecoyNote {
    /** Under the Fingerprint unlock switch. */
    val SETTINGS get() = "${com.cairnlabs.core.unlock.BiometricWords.now.yours} opens this vault, not its decoy."

    /** On the parent's decoy page. */
    val DECOY_PAGE get() = "${com.cairnlabs.core.unlock.BiometricWords.now.unlock} opens this vault, not the decoy."

    /** This area set up a decoy that is in use. */
    fun hasDecoy(vault: UnlockedVaultV2): Boolean =
        vault.manifest.children.any { it.state == ChildArea.STATE_IN_USE }

    /**
     * The fingerprint opens this area (§3.4's hash check). It reads the header and caches it, so it runs under the
     * vault's change lock (never racing a commit) and off the main thread: through [com.cairnlabs.core.AppHost.fingerprintOpens].
     * False when it can't be read: no note beats a wrong one. A rollback found here is not reported: the next change
     * of the vault meets it again and fails as every change does.
     */
    fun opensThisArea(vault: UnlockedVaultV2): Boolean =
        runCatching { vault.change { vault.fingerprintIsMine() } }.getOrDefault(false)

    fun shows(fingerprintOn: Boolean, opensThisArea: Boolean, hasDecoy: Boolean): Boolean =
        fingerprintOn && opensThisArea && hasDecoy
}
