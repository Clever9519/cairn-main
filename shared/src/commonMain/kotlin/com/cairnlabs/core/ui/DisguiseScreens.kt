package com.cairnlabs.core.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.protection.Disguise
import com.cairnlabs.core.protection.DisguiseArt
import com.cairnlabs.core.protection.DisguiseControl
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.emberClickable
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.pressScale

/**
 * A preview of one launcher look (P15.4): the icon on the same 108-unit canvas the launcher draws it on,
 * masked to a rounded square, drawn from [DisguiseArt]: the cat for the app's own, a line drawing for a disguise.
 * Decorative: the card that holds it carries the words.
 */
@Composable
internal fun DisguiseIcon(disguise: Disguise, size: Dp, modifier: Modifier = Modifier) {
    val art = DisguiseArt.of(disguise)
    Box(modifier.size(size).clip(RoundedCornerShape(size * 0.3f)).clearAndSetSemantics { }) {
        if (art == null) {
            CatIcon(size)
        } else {
            val strokes = remember(art) { art.strokes.map(::path) }
            val fills = remember(art) { art.fills.map(::path) }
            Canvas(Modifier.size(size)) {
                drawRect(Color(art.background))
                val ink = Color(DisguiseArt.INK)
                val k = this.size.width / DisguiseArt.CANVAS
                withTransform({ scale(k, k, pivot = Offset.Zero) }) {
                    val style = Stroke(DisguiseArt.STROKE, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    strokes.forEach { drawPath(it, ink, style = style) }
                    fills.forEach { drawPath(it, ink, style = Fill) }
                }
            }
        }
    }
}

/** The app's own launcher icon: [DisguiseArt.Cat] on the Ember gradient. */
@Composable
private fun CatIcon(size: Dp) {
    val cat = DisguiseArt.Cat
    val ears = remember { cat.ears.map(::path) }
    val head = remember { path(cat.HEAD) }
    val eyes = remember { cat.eyes.map(::path) }
    val pupils = remember { cat.pupils.map(::path) }
    val glints = remember { cat.glints.map(::path) }
    Canvas(Modifier.size(size)) {
        drawRect(Brush.linearGradient(listOf(Color(cat.BACKGROUND_START), Color(cat.BACKGROUND_END))))
        val fur = Color(cat.FUR)
        val eyeColors = listOf(Color(cat.EYE_CENTRE), Color(cat.EYE_EDGE))
        val k = this.size.width / DisguiseArt.CANVAS
        withTransform({ scale(k, k, pivot = Offset.Zero) }) {
            ears.forEach {
                drawPath(it, fur, style = Fill)
                drawPath(it, fur, style = Stroke(cat.EAR_STROKE, join = StrokeJoin.Round))
            }
            drawPath(head, fur)
            eyes.forEachIndexed { i, eye ->
                val (x, y) = cat.eyeCentres[i]
                drawPath(eye, Brush.radialGradient(eyeColors, center = Offset(x, y), radius = cat.EYE_GRADIENT_RADIUS))
            }
            pupils.forEach { drawPath(it, fur) }
            glints.forEach { drawPath(it, Color(cat.GLINT)) }
        }
    }
}

private fun path(data: String): Path = PathParser().parsePathString(data).toPath()

/** The page's main button: what a tap would switch to, or that the picked look is the one on now. */
internal fun disguiseApplyLabel(picked: Disguise, current: Disguise, label: (Disguise) -> String): String =
    DISGUISE_USE_THIS

/** The question before a switch (Privacy board). */
internal fun disguiseConfirmTitle(label: String): String = "Change to $label?"

/** Phase 11 §1.3, §6.1: choosing a disguise needs Pro; the app's own icon and name can always be had back. */
internal fun disguiseNeedsPro(picked: Disguise, allows: Boolean): Boolean = picked != Disguise.atInstall && !allows

internal const val DISGUISE_CONFIRM = "Change and close"

/** P26.4 (M4): the button's one label; it is off until another card is picked, and the current card says "On now". */
internal const val DISGUISE_USE_THIS = "Use this icon"
internal const val DISGUISE_LIMITS_TITLE = "What it can't hide"

/**
 * Settings, Privacy and disguise, "App icon and name" (P15.4, plan D7, D8; Privacy board, P21.8b): the four looks
 * (Cairn, Notes, Tools, Files) as cards with their icon and name, the one on now marked; a tap picks one, and
 * **Use …** asks before it switches, through [control]. Then what a disguise can't hide. The same page in every area
 * (THREAT_MODEL T5), since the choice belongs to the install.
 */
@Composable
fun DisguisePage(
    control: DisguiseControl,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** Pro or the trial (Phase 11): without it a disguise cannot be chosen. The one on stays. */
    allowsDisguise: () -> Boolean = { true },
) {
    var needsPro by remember { mutableStateOf(false) }
    if (needsPro) ProSheet(ProReason.Feature(com.cairnlabs.core.pro.ProFeature.DISGUISE)) { needsPro = false }
    var current by remember { mutableStateOf(control.current()) }
    var picked by remember { mutableStateOf(current) }
    // Nothing is switched before the answer: Android ends a task whose launcher entry is turned off, so switching
    // first closed the app before the notice could be read (S25, 2026-11-22).
    var asking by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    StepColumn(modifier) {
        Column(Modifier.fillMaxWidth().arrive()) {
            // P26.4 (M4): the same ← header as every pushed page.
            FlowHeader(Disguise.PAGE_TITLE, onBack, back = true)
            Body(Disguise.PAGE_INTRO)
            if (failed) {
                NoticeCard(Disguise.FAILED, tone = Tone.ERROR, onDismiss = { failed = false }, modifier = Modifier.padding(bottom = 12.dp))
            }
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (pair in Disguise.entries.chunked(2)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        for (choice in pair) {
                            DisguiseCard(
                                choice = choice,
                                label = control.label(choice),
                                picked = choice == picked,
                                isCurrent = choice == current,
                                modifier = Modifier.weight(1f),
                            ) { picked = choice }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            PrimaryAction(disguiseApplyLabel(picked, current, control::label), { if (disguiseNeedsPro(picked, allowsDisguise())) needsPro = true else asking = true }, enabled = picked != current)
            GroupLabel(DISGUISE_LIMITS_TITLE)
            val ember = emberUi()
            Surface(
                // Ember: a surface1 card with 16 dp corners.
                color = if (ember) Ember.colors.surface1 else scheme.surfaceContainer,
                shape = if (ember) EmberShapes.Md else MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (limit in Disguise.LIMITS) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("•", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                            Text(limit, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                        }
                    }
                }
            }
            for (note in listOf(Disguise.SHORTCUT_NOTE, Disguise.NAME_NOTE)) {
                Text(
                    note,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 10.dp),
                )
            }
        }
    }
    if (asking) {
        val choice = picked
        // Not dismissable by a tap outside: the answer switches and closes, Cancel changes nothing.
        VaultDialog(
            title = disguiseConfirmTitle(control.label(choice)),
            onDismiss = { asking = false },
            confirm = DialogAction(
                DISGUISE_CONFIRM,
                {
                    asking = false
                    val ok = control.set(choice)
                    // What the phone says is on now, not what was asked for.
                    current = control.current()
                    picked = current
                    failed = !ok
                    if (ok && choice == current) control.closeApp()
                },
                DialogStyle.FILLED,
            ),
            dismiss = DialogAction("Cancel", { asking = false }),
            text = "${Disguise.CLOSE_NOTICE} ${Disguise.SHORTCUT_NOTE}",
            icon = VaultIcons.Image,
            dismissable = false,
        )
    }
}

@Composable
private fun DisguiseCard(choice: Disguise, label: String, picked: Boolean, isCurrent: Boolean, modifier: Modifier, onClick: () -> Unit) {
    if (emberUi()) {
        EmberDisguiseCard(choice, label, picked, isCurrent, modifier, onClick)
        return
    }
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = scheme.surfaceContainer,
        border = androidx.compose.foundation.BorderStroke(if (picked) 2.dp else 1.dp, if (picked) scheme.primary else scheme.outlineVariant),
        modifier = modifier.pressScale().semantics(mergeDescendants = true) {
            role = Role.RadioButton
            selected = picked
        },
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            DisguiseIcon(choice, 56.dp)
            Spacer(Modifier.height(10.dp))
            Text(label, style = MaterialTheme.typography.titleSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            // P26.1 (L10): no "Three sliders." under the icon, which shows it already.
            if (isCurrent) {
                Text(
                    "On now",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.primary,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
    }
}

/**
 * Ember's icon choice (skill 31's cards): a surface1 tile with 16 dp corners, a 1 dp outline, and a 2 dp ring in the
 * text colour on the chosen one, which moves in 150 ms. The same icon art, label, radio semantics and tap as before.
 */
@Composable
private fun EmberDisguiseCard(choice: Disguise, label: String, picked: Boolean, isCurrent: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = Ember.colors
    val ring by androidx.compose.animation.core.animateDpAsState(if (picked) 2.dp else 1.dp, EmberMotion.quick(), label = "disguiseRing")
    val ringColor by androidx.compose.animation.animateColorAsState(if (picked) c.textPrimary else c.outline, EmberMotion.quick(), label = "disguiseRingColor")
    Column(
        modifier
            .clip(EmberShapes.Md)
            .background(c.surface1)
            .border(ring, ringColor, EmberShapes.Md)
            .emberClickable(EmberShapes.Md, 0.97f, role = null, onClick = onClick)
            .semantics(mergeDescendants = true) {
                role = Role.RadioButton
                selected = picked
            }
            .padding(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        DisguiseIcon(choice, 56.dp)
        Spacer(Modifier.height(10.dp))
        Text(label, style = Ember.type.rowTitle, color = c.textPrimary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (isCurrent) {
            Text(
                "On now",
                style = Ember.type.help,
                color = c.textSecondary,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}
