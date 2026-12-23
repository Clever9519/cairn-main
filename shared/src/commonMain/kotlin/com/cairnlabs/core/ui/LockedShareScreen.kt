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
                    Text(LockedShareModel.progress(model.processed, model.total), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(12.dp))
                    QuietAction("Stop", model::stop)
                }
                model.finished -> {
                    val trouble = model.failed > 0 || model.locationNotRemoved > 0 || model.notTried > 0 || model.noSpace > 0
                    HeroIcon(if (trouble) VaultIcons.Warning else VaultIcons.CheckCircle, tone = if (trouble) Tone.WARN else Tone.OK)
                    Spacer(Modifier.height(20.dp))
                    Text(model.summary(), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(24.dp))
                    PrimaryAction("Done", model::done)
                }
                else -> {
                    val count = incoming.items.size
                    HeroIcon(VaultIcons.AddPhotoAlternate)
                    Spacer(Modifier.height(20.dp))
                    Text(IncomingShare.question(count), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        listOfNotNull(
                            IncomingShare.capNote(incoming.sent),
                            if (model.canSave) LockedShareModel.promise(count) else LockedShareModel.noSave(count),
                        ).joinToString("\n\n"),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(28.dp))
                    // Phase 11 §6.1: once Pro has ended there is no Save, and Unlock first is the main button.
                    if (model.canSave) {
                        // Review M1: where the button is, so a covered tap on it can be dropped; forgotten when it goes.
                        DisposableEffect(model) { onDispose { model.saveButtonBounds = null } }
                        PrimaryAction(
                            LockedShareModel.SAVE,
                            model::save,
                            modifier = Modifier.onGloballyPositioned { c ->
                                val r = c.boundsInWindow()
                                model.saveButtonBounds = floatArrayOf(r.left, r.top, r.right, r.bottom)
                            },
                        )
                        if (model.obscuredTap) {
                            Spacer(Modifier.height(8.dp))
                            Text(LockedShareModel.OBSCURED, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                        }
                        Spacer(Modifier.height(8.dp))
                        TonalAction(LockedShareModel.UNLOCK_FIRST, model::unlockFirst)
                    } else {
                        PrimaryAction(LockedShareModel.UNLOCK_FIRST, model::unlockFirst)
                    }
                    Spacer(Modifier.height(4.dp))
                    QuietAction("Cancel", model::cancel)
                }
            }
        }
    }
}
