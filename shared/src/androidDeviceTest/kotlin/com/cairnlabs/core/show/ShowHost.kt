package com.cairnlabs.core.show

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.cairnlabs.core.AndroidAppHost
import com.cairnlabs.core.AppHost
import com.cairnlabs.core.camera.CameraModel
import com.cairnlabs.core.camera.ScanTarget
import com.cairnlabs.core.crypto.Argon2idCalibrator
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.LibsodiumArgon2idProbe
import com.cairnlabs.core.engine.FakeHardwareSecret
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.format.AndroidLockoutClock
import com.cairnlabs.core.format.LockoutClock
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.protection.DecoySetupFlow
import com.cairnlabs.core.protection.DuressSetupFlow
import com.cairnlabs.core.setup.SetupFlow
import com.cairnlabs.core.setup.SetupPlatform
import com.cairnlabs.core.unlock.UnlockFlow
import com.cairnlabs.core.unlock.UnlockKindStore
import com.cairnlabs.core.unlock.UnlockPlatform
import com.cairnlabs.core.viewer.VideoModel
import java.io.File
import java.util.concurrent.Executor

/**
 * The real [AndroidAppHost], with only what needs a phone screen lock replaced: the Keystore key is the tests'
 * software one in first-run setup, unlock, and decoy and duress setup (there without the auto-wipe). The fonts come
 * from the app's assets, packed as test resources.
 *
 * Not replaced, so they fail on the real Keystore if used (decoy setup did, before P36.14: "The decoy was not set up"):
 * change PIN, recovery words, repair, restore, fingerprint.
 */
class ShowHost(
    private val context: Context,
    private val real: AndroidAppHost,
    private val files: VaultFileSystem,
    private val vaultIo: Executor,
) : AppHost by real {

    private val main = Handler(Looper.getMainLooper())
    private val hardware = FakeHardwareSecret()

    /** The unlock screen now up, for `pro=` ([ScreenShowDeviceTest] answers it). */
    var unlock: UnlockFlow? = null
        private set

    override val brandFont: FontFamily? by lazy {
        val fonts = listOf(
            "Regular" to FontWeight.Normal, "Medium" to FontWeight.Medium, "SemiBold" to FontWeight.SemiBold,
            "Bold" to FontWeight.Bold, "ExtraBold" to FontWeight.ExtraBold, "Black" to FontWeight.Black,
        ).mapNotNull { (name, weight) ->
            val stream = ShowHost::class.java.classLoader?.getResourceAsStream("Inter-$name.ttf") ?: return@mapNotNull null
            val file = File(context.cacheDir, "Inter-$name.ttf")
            stream.use { from -> file.outputStream().use { from.copyTo(it) } }
            Font(file, weight)
        }
        if (fonts.isEmpty()) null else FontFamily(fonts)
    }

    override fun newSetupFlow(onCreated: (UnlockedVaultV2) -> Unit, onAlreadyExists: () -> Unit): SetupFlow =
        SetupFlow(
            store = VaultStoreV2(files),
            kindStore = UnlockKindStore(files),
            platform = object : SetupPlatform {
                override fun isScreenLockSet() = true
                override fun openScreenLockSettings() {}
                override fun isScreenReaderOn() = false
                override fun hardwareSecret(): HardwareSecret = hardware
            },
            worker = { task -> vaultIo.execute(task) },
            main = { task -> main.post(task) },
            calibrate = { Argon2idCalibrator.calibrate(LibsodiumArgon2idProbe()) },
            onCreated = onCreated,
            onAlreadyExists = onAlreadyExists,
            startTrial = real.pro::startTrial,
            starterFoldersAt = real::nowMillis,
            shortcutControl = real.cameraWhileLocked,
        )

    override fun newUnlockFlow(
        onUnlocked: (UnlockedVaultV2, Boolean) -> Unit,
        onErased: () -> Unit,
        onUpgrade: (com.cairnlabs.core.engine.UnlockedVault, com.cairnlabs.core.crypto.SecretBytes) -> Unit,
    ): UnlockFlow =
        UnlockFlow(
            store = VaultStoreV2(files),
            kindStore = UnlockKindStore(files),
            platform = platform,
            worker = { task -> vaultIo.execute(task) },
            main = { task -> main.post(task) },
            onUnlocked = onUnlocked,
            settings = real::settings,
            onVaultOpened = real.pro::vaultOpened,
        ).also { unlock = it }

    private val platform = object : UnlockPlatform {
        override val lockoutClock: LockoutClock = AndroidLockoutClock(context.contentResolver)
        override fun existingDeviceKey(): HardwareSecret = hardware
        override fun deviceKeyForReset(): HardwareSecret = hardware
        override fun afterPatternUnlock(vault: UnlockedVaultV2, fingerprintFailed: Boolean) = false
        override fun deleteBiometricKey() {}
        override fun isScreenReaderOn() = false
        override fun nowMillis() = System.currentTimeMillis()
    }

    override fun newDecoySetup(vault: UnlockedVaultV2) = DecoySetupFlow(
        vault, VaultStoreV2(files), UnlockKindStore(files), platform,
        worker = { task -> vaultIo.execute(task) },
        main = { task -> main.post(task) },
        onDamaged = {},
        starterFoldersAt = real::nowMillis,
    )

    override fun newDuressSetup(vault: UnlockedVaultV2) = DuressSetupFlow(
        vault, VaultStoreV2(files), UnlockKindStore(files), platform,
        worker = { task -> vaultIo.execute(task) },
        main = { task -> main.post(task) },
        onDamaged = {},
    )

    /** An old emulator's camera gives Doc scan a JPEG with no header, so a made-up page is taken in its place. */
    override fun newCamera(vault: UnlockedVaultV2, onSaved: () -> Unit, scan: ScanTarget?): CameraModel =
        real.newCamera(
            vault,
            onSaved,
            scan?.let { to ->
                object : ScanTarget by to {
                    override fun addJpeg(jpeg: ByteArray, done: (Boolean) -> Unit) = to.addJpeg(ShowScan.page("Camera page", true)) { added ->
                        android.util.Log.i("VaultShow", "camera page added=$added")
                        done(added)
                    }
                }
            },
        )

    @Composable
    override fun VideoSurface(model: VideoModel, modifier: Modifier) = real.VideoSurface(model, modifier)

    @Composable
    override fun CameraPreview(model: CameraModel, modifier: Modifier) = real.CameraPreview(model, modifier)
}
