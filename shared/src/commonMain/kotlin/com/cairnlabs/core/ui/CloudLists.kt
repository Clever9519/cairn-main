package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.backup.auto.grouped
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.Shelf
import com.cairnlabs.core.gallery.ShelfEmpty
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.emberClickable
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.CloudLock
import com.cairnlabs.core.ui.theme.Download
import com.cairnlabs.core.ui.theme.Smartphone
import com.cairnlabs.core.ui.theme.VaultIcons

/*
 * docs/PLAN_CLOUD_3.md, 3.5, 3.9 and 3.12: what the lists and the pages say of items that are only in the backup. The new
 * look only. Everything here hangs on a [com.cairnlabs.core.gallery.CloudView] that says so, or on [LocalCloudPages]'s parts.
 */

/** What the pages of one open vault share. Memory only. [parts] null: no item can be fetched, and no page says anything of it. */
internal class CloudPages {
    var parts by mutableStateOf<CloudParts?>(null)

    /** The only backup is a folder, so "folder" is said for "cloud". */
    var folder by mutableStateOf(false)

    /** The first visit to Cloud is over: the line about it does not come again. */
    var introSeen by mutableStateOf(false)
}

internal val LocalCloudPages = staticCompositionLocalOf<CloudPages?> { null }

@Composable
internal fun cloudFolder(): Boolean = LocalCloudPages.current?.folder == true

internal object CloudListText {
    const val PHONE = "On this phone"
    const val ALL = "All"
    const val HOW = "How it works"
    const val SHOW = "Show"
    const val SHOW_THEM = "Show them"
    const val DOWNLOAD = "Download"
    const val SAFE = "Safe in your encrypted backup."
    const val OK = "OK"

    fun placeButton(folder: Boolean): String = if (folder) "Folder" else "Cloud"

    private fun place(folder: Boolean): String = if (folder) "encrypted folder" else "encrypted cloud"

    fun intro(folder: Boolean): String = "Encrypted ${if (folder) "folder" else "cloud"} backup of your photos and videos."

    fun more(n: Int, folder: Boolean): String = "${grouped(n)} more in the ${place(folder)}."

    /** Under what a search found here; [others] false: it found nothing here. */
    fun found(n: Int, others: Boolean, folder: Boolean): String = if (others) more(n, folder) else "${grouped(n)} in the ${place(folder)}."

    /** [what]: "photos", "files" or "recordings". */
    fun allThere(what: String, folder: Boolean): String = "Your $what are all in the ${place(folder)}"

    fun noneThere(what: String, folder: Boolean): String = "No $what in the ${place(folder)} here"

    fun smallerCopy(folder: Boolean): String = "Only in the ${place(folder)}, smaller copy"
}

/** The choice between this phone and the backup, as a list shows it; null where there are no three buttons. */
internal class PlaceChoice(val shelf: Shelf, val onShelf: (Shelf) -> Unit)

/** "On this phone", "Cloud", "All", scrolling sideways where they do not fit, and [filter] at the end, which stays. */
@Composable
internal fun PlaceRow(places: PlaceChoice, filter: @Composable () -> Unit, modifier: Modifier = Modifier) {
    val folder = cloudFolder()
    val scroll = rememberScrollState()
    // On a narrow phone the chosen one may be past the edge. The end is not known before the first measure.
    LaunchedEffect(places.shelf, scroll.maxValue) {
        if (scroll.maxValue != Int.MAX_VALUE) scroll.scrollTo(scroll.maxValue * places.shelf.ordinal / Shelf.entries.lastIndex)
    }
    Row(modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.weight(1f).horizontalScroll(scroll).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PlacePill(CloudListText.PHONE, VaultIcons.Smartphone, places.shelf == Shelf.PHONE) { places.onShelf(Shelf.PHONE) }
            PlacePill(
                CloudListText.placeButton(folder),
                if (folder) VaultIcons.Folder else VaultIcons.CloudLock,
                places.shelf == Shelf.CLOUD,
                said = CloudText.place(folder),
            ) { places.onShelf(Shelf.CLOUD) }
            PlacePill(CloudListText.ALL, null, places.shelf == Shelf.ALL) { places.onShelf(Shelf.ALL) }
        }
        filter()
    }
}

