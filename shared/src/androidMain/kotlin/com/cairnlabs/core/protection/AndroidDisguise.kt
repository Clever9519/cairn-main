package com.cairnlabs.core.protection

import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build

/**
 * The launcher look on Android (P15.4, plan D7): four `<activity-alias>` entries in the manifest, exactly one
 * enabled. **The choice is read back from the component states; nothing is stored.**
 *
 * A switch enables the chosen alias first and then disables the others, each with `DONT_KILL_APP`
 * ([Disguise.switchSteps]), so a switch cut short leaves the app with an extra launcher entry, never none.
 * [current] and [repairIfNeeded] settle such a state: the alias that is not the app's own wins, and with
 * none enabled the app's own is turned back on.
 *
 * What this cannot change (plan D8): the `<application>` label, the package id, Google's own screens.
 *
 * @param onChanged runs after a switch, on the calling thread, so the open Activity can refresh its recents card.
 * @param onCloseRequested ends the app's tasks (after a switch; the Activity locks the vault first).
 */
class AndroidDisguise(
    context: Context,
    private val onChanged: () -> Unit = {},
    private val onCloseRequested: () -> Unit = {},
) : DisguiseControl {

    private val appContext = context.applicationContext
    private val pm: PackageManager get() = appContext.packageManager

    private fun component(disguise: Disguise) = ComponentName(appContext.packageName, disguise.aliasName)

    /** Whether [disguise]'s alias is on, by the phone's own state; "default" means what the manifest says. */
    private fun isEnabled(disguise: Disguise): Boolean = runCatching {
        when (pm.getComponentEnabledSetting(component(disguise))) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED,
            -> false
            else -> disguise == Disguise.atInstall
        }
    }.getOrDefault(disguise == Disguise.atInstall)

    private fun enabledSet(): Set<Disguise> = Disguise.entries.filter(::isEnabled).toSet()

    override fun current(): Disguise = Disguise.fromEnabled(enabledSet())

    override fun label(disguise: Disguise): String = runCatching {
        activityInfo(disguise)?.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() }
    }.getOrNull() ?: disguise.fallbackLabel

    /**
     * True after a switch that changed the look, until [closeApp] runs: the task that was started through the alias that
     * is now off must not outlive the switch (its recents card could not be reopened once the process dies, review I2).
     */
    @Volatile
    var closePending: Boolean = false
        private set

    override fun set(disguise: Disguise): Boolean {
        val before = runCatching { current() }.getOrNull()
        val ok = switchTo(disguise)
        if (ok && disguise != before) closePending = true
        return ok
    }

    /** A new window started: a close asked for by an earlier switch is done (see Main.onCreate). */
    fun onTaskStarted() {
        closePending = false
    }

    /** Ends the app's task and every other task of the app, after the vault is locked ([onCloseRequested]). */
    override fun closeApp() {
        closePending = false
        runCatching { onCloseRequested() }
    }

    private fun switchTo(disguise: Disguise): Boolean {
        val ok = runCatching {
            for (step in Disguise.switchSteps(disguise)) {
                pm.setComponentEnabledSetting(
                    component(step.disguise),
                    if (step.enable) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
        }.isSuccess
        runCatching { onChanged() }
        return ok
    }

    /**
     * Settles a state that is not "exactly one alias on" (a switch cut short, or a component turned off by hand):
     * to the choice [Disguise.fromEnabled] names. Cheap and silent; called when the Activity starts.
     */
    fun repairIfNeeded() {
        runCatching {
            val on = enabledSet()
            if (Disguise.needsRepair(on)) switchTo(Disguise.fromEnabled(on))
        }
    }

    private fun activityInfo(disguise: Disguise): ActivityInfo? = runCatching {
        // MATCH_DISABLED_COMPONENTS: the labels of the aliases that are off are shown on the page too.
        val flags = PackageManager.MATCH_DISABLED_COMPONENTS
        if (Build.VERSION.SDK_INT >= 33) {
            pm.getActivityInfo(component(disguise), PackageManager.ComponentInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getActivityInfo(component(disguise), flags)
        }
    }.getOrNull()

    /**
     * Gives [activity]'s recent-apps card the current look's name and icon (the card otherwise says what the task was
     * started with). One path per level the app runs on (minSdk 26): the bitmap form on 8.x, `TaskDescription(label,
     * iconRes)` on 9 to 12L, the Builder from 13 (the Builder does not exist before API 33). If the full form fails, the
     * label alone is set; if that fails too, the card keeps what it had. Nothing is logged.
     */
    fun applyTaskDescription(activity: Activity) {
        val now = runCatching { current() }.getOrDefault(Disguise.atInstall)
        val label = label(now)
        val full = runCatching {
            val iconRes = activityInfo(now)?.icon?.takeIf { it != 0 } ?: appContext.applicationInfo.icon
            when {
                Build.VERSION.SDK_INT >= 33 ->
                    activity.setTaskDescription(ActivityManager.TaskDescription.Builder().setLabel(label).setIcon(iconRes).build())
                Build.VERSION.SDK_INT >= 28 ->
                    @Suppress("DEPRECATION")
                    activity.setTaskDescription(ActivityManager.TaskDescription(label, iconRes))
                else -> {
                    val drawable = appContext.getDrawable(iconRes) ?: error("no icon")
                    val size = 192
                    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                    drawable.setBounds(0, 0, size, size)
                    drawable.draw(Canvas(bitmap))
                    @Suppress("DEPRECATION")
                    activity.setTaskDescription(ActivityManager.TaskDescription(label, bitmap))
                }
            }
        }.isSuccess
        if (!full) {
            @Suppress("DEPRECATION")
            runCatching { activity.setTaskDescription(ActivityManager.TaskDescription(label)) }
        }
    }
}
