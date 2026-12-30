package com.cairnlabs.core.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.ui.theme.VaultIcons

/** Where "Email us" writes to (P36.1): the one place the address is written. */
const val SUPPORT_EMAIL = "cairn.support@example.com"

/** The only words of the vault's own that go into the email: its subject. */
const val SUPPORT_SUBJECT = "Cairn"

/** P33.22, iPhone: what is handed to the mail app: the address and the subject, nothing of the phone or the vault. */
internal fun supportMailAddress(): String = "mailto:$SUPPORT_EMAIL?subject=$SUPPORT_SUBJECT"

internal object HelpText {
    const val EMAIL = "Email us"
    const val EMAIL_DETAIL = "Opens your mail app"
    const val VERSION = "Version"
    val noMailApp = "No mail app was found. The address is copied: $SUPPORT_EMAIL"
}

/**
 * The rows of "Help and privacy" (P36.1). Nothing here reads the vault, so it is the same in every area.
 * [onEmail] is false when the phone has no mail app.
 */
@Composable
internal fun HelpAndPrivacyRows(onEmail: (() -> Boolean)?, onNoMailApp: () -> Unit, version: String) {
    var policy by remember { mutableStateOf(false) }
    if (policy) PrivacyPolicySheet { policy = false }
    val clipboard = LocalClipboardManager.current
    ListRow(
        title = HelpText.EMAIL,
        icon = VaultIcons.Share,
        detail = HelpText.EMAIL_DETAIL,
        end = RowEnd.Chevron,
        enabled = onEmail != null,
        onClick = onEmail?.let { open ->
            {
                if (!open()) {
                    clipboard.setText(AnnotatedString(SUPPORT_EMAIL))
                    onNoMailApp()
                }
            }
        },
    )
    ListRow(title = PrivacyPolicyText.TITLE, icon = VaultIcons.Description, end = RowEnd.Chevron, onClick = { policy = true })
    ListRow(title = HelpText.VERSION, value = version)
}

/** The whole policy, inside the app: no web page is opened. */
@Composable
private fun PrivacyPolicySheet(onDismiss: () -> Unit) {
    VaultSheet(onDismiss = onDismiss, title = PrivacyPolicyText.TITLE) {
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        Text(PrivacyPolicyText.EFFECTIVE, style = MaterialTheme.typography.bodySmall, color = muted)
        for (section in PrivacyPolicyText.sections) {
            Text(section.heading, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp, bottom = 6.dp).semantics { heading() })
            for (paragraph in section.paragraphs) {
                Text(paragraph, style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.padding(bottom = 8.dp))
            }
        }
    }
}