@Composable
private fun PlacePill(label: String, icon: ImageVector?, selected: Boolean, said: String? = null, onClick: () -> Unit) {
    val c = Ember.colors
    Row(
        Modifier.heightIn(min = 48.dp)
            .background(if (selected) c.indicator else c.surface1, CircleShape)
            .border(1.dp, if (selected) c.indicatorEdge else c.outline, CircleShape)
            .emberClickable(CircleShape, role = Role.Tab, onClick = onClick)
            .semantics {
                this.selected = selected
                if (said != null) contentDescription = said
            }
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val ink = if (selected) c.textPrimary else c.textSecondary
        if (icon != null) Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(18.dp))
        Text(label, style = Ember.type.label, color = ink, maxLines = 1, modifier = if (said != null) Modifier.clearAndSetSemantics { } else Modifier)
    }
}

/** The line of the first visit to Cloud. */
@Composable
internal fun CloudIntro(modifier: Modifier = Modifier) {
    var how by remember { mutableStateOf(false) }
    val c = Ember.colors
    Column(modifier.fillMaxWidth().background(c.surface2, EmberShapes.Md).padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
        Text(CloudListText.intro(cloudFolder()), style = Ember.type.meta, color = c.textPrimary)
        VaultTextButton(onClick = { how = true }, modifier = Modifier.offset(x = (-12).dp)) { Text(CloudListText.HOW) }
    }
    if (how) HowSheet { how = false }
}

/** The end of "On this phone": "24 more in the encrypted cloud. Show". */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MoreInCloud(n: Int, onShow: () -> Unit, modifier: Modifier = Modifier, others: Boolean = true) {
    FlowRow(
        modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(CloudListText.found(n, others, cloudFolder()), style = Ember.type.meta, color = Ember.colors.textSecondary)
        VaultTextButton(onClick = onShow) { Text(CloudListText.SHOW) }
    }
}

/** Whether a list's empty page is one of the two that speak of the backup. */
internal fun ShelfEmpty?.ofCloud(): Boolean = this == ShelfEmpty.ONLY_IN_CLOUD || this == ShelfEmpty.NOTHING_IN_CLOUD

