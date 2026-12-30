package com.cairnlabs.core.ui

/**
 * P33.10: the words of the iPhone's SwiftUI Photos tab, in one place. Sentences are Android's own, word for word
 * (`GalleryWordsTest` checks that each still appears in the Android screen it comes from); buttons, menu items and
 * titles take Apple's title case (D13). Android reads none of these, so its screens do not change.
 */
object GalleryWords {
    // ---- Titles and menus -------------------------------------------------------------------
    const val PHOTOS = "Photos"
    const val SEARCH = "Search"
    const val MORE = "More"
    /** P33.24: the iPhone grid's "…" menu. */
    const val ZOOM_IN = "Zoom In"
    const val ZOOM_OUT = "Zoom Out"
    const val LOCK = "Lock"
    const val SELECT = "Select"
    const val SELECT_ALL = "Select All"
    const val SELECT_NONE = "Select None"
    const val DONE = "Done"
    const val SORT = "Sort"
    const val SHOW = "Show"
    const val NEW_ALBUM = "New Album"
    const val NEW_ALBUM_DOTS = "New Album…"
    const val RECENTLY_DELETED = "Recently Deleted"
    const val IMPORT = "Import"
    const val CAMERA = "Camera"
    const val FAVOURITE = "Favourite"
    const val UNFAVOURITE = "Remove From Favourites"
    const val ADD_TO_ALBUM = "Add to Album"
    const val REMOVE_FROM_ALBUM = "Remove From Album"
    const val USE_AS_COVER = "Use as Album Cover"
    const val RENAME_ALBUM = "Rename Album"
    const val DELETE_ALBUM = "Delete Album"
    const val DELETE = "Delete"
    const val CANCEL = "Cancel"
    const val CREATE = "Create"
    const val SAVE = "Save"
    const val UNDO = "Undo"
    const val INFO = "Info"
    const val RESTORE = "Restore"
    const val DELETE_NOW = "Delete Now"
    const val EMPTY_DELETED = "Empty Recently Deleted"
    const val SHOW_EVERYTHING = "Show Everything"
    const val CLEAR_SEARCH = "Clear Search"
    const val OK = "OK"
    const val ALBUM_NAME = "Album name"
    const val ADD_A_NOTE = "Add a Note"
    const val NAME = "Name"
    const val SORT_TAKEN_NEWEST = "Date Taken, Newest First"
    const val SORT_TAKEN_OLDEST = "Date Taken, Oldest First"
    const val SORT_ADDED_NEWEST = "Date Added, Newest First"
    const val SORT_ADDED_OLDEST = "Date Added, Oldest First"
    const val SHOW_ALL = "All Items"
    const val SHOW_PHOTOS = "Photos"
    const val SHOW_VIDEOS = "Videos"
    const val SHOW_FAVOURITES = "Favourites"

    // ---- Android's sentences, word for word ---------------------------------------------------
    const val IN_ALBUMS = "Everything is in albums"
    const val IN_ALBUMS_LINE = "New photos and videos land here until you move them."
    const val NO_FIT = "No item fits this filter."
    const val NO_FAVOURITES = "No favourites"
    const val NO_FAVOURITES_LINE = "Mark something as a favourite and it shows up here."
    const val NOTHING_MATCHES = "Nothing matches"
    const val EMPTY_ALBUM = "Nothing in this album yet"
    const val EMPTY_ALBUM_LINE = "Take photos into it, or bring some in from Photos."
    const val CHANGE_FAILED = "This item could not be changed. Try again."
    const val KEPT_30_DAYS = "Kept in Recently deleted for 30 days."
    const val DELETE_ALBUM_LINE = "Only the album goes. Its photos and videos go back to the main gallery, unless they are in another album."
    const val DELETED_WAIT = "Deleted items wait here for 30 days."
    const val NOTHING_HERE = "Nothing here"
    const val GONE_FOR_GOOD = "They are deleted for good. This cannot be undone."
    const val GONE_FOR_GOOD_ONE = "It is deleted for good. This cannot be undone."
    const val NOT_SHOWN = "This photo could not be shown."
    const val TOO_LARGE = "Too large to show."

    // ---- iPhone only --------------------------------------------------------------------------
    const val EMPTY_VAULT = "Nothing here yet"
    const val EMPTY_VAULT_LINE = "Take private photos, or bring them in from Photos. Originals stay in Photos until you delete them."
    const val ORIGINALS_IN_PHOTOS = "Your originals are still in Photos. Delete them there if you want them only in the vault."
    const val MOVED_TO_DELETED = "Moved to Recently Deleted."

