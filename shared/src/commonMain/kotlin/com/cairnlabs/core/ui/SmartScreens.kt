package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.format.v2.SmartCategory
import com.cairnlabs.core.smart.SmartProgress
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberBarButtons
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.onboarding.OnbImage
import com.cairnlabs.core.ui.theme.AutoFix
import com.cairnlabs.core.ui.theme.VaultIcons

/*
 * Smart features' own screens (Owner 2026-12-24, overnight; designed in the app's existing style, his yes asked for
 * after): the introduction and the Categories album. The page itself is in SmartFeaturesPage.kt.
 */

internal object SmartText {
    // Introduction (onboarding).
    const val INTRO_TITLE = "Find anything in your vault"
    const val INTRO_BODY = "Smart search looks inside your photos, PDFs and recordings, so it finds them by what's in them, the words on them, their colours and what was said."
    val INTRO_ROWS = listOf(
        InfoRow(VaultIcons.Search, "Search by what's in a photo", "Type beach, dog or a person, and see those photos."),
        InfoRow(VaultIcons.Description, "Words in photos and PDFs", "Find a receipt, a sign, an ID card or a PDF by its words, and copy them."),
        InfoRow(VaultIcons.MicFilled, "Speech into text", "Recordings are turned into text after they're made, to read, copy and search."),
        InfoRow(VaultIcons.PhotoLibrary, "Categories", "People, Pets, Food and a few more, sorted for you. Add your own."),
        InfoRow(VaultIcons.Person, "Group photos by face", "Photos of the same person together. Name them and find their photos by name."),
        InfoRow(VaultIcons.Encrypted, "Stays on this phone", "Nothing of yours is sent anywhere. Results stay encrypted in the vault and its backups."),
        InfoRow(VaultIcons.Timer, "Only while Cairn is open", "Each photo is read once, while the app is open and unlocked."),
        InfoRow(VaultIcons.Settings, "Off until you turn it on", OFF_BY_DEFAULT),
    )

    /** Owner 2026-12-25: every feature is off by default, turned on in Settings, each a one-time download of its size. */
    val OFF_BY_DEFAULT: String get() =
        "Every feature is off until you turn it on, here or in Settings › Smart search. Each is a one-time download: " +
            com.cairnlabs.core.smart.SmartFeature.entries.joinToString(", ") { "${ModelText.name(it)} ${ModelText.size(it)}" } +
            ". Finding colours needs none."
    /** The new look's introduction and "How it works" (2026-12-27). */
    val FIND_ROWS = listOf(
        InfoRow(VaultIcons.Image, "Search by what's in a photo", "Type beach, dog or a name."),
        InfoRow(VaultIcons.Description, "Words in photos and PDFs", "Find a receipt and copy its text."),
        InfoRow(VaultIcons.Mic, "Speech into text", "Read, copy and search what was said."),
        InfoRow(VaultIcons.Encrypted, "Read on this phone", "Results stay encrypted, in your vault and its backups."),
    )
    const val TURN_ON_ALL = "Turn on Smart search"
    const val CHOOSE = "Choose in settings"
    const val FREE = "Free. You can turn each one off at any time, and remove downloads in Settings › Smart search."

    // The progress card, and why a feature is not done (texts approved by Owner 2026-12-25 and 2026-12-26).
    const val READ_TITLE = "Reading your photos"
    const val NOT_STARTED = "Could not start. It is tried again next time you unlock."
    const val NOT_SAVED = "Could not save. Check your phone's free space"

    // Categories.
    const val CATEGORIES = "Categories"
    const val CATEGORIES_NOT_SAVED = "That change could not be saved. Try again."
    const val CATEGORIES_INTRO = "Sorted by what's in them. Add your own."
    const val NEEDS_PHOTO_SEARCH = "Categories use objects in photos. Turn it on in Smart search to sort your photos."
    const val TURN_ON_PHOTO_SEARCH = "Turn on objects in photos"
    const val SORTING = "Sorting…"
    const val NONE_YET = "No photos yet"
    const val ADD_TITLE = "Add a category"
    const val ADD_HINT = "For example: cars, flowers, lakes"
    const val ADD = "Add"
    const val SUGGESTIONS = "Suggestions"
    const val RESET = "Back to the starting set"
    const val REMOVE = "Remove"
    const val FULL = "That's the most categories you can keep."
    const val EDIT = "Edit"
    const val EDIT_DONE = "Done"
    const val WAS_RESET = "Starting set is back"

