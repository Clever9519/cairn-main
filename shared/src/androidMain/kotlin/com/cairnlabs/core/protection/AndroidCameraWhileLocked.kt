package com.cairnlabs.core.protection

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.app.StatusBarManager
import android.os.Build
import android.service.quicksettings.TileService

/**
 * "Capture while locked" on Android (P17.2, plan E1; one switch for camera, scan and record since P23.3 and P23.4): the Capture tile's service component (disabled in the
 * manifest) is the switch, and the dynamic shortcuts "Camera" and "Record" ([LockedShortcut.OFFERED]) on the app icon follow it ([CameraWhileLocked]).
 *
 * Each shortcut hangs from the launcher entry that is on now (the disguise, P15.4): the phone requires a
 * shortcut's activity to be an enabled launcher activity, and drops it when that entry is turned off, so
 * [CameraWhileLocked.repair] adds them again at the next start. Their labels are the same whatever the disguise.
 */
class AndroidCameraWhileLocked(context: Context) : CameraWhileLockedControl {

    private val appContext = context.applicationContext
    private val pm: PackageManager get() = appContext.packageManager

    private val tile = object : CameraWhileLocked.Tile {
        private val component get() = ComponentName(appContext.packageName, TILE_SERVICE)

        override fun isEnabled(): Boolean =
            when (pm.getComponentEnabledSetting(component)) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                // "Default" is what the manifest says: disabled.
                else -> false
            }

        override fun setEnabled(on: Boolean) {
            pm.setComponentEnabledSetting(
                component,
                if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
            if (on) bindTile()
        }
    }

    private val shortcuts: ShortcutManager? get() = appContext.getSystemService(ShortcutManager::class.java)

    /** The launcher entry that is on now (the disguise, P15.4); a shortcut must hang from an enabled one. */
    private fun launcher(): ComponentName {
        val now = runCatching { AndroidDisguise(appContext).current() }.getOrDefault(Disguise.atInstall)
        return ComponentName(appContext.packageName, now.aliasName)
    }

    /** The shortcut for [kind], hanging from the launcher entry that is on now. */
    private fun shortcutInfo(kind: LockedShortcut): ShortcutInfo =
        ShortcutInfo.Builder(appContext, kind.id)
            .setShortLabel(kind.label)
            .setLongLabel(kind.label)
            .setIcon(Icon.createWithResource(appContext, iconOf(kind)))
            .setActivity(launcher())
            .setIntent(Intent(Intent.ACTION_VIEW).setClassName(appContext.packageName, kind.activity))
            .setRank(kind.ordinal)
            .build()

    private fun iconOf(kind: LockedShortcut): Int = when (kind) {
        LockedShortcut.CAPTURE -> com.cairnlabs.core.shared.R.drawable.capture_shortcut
        LockedShortcut.SCAN -> com.cairnlabs.core.shared.R.drawable.scan_shortcut
        LockedShortcut.RECORD -> com.cairnlabs.core.shared.R.drawable.record_shortcut
    }

    /** Every shortcut there ever was: what "off" disables, and what counts as ours on the home screen. */
    private val ids: List<String> get() = LockedShortcut.entries.map { it.id }

    private val offeredIds: List<String> get() = LockedShortcut.OFFERED.map { it.id }

    /** P20.1: the launcher's own "Add to Home screen?" question, for one of the shortcuts (Camera or Record). */
    private val pin = object : CameraWhileLocked.Pin {
        override fun isSupported(): Boolean = shortcuts?.isRequestPinShortcutSupported == true

        override fun request(shortcut: LockedShortcut) {
            val manager = checkNotNull(shortcuts)
            check(manager.requestPinShortcut(shortcutInfo(shortcut), null)) { "refused" }
        }

        /** P23.5: what the phone lists as pinned now; one greyed out at "off" is not counted. */
        override fun pinned(): Set<String> =
            shortcuts?.pinnedShortcuts?.filter { it.isEnabled && it.id in ids }?.map { it.id }?.toSet().orEmpty()
    }

