package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cairnlabs.core.pro.ProStatus
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons

/** One line of the trial's page: what it is, and what is worth knowing about it. */
internal class TrialLine(val text: String, val detail: String? = null)

/**
 * P36.11: every word of the trial's end in the new look. **The same on every phone and in every area**: nothing here is
 * given a vault, a count or a setting, so it can say nothing about them, and a decoy or a duress unlock is only ever
 * "if you set one up". No price and no number either; the Pro page has those.
 *
 * Each line says what the code does (checked 2026-12-23): what stops is what asks [com.cairnlabs.core.pro.ProGate] or
 * `proHasEnded()`; opening, sharing, backing up and restoring ask neither.
 */
internal object TrialText {
    const val ENDS_TOMORROW = "Your free trial ends tomorrow"
    const val FREE_NOW = "You are on the free plan now"
    const val STILL_HERE = "Everything you saved is still here."

    const val STOPS_TOMORROW = "Stops tomorrow"
    const val STOPPED = "Stopped"
    val STOPS = listOf(
        TrialLine("Camera and recorder without unlocking"),
        TrialLine("Saving from other apps without unlocking"),
        TrialLine("Intruder photo and unlock history", "What they already saved stays."),
        TrialLine("Setting up or changing a disguise, decoy or duress unlock"),
        TrialLine("Adding more than the free plan allows"),
    )

    const val STAYS_TITLE = "Stays, always"
    val STAYS = listOf(
        TrialLine("Everything you saved", "Open it, share it or restore a backup, any time."),
        TrialLine("Camera, scanner, notes, audio and backup"),
        TrialLine("A disguise, decoy or duress unlock, if you set one up"),
    )

    const val ONE_PAYMENT = "One payment. No subscription."
    const val KEEP_PRO = "Keep Pro"
    const val STAY_FREE = "Stay free"

    /** All of it, for the tests. */
    val ALL: List<String> = listOf(ENDS_TOMORROW, FREE_NOW, STILL_HERE, STOPS_TOMORROW, STOPPED, STAYS_TITLE, ONE_PAYMENT, KEEP_PRO, STAY_FREE) +
        (STOPS + STAYS).flatMap { listOfNotNull(it.text, it.detail) }
}

/**
 * The page the day before the trial ends, and, with [ended], the one behind the card's "See what changed". Keep Pro
 * opens the Pro page over it, and Back from there returns here. Bought meanwhile, it has nothing left to say and goes.
 */
@Composable
internal fun TrialPage(ended: Boolean, onDone: () -> Unit) {
    if (!emberUi()) return
    var getPro by remember { mutableStateOf(false) }
    val owned = proView().status is ProStatus.Pro
    EmberFullPage(onClosed = onDone) { close ->
        LaunchedEffect(owned, getPro) { if (owned && !getPro) close() }
        if (getPro) ProSheet(if (ended) ProReason.TrialEnded else ProReason.None) { getPro = false }
        val c = Ember.colors
        FullPageColumn(
            title = "",
            onClose = close,
            picture = { Cat(CatPose.Mood(CatMood.HELLO), Modifier.padding(top = 8.dp).size(72.dp)) },
            actions = {
                PrimaryAction(if (ended) GET_PRO else TrialText.KEEP_PRO, { getPro = true })
                QuietAction(TrialText.STAY_FREE, close, Modifier.fillMaxWidth())
            },
        ) {
            // One line on an ordinary phone, and close rows, so that what stays is seen with what stops.
            Text(
                if (ended) TrialText.FREE_NOW else TrialText.ENDS_TOMORROW,
                style = Ember.type.headline.copy(fontSize = 23.sp, lineHeight = 28.sp, lineBreak = LineBreak.Heading),
                color = c.textPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().semantics { heading() },
            )
            TrialList(if (ended) TrialText.STOPPED else TrialText.STOPS_TOMORROW, TrialText.STOPS, stays = false, Modifier.padding(top = 12.dp))
            TrialList(TrialText.STAYS_TITLE, TrialText.STAYS, stays = true, Modifier.padding(top = 14.dp))
            Text(TrialText.ONE_PAYMENT, style = Ember.type.help, color = c.textSecondary, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
        }
    }
}

@Composable
private fun TrialList(title: String, lines: List<TrialLine>, stays: Boolean, modifier: Modifier) {
    val c = Ember.colors
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = Ember.type.sectionLabel, color = c.textSecondary, modifier = Modifier.semantics { heading() })
        for (line in lines) {
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(
                    if (stays) VaultIcons.Check else VaultIcons.Close,
                    contentDescription = null,
                    tint = if (stays) c.success else c.textTertiary,
                    modifier = Modifier.size(22.dp),
                )
                Column(Modifier.weight(1f)) {
                    Text(line.text, style = Ember.type.rowTitle, color = c.textPrimary)
                    line.detail?.let { Text(it, style = Ember.type.help, color = c.textSecondary) }
                }
            }
        }
    }
}

/**
 * "You are on the free plan now", once, on the first page opened after Pro ended (P36.11): the one card for the
 * trial's end and for what that turned off. It stays until it is answered or its page was read.
 */
@Composable
internal fun FreePlanCard(onSee: () -> Unit, onGotIt: () -> Unit, modifier: Modifier = Modifier) {
    MomentCard(TrialText.FREE_NOW, TrialText.STILL_HERE, modifier) {
        VaultTextButton(onClick = onSee) { Text(SEE_WHAT_CHANGED, color = Ember.colors.coralText) }
        VaultTextButton(onClick = onGotIt) { Text(PRO_GOT_IT, color = Ember.colors.textSecondary) }
    }
}

/** The one-time "You've hidden 25 things" card in the new look: the same words, moment and answers. */
@Composable
internal fun EmberValueCard(onSeePro: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val (title, body) = valueCardParts()
    MomentCard(title, body, modifier, onDismiss) {
        VaultTextButton(onClick = onSeePro) { Text(SEE_PRO, color = Ember.colors.coralText) }
        VaultTextButton(onClick = onDismiss) { Text(PRO_NOT_NOW, color = Ember.colors.textSecondary) }
    }
}

/** [VALUE_CARD_TEXT] in its two sentences. */
internal fun valueCardParts(): Pair<String, String> = VALUE_CARD_TEXT.substringBefore(". ") + "." to VALUE_CARD_TEXT.substringAfter(". ")

/** A card that says one thing once: a title, a line, and its answers as words. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MomentCard(title: String, body: String, modifier: Modifier = Modifier, onClose: (() -> Unit)? = null, answers: @Composable () -> Unit) {
    val c = Ember.colors
    Box(modifier.fillMaxWidth().background(c.surface1, EmberShapes.Lg)) {
        Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 4.dp)) {
            Text(
                title,
                style = Ember.type.listTitle.copy(fontWeight = FontWeight.Bold),
                color = c.textPrimary,
                modifier = Modifier.padding(end = if (onClose != null) 32.dp else 0.dp).semantics { heading() },
            )
            Text(body, style = Ember.type.meta, color = c.textSecondary, modifier = Modifier.padding(top = 4.dp))
            // The words start at the card's own edge, whatever the buttons' inner padding.
            FlowRow(Modifier.bleed(12.dp).padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { answers() }
        }
        if (onClose != null) VaultIconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd)) {
            Icon(VaultIcons.Close, contentDescription = "Dismiss", tint = c.textSecondary, modifier = Modifier.size(20.dp))
        }
    }
}
