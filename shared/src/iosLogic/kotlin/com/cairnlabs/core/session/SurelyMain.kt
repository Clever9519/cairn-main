package com.cairnlabs.core.session

import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.isDecoyForBackup

/**
 * This area is surely the main vault: the one gate for what belongs to the whole phone (which models are on it, how much
 * space they take, stopping or deleting them). **Only a known answer counts**, so an area that may be a decoy is treated as
 * one:
 * - it accounts for both other areas, which only a main vault does ([UnlockedVaultV2.areasHeld]);
 * - so not before `settleAreasHeld` ran after the unlock (a decoy opened by its own PIN looks like any vault until then), not
 *   where the indexes could not tell, and not for a decoy's own decoy, which accounts for none.
 *
 * That it syncs with a Drive set proves nothing: the engine lets a decoy opened by its own PIN into one.
 *
 * The other way round from `holdsADecoysAreas`, which says only when it is surely a decoy. The price: a main vault whose
 * decoy's index does not open, or one that was repaired without its own index, is told as little as a decoy, also when it
 * syncs. Nothing of it is lost: its features read, and their switches ask with the size again. So this must never decide
 * whether a vault may back up or sync. One exception, Owner's of 2026-12-29: `mayTurnAFolderOn`, while the settings of a lost
 * backup are left on an iPhone. Any thread.
 */
val UnlockedVaultV2.isSurelyMain: Boolean get() = !isDecoyForBackup && areasHeld == OTHER_AREAS

/** There are three areas (spec v2 §2). */
private const val OTHER_AREAS = 2
