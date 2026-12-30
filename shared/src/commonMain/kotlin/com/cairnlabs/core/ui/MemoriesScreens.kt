package com.cairnlabs.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.ThumbnailRequests
import com.cairnlabs.core.memories.Memory
import com.cairnlabs.core.memories.MemoryKind
import com.cairnlabs.core.memories.MemoryPlayback
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.emberReduced
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.DarkChrome
import com.cairnlabs.core.ui.theme.TILE_PRESSED_SCALE
import com.cairnlabs.core.ui.theme.TILE_PRESS_DELAY_MS
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.animationsOn
import com.cairnlabs.core.ui.theme.largeText
import com.cairnlabs.core.ui.theme.pressScale
import com.cairnlabs.core.ui.theme.tabular
import com.cairnlabs.core.viewer.PageState
import com.cairnlabs.core.viewer.ViewerModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val ON_THIS_DAY = "On this day"

/** What a memory is called, on its card and in its player: "On this day" over the year, or the year alone. */
internal fun memoryName(memory: Memory): String =
    if (memory.kind == MemoryKind.ON_THIS_DAY) "$ON_THIS_DAY, ${memory.year}" else memory.year.toString()

/** What a screen reader says of a card. */
internal fun memoryCardLabel(memory: Memory): String =
    "Memory: ${memoryName(memory)}, ${if (memory.total == 1) "1 item" else "${memory.total} items"}"

/** The row is there only on the whole of Photos in an order by date, with nothing being looked for or chosen, and only when there is a memory. */
internal fun showsMemories(memories: List<Memory>, inAlbum: Boolean, searching: Boolean, filtered: Boolean, selecting: Boolean, bySize: Boolean): Boolean =
    memories.isNotEmpty() && !inAlbum && !searching && !filtered && !selecting && !bySize

/** The cards at the top of Photos. It scrolls sideways; at large text the cards grow and their words take two lines. */
@Composable
internal fun MemoriesRow(memories: List<Memory>, model: GalleryModel<ImageBitmap>, onOpen: (Memory) -> Unit, modifier: Modifier = Modifier) {
    LazyRow(
        modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = GRID_INSET + 3.dp, end = GRID_INSET + 3.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(memories, key = { "${it.kind}-${it.year}" }) { memory -> MemoryCard(memory, model) { onOpen(memory) } }
    }
}

@Composable
private fun MemoryCard(memory: Memory, model: GalleryModel<ImageBitmap>, onOpen: () -> Unit) {
    val ember = emberUi()
    val shape = if (ember) EmberShapes.Md else RoundedCornerShape(16.dp)
    val large = largeText()
    val item = memory.highlights.first()
    val label = memoryCardLabel(memory)
    Box(
        Modifier
            .width(if (large) 148.dp else 116.dp)
            .height(if (large) 188.dp else 152.dp)
            .pressScale(delayMs = TILE_PRESS_DELAY_MS, pressed = TILE_PRESSED_SCALE)
            .clip(shape)
            .background(if (ember) Ember.colors.placeholder else MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onOpen)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                onClick { onOpen(); true }
            },
    ) {
        val image = rememberTileThumbnail(item.id, item.thumbId, model).image
        if (image != null) Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        // White words over any picture, and over the empty card in the light theme.
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(Brush.verticalGradient(0f to Color.Transparent, 0.28f to Color.Black.copy(alpha = 0.55f), 1f to Color.Black.copy(alpha = 0.75f)))
                .padding(start = 12.dp, end = 12.dp, top = 28.dp, bottom = 10.dp),
        ) {
            if (memory.kind == MemoryKind.ON_THIS_DAY) {
                Text(
                    ON_THIS_DAY,
                    style = if (ember) Ember.type.meta else MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                memory.year.toString(),
                style = (if (ember) Ember.type.sectionTitle else MaterialTheme.typography.titleMedium).tabular(),
                color = Color.White,
                maxLines = 1,
            )
        }
    }
}

/**
 * A memory, full screen: one highlight at a time for 4 s each. A tap on the right goes on and on the left back, a held
 * finger pauses, Back, the button or a swipe down closes. With less movement asked for, pictures change only on a tap.
 *
 * [viewer] decodes them, as in the photo viewer: into the cache the vault wipes at the lock. The caller owns Back. The
 * idle lock is not held: it counts from the last touch, as in the slideshow.
 */
