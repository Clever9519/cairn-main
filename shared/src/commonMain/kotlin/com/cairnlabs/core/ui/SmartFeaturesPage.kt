package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.SmartPause
import com.cairnlabs.core.backup.auto.grouped
import com.cairnlabs.core.format.v2.SmartPlace
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.smart.ModelDownload
import com.cairnlabs.core.smart.ModelList
import com.cairnlabs.core.smart.SmartFeature
import com.cairnlabs.core.smart.SmartProgress
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.GridView
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.WaterDrop
import com.cairnlabs.core.ui.theme.largeText

/*
 * The Smart features page (docs/SMART_SCREENS_SPEC.md, approved 2026-12-26). What each row and the progress card say is
 * worked out by pure functions, so it is tested without a screen.
 */

/** One line of "Search can find". [shard] is its [SmartShard] kind; [feature] its model, if any. */
internal enum class SmartRowKind(
    val shard: Long,
    val feature: SmartFeature?,
    val title: String,
    /** What it does, on its sheet. */
    val about: String,
    /** Its line when everything is read, in place of "Ready". */
    val examples: String,
) {
    TEXT(SmartShard.KIND_TEXT, SmartFeature.TEXT_READING, TEXT_READING_TITLE, "Finds photos, PDFs and scans by their words.", "receipt, sign, ID card"),
    THINGS(SmartShard.KIND_IMAGE_VECTORS, SmartFeature.PHOTO_SEARCH, PHOTO_SEARCH_TITLE, "Finds photos by what is in them, and sorts them into Categories.", "beach, dog, food"),
    PEOPLE(SmartShard.KIND_FACES, SmartFeature.FACES, FACES_TITLE, "Groups photos by person, to find by name.", "find photos by name"),
    COLOURS(SmartShard.KIND_COLOURS, null, COLOURS_TITLE, "Finds photos by their main colours.", "blue, red"),
    SPEECH(SmartShard.KIND_TRANSCRIPTS, SmartFeature.SPEECH, SPEECH_TITLE, "Turns recordings into text you can search.", "English"),
}

/** The new look's order: Text, Objects, People, Speech, Colours. */
internal fun pageOrder(rows: List<SmartRow>): List<SmartRow> =
    listOf(SmartRowKind.TEXT, SmartRowKind.THINGS, SmartRowKind.PEOPLE, SmartRowKind.SPEECH, SmartRowKind.COLOURS)
        .mapNotNull { kind -> rows.firstOrNull { it.kind == kind } }

/** A feature this build offers, as the page sees it. [saved]: how many items have a saved result, also while it is off. */
internal class SmartRow(
    val kind: SmartRowKind,
    val on: Boolean,
    val progress: SmartProgress? = null,
    val download: ModelDownload? = null,
    val saved: Int = 0,
)

/** A row's one state line, its colour, a download's bar and the button under it. */
internal data class RowState(
    val line: String,
    val tone: Tone = Tone.NEUTRAL,
    val bar: Float? = null,
    val action: String? = null,
    /** The line itself is what is tapped for [action]; no button under it. */
    val tapLine: Boolean = false,
)

private fun fraction(done: Long, total: Long) = if (total <= 0L) 0f else (done.toFloat() / total).coerceIn(0f, 1f)

