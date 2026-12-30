package com.cairnlabs.core.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.SmartPeople
import com.cairnlabs.core.smart.face.FaceRef
import com.cairnlabs.core.smart.face.PersonShown
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberBarButtons
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.largeText

/* Faces (Owner 2026-12-25): the People page, in the style of the Categories album. Every word is in [PeopleText]. */

internal object PeopleText {
    const val TITLE = "People"
    const val ROW_DETAIL = "Photos of the same person together"
    const val INTRO = "Tap a face for photos. Hold to name or hide."
    const val OFF = "Turn on People in Smart search to group your photos by person."
    const val TURN_ON = "Turn on People"
    const val WORKING = "Working out who is who…"
    const val EMPTY = "No people yet. It takes two photos of someone."
    const val READING = "Still looking for faces."
    const val ADD_NAME = "Add a name"
    const val RENAME = "Rename"
    const val HIDE = "Hide"
    const val SHOW = "Show again"
    const val UNNAMED = "Unnamed person"
    const val NAME_NEW = "Who is this?"
    const val NAME_HELP = "Stays encrypted. Give two people the same name to join them."
    const val SAVE = "Save"
    const val CANCEL = "Cancel"
    const val FULL = "That's the most people you can name or hide (200)."
    const val NOT_SAVED = "That change could not be saved. Try again."

    fun hidden(n: Int) = "Hidden ($n)"

    fun notSaved(people: Int) = if (people >= SmartPeople.MAX) FULL else NOT_SAVED
}

/**
 * The People page: a circle for each person, their name below (or "Add a name"), how many photos. A tap shows their
 * photos in Photos; touch and hold, or the name, names or hides them. Hidden people wait under one line at the end.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PeoplePage(
    host: com.cairnlabs.core.AppHost,
    on: Boolean,
    /** Null while being worked out. */
    people: List<PersonShown>?,
    reading: Boolean,
    crop: (FaceRef, (ImageBitmap?) -> Unit) -> () -> Unit,
    onOpen: (PersonShown) -> Unit,
    onName: (PersonShown, String) -> Unit,
    onHide: (PersonShown, Boolean) -> Unit,
    onTurnOn: () -> Unit,
    onBack: () -> Unit,
    notSaved: String? = null,
    onDismissNotSaved: () -> Unit = {},
    /** The vault's videos: a count that includes one says "items". */
    videos: Set<ObjectId> = emptySet(),
    /** What the last name did, with its Undo. */
    named: com.cairnlabs.core.gallery.CorrectionNotice? = null,
    onUndo: () -> Unit = {},
    onNamedSeen: () -> Unit = {},
) {
    DisposableEffect(onBack) {
        host.setBackHandler(onBack)
        onDispose { host.setBackHandler(null) }
    }
    var naming by remember { mutableStateOf<PersonShown?>(null) }
    var showHidden by remember { mutableStateOf(false) }
    val appBar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).nestedScroll(appBar.nestedScrollConnection)) {
            LargeFlexibleTopAppBar(
                title = { SmartPageTitle(PeopleText.TITLE) },
                navigationIcon = { EmberBarButtons { VaultIconButton(onClick = onBack) { Icon(VaultIcons.ArrowBack, contentDescription = "Back") } } },
                scrollBehavior = appBar,
                colors = if (emberUi()) TopAppBarDefaults.topAppBarColors(containerColor = Ember.colors.bg, scrolledContainerColor = Ember.colors.bg)
                else TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface, scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer),
            )
            Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = if (named == null) 32.dp else 96.dp)) {
                    val muted = MaterialTheme.colorScheme.onSurfaceVariant
                    val ember = emberUi()
                    val inset = if (ember) 0.dp else 4.dp
                    Text(PeopleText.INTRO, style = if (ember) Ember.type.body else MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.padding(horizontal = inset, vertical = if (ember) 4.dp else 8.dp))
                    notSaved?.let { NoticeCard(it, tone = Tone.ERROR, onDismiss = onDismissNotSaved, modifier = Modifier.padding(vertical = 8.dp)) }
                    when {
                        !on -> {
                            NoticeCard(PeopleText.OFF, modifier = Modifier.padding(vertical = 8.dp))
                            PrimaryAction(PeopleText.TURN_ON, onTurnOn, Modifier.padding(top = 4.dp))
                        }
                        people == null -> Text(PeopleText.WORKING, style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.padding(horizontal = inset, vertical = 4.dp))
                        else -> {
                            val shown = people.filter { !it.hidden }
                            val hidden = people.filter { it.hidden }
                            if (shown.isEmpty()) Text(PeopleText.EMPTY, style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.padding(horizontal = inset, vertical = 4.dp))
                            if (reading) Text(PeopleText.READING, style = MaterialTheme.typography.bodySmall, color = muted, modifier = Modifier.padding(horizontal = inset, vertical = 4.dp))
                            PeopleGrid(shown, videos, crop, onOpen, onNaming = { naming = it }, onHide = { onHide(it, true) })
                            if (hidden.isNotEmpty()) {
                                QuietAction(PeopleText.hidden(hidden.size), { showHidden = !showHidden }, Modifier.fillMaxWidth().padding(top = 16.dp))
                                if (showHidden) PeopleGrid(hidden, videos, crop, onOpen, onNaming = { naming = it }, onHide = { onHide(it, false) })
                            }
                        }
                    }
                }
            }
        }
        named?.let {
            UndoPill(it, it.text, detail = null, onUndo = onUndo.takeIf { _ -> it.undo != null }, onTimeout = onNamedSeen, modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp))
        }
    }
    naming?.let { p ->
        PersonNameDialog(p.name, onSave = { name -> naming = null; onName(p, name) }, onDismiss = { naming = null })
    }
}

