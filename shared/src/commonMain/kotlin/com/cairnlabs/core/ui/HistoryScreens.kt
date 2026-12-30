package com.cairnlabs.core.ui

import com.cairnlabs.core.ui.ember.EmberBarButtons
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.audio.AudioDays
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.history.HistoryEvent
import com.cairnlabs.core.history.HistoryKind
import com.cairnlabs.core.history.HistoryText
import com.cairnlabs.core.history.UnlockHistoryModel
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons

/** The phone's time of day in its own style, for a history row. */
internal expect fun formatTime(epochMs: Long): String

/** The phone's time zone offset at [epochMs]. */
internal expect fun localOffsetMs(epochMs: Long): Int

/** One day of Unlock history: "Today", "Yesterday" or "12 Nov", and its entries, newest first. */
internal class HistoryDay(val label: String, val events: List<HistoryEvent>)

/** [newestFirst] under one heading per day (Security board, P21.8b), in the phone's time zone; the order is kept. */
internal fun historyDays(newestFirst: List<HistoryEvent>, nowMs: Long, offsetMs: (Long) -> Int): List<HistoryDay> =
    newestFirst.groupBy { AudioDays.dayLabel(it.atMs, nowMs, offsetMs) }.map { (label, events) -> HistoryDay(label, events) }

/** The line under an entry: whether the front camera took a photo at this try (P17.4). */
internal fun historyRowDetail(kind: HistoryKind, hasPhoto: Boolean): String? = when {
    kind == HistoryKind.WRONG_GUESS && hasPhoto -> HISTORY_PHOTO_DETAIL
    else -> null
}

internal const val HISTORY_PHOTO_DETAIL = "Photo taken by the front camera. Tap to see it"
internal const val HISTORY_OFF_TITLE = "See every time someone tries"
internal const val HISTORY_TURN_ON = "Turn on unlock history"
internal const val HISTORY_PHOTO_SEALED = "Sealed in the vault. It never leaves this phone, and it is in Photos too."

/**
 * Settings, Privacy and disguise, "Unlock history" (P17.5, plan E4; Security board, P21.8b). Off with nothing noted:
 * what it does and **Turn on**. Otherwise the switch, what it does not do, and the entries by day (kind, time, the
 * wrong-try photo), newest first, with "Clear history". The same page in every area (THREAT_MODEL T5): it shows only
 * this area's own history item. The switch is the install's, a flag of the `settings` file (byte 6 bit 6).
 *
 * The photos are plaintext, so the entries hold still (no cascade), and a lock removes the page with its sheet.
 */
@Composable
fun UnlockHistoryPage(
    model: UnlockHistoryModel,
    on: Boolean,
    onChange: (Boolean) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    // The host's clock, for the day headings.
    nowMs: () -> Long,
) {
    var confirmClear by remember { mutableStateOf(false) }
    var looking by remember { mutableStateOf<HistoryEvent?>(null) }
    if (confirmClear) {
        VaultDialog(
            title = HistoryText.CLEAR_TITLE,
            onDismiss = { confirmClear = false },
            confirm = DialogAction(HistoryText.CLEAR, { confirmClear = false; model.clear() }, DialogStyle.DANGER),
            dismiss = DialogAction("Cancel", { confirmClear = false }),
            text = HistoryText.CLEAR_BODY,
            icon = VaultIcons.DeleteForever,
            tone = Tone.ERROR,
        )
    }
    looking?.let { event ->
        model.photos[event]?.let { photo -> IntruderPhotoLook(event, photo, model, onClose = { looking = null }) }
    }
    val appBar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Column(
        modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .nestedScroll(appBar.nestedScrollConnection),
    ) {
        LargeFlexibleTopAppBar(
            title = { Text(HistoryText.ROW_TITLE) },
            navigationIcon = { EmberBarButtons { VaultIconButton(onClick = onBack) { Icon(VaultIcons.ArrowBack, contentDescription = "Back") } }},
            scrollBehavior = appBar,
            colors = if (emberUi()) {
                // Ember: the title sits on the canvas; no fill when the list scrolls under it.
                TopAppBarDefaults.topAppBarColors(containerColor = Ember.colors.bg, scrolledContainerColor = Ember.colors.bg)
            } else {
                TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                )
            },
        )
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 32.dp)) {
                val events = model.events
                if (!on && events != null && events.isEmpty()) {
                    OffExplainer(onTurnOn = { onChange(true) })
                    return@Column
                }
                ListGroup(Modifier.arrive(1)) {
                    ListRow(
                        title = HistoryText.SWITCH_TITLE,
                        icon = VaultIcons.Timer,
                        detail = HistoryText.SWITCH_DETAIL,
                        end = RowEnd.Toggle(on, onChange),
                        tag = proTag(),
                    )
                }
                Limits()
                model.message?.let {
                    NoticeCard(it, onDismiss = model::dismissMessage, modifier = Modifier.padding(top = 12.dp))
                }
                GroupLabel(if (events == null) "History" else "History, ${HistoryText.count(events.size)}")
                when {
                    events == null -> Unit
                    events.isEmpty() -> EmptyState(
                        pose = catPose(CatPose.Asleep, CatMood.ASLEEP),
                        title = HistoryText.EMPTY_ON,
                        body = "New unlocks and wrong tries will show here.",
                        rises = false,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                    )
                    else -> {
                        if (!on) {
                            Text(
                                HistoryText.OFF_BUT_KEPT,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp),
                            )
                        }
                        val now = remember(events) { nowMs() }
                        for (day in historyDays(events, now, ::localOffsetMs)) {
                            // Ember: each day is a section label over its card (skill 29); the entries hold still.
                            if (emberUi()) GroupLabel(day.label) else Text(
                                day.label,
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 8.dp),
                            )
                            ListGroup {
                                for (event in day.events) HistoryRow(event, model.photos[event], model, onLook = { looking = event })
                            }
                        }
                        QuietAction(
                            HistoryText.CLEAR,
                            { confirmClear = true },
                            Modifier.padding(top = 12.dp),
                            enabled = !model.clearing,
                            color = if (emberUi()) Ember.colors.danger else MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}

/** What it does not do, one muted line each. */
@Composable
private fun Limits() {
    Spacer(Modifier.size(10.dp))
    for (limit in HistoryText.LIMITS) {
        Text(
            limit,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            // P36.8, Ember: every line starts on the same edge, short ones too.
            modifier = (if (emberUi()) Modifier.fillMaxWidth() else Modifier).padding(horizontal = 4.dp, vertical = 3.dp),
        )
    }
}

/** Off and nothing noted (Security board): what it does, and the one thing to do. */
@Composable
private fun OffExplainer(onTurnOn: () -> Unit) {
    Column(Modifier.fillMaxWidth().arrive(), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(24.dp))
        HeroIcon(VaultIcons.Timer)
        Spacer(Modifier.height(20.dp))
        Title(HISTORY_OFF_TITLE)
        Body(HistoryText.SWITCH_DETAIL)
        Spacer(Modifier.height(12.dp))
        PrimaryAction(HISTORY_TURN_ON, onTurnOn)
        Limits()
    }
}