internal fun rowState(row: SmartRow, pause: SmartPause?, reading: Boolean): RowState {
    val d = row.download?.takeIf { !it.ready }
    if (!row.on) {
        return RowState(
            when {
                row.saved > 0 -> "Off · ${grouped(row.saved)} already read"
                d != null && row.kind.feature != null -> "Off · ${ModelText.size(row.kind.feature)} download"
                else -> "Off"
            },
        )
    }
    if (d != null) {
        return when (d.state) {
            ModelDownload.State.DOWNLOADING -> RowState("Downloading, ${ModelText.ofTotal(d.doneBytes, d.totalBytes)}", bar = fraction(d.doneBytes, d.totalBytes))
            ModelDownload.State.QUEUED -> RowState("Waiting to download")
            ModelDownload.State.FAILED -> RowState("${stoppedShort(d.doneBytes)}. $TRY_AGAIN", Tone.WARN, action = TRY_AGAIN, tapLine = true)
            // Turned on by a backup or another phone, or cut short by the app closing: the button names the size.
            else -> RowState(
                if (d.doneBytes > 0L) stopped(d.doneBytes) else "Not downloaded yet",
                Tone.WARN,
                action = ModelText.neededButton(d.totalBytes - d.doneBytes),
            )
        }
    }
    val p = row.progress
    val speech = row.kind == SmartRowKind.SPEECH
    return when {
        p?.notSaved == true -> RowState(SmartText.NOT_SAVED, Tone.ERROR)
        p?.noModel == true -> RowState(SmartText.NOT_STARTED, Tone.WARN)
        p != null && p.left > 0 -> when {
            pause != null -> paused(pause)
            p.running || reading -> RowState("Reading, ${grouped(p.left)} left")
            else -> RowState("${grouped(p.done)} of ${grouped(p.total)} ready. The rest are read while Cairn is open.")
        }
        p != null && p.done < p.total -> RowState(
            "${grouped(p.done)} of ${grouped(p.total)} ready. " + listOfNotNull(
                if (p.failed > 0) "${p.failed} could not be read" else null,
                if (p.notHere > 0) "${p.notHere} ${if (p.notHere == 1) "is" else "are"} not on this phone" else null,
            ).joinToString(", "),
        )
        p == null && pause != null -> paused(pause)
        p == null && reading -> RowState("Waiting to be read")
        p == null -> RowState("On")
        else -> RowState(if (speech) "Ready · English" else row.kind.examples)
    }
}

private fun stoppedShort(done: Long): String {
    val mb = done / 1_000_000L
    return if (mb > 0L) "Stopped at $mb MB" else "Stopped"
}

private fun stopped(done: Long): String {
    val mb = done / 1_000_000L
    return if (mb > 0L) "Download stopped at $mb MB" else "Download stopped"
}

private fun paused(pause: SmartPause) = RowState(
    when (pause) {
        SmartPause.HOT -> "Paused while your phone cools down"
        SmartPause.BATTERY_LOW -> "Paused while the battery is low"
    },
    Tone.WARN,
)

/** The card on top while something is really read or downloaded. */
internal data class ReadingCard(val title: String, val count: String?, val fraction: Float?)

/** Null unless [ReadNow.holds]: the same truth that lets the screen be kept on. */
internal fun readingCard(rows: List<SmartRow>, pause: SmartPause?, reading: Boolean): ReadingCard? {
    val on = rows.filter { it.on }
    if (!ReadNow.holds(on.map { FeatureProgress(it.kind.title, it.progress, it.download) }, reading, pause)) return null
    leftToRead(on)?.let { return it }
    val busy = on.mapNotNull { it.download?.takeIf { d -> d.busy } }
    if (busy.isNotEmpty()) {
        val done = busy.sumOf { it.doneBytes }
        val total = busy.sumOf { it.totalBytes }
        return ReadingCard(DOWNLOADING_MODELS, ModelText.ofTotal(done, total), fraction(done, total))
    }
    val onlySpeech = on.all { it.kind == SmartRowKind.SPEECH }
    return ReadingCard(if (onlySpeech) READING_RECORDINGS else SmartText.READ_TITLE, null, null)
}

/** How far the features that are [on] and still have something to read are; null when none has. */
private fun leftToRead(on: List<SmartRow>): ReadingCard? {
    val pending = on.filter { row ->
        val p = row.progress
        p != null && p.left > 0 && !p.noModel && !p.notSaved && row.download?.ready != false
    }
    // Recordings are never added to photos: they are counted only once no photo is left.
    val speech = pending.filter { it.kind == SmartRowKind.SPEECH }
    val photos = pending - speech.toSet()
    val counted = photos.ifEmpty { speech }.mapNotNull { it.progress }
    if (counted.isEmpty()) return null
    val total = counted.maxOf { it.total }
    val done = counted.minOf { it.done }
    val title = if (photos.isEmpty()) READING_RECORDINGS else SmartText.READ_TITLE
    return ReadingCard(title, "${grouped(done)} of ${grouped(total)}", fraction(done.toLong(), total.toLong()))
}

/** The new look's card on top: [readingCard] with its switch ([keepOn]), else paused, else all read, else none. */
internal data class TopCard(val card: ReadingCard, val keepOn: Boolean)

