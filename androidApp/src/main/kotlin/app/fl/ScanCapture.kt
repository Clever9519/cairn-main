package app.fl

import android.content.Intent
import com.cairnlabs.core.camera.CameraModel

/**
 * The locked camera ([Capture]) opened already in Scan mode (P23.3). **No longer offered (P23.9):** the one Camera
 * shortcut reaches Scan inside [Capture]. A Scan icon already on a home screen cannot be removed by the app, so it
 * keeps working through this class.
 *
 * **Gate:** the switch off opens the unlock screen, and the vault's own scanner after the unlock. Pro ended asks for
 * Pro, as the Camera shortcut does (P24.5).
 */
class ScanCapture : Capture() {

    override fun refused() {
        // Plan §3: the unlock screen, then the vault's own scanner.
        startActivity(
            Intent(this, Main::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(Main.EXTRA_SCAN_AFTER_UNLOCK, true),
        )
    }

    override fun opened(model: CameraModel?) {
        model?.selectScan()
    }
}
