package com.cairnlabs.core.session

/** What the viewer asks about one photo (Delete, a date) while the photo under it can change: its timer runs out, a sync. */
object ViewerAsk {
    /** The photo [asked] about, while it is still among [keys]; null closes the question. Never the one that took its place. */
    fun still(asked: String?, keys: List<String>): String? = asked?.takeIf { it in keys }
}