internal fun topCard(rows: List<SmartRow>, pause: SmartPause?, reading: Boolean): TopCard? {
    readingCard(rows, pause, reading)?.let { return TopCard(it, keepOn = true) }
    val on = rows.filter { it.on }
    if (pause != null) {
        val left = leftToRead(on) ?: return null
        return TopCard(left.copy(title = if (pause == SmartPause.HOT) PAUSED_HOT else PAUSED_BATTERY), keepOn = false)
    }
    val allRead = on.all { row ->
        val p = row.progress
        p != null && !p.noModel && !p.notSaved && p.done >= p.total && row.download?.ready != false
    }
    val total = on.filter { it.kind != SmartRowKind.SPEECH }.mapNotNull { it.progress?.total }.maxOrNull() ?: 0
    if (!allRead || total == 0) return null
    return TopCard(ReadingCard(ALL_READY, "${grouped(total)} of ${grouped(total)}", 1f), keepOn = false)
}

/** The screen and auto-lock are held only with all three: this page shows, its switch is on, and something really runs. */
internal fun keepsScreenOn(showing: Boolean, switchOn: Boolean, card: ReadingCard?): Boolean = showing && switchOn && card != null

internal const val READING_RECORDINGS = "Reading your recordings"
internal const val DOWNLOADING_MODELS = "Downloading models"
internal const val KEEP_SCREEN_ON = "Keep the screen on"
internal const val KEEP_SCREEN_ON_HOW = "The vault stays open on this page."
const val TRY_AGAIN = "Try again"
internal const val PAUSED_HOT = "Paused, phone is hot"
internal const val PAUSED_BATTERY = "Paused, battery is low"
internal const val ALL_READY = "All your photos are ready"
internal const val MADE_FOR_YOU = "Made for you"
internal const val ON_THIS_PHONE = "On this phone"
internal const val DOWNLOADS_TITLE = "Downloads"
internal const val WHERE_TITLE = "Where they show"
internal const val WHERE_NOTE = "Hiding deletes nothing. Search still finds them."
internal const val IN_PHOTOS = "In Photos"
internal const val IN_SEARCH = "In search"
internal const val OFF_LINE = "Off"
internal const val SEARCH_CAN_FIND = "Search can find"
internal const val HOW_IT_WORKS = "How it works"
internal const val HOW_IT_WORKS_DETAIL = "Private, on this phone only"
internal const val OFF_KEEPS = "When off, search ignores it. What was read is kept."
internal const val DELETE_FOUND = "Delete what was found"
internal const val SMART_NOT_DELETED = "That could not be deleted. Try again."

internal fun peopleCount(n: Int) = if (n == 1) "1 person" else "$n people"

internal fun groupCount(n: Int) = if (n == 1) "1 group" else "$n groups"

internal fun categoriesCount(n: Int) = if (n == 1) "1 category" else "$n categories"

/** "Where they show" under its row: whether either of the two shows in Photos, and in search. */
internal fun whereLine(shown: Set<SmartPlace>): String {
    val photos = SmartPlace.PEOPLE_IN_PHOTOS in shown || SmartPlace.CATEGORIES_IN_PHOTOS in shown
    val search = SmartPlace.PEOPLE_IN_SEARCH in shown || SmartPlace.CATEGORIES_IN_SEARCH in shown
    return when {
        photos && search -> "Photos and search"
        photos -> "Photos only"
        search -> "Search only"
        else -> "Hidden"
    }
}

/** The sheet's delete question. */
internal const val DELETE_QUESTION = "$DELETE_FOUND?"

internal fun deleteText(kind: SmartRowKind) =
    "${kind.title} turns off. Turning it on reads everything again. Your photos and recordings stay." +
        if (kind == SmartRowKind.PEOPLE) " Names are deleted too." else ""

