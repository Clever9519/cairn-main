package com.cairnlabs.core.files

import android.content.Context
import android.net.Uri
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.imports.AndroidImportSource
import com.cairnlabs.core.imports.ImportItemResult
import com.cairnlabs.core.imports.ItemPipeline
import com.cairnlabs.core.imports.LockedSave
import com.cairnlabs.core.imports.itemSink

/**
 * Adds one file the system file picker returned (P16.5, spec §6.3). Worker
 * thread.
 *
 * 1. **Where it goes** is [routeAdded]'s call, from the file's first bytes,
 *    the type the provider declares and its name.
 * 2. **A photo or video** goes to the library, as received.
 * 3. **Anything else** becomes a FILE: its name ([displayName]), the
 *    provider's last-modified time as its date (0 if there is none) and, for a
 *    PDF, its page count. The content streams into [UnlockedVaultV2.addItem],
 *    which encrypts it chunk by chunk: it is never held whole in memory and
 *    nothing but the encrypted item touches the disk.
 *
 * The steps are [ItemPipeline.addAny]'s, common code since P17.3a; this reads the content URI.
 *
 * [source] says where it came from: the picker (the default) or another app's
 * share (`SOURCE_SHARE_IN`); since P17.3 a photo or video records it too.
 *
 * [saveLocked] (P17.3) is the same pipeline into the locked inbox: another app's share saved while the vault is
 * locked, with no key, and the fix round's space and Stop guards ([LockedSave]).
 */
class AndroidFileImporter(
    context: Context,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val resolver = context.applicationContext.contentResolver

    fun importOne(
        vault: UnlockedVaultV2,
        handle: Any,
        source: Long = ItemV2.SOURCE_IMPORT,
        allowed: (mediaType: Long) -> Boolean = { true },
    ): ImportItemResult =
        ItemPipeline.picked(AndroidImportSource(resolver, handle as Uri), vault.itemSink(), now, source, allowed)

    /**
     * Seals one shared item into the locked inbox (P17.3, spec §14.2), `source` 4, through the same steps as
     * [importOne]. Reads nothing of the vault but `vault.hdr` and `inbox.pub`.
     * @throws com.cairnlabs.core.engine.v2.InboxUnavailableException when `inbox.pub` is gone: nothing was written.
     * @throws com.cairnlabs.core.imports.NotEnoughSpaceException, com.cairnlabs.core.imports.StoppedException (see [LockedSave.saveOne]).
     */
    fun saveLocked(writer: InboxWriterV2, handle: Any, freeBytes: () -> Long?, stop: () -> Boolean): ImportItemResult =
        LockedSave.saveOne(AndroidImportSource(resolver, handle as Uri), writer, now, freeBytes, stop)
}
