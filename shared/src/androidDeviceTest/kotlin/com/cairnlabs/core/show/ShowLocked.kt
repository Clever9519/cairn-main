package com.cairnlabs.core.show

import android.content.Context
import android.util.Log
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.cairnlabs.core.AppHost
import com.cairnlabs.core.audio.AudioRecorderModel
import com.cairnlabs.core.backup.PickedSet
import com.cairnlabs.core.backup.RestoreError
import com.cairnlabs.core.backup.RestoreFlow
import com.cairnlabs.core.backup.RestoreStep
import com.cairnlabs.core.backup.drive.DriveSetSummary
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.engine.FakeHardwareSecret
import com.cairnlabs.core.engine.upgrade.UpgradeV1
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.AndroidLockoutClock
import com.cairnlabs.core.format.LockoutClock
import com.cairnlabs.core.imports.IncomingShare
import com.cairnlabs.core.imports.LockedShareModel
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import com.cairnlabs.core.protection.Disguise
import com.cairnlabs.core.setup.SetupPlatform
import com.cairnlabs.core.ui.AppLook
import com.cairnlabs.core.ui.LockedCameraScreen
import com.cairnlabs.core.ui.LockedCameraStart
import com.cairnlabs.core.ui.LockedRecorderScreen
import com.cairnlabs.core.ui.LockedShareScreen
import com.cairnlabs.core.ui.LockedViewerState
import com.cairnlabs.core.ui.NoBackgroundSignal
import com.cairnlabs.core.ui.RepairScreen
import com.cairnlabs.core.ui.RestoreScreen
import com.cairnlabs.core.ui.RestoredScreen
import com.cairnlabs.core.ui.RestoredSummary
import com.cairnlabs.core.ui.UnlockScreen
import com.cairnlabs.core.ui.UpgradeScreen
import com.cairnlabs.core.ui.ember.EmberRoot
import com.cairnlabs.core.ui.ember.rememberAppearance
import com.cairnlabs.core.ui.theme.VaultTheme
import com.cairnlabs.core.unlock.RepairError
import com.cairnlabs.core.unlock.RepairFlow
import com.cairnlabs.core.unlock.RepairReason
import com.cairnlabs.core.unlock.RepairStep
import com.cairnlabs.core.unlock.UnlockFlow
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import com.cairnlabs.core.unlock.UnlockPlatform
import com.cairnlabs.core.unlock.UnlockStep
import com.cairnlabs.core.upgrade.UpgradeFlow
import com.cairnlabs.core.upgrade.UpgradeStep
import java.io.File

/**
 * `locked=true`: every page seen without an open vault, in states a throwaway vault cannot reach (a wait, damage, a
 * restore). There is no vault behind them: the flows get an empty folder and a worker that does nothing, and what they
 * show is put in by hand. The 12 new words of an upgrade read "word 1" to "word 12". Page down goes to the next one,
 * Page up back; the log names each (`VaultShow`).
 */
object ShowLocked {
    var on by mutableStateOf(false)
    var at by mutableIntStateOf(0)

    private class Shown(val name: String, val page: @Composable (Tools) -> Unit)

    private class Tools(val context: Context) {
        val files = JavaVaultFileSystem(File(context.cacheDir, "show-locked").apply { deleteRecursively(); mkdirs() }, OsDirectorySync)
        val store = VaultStoreV2(files)
        val kinds = UnlockKindStore(files)
        val still: (() -> Unit) -> Unit = {}
        val hardware = FakeHardwareSecret()
        val unlockPlatform = object : UnlockPlatform {
            override val lockoutClock: LockoutClock = AndroidLockoutClock(context.contentResolver)
            override fun existingDeviceKey(): HardwareSecret = hardware
            override fun deviceKeyForReset(): HardwareSecret = hardware
            override fun afterPatternUnlock(vault: UnlockedVaultV2, fingerprintFailed: Boolean) = false
            override fun deleteBiometricKey() {}
            override fun isScreenReaderOn() = false
            override fun nowMillis() = System.currentTimeMillis()
        }
        val setupPlatform = object : SetupPlatform {
            override fun isScreenLockSet() = true
            override fun openScreenLockSettings() {}
            override fun isScreenReaderOn() = false
            override fun hardwareSecret(): HardwareSecret = hardware
        }
    }