/** The sheet's rows, label to value. */
internal fun sheetRows(row: SmartRow): List<Pair<String, String>> = buildList {
    val p = row.progress
    if (row.on && p != null && p.total > 0) add("Ready" to "${grouped(p.done)} of ${grouped(p.total)}") else if (row.saved > 0) add("Saved" to grouped(row.saved))
    if (row.kind == SmartRowKind.TEXT || row.kind == SmartRowKind.SPEECH) add("Language" to "English")
    val feature = row.kind.feature
    val download = when {
        feature == null -> "None needed"
        row.download == null || row.download.ready -> "${ModelText.size(feature)}, on this phone"
        row.download.busy -> "${ModelText.size(feature)}, downloading"
        else -> "${ModelText.size(feature)}, not downloaded"
    }
    add("Download" to download)
}

internal val SmartRowKind.icon: ImageVector
    get() = when (this) {
        SmartRowKind.TEXT -> VaultIcons.Description
        SmartRowKind.THINGS -> VaultIcons.Image
        SmartRowKind.PEOPLE -> VaultIcons.Person
        SmartRowKind.COLOURS -> VaultIcons.WaterDrop
        SmartRowKind.SPEECH -> VaultIcons.Mic
    }

/**
 * The page's content, inside the Smart search group page. [showing] is false once the page is being left: the screen is
 * kept on only while something is read or downloaded ([readingCard]), its switch is on and this page shows.
 */
