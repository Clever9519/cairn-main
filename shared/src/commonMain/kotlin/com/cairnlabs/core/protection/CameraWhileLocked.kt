package com.cairnlabs.core.protection

/**
 * The shortcuts of "Capture while locked", each opening its own locked activity. [id] is the shortcut's id, [label] its
 * neutral name whatever the disguise (P15.4), [activity] the class it opens (a neutral name in the app's own package).
 * Only [OFFERED] ones are put on the app icon's long-press menu and offered for the home screen.
 *
 * P23.9: [CAPTURE] is the one "Camera" shortcut (Photo, Video and Scan). [SCAN] is no longer offered; it stays so that
 * a Scan icon already on a home screen keeps working, and it goes off with the switch like the others.
 */
enum class LockedShortcut(val id: String, val label: String, val activity: String, val pinDetail: String) {
    CAPTURE("capture", "Camera", "app.fl.Capture", "Take photos, videos and scans, straight into your vault."),
    SCAN("scan", "Doc scan", "app.fl.ScanCapture", "Scan a document, straight into your vault."),
    RECORD("record", "Record", "app.fl.RecordCapture", "Record sound, straight into your vault."),
    ;

    companion object {
        val OFFERED: List<LockedShortcut> by lazy { listOf(CAPTURE, RECORD) }
    }

    /** "Add Camera to home screen". */
    val pinTitle: String get() = "Add $label to home screen"

    /** Its line on the "Shortcut added to your home screen" sheet (P23.5). */
    val addedDetail: String
        get() = when (this) {
            CAPTURE -> "Take a photo or video, or scan a document, straight into your vault"
            SCAN -> "Scan a document or ID, straight into your vault"
            RECORD -> "Record a voice note, straight into your vault"
        }
}

/**
 * "Capture while locked" as Settings sees it (P17.2, plan E1; one switch for camera and scan since P23.3): on or off,
 * for the whole install, the same in every area. Null on [com.cairnlabs.core.AppHost] where there is no tile or
 * shortcut (tests).
 */
interface CameraWhileLockedControl {
    fun isOn(): Boolean

    /** Turns it on or off; false if the phone refused. */
    fun set(on: Boolean): Boolean

    /** P20.1: the launcher can pin a shortcut's icon to the home screen (asked each time; the launcher may say no). */
    fun canPinToHome(): Boolean = false

    /** P20.1: asks the launcher to pin [shortcut]'s icon; false if it cannot be asked (off, or no launcher support). */
    fun pinToHome(shortcut: LockedShortcut = LockedShortcut.CAPTURE): Boolean = false

    /** P23.5: the launcher can pin at all, whether the switch is on yet or not. */
    fun pinSupported(): Boolean = false

    /** P23.5: our shortcuts on the home screen now, as the phone says; none while the switch is off. */
    fun pinned(): Set<LockedShortcut> = emptySet()

    /** P27.7 (S16): the phone can be asked to add the Capture tile to Quick Settings (Android 13 and later). */
    fun canAddTile(): Boolean = false

    /** P27.7 (S16): asks the phone to add the Capture tile; its own question, shown only on the owner's tap. */
    fun addTile() {}

    /**
     * P23.5: turns it on for "Add shortcuts to home screen". Like [set]: since P27.7 neither asks the Quick Settings
     * tile's "Add tile?" question by itself, so it never sits in front of the launcher's questions.
     */
    fun turnOnForShortcuts(): Boolean = isOn() || set(true)
}

/**
 * The switch behind "Capture while locked" (P17.2, plan E1; "Camera while locked" until P23.3). **Nothing is stored in a file**: the switch is the
 * Capture tile's component state (its service disabled in the manifest, enabled here), as P15.4 keeps the
 * disguise. The long-press shortcuts on the app icon ([LockedShortcut.OFFERED]) are added and removed with it, together.
 *
 * Order, so a change cut short never leaves a way in with the switch off:
 * - **on**: the shortcut first, then the tile (the switch). Cut short between, the switch reads off, and
 *   [repair] removes the shortcut.
 * - **off**: the tile first (the switch), then the shortcut. Cut short between, [repair] removes the shortcut.
 *
 * The locked windows also refuse to open while the switch is off, so a shortcut left pinned on the
 * home screen leads nowhere.
 */
