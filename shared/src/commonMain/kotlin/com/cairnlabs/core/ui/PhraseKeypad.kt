package com.cairnlabs.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Button
import com.cairnlabs.core.ui.theme.VaultIcons
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cairnlabs.core.setup.PhraseEntry
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ripple
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.emberFloating
import com.cairnlabs.core.ui.ember.emberUi

/**
 * The app's own keypad for typing recovery words (P5.2, spec §14): no
 * keyboard app ever sees them. Letters that start no word are greyed out, and
 * up to four matching words are offered; tapping one calls [onWord] with the
 * wordlist's own `String` and clears what was typed. P5.3 and P10.2 reuse it.
 *
 * What has been typed so far is drawn on screen, which puts those letters in
 * the view system's text. Spec §14 accepts that for anything shown.
 */
@Composable
fun PhraseKeypad(
    entry: PhraseEntry,
    onWord: (String) -> Unit,
    /** Whether the delete key is on, and its tap: it also reopens words already accepted ([com.cairnlabs.core.setup.PhraseSlots]). */
    canDelete: Boolean,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    /** False while the words are being checked (F28): taps do nothing, and the keys look as they did. */
    acceptsInput: Boolean = true,
) {
    entry.typed // read, so typing redraws (the letters themselves show in the highlighted slot, P27.3)
    val possible = entry.possibleNextLetters()
    val suggestions = entry.suggestions()
    val haptic = LocalHapticFeedback.current

    Column(modifier = modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            Modifier.fillMaxWidth().height(44.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // P27.3: when the letters spell a whole word it is the first chip, filled and ticked (the list is sorted,
            // so [PhraseEntry.suggestions] already puts it first); the others are outlined.
            val exact = entry.exactMatch()
            for (word in suggestions) {
                val take = onClick@{
                    if (!acceptsInput) return@onClick
                    haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                    entry.clear()
                    onWord(word)
                }
                if (emberUi()) {
                    EmberWordChip(word, exact = word == exact, onClick = take)
                } else if (word == exact) {
                    Button(
                        onClick = take,
                        shapes = ButtonDefaults.shapes(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        contentPadding = ButtonDefaults.ExtraSmallContentPadding,
                    ) {
                        Icon(VaultIcons.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(word, fontSize = 15.sp)
                    }
                } else {
                    OutlinedButton(
                        onClick = take,
                        shapes = ButtonDefaults.shapes(),
                        contentPadding = ButtonDefaults.ExtraSmallContentPadding,
                    ) { Text(word, fontSize = 15.sp) }
                }
            }
        }
        for (row in ROWS) {
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (c in row) {
                    LetterKey(c.toString(), enabled = c in possible, modifier = Modifier.weight(1f)) {
                        if (!acceptsInput) return@LetterKey
                        haptic.performHapticFeedback(HapticFeedbackType.KeyboardTap)
                        if (entry.append(c)) {
                            // P27.3: the letters are a whole word and no other word starts with them: take it, as a tap on its chip.
                            entry.autoAcceptable()?.let { word ->
                                haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                                entry.clear()
                                onWord(word)
                            }
                        }
                    }
                }
                if (row == ROWS.last()) {
                    LetterKey("⌫", enabled = canDelete, modifier = Modifier.weight(1.5f), description = "Delete") {
                        if (!acceptsInput) return@LetterKey
                        haptic.performHapticFeedback(HapticFeedbackType.KeyboardTap)
                        onDelete()
                    }
                }
            }
        }
    }
}

private val ROWS = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")

@Composable
private fun LetterKey(label: String, enabled: Boolean, modifier: Modifier, description: String? = null, onClick: () -> Unit) {
    if (emberUi()) {
        EmberLetterKey(label, enabled, modifier, description, onClick)
        return
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = modifier.height(48.dp).then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                modifier = if (description != null) Modifier.clearAndSetSemantics { } else Modifier,
                text = label,
                fontSize = 18.sp,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f),
            )
        }
    }
}

/** The ink of an Ember press: white or black at 8%. A ripple only: the keys never change size or shape. */
@Composable
private fun emberInk(): Color = (if (Ember.colors.isDark) Color.White else Color.Black).copy(alpha = 0.08f)

/**
 * Ember's word chip (Android): a pill, the whole word in the inverse fill with a tick, the others outlined. No press
 * scale or shape change: nothing here moves for what is typed.
 */
@Composable
private fun EmberWordChip(word: String, exact: Boolean, onClick: () -> Unit) {
    val c = Ember.colors
    val content = if (exact) c.onInverse else c.textPrimary
    Row(
        Modifier.height(36.dp)
            .clip(CircleShape)
            .then(if (exact) Modifier.background(c.inverse, CircleShape) else Modifier.border(1.dp, c.outline, CircleShape))
            .clickable(remember { MutableInteractionSource() }, ripple(color = emberInk()), role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (exact) {
            Icon(VaultIcons.Check, contentDescription = null, tint = content, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(word, color = content, style = Ember.type.label.copy(fontWeight = FontWeight.Medium))
    }
}

/** Ember's letter key (Android): raised chrome in an 8 dp corner, the letter in the text colour, greyed when it starts no word. */
@Composable
private fun EmberLetterKey(label: String, enabled: Boolean, modifier: Modifier, description: String?, onClick: () -> Unit) {
    val c = Ember.colors
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier.height(48.dp)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .emberFloating(shape, if (enabled) c.chromeRaised else c.surface2)
            .clip(shape)
            .clickable(remember { MutableInteractionSource() }, ripple(color = emberInk()), enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            modifier = if (description != null) Modifier.clearAndSetSemantics { } else Modifier,
            text = label,
            fontSize = 18.sp,
            color = if (enabled) c.textPrimary else c.textDisabled,
        )
    }
}