    // ---- iPhone, P33.10b: video, Share, Save to Device, Edit, Slideshow, Auto-delete ----------
    const val SHARE = "Share"
    const val SAVE_TO_DEVICE = "Save to Device"
    const val EDIT = "Edit"
    const val SLIDESHOW = "Slideshow"
    const val AUTO_DELETE = "Auto-delete"
    const val AUTO_DELETE_TITLE = "Delete for good after"
    const val PICK_A_DATE = "Pick a Date…"
    const val REMOVE_TIMER = "Remove Timer"
    const val SET = "Set"
    const val STOP = "Stop"
    const val ROTATE = "Rotate"
    const val RESET = "Reset"
    const val ASPECT_FREE = "Free"
    const val ASPECT_SQUARE = "Square"
    const val ASPECT_FOUR_THREE = "4:3"
    const val ASPECT_SIXTEEN_NINE = "16:9"
    const val SAVE_THE_EDIT = "Save the edit"
    const val SAVE_AS_COPY = "Save as a Copy"
    const val REPLACE_ORIGINAL = "Replace Original"
    const val REPLACE = "Replace"
    const val KEEP_EDITING = "Keep Editing"
    const val DISCARD = "Discard"
    const val DISCARD_CHANGES = "Discard your changes?"
    const val STAYS_AS_IT_WAS = "The photo stays as it was."
    const val SAVED_AS_NEW = "Saved as a new JPEG, without location, camera details or other metadata. The original stays unless you replace it."
    const val COPY_KEEPS_ORIGINAL = "The original stays as it is."
    const val REPLACE_MOVES_ORIGINAL = "The original moves to Recently Deleted."
    const val REPLACE_TITLE = "Replace the original?"
    const val REPLACE_LINE = "The edited photo is saved and the original moves to Recently Deleted. It is kept for 30 days, then deleted for good; Delete Now there removes it at once."
    const val SAVED_COPY = "Saved as a new photo. The original is unchanged."
    const val SHARE_AS_STORED = "Sent exactly as stored, with its location, camera details and date."
    const val SHARE_KEEPS_COPY = "The app you share with keeps its own copy, outside the vault."
    const val PREPARING_ONE = "Preparing the copy"
    const val COPYING = "Copying from the vault."
    const val VIDEO_CANT_PLAY = "This video can't play on iPhone. Share it to open it in another app."
    const val VIDEO_FAILED = "This video could not be played."
    const val SAVED_TO_DEVICE = "The file was saved where you chose. That copy is not encrypted."
    const val SAVE_FAILED = "The file could not be exported."
    const val NO_PHOTOS_FOR_SLIDESHOW = "There are no photos to show. Videos are skipped."

    /** "Share this photo?", "Share this video?", "Share 3 items?" */
    fun shareTitle(count: Int, video: Boolean): String = when {
        count == 1 && video -> "Share this video?"
        count == 1 -> "Share this photo?"
        else -> "Share $count items?"
    }

    /** "Preparing 2 of 5" while copies are made. */
    fun preparing(done: Int, total: Int): String =
        if (total <= 1) PREPARING_ONE else "Preparing ${minOf(done + 1, total)} of $total"

    /** "Timer set: deleted for good on 25 Nov 2026, 00:00." after Auto-delete. */
    fun timerLine(described: String): String = "Deleted for good on $described."

    /** "Move 3 items to Recently Deleted?" (Android: "Move 3 items to Recently deleted?"). */
    fun moveToDeleted(count: Int, video: Boolean = false): String = when {
        count == 1 && video -> "Move this video to Recently Deleted?"
        count == 1 -> "Move this photo to Recently Deleted?"
        else -> "Move $count items to Recently Deleted?"
    }

    /** "Delete 3 items now?", as Android. */
    fun deleteNow(count: Int): String = if (count == 1) "Delete 1 item now?" else "Delete $count items now?"

    /** "Moved to Family." */
    fun movedTo(album: String): String = "Moved to $album."

    /** "3 Selected", or "Select Items" with none. */
    fun selected(count: Int): String = if (count == 0) "Select Items" else "$count Selected"

    /** "Adding 3 of 12". */
    fun adding(done: Int, total: Int): String = "Adding $done of $total"

    /** "12 days left", "1 day left". */
    fun daysLeft(days: Int): String = if (days == 1) "1 day left" else "$days days left"
}
