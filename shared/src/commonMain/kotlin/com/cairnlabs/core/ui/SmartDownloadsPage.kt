package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.smart.ModelDownload
import com.cairnlabs.core.smart.ModelList
import com.cairnlabs.core.smart.SmartFeature
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberBarButtons
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.largeText

/*
 * The new look's "Downloads" page under Smart search: each model, Remove, Download and Stop. What it lists is worked
 * out by pure functions, so it is tested without a screen.
 */

internal const val DOWNLOADS_INTRO = "Smart search needs these to work offline."
internal const val DOWNLOADS_HERE = "On this phone"
internal const val DOWNLOADS_NOT_HERE = "Not downloaded"
internal const val DOWNLOADS_COLOURS = "Colours need no download."
internal const val DOWNLOADS_REMOVE_ALL = "Remove all downloads"
internal const val DOWNLOADS_BUSY = "Downloading"
internal const val DOWNLOAD_STOP = "Stop"

internal enum class DownloadAction(val label: String) { REMOVE(ModelText.REMOVE_YES), DOWNLOAD(ModelText.ASK_YES), STOP(DOWNLOAD_STOP) }

/** One row of the page. [enabled] is false while its files are on their way out. */
internal data class DownloadRow(
    val kind: SmartRowKind,
    val line: String,
    val action: DownloadAction,
    val bar: Float? = null,
    val enabled: Boolean = true,
)

/** The card on top: how much is here and how much room is left, or how far the downloads are. */
internal data class DownloadsSummary(val title: String, val line: String?, val bar: Float? = null)

private val DOWNLOAD_ORDER = listOf(SmartRowKind.TEXT, SmartRowKind.THINGS, SmartRowKind.PEOPLE, SmartRowKind.SPEECH)

/**
 * What this vault may say of [downloads], which are the phone's: one that is going, or was cut short, for a feature that is not [on] here was started by
 * another vault, so it is plainly not downloaded. "Download" on it is safe: one that runs goes on.
 */
internal fun ownDownloads(downloads: Map<SmartFeature, ModelDownload>, on: Set<SmartFeature>): Map<SmartFeature, ModelDownload> =
    downloads.mapValues { (feature, d) -> if (d.ready || feature in on) d else ModelDownload(ModelDownload.State.MISSING, 0L, d.totalBytes) }

/** The rows under "On this phone" and "Not downloaded", of the [offered] features. [going]: removed, not gone yet. */
internal fun downloadRows(
    offered: Set<SmartRowKind>,
    downloads: Map<SmartFeature, ModelDownload>,
    going: Set<SmartFeature> = emptySet(),
): Pair<List<DownloadRow>, List<DownloadRow>> {
    val rows = DOWNLOAD_ORDER.filter { it in offered }.mapNotNull { kind ->
        val feature = kind.feature ?: return@mapNotNull null
        val d = downloads[feature] ?: return@mapNotNull null
        val size = ModelText.size(feature)
        val part = if (d.doneBytes > 0L) ModelText.ofTotal(d.doneBytes, d.totalBytes) else size
        val bar = if (d.totalBytes > 0L) (d.doneBytes.toFloat() / d.totalBytes).coerceIn(0f, 1f) else 0f
        d.ready to when (d.state) {
            ModelDownload.State.READY -> DownloadRow(kind, size, DownloadAction.REMOVE, enabled = feature !in going)
            ModelDownload.State.DOWNLOADING -> DownloadRow(kind, ModelText.ofTotal(d.doneBytes, d.totalBytes), DownloadAction.STOP, bar)
            ModelDownload.State.QUEUED -> DownloadRow(kind, "Waiting to download", DownloadAction.STOP)
            ModelDownload.State.MISSING, ModelDownload.State.FAILED -> DownloadRow(kind, part, DownloadAction.DOWNLOAD)
        }
    }
    return rows.filter { it.first }.map { it.second } to rows.filter { !it.first }.map { it.second }
}

/** "58 GB free": whole gigabytes, or megabytes under one. */
internal fun freeLine(bytes: Long): String =
    if (bytes >= 1_000_000_000L) "${bytes / 1_000_000_000L} GB free" else "${ModelList.megabytes(bytes)} free"

internal fun downloadsSummary(downloads: Collection<ModelDownload>, modelBytes: Long, freeBytes: Long?): DownloadsSummary {
    val busy = downloads.filter { it.busy }
    if (busy.isEmpty()) return DownloadsSummary("${ModelList.megabytes(modelBytes)} on this phone", freeBytes?.let(::freeLine))
    val done = busy.sumOf { it.doneBytes }
    val total = busy.sumOf { it.totalBytes }
    return DownloadsSummary(DOWNLOADS_BUSY, ModelText.ofTotal(done, total), if (total > 0L) (done.toFloat() / total).coerceIn(0f, 1f) else 0f)
}