    /** [LockedShortcut.OFFERED], added and removed together: one switch for all locked capture (P23.3). */
    private val shortcut = object : CameraWhileLocked.Shortcut {
        private fun ours(): List<ShortcutInfo> = shortcuts?.dynamicShortcuts?.filter { it.id in ids }.orEmpty()

        /** Just the offered ones: one left from before P23.9 (Scan) makes this false, so [add] takes it off the menu. */
        override fun isAdded(): Boolean = ours().map { it.id }.toSet() == offeredIds.toSet()

        /** Any one of them there at all, so off removes a set that was only partly added. */
        override fun isAnyAdded(): Boolean = ours().isNotEmpty()

        override fun isCurrent(): Boolean = isAdded() && ours().all { it.activity == launcher() }

        override fun add() {
            val manager = shortcuts ?: return
            // Copies pinned to the home screen and disabled at "off" are enabled again first; an update of a disabled one throws.
            runCatching { manager.enableShortcuts(ids) }
            runCatching { manager.removeDynamicShortcuts(ids - offeredIds.toSet()) }
            manager.addDynamicShortcuts(LockedShortcut.OFFERED.map(::shortcutInfo))
            // A Scan icon pinned before P23.9 is not offered any more, but follows the launcher entry like the others.
            runCatching {
                val old = manager.pinnedShortcuts.map { it.id }.filter { it in ids && it !in offeredIds }
                val updates = LockedShortcut.entries.filter { it.id in old }.map(::shortcutInfo)
                if (updates.isNotEmpty()) manager.updateShortcuts(updates)
            }
        }

        override fun remove() {
            val manager = shortcuts ?: return
            runCatching { manager.removeDynamicShortcuts(ids) }
            // A copy pinned to the home screen stays, greyed out, and opens nothing.
            runCatching { manager.disableShortcuts(ids, "Turned off") }
        }
    }

    private val control = CameraWhileLocked(tile, shortcut, pin = pin)

    override fun isOn(): Boolean = control.isOn()

    override fun canPinToHome(): Boolean = control.canPinToHome()

    override fun pinToHome(shortcut: LockedShortcut): Boolean = control.pinToHome(shortcut)

    override fun pinSupported(): Boolean = control.pinSupported()

    override fun pinned(): Set<LockedShortcut> = control.pinned()

    /** P23.5: on without the "Add tile?" question [set] asks. */
    override fun turnOnForShortcuts(): Boolean = control.isOn() || control.set(true)

    override fun set(on: Boolean): Boolean {
        // P27.7 (S16): no "Add tile?" question by itself any more; the Camera page has a row that asks it.
        return control.set(on)
    }

    override fun canAddTile(): Boolean = Build.VERSION.SDK_INT >= 33 && isOn()

    override fun addTile() = askToAddTile()

    private val tileComponent get() = ComponentName(appContext.packageName, TILE_SERVICE)

    /**
     * Tells Quick Settings the tile is there now. A tile left in the panel from an earlier install (or from before it was
     * turned off) stays listed as "added" but hidden until Quick Settings binds it again (S25, P17.2 #2, 2026-11-22).
     */
    private fun bindTile() {
        runCatching { TileService.requestListeningState(appContext, tileComponent) }
    }

    /**
     * Android 13+: the phone's own "Add tile" question, so the owner need not find it in the edit list. If it is already in
     * the panel the phone answers that and shows nothing. Earlier versions: the owner adds it by hand, as the sheet says.
     */
    private fun askToAddTile() {
        if (Build.VERSION.SDK_INT < 33) return
        runCatching {
            val bar = appContext.getSystemService(StatusBarManager::class.java) ?: return
            bar.requestAddTileService(
                tileComponent,
                CameraWhileLocked.LABEL,
                Icon.createWithResource(appContext, com.cairnlabs.core.shared.R.drawable.capture_tile),
                appContext.mainExecutor,
            ) { }
        }
    }

    /** At each start of the app: see [CameraWhileLocked.repair]. */
    fun repair() {
        control.repair()
        if (isOn()) bindTile()
    }

    companion object {
        /** The tile's service, the locked camera (also in Scan mode) and recorder: neutral names in the same package as the app's other classes (P15.4). */
        const val TILE_SERVICE = "app.fl.CaptureTile"
        val LOCKED_CAMERA = LockedShortcut.CAPTURE.activity
        val LOCKED_SCANNER = LockedShortcut.SCAN.activity
        val LOCKED_RECORDER = LockedShortcut.RECORD.activity
    }
}
