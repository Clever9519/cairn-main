package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.format.v2.SmartCategory
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberBarButtons
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.emberClickable
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.largeText

/* The new look of the Categories page (Owner 2026-12-27): cards with a cover, and one "Edit" for every change. */

/** How many cards stand across: two on a phone, one with large text there, more where there is room. */
internal fun categoriesAcross(widthDp: Float, large: Boolean): Int = maxOf(if (large) 1 else 2, (widthDp / if (large) 200f else 180f).toInt())

/**
 * The categories as cards, a tap shows one's photos. "Edit" puts a cross on each, and below them a category of one's own,
 * the suggestions and the starting set. Removing and starting again can be undone ([change]).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun EmberCategoriesPage(
    photoSearchOn: Boolean,
    tiles: List<CategoryTile>,
    suggestions: List<SmartCategory>,
    full: Boolean,
    covers: GalleryModel<ImageBitmap>?,
    onOpen: (CategoryTile) -> Unit,
    onAdd: (SmartCategory) -> Unit,
    onRemove: (SmartCategory) -> Unit,
    onReset: () -> Unit,
    onTurnOnPhotoSearch: () -> Unit,
    onBack: () -> Unit,
    notSaved: Boolean,
    onDismissNotSaved: () -> Unit,
    change: CategoryChange?,
    onUndo: () -> Unit,
    onChangeSeen: () -> Unit,
) {
    if (!emberUi()) return
    val c = Ember.colors
    var editing by remember { mutableStateOf(false) }
    val appBar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).nestedScroll(appBar.nestedScrollConnection)) {
            LargeFlexibleTopAppBar(
                title = { SmartPageTitle(SmartText.CATEGORIES) },
                navigationIcon = { EmberBarButtons { VaultIconButton(onClick = onBack) { Icon(VaultIcons.ArrowBack, contentDescription = "Back") } } },
                actions = { EditPill(if (editing) SmartText.EDIT_DONE else SmartText.EDIT) { editing = !editing } },
                scrollBehavior = appBar,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = c.bg, scrolledContainerColor = c.bg),
            )
            Box(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 840.dp).fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = if (change == null) 32.dp else 96.dp)) {
                    Text(SmartText.CATEGORIES_INTRO, style = Ember.type.body, color = c.textSecondary, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
                    if (notSaved) NoticeCard(SmartText.CATEGORIES_NOT_SAVED, tone = Tone.ERROR, onDismiss = onDismissNotSaved, modifier = Modifier.padding(vertical = 8.dp))
                    if (!photoSearchOn) {
                        NoticeCard(SmartText.NEEDS_PHOTO_SEARCH, modifier = Modifier.padding(vertical = 8.dp))
                        PrimaryAction(SmartText.TURN_ON_PHOTO_SEARCH, onTurnOnPhotoSearch, Modifier.padding(top = 4.dp, bottom = 16.dp))
                    }
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val across = categoriesAcross(maxWidth.value, largeText())
                        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            for (line in tiles.chunked(across)) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                for (t in line) CategoryCard(
                                    t, covers,
                                    line = if (photoSearchOn) t.line else null,
                                    wide = across == 1,
                                    onOpen = if (!editing && photoSearchOn && (t.photos ?: 0) > 0) ({ onOpen(t) }) else null,
                                    onRemove = if (editing) ({ onRemove(t.category) }) else null,
                                    modifier = Modifier.weight(1f),
                                )
                                repeat(across - line.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                    // With none left, the way to have some again is there at once.
                    if (editing || tiles.isEmpty()) CategoriesToAdd(suggestions, full, onAdd, onReset)
                }
            }
        }
        change?.let {
            UndoPill(it, it.words, detail = null, onUndo = onUndo, onTimeout = onChangeSeen, modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp))
        }
    }
}

/** "Edit" or "Done", as tall as the round button across from it. */
@Composable
private fun EditPill(label: String, onClick: () -> Unit) {
    val c = Ember.colors
    Box(
        Modifier.padding(end = 16.dp).heightIn(min = 48.dp).background(c.surface1, CircleShape).border(1.dp, c.hairline, CircleShape)
            .emberClickable(CircleShape, onClick = onClick).padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = Ember.type.label, color = c.textPrimary) }
}

/** One category: its cover, its name and how many. [wide]: alone in its line, so its cover is low. */
@Composable
private fun CategoryCard(tile: CategoryTile, covers: GalleryModel<ImageBitmap>?, line: String?, wide: Boolean, onOpen: (() -> Unit)?, onRemove: (() -> Unit)?, modifier: Modifier) {
    val c = Ember.colors
    val name = tile.category.name
    Box(modifier) {
        Column(
            Modifier.fillMaxWidth()
                .then(if (onOpen != null) Modifier.emberClickable(EmberShapes.Md, onClick = onOpen) else Modifier)
                .semantics(mergeDescendants = true) { contentDescription = listOfNotNull(name, line).joinToString(", ") },
        ) {
            Box(
                Modifier.fillMaxWidth().then(if (wide) Modifier.height(160.dp) else Modifier.aspectRatio(1f)).clip(EmberShapes.Md)
                    .background(c.surface1).border(1.dp, c.hairline, EmberShapes.Md),
                contentAlignment = Alignment.Center,
            ) {
                Icon(VaultIcons.PhotoLibrary, contentDescription = null, tint = c.textTertiary, modifier = Modifier.size(32.dp))
                val thumb = tile.cover?.thumbId
                if (covers != null && tile.cover != null && thumb != null) CoverImage(tile.cover.id, thumb, covers)
            }
            Text(name, style = Ember.type.rowTitle, color = c.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp, start = 2.dp))
            if (line != null) Text(line, style = Ember.type.meta, color = c.textSecondary, modifier = Modifier.padding(start = 2.dp))
        }
        if (onRemove != null) Box(
            Modifier.align(Alignment.TopEnd).size(48.dp).emberClickable(CircleShape, onClick = onRemove)
                .semantics { contentDescription = "${SmartText.REMOVE} $name" },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(30.dp).background(Color.Black.copy(alpha = 0.6f), CircleShape), contentAlignment = Alignment.Center) {
                Icon(VaultIcons.Close, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            }
        }
    }
}
