package com.cairnlabs.core.share

import com.cairnlabs.core.engine.v2.PathsV2
import com.cairnlabs.core.io.VaultFileSystem

/**
 * Build 23, written ahead of the Apple Developer account (App Groups need it): how the share extension and the iOS 18
 * Lock Screen camera save into the vault **without unlocking it**, through the vault's own locked inbox (spec v2 §14.2,
 * [com.cairnlabs.core.engine.v2.InboxWriterV2], the same one Android's locked camera and share sheet use).
 *
 * An extension cannot see the app's own files, only the App Group's shared folder. So the app keeps, in that folder, the
 * two files the inbox writer needs and nothing else: `vault.hdr` (public header, already plain on disk) and `inbox.pub`
 * (the inbox's public key). The extension seals each item to that key into the shared folder's `inbox/`; nobody can read
 * it there, the extension included. When the app comes forward, [collect] moves the finished items into the vault's own
 * `inbox/`, where the next unlock folds them in as it does every locked capture.
 *
 * - [mirror]: after an unlock, a lock or the app going to the background; copies the two files only when they changed.
 * - [forget]: when the vault is erased or wiped; the shared folder keeps nothing.
 * - [collect]: before an unlock; thumbnails first, then items, each copied then removed from the shared folder. A half
 *   written item stays in the shared `tmp/` and is never moved.
 * - [clearTmp]: the extension, when it starts: what an earlier run left half written (it was stopped, the phone ran out
 *   of room) is removed. One extension runs at a time for a share.
 *
 * Both file systems use the vault's own layout under [PathsV2.LIVE]. **Not on the main thread** (it copies files).
 */
internal class IosShareInboxBridge(
    private val live: VaultFileSystem,
    private val shared: VaultFileSystem,
) {
    private val livePaths = PathsV2(PathsV2.LIVE)
    private val sharedPaths = PathsV2(PathsV2.LIVE)

    /** Copies `vault.hdr` and `inbox.pub` to the shared folder when they differ. Returns false when there is no vault yet. */
    fun mirror(): Boolean {
        if (!live.exists(livePaths.header) || !live.exists(livePaths.inboxPub)) {
            forget()
            return false
        }
        // The inbox writer seals in tmp/ and renames into inbox/, as in the vault itself.
        shared.createDirectories(sharedPaths.inbox)
        shared.createDirectories(sharedPaths.tmp)
        for (path in listOf(livePaths.header, livePaths.inboxPub)) {
            val bytes = live.readBytes(path)
            val same = shared.exists(path) && shared.readBytes(path).contentEquals(bytes)
            if (!same) shared.writeDurably(path, bytes)
        }
        shared.syncDirectory(sharedPaths.base)
        return true
    }

    /** The vault is gone: the shared folder keeps no header, no key and no sealed item. */
    fun forget() {
        if (shared.exists(sharedPaths.base)) shared.deleteRecursively(sharedPaths.base)
    }

    /**
     * Moves every finished item from the shared `inbox/` into the vault's `inbox/`. Returns how many items (blobs) moved.
     * Nothing moves when there is no vault here, or when the shared header is not this vault's (a vault set up again
     * since the extension last wrote): those items are sealed to a key that no longer exists, so they are removed.
     */
    fun collect(): Int {
        if (!shared.exists(sharedPaths.inbox)) return 0
        if (!live.exists(livePaths.header)) return 0
        val sameVault = shared.exists(sharedPaths.header) && shared.readBytes(sharedPaths.header).contentEquals(live.readBytes(livePaths.header))
        val names = shared.list(sharedPaths.inbox).filter { it.endsWith(".thumb") || it.endsWith(".blob") }
        if (!sameVault) {
            for (name in names) shared.delete("${sharedPaths.inbox}/$name")
            return 0
        }
        live.createDirectories(livePaths.inbox)
        var moved = 0
        // A capture exists once its blob does (§14.2): thumbnails go first, so no item lands without its picture.
        for (name in names.sortedBy { if (it.endsWith(".thumb")) 0 else 1 }) {
            if (!NAME.matches(name)) continue
            val from = "${sharedPaths.inbox}/$name"
            val tmp = "${livePaths.tmp}/share-$name"
            val to = "${livePaths.inbox}/$name"
            if (live.exists(to)) {
                shared.delete(from)
                continue
            }
            live.createDirectories(livePaths.tmp)
            copy(from, tmp)
            live.rename(tmp, to)
            shared.delete(from)
            if (name.endsWith(".blob")) moved++
        }
        live.syncDirectory(livePaths.inbox)
        return moved
    }

    private fun copy(from: String, to: String) {
        val buffer = ByteArray(COPY_BYTES)
        try {
            shared.openRead(from).use { source ->
                live.openWrite(to).use { sink ->
                    var at = 0L
                    val size = source.size
                    while (at < size) {
                        val n = minOf(buffer.size.toLong(), size - at).toInt()
                        source.readFully(at, buffer, 0, n)
                        sink.write(buffer, 0, n)
                        at += n
                    }
                    sink.sync()
                }
            }
        } catch (e: Throwable) {
            runCatching { live.delete(to) }
            throw e
        } finally {
            buffer.fill(0)
        }
    }

    /** The extension, as it starts: half-written saves from an earlier run go. The app's own files are never touched. */
    fun clearTmp() {
        if (shared.exists(sharedPaths.tmp)) shared.deleteRecursively(sharedPaths.tmp)
    }

    companion object {
        private const val COPY_BYTES = 256 * 1024
        /** An object id in hex (32 characters) and a container's extension: nothing else is ever moved. */
        private val NAME = Regex("^[0-9a-f]{32}\\.(blob|thumb)$")
    }
}
