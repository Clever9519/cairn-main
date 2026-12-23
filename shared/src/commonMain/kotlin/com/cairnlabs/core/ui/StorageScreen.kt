package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.storage.DuplicateGroup
import com.cairnlabs.core.storage.StorageModel
import com.cairnlabs.core.storage.StorageReport
import com.cairnlabs.core.ui.theme.Brand
import com.cairnlabs.core.ui.theme.LocalVaultAccents
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.limits.LimitKind
import com.cairnlabs.core.ui.theme.riseIn
import com.cairnlabs.core.ui.theme.tabular

/**
 * P16.6: what the vault holds and the phone has left, and copies found byte for byte. The look is the Storage
 * board's (P21.8a): the total, a bar by type with its legend, then Recently deleted and Duplicates.
 */
@Composable
fun StorageScreen(
    model: StorageModel,
    onBack: () -> Unit,
    onOpenRecentlyDeleted: () -> Unit,
    modifier: Modifier = Modifier,
    /** The area has no Pro: photos, videos and files are shown against their free limits (Phase 11 §4.1). */
    limited: Boolean = false,
    /** P33.12: the switch for the question after an import from Files; null: no such switch (Android, for now). */
    asksAboutOriginals: Boolean? = null,
    onAsksAboutOriginals: (Boolean) -> Unit = {},
) {
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmEmpty by remember { mutableStateOf(false) }
    val appBar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Box(modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .nestedScroll(appBar.nestedScrollConnection),
        ) {
            LargeFlexibleTopAppBar(
                title = { Text("Storage") },
                navigationIcon = { VaultIconButton(onClick = onBack) { Icon(VaultIcons.ArrowBack, contentDescription = "Back") } },
                scrollBehavior = appBar,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
            Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
                Column(
                    Modifier
                        .widthIn(max = 640.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .navigationBarsPadding()
                        // Room under the last button for the Undo bar.
                        .padding(bottom = if (model.moved.isEmpty()) 32.dp else 104.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val report = model.report
                    if (report == null) {
                        Text("Reading…", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 4.dp))
                    } else {
                        Usage(report, limited)
                    }

                    GroupLabel("Clean up", Modifier.semantics { heading() })
                    // P16.2: what deleting has not yet freed. Open it to restore, or Empty to free the room.
                    if (report != null) {
                        ListGroup {
                            ListRow(
                                title = "Recently deleted",
                                icon = VaultIcons.Delete,
                                detail = recentlyDeletedLine(report.recentlyDeleted, report.recentlyDeletedBytes),
                                end = RowEnd.Action("Empty", { confirmEmpty = true }, enabled = report.recentlyDeleted > 0 && !model.deleting),
                                onClick = onOpenRecentlyDeleted,
                            )
                        }
                    }
                    Duplicates(model, onMove = { confirmDelete = true })
                    if (asksAboutOriginals != null) {
                        GroupLabel("Adding files", Modifier.semantics { heading() })
                        ListGroup {
                            ListRow(
                                title = "Offer to Delete Originals",
                                icon = VaultIcons.Delete,
                                detail = "Asks after you add files from the Files app. Off keeps the originals without asking.",
                                end = RowEnd.Toggle(asksAboutOriginals, onAsksAboutOriginals),
                            )
                        }
                    }
                }
            }
        }
        // P21.8a: the copies just moved can be brought back for a few seconds.
        UndoBar(
            shown = model.moved,
            onUndo = { model.undoDelete() },
            onTimeout = model::clearUndo,
            text = movedCopiesText(model.moved.size),
            modifier = Modifier.align(Alignment.BottomCenter).widthIn(max = 640.dp).navigationBarsPadding().padding(bottom = 12.dp),
        )
    }

    if (confirmEmpty) {
        val n = model.report?.recentlyDeleted ?: 0
        DeleteForGoodDialog(
            title = "Empty Recently deleted?",
            text = emptyRecentlyDeletedText(n),
            confirmLabel = "Empty",
            onConfirm = {
                confirmEmpty = false
                model.emptyRecentlyDeleted()
            },
            onDismiss = { confirmEmpty = false },
        )
    }
    if (confirmDelete) {
        val n = model.extraCount
        VaultDialog(
            title = if (n == 1) "Move 1 extra copy to Recently deleted?" else "Move $n extra copies to Recently deleted?",
            onDismiss = { confirmDelete = false },
            confirm = DialogAction(
                "Move",
                {
                    confirmDelete = false
                    model.deleteExtraCopies()
                },
                DialogStyle.DANGER,
            ),
            dismiss = DialogAction("Cancel", { confirmDelete = false }),
            text = "The copy marked Keep stays in each group, and joins any album the others were in. The others move to " +
                "Recently deleted, where they are kept for 30 days and then deleted for good.",
            icon = VaultIcons.Delete,
            tone = Tone.ERROR,
        )
    }
}

