package com.cairnlabs.core.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.protection.CameraWhileLocked
import com.cairnlabs.core.ui.theme.VaultIcons

/** The icon beside each of the sheet's points, in [CameraWhileLocked.SHEET_POINTS]' order. */
internal fun cameraPointIcons(): List<ImageVector> =
    listOf(VaultIcons.Add, VaultIcons.VisibilityOff, VaultIcons.Info, VaultIcons.PhotoCamera)

/**
 * P17.2 (Privacy board, P21.8b): the explainer for "Camera while locked", shown before it is turned on. What it does,
 * then [CameraWhileLocked.SHEET_POINTS] as rows: how to open it (the home-screen icon is added from the Camera page
 * once it is on), and its three limits (what you took is not shown until you unlock; after a decoy, open the real
 * vault once; anyone holding the phone can add photos). The same in every area. A window of the app, so it inherits
 * FLAG_SECURE.
 */
@Composable
internal fun CameraWhileLockedSheet(onTurnOn: () -> Unit, onNotNow: () -> Unit) {
    VaultSheet(onDismiss = onNotNow, title = CameraWhileLocked.SHEET_TITLE) {
        Text(CameraWhileLocked.ROW_DETAIL, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        val icons = cameraPointIcons()
        ListGroup {
            CameraWhileLocked.SHEET_POINTS.forEachIndexed { i, (heading, text) ->
                ListRow(title = heading, icon = icons.getOrElse(i) { VaultIcons.Info }, detail = text, tone = if (i == 0) Tone.INFO else Tone.NEUTRAL)
            }
        }
        Spacer(Modifier.height(20.dp))
        PrimaryAction(CameraWhileLocked.TURN_ON, onTurnOn)
        QuietAction(CameraWhileLocked.NOT_NOW, onNotNow, Modifier.fillMaxWidth())
    }
}
