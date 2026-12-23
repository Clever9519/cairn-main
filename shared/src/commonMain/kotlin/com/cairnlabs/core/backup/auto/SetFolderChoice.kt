package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.format.v2.BackupSetV1

/** A child folder of the one the owner picked, as the platform saw it: its name, whether it holds a head, and that head's last-modified time. */
class ChildFolder(val name: String, val holdsHead: Boolean, val headModified: Long)

/**
 * The set folder a restore reads (plan decision 7). [name] is the child's name,
 * or null when the folder the owner picked is itself the set folder.
 * [newestOfSeveral] is true only when several set folders were inside the
 * picked one and this was the newest of them.
 */
class SetFolderChoice(val name: String?, val newestOfSeveral: Boolean)

/** Which backup set folder a picked folder means (plan decision 7). Pure, so every branch is tested. */
object SetFolderChooser {

    /** A set folder's name: exactly 32 lowercase hex characters ([BackupSetV1.folderName]). */
    fun isSetFolderName(name: String): Boolean = SET_NAME.matches(name)

    /**
     * The set whose head was changed last, among the picked folder itself (when
     * its name is a set's and it holds `head` or `head.new`) and its children
     * with a set's name and a head. A tie goes to the picked folder, then to the
     * smaller name, so the answer is stable. Null when there is none.
     * [SetFolderChoice.newestOfSeveral] is false when there was only one:
     * nothing was chosen between.
     *
     * P21.31: the picked folder used to win outright. But a vault restored from
     * a set gets new keys and so a new set, and if the owner then chose that old
     * set's folder for automatic backup, the new set was made **inside** it; a
     * restore from the old folder then brought back the old set, without what
     * was added after the first restore.
     */
    fun choose(pickedName: String, pickedHoldsHead: Boolean, children: List<ChildFolder>, pickedHeadModified: Long = 0): SetFolderChoice? {
        val itself = if (isSetFolderName(pickedName) && pickedHoldsHead) ChildFolder("", true, pickedHeadModified) else null
        val sets = listOfNotNull(itself) + children.filter { it.holdsHead && isSetFolderName(it.name) }
        if (sets.isEmpty()) return null
        val newest = sets.sortedWith(compareByDescending<ChildFolder> { it.headModified }.thenBy { it.name }).first()
        return SetFolderChoice(if (newest === itself) null else newest.name, newestOfSeveral = sets.size > 1)
    }

    private val SET_NAME = Regex("^[0-9a-f]{32}$")
}
