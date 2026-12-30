package com.cairnlabs.core.ui

import com.cairnlabs.core.backup.auto.IOS_DRIVE_SYNC

/**
 * What the iPhone says of Google Drive, tied to the switch that turns Drive on ([IOS_DRIVE_SYNC]; Owner, 2026-12-30): while it
 * is off nothing names Google Drive, and with it on every text is back as it was. `drive` is for the tests.
 */
object IphoneDriveTexts {
    /** The Backup page's row and the part of How Backups Work. */
    val SHOWN: Boolean get() = IOS_DRIVE_SYNC

    val offlineDetail: String get() = if (SHOWN) VaultWords.OFFLINE_DETAIL else VaultWords.OFFLINE_DETAIL_NO_DRIVE

    /** A row of the welcome pages: the one that says what goes online names a cloud backup only where there is one. */
    fun welcomeRow(row: IphoneOnboardingRow): IphoneOnboardingRow = welcomeRow(row, SHOWN)

    internal fun welcomeRow(row: IphoneOnboardingRow, drive: Boolean): IphoneOnboardingRow =
        if (drive || CLOUD_BACKUP !in row.line) row else IphoneOnboardingRow(row.symbol, row.title, row.line.replace(CLOUD_BACKUP, ""))

    private const val CLOUD_BACKUP = "cloud backup and "
}
