package com.cairnlabs.core.ui.ember

import androidx.compose.animation.animateContentSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.ui.theme.VaultIcons

/*
 * Ember's core components (the ember-ui skill, references/components.md), adapted to Cairn:
 * the app's own icons (no new icon library), no androidx.activity (shared code), and press feedback
 * that never runs on the keys that type a secret (those keep no motion; DESIGN.md principle 4).
 *
 * Screens reach these only inside an `if (emberUi())` branch, so the old look is untouched elsewhere.
 */

// ---- Basics ----------------------------------------------------------------

/** Floating chrome: a hairline on dark, a soft shadow and a hairline on light (nav track, raised buttons). */
@Composable
fun Modifier.emberFloating(shape: Shape, fill: Color = Ember.colors.chromeRaised): Modifier {
    val c = Ember.colors
    val base = if (c.chromeShadow) shadow(6.dp, shape, ambientColor = Color.Black.copy(alpha = 0.10f), spotColor = Color.Black.copy(alpha = 0.10f)) else this
    return base.background(fill, shape).border(1.dp, c.hairline, shape)
}

/**
 * Ember's press: down to [pressed] in 120 ms on the Standard curve, back with a light spring.
 * It only watches the touch, so it sits on anything that handles its own click.
 */
@Composable
fun Modifier.emberPress(enabled: Boolean = true, pressed: Float = EmberMotion.PressedScale): Modifier {
    var down by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        if (down && enabled) pressed else 1f,
        if (down) EmberMotion.pressDown() else EmberMotion.springPress(),
        label = "emberPress",
    )
    return pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            down = true
            try {
                waitForUpOrCancellation(PointerEventPass.Initial)
            } finally {
                down = false
            }
        }
    }.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/** Clickable with Ember's press: scale 0.96 and a bounded 8% ripple. */
@Composable
fun Modifier.emberClickable(
    shape: Shape,
    pressed: Float = EmberMotion.PressedScale,
    enabled: Boolean = true,
    role: Role? = Role.Button,
    onClick: () -> Unit,
): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val ink = (if (Ember.colors.isDark) Color.White else Color.Black).copy(alpha = 0.08f)
    return emberPress(enabled, pressed)
        .clip(shape)
        .clickable(interaction, ripple(color = ink), enabled = enabled, role = role, onClick = onClick)
}

/** A 48 dp raised round button for floating chrome (over photos, the camera, a header cluster). */
@Composable
fun EmberCircleButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fill: Color = Ember.colors.chromeRaised,
    tint: Color = Ember.colors.textPrimary,
) {
    Box(
        modifier
            .size(48.dp)
            .emberFloating(CircleShape, fill)
            .emberClickable(CircleShape, enabled = enabled, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = if (enabled) tint else Ember.colors.textDisabled, modifier = Modifier.size(24.dp)) }
}

/** An 8 dp coral dot: something new. */
@Composable
fun EmberDot(modifier: Modifier = Modifier, size: Dp = 8.dp) {
    Box(modifier.size(size).background(Ember.colors.unread, CircleShape))
}

// ---- Titles ------------------------------------------------------------------

/** A tab's page title: 28 sp, left aligned at the 16 dp keyline. */
@Composable
fun EmberPageTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = Ember.type.pageTitle, color = Ember.colors.textPrimary, modifier = modifier.padding(horizontal = 16.dp))
}

/** A section title with an optional count beside it ("Albums 12"). */
@Composable
fun EmberSectionTitle(title: String, modifier: Modifier = Modifier, count: Int? = null) {
    val c = Ember.colors
    Row(modifier.padding(start = 16.dp, top = 24.dp, bottom = 12.dp), verticalAlignment = Alignment.Bottom) {
        Text(title, style = Ember.type.sectionTitle, color = c.textPrimary)
        if (count != null) {
            Spacer(Modifier.width(6.dp))
            Text(count.toString(), style = Ember.type.count, color = c.textTertiary, modifier = Modifier.padding(bottom = 1.dp))
        }
    }
}

/** The quiet label above a settings group: 15 sp, sentence case. */
@Composable
fun EmberSectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = Ember.type.sectionLabel, color = Ember.colors.textLabel, modifier = modifier.padding(start = 32.dp, end = 32.dp, top = 24.dp, bottom = 12.dp))
}

// ---- Grouped list -------------------------------------------------------------

enum class GroupPos { Single, First, Middle, Last }

