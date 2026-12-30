package com.cairnlabs.core.backup.auto

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.engine.v2.InCloud
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.cloudItems
import com.cairnlabs.core.engine.v2.cloudItemsAway
import com.cairnlabs.core.format.ObjectId

/**
 * Where the items of the open vault are, as one value (docs/PLAN_CLOUD_3.md, rules 1 to 4). Every item that is not in [cloud] counts as on this phone, also one whose
 * file is still coming from another phone or is missing: it must never look safely stored.
 *
 * @property cloud the items that are only in a backup, those in Recently deleted too.
 * @property any something of [cloud] is in the lists: not all of it is in Recently deleted.
 * @property backupOn a backup of this vault is on, Drive or a folder.
 * @property known false: only the index was asked so far, a moment after the unlock. It is not known yet whether this phone's backup is this vault's, so nothing may be
 *   *said* about a backup; what is listed is only not shown as on this phone.
 */
data class Places(val cloud: Map<ObjectId, InCloud>, val any: Boolean, val backupOn: Boolean, val known: Boolean = true) {
    /** Numbers only: no id goes into a message. */
    override fun toString(): String = "Places(cloud=${cloud.size}, any=$any, backupOn=$backupOn, known=$known)"
}

/**
 * docs/PLAN_CLOUD_3.md, job 1: tells the lists which items are only in a backup. Made as [PendingUploads] is: looked at about once a second, worked out on [worker],
 * published as one value, emptied inside the lock.
 *
 * - **Only for the area whose backup this phone's is**, by the gate of [cloudStanding]. [places] is null in any other, a decoy above all, and with the switch [on] off.
 * - **The first answer is there at once**, from the index alone, so no item of the cloud shows up under "On this phone" after an unlock. The worker then takes out those
 *   whose file is here, with one listing of the folder.
 * - Memory only; no file, no request to Drive.
 */
class Whereabouts(
    private val vault: UnlockedVaultV2,
    private val sets: BackupSets,
    private val store: AutoBackupStateStore,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    private val on: Boolean = CLOUD_ITEMS,
) {
    /** Compared on the worker, never by the screen: it can hold thousands. */
    var places by mutableStateOf(first(), referentialEqualityPolicy())
        private set

    /** What the answer depends on, in numbers that grow or change with it. */
    private data class Seen(val index: Long, val state: Long, val sealed: Long, val owns: Boolean)

    // Main thread only.
    private var seen: Seen? = null
    private var looking = false

    /** Memory only. A vault that has nothing on the list, or may have no backup at all, has nothing to hold back meanwhile. */
    private fun first(): Places? {
        if (vault.isLocked || !tellsOfCloud(vault, owns = true, on)) return null
        return vault.manifest.cloudItems().takeIf { it.isNotEmpty() }?.let { Places(it, any = false, backupOn = false, known = false) }
    }

    /** Main thread, once when the vault opens and then about once a second while a list is on screen: finds [places] again if anything changed. */
    fun look() {
        if (looking || vault.isLocked || !tellsOfCloud(vault, owns = true, on)) return
        val now = Seen(vault.manifest.generation, AutoBackupStateStore.changes, sets.sealedGeneration(vault), sets.owns(vault))
        if (now == seen) return
        seen = now
        looking = true
        val shown = places
        worker {
            val found = runCatching { find() }
            val same = found.isSuccess && found.getOrNull() == shown
            main {
                looking = false
                if (vault.isLocked) return@main
                when {
                    found.isSuccess -> if (!same) places = found.getOrNull()
                    else -> {
                        // What shows stays, and the next look tries again. But nothing stays out of sight on the index's word alone.
                        seen = null
                        if (shown?.known == false) places = null
                    }
                }
            }
        }
    }

    /** Inside the lock itself, on the main thread. */
    fun locked() {
        places = null
        seen = null
    }

    private fun find(): Places? {
        if (vault.isLocked || !tellsOfCloud(vault, owns = !closedTo(vault, sets.standing(vault)), on)) return null
        val state = store.read()
        val away = vault.cloudItemsAway()
        return Places(away, any = away.isNotEmpty() && vault.items.any { it.id in away }, backupOn = state.folder != null || state.drive?.deleting == false)
    }

    companion object {
        /** How often the lists look, in ms. */
        const val LOOK_EVERY_MS = 1_000L
    }
}