@Composable
internal fun SmartFeaturesContent(
    rows: List<SmartRow>,
    pause: SmartPause?,
    reading: Boolean,
    showing: Boolean,
    onKeepScreenOn: (Boolean) -> Unit,
    onSwitch: (SmartRowKind, Boolean) -> Unit,
    onDownload: (SmartFeature) -> Unit,
    onDelete: (SmartRowKind) -> Unit,
    peopleCount: Int?,
    onPeople: (() -> Unit)?,
    categoryCount: Int?,
    onCategories: (() -> Unit)?,
    memories: Boolean?,
    onMemories: (Boolean) -> Unit,
    /** Bytes of model files here; 0 hides the old look's "Downloads". */
    modelBytes: Long,
    onRemoveModels: (() -> Unit)?,
    /** "Where they show", new look: the places that show People and Categories; null while no vault is open. */
    smartPlaces: Set<SmartPlace>? = null,
    onSmartPlace: (SmartPlace, Boolean) -> Unit = { _, _ -> },
    /** The new look's Downloads page; null while pages wait for an import. */
    onDownloads: (() -> Unit)? = null,
    /** Tests: the sheet or question to open with. */
    openSheet: SmartRowKind? = null,
) {
    val ember = emberUi()
    val card = readingCard(rows, pause, reading)
    val top = if (ember) topCard(rows, pause, reading) else card?.let { TopCard(it, keepOn = true) }
    // Off each time the page opens (never saved).
    var keepOn by remember { mutableStateOf(false) }
    val hold = keepsScreenOn(showing, keepOn, card)
    val screenOn by rememberUpdatedState(onKeepScreenOn)
    LaunchedEffect(hold) { screenOn(hold) }
    DisposableEffect(Unit) { onDispose { screenOn(false) } }
    fun leave(open: () -> Unit) {
        keepOn = false
        screenOn(false)
        open()
    }
    var sheet by remember { mutableStateOf(openSheet) }
    var asking by remember { mutableStateOf<SmartRowKind?>(null) }
    var how by remember { mutableStateOf(false) }
    var where by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    val memoriesRow: @Composable () -> Unit = {
        val on = memories == true
        PageRow(
            VaultIcons.Timer, MEMORIES_TITLE, MEMORIES_DETAIL,
            Modifier.toggleable(on, enabled = memories != null, role = Role.Switch, onValueChange = onMemories),
        ) { VaultSwitch(on, onCheckedChange = null, enabled = memories != null) }
    }
    val howRow: @Composable () -> Unit = {
        PageRow(VaultIcons.Info, HOW_IT_WORKS, HOW_IT_WORKS_DETAIL, Modifier.clickable(role = Role.Button) { how = true }) { Chevron() }
    }

    Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (top != null) ProgressCard(top, keepOn) { keepOn = it }

        // The old look's two cards, for what is on.
        val people = onPeople?.takeIf { !ember && rows.any { it.kind == SmartRowKind.PEOPLE && it.on } }
        val categories = onCategories?.takeIf { !ember && rows.any { it.kind == SmartRowKind.THINGS && it.on } }
        if (people != null || categories != null) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val stack = largeText() || maxWidth < 280.dp
                val cards: @Composable (Modifier) -> Unit = { m ->
                    if (people != null) PlaceCard(VaultIcons.Person, PeopleText.TITLE, peopleCount?.let(::peopleCount), m) { leave(people) }
                    if (categories != null) PlaceCard(VaultIcons.GridView, SmartText.CATEGORIES, categoryCount?.let(::groupCount), m) { leave(categories) }
                }
                if (stack) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { cards(Modifier.fillMaxWidth()) }
                } else {
                    Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        cards(Modifier.weight(1f).fillMaxHeight())
                    }
                }
            }
        }

        if (rows.isNotEmpty()) {
            Column {
                SectionHeading(SEARCH_CAN_FIND)
                ListGroup {
                    for (row in if (ember) pageOrder(rows) else rows) {
                        FeatureRow(
                            row, rowState(row, pause, reading),
                            onOpen = { sheet = row.kind },
                            onSwitch = { onSwitch(row.kind, it) },
                            onAction = { row.kind.feature?.let(onDownload) },
                        )
                    }
                }
            }
        }

        if (ember) {
            Column {
                SectionHeading(MADE_FOR_YOU)
                ListGroup {
                    // Also while off: each page says how to turn it on.
                    if (onPeople != null) {
                        val on = rows.any { it.kind == SmartRowKind.PEOPLE && it.on }
                        PageRow(
                            VaultIcons.Person, PeopleText.TITLE, if (on) peopleCount?.let(::peopleCount) else OFF_LINE,
                            Modifier.clickable(role = Role.Button) { leave(onPeople) },
                        ) { Chevron() }
                    }
                    if (onCategories != null) {
                        val on = rows.any { it.kind == SmartRowKind.THINGS && it.on }
                        PageRow(
                            VaultIcons.PhotoLibrary, SmartText.CATEGORIES, if (on) categoryCount?.let(::categoriesCount) else OFF_LINE,
                            Modifier.clickable(role = Role.Button) { leave(onCategories) },
                        ) { Chevron() }
                    }
                    if (smartPlaces != null && (onPeople != null || onCategories != null)) {
                        PageRow(VaultIcons.Visibility, WHERE_TITLE, whereLine(smartPlaces), Modifier.clickable(role = Role.Button) { where = true }) { Chevron() }
                    }
                    memoriesRow()
                }
            }
            Column {
                SectionHeading(ON_THIS_PHONE)
                ListGroup {
                    if (rows.any { it.kind.feature != null }) {
                        val line = if (rows.any { it.on && it.download?.busy == true }) "Downloading" else "${ModelList.megabytes(modelBytes)} on this phone"
                        PageRow(
                            VaultIcons.HardDrive, DOWNLOADS_TITLE, line,
                            Modifier.clickable(enabled = onDownloads != null, role = Role.Button) { onDownloads?.let(::leave) },
                        ) { Chevron() }
                    }
                    howRow()
                }
            }
        } else {
            ListGroup {
                memoriesRow()
                howRow()
                if (onRemoveModels != null && modelBytes > 0L) {
                    PageRow(
                        VaultIcons.HardDrive, DOWNLOADS_TITLE, "${ModelList.megabytes(modelBytes)} on this phone",
                        Modifier.clickable(role = Role.Button) { removing = true },
                    ) { Chevron() }
                }
            }
        }
    }

    sheet?.let { kind ->
        val row = rows.firstOrNull { it.kind == kind }
        if (row != null) {
            VaultSheet(onDismiss = { sheet = null }) {
                FeatureDetails(row, onDelete = { sheet = null; asking = kind })
            }
        }
    }
    asking?.let { kind ->
        VaultDialog(
            title = DELETE_QUESTION,
            onDismiss = { asking = null },
            confirm = DialogAction("Delete", { asking = null; onDelete(kind) }, DialogStyle.DANGER),
            dismiss = DialogAction(ModelText.CANCEL, { asking = null }),
            text = deleteText(kind),
            tone = Tone.ERROR,
        )
    }
    if (how) {
        if (ember) HowSmartSheet { how = false } else InfoSheet(HOW_IT_WORKS, "$SMART_HOW\n\n$SMART_FOOTER") { how = false }
    }
    if (where && smartPlaces != null) {
        VaultSheet(onDismiss = { where = false }, title = WHERE_TITLE) { WhereTheyShow(smartPlaces, onSmartPlace) }
    }
    if (removing && onRemoveModels != null) {
        VaultDialog(
            title = ModelText.REMOVE_ASK_TITLE,
            onDismiss = { removing = false },
            confirm = DialogAction(ModelText.REMOVE_YES, { removing = false; onRemoveModels() }, DialogStyle.DANGER),
            dismiss = DialogAction(ModelText.CANCEL, { removing = false }),
            text = ModelText.removeAskText(modelBytes),
            tone = Tone.ERROR,
        )
    }
}

