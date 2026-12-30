package com.cairnlabs.core.session

import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.smart.ModelDownload
import com.cairnlabs.core.smart.face.PersonShown
import com.cairnlabs.core.ui.smartCount

/** Small rules of the smart pages that have a test of their own. */

/**
 * The person whose name sheet is open, as they were when it opened. The people may be grouped again meanwhile, and the
 * same key may then be someone else's or nobody's; the name still goes to the one the owner chose. Let go of when the
 * sheet closes and inside the lock. Main thread.
 */
internal class PersonNamed {
    private var held: Pair<String, PersonShown>? = null

    /** [all]: everyone, by key, as the page shows them at the tap. */
    fun start(key: String, all: Map<String, PersonShown>?) {
        held = all?.get(key)?.let { key to it }
    }

    fun of(key: String): PersonShown? = held?.takeIf { it.first == key }?.second

    fun done() {
        held = null
    }
}

/** The vault's videos, for [photosText]. Nothing while locked. */
internal fun videosOf(vault: UnlockedVaultV2): Set<ObjectId> =
    if (vault.isLocked) emptySet() else vault.items.filter { it.mediaType == ItemV2.MEDIA_VIDEO }.mapTo(HashSet()) { it.id }

/** "3 photos", or "3 items" when videos are among them, as Android's People and Categories. */
internal fun photosText(photos: Collection<ObjectId>, videos: Set<ObjectId>): String = smartCount(photos.size, photos.any { it in videos })

/** It waits and nothing of it is here: said without bytes and without a bar. */
internal val ModelDownload.onlyWaits: Boolean get() = state == ModelDownload.State.QUEUED && doneBytes == 0L
