package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.find.PhotoSearchResults
import com.cairnlabs.core.find.SearchKind
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.emberClickable
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons

/* "Search in Photos": the chips under the search field, the less-likely button and the two messages. */

/** One choice of what to search in; they scroll sideways where they do not fit. Nothing for an empty [chips]. */
@Composable
internal fun SearchChips(chips: List<SearchKind>, chosen: SearchKind, onPick: (SearchKind) -> Unit, modifier: Modifier = Modifier) {
    if (chips.isEmpty()) return
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (chip in chips) {
            val selected = chip == chosen
            if (!emberUi()) {
                VaultChip(chip.label, selected = selected, onClick = { onPick(chip) })
                continue
            }
            val c = Ember.colors
            Box(
                Modifier.heightIn(min = 48.dp).selectable(selected, role = Role.RadioButton, interactionSource = null, indication = null) { onPick(chip) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.heightIn(min = 36.dp).background(if (selected) c.inverse else c.surface1, CircleShape).padding(horizontal = 14.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(chip.label, style = Ember.type.label, color = if (selected) c.onInverse else c.textPrimary, maxLines = 1) }
            }
        }
    }
}

@Composable
internal fun LessLikelyButton(count: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val ember = emberUi()
    val label = PhotoSearchResults.lessButton(count)
    if (!ember) {
        Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { QuietAction(label, onClick) }
        return
    }
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).emberClickable(CircleShape, onClick = onClick)
            .background(Ember.colors.surface2, CircleShape).padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(VaultIcons.ExpandMore, contentDescription = null, tint = Ember.colors.textPrimary, modifier = Modifier.size(20.dp))
        Text(label, style = Ember.type.label, color = Ember.colors.textPrimary, textAlign = TextAlign.Center)
    }
}

/** A card of words under the results: a [title] if any, a line, and an action if any. Read out when it appears. */
@Composable
internal fun SearchNote(title: String?, body: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) {
    val ember = emberUi()
    Column(
        modifier.fillMaxWidth()
            .background(if (ember) Ember.colors.surface1 else MaterialTheme.colorScheme.surfaceContainer, EmberShapes.Lg)
            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = if (action == null) 16.dp else 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (title != null) Text(title, style = if (ember) Ember.type.rowTitle else MaterialTheme.typography.titleSmall)
            Text(body, style = if (ember) Ember.type.meta else MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (action != null) {
            Box(Modifier.heightIn(min = 48.dp).emberClickable(EmberShapes.Xs, onClick = onAction), contentAlignment = Alignment.CenterStart) {
                Text(
                    action,
                    style = if (ember) Ember.type.label else MaterialTheme.typography.labelLarge,
                    color = if (ember) Ember.colors.coralText else MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
