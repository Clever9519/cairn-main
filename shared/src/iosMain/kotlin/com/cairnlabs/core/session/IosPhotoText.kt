package com.cairnlabs.core.session

import com.cairnlabs.core.IosAppHost
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.textReadingOn
import com.cairnlabs.core.format.v2.ItemV2

/**
 * Whether [item] gets the "Text" button (Android's `hasText`): words were saved for it, read on Android, and text in
 * photos is on in this vault. iPhone cannot read pictures itself, so it does not ask whether it could.
 */
internal fun showsPhotoText(vault: UnlockedVaultV2, item: ItemV2): Boolean =
    !vault.isLocked && item.mediaType == ItemV2.MEDIA_PHOTO && vault.textReadingOn &&
        com.cairnlabs.core.find.ItemSearch.pictureWords?.hasText(item.id) == true

/** The "Text" view of [item]'s saved words. */
internal fun newSwiftPhotoText(host: IosAppHost, vault: UnlockedVaultV2, item: ItemV2): IosPhotoText =
    IosPhotoText(
        load = { done -> host.photoText(vault, item, done) },
        copy = host::copyText,
        addLockListener = host::addLockListener,
    )
