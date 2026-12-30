package com.cairnlabs.core.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.audio.AudioDays
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.smart.speech.TranscriptLine
import com.cairnlabs.core.smart.speech.TranscriptPlace
import com.cairnlabs.core.smart.speech.TranscriptShown
import com.cairnlabs.core.smart.speech.TranscriptText
import com.cairnlabs.core.smart.speech.transcriptTime
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.ember.EmberTokensFor
import com.cairnlabs.core.ui.ember.EmberCircleButton
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.emberClickable
import com.cairnlabs.core.ui.ember.emberReadable
import com.cairnlabs.core.ui.theme.CappedText
import com.cairnlabs.core.ui.theme.TAB_FONT_SCALE
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.largeText
import com.cairnlabs.core.viewer.VideoModel
import com.cairnlabs.core.viewer.VideoState
import kotlinx.coroutines.delay

/*
 * A recording's own page (docs/SMART_SCREENS_SPEC.md, "Text you can read and copy"): its name, what was said with the
 * phrase being said marked and kept in view, and the player. A tap on a phrase plays from there, a hold copies it.
 */

internal const val PHRASE_CURRENT = "Being said"
internal const val PHRASE_COPY = "Copy"
internal const val COPY_ALL_TEXT = "Copy all text"
internal const val RECORDING_NOT_PLAYED = "This recording could not be played."

/** Whether the list follows the phrase being said: until a scroll by hand, again after a tap on a phrase or on play. */
@Stable
internal class TranscriptFollow {
    var following by mutableStateOf(true)
        private set

    fun scrolledByHand() {
        following = false
    }

    /** A tap on a phrase, or on play. */
    fun asked() {
        following = true
    }
}

/**
 * The list item to scroll to so that [current] is seen, or null when it is wholly on screen already ([inView]). The one
 * before it goes to the top, so there is something to read back to, when both fit.
 */
internal fun followTarget(current: Int, inView: IntRange, previousSize: Int, currentSize: Int, viewport: Int): Int? = when {
    current in inView -> null
    current > 0 && currentSize > 0 && previousSize > 0 && previousSize + currentSize <= viewport -> current - 1
    else -> current
}

/** "45 s", "3 min 20 s", "1 h 2 min": a recording's length in words. */
internal fun lengthInWords(ms: Long): String {
    val total = (ms.coerceAtLeast(0) + 500) / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return when {
        h > 0 -> if (m > 0) "$h h $m min" else "$h h"
        m > 0 -> if (s > 0) "$m min $s s" else "$m min"
        else -> "$s s"
    }
}