    fun removed(name: String): String = "$name removed"

    // Smart search.
    const val SMART_SEARCH_HINT = "Smart search"
    const val PLAIN_SEARCH_HINT = "Search notes and names"
    const val SHORTCUT = "Smart search"

    fun photos(n: Int) = if (n == 1) "1 photo" else "$n photos"

    /**
     * "120 of 400 photos ready" for the search hint, from every feature's progress; null when nothing is left to read
     * (photos that could not be read, or are not on this phone, do not keep it there for ever).
     */
    fun ready(progress: List<SmartProgress>): String? {
        val pending = progress.filter { it.left > 0 }
        if (pending.isEmpty()) return null
        val total = pending.maxOf { it.total }
        val done = pending.minOf { it.done }
        return "$done of ${photos(total)} ready"
    }
}

/** What a tab's search field says and offers (Smart search, Owner 2026-12-24): set by the app for the open vault. */
internal class SmartSearchUi(
    /** A smart feature is on, so the field is Smart search. */
    val on: Boolean,
    /** How far reading is, for the hint; null when done or off. */
    val status: String?,
    /** Opens Smart features (its introduction while everything is off). */
    val onOpen: () -> Unit,
)

internal val LocalSmartSearch = staticCompositionLocalOf<SmartSearchUi?> { null }

/** The search field's hint for [ui]; [ember]: the new look's, which has a page of its own for what is found. */
internal fun searchHint(ui: SmartSearchUi?, ember: Boolean = false): String = when {
    ui == null || !ui.on -> SmartText.PLAIN_SEARCH_HINT
    ember -> SearchText.HINT
    ui.status != null -> "${SmartText.SMART_SEARCH_HINT} · ${ui.status}"
    else -> "${SmartText.SMART_SEARCH_HINT}: photos, words, notes"
}

/** A feature that is on, for [ReadNow.holds] and the search hint: how far it is and where its model is (null: none needed). */
internal class FeatureProgress(
    val name: String,
    val progress: SmartProgress?,
    val download: com.cairnlabs.core.smart.ModelDownload? = null,
)

/* ---- The introduction ---- */

/**
 * Smart features' introduction, in the style of the pages after setup: what they do, that they stay on the phone, and
 * that they run only while the app is open. Shown when Smart features opens while every feature is off.
 */