/** Rows of one group: 16 dp outer corners, 4 dp between rows (components.md "Grouped list"). */
fun groupShape(pos: GroupPos, outer: Dp = 16.dp, inner: Dp = 4.dp): Shape = when (pos) {
    GroupPos.Single -> RoundedCornerShape(outer)
    GroupPos.First -> RoundedCornerShape(outer, outer, inner, inner)
    GroupPos.Middle -> RoundedCornerShape(inner)
    GroupPos.Last -> RoundedCornerShape(inner, inner, outer, outer)
}

fun groupPos(index: Int, count: Int): GroupPos = when {
    count <= 1 -> GroupPos.Single
    index == 0 -> GroupPos.First
    index == count - 1 -> GroupPos.Last
    else -> GroupPos.Middle
}

/** The gap between rows of a grouped list. */
val EmberGroupGap = 2.dp

/** One row of a grouped list (files, recordings, notes). Stack with `Arrangement.spacedBy(EmberGroupGap)`. */
@Composable
fun EmberGroupedRow(
    title: String,
    pos: GroupPos,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    subtitle: String? = null,
    selected: Boolean = false,
    trailing: (@Composable () -> Unit)? = { EmberChevron() },
) {
    val c = Ember.colors
    val shape = groupShape(pos)
    val fill by animateColorAsState(if (selected) c.surface4 else c.surface2, EmberMotion.quick(), label = "rowFill")
    Row(
        modifier
            .fillMaxWidth()
            .background(fill, shape)
            .emberClickable(shape, 0.98f, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = Ember.type.listTitle, color = c.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = Ember.type.meta, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
    }
}

/** The quiet chevron at a row's end: it opens something inside the app. */
@Composable
fun EmberChevron(modifier: Modifier = Modifier) {
    Icon(VaultIcons.ChevronRight, null, tint = Ember.colors.textTertiary, modifier = modifier.size(20.dp))
}

/** A 32 dp tinted tile at a row's start: the kind of thing the row is. */
@Composable
fun EmberTile(icon: ImageVector, tint: EmberTint, modifier: Modifier = Modifier, size: Dp = 32.dp) {
    Box(modifier.size(size).background(tint.container, EmberShapes.Xs), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = tint.content, modifier = Modifier.size(size * 0.56f))
    }
}

/** A 40 dp tinted circle: the round form of [EmberTile] (recordings, people, empty states). */
@Composable
fun EmberTintCircle(icon: ImageVector, tint: EmberTint, modifier: Modifier = Modifier, size: Dp = 40.dp) {
    Box(modifier.size(size).background(tint.container, CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = tint.content, modifier = Modifier.size(size * 0.5f))
    }
}

// ---- Settings ------------------------------------------------------------------

/** What sits at the end of a settings row. The glyph says what a tap does. */
sealed interface EmberTrailing {
    data object Chevron : EmberTrailing
    data class Value(val text: String, val chevron: Boolean = true) : EmberTrailing
    data class Toggle(val checked: Boolean) : EmberTrailing
    data object Check : EmberTrailing
    data object None : EmberTrailing
}

/** A settings card: surface1, 16 dp corners, rows split by 1 dp lines in the canvas colour. */
@Composable
fun EmberSettingsGroup(
    label: String?,
    modifier: Modifier = Modifier,
    footer: String? = null,
    rows: @Composable () -> Unit,
) {
    val c = Ember.colors
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        if (label != null) Text(label, style = Ember.type.sectionLabel, color = c.textLabel, modifier = Modifier.padding(start = 16.dp, top = 24.dp, bottom = 12.dp))
        Column(Modifier.fillMaxWidth().clip(EmberShapes.Md).background(c.surface1)) { rows() }
        if (footer != null) Text(footer, style = Ember.type.help, color = c.textTertiary, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp))
    }
}

/** The line between two rows of a settings card. */
@Composable
fun EmberGroupDivider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Ember.colors.bg))
}

/**
 * A settings row: 22 dp icon, title, optional help, trailing glyph. The whole row is the target;
 * a toggle row toggles from anywhere on it, with one haptic tick per change.
 */