/**
 * The page of [item]. [menu] is what ⋮ offers; [recorded] when it was made; [player] the tab's one player, which
 * starts as the page opens. [transcripts] is null where the build has no speech model: then there is only the player.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun RecordingPage(
    item: ItemV2,
    name: String,
    recorded: String,
    player: VideoModel,
    waveform: ImageBitmap?,
    terms: List<String>,
    transcripts: TranscriptActions?,
    menu: List<Pair<String, (() -> Unit)?>>,
    onClose: () -> Unit,
    onFavourite: () -> Unit,
    onNote: () -> Unit,
    onTurnOn: () -> Unit,
    problems: List<String> = emptyList(),
    list: LazyListState = rememberLazyListState(),
    follow: TranscriptFollow = remember(item.id) { TranscriptFollow() },
) = EmberTokensFor(emberUi()) {
    RecordingPageBody(item = item, name = name, recorded = recorded, player = player, waveform = waveform, terms = terms, transcripts = transcripts, menu = menu, onClose = onClose, onFavourite = onFavourite, onNote = onNote, onTurnOn = onTurnOn, problems = problems, list = list, follow = follow)
}

@Composable
private fun RecordingPageBody(
    item: ItemV2,
    name: String,
    recorded: String,
    player: VideoModel,
    waveform: ImageBitmap?,
    terms: List<String>,
    transcripts: TranscriptActions?,
    menu: List<Pair<String, (() -> Unit)?>>,
    onClose: () -> Unit,
    onFavourite: () -> Unit,
    onNote: () -> Unit,
    onTurnOn: () -> Unit,
    problems: List<String>,
    list: LazyListState,
    follow: TranscriptFollow,
) {
    // Opening it plays it at once.
    LaunchedEffect(player) { player.play() }
    var position by remember(player) { mutableLongStateOf(0L) }
    LaunchedEffect(player) {
        while (true) {
            withFrameMillis { }
            position = player.positionMs()
            delay(50)
        }
    }
    var shown by remember(item.id) { mutableStateOf<TranscriptShown?>(null) }
    var failed by remember(item.id) { mutableStateOf(false) }
    var notice by remember(item.id) { mutableStateOf<String?>(null) }
    if (transcripts != null) {
        LaunchedEffect(item.id, transcripts.speechOn) {
            do {
                transcripts.load(item) { got ->
                    shown = got
                    failed = got == null
                }
                delay(TRANSCRIPT_AGAIN_MS)
                // Still being written down: look again, so it arrives on this page.
            } while (transcripts.speechOn && shown?.read != true && !failed)
        }
    }
    val state = transcripts?.let { recordingText(shown, failed, it.speechOn) }
    val lines = shown?.lines.orEmpty()
    val current by remember(lines) { derivedStateOf { TranscriptPlace.current(lines, position) } }
    // The title and the note go up with the phrases when the text is large, to leave them room.
    val titleScrolls = largeText() && state == RecordingText.LINES
    val before = if (titleScrolls) 1 else 0

    LaunchedEffect(list) {
        list.interactionSource.interactions.collect { if (it is DragInteraction.Start) follow.scrolledByHand() }
    }
    LaunchedEffect(current, follow.following, lines, before) {
        val at = current?.plus(before) ?: return@LaunchedEffect
        if (!follow.following) return@LaunchedEffect
        val info = list.layoutInfo
        val whole = info.visibleItemsInfo.filter { it.offset >= info.viewportStartOffset && it.offset + it.size <= info.viewportEndOffset }
        val inView = if (whole.isEmpty()) IntRange.EMPTY else whole.first().index..whole.last().index
        val sizes = info.visibleItemsInfo.associate { it.index to it.size }
        val target = followTarget(at, inView, sizes[at - 1] ?: 0, sizes[at] ?: 0, info.viewportEndOffset - info.viewportStartOffset)
        if (target != null) list.animateScrollToItem(target)
    }

    fun copy(text: String, cut: Boolean) {
        transcripts?.copy?.invoke(text) { said -> notice = transcriptNotice(said, cut) }
    }
    fun tapped(index: Int) {
        val at = TranscriptPlace.seekMs(lines, index) ?: return
        follow.asked()
        if (!player.playing) player.play()
        player.seek(at)
    }

    val c = Ember.colors
    val title: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 8.dp)) {
            Text(name, style = Ember.type.pageTitle.copy(fontSize = Ember.type.screenTitle.fontSize * 1.2f, lineHeight = Ember.type.screenTitle.lineHeight * 1.2f), color = c.textPrimary, modifier = Modifier.semantics { heading() })
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    withPlace(item.id, if (item.durationMs > 0) "$recorded · ${lengthInWords(item.durationMs)}" else recorded),
                    style = Ember.type.meta,
                    color = c.textSecondary,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (item.hasTimer) TimerMark()
            }
            // The note, when there is one; "Add a note" is in ⋮.
            if (item.caption.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth()
                        .padding(top = 12.dp)
                        .background(c.surface2, EmberShapes.Sm)
                        .clickable(onClickLabel = noteMenuLabel(item), onClick = onNote)
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(VaultIcons.StickyNote, contentDescription = null, tint = c.textSecondary, modifier = Modifier.size(18.dp))
                    Text(item.caption, style = Ember.type.meta, color = c.textPrimary, maxLines = if (titleScrolls) Int.MAX_VALUE else 4)
                }
            }
        }
    }

    Surface(Modifier.fillMaxSize(), color = c.bg) {
        Column(Modifier.fillMaxSize().statusBarsPadding().emberReadable()) {
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                EmberCircleButton(VaultIcons.ArrowBack, "Back", onClose)
                Spacer(Modifier.weight(1f))
                if (lines.isNotEmpty()) {
                    EmberCircleButton(VaultIcons.Copy, COPY_ALL_TEXT, { val (text, cut) = TranscriptText.all(lines); copy(text, cut) })
                    Spacer(Modifier.width(8.dp))
                }
                // Share is not there until the recording is; "Download to this phone" is first.
                MoreMenu(entries = withDownload(item.id, if (LocalCloudPages.current?.parts?.waits(item.id) == true) menu.filter { it.first != "Share" } else menu))
            }
            if (!titleScrolls) title()
            LazyColumn(state = list, contentPadding = PaddingValues(bottom = 12.dp), modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (titleScrolls) item(key = "title") { title() }
                when (state) {
                    null -> Unit
                    RecordingText.LINES -> items(lines.size, key = { "l$it" }) { i ->
                        Phrase(lines[i], i == current, terms, onTap = { tapped(i) }, onCopy = { copy(lines[i].text, false) })
                    }
                    RecordingText.LOADING -> item(key = "loading") {
                        Text(TRANSCRIPT_LOADING, style = Ember.type.meta, color = c.textSecondary, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                    }
                    RecordingText.OFF -> item(key = "off") { SpeechCard(SPEECH_OFF_TITLE, SPEECH_OFF_TEXT, SPEECH_OFF_ACTION, onTurnOn) }
                    RecordingText.WRITING -> item(key = "writing") { SpeechCard(SPEECH_WRITING_TITLE, SPEECH_WRITING_TEXT) }
                    RecordingText.NO_SPEECH -> item(key = "none") { SpeechCard(SPEECH_NONE_TITLE, SPEECH_NONE_TEXT) }
                    RecordingText.FAILED -> item(key = "failed") { SpeechCard(null, TRANSCRIPT_FAILED) }
                }
            }
            for (problem in problems) NoticeCard(problem, tone = Tone.ERROR, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            notice?.let { NoticeCard(it, onDismiss = { notice = null }, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
            CloudOpeningBar(item.id, photo = false, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            PlayerPanel(player, position, waveform, item, onPlay = follow::asked, onFavourite = onFavourite)
        }
    }
}

/** How often a page that waits for the text looks again. */
private const val TRANSCRIPT_AGAIN_MS = 5_000L

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Phrase(line: TranscriptLine, current: Boolean, terms: List<String>, onTap: () -> Unit, onCopy: () -> Unit) {
    val c = Ember.colors
    Row(
        Modifier.fillMaxWidth()
            .padding(horizontal = 8.dp)
            .background(if (current) c.coralChip else Color.Transparent, EmberShapes.Lg)
            .combinedClickable(onClickLabel = "Play from here", onLongClickLabel = PHRASE_COPY, onLongClick = onCopy, onClick = onTap)
            .semantics {
                // Said when the phrase is reached by touch, never announced as the playing place moves.
                if (current) stateDescription = PHRASE_CURRENT
                customActions = listOf(CustomAccessibilityAction(PHRASE_COPY) { onCopy(); true })
            }
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp, vertical = 12.dp),
    ) {
        Text(
            transcriptTime(line.startMs),
            style = Ember.type.caption.copy(fontFeatureSettings = "tnum", fontWeight = if (current) FontWeight.Bold else FontWeight.Normal),
            color = if (current) c.coralText else c.textTertiary,
            modifier = Modifier.widthIn(min = 42.dp).padding(end = 8.dp, top = 4.dp),
        )
        Text(
            markedLine(line.text, terms, c.coral.copy(alpha = 0.3f)),
            style = Ember.type.body.copy(fontWeight = if (current) FontWeight.Medium else FontWeight.Normal),
            color = if (current) c.textPrimary else c.textSecondary,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun SpeechCard(title: String?, text: String, action: String? = null, onAction: () -> Unit = {}) {
    val c = Ember.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).background(c.surface1, EmberShapes.Lg).padding(16.dp)) {
        if (title != null) Text(title, style = Ember.type.rowTitle, color = c.textPrimary, modifier = Modifier.semantics { heading() })
        Text(text, style = Ember.type.meta, color = c.textSecondary)
        if (action != null) {
            Box(
                Modifier.padding(top = 4.dp).heightIn(min = 48.dp).emberClickable(CircleShape, onClick = onAction),
                contentAlignment = Alignment.CenterStart,
            ) { Text(action, style = Ember.type.label, color = c.coralText) }
        }
    }
}