/** The new look's "How it works": the introduction's title and rows, then the two texts in full. */
@Composable
private fun HowSmartSheet(onDismiss: () -> Unit) {
    VaultSheet(onDismiss = onDismiss, title = SmartText.INTRO_TITLE) {
        SmartIntroRows()
        Text("$SMART_HOW\n\n$SMART_FOOTER", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp))
        Spacer(Modifier.height(16.dp))
        PrimaryAction("Got it", onDismiss)
    }
}

@Composable
internal fun WhereTheyShow(shown: Set<SmartPlace>, onPlace: (SmartPlace, Boolean) -> Unit) {
    val groups = listOf(
        Triple(PeopleText.TITLE, SmartPlace.PEOPLE_IN_PHOTOS to "People in the albums row", SmartPlace.PEOPLE_IN_SEARCH to "Faces before you type"),
        Triple(SmartText.CATEGORIES, SmartPlace.CATEGORIES_IN_PHOTOS to "Categories in the albums row", SmartPlace.CATEGORIES_IN_SEARCH to "Categories before you type"),
    )
    for ((title, photos, search) in groups) {
        SectionHeading(title)
        ListGroup(Modifier.padding(bottom = 16.dp)) {
            for ((label, place) in listOf(IN_PHOTOS to photos, IN_SEARCH to search)) {
                val on = place.first in shown
                PageRow(
                    null, label, place.second,
                    Modifier.toggleable(on, role = Role.Switch, onValueChange = { onPlace(place.first, it) }),
                ) { VaultSwitch(on, onCheckedChange = null) }
            }
        }
    }
    Text(WHERE_NOTE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun SectionHeading(text: String) {
    Text(
        text,
        style = if (emberUi()) Ember.type.sectionLabel else MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, bottom = 8.dp).semantics { heading() },
    )
}

@Composable
private fun Chevron() =
    Icon(VaultIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))

/** One of the rows under the features, in the features' look. [act]: what a tap on it does. */
@Composable
internal fun PageRow(icon: ImageVector?, title: String, detail: String?, act: Modifier, end: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(cardFill()).then(act).heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (icon != null && !largeText()) RoundTile(icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = rowTitle(), color = MaterialTheme.colorScheme.onSurface)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        end()
    }
}

@Composable
internal fun cardFill() = if (emberUi()) Ember.colors.surface1 else MaterialTheme.colorScheme.surfaceContainer

@Composable
internal fun rowTitle() = if (emberUi()) Ember.type.rowTitle else MaterialTheme.typography.titleSmall

/** What is behind a row's icon: the new look's grey square, as in the left menu, or the old one's coral circle. Decorative. */
@Composable
internal fun RoundTile(icon: ImageVector) {
    if (emberUi()) {
        IconTile(icon, Tone.NEUTRAL)
        return
    }
    val (container, content) = toneTile(Tone.INFO)
    Box(Modifier.size(40.dp).background(container, CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(21.dp))
    }
}