@Composable
internal fun SmartIntroPage(
    onTurnOnAll: () -> Unit,
    onChoose: () -> Unit,
    onBack: () -> Unit,
    host: com.cairnlabs.core.AppHost,
    /** The features whose models "Turn on Smart features" would download: asked once, with their total size. */
    downloads: List<com.cairnlabs.core.smart.SmartFeature> = emptyList(),
) {
    DisposableEffect(onBack) {
        host.setBackHandler(onBack)
        onDispose { host.setBackHandler(null) }
    }
    var asking by remember { mutableStateOf(false) }
    if (asking) {
        ModelDownloadDialog(downloads, onConfirm = { asking = false; onTurnOnAll() }, onDismiss = { asking = false })
    }
    val c = Ember.colors
    val ember = emberUi()
    BoxWithConstraints(Modifier.fillMaxSize().background(if (emberUi()) c.bg else MaterialTheme.colorScheme.surface).safeDrawingPadding()) {
        val tight = maxHeight < 700.dp
        StepColumn(
            centerVertically = maxHeight >= 900.dp,
            actions = {
                PrimaryAction(SmartText.TURN_ON_ALL, { if (downloads.isEmpty()) onTurnOnAll() else asking = true })
                QuietAction(SmartText.CHOOSE, onChoose, Modifier.fillMaxWidth().padding(top = 4.dp))
            },
        ) {
            if (ember) {
                Box(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    EmberBarButtons { VaultIconButton(onClick = onBack) { Icon(VaultIcons.ArrowBack, contentDescription = "Back") } }
                }
                PageHeading(SmartText.INTRO_TITLE, tight, Modifier.padding(top = if (tight) 8.dp else 16.dp))
                Row(Modifier.fillMaxWidth().padding(top = if (tight) 12.dp else 16.dp).clip(RoundedCornerShape(16.dp)).clearAndSetSemantics { }, horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                    for (image in INTRO_PICTURES) OnbPicture(image, Modifier.weight(1f).aspectRatio(if (tight) 1.3f else 1f))
                }
                Box(Modifier.padding(top = if (tight) 12.dp else 16.dp, bottom = 16.dp)) { SmartIntroRows() }
                return@StepColumn
            }
            Box(Modifier.padding(top = if (tight) 16.dp else 40.dp).size(64.dp).background(c.surface2, RoundedCornerShape(20.dp)), contentAlignment = Alignment.Center) {
                Icon(VaultIcons.AutoFix, contentDescription = null, tint = c.coralText, modifier = Modifier.size(32.dp))
            }
            PageHeading(SmartText.INTRO_TITLE, tight, Modifier.padding(top = 16.dp))
            Text(SmartText.INTRO_BODY, style = Ember.type.body, color = c.textSecondary, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            InfoRows(SmartText.INTRO_ROWS, Modifier.padding(top = 20.dp), gap = if (tight) 12.dp else 16.dp)
            Text(SmartText.FREE, style = Ember.type.help, color = c.textSecondary, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 20.dp))
            Spacer(Modifier.height(16.dp))
        }
    }
}

private val INTRO_PICTURES = listOf(OnbImage.HUG, OnbImage.BEACH, OnbImage.SNOW, OnbImage.SELFIE)

/** What Smart search finds, one card: the introduction's rows and those of "How it works". */
@Composable
internal fun SmartIntroRows() {
    ListGroup {
        for (row in SmartText.FIND_ROWS) PageRow(row.icon, row.title, row.line, Modifier) {}
    }
}

/* ---- Categories ---- */

/** A person's or a category's count: "items" when videos are among them. */
internal fun smartCount(n: Int, videos: Boolean): String = if (videos) itemCount(n) else SmartText.photos(n)

/** One category as the album shows it: its photos, null while they are still being worked out, and one of them as its cover. */
internal class CategoryTile(val category: SmartCategory, val photos: Int?, val cover: com.cairnlabs.core.format.v2.ItemV2? = null, val videos: Boolean = false) {
    /** Under its name. */
    val line: String get() = if (photos == null) SmartText.SORTING else if (photos == 0) SmartText.NONE_YET else smartCount(photos, videos)
}

/** The last change to the list, which Undo takes back: what it says, and the list [before] it. */
internal class CategoryChange(val words: String, val before: List<SmartCategory>)

