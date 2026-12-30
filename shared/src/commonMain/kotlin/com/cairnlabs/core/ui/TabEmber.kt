package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberDarkColors
import com.cairnlabs.core.ui.ember.EmberLightColors
import com.cairnlabs.core.ui.ember.emberClickable
import com.cairnlabs.core.ui.ember.emberFloating
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.BAR_FONT_SCALE
import com.cairnlabs.core.ui.theme.CappedText
import com.cairnlabs.core.ui.theme.VaultIcons

/*
 * P36.7: what Audio, Files and Notes share with the Photos tab under Ember (with [GalleryEmber]'s top row, title,
 * pills and hiding buttons): the menu's lines, the bar while choosing and the "+" circle beside the main button.
 */

/** Where every tab's ⋮ can go besides Settings. A line with no action is left out (an import is running). */
internal data class TabPlaces(
    val deletedCount: Int = 0,
    val recentlyDeleted: (() -> Unit)? = null,
    val storage: (() -> Unit)? = null,
)

internal val LocalTabPlaces = staticCompositionLocalOf { TabPlaces() }

internal fun recentlyDeletedLabel(count: Int): String = if (count > 0) "Recently deleted ($count)" else "Recently deleted"

/**
 * The ⋮ of Audio, Files and Notes under Ember, the same order as on Photos: "Select", the tab's own lines ([own]: New
 * folder, or Rename and Delete inside one), Recently deleted, Storage, Settings. [inFolder] leaves Storage out, as an
 * album does.
 */
internal fun tabMenu(
    select: (() -> Unit)?,
    own: List<Pair<String, (() -> Unit)?>>,
    places: TabPlaces,
    settings: Pair<String, (() -> Unit)?>,
    inFolder: Boolean = false,
): List<Pair<String, (() -> Unit)?>> =
    listOf("Select" to select) + own +
        listOf(recentlyDeletedLabel(places.deletedCount) to places.recentlyDeleted) +
        (if (inFolder) emptyList() else listOf("Storage" to places.storage)) +
        settings

/** One button of the bar while choosing. */
internal data class ChosenAction(
    val icon: ImageVector,
    val label: String,
    val onClick: () -> Unit,
    val enabled: Boolean,
    val description: String? = null,
    val danger: Boolean = false,
)

private fun shareAction(enabled: Boolean, onShare: () -> Unit) = ChosenAction(VaultIcons.Share, "Share", onShare, enabled)

private fun favouriteAction(all: Boolean, enabled: Boolean, onFavourite: () -> Unit) = ChosenAction(
    if (all) VaultIcons.StarFilled else VaultIcons.Star,
    "Favourite",
    onFavourite,
    enabled,
    description = if (all) "Remove from favourites" else "Add to favourites",
)

private fun deleteAction(enabled: Boolean, onDelete: () -> Unit) =
    ChosenAction(VaultIcons.Delete, "Delete", onDelete, enabled, danger = true)

internal fun audioActions(chosen: Int, allFavourite: Boolean, deleting: Boolean, onShare: () -> Unit, onFavourite: () -> Unit, onDelete: () -> Unit): List<ChosenAction> {
    val some = chosen > 0
    return listOf(shareAction(some, onShare), favouriteAction(allFavourite, some, onFavourite), deleteAction(some && !deleting, onDelete))
}

internal fun filesActions(
    chosen: Int,
    allFavourite: Boolean,
    folderDescription: String,
    onShare: () -> Unit,
    onFavourite: () -> Unit,
    onFolder: () -> Unit,
    onDelete: () -> Unit,
): List<ChosenAction> {
    val some = chosen > 0
    return listOf(
        shareAction(some, onShare),
        favouriteAction(allFavourite, some, onFavourite),
        ChosenAction(VaultIcons.Folder, "Folder", onFolder, some, description = folderDescription),
        deleteAction(some, onDelete),
    )
}

/** A note has no favourite here and cannot be shared, so its bar has Delete alone. */
internal fun notesActions(chosen: Int, deleting: Boolean, onDelete: () -> Unit): List<ChosenAction> =
    listOf(deleteAction(chosen > 0 && !deleting, onDelete))

/**
 * Ember's bar while choosing: the bottom nav gives way to a floating pill in the inverse of the canvas (white on dark,
 * black on light). Delete keeps a danger colour that reads on that pill.
 */
@Composable
internal fun EmberChosenBar(actions: List<ChosenAction>, modifier: Modifier = Modifier) {
    if (!emberUi()) return
    val c = Ember.colors
    // The danger of the opposite theme: the pill is the opposite of the canvas.
    val danger = if (c.isDark) EmberLightColors.danger else EmberDarkColors.danger
    Row(
        modifier
            .widthIn(max = 480.dp)
            .fillMaxWidth()
            .shadow(8.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.16f), spotColor = Color.Black.copy(alpha = 0.16f))
            .background(c.inverse, CircleShape)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (action in actions) ChosenButton(action, if (action.danger) danger else c.onInverse)
    }
}

/** One action of [EmberChosenBar]: an icon over a short label, on the inverse pill. */
@Composable
private fun RowScope.ChosenButton(action: ChosenAction, tint: Color) {
    val color = if (action.enabled) tint else tint.copy(alpha = 0.38f)
    val description = action.description
    Column(
        Modifier
            .weight(1f)
            .heightIn(min = 56.dp)
            .emberClickable(RoundedCornerShape(16.dp), enabled = action.enabled, onClick = action.onClick)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Icon(action.icon, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
        CappedText(BAR_FONT_SCALE) {
            Text(action.label, style = Ember.type.caption.copy(fontWeight = FontWeight.Medium), color = color, maxLines = 1)
        }
    }
}

/** The raised circle beside a tab's main button: a second way to add. White on light, dark on dark. */
@Composable
internal fun EmberAddButton(description: String, onClick: () -> Unit, icon: ImageVector = VaultIcons.Add) {
    if (!emberUi()) return
    val c = Ember.colors
    Box(
        Modifier
            .size(BUTTON_HEIGHT)
            .emberFloating(CircleShape)
            .emberClickable(CircleShape, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = null, tint = c.textPrimary) }
}
