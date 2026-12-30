package com.cairnlabs.core.pro

import com.cairnlabs.core.settings.AppSettings

/**
 * What an unlock does once Pro has ended (plan §6.1): Photo after wrong tries and Unlock history are turned off, and
 * the owner is told, once per install. Both belong to the install, so whichever area unlocks first does it, in the
 * same words.
 *
 * **"Capture while locked" stays on** (P24.5, Owner 2026-12-04, plan F6 q. C): the home-screen Camera, Scan and
 * Record icons keep their place, and opened without Pro they ask for it (`LockedCameraStart.NEEDS_PRO`) and take
 * nothing. Turning the switch off stays the owner's choice in Vault settings.
 *
 * It is given no vault: **nothing saved is touched**, and the duress PIN and the decoy cannot be reached from here.
 * The disguise stays (switching back on its own would show what the app is).
 */
object ProDowngrade {

    const val PHOTO_OFF = "Photo after wrong tries is part of Pro. It's off; any photo it took is in the vault."
    const val HISTORY_OFF = "Unlock history is part of Pro. It's off; what it already noted stays until you clear it."

    /**
     * Said with the others, **whether or not there is a decoy or a duress PIN**: nothing here may depend on that, so
     * the notice reads the same on every phone and in every area (P23.1).
     */
    const val DECOY_KEPT = "Your decoy and duress PIN keep working. Get Pro to change them."

    /**
     * @param ended [ProState.proEnded], never just "no Pro": a trial not started turns nothing off.
     * @return the notice to show, or null: nothing was on, or the owner has had the notice before.
     */
    fun apply(
        ended: Boolean,
        settings: AppSettings,
        updateSettings: (AppSettings) -> Unit,
        noticeSeen: () -> Boolean,
        noticeShown: () -> Unit,
    ): String? = lines(ended, settings, updateSettings, noticeSeen, noticeShown)?.joinToString("\n")

    /**
     * [apply] as the list of lines (P27.7): Photos shows "N Pro features are now off" and a sheet with the lines, in
     * place of joining them into the unlock notice. The same once-per-install rule.
     */
    fun lines(
        ended: Boolean,
        settings: AppSettings,
        updateSettings: (AppSettings) -> Unit,
        noticeSeen: () -> Boolean,
        noticeShown: () -> Unit,
    ): List<String>? {
        if (!ended) return null
        val off = mutableListOf<String>()
        val photo = settings.intruderPhotoAfter != 0
        val history = settings.unlockHistory
        if (photo || history) updateSettings(settings.copy(intruderPhotoAfter = 0, unlockHistory = false))
        if (photo) off += PHOTO_OFF
        if (history) off += HISTORY_OFF
        if (off.isEmpty() || noticeSeen()) return null
        noticeShown()
        return off + DECOY_KEPT
    }
}