/**
 * The Categories album: each category with how many photos it holds; a tap shows them in Photos. Below, a category of
 * one's own, suggestions to add with a tap, and the starting set back.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun CategoriesPage(
    host: com.cairnlabs.core.AppHost,
    photoSearchOn: Boolean,
    tiles: List<CategoryTile>,
    suggestions: List<SmartCategory>,
    full: Boolean,
    onOpen: (CategoryTile) -> Unit,
    onAdd: (SmartCategory) -> Unit,
    onRemove: (SmartCategory) -> Unit,
    onReset: () -> Unit,
    onTurnOnPhotoSearch: () -> Unit,
    onBack: () -> Unit,
    notSaved: Boolean = false,
    onDismissNotSaved: () -> Unit = {},
    /** Faces (2026-12-25): a People row above the categories; null without face models. */
    onPeople: (() -> Unit)? = null,
    /** The new look: the covers' thumbnails, and the last change for its Undo. */
    covers: com.cairnlabs.core.gallery.GalleryModel<androidx.compose.ui.graphics.ImageBitmap>? = null,
    change: CategoryChange? = null,
    onUndo: () -> Unit = {},
    onChangeSeen: () -> Unit = {},
) {
    DisposableEffect(onBack) {
        host.setBackHandler(onBack)
        onDispose { host.setBackHandler(null) }
    }
    if (emberUi()) {
        EmberCategoriesPage(photoSearchOn, tiles, suggestions, full, covers, onOpen, onAdd, onRemove, onReset, onTurnOnPhotoSearch, onBack, notSaved, onDismissNotSaved, change, onUndo, onChangeSeen)
        return
    }
    val appBar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).nestedScroll(appBar.nestedScrollConnection)) {
        LargeFlexibleTopAppBar(
            title = { Text(SmartText.CATEGORIES) },
            navigationIcon = { EmberBarButtons { VaultIconButton(onClick = onBack) { Icon(VaultIcons.ArrowBack, contentDescription = "Back") } } },
            scrollBehavior = appBar,
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface, scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer),
        )
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 32.dp)) {
                Text(SmartText.CATEGORIES_INTRO, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
                if (notSaved) NoticeCard(SmartText.CATEGORIES_NOT_SAVED, tone = Tone.ERROR, onDismiss = onDismissNotSaved, modifier = Modifier.padding(vertical = 8.dp))
                if (!photoSearchOn) {
                    NoticeCard(SmartText.NEEDS_PHOTO_SEARCH, modifier = Modifier.padding(vertical = 8.dp))
                    PrimaryAction(SmartText.TURN_ON_PHOTO_SEARCH, onTurnOnPhotoSearch, Modifier.padding(top = 4.dp))
                }
                onPeople?.let {
                    ListGroup(Modifier.padding(top = 8.dp)) {
                        ListRow(title = PeopleText.TITLE, icon = VaultIcons.Person, detail = PeopleText.ROW_DETAIL, end = RowEnd.Chevron, onClick = it)
                    }
                }
                ListGroup(Modifier.padding(top = 8.dp)) {
                    for (t in tiles) {
                        ListRow(
                            title = t.category.name,
                            icon = VaultIcons.PhotoLibrary,
                            detail = if (photoSearchOn) t.line else null,
                            end = RowEnd.Action(SmartText.REMOVE, { onRemove(t.category) }),
                            enabled = photoSearchOn,
                            onClick = if (photoSearchOn && (t.photos ?: 0) > 0) ({ onOpen(t) }) else null,
                        )
                    }
                }
                CategoriesToAdd(suggestions, full, onAdd, onReset)
            }
        }
    }
}

/** A category of one's own, suggestions to add with a tap, and the starting set back. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CategoriesToAdd(suggestions: List<SmartCategory>, full: Boolean, onAdd: (SmartCategory) -> Unit, onReset: () -> Unit) {
    GroupLabel(SmartText.ADD_TITLE)
    var name by remember { mutableStateOf("") }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        NoKeyboardLearning {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.replace('\n', ' ').take(com.cairnlabs.core.format.v2.SmartCategories.MAX_NAME) },
                singleLine = true,
                placeholder = { Text(SmartText.ADD_HINT) },
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                modifier = Modifier.weight(1f),
            )
        }
        QuietAction(SmartText.ADD, { onAdd(SmartCategory(name.trim())); name = "" }, enabled = name.isNotBlank() && !full, modifier = Modifier.padding(start = 8.dp))
    }
    if (full) Text(SmartText.FULL, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(4.dp))
    if (suggestions.isNotEmpty()) {
        GroupLabel(SmartText.SUGGESTIONS)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (s in suggestions) VaultChip(s.name, selected = false, onClick = { onAdd(s) }, icon = VaultIcons.Add, enabled = !full)
        }
    }
    QuietAction(SmartText.RESET, onReset, Modifier.fillMaxWidth().padding(top = 16.dp))
}

/** Provides [ui] to every tab's search field below. */
@Composable
internal fun ProvideSmartSearch(ui: SmartSearchUi?, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalSmartSearch provides ui, content = content)
