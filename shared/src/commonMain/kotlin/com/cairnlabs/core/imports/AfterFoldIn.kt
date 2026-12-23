package com.cairnlabs.core.imports

import com.cairnlabs.core.engine.v2.FoldedFacts
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2

/**
 * The app's pass right after an unlock's fold-in (P17.3 fix round, review I2 and I3; no spec or vector change):
 * the facts a kind 2 payload cannot carry are set on the items **shared while locked** that this unlock took in,
 * in one index commit ([UnlockedVaultV2.setFoldedFacts]). Worker thread.
 *
 * - **`added_at` = the fold time**, so they are where "Recently added" and "Added to the vault" look (the fold-in
 *   alone gives `added_at` = `created_at`, a 2019 photo's 2019).
 * - **`modified_on_import` is left false** (P21.21): nothing is removed on the way in, open or locked.
 * - **A PDF's page count**, which the locked path does not read (review M6), from the stored PDF, in memory, as
 *   the reader opens it ([pageCount]; 0 when it cannot be read, and then nothing is set).
 *
 * A **PDF from the locked scanner** (P23.3) gets its page count the same way, and nothing else. The locked camera's
 * captures are left as they are: their `created_at` is the moment they were sealed, which is
 * what the open camera records as `added_at` too. Returns whether anything was handed over to set.
 */
object AfterFoldIn {

    fun run(vault: UnlockedVaultV2, now: Long, pageCount: (UnlockedVaultV2, ItemV2) -> Int): Boolean {
        val ids = vault.takeFoldedIn().toHashSet()
        if (ids.isEmpty()) return false
        fun pagesOf(item: ItemV2): Long? =
            if (item.mediaType == ItemV2.MEDIA_FILE && item.mimeType == PDF && item.pageCount == 0L) {
                runCatching { pageCount(vault, item) }.getOrDefault(0).takeIf { it > 0 }?.toLong()
            } else {
                null
            }
        val facts = HashMap<com.cairnlabs.core.format.ObjectId, FoldedFacts>()
        for (item in vault.manifest.items) {
            if (item.id !in ids) continue
            when (item.source) {
                ItemV2.SOURCE_SHARE_IN -> facts[item.id] = FoldedFacts(addedAt = now, modifiedOnImport = null, pageCount = pagesOf(item))
                // P23.3: a PDF from the locked scanner gets its page count too; its dates stay, as the camera's do.
                ItemV2.SOURCE_SCANNER -> pagesOf(item)?.let { facts[item.id] = FoldedFacts(pageCount = it) }
            }
        }
        if (facts.isEmpty()) return false
        vault.setFoldedFacts(facts)
        return true
    }

    private const val PDF = "application/pdf"
}
