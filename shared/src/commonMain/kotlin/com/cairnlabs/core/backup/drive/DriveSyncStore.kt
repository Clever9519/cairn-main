package com.cairnlabs.core.backup.drive

import com.cairnlabs.core.backup.auto.PendingUpload
import com.cairnlabs.core.backup.set.ArraySource
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.sync.FileMark
import com.cairnlabs.core.sync.SyncStore

/**
 * A v2 set's folder on Google Drive (§26.1, P34.4): the same `<set id hex>`
 * folder in appDataFolder as [DriveDestination], with every §26.1 name as one
 * file's name in it (Drive allows `/` in a name). Only ciphertext and sealed
 * records go in; nothing here names the app. Every failure leaves as
 * [DestinationException] with a fixed message (rule 2).
 *
 * Drive allows two files of one name (a lost answer to a finished upload
 * makes one), so every call works on the newest file of a name, by
 * `modifiedTime`, and [write] and [delete] remove the others.
 *
 * Not thread safe: one run uses one store.
 *
 * @param knownFolderId the folder to use, when the caller already chose it (P34.5).
 */
class DriveSyncStore(
    private val client: DriveClient,
    private val setHex: String,
    private val resume: () -> PendingUpload?,
    private val saveResume: (PendingUpload?) -> Unit,
    private val stop: () -> Boolean,
    knownFolderId: String? = null,
) : SyncStore {

    /** The set's folder; a restore passes the one the owner chose, since Drive allows two folders of one name. */
    private var folderId: String? = knownFolderId
    private var byName: Map<String, List<DriveFile>> = emptyMap()

    /** What [find] saw, by name, since the last listing. Only for reading: there may be more files of that name. */
    private var found: Map<String, DriveFile> = emptyMap()

    private fun folder(): String {
        folderId?.let { return it }
        val id = client.findFolder(setHex) ?: client.createFolder(setHex)
        folderId = id
        return id
    }

    private fun newest(files: List<DriveFile>): DriveFile? =
        files.maxWithOrNull(compareBy<DriveFile>({ it.modifiedTime }, { it.id }))

    private fun files(name: String): List<DriveFile> {
        byName[name]?.let { return it }
        list()
        return byName[name].orEmpty()
    }

    override fun list(): Map<String, Long> {
        byName = client.list(folder()).groupBy { it.name }
        found = emptyMap()
        return byName.mapValues { (_, files) -> newest(files)!!.size }
    }

    override fun isThere(name: String): Boolean = client.hasFile(folder(), name)

    override fun find(name: String): Long? {
        val id = folderId ?: client.findFolder(setHex)?.also { folderId = it } ?: return null
        val file = client.findFile(id, name)
        found = if (file == null) found - name else found + (name to file)
        return file?.size
    }

    override fun read(name: String): ByteArray {
        val file = newest(files(name)) ?: throw DestinationException(Problem.FAILED)
        return client.download(file.id)
    }

    override fun readRange(name: String, from: Long, toInclusive: Long): ByteArray {
        val file = found[name] ?: newest(files(name)) ?: throw DestinationException(Problem.FAILED)
        return client.downloadRange(file.id, from, toInclusive)
    }

    override fun write(name: String, bytes: ByteArray) {
        val old = files(name)
        val target = newest(old)
        // Updating a file's content is atomic on Drive (§24.6): a reader gets the old bytes or the new.
        val made = if (target == null) {
            client.upload(folder(), name, ArraySource(bytes), null, { }, stop)
        } else {
            client.updateContent(target.id, ArraySource(bytes), null, { }, stop)
        }
        for (file in old) if (file.id != made.id) client.delete(file.id)
        byName = byName + (name to listOf(made))
        found = found - name
    }

    override fun upload(name: String, source: RandomAccessSource) {
        val old = files(name)
        val made = client.upload(folder(), name, source, resume(), saveResume, stop)
        for (file in old) if (file.id != made.id) client.delete(file.id)
        byName = byName + (name to listOf(made))
        found = found - name
    }

    override fun fingerprint(name: String): String? = (found[name] ?: byName[name]?.let(::newest))?.sha256

    override fun mark(name: String): FileMark? = byName[name]?.let(::newest)?.let { FileMark(it.id, it.modifiedTime) }

    override fun delete(name: String) {
        for (file in files(name)) client.delete(file.id)
        byName = byName - name
        found = found - name
    }
}