@Composable
private fun ProgressCard(top: TopCard, keepOn: Boolean, onKeepOn: (Boolean) -> Unit) {
    val card = top.card
    // The new look puts the count under the title.
    val stacked = largeText() || emberUi()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    ListGroup {
        Column(Modifier.fillMaxWidth().background(cardFill()).padding(16.dp)) {
            Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                val title: @Composable (Modifier) -> Unit = { m ->
                    Text(card.title, style = rowTitle().copy(fontWeight = FontWeight.Bold), color = MaterialTheme.colorScheme.onSurface, modifier = m)
                }
                val count: @Composable () -> Unit = {
                    card.count?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = muted) }
                }
                if (stacked) {
                    title(Modifier.fillMaxWidth())
                    count()
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        title(Modifier.weight(1f))
                        count()
                    }
                }
                card.fraction?.let { f ->
                    LinearProgressIndicator(
                        progress = { f },
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        color = toneTile(Tone.INFO).second,
                        drawStopIndicator = {},
                    )
                }
            }
            if (top.keepOn) Row(
                Modifier.fillMaxWidth().toggleable(keepOn, role = Role.Switch, onValueChange = onKeepOn).padding(top = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(KEEP_SCREEN_ON, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                    Text(KEEP_SCREEN_ON_HOW, style = MaterialTheme.typography.bodySmall, color = muted)
                }
                VaultSwitch(keepOn, onCheckedChange = null)
            }
        }
    }
}

@Composable
private fun PlaceCard(icon: ImageVector, title: String, line: String?, modifier: Modifier, onClick: () -> Unit) {
    ListGroup(modifier) {
        Row(
            Modifier.fillMaxWidth().background(cardFill()).clickable(role = Role.Button, onClick = onClick)
                .heightIn(min = 68.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(icon, contentDescription = null, tint = toneTile(Tone.INFO).second, modifier = Modifier.size(24.dp))
            Column {
                Text(title, style = rowTitle(), color = MaterialTheme.colorScheme.onSurface)
                if (line != null) Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** A tap on the row opens its sheet; the switch takes its own taps and carries the feature's name. */
@Composable
internal fun FeatureRow(row: SmartRow, state: RowState, onOpen: () -> Unit, onSwitch: (Boolean) -> Unit, onAction: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(cardFill()).clickable(role = Role.Button, onClick = onOpen)
            .heightIn(min = 72.dp).padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // With large text the words need the room the circle takes.
        if (!largeText()) RoundTile(row.kind.icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(row.kind.title, style = rowTitle(), color = MaterialTheme.colorScheme.onSurface)
            Text(
                state.line,
                style = MaterialTheme.typography.bodySmall,
                color = if (state.tone == Tone.NEUTRAL) MaterialTheme.colorScheme.onSurfaceVariant else toneTile(state.tone).second,
                modifier = if (state.tapLine) Modifier.clickable(role = Role.Button, onClick = onAction).heightIn(min = 40.dp).padding(top = 10.dp, end = 12.dp) else Modifier,
            )
            state.bar?.let { f ->
                LinearProgressIndicator(
                    progress = { f },
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    color = toneTile(Tone.INFO).second,
                    drawStopIndicator = {},
                )
            }
            state.action?.takeIf { !state.tapLine }?.let { label ->
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    color = toneTile(Tone.INFO).second,
                    modifier = Modifier.clickable(role = Role.Button, onClick = onAction).heightIn(min = 40.dp).padding(top = 10.dp, end = 12.dp),
                )
            }
        }
        VaultSwitch(row.on, onCheckedChange = onSwitch, modifier = Modifier.semantics { contentDescription = row.kind.title })
    }
}

/** The sheet of a row: what it does, how far it is, its download, and deleting what it saved. */
@Composable
internal fun FeatureDetails(row: SmartRow, onDelete: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        RoundTile(row.kind.icon)
        Text(
            row.kind.title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
    }
    Text(row.kind.about, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 14.dp, bottom = 16.dp))
    val values = sheetRows(row)
    if (values.isNotEmpty()) {
        ListGroup {
            for ((label, value) in values) ListRow(title = label, value = value)
        }
    }
    Text(OFF_KEEPS, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp))
    if (row.saved > 0) {
        val danger = toneTile(Tone.ERROR).second
        Spacer(Modifier.height(16.dp))
        ListGroup {
            Row(
                Modifier.fillMaxWidth().background(cardFill()).clickable(role = Role.Button, onClick = onDelete)
                    .heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            ) {
                Icon(VaultIcons.Delete, contentDescription = null, tint = danger, modifier = Modifier.size(20.dp))
                Text(DELETE_FOUND, style = MaterialTheme.typography.labelLarge, color = danger)
            }
        }
    }
}
