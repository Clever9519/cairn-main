package com.cairnlabs.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * The "Offline Vault" row's words in Vault settings, About (P24.1, plan F3.9). True to CLAUDE.md rule 3: billing is not
 * something the owner switches on, so Play is never said to be "if enabled". Approved for onboarding page 1 and this
 * row only, not for the store, ads or the website.
 */
internal object OfflineVaultText {
    const val TITLE = "Offline Vault"
    const val DETAIL = "Goes online only for Google Drive, Google Play and the Smart search downloads."
    val LINES = listOf(
        "Google Drive backup and restore: only while Drive backup is on, or while you restore from Google Drive.",
        "Google Play: to check Pro, and while the Pro screen or a purchase is open, including Play's own usage logs.",
        "Smart search: to download each part once, when you turn it on. Nothing of yours is sent.",
        "Nothing else. No account, no ads, no analytics.",
    )
}

/** The short sheet the Offline Vault row opens. */
@Composable
internal fun OfflineVaultSheet(onDismiss: () -> Unit) {
    VaultSheet(onDismiss = onDismiss, title = OfflineVaultText.TITLE) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (line in OfflineVaultText.LINES) {
                Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
