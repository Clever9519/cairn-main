package com.cairnlabs.core.show

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.cairnlabs.core.AppHost
import com.cairnlabs.core.backup.auto.AutoBackupModel
import com.cairnlabs.core.backup.auto.AutoBackupPlatform
import com.cairnlabs.core.backup.auto.AutoBackupState
import com.cairnlabs.core.backup.auto.AutoBackupStateStore
import com.cairnlabs.core.backup.auto.BackupInterval
import com.cairnlabs.core.backup.auto.DestinationKind
import com.cairnlabs.core.backup.auto.DriveDestinationState
import com.cairnlabs.core.backup.auto.DriveSyncView
import com.cairnlabs.core.backup.auto.FolderDestinationState
import com.cairnlabs.core.backup.auto.NoStore
import com.cairnlabs.core.backup.auto.PhoneConditions
import com.cairnlabs.core.backup.auto.RemovedPhones
import com.cairnlabs.core.backup.auto.PickedFolder
import com.cairnlabs.core.backup.auto.RunProgress
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.driveQualitySource
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.attachToSet
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.sync.DeviceView
import com.cairnlabs.core.ui.AutoBackupScreen
import com.cairnlabs.core.ui.BackupChanges
import com.cairnlabs.core.ui.BackupPageMore
import com.cairnlabs.core.ui.RecoveryWordsText
import com.cairnlabs.core.ui.ember.EmberRoot
import com.cairnlabs.core.ui.ember.rememberAppearance
import com.cairnlabs.core.ui.theme.VaultTheme
import java.io.File

/**
 * `backup=true`: the Backup page alone, in states a throwaway vault cannot reach (Google Drive, a run, a problem). The
 * state is written into a folder of its own under the cache, and the platform does nothing: no job, no picker, no
 * network and no Google. Page down goes to the next state.
 */
object ShowBackup {
    var at by mutableIntStateOf(0)

    private class Shown(
        val state: AutoBackupState,
        val words: Boolean = true,
        val copying: Pair<Int, Int>? = null,
        val sync: DriveSyncView? = null,
        val changes: BackupChanges = BackupChanges(syncs = true),
        val limited: Boolean = false,
        val asks: Boolean = false,
        /** P36.18: the vault joins a made-up set at Saver, so its photos wait for their copies. */
        val waits: Boolean = false,
        val phoneFull: Boolean = false,
        /** P36.19: what a waiting upload looks at. */
        val phone: PhoneConditions = PhoneConditions(connected = true, unmetered = true, batteryLow = false),
        /** P36.19: files of this many items are deleted from the phone. */
        val lost: Int = 0,
    )

    private val now = System.currentTimeMillis()
    private val day = 86_400_000L
    private const val WHO = "sample@example.com"
    private val drive = DriveDestinationState(WHO, itemsThere = 214, lastSuccessAt = now - day, lastAttemptAt = now - day)
    private val folder = FolderDestinationState("content://none", "Backups", 1, 214, now - 2 * day, now - 2 * day)
    private fun on(d: DriveDestinationState? = drive, f: FolderDestinationState? = null) = AutoBackupState(BackupInterval.AFTER_CHANGES, f, d)
    private fun phone(n: Int, name: String, here: Boolean) =
        DeviceView(ObjectId.of(ByteArray(16) { n.toByte() }), SyncDevice(name, SyncDevice.ANDROID, now - 90 * day, now - n * day), false, 0, here)
    private val phones = listOf(phone(1, "My phone", true), phone(3, "Old phone", false))
    private val sees = DriveSyncView(phones, 0, oldAppSeen = false, revoked = false)

    /** Step 4: a phone that was removed backs up on this account. */
    private val asksAbout = RemovedPhones(mapOf(ObjectId.of(ByteArray(16) { 9 }).toHex() to 1L), WHO)

    /** P36.19: 20 items on Drive, the rest to go. */
    private val part = drive.copy(itemsThere = 20, qualityAsked = true)

