package com.cairnlabs.core.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.Brush
import com.cairnlabs.core.ui.theme.VaultIcons
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.ThumbnailRequests
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.ui.ember.emberClickable
import com.cairnlabs.core.ui.ember.emberReduced
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.DarkChrome
import com.cairnlabs.core.ui.theme.pressScale
import com.cairnlabs.core.ui.theme.tabular
import com.cairnlabs.core.viewer.VideoModel
import com.cairnlabs.core.viewer.VideoState
import kotlinx.coroutines.delay

/**
 * A video page in the viewer (P6.4): the thumbnail and a play button until
 * played (decision 3, no autoplay), then the platform's secure surface
 * ([surface]) with play/pause, a seek bar and the times.
 */
@Composable
internal fun VideoPage(
    item: ItemV2,
    thumbnails: ThumbnailRequests<ImageBitmap>,
    newVideo: (ItemV2) -> VideoModel,
    surface: @Composable (VideoModel, Modifier) -> Unit,
    /** The pager has settled on this page; swiping away releases the player. */
    settled: Boolean,
    controlsShown: Boolean,
    onTap: () -> Unit,
    onPlayingChanged: (Boolean) -> Unit,
    /** Room under the seek bar for the viewer's bottom bar while the bars show (P21.5). */
    bottomRoom: Dp = 0.dp,
    /** Told of a finger that goes down on the controls row, before the page's own swipes see it. */
    onControlsDown: ((PointerId) -> Unit)? = null,
) {
    val video = remember(item.id) { newVideo(item) }
    DisposableEffect(video) {
        onDispose {
            video.release()
            onPlayingChanged(false)
        }
    }
    LaunchedEffect(settled) { if (!settled) video.release() }
    LaunchedEffect(video.playing) { onPlayingChanged(video.playing) }

    var position by remember { mutableLongStateOf(0L) }
    LaunchedEffect(video.engine) {
        while (video.engine != null) {
            position = video.positionMs()
            delay(200)
        }
        position = 0
    }

    val state = video.state
    val showSurface = video.engine != null && state != VideoState.IDLE && state != VideoState.ERROR
    Box(
        Modifier.fillMaxSize().pointerInput(item.id) { detectTapGestures(onTap = { onTap() }) },
        contentAlignment = Alignment.Center,
    ) {
        if (showSurface) {
            val ratio = if (video.videoWidth > 0 && video.videoHeight > 0) video.videoWidth.toFloat() / video.videoHeight else 16f / 9f
            surface(video, Modifier.aspectRatio(ratio).semantics { contentDescription = "Video" })
        }
        if (!showSurface || state == VideoState.LOADING) {
            ViewerThumbnail(item, thumbnails, onTap)
        }

        val controls = controlsShown || !video.playing
        if (state == VideoState.ERROR) {
            Note("This video can't be played.", Modifier.align(Alignment.BottomCenter))
        }
        val ember = emberUi()
        val reduced = emberReduced()
        // Ember: the play button pops, the seek bar fades with the viewer's chrome.
        val pop = if (ember) VaultTransition(EmberMotion.popIn(reduced), EmberMotion.popOut()) else VaultMotion.pop()
        val bar = if (ember) VaultTransition(EmberMotion.appear(reduced), EmberMotion.vanish()) else VaultMotion.bar()
        val barFade = VaultMotion.fade()
        AnimatedVisibility(
            visible = controls && state != VideoState.ERROR,
            enter = pop.enter,
            exit = pop.exit,
            modifier = Modifier.align(Alignment.Center),
        ) {
            if (ember) {
                EmberPlayButton(playing = video.playing, onClick = video::toggle)
            } else {
                PlayButton(playing = video.playing, onClick = video::toggle, modifier = Modifier)
            }
        }
        AnimatedVisibility(
            visible = controls && state != VideoState.ERROR,
            enter = if (ember) bar.enter else barFade.enter + bar.enter,
            exit = if (ember) bar.exit else barFade.exit + bar.exit,
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            val duration = video.durationMs.coerceAtLeast(1)
            DarkChrome {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .then(
                            if (onControlsDown != null) {
                                Modifier.pointerInput(Unit) { awaitEachGesture { onControlsDown(awaitFirstDown(requireUnconsumed = false).id) } }
                            } else {
                                Modifier
                            },
                        )
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.75f))))
                        .navigationBarsPadding()
                        .padding(bottom = if (controlsShown) bottomRoom else 0.dp)
                        .padding(start = 20.dp, end = 20.dp, top = 32.dp, bottom = 12.dp),
                ) {
                    Slider(
                        value = position.coerceIn(0, duration).toFloat(),
                        onValueChange = {
                            video.scrub(it.toLong())
                            position = it.toLong()
                        },
                        onValueChangeFinished = video::scrubEnd,
                        valueRange = 0f..duration.toFloat(),
                        enabled = video.engine != null,
                        modifier = Modifier.semantics { contentDescription = "Seek" },
                        colors = if (ember) emberSeekColors() else SliderDefaults.colors(),
                    )
                    val times = if (ember) Ember.type.caption.tabular() else MaterialTheme.typography.labelMedium.tabular()
                    Row(Modifier.fillMaxWidth()) {
                        Text(duration(position).takeIf { position > 0 || video.engine != null } ?: "0:00", color = Color.White, style = times)
                        Box(Modifier.weight(1f))
                        Text(duration(video.durationMs), color = Color.White, style = times)
                    }
                }
            }
        }
    }
}

