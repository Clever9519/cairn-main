package com.cairnlabs.core.protection

/**
 * The app's launcher look (P15.4, plan D7): its own icon and name, or one of three neutral
 * disguises made for this app. Each is an `<activity-alias>` in the manifest with its own label,
 * icon and the LAUNCHER and share filters, so the home screen, the recent-apps card and the
 * "Save to vault" entry in other apps' share sheets all wear the same look.
 *
 * Nothing about the choice is stored. It is read from which alias is enabled
 * (`PackageManager.getComponentEnabledSetting`), so a copy of the app's files says nothing about it
 * and a crash cannot leave a stored choice that disagrees with the phone.
 *
 * The names of the aliases are fixed by the manifest (the merged-manifest check in
 * `androidApp/build.gradle.kts`, task `verify<Variant>ManifestDisguise`, and `DisguiseResourcesTest` pin them). They are not
 * classes, and **they are frozen like the file format**: the phone keeps each one's on/off state by name, so removing or renaming
 * the one that is on would leave the app with no launcher entry. A retired alias stays in the manifest, disabled, pointing at the activity.
 */
enum class Disguise(
    /** The alias's full name in the manifest. Not a class; named in a neutral package on purpose (D8). */
    val aliasName: String,
    /** The label the manifest gives it, used only where the phone cannot be asked (tests, previews). */
    val fallbackLabel: String,
    /** What the page says about it. */
    val description: String,
) {
    DEFAULT(
        "app.fl.alias.Default",
        "Cairn",
        "The app's own icon and name.",
    ),
    NOTES(
        "app.fl.alias.Notes",
        "Notes",
        "A page with a few lines of writing.",
    ),
    TOOLS(
        "app.fl.alias.Tools",
        "Tools",
        "Three sliders.",
    ),
    FILES(
        "app.fl.alias.Files",
        "Files",
        "A folder.",
    ),
    ;

    /** One step of a switch: turn [disguise]'s alias on or off. */
    class Step(val disguise: Disguise, val enable: Boolean)

    companion object {
        /** The alias enabled in the manifest, and so the choice on a fresh install. */
        val atInstall: Disguise = DEFAULT

        const val ROW_TITLE = "App icon and name"
        const val PAGE_TITLE = "App icon and name"

        /** The Settings row's detail line, from the current choice. The same words in every area. */
        fun rowDetail(current: Disguise, label: String): String =
            if (current == DEFAULT) "$label (default)" else label

        const val PAGE_INTRO =
            "Choose how the app looks on your home screen, in the list of recent apps and in other apps' share menus. " +
                "It stops a glance, not a search."

        /** What a disguise cannot change (plan D8), one line each. */
        val LIMITS: List<String> = listOf(
            "The app's name in Android's Settings, under Apps, and on its storage screen.",
            "The app's package id, com.cairnlabs.app, which shows to anyone who looks the app up by it.",
            "Google's consent screen, and the list of apps in your Google account's Drive settings, if you use Drive backup.",
            "The app's name at the top of the \"Backing up\" notification, while an automatic backup runs.",
            "The app's name and icon in some phones' share sheets, such as Samsung's, with the new name shown under them.",
            "The app's name read aloud by a screen reader, before the new one, for its card in recent apps.",
            "The app's name where Android lists apps that use the camera or microphone (the green dot and its chip in Quick Settings) or run in the background, in its permission questions, and in the Play Store.",
            "The dark screen with the icon that Android shows for a moment while the app opens.",
        )

        const val SHORTCUT_NOTE = "Your home screen shortcut may disappear; find the app under its new name."

        /** "Notes" and "Files" are also what some phones call their own apps, so two icons with the same name may show (review m6). */
        const val NAME_NOTE = "Some phones have their own apps called Notes or Files, so you may see two with the same name."

        /** Said in a dialog after a switch, before the app closes so that no old card is left in recent apps. */
        const val CLOSE_NOTICE = "The app will close to finish the change. Open it again from its new icon."

        const val FAILED = "That could not be changed. Try again."

        /**
         * The steps of a switch to [target]: its alias first, then every other off. The order matters:
         * if the phone stops half way, the app still has a launcher entry (an extra one, never none).
         */
        fun switchSteps(target: Disguise): List<Step> =
            listOf(Step(target, true)) + entries.filter { it != target }.map { Step(it, false) }

        /**
         * The choice, from the set of aliases that are enabled now. Exactly one is the normal case.
         * If a switch was cut short and two are on, the earliest of Notes, Tools, Files wins, and never the app's own while a
         * disguise is on (so a cut-short switch errs toward staying disguised); with none on, the app's own. [needsRepair] says
         * when the phone's state is not the normal one.
         */
        fun fromEnabled(enabled: Set<Disguise>): Disguise =
            enabled.filter { it != DEFAULT }.minByOrNull { it.ordinal } ?: DEFAULT

        fun needsRepair(enabled: Set<Disguise>): Boolean = enabled.size != 1
    }
}

/**
 * What the shared UI needs from the platform to show and change the disguise (P15.4). Android's is
 * `AndroidDisguise`; the host exposes it as `AppHost.disguiseControl`, null where there is nothing to
 * switch (tests, a platform without launcher aliases), which hides the row in every area alike.
 * Main thread.
 */
interface DisguiseControl {
    /** The choice now, from the platform's own state. */
    fun current(): Disguise

    /** The label the platform gives [disguise] (its manifest label). */
    fun label(disguise: Disguise): String = disguise.fallbackLabel

    /** Switches to [disguise]. False if the phone refused; [current] then says what is on. */
    fun set(disguise: Disguise): Boolean

    /**
     * After a switch that changed the look: locks the vault and ends the app's task and every other task of it, so no
     * recent-apps card started through the alias that is now off survives (it could not be reopened once the process
     * died). Called when the owner has read [Disguise.CLOSE_NOTICE]; the platform also calls it when the app leaves the
     * screen first. Default: nothing to close.
     */
    fun closeApp() {}
}
