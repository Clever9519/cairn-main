package com.cairnlabs.core.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.ui.theme.VaultIcons

/**
 * The search field that takes the place of a tab's title while searching
 * (P16.3, decision 5; one pill for every tab, P21.5). Single line, no
 * suggestions, and the keyboard is asked not to learn what is typed. Focus is
 * requested when it opens. The caller clears the text and leaves search mode in
 * [onClose].
 */
@Composable
internal fun SearchField(query: String, onQuery: (String) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val focus = remember { FocusRequester() }
    val scheme = MaterialTheme.colorScheme
    // Set here: the field sits where a large title would, whose type it must not take.
    val type = MaterialTheme.typography.bodyLarge
    NoKeyboardLearning {
        TextField(
            value = query,
            onValueChange = { onQuery(it.replace('\n', ' ')) },
            singleLine = true,
            textStyle = type,
            placeholder = { Text("Search notes and names", style = type, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(VaultIcons.Search, contentDescription = null) },
            trailingIcon = {
                VaultIconButton(onClick = onClose) { Icon(VaultIcons.Close, contentDescription = "Close search") }
            },
            shape = CircleShape,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = scheme.surfaceContainerHighest,
                unfocusedContainerColor = scheme.surfaceContainerHighest,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
                focusedLeadingIconColor = scheme.onSurfaceVariant,
                unfocusedLeadingIconColor = scheme.onSurfaceVariant,
            ),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { /* the list already follows the text */ }),
            modifier = modifier.fillMaxWidth().padding(end = 8.dp).focusRequester(focus),
        )
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/** The Favourites chip of the Photos, Audio and Files tabs (P16.3): a star, filled while on. */
@Composable
internal fun FavouritesChip(selected: Boolean, onClick: () -> Unit) {
    VaultChip("Favourites", selected, onClick, icon = if (selected) VaultIcons.StarFilled else VaultIcons.Star)
}

/** The other tabs with a match, in tab order, each as "Files 2"; empty when there are none. */
internal fun otherTabsLine(counts: Map<VaultTab, Int>, current: VaultTab): List<Pair<VaultTab, String>> =
    VaultTab.entries.filter { it != current && (counts[it] ?: 0) > 0 }.map { it to "${it.label} ${counts.getValue(it)}" }

/**
 * "Also in Files 2, Notes 1": where else the search finds something (P16.3, decision 5). Each
 * pill switches to that tab with the same search. Draws nothing when there is none.
 */
@Composable
internal fun OtherTabMatches(counts: Map<VaultTab, Int>, current: VaultTab, onGo: (VaultTab) -> Unit, modifier: Modifier = Modifier) {
    val line = otherTabsLine(counts, current)
    if (line.isEmpty()) return
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Also in", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        for ((tab, label) in line) VaultChip(label, selected = false, onClick = { onGo(tab) })
    }
}