@Composable
private fun Note(text: String, modifier: Modifier) {
    Text(
        text,
        color = Color.White,
        textAlign = TextAlign.Center,
        modifier = modifier
            .padding(bottom = 128.dp)
            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
    )
}

/**
 * A round play or pause button. The icon swaps with a quick spin and scale,
 * and the button squares off slightly while pressed.
 */
@Composable
private fun PlayButton(playing: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val corner by animateFloatAsState(if (pressed) 30f else 50f, VaultMotion.snappy(), label = "play shape")
    val swap = VaultMotion.swap()
    Box(
        modifier
            .size(80.dp)
            .pressScale()
            .clip(RoundedCornerShape(percent = corner.toInt().coerceIn(0, 50)))
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(interactionSource = interaction, indication = androidx.compose.material3.ripple(), onClick = onClick)
            .semantics { contentDescription = if (playing) "Pause" else "Play" },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            playing,
            transitionSpec = { swap.together },
            label = "play icon",
        ) { isPlaying ->
            Icon(
                if (isPlaying) VaultIcons.PauseFilled else VaultIcons.PlayArrowFilled,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(40.dp),
            )
        }
    }
}

/** Ember's seek bar over a video: white on a faint white track, no tick marks. */
@Composable
private fun emberSeekColors() = SliderDefaults.colors(
    thumbColor = Color.White,
    activeTrackColor = Color.White,
    inactiveTrackColor = Color.White.copy(alpha = 0.3f),
    activeTickColor = Color.Transparent,
    inactiveTickColor = Color.Transparent,
    disabledThumbColor = Color.White.copy(alpha = 0.5f),
    disabledActiveTrackColor = Color.White.copy(alpha = 0.5f),
    disabledInactiveTrackColor = Color.White.copy(alpha = 0.2f),
)

/** Ember's play or pause: a 72 dp dark circle with a hairline, Ember's press, the icon swapping with a fade. */
@Composable
private fun EmberPlayButton(playing: Boolean, onClick: () -> Unit) {
    val reduced = emberReduced()
    Box(
        Modifier
            .size(72.dp)
            .emberClickable(CircleShape, onClick = onClick)
            .background(Color.Black.copy(alpha = 0.45f), CircleShape)
            .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
            .semantics { contentDescription = if (playing) "Pause" else "Play" },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            playing,
            transitionSpec = { EmberMotion.appear(reduced) togetherWith EmberMotion.vanish() },
            label = "play icon",
        ) { isPlaying ->
            Icon(
                if (isPlaying) VaultIcons.PauseFilled else VaultIcons.PlayArrowFilled,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(36.dp),
            )
        }
    }
}