/* ---- The total, the bar and the legend ---- */

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Usage(report: StorageReport, limited: Boolean) {
    val scheme = MaterialTheme.colorScheme
    // Figures only, so they rise in (the duplicates below hold still: they are the vault's own items).
    Column(Modifier.padding(horizontal = 4.dp).riseIn(0), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        // With large text the words move under the size instead of squeezing beside it.
        FlowRow(Modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(fileSize(report.onDisk), style = MaterialTheme.typography.displayMedium, modifier = Modifier.alignByBaseline())
            Text("in your vault", style = MaterialTheme.typography.titleSmall, color = scheme.onSurfaceVariant, modifier = Modifier.alignByBaseline())
        }
        Text(storageItemsLine(report), style = MaterialTheme.typography.bodyMedium.tabular(), color = scheme.onSurfaceVariant)
    }
    val parts = storageParts(report, limited)
    UsageBar(parts, Modifier.riseIn(1))
    // The legend names every colour and its size, so the bar is never the only place a figure is.
    ListGroup(Modifier.riseIn(2)) {
        for (part in parts) LegendRow(part)
    }
    // P26.3 (upsell C, #10): from half of a free limit, the counters and a way to Pro, on this page only.
    val nudge = if (limited) storageNudge(report) else null
    if (nudge != null) {
        var getPro by remember { mutableStateOf(false) }
        if (getPro) ProSheet(ProReason.None) { getPro = false }
        ListGroup(Modifier.riseIn(3)) {
            ListRow(nudge, icon = VaultIcons.StarFilled, tone = Tone.INFO, value = GET_PRO, end = RowEnd.Chevron, onClick = { getPro = true })
        }
    }
    ListGroup(Modifier.riseIn(3)) {
        ListRow("Free on this phone", icon = VaultIcons.HardDrive, detail = fileSize(report.free))
    }
    Text(
        STORAGE_SIZES_NOTE,
        style = MaterialTheme.typography.bodySmall,
        color = scheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}

/** The bar by type: a segment per kind that takes room, as wide as its share. Decorative; the legend says it all. */
@Composable
private fun UsageBar(parts: List<StoragePart>, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .height(16.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clearAndSetSemantics { },
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        for ((kind, weight) in storageBar(parts)) {
            Box(Modifier.weight(weight).fillMaxHeight().background(partColor(kind)))
        }
    }
}

@Composable
private fun LegendRow(part: StoragePart) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .background(scheme.surfaceContainer)
            .semantics(mergeDescendants = true) {}
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Edged, so the palest swatch (thumbnails) still shows on a light card.
        Box(Modifier.size(12.dp).background(partColor(part.kind), RoundedCornerShape(4.dp)).border(1.dp, scheme.outlineVariant, RoundedCornerShape(4.dp)))
        Column(Modifier.weight(1f)) {
            Text(part.kind.label, style = MaterialTheme.typography.titleSmall)
            if (part.detail != null) Text(part.detail, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
        Text(
            fileSize(part.bytes),
            style = MaterialTheme.typography.bodyMedium.tabular(),
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.End,
        )
    }
}

@Composable
private fun partColor(kind: StorageKind): Color {
    val scheme = MaterialTheme.colorScheme
    return when (kind) {
        StorageKind.PHOTOS -> scheme.primary
        StorageKind.VIDEOS -> Brand.GradientEnd
        StorageKind.RECORDINGS -> LocalVaultAccents.current.ok
        StorageKind.NOTES -> scheme.secondary
        StorageKind.FILES -> scheme.tertiary
        StorageKind.OTHER -> scheme.outline
        StorageKind.DELETED -> scheme.onSurfaceVariant.copy(alpha = 0.45f)
        // Not on the bar: its swatch is the bar's own empty colour.
        StorageKind.THUMBNAILS, StorageKind.OVERHEAD -> scheme.surfaceContainerHighest
    }
}

/* ---- Duplicates ---- */

@Composable
private fun Duplicates(model: StorageModel, onMove: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    ListGroup {
        ListRow(
            "Duplicates",
            icon = VaultIcons.PhotoLibrary,
            detail = "Finds items that are the same file, byte for byte, by opening them side by side. Nothing is deleted unless you choose.",
        )
    }
    if (model.checking) {
        WavyBar(progress = { model.progress }, modifier = Modifier.fillMaxWidth())
        QuietAction("Stop", model::cancel, Modifier.fillMaxWidth())
    } else {
        TonalAction(if (model.duplicates == null) "Find duplicates" else "Check again", model::findDuplicates, enabled = !model.deleting)
    }
    model.message?.let { NoticeCard(it, onDismiss = model::dismissMessage) }
    val groups = model.duplicates ?: return
    if (model.checking) return
    if (groups.isEmpty()) {
        Box(Modifier.fillMaxWidth().padding(top = 12.dp), contentAlignment = Alignment.Center) {
            EmptyState(CatPose.Asleep, "No duplicates.", body = "Every item in your vault is one of a kind.", rises = false)
        }
        return
    }
    Text(
        "The copy marked Keep stays. Tap another to keep that one instead.",
        style = MaterialTheme.typography.bodyMedium,
        color = scheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
    for (group in groups) DuplicateCard(group, model)
    PrimaryAction("Move ${countOf(model.extraCount, "extra copy", "extra copies")} to Recently deleted", onMove, enabled = !model.deleting)
    Text(
        "They stay in Recently deleted for 30 days first.",
        style = MaterialTheme.typography.bodySmall,
        color = scheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** One group of true copies: a row each; the one kept is marked Keep. */
@Composable
private fun DuplicateCard(group: DuplicateGroup, model: StorageModel) {
    val scheme = MaterialTheme.colorScheme
    Surface(color = scheme.surfaceContainer, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 8.dp)) {
            Text(
                "${group.items.size} copies, ${fileSize(group.items.first().plaintextSize)} each",
                style = MaterialTheme.typography.titleSmall.tabular(),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            for (item in group.items) {
                val kept = model.kept(group) == item.id
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(selected = kept, role = Role.RadioButton, onClick = { model.choose(group, item.id) })
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // The row is the control, so the button only shows its state.
                    RadioButton(selected = kept, onClick = null)
                    Column(Modifier.weight(1f)) {
                        Text(duplicateKindName(item.mediaType), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Added ${formatDate(item.addedAt)}" + if (item.albumIds.isNotEmpty()) ", in ${countOf(item.albumIds.size, "album")}" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    if (kept) {
                        Text(
                            "Keep",
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onPrimary,
                            modifier = Modifier.background(scheme.primary, CircleShape).padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

/* ---- What the page says ---- */

/** The kinds on the storage page, in the order of the bar and its legend. */
internal enum class StorageKind(val label: String) {
    PHOTOS("Photos"),
    VIDEOS("Videos"),
    RECORDINGS("Recordings"),
    NOTES("Notes"),
    FILES("Files"),
    OTHER("Other items"),
    DELETED("Recently deleted"),
    THUMBNAILS("Thumbnails"),

    /** What the files above leave of the vault's size on the phone: encryption's room and the index (P26.7, M11). */
    OVERHEAD("Encryption and index"),
}

/** One row of the legend: [detail] is the count, where a count means something. */
internal data class StoragePart(val kind: StorageKind, val detail: String?, val bytes: Long)

/** Every kind the vault holds a figure for. "Other items" and "Recently deleted" show only when there are some. */
internal fun storageParts(report: StorageReport, limited: Boolean = false): List<StoragePart> = buildList {
    fun against(count: Int, kind: LimitKind, word: String): String = when {
        !limited -> countOf(count, word)
        count <= kind.free -> "$count of ${kind.free} ${kind.many}"
        // More than the free limit (the trial ended, or a restore): all of them are kept, so no "of".
        else -> "${countOf(count, word)} · free limit ${kind.free}"
    }
    add(StoragePart(StorageKind.PHOTOS, against(report.photos, LimitKind.PHOTOS, "photo"), report.photoBytes))
    add(StoragePart(StorageKind.VIDEOS, against(report.videos, LimitKind.VIDEOS, "video"), report.videoBytes))
    add(StoragePart(StorageKind.RECORDINGS, countOf(report.recordings, "recording"), report.recordingBytes))
    add(StoragePart(StorageKind.NOTES, countOf(report.notes, "note"), report.noteBytes))
    add(StoragePart(StorageKind.FILES, against(report.files, LimitKind.FILES, "file"), report.fileBytes))
    if (report.others > 0) add(StoragePart(StorageKind.OTHER, countOf(report.others, "item"), report.otherBytes))
    if (report.recentlyDeleted > 0) {
        add(StoragePart(StorageKind.DELETED, countOf(report.recentlyDeleted, "item"), report.recentlyDeletedBytes))
    }
    add(StoragePart(StorageKind.THUMBNAILS, null, report.thumbnailBytes))
    // P26.7 (M11): the rows add up to the total above them.
    val rest = report.onDisk - sumOf { it.bytes }
    if (rest > 0) add(StoragePart(StorageKind.OVERHEAD, null, rest))
}

/** The smallest share a segment of the bar is drawn at, so a few notes beside many videos can still be seen. */
internal const val MIN_BAR_SHARE = 0.015f

/**
 * The bar's segments and their weights: each kind that takes room, by its share of them all. Thumbnails are not on
 * it: they belong to the other kinds' items.
 */
internal fun storageBar(parts: List<StoragePart>): List<Pair<StorageKind, Float>> {
    val shown = parts.filter { it.kind != StorageKind.THUMBNAILS && it.kind != StorageKind.OVERHEAD && it.bytes > 0 }
    val total = shown.sumOf { it.bytes }
    return shown.map { it.kind to (it.bytes.toDouble() / total).toFloat().coerceAtLeast(MIN_BAR_SHARE) }
}

/** Under the total: "12 items · 3 in Recently deleted" (P26.1, M11). The first count leaves Recently deleted out. */
internal fun storageItemsLine(report: StorageReport): String {
    val items = report.photos + report.videos + report.recordings + report.notes + report.files + report.others
    val deleted = if (report.recentlyDeleted == 0) "Recently deleted is empty" else "${report.recentlyDeleted} in Recently deleted"
    return "${countOf(items, "item")} · $deleted"
}

/**
 * "92 of 100 photos · 9 of 10 videos" for each kind at half of its free limit or more (P26.3, upsell C); null when none
 * is. Only counts, never a price.
 */
internal fun storageNudge(report: StorageReport): String? {
    val used = listOf(
        Triple(LimitKind.PHOTOS, report.photos, "photos"),
        Triple(LimitKind.VIDEOS, report.videos, "videos"),
        Triple(LimitKind.FILES, report.files, "files"),
    ).filter { (kind, count, _) -> count * 2 >= kind.free }
    if (used.isEmpty()) return null
    return used.joinToString(" · ") { (kind, count, word) -> if (count <= kind.free) "$count of ${kind.free} $word" else "$count $word" }
}

internal const val STORAGE_SIZES_NOTE =
    "Sizes are as they take room on this phone, encrypted. The rows add up to the total above."

/** The detail under the storage page's Recently deleted row. */
internal fun recentlyDeletedLine(count: Int, bytes: Long): String =
    if (count == 0) "Nothing waiting" else "${countOf(count, "item")}, ${fileSize(bytes)}"

/** The Undo bar after the extra copies went. */
internal fun movedCopiesText(count: Int): String = "${countOf(count, "copy", "copies")} moved to Recently deleted"

internal fun duplicateKindName(mediaType: Long): String = when (mediaType) {
    ItemV2.MEDIA_VIDEO -> "Video"
    ItemV2.MEDIA_AUDIO -> "Recording"
    ItemV2.MEDIA_NOTE -> "Note"
    ItemV2.MEDIA_FILE -> "File"
    else -> "Photo"
}

/** "1 photo", "3 photos"; [plural] for words that do not just take an s. */
internal fun countOf(n: Int, singular: String, plural: String = singular + "s"): String = if (n == 1) "1 $singular" else "$n $plural"