    /** Puts [value] into the flow's own state [name], which only the flow can set. */
    private fun Any.put(name: String, value: Any?) {
        val field = javaClass.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(this) as MutableState<Any?>).value = value
    }

    private val notes = AppLook(Disguise.NOTES, "Notes")
    private val page = Modifier.safeDrawingPadding()

    private fun unlock(name: String, look: AppLook = AppLook.Own, note: String? = null, state: UnlockFlow.() -> Unit = {}) = Shown("unlock-$name") { t ->
        val flow = remember { UnlockFlow(t.store, t.kinds, t.unlockPlatform, t.still, t.still, { _, _ -> }).apply { put("kind", UnlockKind.PIN); state() } }
        UnlockScreen(flow, NoBackgroundSignal, {}, page, note = note, look = look, onLightGround = { light = it })
    }

    private fun UnlockFlow.wait(ms: Long, failed: Long) {
        put("failedAttempts", failed)
        put("lockoutEndsAt", android.os.SystemClock.elapsedRealtime() + ms)
    }

    private fun repair(name: String, reason: RepairReason, state: RepairFlow.() -> Unit = {}) = Shown("repair-$name") { t ->
        val flow = remember { RepairFlow(t.store, t.kinds, t.unlockPlatform, t.still, t.still, { error("not here") }, reason, {}).apply(state) }
        RepairScreen(flow, NoBackgroundSignal, {}, page)
    }

    private val day = 86_400_000L
    private val sets = List(3) { n ->
        DriveSetSummary("set$n", "none", System.currentTimeMillis() - (n * n * 9) * day, 2_576_980_377L / (n + 1))
    }

    private fun restore(name: String, step: RestoreStep, state: RestoreFlow.() -> Unit = {}) = Shown("restore-$name") { t ->
        val flow = remember {
            RestoreFlow(
                t.store, t.kinds, t.setupPlatform, t.files, pickFile = {}, pickFolder = { _: (PickedSet?) -> Unit -> }, worker = t.still, main = t.still,
                calibrate = { error("not here") }, onRestored = {}, onAlreadyExists = {}, connectDrive = {}, canRestoreFromDrive = true,
            ).apply { put("step", step); state() }
        }
        RestoreScreen(flow, NoBackgroundSignal, {}, page, now = System::currentTimeMillis)
    }

    private fun upgrade(name: String, step: UpgradeStep, state: UpgradeFlow.() -> Unit = {}) = Shown("upgrade-$name") { t ->
        val flow = remember {
            UpgradeFlow(UpgradeV1(t.files), null, null, { t.hardware }, t.still, t.still, {}, {}, fingerprintWasOn = true).apply { put("step", step); state() }
        }
        UpgradeScreen(flow, NoBackgroundSignal, {}, onTurnOnFingerprint = {}, modifier = page)
    }

    private fun share(name: String, count: Int = 3, canSave: Boolean = true, state: LockedShareModel.() -> Unit = {}) = Shown("share-$name") { t ->
        val incoming = remember { IncomingShare().apply { arrived(List(count) { it }) } }
        val model = remember { LockedShareModel(incoming, { error("not here") }, t.still, t.still, {}).apply { arrived(inboxReady = true, canSave = canSave); state() } }
        LockedShareScreen(model, incoming, page)
    }

    private fun recorder(name: String, start: LockedCameraStart, saved: Boolean = false) = Shown("recorder-$name") { _ ->
        val model = remember { AudioRecorderModel({ error("not here") }, { error("not here") }, { null }, {}, { 0L }) }
        LockedRecorderScreen(start, model, {}, {})
        if (saved) LaunchedEffect(Unit) { model.put("savedCount", 1) }
    }

    private fun camera(name: String, start: LockedCameraStart) = Shown("camera-$name") { _ ->
        // Always dark there, as in Capture.kt.
        VaultTheme(dark = true) { LockedCameraScreen(start, null, remember { com.cairnlabs.core.camera.LockedSession() }, remember { LockedViewerState() }, { _, _ -> }, { _, _, _ -> null }, {}) }
    }

    private val all = listOf(
        unlock("pin"),
        unlock("pin-all", note = IncomingShare.unlockNote(3)) { put("fingerprintOffered", true) },
        unlock("wrong") { put("fingerprintOffered", true); put("wrong", true); put("failedAttempts", 1L) },
        unlock("checking") { put("fingerprintOffered", true); put("step", UnlockStep.CHECKING) },
        unlock("busy") { put("tryAgain", true) },
        unlock("wait") { put("fingerprintOffered", true); wait(200_000, 7) },
        unlock("wait-wipe") { put("wipeArmed", true); put("counterWasDamaged", true); wait(3_500_000, 19) },
        unlock("finger-gone") { put("fingerprintNotice", "Fingerprint unlock was turned off because the phone's fingerprints or screen lock changed.") },
        unlock("pattern") { put("kind", UnlockKind.PATTERN) },
        unlock("pattern-wrong") { put("kind", UnlockKind.PATTERN); put("fingerprintOffered", true); put("wrong", true); put("failedAttempts", 2L) },
        unlock("disguised", look = notes) { put("fingerprintOffered", true) },
        unlock("disguised-pattern", look = notes) { put("kind", UnlockKind.PATTERN) },
        unlock("key-gone") { put("step", UnlockStep.KEY_GONE) },
        unlock("damaged") { put("step", UnlockStep.DAMAGED) },
        unlock("rollback") { put("step", UnlockStep.ROLLBACK) },
        repair("words", RepairReason.FORGOT),
        repair("words-wrong", RepairReason.DAMAGED) { put("error", RepairError.WRONG_PHRASE) },
        repair("new-pin", RepairReason.FORGOT) { choice.kind = UnlockKind.PIN; put("step", RepairStep.ENTER) },
        repair("again", RepairReason.FORGOT) { choice.kind = UnlockKind.PIN; put("step", RepairStep.CONFIRM) },
        repair("new-pattern", RepairReason.FORGOT) { choice.kind = UnlockKind.PATTERN; put("step", RepairStep.ENTER) },
        repair("working", RepairReason.FORGOT) { put("step", RepairStep.REPAIRING) },
        repair("consent", RepairReason.DAMAGED) { put("unreadableCount", 4); put("step", RepairStep.CONSENT) },
        repair("failed", RepairReason.DAMAGED) { put("error", RepairError.FAILED); put("step", RepairStep.FAILED) },
        restore("start", RestoreStep.START),
        restore("start-error", RestoreStep.START) { put("error", RestoreError.CANNOT_READ) },
        restore("screen-lock", RestoreStep.NEEDS_SCREEN_LOCK),
        restore("opening", RestoreStep.OPENING) { put("fromDrive", true) },
        restore("sets", RestoreStep.CHOOSE_SET) { put("driveSets", sets) },
        restore("offer-copy", RestoreStep.OFFER_COPY),
        restore("copying", RestoreStep.COPYING) { put("copyProgress", 0.4f) },
        restore("other-phones", RestoreStep.OTHER_PHONES),
        restore("words", RestoreStep.PHRASE) { put("chosenSet", sets[0]) },
        restore("words-invalid", RestoreStep.PHRASE) { put("error", RestoreError.INVALID_PHRASE) },
        restore("new-pin", RestoreStep.ENTER) { choice.kind = UnlockKind.PIN },
        restore("running", RestoreStep.RESTORING) { choice.kind = UnlockKind.PIN; put("totalItems", 412); put("restoredItems", 158) },
        restore("consent", RestoreStep.CONSENT) { put("fileVerified", false); put("unreadableItems", 3); put("missingThumbnails", 2) },
        restore("failed", RestoreStep.FAILED) { put("error", RestoreError.NO_SPACE); put("neededBytes", 2_576_980_377L); put("availableBytes", 700_000_000L) },
        Shown("restored") { RestoredScreen(RestoredSummary(312, 40, 18, 42, 2, System.currentTimeMillis() - 3 * day), {}, page, {}, {}, UnlockKind.PIN) },
        upgrade("intro", UpgradeStep.INTRO),
        upgrade("words", UpgradeStep.PHRASE),
        upgrade("new-words", UpgradeStep.NEW_PHRASE) { put("newWords", List(12) { "word ${it + 1}" }) },
        upgrade("type-back", UpgradeStep.CONFIRM_NEW_PHRASE),
        upgrade("checking", UpgradeStep.CHECKING),
        upgrade("unreadable", UpgradeStep.UNREADABLE) { put("unreadable", listOf(ObjectId.of(ByteArray(16)))) },
        upgrade("no-space", UpgradeStep.NO_SPACE) { put("neededBytes", 900_000_000L); put("availableBytes", 200_000_000L) },
        upgrade("running", UpgradeStep.RUNNING) { put("progress", 0.63f) },
        upgrade("done", UpgradeStep.DONE),
        upgrade("failed", UpgradeStep.FAILED),
        share("ask"),
        share("ask-covered", count = 620) { put("obscuredTap", true) },
        share("no-pro", canSave = false),
        share("saving") { put("running", true); put("total", 12); put("processed", 5) },
        share("saved") { put("finished", true); put("saved", 3) },
        share("trouble") { put("finished", true); put("saved", 9); put("failed", 2); put("locationNotRemoved", 1) },
        recorder("no-vault", LockedCameraStart.NO_VAULT),
        recorder("pro", LockedCameraStart.NEEDS_PRO),
        recorder("saved", LockedCameraStart.READY, saved = true),
        camera("no-vault", LockedCameraStart.NO_VAULT),
        camera("pro", LockedCameraStart.NEEDS_PRO),
    )

    fun move(by: Int) {
        at = (at + by).mod(all.size)
    }

    /** The lock screen's door is behind the phone's icons, as [com.cairnlabs.core.VaultApp] is told. */
    private var light by mutableStateOf(false)

    @Composable
    fun Page(host: AppHost, context: Context) {
        val appearance = rememberAppearance(host)
        val dark = appearance?.dark(false) == true
        val lightBars = light || !dark
        SideEffect { host.setLightSystemBars(lightBars) }
        EmberRoot(appearance) {
            VaultTheme(dark = dark, font = host.brandFont) {
                Surface(Modifier.fillMaxSize()) {
                    key(at) {
                        val shown = all[at]
                        LaunchedEffect(Unit) { Log.i("VaultShow", "PAGE $at ${shown.name}") }
                        shown.page(remember { Tools(context) })
                    }
                }
            }
        }
    }
}