class CameraWhileLocked(
    private val tile: Tile,
    private val shortcut: Shortcut,
    /** P20.1: the home-screen pin; null where the launcher cannot pin. */
    private val pin: Pin? = null,
) : CameraWhileLockedControl {

    /** P20.1: the launcher's "Add to Home screen?" question for one of the shortcuts. */
    interface Pin {
        fun isSupported(): Boolean

        fun request(shortcut: LockedShortcut)

        /** P23.5: the ids of our shortcuts that are on the home screen and enabled. */
        fun pinned(): Set<String> = emptySet()
    }

    /** The Capture tile's service: enabled or not, read from the phone each time. */
    interface Tile {
        fun isEnabled(): Boolean

        fun setEnabled(on: Boolean)
    }

    /** The shortcuts on the app icon ([LockedShortcut.OFFERED], added and removed together). */
    interface Shortcut {
        /** They are all on the app icon. */
        fun isAdded(): Boolean

        /** They are all on the app icon and hang from the launcher entry that is on now (the disguise may have changed). */
        fun isCurrent(): Boolean = isAdded()

        fun add()

        /** Any of them is on the app icon (a set only partly added is still removed at "off"). */
        fun isAnyAdded(): Boolean = isAdded()

        /** Removes them, and disables any copy pinned to the home screen. */
        fun remove()
    }

    override fun isOn(): Boolean = runCatching { tile.isEnabled() }.getOrDefault(false)

    override fun set(on: Boolean): Boolean {
        if (on) {
            // A launcher that refuses shortcuts does not stop the tile; repair tries again at the next start.
            runCatching { shortcut.add() }
            runCatching { tile.setEnabled(true) }
        } else {
            runCatching { tile.setEnabled(false) }
            runCatching { shortcut.remove() }
        }
        return isOn() == on
    }

    override fun canPinToHome(): Boolean = isOn() && pinSupported()

    override fun pinSupported(): Boolean = runCatching { pin?.isSupported() == true }.getOrDefault(false)

    override fun pinned(): Set<LockedShortcut> {
        if (!isOn()) return emptySet()
        val ids = runCatching { pin?.pinned() }.getOrNull() ?: return emptySet()
        return LockedShortcut.entries.filterTo(LinkedHashSet()) { it.id in ids }
    }

    override fun pinToHome(shortcut: LockedShortcut): Boolean {
        if (!canPinToHome()) return false
        // The pinned copy is the same shortcut: it is there (repair adds it back after a disguise switch) before it is pinned.
        runCatching { if (!this.shortcut.isCurrent()) this.shortcut.add() }
        return runCatching { pin!!.request(shortcut) }.isSuccess
    }

    /**
     * At each start of the app: the shortcut follows the switch. A change cut short is settled, and a shortcut the
     * phone dropped (after a disguise switch turned off the launcher entry it hung from) is added again.
     */
    fun repair() {
        runCatching {
            val on = isOn()
            if (on && !shortcut.isCurrent()) shortcut.add()
            if (!on && shortcut.isAnyAdded()) shortcut.remove()
        }
    }

    companion object {
        /** The Quick Settings tile's neutral name, whatever the disguise (P15.4). The shortcut is "Camera" (P23.9). */
        const val LABEL = "Capture"

        const val ROW_TITLE = "Capture while locked"
        const val ROW_DETAIL = "Take photos, videos, scans and recordings into the vault from the home screen or Quick Settings, without unlocking."

        const val SHEET_TITLE = "Capture while locked"

        /** P27.7 (S16): the row under the two home-screen rows. */
        const val ADD_TILE_TITLE = "Add Capture to Quick Settings"
        const val ADD_TILE_DETAIL = "The phone asks you to confirm."

        /** The help sheet (plan P17.2): what it does, and its three limits. */
        val SHEET_POINTS: List<Pair<String, String>> = listOf(
            "How to open it" to
                "Add the \"${LockedShortcut.CAPTURE.label}\" icon (photos, videos and scans) or the \"${LockedShortcut.RECORD.label}\" icon to your home screen from this page, add the \"$LABEL\" tile to Quick Settings, or touch and hold the app's icon.",
            "You can't look at what you took until you unlock" to
                "The camera, the scanner and the recorder show only what you made since you opened them. Everything goes into the vault, and you see it there after you unlock.",
            "After opening a decoy, open your real vault once" to
                "What you take is sealed to the vault opened last. If that was a decoy, whoever opens the decoy before your real vault sees it.",
            "Anyone holding the phone can add photos" to
                "They can add photos, videos, scans and recordings to the vault, but never see anything already in it.",
        )

        const val TURN_ON = "Turn on"
        const val NOT_NOW = "Not now"
    }
}

/**
 * P12.2 (Owner 2026-12-08, "by default make the option on"): a vault on this phone, just made or restored (or found
 * already there), has "Capture while locked" on, so the icon's long-press menu has Camera without any Add. Not gated
 * on Pro (review): a restore can start the trial from its oldest item, and billing may not know a purchase yet on a
 * new phone; opened without Pro, the locked camera asks for it (P24.R, `LockedCameraStart.NEEDS_PRO`). The switch was
 * turned off as the flow was made (P23.9), so it is never on before the vault exists. Main thread; a refusal changes
 * nothing else.
 */
fun captureWhileLockedOnByDefault(control: CameraWhileLockedControl?) {
    runCatching { control?.turnOnForShortcuts() }
}
