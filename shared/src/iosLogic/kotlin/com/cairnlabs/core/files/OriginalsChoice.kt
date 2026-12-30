package com.cairnlabs.core.files

import com.cairnlabs.core.io.VaultFileSystem

/**
 * P33.12: whether the app offers to delete the originals after files are added from the Files app (Owner 2026-12-22:
 * "let it offer to delete and give an option to never ask again"). iPhone only, in its own small file beside
 * `settings`, outside `vault/`, so no backup carries it and docs/VAULT_FORMAT.md §17 stays as it is (his choice).
 *
 * **Off means the originals are kept without a question, never that they are deleted without one.** A missing or
 * damaged file reads as on: the app asks. The full erase and the auto-wipe delete the file; it says nothing of any vault.
 */
class OriginalsChoice(private val fs: VaultFileSystem) {

    /** True: ask after each import (the default). False: keep the originals and do not ask. */
    fun offers(): Boolean {
        val bytes = runCatching { if (fs.exists(PATH)) fs.readBytes(PATH) else null }.getOrNull() ?: return true
        return !bytes.contentEquals(DO_NOT_ASK)
    }

    /** Atomic, as every other file. Throws if it could not be written. */
    fun write(offers: Boolean) {
        if (offers) {
            delete()
            return
        }
        fs.writeDurably(TMP, DO_NOT_ASK)
        fs.rename(TMP, PATH)
        fs.syncDirectory(ROOT)
    }

    fun delete() {
        fs.delete(TMP)
        fs.delete(PATH)
        fs.syncDirectory(ROOT)
    }

    companion object {
        const val PATH = "originals.ask"
        const val TMP = "originals.ask.tmp"
        private const val ROOT = ""

        /** "HOA", version 1, 0: do not ask. */
        private val DO_NOT_ASK = byteArrayOf(0x48, 0x4F, 0x41, 1, 0)
    }
}

/** What a picked file looked like when it was added: a file that has changed since is never deleted ([mayDelete]). */
data class FileMark(val size: Long, val modifiedMs: Long)

/**
 * Whether the original may be deleted: it was read whole and unchanged while it was added ([atImport] is not null) and
 * is still that same file ([now]). Anything else is kept and named, so an edit made meanwhile is never lost.
 */
fun mayDelete(atImport: FileMark?, now: FileMark?): Boolean = atImport != null && atImport == now