/** What was confirmed and is not gone yet: the features, and how much it frees. */
private class Going(val features: Set<SmartFeature>, val bytes: Long)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SmartDownloadsPage(
    offered: Set<SmartRowKind>,
    downloads: Map<SmartFeature, ModelDownload>,
    modelBytes: Long,
    freeBytes: Long?,
    /** As the feature's switch: asks with the size, turns it on and downloads. */
    onDownload: (SmartRowKind) -> Unit,
    onRemove: (SmartFeature) -> Unit,
    onStop: (SmartFeature) -> Unit,
    onRemoveAll: (() -> Unit)?,
    /** Why a feature could not be turned on or off. */
    errors: List<String>,
    onDismissErrors: () -> Unit,
    onBack: () -> Unit,
) {
    if (!emberUi()) return
    val c = Ember.colors
    var removing by remember { mutableStateOf<SmartRowKind?>(null) }
    var removingAll by remember { mutableStateOf(false) }
    var going by remember { mutableStateOf<Going?>(null) }
    var freed by remember { mutableStateOf<Long?>(null) }
    // Removing waits while another feature downloads, so "freed" is said only once the files are gone.
    val gone = going?.let { g -> g.features.none { downloads[it]?.ready == true } } == true
    LaunchedEffect(gone) {
        if (gone) {
            freed = going?.bytes
            going = null
        }
    }
    val (here, notHere) = downloadRows(offered, downloads, going?.features.orEmpty())
    val summary = downloadsSummary(downloads.values, modelBytes, freeBytes)
    val appBar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Column(Modifier.fillMaxSize().background(c.bg).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).nestedScroll(appBar.nestedScrollConnection)) {
        LargeFlexibleTopAppBar(
            title = { Text(DOWNLOADS_TITLE) },
            navigationIcon = { EmberBarButtons { VaultIconButton(onClick = onBack) { Icon(VaultIcons.ArrowBack, contentDescription = "Back") } } },
            scrollBehavior = appBar,
            colors = TopAppBarDefaults.topAppBarColors(containerColor = c.bg, scrolledContainerColor = c.bg),
        )
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(DOWNLOADS_INTRO, style = Ember.type.meta, color = c.textSecondary, modifier = Modifier.padding(top = 4.dp))
                for (error in errors) NoticeCard(error, tone = Tone.ERROR, onDismiss = onDismissErrors)
                freed?.let { NoticeCard(ModelText.freed(it), tone = Tone.NEUTRAL, onDismiss = { freed = null }) }
                ListGroup {
                    Column(Modifier.fillMaxWidth().background(cardFill()).padding(16.dp).semantics(mergeDescendants = true) { }) {
                        Text(summary.title, style = Ember.type.sectionTitle, color = c.textPrimary)
                        summary.line?.let { Text(it, style = Ember.type.meta, color = c.textSecondary, modifier = Modifier.padding(top = 4.dp)) }
                        summary.bar?.let { Bar(it) }
                    }
                }
                for ((title, rows) in listOf(DOWNLOADS_HERE to here, DOWNLOADS_NOT_HERE to notHere)) {
                    if (rows.isEmpty()) continue
                    Column {
                        SectionHeading(title)
                        ListGroup {
                            for (row in rows) DownloadRowView(row) {
                                val feature = row.kind.feature ?: return@DownloadRowView
                                when (row.action) {
                                    DownloadAction.REMOVE -> removing = row.kind
                                    DownloadAction.DOWNLOAD -> onDownload(row.kind)
                                    DownloadAction.STOP -> onStop(feature)
                                }
                            }
                        }
                    }
                }
                Text(DOWNLOADS_COLOURS, style = Ember.type.help, color = c.textSecondary, modifier = Modifier.padding(horizontal = 16.dp))
                if (onRemoveAll != null && modelBytes > 0L) {
                    Box(
                        Modifier.fillMaxWidth().clickable(role = Role.Button) { removingAll = true }.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text(DOWNLOADS_REMOVE_ALL, style = MaterialTheme.typography.labelLarge, color = c.danger) }
                }
            }
        }
    }
    removing?.let { kind ->
        val feature = kind.feature ?: return@let
        val bytes = ModelList.bytes(feature)
        VaultDialog(
            title = ModelText.removeOneTitle(kind.title),
            onDismiss = { removing = null },
            confirm = DialogAction(ModelText.REMOVE_YES, {
                removing = null
                freed = null
                going = Going(going?.features.orEmpty() + feature, (going?.bytes ?: 0L) + bytes)
                onRemove(feature)
            }, DialogStyle.DANGER),
            dismiss = DialogAction(ModelText.CANCEL, { removing = null }),
            text = ModelText.removeOneText(kind.title, bytes),
            tone = Tone.ERROR,
        )
    }
    if (removingAll && onRemoveAll != null) {
        VaultDialog(
            title = ModelText.REMOVE_ASK_TITLE,
            onDismiss = { removingAll = false },
            confirm = DialogAction(ModelText.REMOVE_YES, {
                removingAll = false
                freed = null
                going = Going(downloads.filterValues { it.ready }.keys, modelBytes)
                onRemoveAll()
            }, DialogStyle.DANGER),
            dismiss = DialogAction(ModelText.CANCEL, { removingAll = false }),
            text = ModelText.removeAskText(modelBytes),
            tone = Tone.ERROR,
        )
    }
}

@Composable
private fun Bar(f: Float) = LinearProgressIndicator(
    progress = { f },
    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    color = toneTile(Tone.INFO).second,
    drawStopIndicator = {},
)

@Composable
private fun DownloadRowView(row: DownloadRow, onAction: () -> Unit) {
    val c = Ember.colors
    val large = largeText()
    val button: @Composable () -> Unit = {
        Text(
            row.action.label,
            style = MaterialTheme.typography.labelLarge,
            color = if (row.enabled) c.textPrimary else c.textDisabled,
            modifier = Modifier.clickable(enabled = row.enabled, role = Role.Button, onClick = onAction)
                .heightIn(min = 48.dp).padding(start = if (large) 0.dp else 8.dp, top = 14.dp)
                .semantics { contentDescription = "${row.action.label}, ${row.kind.title}" },
        )
    }
    Row(
        Modifier.fillMaxWidth().background(cardFill()).heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (!large) RoundTile(row.kind.icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(row.kind.title, style = rowTitle(), color = c.textPrimary)
            Text(row.line, style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
            row.bar?.let { Bar(it) }
            // With large text the button stands under the words.
            if (large) button()
        }
        if (!large) button()
    }
}
