package com.cairnlabs.core.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberCircleButton
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.AutoFix
import com.cairnlabs.core.ui.theme.VaultIcons

/**
 * The search field that takes the place of a tab's title while searching
 * (P16.3, decision 5; one pill for every tab, P21.5). Single line, no
 * suggestions, and the keyboard is asked not to learn what is typed. Focus, and
 * the keyboard with it, is taken when [takesKeyboard] says so: once, for a new
 * search. The caller clears the text and leaves search mode in [onClose].
 */
@Composable
internal fun SearchField(
    query: String,
    onQuery: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    takesKeyboard: () -> Boolean = { true },
) {
    if (emberUi()) {
        EmberSearchField(query, onQuery, modifier, takesKeyboard)
        return
    }
    val away = rememberKeyboardAway()
    val focus = remember { FocusRequester() }
    val smart = LocalSmartSearch.current
    val scheme = MaterialTheme.colorScheme
    // Set here: the field sits where a large title would, whose type it must not take.
    val type = MaterialTheme.typography.bodyLarge
    NoKeyboardLearning {
        TextField(
            value = query,
            onValueChange = { onQuery(it.replace('\n', ' ')) },
            singleLine = true,
            textStyle = type,
            placeholder = { Text(searchHint(smart), style = type, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(if (smart?.on == true) VaultIcons.AutoFix else VaultIcons.Search, contentDescription = null) },
            trailingIcon = {
                Row {
                    // Smart search's shortcut (Owner 2026-12-24): Smart features, or its introduction while all are off.
                    smart?.let { VaultIconButton(onClick = it.onOpen) { Icon(VaultIcons.AutoFix, contentDescription = SmartText.SHORTCUT) } }
                    VaultIconButton(onClick = onClose) { Icon(VaultIcons.Close, contentDescription = "Close search") }
                }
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
            keyboardActions = KeyboardActions(onSearch = { away() }),
            modifier = modifier.fillMaxWidth().padding(end = 8.dp).focusRequester(focus),
        )
    }
    LaunchedEffect(Unit) { if (takesKeyboard()) runCatching { focus.requestFocus() } }
}

/**
 * Ember's search pill (components.md 18, adapting.md "Search screen"): a 48 dp filled pill in `surface3` with the words
 * in `body`, and a 2 dp focus ring that fades in while the field has the cursor (150 ms). Back beside it leaves the
 * search ([SearchTopBar]); the cross is there only with something typed, and clears it.
 * The same field rules as the old one: single line, no suggestions, the keyboard asked not to learn, focus for a new search.
 */
@Composable
private fun EmberSearchField(query: String, onQuery: (String) -> Unit, modifier: Modifier, takesKeyboard: () -> Boolean) {
    val away = rememberKeyboardAway()
    val focus = remember { FocusRequester() }
    val smart = LocalSmartSearch.current
    val c = Ember.colors
    val type = Ember.type.body.copy(color = c.textPrimary)
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val ring by animateDpAsState(if (focused) 2.dp else 1.dp, EmberMotion.quick(), label = "searchRing")
    val ringColor by animateColorAsState(if (focused) c.focus else Color.Transparent, EmberMotion.quick(), label = "searchRingColor")
    // The cursor stands after words that are there already: typing can go on here from another page's field.
    var shown by remember { mutableStateOf(TextFieldValue(query, TextRange(query.length))) }
    val value = if (shown.text == query) shown else TextFieldValue(query, TextRange(query.length))
    NoKeyboardLearning {
        BasicTextField(
            value = value,
            onValueChange = { typed ->
                shown = typed.copy(annotatedString = AnnotatedString(typed.text.replace('\n', ' ')))
                if (shown.text != query) onQuery(shown.text)
            },
            singleLine = true,
            textStyle = type,
            cursorBrush = SolidColor(c.textPrimary),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { away() }),
            interactionSource = interaction,
            modifier = modifier.fillMaxWidth().focusRequester(focus),
            decorationBox = { inner ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .background(c.surface3, CircleShape)
                        .border(ring, ringColor, CircleShape)
                        .padding(start = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        // On surface3 the hint takes textSecondary: tertiary is under 4.5:1 there (principles.md 9).
                        if (query.isEmpty()) Text(searchHint(smart, ember = true), style = type, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        inner()
                    }
                    // Smart search's shortcut (Owner 2026-12-24): Smart features, or its introduction while all are off.
                    if (query.isEmpty()) {
                        smart?.let { VaultIconButton(onClick = it.onOpen) { Icon(VaultIcons.AutoFix, contentDescription = SmartText.SHORTCUT, tint = c.textSecondary) } }
                    } else {
                        // The cursor stays, for the next word.
                        VaultIconButton(onClick = { onQuery("") }) { Icon(VaultIcons.Close, contentDescription = CLEAR_SEARCH) }
                    }
                }
            },
        )
    }
    LaunchedEffect(Unit) { if (takesKeyboard()) runCatching { focus.requestFocus() } }
}

/**
 * The bar in place of a tab's large title while searching (P36.1): solid, and it stays at the top however far the
 * results scroll. Lock keeps its place, second from the right, as on every tab. The new look's is a search page's own top
 * (Owner 2026-12-27): Back and the field, no Lock; the page comes out of the Search button ([EmberSearchStage]).
 */
@Composable
internal fun SearchTopBar(search: com.cairnlabs.core.find.VaultSearch, onLock: () -> Unit, onLockdown: () -> Unit) {
    if (emberUi()) {
        Row(
            Modifier.fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            EmberCircleButton(VaultIcons.ArrowBack, "Back", search::leave)
            SearchField(search.query, { search.query = it }, search::close, Modifier.weight(1f), takesKeyboard = search::takesKeyboard)
        }
        return
    }
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(
            Modifier.fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SearchField(search.query, { search.query = it }, search::close, Modifier.weight(1f), takesKeyboard = search::takesKeyboard)
            LockButton(onLock = onLock, onLockdown = onLockdown)
            MoreSlot()
        }
    }
}

/**
 * While searching, the results end above the keyboard (and the navigation bar), so the last of them can be reached. A
 * finger's scroll of them puts the keyboard away; the search and its words stay (Owner 2026-12-26).
 */
@Composable
internal fun Modifier.aboveKeyboard(searching: Boolean): Modifier {
    if (!searching) return this
    val away by rememberUpdatedState(rememberKeyboardAway())
    val scrolled = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (scrollHidesKeyboard(source, available.y)) away()
                return Offset.Zero
            }
        }
    }
    return windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom)).nestedScroll(scrolled)
}

/** A finger moved the results up or down: not a fling's own movement, the app's scrolling, or a row moved sideways. */
internal fun scrollHidesKeyboard(source: NestedScrollSource, y: Float): Boolean = source == NestedScrollSource.UserInput && y != 0f

/** Puts the keyboard away and takes the cursor out of the field, so it does not come back until the field is tapped. */
@Composable
internal fun rememberKeyboardAway(): () -> Unit {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    return remember(keyboard, focus) {
        {
            keyboard?.hide()
            focus.clearFocus()
        }
    }
}

internal const val CLEAR_SEARCH = "Clear search"

/** The list's bottom padding: [normal] clears the tab bar and the floating buttons, which a search does not show. */
internal fun listBottom(searching: Boolean, normal: Dp): Dp = if (searching) 16.dp else normal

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
        Text("Also in", style = if (emberUi()) Ember.type.meta else MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        for ((tab, label) in line) VaultChip(label, selected = false, onClick = { onGo(tab) })
    }
}
