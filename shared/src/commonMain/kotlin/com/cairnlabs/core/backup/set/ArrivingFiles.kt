package com.cairnlabs.core.backup.set

import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.PathsV2
import com.cairnlabs.core.engine.v2.hexOf
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.sync.SyncNames

/**
 * docs/DESIGN_CLOUD_2.md, part C: `vault/arriving/<name>`, the sealed files that this phone fetches from the owner's own backup, by their names
 * there, until the open vault has looked at each and moved it into `files/` ([com.cairnlabs.core.engine.v2.takeInArrived]). On the vault's own
 * storage, so that the last step is a rename and a large file is never on the phone twice.
 *
 * Only ciphertext, and no key here. A file that is shorter than it is on Drive was cut off, and goes on where it was ([append]); whether one
 * is all there only its size there says, or the index. The launch sweep leaves the folder alone; Drive off, a change of account and every
 * erase take it.
 *
 * The app and the background job have one each, so writing takes turns within the process. [forget] and [end] stop a job that is still fetching: it
 * says at its first file from when it is ([moment]), and nothing of it is kept any more. While the vault itself is being erased nothing is written at all ([closedWhile]).
 */
class ArrivingFiles(private val files: VaultFileSystem, base: String = PathsV2.LIVE) {
    private val paths = PathsV2(base)

    private fun path(name: String) = "${paths.arriving}/$name"

    /** Grows with every [forget] and [end]. */
    fun moment(): Long = turn.exclusive { ends }

    /** The names of the files that are here, whole or not. */
    fun names(): List<String> = turn.exclusive { files.list(paths.arriving).filter { SyncNames.PIECE.matches(it) } }

    /** How much of [name] is here; 0 for none. */
    fun size(name: String): Long = turn.exclusive { sizeOf(name) }

    private fun sizeOf(name: String): Long = if (SyncNames.PIECE.matches(name) && files.exists(path(name))) files.size(path(name)) else 0L

    /** From its start as far as it is here, for whoever wants to look at it now; null for none. The caller closes it. It is read, never moved. */
    fun open(name: String): FileSource? = turn.exclusive { if (sizeOf(name) > 0L) runCatching { files.openRead(path(name)) }.getOrNull() else null }

    /**
     * [bytes] behind the first [at] bytes of [name], durable when this returns. False, and nothing is written, when that is not how much of it is here,
     * when the files were let go of since [since], or when there is no vault any more: this never makes the vault's folder.
     */
    fun append(name: String, at: Long, bytes: ByteArray, since: Long): Boolean = turn.exclusive {
        if (closed > 0 || since != ends || !SyncNames.PIECE.matches(name) || !files.exists(paths.index) || sizeOf(name) != at) return@exclusive false
        if (!files.isDirectory(paths.arriving)) {
            files.createDirectories(paths.arriving)
            files.syncDirectory(paths.base)
        }
        val new = !files.exists(path(name))
        files.openAppend(path(name)).use { sink ->
            sink.write(bytes, 0, bytes.size)
            sink.sync()
        }
        if (new) files.syncDirectory(paths.arriving)
        true
    }

    /** Whether all of [name] that is here has Drive's own SHA-256, [sha256]. Reads it from its start to its end; [ask] runs before every part and may throw. */
    fun isWhole(name: String, sha256: String, ask: () -> Unit): Boolean = open(name)?.use { source ->
        val sha = VaultCrypto.streamingSha256()
        val buffer = ByteArray(READ_AT_ONCE)
        var at = 0L
        while (at < source.size) {
            ask()
            val n = minOf(buffer.size.toLong(), source.size - at).toInt()
            source.readFully(at, buffer, 0, n)
            sha.update(buffer, 0, n)
            at += n
        }
        hexOf(sha.finish()) == sha256
    } == true

    /** It is of no use: not what Drive has, or nothing wants it any more. The backup has it still, so it is only deleted. */
    fun drop(name: String): Unit = turn.exclusive {
        if (SyncNames.PIECE.matches(name)) files.delete(path(name))
    }

    /** The file [name] goes to [to], in another folder of the vault, unless that is there already. Under the vault's change lock. False if it is no more. */
    internal fun moveTo(name: String, to: String): Boolean = turn.exclusive {
        if (!SyncNames.PIECE.matches(name) || !files.exists(path(name))) return@exclusive false
        if (files.exists(to)) {
            files.delete(path(name))
        } else {
            files.rename(path(name), to)
            files.setModifiedTime(to, PathsV2.FIXED_MTIME)
        }
        files.syncDirectory(to.substringBeforeLast('/'))
        files.syncDirectory(paths.arriving)
        true
    }

    /** The folder goes once nothing is in it: that it is there says something. */
    fun tidy(): Unit = turn.exclusive {
        if (files.isDirectory(paths.arriving) && files.list(paths.arriving).isEmpty()) {
            files.delete(paths.arriving)
            files.syncDirectory(paths.base)
        }
    }

    /** All of it goes: Drive backup is off or on another account. The backup has these files still, so they are only deleted. With it goes what was looked at ([OpenedFiles]). */
    fun forget() {
        turn.exclusive {
            ends++
            if (files.isDirectory(paths.arriving)) {
                files.deleteRecursively(paths.arriving)
                files.syncDirectory(paths.base)
            }
        }
        OpenedFiles(files, paths.base).clear()
    }

    /** A job that fetches keeps nothing more. What is here is the erase's to destroy ([com.cairnlabs.core.engine.v2.UnlockedVaultV2.eraseList]), and an unlock does not wait for that. */
    fun end() {
        turn.exclusive { ends++ }
        OpenedFiles.end()
    }

    /**
     * [block], an erase of the whole vault, with nothing written here from its start to its end, whoever asks and from when it is: a file that a job made in a
     * folder that is just being deleted would stop the erase halfway. It waits for one part of a file at the most, and never for the network. A
     * job that was at it before is over.
     */
    fun <R> closedWhile(block: () -> R): R {
        turn.exclusive { closed++; ends++ }
        try {
            return OpenedFiles.closedWhile(block)
        } finally {
            turn.exclusive { closed-- }
        }
    }

    private companion object {
        const val READ_AT_ONCE = 1024 * 1024

        /** Held for one part of a file at the most, never with another lock taken inside it. */
        val turn = UseGuard()
        var ends = 0L

        /** Above 0 during [closedWhile]. */
        var closed = 0
    }
}
