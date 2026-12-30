package app.fl

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.cairnlabs.core.audio.AndroidAudioCapture
import com.cairnlabs.core.audio.AndroidWaveform
import com.cairnlabs.core.audio.AudioRecorderModel
import com.cairnlabs.core.audio.RecordingDraft
import com.cairnlabs.core.camera.CameraPermission
import androidx.compose.runtime.mutableStateOf
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.ui.LockedCameraStart
import com.cairnlabs.core.ui.LockedRecorderScreen
import com.cairnlabs.core.ui.lockedStart
import com.cairnlabs.core.ui.LockedRecorderTheme
import com.cairnlabs.core.ui.ember.EmberRoot
import com.cairnlabs.core.ui.ember.rememberAppearance
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException

/**
 * The locked recorder (P23.4, "Capture while locked"): opened by the Record shortcut, with the vault locked. It is the
 * vault's recorder screen, recording **straight into the locked inbox**: every AAC frame is encrypted as it is recorded
 * into an [InboxDraftV2] (a fresh content key, the chunks in `vault/tmp/`, the key region sealed to `inbox.pub` last),
 * then the waveform thumbnail and the recording are renamed into `inbox/` (VAULT_FORMAT §14.2). **No plaintext file
 * exists at any time**, as with the vault's recorder (P18.1). It folds into the vault at the next unlock. Nothing in
 * the vault can be seen from here. What every locked window shares is [LockedWindow]'s.
 *
 * - **Leaving ends it and seals what was recorded:** Back, Close, Home, recents, another app or the screen turning
 *   off stop the recording, and the capture thread seals it once the encoder is drained (recording after leaving is
 *   P18.2, a future update). Discard (asked first) keeps nothing. A process killed mid-recording leaves only an
 *   encrypted `tmp/` file whose key region was never written, destroyed by the next launch sweep.
 * - Name, note and favourite are not offered: they live in the index, which is not open. In their place a line says
 *   it is locked and where its recordings go (P32.4). Otherwise it looks as the vault's recorder: the phone's light or
 *   dark theme and the bundled font (P32.4); the locked camera stays dark.
 * - The draft is opened only after the launch sweep has run (so it cannot destroy the file being written), and sealed
 *   on the app's vault-io thread, never beside an unlock's fold-in; the frames are encrypted on the capture thread.
 *   The main thread never waits for vault-io.
 * - **Gate:** the switch off opens the unlock screen, and the vault's own recorder after the unlock. Pro ended asks
 *   for Pro and records nothing (P24.5, [LockedCameraStart.NEEDS_PRO]).
 */
class RecordCapture : LockedWindow() {

    private var recorder: AudioRecorderModel? = null

    private var pendingPermission: ((Boolean) -> Unit)? = null
    private val permissionPrompt = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val callback = pendingPermission
        pendingPermission = null
        callback?.invoke(granted)
    }

    override fun refused() {
        // Plan §4, as §3: the unlock screen, then the vault's own recorder.
        startActivity(
            Intent(this, Main::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(Main.EXTRA_RECORD_AFTER_UNLOCK, true),
        )
    }

    override fun open() {
        val inbox = InboxWriterV2(app.files)
        val start = lockedStart(vaultExists = inbox.vaultExists(), proEnded = proEnded, available = inbox.available())
        val model = if (start == LockedCameraStart.READY) {
            AudioRecorderModel(
                // The application's context: the capture thread may still drain the encoder after this window has gone.
                newCapture = { AndroidAudioCapture(applicationContext) },
                // Opened here, on the main thread (two small reads and a file created): the screen shows only once the
                // launch sweep has run ([swept]), so it cannot destroy this file mid-recording.
                beginDraft = { RecordingDraft.inInbox(inbox.begin(), serially = { seal -> onVaultIo(seal) }) },
                makeThumbnail = AndroidWaveform::render,
                main = { task -> main.post(task) },
                clock = System::currentTimeMillis,
                keepScreenOn = { on ->
                    if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                },
                microphone = Microphone(),
                freeSpace = { app.files.usableSpace() },
            )
        } else {
            null
        }
        recorder = model
        // A cold start from the shortcut: the recorder (which starts recording as it shows) waits for the launch sweep.
        // Never by blocking this thread: vault-io may also be writing the backup bundle of the vault just locked.
        val swept = mutableStateOf(app.launchSwept)
        if (!swept.value) app.vaultIo.execute { main.post { swept.value = true } }
        setContent {
            // Ember (Android): the flag, Reduce motion and the Light / Dark / System choice, as the vault's recorder.
            EmberRoot(rememberAppearance(app.host)) {
            // P32.4: as the vault's recorder: the phone's light or dark theme, the bundled font, bar icons to match.
            LockedRecorderTheme(
                font = app.host.brandFont,
                lightBars = { light ->
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = light
                        isAppearanceLightNavigationBars = light
                    }
                },
            ) {
                LockedRecorderScreen(
                    start = start,
                    model = model,
                    onClose = ::endAndFinish,
                    onOpenSettings = { model?.microphone?.openSettings() },
                    ready = swept.value,
                    onOpenApp = ::openAppForPro,
                )
            }
            }
        }
    }

    /** Runs [block] on vault-io and waits for it, rethrowing what it threw. Capture thread only (never vault-io itself). */
    private fun onVaultIo(block: () -> Unit) {
        try {
            app.vaultIo.submit(Callable { block() }).get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    /**
     * Leaving: a recording in progress is stopped and sealed (the capture thread finishes it after this window has
     * gone; the process lives on). One on the Saved page, or none, has nothing to do.
     */
    override fun endSession() {
        recorder?.finish { }
    }

    /** RECORD_AUDIO, asked here. Over the phone's lock screen the system prompt would wait behind it: the screen says to unlock first. */
    private inner class Microphone : CameraPermission {
        override fun granted(): Boolean =
            ContextCompat.checkSelfPermission(this@RecordCapture, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        override fun request(onResult: (Boolean) -> Unit) {
            if (phoneLocked() || pendingPermission != null) return onResult(false)
            pendingPermission = onResult
            runCatching { permissionPrompt.launch(android.Manifest.permission.RECORD_AUDIO) }.onFailure {
                pendingPermission = null
                onResult(false)
            }
        }

        override fun openSettings() {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { startActivity(intent) }
        }
    }

    private fun phoneLocked(): Boolean = getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
}