@Composable
private fun HistoryRow(event: HistoryEvent, photo: ItemV2?, model: UnlockHistoryModel, onLook: () -> Unit) {
    val unlock = event.kind == HistoryKind.UNLOCK
    Box {
        ListRow(
            title = HistoryText.kindLabel(event.kind),
            icon = if (unlock) VaultIcons.LockOpen else VaultIcons.Warning,
            tone = if (unlock) Tone.OK else Tone.ERROR,
            detail = historyRowDetail(event.kind, photo != null),
            value = formatTime(event.atMs),
            onClick = if (photo != null) onLook else null,
        )
    }
    // P17.4: the photo this try took, under its row, small; a tap on the row shows it larger.
    if (photo != null) {
        Box(Modifier.fillMaxWidth().background(if (emberUi()) Ember.colors.surface1 else MaterialTheme.colorScheme.surfaceContainer).padding(start = 68.dp, bottom = 12.dp)) {
            IntruderThumbnail(photo, model, 64.dp)
        }
    }
}

/** The photo a wrong guess took, larger, in a sheet: when, and that it stays sealed on this phone. */
@Composable
private fun IntruderPhotoLook(event: HistoryEvent, photo: ItemV2, model: UnlockHistoryModel, onClose: () -> Unit) {
    VaultSheet(onDismiss = onClose, title = HistoryText.kindLabel(event.kind)) {
        Text(formatDate(event.atMs), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(14.dp))
        IntruderThumbnail(photo, model, null)
        Spacer(Modifier.height(14.dp))
        Text(HISTORY_PHOTO_SEALED, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(18.dp))
        TonalAction("Close", onClose)
    }
}

/** The thumbnail of the photo a wrong guess took (P17.4), leased while it is on screen. [size] null: the full width. */
@Composable
private fun IntruderThumbnail(photo: ItemV2, model: UnlockHistoryModel, size: Dp?) {
    var lease by remember { mutableStateOf<ThumbnailLease<ImageBitmap>?>(null) }
    DisposableEffect(photo.id, photo.thumbId) {
        val cancel = model.requestThumbnail(photo.id) { lease = it }
        onDispose {
            cancel()
            lease?.close()
            lease = null
        }
    }
    val ember = emberUi()
    Box(
        (if (size != null) Modifier.size(size) else Modifier.fillMaxWidth().aspectRatio(1f))
            .clip(if (ember) (if (size != null) EmberShapes.Sm else EmberShapes.Lg) else RoundedCornerShape(if (size != null) 12.dp else 20.dp))
            .background(if (ember) Ember.colors.surface2 else MaterialTheme.colorScheme.surfaceContainerHigh)
            .semantics { contentDescription = HistoryText.PHOTO_TAKEN },
    ) {
        lease?.value?.let { image ->
            Image(bitmap = image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}
