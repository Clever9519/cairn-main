package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.sync.HeldDeletes
import com.cairnlabs.core.sync.Hlc
import com.cairnlabs.core.sync.LocalRecord

/** What waits for the owner's answer on this phone as it is now. None while this phone is removed from the set (§26.7), as [decideHeldDeletes]. */
fun UnlockedVaultV2.heldDeletes(nowMs: Long): HeldDeletes =
    if (!mayUseDriveSync || activeSync == null) HeldDeletes.NONE else LocalRecord.heldEffect(manifest, nowMs)

/**
 * The owner lets the deletes go through that they were shown as [seen]. Null once that is done. If anything is different by now, as after a sync or a change to one of the
 * items, nothing is deleted and what waits now is returned, for the owner to see first.
 */
fun UnlockedVaultV2.deleteHeld(seen: HeldDeletes, nowMs: Long): HeldDeletes? = change {
    val here = heldDeletes(nowMs)
    if (here != seen) return@change here
    decideHeldDeletes(keep = false, nowMs = nowMs)
    null
}

/**
 * When nothing that waits would do anything on this phone any more there is nothing to ask, and no card. The deletes are sent on then as after an answer ([LocalRecord.applyHeld]),
 * or this phone would never write `seen` again, and no file could leave the set (§26.9).
 */
internal fun UnlockedVaultV2.settleHeldDeletes(nowMs: Long): Unit = change {
    val held = activeSync?.heldDeletes?.ops ?: return@change
    // One of a time that this phone has not reached yet would be passed over now, and forgotten.
    if (held.none { Hlc.isTooFarAhead(it.clock, nowMs) } && heldDeletes(nowMs).isEmpty) decideHeldDeletes(keep = false, nowMs = nowMs)
}