@Composable
fun EmberSettingsRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    help: String? = null,
    trailing: EmberTrailing = EmberTrailing.Chevron,
    enabled: Boolean = true,
    danger: Boolean = false,
    titleColor: Color? = null,
) {
    val c = Ember.colors
    val haptic = LocalHapticFeedback.current
    val rowMod = if (trailing is EmberTrailing.Toggle) {
        Modifier.toggleable(value = trailing.checked, enabled = enabled, role = Role.Switch, onValueChange = { on ->
            haptic.performHapticFeedback(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
            onClick()
        })
    } else {
        Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    }
    val tint = when {
        !enabled -> c.textDisabled
        danger -> c.danger
        titleColor != null -> titleColor
        else -> c.textPrimary
    }
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).then(rowMod).padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = if (help == null) Alignment.CenterVertically else Alignment.Top,
    ) {
        if (icon != null) Box(Modifier.width(40.dp)) { Icon(icon, null, tint = if (danger) c.danger else tint, modifier = Modifier.size(22.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = Ember.type.rowTitle, color = tint)
            if (help != null) Text(help, style = Ember.type.help, color = if (enabled) c.textTertiary else c.textDisabled, modifier = Modifier.padding(top = 6.dp))
        }
        Spacer(Modifier.width(12.dp))
        when (trailing) {
            EmberTrailing.Chevron -> EmberChevron()
            is EmberTrailing.Value -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(trailing.text, style = Ember.type.meta, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp))
                if (trailing.chevron) EmberChevron()
            }
            is EmberTrailing.Toggle -> EmberSwitch(trailing.checked, enabled = enabled)
            EmberTrailing.Check -> Icon(VaultIcons.Check, "Selected", tint = c.textPrimary, modifier = Modifier.size(22.dp))
            EmberTrailing.None -> Unit
        }
    }
}

/** A choice in a selection sheet: the chosen one takes coral text and a check. No radio buttons. */
@Composable
fun EmberOptionRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    icon: ImageVector? = null,
) {
    val c = Ember.colors
    val tint by animateColorAsState(if (selected) c.link else c.textPrimary, EmberMotion.quick(), label = "optionTint")
    Row(
        modifier.fillMaxWidth().clickable(role = Role.RadioButton, onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = tint, modifier = Modifier.padding(top = 2.dp).size(22.dp))
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = Ember.type.rowTitle, color = tint)
            if (description != null) Text(description, style = Ember.type.help, color = if (selected) c.link else c.textTertiary, maxLines = 3)
        }
        if (selected) Icon(VaultIcons.Check, "Selected", tint = c.link, modifier = Modifier.padding(start = 12.dp).size(22.dp))
    }
}

/**
 * Ember's toggle: a 52 x 32 track and a 24 dp thumb that slides on the indicator spring.
 * With [onCheckedChange] it is its own target (one haptic tick per change); without, it only shows a row's state.
 */
@Composable
fun EmberSwitch(
    checked: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onCheckedChange: ((Boolean) -> Unit)? = null,
) {
    val c = Ember.colors
    val haptic = LocalHapticFeedback.current
    val x by animateDpAsState(if (checked) 24.dp else 4.dp, EmberMotion.springIndicator(), label = "thumb")
    val track by animateColorAsState(if (checked) c.toggleOnTrack else c.toggleOffTrack, EmberMotion.quick(), label = "track")
    val thumb by animateColorAsState(if (checked) c.toggleOnThumb else c.toggleOffThumb, EmberMotion.quick(), label = "thumbColor")
    val target = if (onCheckedChange != null) {
        Modifier.toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = { on ->
            haptic.performHapticFeedback(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
            onCheckedChange(on)
        })
    } else Modifier
    Box(modifier.then(target).size(52.dp, 32.dp).graphicsLayer { alpha = if (enabled) 1f else 0.4f }) {
        Box(
            Modifier
                .size(52.dp, 32.dp)
                .background(track, CircleShape)
                .then(if (!checked) Modifier.border(1.5.dp, c.toggleOffEdge, CircleShape) else Modifier),
        )
        Box(
            Modifier
                .offset(x = x)
                .align(Alignment.CenterStart)
                .size(24.dp)
                .background(thumb, CircleShape)
                .then(if (!checked && !c.isDark) Modifier.border(1.dp, c.outline, CircleShape) else Modifier),
        )
    }
}

// ---- Buttons ----------------------------------------------------------------------