/** A Smart features page's title; in the new look with their symbol after it, as on a category or a person. */
@Composable
internal fun SmartPageTitle(title: String) {
    if (!emberUi()) return Text(title)
    Row(verticalAlignment = Alignment.CenterVertically) {
        // Smaller before it breaks: one word, on the narrowest phone with the largest text.
        val size = LocalTextStyle.current.fontSize
        Text(title, maxLines = 1, softWrap = false, autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = size), modifier = Modifier.weight(1f, fill = false))
        SmartMark(Ember.colors.coral)
    }
}

/** How many faces stand across in the new look: three on a phone, two with large text there, more where there is room. */
internal fun facesAcross(widthDp: Float, large: Boolean): Int =
    if (large) maxOf(2, (widthDp / 150f).toInt()) else maxOf(3, (widthDp / 128f).toInt())

/** The circles, as many to a row as fit at about 104 dp each, at least three; [facesAcross] in the new look. */
@Composable
private fun PeopleGrid(
    people: List<PersonShown>,
    videos: Set<ObjectId>,
    crop: (FaceRef, (ImageBitmap?) -> Unit) -> () -> Unit,
    onOpen: (PersonShown) -> Unit,
    onNaming: (PersonShown) -> Unit,
    onHide: (PersonShown) -> Unit,
) {
    if (people.isEmpty()) return
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        val columns = if (emberUi()) facesAcross(maxWidth.value, largeText()) else maxOf(3, (maxWidth / 104.dp).toInt())
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            for (row in people.chunked(columns)) {
                Row(Modifier.fillMaxWidth()) {
                    for (p in row) PersonTile(p, videos, crop, onOpen, onNaming, onHide, Modifier.weight(1f))
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun PersonTile(
    p: PersonShown,
    videos: Set<ObjectId>,
    crop: (FaceRef, (ImageBitmap?) -> Unit) -> () -> Unit,
    onOpen: (PersonShown) -> Unit,
    onNaming: (PersonShown) -> Unit,
    onHide: (PersonShown) -> Unit,
    modifier: Modifier,
) {
    var menu by remember { mutableStateOf(false) }
    val nameAction = if (p.name == null) PeopleText.ADD_NAME else PeopleText.RENAME
    val hideAction = if (p.hidden) PeopleText.SHOW else PeopleText.HIDE
    val photos = smartCount(p.photos.size, p.photos.any { it in videos })
    Column(modifier.padding(horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box {
            Box(
                (if (emberUi()) Modifier.widthIn(max = 96.dp).fillMaxWidth().aspectRatio(1f) else Modifier.size(84.dp)).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .combinedClickable(onClickLabel = "Show photos", onLongClickLabel = "More", onLongClick = { menu = true }, onClick = { onOpen(p) })
                    .semantics {
                        contentDescription = "${p.name ?: PeopleText.UNNAMED}, $photos"
                        customActions = listOf(
                            CustomAccessibilityAction(nameAction) { onNaming(p); true },
                            CustomAccessibilityAction(hideAction) { onHide(p); true },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) { PersonFace(p, crop) }
            VaultMenu(expanded = menu, onDismiss = { menu = false }) {
                DropdownMenuItem(text = { Text(nameAction) }, onClick = { menu = false; onNaming(p) })
                DropdownMenuItem(text = { Text(hideAction) }, onClick = { menu = false; onHide(p) })
            }
        }
        Text(
            p.name ?: PeopleText.ADD_NAME,
            style = MaterialTheme.typography.bodyMedium,
            color = if (p.name != null) MaterialTheme.colorScheme.onSurface else if (emberUi()) Ember.colors.coralText else MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp).clickable(onClickLabel = nameAction) { onNaming(p) },
        )
        Text(photos, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

/** [p]'s face, or the person mark, [mark] large, where there is none. */
@Composable
internal fun PersonFace(p: PersonShown, crop: (FaceRef, (ImageBitmap?) -> Unit) -> () -> Unit, mark: Dp = 40.dp) {
    p.picture?.let { FaceCircle(it, crop, mark) } ?: PersonMark(mark)
}

/** [face]'s picture, asked of the host while shown and let go of after; the person mark until it comes. */
@Composable
internal fun FaceCircle(face: FaceRef, crop: (FaceRef, (ImageBitmap?) -> Unit) -> () -> Unit, mark: Dp) {
    val key = "${face.itemId.toHex()}#${face.index}"
    var picture by remember(key) { mutableStateOf<ImageBitmap?>(null) }
    DisposableEffect(key) {
        val release = crop(face) { picture = it }
        onDispose {
            picture = null
            release()
        }
    }
    val shown = picture
    if (shown != null) {
        Image(shown, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    } else {
        PersonMark(mark)
    }
}

/** Where there is no picture of a face: until it comes, and where none can be made. */
@Composable
internal fun PersonMark(size: Dp) =
    Icon(VaultIcons.Person, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(size))

/** Asks for a person's name: the keyboard learns nothing typed (as album names), at most 40 characters. */
@Composable
internal fun PersonNameDialog(
    initial: String?,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
    title: String = if (initial == null) PeopleText.NAME_NEW else PeopleText.RENAME,
) {
    var name by remember { mutableStateOf(initial.orEmpty()) }
    val ok = name.isNotBlank()
    val focus = remember { FocusRequester() }
    VaultDialog(
        title = title,
        onDismiss = onDismiss,
        confirm = DialogAction(PeopleText.SAVE, { if (ok) onSave(name.trim()) }, DialogStyle.FILLED, enabled = ok),
        dismiss = DialogAction(PeopleText.CANCEL, onDismiss),
    ) {
        PersonNameField(name, { name = it }, onDone = { if (ok) onSave(name.trim()) }, modifier = Modifier.focusRequester(focus))
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/** A person's name as it is typed: the keyboard learns nothing, at most 40 characters. */
@Composable
internal fun PersonNameField(name: String, onName: (String) -> Unit, onDone: () -> Unit, modifier: Modifier = Modifier, help: String = PeopleText.NAME_HELP) {
    // The cursor starts after a name that is already there.
    var field by remember { mutableStateOf(TextFieldValue(name, TextRange(name.length))) }
    val value = if (field.text == name) field else TextFieldValue(name, TextRange(name.length))
    NoKeyboardLearning {
        OutlinedTextField(
            value = value,
            onValueChange = {
                field = it.copy(text = it.text.replace('\n', ' ').take(SmartPeople.MAX_NAME))
                onName(field.text)
            },
            singleLine = true,
            label = { Text("Name") },
            supportingText = {
                Row(Modifier.fillMaxWidth()) {
                    Text(help, Modifier.weight(1f))
                    Text("${name.length}/${SmartPeople.MAX_NAME}")
                }
            },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onDone() }),
            modifier = modifier.fillMaxWidth(),
        )
    }
}
