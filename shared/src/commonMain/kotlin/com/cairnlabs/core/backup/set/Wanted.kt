package com.cairnlabs.core.backup.set

import com.cairnlabs.core.engine.v2.hexOf
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.sync.SyncNames

/**
 * docs/DESIGN_CLOUD_2.md, part C: `backupset/wanted`, the sealed files of the Drive set [setId] that are still to be fetched to this phone, by their names there,
 * [names], in the order in which they are fetched. The open vault writes it ([com.cairnlabs.core.backup.auto.DownloadQueue]), and a job without keys goes on with it
 * after the app was closed ([com.cairnlabs.core.backup.auto.LockedQueue]). A name goes off it once its file waits here for the open vault, or is in it.
 *
 * Plain text, app state that no other reader sees: the first line says of which set and account it is, as in `read` and `known` ([LockedLists]); then
 * a name a line. It says how many files are on their way here, not what they are.
 */
class Wanted(val setId: ObjectId, val tag: ByteArray, val names: List<String>) {

    fun isOf(set: ObjectId, account: String): Boolean = setId == set && tag.contentEquals(LockedLists.tagOf(account))

    fun encode(): ByteArray = (listOf("${setId.toHex()} ${hexOf(tag)}") + names).joinToString("\n").encodeToByteArray()

    companion object {
        private val HEAD = Regex("^([0-9a-f]{32}) ([0-9a-f]{64})$")

        /** Null if [bytes] do not start as one of these. A line that is no file's name is passed over. Never throws. */
        fun decode(bytes: ByteArray): Wanted? = runCatching {
            val lines = bytes.decodeToString().split('\n')
            val head = HEAD.matchEntire(lines.first()) ?: return null
            Wanted(ObjectId.of(bytesOf(head.groupValues[1])), bytesOf(head.groupValues[2]), lines.drop(1).filter { SyncNames.PIECE.matches(it) }.distinct())
        }.getOrNull()

        private fun bytesOf(hex: String) = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