@Composable
internal fun MemoryPlayer(
    memory: Memory,
    playback: MemoryPlayback,
    viewer: ViewerModel<ImageBitmap>,
    thumbnails: ThumbnailRequests<ImageBitmap>,
    /** Something is open over it (the viewer, on one of its videos), so its time stands still. */
    covered: Boolean,
    onOpenVideo: (Int) -> Unit,
    onClose: () -> Unit,
    keepScreenOn: (Boolean) -> Unit,
) {
    val items = memory.highlights
    val still = emberReduced() || !animationsOn()
    var pressed by remember { mutableStateOf(false) }
    var swiping by remember { mutableStateOf(false) }
    val close by rememberUpdatedState(onClose)
    val count by rememberUpdatedState(items.size)
    LaunchedEffect(items) { playback.keepWithin(items.size) }
    val index = playback.index.coerceIn(0, items.size - 1)
    val item = items[index]
    LaunchedEffect(index, items) { viewer.show(index) }

    val state = viewer.state(item)
    // As in the photo viewer: a quick load shows nothing before the photo, only a slow one its thumbnail.
    var slow by remember(item.id) { mutableStateOf(false) }
    LaunchedEffect(item.id) {
        delay(STAND_IN_AFTER_MS)
        slow = true
    }
    // A picture's time starts once it is there.
    val running = !pressed && !swiping && !covered && !still && state != PageState.Loading
    // The screen stays on while it plays, as in the slideshow.
    val plays = !covered && !still && !playback.paused
    DisposableEffect(plays) {
        if (plays) keepScreenOn(true)
        onDispose { if (plays) keepScreenOn(false) }
    }
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        var last = withFrameMillis { it }
        while (true) {
            val now = withFrameMillis { it }
            if (playback.run(now - last, count)) {
                close()
                break
            }
            last = now
        }
    }

    val scope = rememberCoroutineScope()
    val shift = remember { Animatable(0f) }
    val settle = VaultMotion.settle<Float>()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    fun go(forward: Boolean) { if (!forward) playback.back() else if (playback.next(count)) close() }
    val name = memoryName(memory)
    val says = "${if (item.mediaType == ItemV2.MEDIA_VIDEO) "Video" else "Photo"} ${index + 1} of ${items.size}. $name"

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(
            Modifier
                .fillMaxSize()
                .semantics {
                    contentDescription = says
                    customActions = buildList {
                        add(CustomAccessibilityAction("Next") { go(true); true })
                        add(CustomAccessibilityAction("Back one") { go(false); true })
                        if (!still) add(CustomAccessibilityAction(if (playback.paused) "Play" else "Pause") { playback.paused = !playback.paused; true })
                    }
                }
                .pointerInput(rtl) {
                    detectTapGestures(
                        onPress = {
                            pressed = true
                            try { tryAwaitRelease() } finally { pressed = false }
                        },
                        // A held finger only pauses: letting go of it is no tap.
                        onLongPress = {},
                        onTap = { at -> go(forward = (if (rtl) size.width - at.x else at.x) > size.width * BACK_SIDE) },
                    )
                }
                .pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onDragStart = { swiping = true },
                        onDragCancel = { swiping = false; scope.launch { shift.animateTo(0f, settle) } },
                        onDragEnd = {
                            swiping = false
                            if (shift.value > CLOSE_SWIPE.toPx()) close() else scope.launch { shift.animateTo(0f, settle) }
                        },
                    ) { change, by ->
                        change.consume()
                        scope.launch { shift.snapTo((shift.value + by).coerceAtLeast(0f)) }
                    }
                }
                .graphicsLayer { translationY = shift.value },
            contentAlignment = Alignment.Center,
        ) {
            if (state is PageState.Shown) {
                Image(state.image, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            } else if (showsStandIn(state, slow)) {
                MemoryStandIn(item, thumbnails)
            }
        }
        DarkChrome {
            MemoryTop(playback, items.size, name, onClose, Modifier.align(Alignment.TopCenter))
            if (item.mediaType == ItemV2.MEDIA_VIDEO) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f))))
                        .safeDrawingPadding()
                        .padding(start = 24.dp, end = 24.dp, top = 32.dp, bottom = 24.dp),
                    contentAlignment = Alignment.Center,
                ) { TonalAction(OPEN_VIDEO, onClick = { onOpenVideo(index) }, icon = VaultIcons.PlayArrow) }
            }
        }
    }
}

/** Its thumbnail while a photo loads, for a video, and for a photo that will not open; an icon when there is none. */
@Composable
private fun MemoryStandIn(item: ItemV2, thumbnails: ThumbnailRequests<ImageBitmap>) {
    val thumbnail = rememberTileThumbnail(item.id, item.thumbId, thumbnails)
    val image = thumbnail.image
    if (image != null) {
        Image(image, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
    } else if (thumbnail.missing) {
        Icon(if (item.mediaType == ItemV2.MEDIA_VIDEO) VaultIcons.Videocam else VaultIcons.Image, contentDescription = null, tint = Color.White.copy(alpha = 0.6f))
    }
}

/** The marks, one for each highlight, then the memory's name and Close. */
@Composable
private fun MemoryTop(playback: MemoryPlayback, count: Int, name: String, onClose: () -> Unit, modifier: Modifier) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Column(
        modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent)))
            .safeDrawingPadding()
            .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 24.dp),
    ) {
        Row(Modifier.fillMaxWidth().clearAndSetSemantics { }, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            repeat(count) { n ->
                Box(Modifier.weight(1f).height(3.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.35f))) {
                    // Read while drawing only, so a frame of the clock redraws one mark and composes nothing.
                    Box(
                        Modifier.fillMaxWidth().fillMaxHeight().graphicsLayer {
                            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(if (rtl) 1f else 0f, 0.5f)
                            scaleX = playback.mark(n)
                        }.background(Color.White),
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                name,
                style = (if (emberUi()) Ember.type.rowTitle else MaterialTheme.typography.titleMedium).tabular(),
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Start,
                modifier = Modifier.weight(1f).padding(start = 4.dp, end = 8.dp).clearAndSetSemantics { },
            )
            VaultIconButton(onClick = onClose) { Icon(VaultIcons.Close, contentDescription = "Close", tint = Color.White) }
        }
    }
}

internal const val OPEN_VIDEO = "Open video"

/** A tap on the first third goes back. */
private const val BACK_SIDE = 1f / 3f

/** A swipe down past this closes, as the photo viewer's does. */
private val CLOSE_SWIPE = 160.dp
