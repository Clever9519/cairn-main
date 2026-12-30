package com.cairnlabs.core.backup.drive

import com.cairnlabs.core.backup.auto.PendingUpload
import com.cairnlabs.core.backup.set.BackupDestination
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.PIECE_NAME
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.sync.SyncNames

/**
 * A backup set's folder on Google Drive (P10.8): `<set id hex>` inside the
 * app's hidden appDataFolder (§24.2), the same layout and names as the folder
 * destination. Only ciphertext goes in; nothing here names the app.
 *
 * Every call goes through [client], so only [DestinationException] leaves,
 * with fixed messages (rule 2). A local read error from a piece's source is
 * not wrapped; the caller counts it as a failure.
 *
 * - [list] finds the set's folder or makes it, lists it and keeps the
 *   name-to-file map for the run. Drive allows two files of one name (a lost
 *   answer to a finished upload does it), so [list] keeps the newest of each
 *   piece name (by `modifiedTime`) and deletes the others (decision 11).
 *   Several `head` files are left for [putHead].
 * - [put] uploads a piece through a resumable session. An upload a stopped job
 *   left half done is [resume]d if it is for this piece, and [saveResume] is
 *   told when one is left, or finished. [stop] is asked between chunks.
 * - [putHead] updates the content of the newest `head` (atomic on Drive),
 *   or uploads one if there is none, then deletes the other `head` files.
 *   It always starts from its first byte (P35.18): a changed head can have
 *   the same size, and must not go on from, or be taken for, the old one.
 * - [holdsHead] is true only for exactly one `head` file of the head's size
 *   with equal bytes (decision 6). In a set with `keys` (§26) it is false without reading it (P35.29): the copier
 *   writes nothing there, so the answer would only cost a download of the whole list after every lock.
 *
 * Not thread safe: one run uses one destination.
 */
class DriveDestination(
    private val client: DriveClient,
    private val setHex: String,
    private val resume: () -> PendingUpload?,
    private val saveResume: (PendingUpload?) -> Unit,
    private val stop: () -> Boolean,
) : BackupDestination {

    private var folderId: String? = null
    private var byName: MutableMap<String, MutableList<DriveFile>>? = null

    /** The set folder's id; made when [create], else null if there is none. */
    private fun folder(create: Boolean): String? {
        folderId?.let { return it }
        val id = client.findFolder(setHex) ?: (if (create) client.createFolder(setHex) else return null)
        folderId = id
        return id
    }

    /** The map [list] made, or a fresh listing if there is none yet. */
    private fun known(): MutableMap<String, MutableList<DriveFile>> {
        byName?.let { return it }
        list()
        return byName!!
    }

    private fun newest(files: List<DriveFile>): DriveFile? =
        files.maxWithOrNull(compareBy<DriveFile>({ it.modifiedTime }, { it.id }))

    override fun list(): Set<String> {
        val folder = folder(create = true)!!
        val map = HashMap<String, MutableList<DriveFile>>()
        for ((name, files) in client.list(folder).groupBy { it.name }) {
            if (files.size > 1 && PIECE_NAME.matches(name)) {
                val keep = newest(files)!!
                for (file in files) if (file !== keep) client.delete(file.id)
                map[name] = mutableListOf(keep)
            } else {
                map[name] = files.toMutableList()
            }
        }
        byName = map
        return map.keys.toSet()
    }

    override fun put(name: String, piece: RandomAccessSource) {
        val folder = folder(create = true)!!
        val old = known()[name].orEmpty().toList()
        val made = client.upload(folder, name, piece, resume(), saveResume, stop)
        // Only now the new file is whole; any older file of that name goes.
        for (file in old) if (file.id != made.id) client.delete(file.id)
        known()[name] = mutableListOf(made)
    }

    override fun putHead(head: RandomAccessSource) {
        val folder = folder(create = true)!!
        val heads = known()[BackupSetV1.HEAD].orEmpty().toList()
        val target = newest(heads)
        val made = if (target == null) {
            client.upload(folder, BackupSetV1.HEAD, head, null, { }, stop)
        } else {
            client.updateContent(target.id, head, null, { }, stop)
        }
        for (file in heads) if (file.id != made.id) client.delete(file.id)
        known()[BackupSetV1.HEAD] = mutableListOf(made)
    }

    override fun delete(name: String) {
        val files = known()[name] ?: run {
            // A name this run has not seen: look again before giving up.
            list()
            known()[name]
        } ?: return
        for (file in files.toList()) client.delete(file.id)
        known().remove(name)
    }

    override fun holdsHead(head: ByteArray): Boolean {
        // The folder is not made just to ask; a fresh listing, never the run's map.
        val folder = folder(create = false) ?: return false
        val files = client.list(folder)
        if (files.any { it.name == SyncNames.KEYS }) return false
        val heads = files.filter { it.name == BackupSetV1.HEAD }
        val only = heads.singleOrNull() ?: return false
        if (only.size != head.size.toLong()) return false
        return client.download(only.id).contentEquals(head)
    }

    override fun hasBecomeV2(): Boolean = folder(create = false)?.let { client.hasFile(it, SyncNames.KEYS) } == true

    /**
     * Deletes the whole set folder; Drive deletes what is in it with it
     * (decision 9). Every folder of that name goes, since Drive allows two
     * (a lost answer to a folder's creation). Done also when there is none.
     */
    fun deleteSet() {
        val ids = (client.findFolders(setHex) + listOfNotNull(folderId)).distinct()
        for (id in ids) client.delete(id)
        folderId = null
        byName = null
    }

    /**
     * Deletes every folder named [hex] on Drive: the set from before a
     * restore (P10.9 decision 9). Never this destination's own set: [hex]
     * must be another set's name, exactly 32 lower-case hex characters.
     * Done also when there is none.
     */
    fun deleteSetNamed(hex: String) {
        require(SET_NAME.matches(hex)) { "not a set name" }
        require(hex != setHex) { "the current set is never removed" }
        for (id in client.findFolders(hex)) client.delete(id)
    }

    private companion object {
        val SET_NAME = Regex("^[0-9a-f]{32}$")
    }
}
