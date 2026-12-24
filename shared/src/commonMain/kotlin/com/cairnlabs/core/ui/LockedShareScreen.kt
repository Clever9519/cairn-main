package com.cairnlabs.core.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.imports.IncomingShare
import com.cairnlabs.core.imports.LockedShareModel
import com.cairnlabs.core.ui.theme.VaultIcons
import androidx.compose.ui.graphics.vector.ImageVector
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberTint
import com.cairnlabs.core.ui.ember.EmberTintCircle
import com.cairnlabs.core.ui.ember.emberUi

/**
 * P21.4: no board for this screen; it is built from the B2 pieces (a hero tile, the gradient Save, a tonal Unlock
 * first, a quiet Cancel, the progress ring).
 *
 * Another app's share while the vault is locked (P17.3): the question (Save to vault, Unlock first, Cancel), the
 * progress, then the summary. Shown in place of the unlock screen; it shows only the count of what was shared,
 * never anything already in the vault. In `Main`'s window, so under its `FLAG_SECURE` (rule 4).
 */
@Composable
internal fun LockedShareScreen(model: LockedShareModel, incoming: IncomingShare, modifier: Modifier) {
    // Ember (Android only): the intro page (components.md 32): a tint circle, a serif question, the body in secondary,
    // then full-width pills, the one primary first. The same steps, buttons and checks as before.
    val ember = emberUi()
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Column(Modifier.widthIn(max = 480.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            when {
                model.running -> {
                    val target = if (model.total > 0) model.processed.toFloat() / model.total else 0f
                    val progress by animateFloatAsState(target, VaultMotion.progress(), label = "lockedShare")
                    ProgressRing({ progress }, label = "${model.processed}/${model.total}")
                    Spacer(Modifier.height(20.dp))
                    Text(LockedShareModel.progress(model.processed, model.total), style = if (ember) Ember.type.screenTitle else MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(12.dp))
                    QuietAction("Stop", model::stop)
                }
                model.finished -> {
                    val trouble = model.failed > 0 || model.locationNotRemoved > 0 || model.notTried > 0 || model.noSpace > 0
                    if (ember) {
                        ShareMark(if (trouble) VaultIcons.Warning else VaultIcons.CheckCircle, if (trouble) Ember.colors.tints.amber else Ember.colors.tints.green)
                    } else {
                        HeroIcon(if (trouble) VaultIcons.Warning else VaultIcons.CheckCircle, tone = if (trouble) Tone.WARN else Tone.OK)
                    }
                    Spacer(Modifier.height(20.dp))
                    Text(model.summary(), style = if (ember) Ember.type.listTitle else MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(24.dp))
                    PrimaryAction("Done", model::done, if (ember) Modifier.fillMaxWidth() else Modifier)
                }
                else -> {
                    val count = incoming.items.size
                    if (ember) ShareMark(VaultIcons.AddPhotoAlternate, Ember.colors.tints.coral) else HeroIcon(VaultIcons.AddPhotoAlternate)
                    Spacer(Modifier.height(if (ember) 24.dp else 20.dp))
                    Text(IncomingShare.question(count), style = if (ember) Ember.type.headline else MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        listOfNotNull(
                            IncomingShare.capNote(incoming.sent),
                            if (model.canSave) LockedShareModel.promise(count) else LockedShareModel.noSave(count),
                        ).joinToString("\n\n"),
                        style = if (ember) Ember.type.body else MaterialTheme.typography.bodyMedium,
                        color = if (ember) Ember.colors.textSecondary else MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(if (ember) 32.dp else 28.dp))
                    // Phase 11 §6.1: once Pro has ended there is no Save, and Unlock first is the main button.
                    if (model.canSave) {
                        // Review M1: where the button is, so a covered tap on it can be dropped; forgotten when it goes.
                        DisposableEffect(model) { onDispose { model.saveButtonBounds = null } }
                        PrimaryAction(
                            LockedShareModel.SAVE,
                            model::save,
                            modifier = (if (ember) Modifier.fillMaxWidth() else Modifier).onGloballyPositioned { c ->
                                val r = c.boundsInWindow()
                                model.saveButtonBounds = floatArrayOf(r.left, r.top, r.right, r.bottom)
                            },
                        )
                        if (model.obscuredTap) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                LockedShareModel.OBSCURED,
                                style = if (ember) Ember.type.help else MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                textAlign = TextAlign.Center,
                            )
                        }
                        Spacer(Modifier.height(if (ember) 12.dp else 8.dp))
                        TonalAction(LockedShareModel.UNLOCK_FIRST, model::unlockFirst, if (ember) Modifier.fillMaxWidth() else Modifier)
                    } else {
                        PrimaryAction(LockedShareModel.UNLOCK_FIRST, model::unlockFirst, if (ember) Modifier.fillMaxWidth() else Modifier)
                    }
                    Spacer(Modifier.height(4.dp))
                    QuietAction("Cancel", model::cancel)
                }
            }
        }
    }
}

/** Ember: the page's mark, a 64 dp tint circle (adapting.md "Empty states", components.md 32). */
@Composable
private fun ShareMark(icon: ImageVector, tint: EmberTint) {
    EmberTintCircle(icon, tint, size = 64.dp)
}
