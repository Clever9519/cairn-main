package com.cairnlabs.core.imports

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Items (photos, videos and documents, P16.5) another app shared to the vault
 * (P9.2), waiting for the owner to unlock and say Save. Only their handles are held (on Android,
 * `content://` URIs), in memory; nothing is read until the import runs.
 * Dropped when the vault locks or the app goes to the background, so a share
 * left waiting never comes back later. Main thread.
 */
class IncomingShare {

    /** The items waiting, or empty. */
    var items by mutableStateOf<List<Any>>(emptyList())
        private set

    /** How many the other app sent, before the [MAX_ITEMS] cap. */
    var sent by mutableStateOf(0)
        private set

    val waiting: Boolean get() = items.isNotEmpty()

    /**
     * Said once on the next screen ([ONLY_FILES]) when another app shared only
     * text or a link, which the vault does not keep (P16.5 final review); null
     * otherwise. Forgotten as a waiting share is.
     */
    var notice by mutableStateOf<String?>(null)
        private set

    /** A share arrived; it replaces any still waiting. [handles] are already filtered by [accepts]. */
    fun arrived(handles: List<Any>) {
        notice = null
        sent = handles.size
        items = handles.take(MAX_ITEMS)
        if (items.isEmpty()) sent = 0
    }

    /** The owner chose Save: hands the items over and forgets them. */
    fun take(): List<Any> = items.also { drop() }

    fun drop() {
        items = emptyList()
        sent = 0
        notice = null
    }

    /** Another app shared only text or a link: nothing to save, and the owner is told so. */
    fun onlyText() {
        notice = ONLY_FILES
    }

    /** The screen has said [notice]. */
    fun dismissNotice() {
        notice = null
    }

    companion object {
        /** [notice] for a share of only text or a link. */
        const val ONLY_FILES = "Only files can be saved into the vault."

        /** The most items one share brings in; more are left out and the screen says so. */
        const val MAX_ITEMS = 500

        /**
         * Whether a shared URI may be read: `content://` only, and never one of
         * the app's own providers ([ownAuthorities]), whose files are the
         * vault's own temp copies.
         */
        fun accepts(scheme: String?, authority: String?, ownAuthorities: Set<String>): Boolean =
            scheme.equals("content", ignoreCase = true) && !authority.isNullOrEmpty() && authority !in ownAuthorities

        /** "Unlock to save 3 items into the vault." */
        fun unlockNote(count: Int): String =
            "Unlock to save ${if (count == 1) "1 item" else "$count items"} into the vault."

        fun setupNote(count: Int): String =
            "Set up the vault first. Then the ${if (count == 1) "item" else "$count items"} you shared will be saved into it."

        fun question(count: Int): String = if (count == 1) "Save 1 item into the vault?" else "Save $count items into the vault?"

        fun promise(count: Int): String = if (count == 1) {
            "It is encrypted on this phone. The original stays in the other app; delete it there if you want it only in the vault."
        } else {
            "They are encrypted on this phone. The originals stay in the other app; delete them there if you want them only in the vault."
        }

        /** Said when more were sent than one share takes. */
        fun capNote(sent: Int): String? = if (sent > MAX_ITEMS) "Only the first $MAX_ITEMS of the $sent shared items will be saved." else null
    }
}