/**
 * A note's recording over the note (P36.18): its name and the page's player, which starts at once. Closing the
 * sheet, a lock or leaving the note ends the composition, and the player is freed with it.
 */
@Composable
internal fun RecordingSheet(
    item: ItemV2,
    name: String,
    gallery: GalleryModel<ImageBitmap>,
    newPlayer: (ItemV2) -> VideoModel,
    onClose: () -> Unit,
) {
    val player = remember(item.id) { newPlayer(item) }
    DisposableEffect(player) { onDispose { player.release() } }
    LaunchedEffect(player) { player.play() }
    var position by remember(player) { mutableLongStateOf(0L) }
    LaunchedEffect(player) {
        while (true) {
            withFrameMillis { }
            position = player.positionMs()
            delay(50)
        }
    }
    var lease by remember(item.id) { mutableStateOf<ThumbnailLease<ImageBitmap>?>(null) }
    DisposableEffect(item.id, item.thumbId) {
        val cancel = gallery.requestThumbnail(item.id) { lease = it }
        onDispose {
            cancel()
            lease?.close()
            lease = null
        }
    }
    VaultSheet(onDismiss = onClose, title = name) {
        EmberTokensFor(emberUi()) {
            CloudOpeningBar(item.id, photo = false, Modifier.padding(bottom = 8.dp))
            PlayerControls(player, position, lease?.value, item, onPlay = {}, onFavourite = null)
        }
    }
}

