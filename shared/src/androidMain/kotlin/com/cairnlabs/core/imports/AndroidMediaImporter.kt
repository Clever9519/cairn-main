package com.cairnlabs.core.imports

import android.content.Context
import android.net.Uri
import com.cairnlabs.core.engine.v2.UnlockedVaultV2

/**
 * Imports one item the photo picker returned (P6.2). Worker thread.
 *
 * The steps (the type from the first bytes, the thumbnail and details, as received, the content streamed in)
 * are [ItemPipeline.addMedia]'s, common code since P17.3a; this reads the content URI ([AndroidImportSource]).
 * Nothing touches the disk but the encrypted item.
 */
class AndroidMediaImporter(
    context: Context,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val resolver = context.applicationContext.contentResolver

    fun importOne(vault: UnlockedVaultV2, handle: Any, allowed: (mediaType: Long) -> Boolean = { true }): ImportItemResult =
        ItemPipeline.pickedMedia(AndroidImportSource(resolver, handle as Uri), vault.itemSink(), now, allowed)
}
