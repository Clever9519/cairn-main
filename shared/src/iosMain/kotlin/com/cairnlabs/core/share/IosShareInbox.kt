package com.cairnlabs.core.share

import com.cairnlabs.core.engine.v2.InboxCapture
import com.cairnlabs.core.engine.v2.InboxUnavailableException
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.backup.openPosixRead
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.io.IosVaultFileSystem
import com.cairnlabs.core.io.VaultFileSystem
import platform.Foundation.NSFileManager

/**
 * Build 23, **parked until the Apple Developer account** (App Groups need a paid team): share into Cairn from any app,
 * and the iOS 18 Lock Screen camera, both through the vault's locked inbox ([IosShareInboxBridge], spec v2 §14.2).
 *
 * While [APP_GROUP] is empty every call here returns at once and the app behaves exactly as before. Turning it on is
 * the steps in docs/ios/EXTENSIONS.md: the group's name here and in both entitlements, and the two extension targets.
 */
object IosShareInbox {
    /** The App Group the app and its extensions share, such as "group.com.cairnlabs.app". Empty: share-in is off. */
    const val APP_GROUP: String = ""

    /** The shared folder's root for the inbox, or null while there is no App Group. */
    private fun sharedRoot(): String? {
        if (APP_GROUP.isEmpty()) return null
        val url = NSFileManager.defaultManager.containerURLForSecurityApplicationGroupIdentifier(APP_GROUP) ?: return null
        return url.path?.let { "$it/share-inbox" }
    }

    private fun bridge(live: VaultFileSystem): IosShareInboxBridge? = sharedRoot()?.let { IosShareInboxBridge(live, IosVaultFileSystem(it)) }

    /** App, on the worker: after an unlock or a lock, the shared folder gets the current header and inbox key. */
    internal fun mirror(live: VaultFileSystem) {
        runCatching { bridge(live)?.mirror() }
    }

    /** App, on the worker: before the unlock screen can take a PIN, finished items move into the vault's inbox. */
    internal fun collect(live: VaultFileSystem): Int = runCatching { bridge(live)?.collect() ?: 0 }.getOrDefault(0)

    /** App, on the worker: the vault was erased; the shared folder keeps nothing. */
    internal fun forget(live: VaultFileSystem) {
        runCatching { bridge(live)?.forget() }
    }

    // ---- The extensions' side (Swift calls these from the share extension and the capture extension) ----

    /** What the share sheet shows before anything is saved: false means "Open Cairn and set it up first". */
    fun ready(): Boolean {
        val root = sharedRoot() ?: return false
        return InboxWriterV2(IosVaultFileSystem(root)).available()
    }

    /** As an extension starts: what an earlier run left half written goes. */
    fun startExtension() {
        val root = sharedRoot() ?: return
        runCatching { IosShareInboxBridge(IosVaultFileSystem(root), IosVaultFileSystem(root)).clearTmp() }
    }

    /**
     * Seals one file (a photo, a video or any document the share sheet hands over) into the shared inbox. The source is
     * read once, in order, and never copied in the clear. [kind] is [ItemV2]'s media type; [name] the file's own name.
     * Returns false when share-in is off, no vault is set up, or the save failed; nothing half written stays.
     */
    fun saveFile(path: String, mimeType: String, name: String, kind: Long, createdAt: Long, fromCamera: Boolean): Boolean {
        val root = sharedRoot() ?: return false
        val source = runCatching { openPosixRead(path) }.getOrNull() ?: return false
        return try {
            val capture = InboxCapture(
                mediaType = kind,
                mimeType = mimeType,
                source = if (fromCamera) ItemV2.SOURCE_VAULT_CAMERA else ItemV2.SOURCE_SHARE_IN,
                createdAt = createdAt,
                originalName = name,
            )
            var at = 0L
            val bytes = ByteSource { into ->
                val left = source.size - at
                if (left <= 0) {
                    -1
                } else {
                    val n = minOf(into.size.toLong(), left).toInt()
                    source.readFully(at, into, 0, n)
                    at += n
                    n
                }
            }
            InboxWriterV2(IosVaultFileSystem(root)).save(capture, bytes, null)
            true
        } catch (e: InboxUnavailableException) {
            false
        } catch (e: Exception) {
            false
        } finally {
            source.close()
        }
    }
}
