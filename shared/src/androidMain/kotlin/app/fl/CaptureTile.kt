package app.fl

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.cairnlabs.core.protection.AndroidCameraWhileLocked
import com.cairnlabs.core.protection.CameraWhileLocked

/**
 * The "Capture" Quick Settings tile (P17.2, plan E1): opens the locked camera (`app.fl.Capture`) without
 * unlocking the vault, also from the phone's lock screen (the camera shows over it).
 *
 * **Disabled in the manifest**: the tile cannot even be added until the owner turns on "Camera while locked",
 * which enables this service; turning it off disables it again, and the phone takes the tile away. Its component
 * state is the switch itself ([AndroidCameraWhileLocked]). The label is neutral, whatever the disguise (P15.4).
 * The class name is neutral too, in the app's own package.
 */
class CaptureTile : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        tile.label = CameraWhileLocked.LABEL
        // Not a toggle: a button, like the phone's own camera tile.
        tile.state = Tile.STATE_INACTIVE
        runCatching { tile.updateTile() }
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent()
            .setClassName(packageName, AndroidCameraWhileLocked.LOCKED_CAMERA)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            val pending = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            runCatching { startActivityAndCollapse(pending) }
        } else {
            // The Intent form is the only one before API 34, and is refused from 34 on.
            @Suppress("DEPRECATION")
            runCatching { startActivityAndCollapse(intent) }
        }
    }
}