/** The page's player along the bottom. */
@Composable
private fun PlayerPanel(model: VideoModel, position: Long, waveform: ImageBitmap?, item: ItemV2, onPlay: () -> Unit, onFavourite: () -> Unit) {
    Box(
        Modifier.fillMaxWidth()
            .background(Ember.colors.surface1, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
            .navigationBarsPadding()
            .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 16.dp),
    ) { PlayerControls(model, position, waveform, item, onPlay, onFavourite) }
}

/** The waveform to drag along, the two times, speed, 10 s back and on, and the star, left out when [onFavourite] is null. */
@Composable
private fun PlayerControls(model: VideoModel, position: Long, waveform: ImageBitmap?, item: ItemV2, onPlay: () -> Unit, onFavourite: (() -> Unit)?) {
    val c = Ember.colors
    val duration = model.durationMs.coerceAtLeast(1)
    val timeStyle = Ember.type.caption.copy(fontFeatureSettings = "tnum")
    Column(Modifier.fillMaxWidth()) {
        if (model.state == VideoState.ERROR) {
            Text(RECORDING_NOT_PLAYED, color = c.danger, style = Ember.type.meta, modifier = Modifier.padding(bottom = 8.dp))
        }
        // The length is read as the finger moves: an imported file's can be known only once it plays.
        Waveform(
            waveform,
            progress = (position.toFloat() / duration).coerceIn(0f, 1f),
            played = c.textPrimary,
            unplayed = c.textTertiary,
            knob = c.textPrimary,
            modifier = Modifier.fillMaxWidth().height(48.dp)
                .semantics {
                    contentDescription = "Position ${AudioDays.duration(position)} of ${AudioDays.duration(duration)}"
                    progressBarRangeInfo = ProgressBarRangeInfo((position.toFloat() / duration).coerceIn(0f, 1f), 0f..1f)
                    setProgress { to ->
                        model.seek(seekAt(to, 1f, model.durationMs))
                        true
                    }
                }
                .pointerInput(model) {
                    detectTapGestures { at -> model.seek(seekAt(at.x, size.width.toFloat(), model.durationMs)) }
                }
                .pointerInput(model) {
                    detectHorizontalDragGestures(
                        onDragEnd = { model.scrubEnd() },
                        onDragCancel = { model.scrubEnd() },
                    ) { change, _ -> model.scrub(seekAt(change.position.x, size.width.toFloat(), model.durationMs)) }
                },
        )
        Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp)) {
            Text(AudioDays.duration(position), style = timeStyle, color = c.textSecondary)
            Spacer(Modifier.weight(1f))
            Text(AudioDays.duration(duration), style = timeStyle, color = c.textSecondary)
        }
        // Five controls across 320 dp: their words grow only so far.
        CappedText(TAB_FONT_SCALE) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                val speed = speedLabel(model.playbackSpeed)
                PlayerPill(speed, "Playback speed $speed", fill = c.surface3) { model.changeSpeed(nextSpeed(model.playbackSpeed)) }
                PlayerPill("−10 s", "Back 10 seconds") { model.skip(-10_000) }
                VaultFilledIconButton(
                    onClick = { if (!model.playing) onPlay(); model.toggle() },
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = c.inverse, contentColor = c.onInverse),
                    modifier = Modifier.size(64.dp),
                ) {
                    // Play and pause morph into each other (P22 B11): a quick swap in place.
                    val swap = VaultMotion.swap()
                    AnimatedContent(model.playing, transitionSpec = { swap.together }, label = "play or pause") { playing ->
                        Icon(
                            if (playing) VaultIcons.PauseFilled else VaultIcons.PlayArrowFilled,
                            contentDescription = if (playing) "Pause" else "Play",
                            modifier = Modifier.size(32.dp),
                        )
                    }
                }
                PlayerPill("+10 s", "Forward 10 seconds") { model.skip(10_000) }
                if (onFavourite != null) Box(
                    Modifier.width(56.dp).height(48.dp)
                        .background(c.surface3, CircleShape)
                        .emberClickable(CircleShape, onClick = onFavourite),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (item.favourite) VaultIcons.StarFilled else VaultIcons.Star,
                        contentDescription = if (item.favourite) "Remove from favourites" else "Add to favourites",
                        tint = c.textPrimary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerPill(label: String, said: String, fill: Color = Color.Transparent, onClick: () -> Unit) {
    val c = Ember.colors
    Box(
        Modifier.heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .background(fill, CircleShape)
            .emberClickable(CircleShape, onClick = onClick)
            .semantics { contentDescription = said }
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = Ember.type.label.copy(fontFeatureSettings = "tnum"), color = c.textPrimary, maxLines = 1)
    }
}
