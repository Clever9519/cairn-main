package com.cairnlabs.core.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.fingerprint.CaptureFingerprint
import com.cairnlabs.core.fingerprint.CheckState
import com.cairnlabs.core.fingerprint.FingerprintModel
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.ui.theme.tabular

/**
 * The open vault's fingerprint model (P18.8), for every Details sheet below the unlocked screens. Null where
 * there is none (a preview, a test): the sheet then shows the fingerprint with no Check and no Copy.
 */
internal val LocalFingerprintCheck = staticCompositionLocalOf<FingerprintModel?> { null }

/**
 * "Fingerprint (SHA-256)" on a Details sheet (P18.8, plan F7; a card of its own, P21.5): the item's
 * `capture_sha256` in groups of four, Copy, Check (with progress for a large video and a Stop), the result line,
 * and the honest help line. An item with no fingerprint says "Not recorded (added before this version)" and offers
 * nothing to check.
 */
@Composable
internal fun FingerprintSection(item: ItemV2, modifier: Modifier = Modifier) {
    val model = LocalFingerprintCheck.current
    val sha = item.captureSha256
    val scheme = MaterialTheme.colorScheme
    DisposableEffect(item.id, model) { onDispose { model?.reset() } }
    Surface(
        color = scheme.surfaceContainer,
        contentColor = scheme.onSurface,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, scheme.outlineVariant),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(CaptureFingerprint.TITLE, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
            if (sha == null) {
                Text(CaptureFingerprint.NOT_RECORDED, style = MaterialTheme.typography.bodyLarge)
            } else {
                val hex = CaptureFingerprint.hex(sha)
                Text(
                    CaptureFingerprint.grouped(sha),
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.semantics { contentDescription = "Fingerprint $hex" },
                )
                if (model != null) {
                    val state = model.stateFor(item.id)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        VaultTonalButton(onClick = { model.copy(item) }) {
                            Text(if (model.copiedFor(item.id)) "Copied" else "Copy")
                        }
                        when (state) {
                            is CheckState.Running -> VaultTonalButton(onClick = model::cancel) { Text("Stop") }
                            else -> VaultTonalButton(onClick = { model.check(item) }) { Text("Check") }
                        }
                    }
                    if (model.copiedFor(item.id)) {
                        Text(CaptureFingerprint.COPIED_LINE, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    }
                    when (state) {
                        CheckState.Idle -> {}
                        is CheckState.Running -> {
                            LinearProgressIndicator(progress = { state.percent / 100f }, modifier = Modifier.fillMaxWidth())
                            Text("Checking… ${state.percent}%", style = MaterialTheme.typography.bodyMedium.tabular())
                        }
                        is CheckState.Done -> Text(
                            CaptureFingerprint.lineFor(state.outcome, formatDate(item.addedAt)),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
                // Only under a real fingerprint: under "Not recorded" there is nothing for it to explain.
                Text(
                    CaptureFingerprint.HELP,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}
