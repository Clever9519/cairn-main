package com.cairnlabs.core.ui

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.cairnlabs.core.sync.HeldCounts
import com.cairnlabs.core.sync.HeldDeletes

/**
 * What the card about another phone's deletes asks of the open vault (§26.8). [count]: what waits now, counted anew. [keep]: the first button, at once.
 * [delete]: what the last step showed may go; the answer is null when it did, or when that failed, and else what waits now, with nothing deleted.
 */
class HeldDeletesActions(
    val count: (onDone: (HeldDeletes) -> Unit) -> Unit = { it(HeldDeletes.NONE) },
    val keep: () -> Unit = {},
    val delete: (seen: HeldDeletes, onDone: (HeldDeletes?) -> Unit) -> Unit = { _, onDone -> onDone(null) },
)

/**
 * From the second button to the end of the next step. The next step never goes by the card's own number: the owner may have deleted or restored something since that was
 * drawn. Nor is anything deleted that this step did not show: if it changed under it, it shows again with what is true now.
 */
internal class HeldDeletesFlow(private val actions: () -> HeldDeletesActions) {
    /** What the next step shows; null while it is closed. */
    var asking by mutableStateOf<HeldDeletes?>(null)
        private set

    /** The second button of the card. With nothing left to ask about nothing opens. */
    fun open() = actions().count { now -> asking = now.takeUnless { it.isEmpty } }

    fun cancel() { asking = null }

    fun confirm() {
        val seen = asking ?: return
        asking = null
        actions().delete(seen) { now -> asking = now?.takeUnless { it.isEmpty } }
    }
}

/** The card and its next step. Words approved by Owner 2026-12-28 (docs/HANDOFF_STEP_4.md, "Words for held deletes"). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HeldDeletesCard(counts: HeldCounts, actions: HeldDeletesActions) {
    val current by rememberUpdatedState(actions)
    val flow = remember { HeldDeletesFlow { current } }
    NoticeCard(
        HeldWords.notice(counts),
        tone = Tone.WARN,
        action = {
            // The second button goes below the first where the text is large.
            FlowRow {
                VaultTextButton(onClick = { current.keep() }) { Text(HeldWords.keep(counts)) }
                VaultTextButton(onClick = flow::open) { Text(HeldWords.delete(counts)) }
            }
        },
    )
    flow.asking?.let { seen ->
        val now = seen.counts
        VaultDialog(
            title = HeldWords.title(now),
            onDismiss = flow::cancel,
            confirm = DialogAction(HeldWords.delete(now), flow::confirm, HeldWords.style(now)),
            dismiss = DialogAction("Cancel", flow::cancel),
            text = HeldWords.text(now),
        )
    }
}

/** The words of [HeldDeletesCard], by what the second button would do to each item on this phone. */
internal object HeldWords {
    private val HeldCounts.one get() = all == 1
    private val HeldCounts.goes get() = outOfRecentlyDeleted + forGood
    private val HeldCounts.onlyBinned get() = forGood == 0 && toRecentlyDeleted == 0
    private val HeldCounts.mixed get() = toRecentlyDeleted > 0 && goes > 0

    fun notice(c: HeldCounts): String = when {
        c.onlyBinned && c.one ->
            "1 item was deleted for good on another phone. It's still in Recently deleted on this phone. Keep it there, or delete it for good?"
        c.onlyBinned ->
            "${c.all} items were deleted for good on another phone. They're still in Recently deleted on this phone. Keep them there, or delete them for good?"
        c.one -> "1 item was deleted on another phone. It's still on this phone. Keep it on every phone, or delete it here too?"
        else -> "${c.all} items were deleted on another phone. They're still on this phone. Keep them on every phone, or delete them here too?"
    }

    fun keep(c: HeldCounts): String = if (c.one) "Keep it" else "Keep them"

    /** The card's second button, and the one of the next step. */
    fun delete(c: HeldCounts): String = when {
        c.mixed -> "Delete them here too"
        c.goes > 0 -> "Delete for good"
        else -> "Move to Recently deleted"
    }

    /** Red only where something is deleted for good. */
    fun style(c: HeldCounts): DialogStyle = if (c.goes > 0) DialogStyle.DANGER else DialogStyle.FILLED

    fun title(c: HeldCounts): String {
        val what = if (c.one) "it" else "them"
        return when {
            c.mixed -> "Delete them on this phone too?"
            c.goes > 0 -> "Delete $what for good on this phone too?"
            else -> "Move $what to Recently deleted?"
        }
    }

    fun text(c: HeldCounts): String = when {
        c.mixed -> "${c.toRecentlyDeleted} ${if (c.toRecentlyDeleted == 1) "goes" else "go"} to Recently deleted. " +
            "${c.goes} ${if (c.goes == 1) "is" else "are"} deleted for good, which can't be undone."
        c.goes > 0 -> "This can't be undone."
        else -> "You can still restore ${if (c.one) "it" else "them"} there."
    }
}
