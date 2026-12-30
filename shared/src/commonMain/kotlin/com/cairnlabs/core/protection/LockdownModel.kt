package com.cairnlabs.core.protection

import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.settings.AppSettings
import com.cairnlabs.core.unlock.Fingerprint
import com.cairnlabs.core.unlock.FingerprintSetup

/**
 * Lockdown and "Require PIN after restart" (P15.3, plan D5 and D6; spec §3.4, v2 §17).
 *
 * **Lockdown** is a long press on any Lock button. It locks exactly as the button's tap does, and
 * turns fingerprint unlock off (the Keystore key at once, slot 2 random on the vault's worker, no
 * area open). Nothing on screen says so; the host adds a short vibration. If the fingerprint was
 * on, [AppSettings.lockdownPending] is set, and after the next pattern or PIN unlock **of an area
 * that still holds a `fingerprint_slot_hash`** the owner is asked "Turn fingerprint unlock back
 * on?" once. Any other area (a decoy the owner was forced to open) neither asks nor clears
 * anything.
 *
 * **The restart rule:** with [AppSettings.pinAfterRestart] on, the fingerprint is offered only when
 * the boot count equals [AppSettings.lastSecretUnlockBoot], which is written only by a pattern or
 * PIN unlock of **the area the fingerprint opens** ([secretUnlockOfFingerprintArea]), never by
 * another area's.
 *
 * Everything here is on the main thread. [settings] reads the host's copy; [save] replaces it and
 * writes the file. The lock is [lock] (the same as the Lock button's tap, with another reason).
 */
class LockdownModel(
    private val settings: () -> AppSettings,
    private val save: (AppSettings) -> Unit,
    private val bootCount: () -> Long?,
    private val fingerprint: Fingerprint,
    private val lock: () -> Unit,
) {

    /**
     * The long press. The vault locks first and whatever else fails cannot stop it (rule 5); the
     * fingerprint is then turned off, and a question is kept for later only if it was on.
     */
    fun lockdown() {
        try {
            lock()
        } finally {
            fingerprintOff()
        }
    }

    /**
     * Lockdown without the lock: the fingerprint goes off for the whole phone (the key at once, slot 2 random
     * on the worker), and a question is kept for later only if it was on. Read after any lock, so the
     * Keystore is never asked before the vault has locked (P15.3 review M1). The unlock screen calls it
     * too, when a pattern or PIN unlock of an area the fingerprint does not open comes while the restart
     * rule is on and not yet met (review I1): a forced decoy unlock then leaves no fingerprint that opens
     * the real vault, whatever is switched in Settings afterwards. Main thread; never throws.
     */
    fun fingerprintOff() {
        val wasOn = runCatching { fingerprint.isOn() }.getOrDefault(false)
        if (wasOn) runCatching { update { it.copy(lockdownPending = true) } }
        runCatching { fingerprint.lockdown() }
    }

    /**
     * A pattern or PIN unlock opened the area **the fingerprint opens** (the one whose
     * `fingerprint_slot_hash` matches slot 2): the restart rule is met for this boot. No other
     * area's unlock calls this.
     */
    fun secretUnlockOfFingerprintArea() {
        val boot = knownBoot() ?: return
        val s = settings()
        if (s.lastSecretUnlockBoot != boot) save(s.copy(lastSecretUnlockBoot = boot))
    }

    /** The question is due: a lockdown is waiting, [vault] still holds a fingerprint hash, and the fingerprint is off and possible. */
    fun shouldAsk(vault: UnlockedVaultV2): Boolean =
        settings().lockdownPending && vault.manifest.fingerprintSlotHash != null &&
            runCatching { fingerprint.isAvailable() && !fingerprint.isOn() }.getOrDefault(false)

    /**
     * "Yes": the same prompt Settings uses. A fingerprint that is on ends the question; any other end
     * (cancelled, failed) ends it too: "either way" (plan D5). A prompt stopped by the vault locking
     * gives no result, so the question comes again at the next unlock. Returns the function that cancels.
     */
    fun turnBackOn(vault: UnlockedVaultV2, onDone: (FingerprintSetup) -> Unit): () -> Unit =
        fingerprint.turnOn(vault) { result ->
            // A vault that locked while the prompt was up gives no answer (review M3): the question stays.
            if (result == FingerprintSetup.ON) fingerprintTurnedOn() else if (!vault.isLocked) answered()
            onDone(result)
        }

    /** "No". The fingerprint stays off; Settings can turn it on. */
    fun declined() = answered()

    /**
     * The fingerprint was turned on, in Settings or by the question: no lockdown is waiting any more,
     * and the area it now opens was opened by its pattern or PIN this session (the fingerprint was
     * off, so nothing else could have opened it), so this boot meets the restart rule.
     */
    fun fingerprintTurnedOn() {
        val boot = knownBoot()
        val s = settings()
        val next = s.copy(lockdownPending = false, lastSecretUnlockBoot = boot ?: s.lastSecretUnlockBoot)
        if (next != s) save(next)
    }

    /** The phone reports its boot count, so the restart rule can work (review M6). */
    fun restartRuleAvailable(): Boolean = knownBoot() != null

    private fun answered() {
        val s = settings()
        if (s.lockdownPending) save(s.copy(lockdownPending = false))
    }

    private fun update(change: (AppSettings) -> AppSettings) {
        val s = settings()
        val next = change(s)
        if (next != s) save(next)
    }

    private fun knownBoot(): Long? = runCatching { bootCount() }.getOrNull()?.takeIf { it in 1..U32_MAX }

    companion object {
        private const val U32_MAX = 0xFFFF_FFFFL

        /** The Settings switch's title, in every area. */
        const val PIN_AFTER_RESTART_TITLE = "Require pattern or PIN after restart"

        /** What it does; "pattern or PIN" because the unlock screen's kind is the owner's. */
        val PIN_AFTER_RESTART_DETAIL get() =
            "After the phone restarts, ${com.cairnlabs.core.unlock.BiometricWords.now.theOne} is not offered until you have entered your pattern or PIN once."

        /** Shown where the phone does not report its boot count: the switch is off-limits there. */
        const val PIN_AFTER_RESTART_UNAVAILABLE = "Not available on this phone: it does not report when it restarts."

        /** The help line under the switch (review M7): lockdown has no other name on screen. */
        val LOCKDOWN_HELP get() =
            "Long-press Lock to lock now and turn ${com.cairnlabs.core.unlock.BiometricWords.now.unlockInText} off until you next unlock with your pattern or PIN."

        /**
         * The restart rule (plan D6): may the fingerprint be offered now? Off, always. On, only when
         * the phone's boot count is known and equals the boot count at the last pattern or PIN unlock
         * of the fingerprint's area; unknown on either side fails closed.
         */
        fun fingerprintMayBeOffered(settings: AppSettings, bootCount: Long?): Boolean =
            !settings.pinAfterRestart ||
                (bootCount != null && bootCount in 1..U32_MAX && settings.lastSecretUnlockBoot == bootCount)
    }
}