/** The empty page of a list whose [what] are in the backup, or of which there are none there. */
@Composable
internal fun CloudEmpty(empty: ShelfEmpty?, what: String, onShow: () -> Unit, modifier: Modifier = Modifier) {
    val folder = cloudFolder()
    val c = Ember.colors
    val only = empty == ShelfEmpty.ONLY_IN_CLOUD
    Column(modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(if (folder) VaultIcons.Folder else VaultIcons.CloudLock, contentDescription = null, tint = c.textSecondary, modifier = Modifier.size(48.dp))
        Spacer(Modifier.height(16.dp))
        Text(
            if (only) CloudListText.allThere(what, folder) else CloudListText.noneThere(what, folder),
            style = Ember.type.headline,
            color = c.textPrimary,
            textAlign = TextAlign.Center,
        )
        if (only) {
            Text(CloudListText.SAFE, style = Ember.type.meta, color = c.textSecondary, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
            Spacer(Modifier.height(16.dp))
            PrimaryAction(CloudListText.SHOW_THEM, onShow)
        }
    }
}

/** A row's mark of an item that is only in the backup. */
@Composable
internal fun CloudRowMark(modifier: Modifier = Modifier) {
    Icon(VaultIcons.Cloud, contentDescription = CloudText.place(cloudFolder()), tint = Ember.colors.textPrimary, modifier = modifier.size(18.dp))
}

/** The choosing bar in Cloud: Download, Share, Delete. */
internal fun cloudChosenActions(chosen: Int, busy: Boolean, onDownload: (() -> Unit)?, onShare: (() -> Unit)?, onDelete: () -> Unit): List<ChosenAction> {
    val some = chosen > 0 && !busy
    return listOfNotNull(
        onDownload?.let { ChosenAction(VaultIcons.Download, CloudListText.DOWNLOAD, it, some) },
        onShare?.let { ChosenAction(VaultIcons.Share, "Share", it, some) },
        ChosenAction(VaultIcons.Delete, "Delete", onDelete, some, danger = true),
    )
}

/** [menu] with "Download to this phone" first, for a page whose item is only in the backup. */
@Composable
internal fun withDownload(id: ObjectId, menu: List<Pair<String, (() -> Unit)?>>): List<Pair<String, (() -> Unit)?>> {
    val parts = LocalCloudPages.current?.parts?.takeIf { emberUi() && it.mark(id) } ?: return menu
    return listOf<Pair<String, (() -> Unit)?>>(CloudText.DOWNLOAD to parts::keep) + menu
}

/** [line] with "Encrypted cloud" after it, for a file or a recording that is only in the backup. */
@Composable
internal fun withPlace(id: ObjectId, line: String): String {
    val parts = LocalCloudPages.current?.parts?.takeIf { emberUi() && it.mark(id) } ?: return line
    return "$line · ${CloudText.place(parts.inFolder)}"
}

/** What the screen reader hears of a bar: once for each state, not for each megabyte. */
internal fun cloudBarSaid(bar: CloudBar): String = listOfNotNull(bar.title, if (bar.progress != null) "Opening" else bar.line).joinToString(". ")

/** The bar of [CloudBar]: words, one button, and an orange line while it is fetched. It does not move. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CloudBarView(bar: CloudBar, onAct: (CloudAction) -> Unit, modifier: Modifier = Modifier) {
    val c = Ember.colors
    Column(
        modifier.widthIn(max = 480.dp).fillMaxWidth().background(c.surface2, EmberShapes.Md).border(1.dp, c.outline, EmberShapes.Md)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        FlowRow(Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.Center, itemVerticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(
                    if (bar.kind == CloudBarKind.DONE) VaultIcons.Check else VaultIcons.Cloud,
                    contentDescription = null,
                    tint = if (bar.kind == CloudBarKind.DONE) c.coral else c.textPrimary,
                    modifier = Modifier.size(20.dp),
                )
                Column(
                    Modifier.widthIn(max = 280.dp).clearAndSetSemantics {
                        contentDescription = cloudBarSaid(bar)
                        liveRegion = LiveRegionMode.Polite
                    },
                ) {
                    Text(bar.title, style = Ember.type.rowTitle, color = c.textPrimary)
                    bar.line?.let { Text(it, style = Ember.type.meta, color = c.textSecondary) }
                }
            }
            val action = bar.action
            if (bar.button != null && action != null) VaultTextButton(onClick = { onAct(action) }) { Text(bar.button) }
        }
        bar.progress?.let { p ->
            Box(Modifier.fillMaxWidth().height(3.dp).background(c.outline)) {
                Box(Modifier.fillMaxWidth(p).height(3.dp).background(c.coral))
            }
        }
    }
}

/** The bar over the page of [id], when there is one and it is time for it; a photo's waits a moment. */
@Composable
internal fun CloudOpeningBar(id: ObjectId, photo: Boolean, modifier: Modifier = Modifier) {
    val parts = LocalCloudPages.current?.parts ?: return
    if (!emberUi()) return
    val bar = timedCloudBar(parts.bar.takeIf { parts.page?.id == id }, photo, id) ?: return
    CloudBarView(bar, parts::act, modifier)
}

/** "Getting 2 of 5" with Stop, and afterwards what there is to say; over whatever is open. */
@Composable
internal fun CloudSeveralLine(parts: CloudParts) {
    if (!emberUi()) return
    val getting = parts.getting
    val line = getting ?: parts.said ?: return
    Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.BottomCenter) {
        CloudBarView(
            CloudBar(line, button = if (getting != null) CloudText.STOP else CloudListText.OK, action = CloudAction.CANCEL),
            { if (getting != null) parts.stop() else parts.dismissSaid() },
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 96.dp),
        )
    }
}

/** The page of a file that is still on its way from the backup: its name, its menu, a quiet place for the content, and the bar. */
@Composable
internal fun CloudFilePage(item: ItemV2, menu: List<Pair<String, (() -> Unit)?>>, onClose: () -> Unit) {
    if (!emberUi()) return
    val c = Ember.colors
    // The list under it takes no taps.
    Box(Modifier.fillMaxSize().background(c.bg).pointerInput(Unit) { }) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                VaultIconButton(onClick = onClose) { Icon(VaultIcons.ArrowBack, contentDescription = "Back") }
                Text(
                    com.cairnlabs.core.files.displayName(item.originalName),
                    style = Ember.type.screenTitle,
                    color = c.textPrimary,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                )
                MoreMenu(entries = withDownload(item.id, menu))
            }
            Box(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(min = 160.dp, max = 360.dp).fillMaxSize().background(c.surface2, EmberShapes.Md))
            Text(
                withPlace(item.id, readerSubtitle(item)),
                style = Ember.type.meta,
                color = c.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            )
        }
        CloudOpeningBar(item.id, photo = false, Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(16.dp))
    }
}

/** The mark's size on a tile is the upload mark's; this one is drawn on the same soft dark disc. */
@Composable
internal fun CloudTileMark(modifier: Modifier = Modifier) {
    Box(modifier.size(22.dp).background(Color.Black.copy(alpha = 0.35f), CircleShape), contentAlignment = Alignment.Center) {
        Icon(VaultIcons.Cloud, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
    }
}