    private val all = listOf(
        Shown(on(), sync = sees),                                                                              // 0 safe
        Shown(AutoBackupState(), words = false),                                                               // 1 no words
        Shown(AutoBackupState()),                                                                              // 2 off
        Shown(on(drive.copy(lastSuccessAt = 0, lastAttemptAt = 0)), asks = true),                              // 3 never
        Shown(on(), copying = 74 to 214, sync = sees),                                                         // 4 running
        Shown(on(drive.copy(lastProblem = Problem.SIGNED_OUT, problemSince = now - day), folder), sync = sees), // 5 sign in
        Shown(on(), sync = sees, changes = BackupChanges(at = now, syncs = true), limited = true),             // 6 behind
        Shown(on(), sync = DriveSyncView(phones, 24, oldAppSeen = true, revoked = false)),                     // 7 notices
        Shown(on(null, folder.copy(lastProblem = Problem.UNREACHABLE, problemSince = now - day))),             // 8 folder gone
        Shown(on(drive.copy(deleting = true))),                                                                // 9 deleting
        Shown(on(drive.copy(lastSuccessAt = 0, lastAttemptAt = 0)), sync = sees),                              // 10 first one, see [finish]
        Shown(on(part), sync = sees),                                                                           // part, no reason
        Shown(on(part), sync = sees, phone = PhoneConditions(connected = true, unmetered = true, batteryLow = true)),
        Shown(on(part), sync = sees, phone = PhoneConditions(connected = false, unmetered = false, batteryLow = false)),
        Shown(on(part), sync = sees, phone = PhoneConditions(connected = true, unmetered = false, batteryLow = false)),
        Shown(on(part.copy(lastProblem = Problem.SIGNED_OUT, problemSince = now - day)), sync = sees),
        Shown(on(part), sync = sees, lost = 1),
        Shown(on(part), sync = sees, lost = 4),
        Shown(on(drive.copy(qualityAsked = true)), sync = sees, waits = true),                                  // photos wait
        Shown(on(drive.copy(qualityAsked = true)), sync = sees, waits = true, phoneFull = true),                // phone full
        Shown(on().copy(removed = asksAbout)),                                                                 // paused for an answer
        Shown(on(drive, folder).copy(removed = asksAbout), sync = DriveSyncView(phones, 1, oldAppSeen = false, revoked = false)), // paused, a folder too, a delete that waits
    )

    private lateinit var store: AutoBackupStateStore

    /** The first backup finishes while the page is open. */
    fun finish() {
        store.update { s -> s.copy(drive = s.drive?.copy(itemsThere = 214, lastSuccessAt = System.currentTimeMillis(), lastAttemptAt = System.currentTimeMillis())) }
    }

    @Composable
    fun Page(host: AppHost, vault: UnlockedVaultV2, context: Context) {
        val appearance = rememberAppearance(host)
        EmberRoot(appearance) {
            VaultTheme(dark = appearance?.dark(false) == true, font = host.brandFont) {
                Surface(Modifier.fillMaxSize()) {
                    key(at) {
                        val shown = all[at % all.size]
                        val model = remember { model(vault, context, shown) }
                        AutoBackupScreen(
                            model, System::currentTimeMillis, onBack = {}, wordsSaved = shown.words, onDriveBackups = {},
                            driveQuality = model.driveQuality.takeIf { model.state.drive?.deleting == false }, onDriveQuality = model::changeQuality,
                            qualitySource = remember { driveQualitySource(host, vault) }, syncView = shown.sync,
                            more = BackupPageMore(RecoveryWordsText.rowDetail(true, shown.words), 30, {}, changes = { shown.changes }),
                        )
                    }
                }
            }
        }
    }

    private fun model(vault: UnlockedVaultV2, context: Context, shown: Shown): AutoBackupModel {
        val dir = File(context.cacheDir, "show-backup").apply { deleteRecursively(); mkdirs() }
        val fs = JavaVaultFileSystem(dir, OsDirectorySync)
        val sets = BackupSets(BackupSetStore(fs), System::currentTimeMillis)
        store = AutoBackupStateStore(fs)
        if (shown.state.anyOn) {
            sets.startSet(vault)
            store.write(shown.state)
        }
        if (shown.waits) {
            if (vault.manifest.sync == null) vault.attachToSet(NoStore, ObjectId.of(ByteArray(16) { 7 }), System::currentTimeMillis, PhotoQuality.SAVER)
            vault.driveCopyNoSpace = shown.phoneFull
        }
        // One more file each time: they stay gone for the states after it.
        if (shown.lost > 0) {
            val gone = vault.items.count { !vault.fsForSync.exists(vault.paths.blob(it.id)) }
            vault.items.filter { vault.fsForSync.exists(vault.paths.blob(it.id)) }.take(shown.lost - gone).forEach { vault.fsForSync.delete(vault.paths.blob(it.id)) }
        }
        vault.driveFiles = null
        for (kind in DestinationKind.entries) RunProgress.clear(kind)
        shown.copying?.let { RunProgress.set(DestinationKind.DRIVE, it.first, it.second) }
        val nothing = object : AutoBackupPlatform {
            override fun pickFolder(onResult: (PickedFolder?) -> Unit) = onResult(null)
            override fun probe(folder: PickedFolder) = false
            override fun release(treeUri: String) {}
            override fun authorizeDrive(account: String?, onFailed: () -> Unit, onResult: (String?) -> Unit) = onResult(null)
            override fun revokeDrive(account: String) {}
            override fun schedule(state: AutoBackupState) {}
            override fun runNow(kind: DestinationKind) {}
            override fun cancel(kind: DestinationKind) {}
            override fun cancelAll() {}
            override fun askNotifications() {}
            override fun notificationsNeeded() = shown.asks
            override fun batteryLimited() = shown.limited
            override fun now() = System.currentTimeMillis()
            override fun conditions() = shown.phone
        }
        return AutoBackupModel(vault, sets, store, nothing, worker = { it() }, main = { it() })
    }
}
