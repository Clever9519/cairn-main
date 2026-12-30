package com.cairnlabs.core.backup

import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.AreaSettings
import com.cairnlabs.core.format.v2.ItemV2

/**
 * P10.4: when a vault has gone too long without a backup, and the words for
 * it (docs/DECISIONS.md "P10.4"). Pure rules, no clock of its own: the
 * caller passes `now`. The reminder is an in-app card, never a notification.
 */
object BackupReminder {
    private const val DAY_MS = 86_400_000L

    /** New and upgraded vaults start here (decision 1). */
    const val DEFAULT_DAYS = 30L

    /** The Settings choices, in order. 0 is off. */
    val CHOICES: List<Long> = listOf(0L, 7L, 14L, 30L, 90L)

    /** A vault never backed up reminds once its oldest item is this old. */
    const val NEW_VAULT_GRACE_MS = 3L * DAY_MS

    /**
     * Whether the card shows (decision 2). [liveItems] are the vault's live
     * items (`UnlockedVaultV2.items`). A last backup in the future (the clock
     * was moved back) never reminds, and nothing added since a backup means
     * nothing to remind about.
     */
    fun due(lastBackupAt: Long, reminderDays: Long, liveItems: List<ItemV2>, now: Long): Boolean {
        if (reminderDays <= 0L || liveItems.isEmpty()) return false
        if (lastBackupAt == 0L) return now - liveItems.minOf { it.addedAt } >= NEW_VAULT_GRACE_MS
        if (lastBackupAt > now) return false
        return liveItems.any { it.addedAt > lastBackupAt } && now - lastBackupAt >= reminderDays * DAY_MS
    }

    /** "Never backed up", "Last backup today", "Last backup yesterday", "Last backup 12 days ago". A future date reads as today. */
    fun lastBackupText(lastBackupAt: Long, now: Long): String {
        if (lastBackupAt == 0L) return "Never backed up"
        return when (val days = maxOf(0L, now - lastBackupAt) / DAY_MS) {
            0L -> "Last backup today"
            1L -> "Last backup yesterday"
            else -> "Last backup $days days ago"
        }
    }

    /** "Off", "After a week", "After 2 weeks", "After a month", "After 3 months"; any other value "After N days". */
    fun choiceLabel(days: Long): String = when (days) {
        0L -> "Off"
        7L -> "After a week"
        14L -> "After 2 weeks"
        30L -> "After a month"
        90L -> "After 3 months"
        else -> "After $days days"
    }

    /** [settings] with `backupReminderDays` = [days], every other field kept (null settings: defaults plus [days]). */
    fun withDays(settings: AreaSettings?, days: Long): AreaSettings = AreaSettings(
        camera = settings?.camera,
        gallerySort = settings?.gallerySort ?: 0,
        galleryFilter = settings?.galleryFilter ?: 0,
        backupReminderDays = days,
    )

    /** Decision 1: sets [DEFAULT_DAYS] when the area's reminder is 0. Worker thread; one index commit, or none. */
    fun turnOnByDefault(vault: UnlockedVaultV2) {
        val current = vault.manifest.areaSettings
        if ((current?.backupReminderDays ?: 0L) != 0L) return
        vault.setAreaSettings(withDays(current, DEFAULT_DAYS))
    }
}