/** The screen's main action: a 52 dp pill in the inverse of the canvas (white on dark, black on light). */
@Composable
fun EmberPrimaryPill(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leading: ImageVector? = null,
) {
    val c = Ember.colors
    val fill by animateColorAsState(if (enabled) c.inverse else c.inverseDisabled, EmberMotion.quick(), label = "primaryFill")
    val text by animateColorAsState(if (enabled) c.onInverse else c.textDisabled, EmberMotion.quick(), label = "primaryText")
    Row(
        modifier
            .heightIn(min = 52.dp)
            .background(fill, CircleShape)
            .emberClickable(CircleShape, enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            Icon(leading, null, tint = text, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(label, style = Ember.type.label.copy(fontSize = Ember.type.body.fontSize), color = text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A second action: an outlined 52 dp pill. */
@Composable
fun EmberSecondaryPill(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leading: ImageVector? = null,
) {
    val c = Ember.colors
    val tint = if (enabled) c.textPrimary else c.textDisabled
    Row(
        modifier
            .heightIn(min = 52.dp)
            .background(if (c.isDark) Color.Transparent else c.surface1, CircleShape)
            .border(1.dp, c.outline, CircleShape)
            .emberClickable(CircleShape, enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            Icon(leading, null, tint = tint, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(label, style = Ember.type.label.copy(fontSize = Ember.type.body.fontSize), color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A destructive action: danger-coloured text, never an equal pill beside a safe action. */
@Composable
fun EmberDangerText(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = Ember.colors
    Box(
        modifier.heightIn(min = 48.dp).emberClickable(CircleShape, enabled = enabled, onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = Ember.type.label.copy(fontSize = Ember.type.body.fontSize), color = if (enabled) c.danger else c.textDisabled) }
}

/** A 44 dp outlined pill in a header or a card ("Done", "Change"). */
@Composable
fun EmberSmallPill(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = Ember.colors
    Box(
        modifier
            .heightIn(min = 44.dp)
            .background(if (c.isDark) Color.Transparent else c.surface1, CircleShape)
            .border(1.dp, c.outline, CircleShape)
            .emberClickable(CircleShape, enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = Ember.type.label, color = if (enabled) c.textPrimary else c.textDisabled) }
}

/** A filter tab or chip: a pill, filled in the indicator colour when chosen. */
@Composable
fun EmberFilterTab(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, leading: ImageVector? = null) {
    val c = Ember.colors
    val fill by animateColorAsState(if (selected) c.indicator else Color.Transparent, EmberMotion.quick(), label = "tabFill")
    val edge by animateColorAsState(if (selected) c.indicatorEdge else c.outline, EmberMotion.quick(), label = "tabEdge")
    Row(
        modifier
            .heightIn(min = 36.dp)
            .background(fill, CircleShape)
            .border(1.dp, edge, CircleShape)
            .emberClickable(CircleShape, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            Icon(leading, null, tint = c.textPrimary, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(label, style = Ember.type.meta, color = if (selected) c.textPrimary else c.textSecondary, maxLines = 1)
    }
}

// ---- Sheets, empty states, snackbars ---------------------------------------------

/** The 36 x 4 drag handle at the top of a sheet. */
@Composable
fun EmberSheetHandle(modifier: Modifier = Modifier) {
    Box(modifier.padding(top = 8.dp, bottom = 4.dp).size(36.dp, 4.dp).background(Ember.colors.handle, CircleShape))
}

/** A sheet's header: a centred title, an optional close button and an optional Done pill. */
@Composable
fun EmberSheetHeader(
    title: String,
    modifier: Modifier = Modifier,
    onClose: (() -> Unit)? = null,
    doneLabel: String? = null,
    onDone: (() -> Unit)? = null,
) {
    val c = Ember.colors
    Box(modifier.fillMaxWidth().height(64.dp).padding(horizontal = 12.dp)) {
        if (onClose != null) Box(
            Modifier.align(Alignment.CenterStart).size(48.dp).emberClickable(CircleShape, onClick = onClose).semantics { contentDescription = "Close" },
            contentAlignment = Alignment.Center,
        ) { Icon(VaultIcons.Close, null, tint = c.textPrimary, modifier = Modifier.size(24.dp)) }
        Text(title, style = Ember.type.screenTitle, color = c.textPrimary, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.Center).padding(horizontal = 56.dp))
        if (doneLabel != null && onDone != null) EmberSmallPill(doneLabel, onDone, Modifier.align(Alignment.CenterEnd))
    }
}

/**
 * An empty page: Cairn's own empty state, the cat and its floating icon as before the redesign (Owner,
 * 2026-12-20), with the page's words and action. Only the type and the action pills are Ember's.
 */
@Composable
fun EmberEmptyState(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    @Suppress("UNUSED_PARAMETER") tint: EmberTint = Ember.colors.tints.coral,
    pose: com.cairnlabs.core.ui.CatPose = com.cairnlabs.core.ui.CatPose.Mood(com.cairnlabs.core.ui.CatMood.HELLO),
    action: (@Composable () -> Unit)? = null,
) {
    com.cairnlabs.core.ui.EmptyState(
        pose,
        title,
        modifier,
        body = body,
        bubble = icon,
        rises = false,
        actions = action?.let { a -> { a() } },
    )
}

/** A snackbar: an inverse pill near the bottom with an optional action in coral text. */
@Composable
fun EmberSnackbar(message: String, modifier: Modifier = Modifier, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
    val c = Ember.colors
    Row(
        modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .background(c.inverse, CircleShape)
            .padding(start = 20.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(message, style = Ember.type.meta, color = c.onInverse, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(vertical = 12.dp))
        if (actionLabel != null && onAction != null) {
            Box(Modifier.heightIn(min = 44.dp).emberClickable(CircleShape, onClick = onAction).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text(actionLabel, style = Ember.type.label, color = if (c.isDark) c.coral else c.coralChip)
            }
        }
    }
}

/** A notice card: surface3, 16 dp corners, a coral or danger lead when it needs attention. */
@Composable
fun EmberBanner(
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    icon: ImageVector? = null,
    tone: Color = Ember.colors.textPrimary,
    action: (@Composable () -> Unit)? = null,
) {
    val c = Ember.colors
    Row(modifier.fillMaxWidth().clip(EmberShapes.Md).background(c.surface3).padding(16.dp), verticalAlignment = Alignment.Top) {
        if (icon != null) {
            Icon(icon, null, tint = tone, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = Ember.type.listTitle, color = c.textPrimary)
            if (body != null) Text(body, style = Ember.type.meta, color = c.textSecondary, modifier = Modifier.padding(top = 4.dp))
            if (action != null) Box(Modifier.padding(top = 12.dp)) { action() }
        }
    }
}

// ---- Appearance picker -------------------------------------------------------------

/** One card of the Light / Dark / System picker: a small drawing of the theme and its name. */
@Composable
fun EmberThemeCard(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, preview: @Composable () -> Unit) {
    val c = Ember.colors
    val border by animateDpAsState(if (selected) 2.dp else 1.dp, EmberMotion.quick(), label = "themeBorder")
    Column(
        modifier
            .clip(EmberShapes.Md)
            .border(border, if (selected) c.textPrimary else c.outline, EmberShapes.Md)
            .emberClickable(EmberShapes.Md, 0.97f, role = Role.RadioButton, onClick = onClick)
            .padding(8.dp),
    ) {
        Box(Modifier.fillMaxWidth().height(80.dp).clip(EmberShapes.Sm)) { preview() }
        Row(Modifier.padding(top = 8.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            // Three cards share the width: the name grows only so far, and never breaks in two.
            Box(Modifier.weight(1f)) {
                com.cairnlabs.core.ui.theme.CappedText(com.cairnlabs.core.ui.theme.BAR_FONT_SCALE) {
                    Text(label, style = Ember.type.meta, color = c.textPrimary, maxLines = 1)
                }
            }
            if (selected) Icon(VaultIcons.CheckCircleFilled, "Selected", tint = c.textPrimary, modifier = Modifier.size(18.dp))
        }
    }
}

/** A tiny drawing of a screen in [colors]: a bar, two rows and a nav pill. */
@Composable
fun EmberThemePreview(colors: EmberColors, modifier: Modifier = Modifier) {
    Column(modifier.background(colors.bg).padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(34.dp, 6.dp).background(colors.textPrimary, CircleShape))
        Box(Modifier.fillMaxWidth().height(12.dp).background(colors.surface2, EmberShapes.Xs))
        Box(Modifier.fillMaxWidth().height(12.dp).background(colors.surface2, EmberShapes.Xs))
        Box(Modifier.fillMaxWidth().height(14.dp).background(colors.chrome, CircleShape).border(1.dp, colors.hairline, CircleShape))
    }
}

/** A half-and-half drawing for System. */
@Composable
fun EmberSystemPreview(modifier: Modifier = Modifier) {
    Row(modifier) {
        EmberThemePreview(EmberLightColors, Modifier.weight(1f).fillMaxHeight())
        EmberThemePreview(EmberDarkColors, Modifier.weight(1f).fillMaxHeight())
    }
}

/**
 * The Appearance page (P36.8): Light, Dark and System cards, and Reduce motion. Draws nothing outside the
 * Android Ember app (no [LocalAppearance]), so iOS and the old look never show it.
 */
@Composable
fun EmberAppearanceSection(modifier: Modifier = Modifier) {
    val choice = LocalAppearance.current ?: return
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            EmberThemeCard("Light", choice.mode == ThemeMode.LIGHT, { choice.setMode(ThemeMode.LIGHT) }, Modifier.weight(1f)) {
                EmberThemePreview(EmberLightColors, Modifier.fillMaxSize())
            }
            EmberThemeCard("Dark", choice.mode == ThemeMode.DARK, { choice.setMode(ThemeMode.DARK) }, Modifier.weight(1f)) {
                EmberThemePreview(EmberDarkColors, Modifier.fillMaxSize())
            }
            EmberThemeCard("System", choice.mode == ThemeMode.SYSTEM, { choice.setMode(ThemeMode.SYSTEM) }, Modifier.weight(1f)) {
                EmberSystemPreview(Modifier.fillMaxSize())
            }
        }
        Spacer(Modifier.height(8.dp))
        EmberSettingsGroup(label = null, footer = "Uses short fades in place of slides and growing screens.") {
            EmberSettingsRow(
                title = "Reduce motion",
                onClick = { choice.setReduceMotion(!choice.reduceMotion) },
                trailing = EmberTrailing.Toggle(choice.reduceMotion),
            )
        }
    }
}

/*
 * Ember's colours for the buttons above (components.md "Buttons"): the main action is the inverse of the canvas
 * (white on dark, black on light), tonal is a quiet surface3 pill, text and icon buttons take the text colour.
 * Coral stays for the one accent a screen has, never for every button.
 */

@Composable
internal fun emberIconColors(): IconButtonColors {
    val c = Ember.colors
    return IconButtonDefaults.iconButtonColors(contentColor = c.textPrimary, disabledContentColor = c.textDisabled)
}

@Composable
internal fun emberFilledIconColors(): IconButtonColors {
    val c = Ember.colors
    return IconButtonDefaults.filledIconButtonColors(
        containerColor = c.inverse,
        contentColor = c.onInverse,
        disabledContainerColor = c.inverseDisabled,
        disabledContentColor = c.textDisabled,
    )
}

@Composable
internal fun emberTextColors(): ButtonColors {
    val c = Ember.colors
    return ButtonDefaults.textButtonColors(contentColor = c.textPrimary, disabledContentColor = c.textDisabled)
}

@Composable
internal fun emberTonalColors(): ButtonColors {
    val c = Ember.colors
    return ButtonDefaults.filledTonalButtonColors(
        containerColor = c.surface3,
        contentColor = c.textPrimary,
        disabledContainerColor = c.surface2,
        disabledContentColor = c.textDisabled,
    )
}

@Composable
internal fun emberFilledColors(): ButtonColors {
    val c = Ember.colors
    return ButtonDefaults.buttonColors(
        containerColor = c.inverse,
        contentColor = c.onInverse,
        disabledContainerColor = c.inverseDisabled,
        disabledContentColor = c.textDisabled,
    )
}

/**
 * True inside a screen's top bar: the icon buttons there are Ember's floating circles (components.md 1, the top
 * cluster), not bare icons. [EmberBarButtons] sets it; [com.cairnlabs.core.ui.VaultIconButton] and the Lock button read it.
 */
val LocalEmberBarButton = staticCompositionLocalOf { false }

/** Puts a top bar's buttons in Ember's floating circles (components.md 1). No effect off Ember. */
@Composable
fun EmberBarButtons(content: @Composable () -> Unit) {
    if (!emberUi()) {
        content()
        return
    }
    CompositionLocalProvider(LocalEmberBarButton provides true) {
        // The circles sit on the 16 dp edge keyline (the bar's own slot leaves 4 dp), 8 dp apart.
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            content()
        }
    }
}

/** The floating circle behind a top bar button: raised chrome, the hairline in dark, a soft shadow in light. */
@Composable
fun Modifier.emberBarCircle(): Modifier =
    if (emberUi() && LocalEmberBarButton.current) emberFloating(CircleShape, Ember.colors.chromeRaised) else this

/** A height change inside a card (a row opening or closing): 260 ms on `ease`, as the skill collapses an item (motion.md 10). */
fun Modifier.emberSizeChange(): Modifier = animateContentSize(EmberMotion.ease(260, reduced = EmberMotion.reduced))
