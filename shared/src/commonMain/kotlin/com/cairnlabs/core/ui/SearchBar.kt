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
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.ui.ember.LocalEmberOrigins
import com.cairnlabs.core.ui.ember.emberCalm
import com.cairnlabs.core.ui.ember.emberOrigin
import com.cairnlabs.core.ui.ember.emberRun
import com.cairnlabs.core.ui.ember.emberSkinClosing
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons

/**
 * The search field that takes the place of a tab's title while searching
 * (P16.3, decision 5; one pill for every tab, P21.5). Single line, no
 * suggestions, and the keyboard is asked not to learn what is typed. Focus is
 * requested when it opens. The caller clears the text and leaves search mode in
 * [onClose].
 */
@Composable
internal fun SearchField(
    query: String,
    onQuery: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    /** Ember (Android): the search button's key, `EmberKeys.search(tab)`, so the pill grows out of that button. */
    originKey: String? = null,
) {
    if (emberUi()) {
        EmberSearchField(query, onQuery, onClose, modifier, originKey)
        return
    }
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

/**
 * Ember's search pill (components.md 18, adapting.md "Search screen"): a 48 dp filled pill in `surface3` with a
 * 20 dp magnifier, the words in `body`, and a 2 dp focus ring that fades in while the field has the cursor
 * (150 ms). It grows out of the search button that opened it ([originKey]) and an empty pill goes back into it ([EmberSearchBack]); the field is gone at once.
 * The same field rules as the old one: single line, no suggestions, the keyboard asked not to learn, focus on open.
 */
@Composable
private fun EmberSearchField(query: String, onQuery: (String) -> Unit, onClose: () -> Unit, modifier: Modifier, originKey: String?) {
    val focus = remember { FocusRequester() }
    val c = Ember.colors
    val type = Ember.type.body.copy(color = c.textPrimary)
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val ring by animateDpAsState(if (focused) 2.dp else 1.dp, EmberMotion.quick(), label = "searchRing")
    val ringColor by animateColorAsState(if (focused) c.focus else Color.Transparent, EmberMotion.quick(), label = "searchRingColor")
    NoKeyboardLearning {
        BasicTextField(
            value = query,
            onValueChange = { onQuery(it.replace('\n', ' ')) },
            singleLine = true,
            textStyle = type,
            cursorBrush = SolidColor(c.textPrimary),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { /* the list already follows the text */ }),
            interactionSource = interaction,
            modifier = modifier.fillMaxWidth().padding(end = 8.dp).emberSearchGrow(originKey).focusRequester(focus),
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
                    Icon(VaultIcons.Search, contentDescription = null, tint = c.textSecondary, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        // On surface3 the hint takes textSecondary: tertiary is under 4.5:1 there (principles.md 9).
                        if (query.isEmpty()) Text("Search notes and names", style = type, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        inner()
                    }
                    VaultIconButton(onClick = onClose) { Icon(VaultIcons.Close, contentDescription = "Close search") }
                }
            },
        )
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/** Where the open field is, for [EmberSearchBack]. */
private fun fieldKey(key: String) = "$key:field"

/**
 * The pill grows out of the search button recorded under [key] (P36.4): its clip goes from the button's rect to the
 * whole pill in 380 ms. Less movement, or no button recorded: a 150 ms fade.
 */
@Composable
private fun Modifier.emberSearchGrow(key: String?): Modifier {
    val origins = LocalEmberOrigins.current
    val calm = emberCalm()
    val source = remember { if (calm) null else key?.let { origins?.rect(it) } }
    var progress by remember { mutableFloatStateOf(0f) }
    val placed = remember { arrayOfNulls<LayoutCoordinates>(1) }
    LaunchedEffect(Unit) {
        // The field and the results are built first (P36.16).
        if (!calm) withFrameNanos { }
        emberRun(0f, if (source == null) EmberMotion.quick(EmberMotion.FadeMs) else EmberMotion.page(EmberMotion.ContainerOpenMs), calm) { progress = it }
    }
    val field = if (key != null) emberOrigin(fieldKey(key), corner = 24.dp) else this
    if (source == null) return field.graphicsLayer { alpha = progress }
    return field.onPlaced { placed[0] = it }.graphicsLayer {
        val p = progress
        if (p < 1f) {
            val origin = placed[0]?.takeIf { it.isAttached }?.positionInRoot() ?: Offset.Zero
            clip = true
            shape = PillGrowShape(source.translate(-origin), p)
            alpha = (p * 4f).coerceAtMost(1f)
        } else {
            clip = false
            alpha = 1f
        }
    }
}

/**
 * The bar in place of a tab's large title while searching (P36.1): solid, and it stays at the top however far the
 * results scroll. Lock keeps its place, second from the right, as on every tab.
 */
@Composable
internal fun SearchTopBar(search: com.cairnlabs.core.find.VaultSearch, onLock: () -> Unit, onLockdown: () -> Unit, originKey: String? = null) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(
            Modifier.fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SearchField(search.query, { search.query = it }, search::close, Modifier.weight(1f), originKey = originKey)
            LockButton(onLock = onLock, onLockdown = onLockdown)
            MoreSlot()
        }
    }
}

/**
 * Beside a tab's page: when the search closes, an empty pill in the field's colour goes back into the search button in
 * 300 ms. The field itself is gone at once with its words, and nothing of it is pictured. Off Ember, and with less
 * movement, nothing.
 */
@Composable
internal fun EmberSearchBack(open: Boolean, key: String) {
    if (!emberUi()) return
    val origins = LocalEmberOrigins.current ?: return
    val calm = emberCalm()
    var from by remember { mutableStateOf<Rect?>(null) }
    var progress by remember { mutableFloatStateOf(1f) }
    val was = remember { booleanArrayOf(open) }
    if (was[0] != open) {
        was[0] = open
        from = if (open || calm) null else origins.rect(fieldKey(key))
        progress = 0f
    }
    LaunchedEffect(open) {
        if (from == null) return@LaunchedEffect
        try {
            emberRun(0f, EmberMotion.page(EmberMotion.ContainerCloseMs), calm = false) { progress = it }
        } finally {
            from = null
        }
    }
    val pill = Ember.colors.surface3
    val placed = remember { arrayOfNulls<LayoutCoordinates>(1) }
    Box(
        Modifier.fillMaxSize().onPlaced { placed[0] = it }.drawBehind {
            val p = progress
            val start = from ?: return@drawBehind
            val end = origins.rect(key) ?: return@drawBehind
            val at = placed[0]?.takeIf { it.isAttached }?.positionInRoot() ?: return@drawBehind
            val rect = lerp(start, end, p).translate(-at)
            drawRoundRect(pill, rect.topLeft, rect.size, CornerRadius(rect.height / 2f), alpha = 1f - emberSkinClosing(p))
        },
    )
}

/** A pill at [p] of the way from [from] (the button, in this layout's coordinates) to the whole field. */
private class PillGrowShape(private val from: Rect, private val p: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        fun lerp(a: Float, b: Float) = a + (b - a) * p
        val rect = Rect(lerp(from.left, 0f), lerp(from.top, 0f), lerp(from.right, size.width), lerp(from.bottom, size.height))
        return Outline.Rounded(RoundRect(rect, CornerRadius((rect.height / 2f).coerceAtLeast(0f))))
    }
}

/** While searching, the results end above the keyboard (and the navigation bar), so the last of them can be reached. */
@Composable
internal fun Modifier.aboveKeyboard(searching: Boolean): Modifier =
    if (searching) windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom)) else this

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
