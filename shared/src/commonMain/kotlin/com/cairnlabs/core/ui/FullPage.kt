package com.cairnlabs.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.ui.ember.emberCalm
import com.cairnlabs.core.ui.ember.emberUi

/*
 * P36.11: a whole page over whatever is on screen, the camera and the scanner included, for the Pro page and the
 * trial's page. It is a window of the app like a sheet: it keeps the secure flag (no policy is passed), takes Back
 * itself, and a lock removes it in the same frame, with whatever opened it. Closing it returns to that place.
 */

/** The window: the whole screen, under the bars too, with the bars' icons dark on a light page. */
@Composable
internal expect fun FullPageWindow(onBack: () -> Unit, darkIcons: Boolean, content: @Composable () -> Unit)

/**
 * An Ember page in its own window. It comes in from the right and goes back that way; less movement is a short fade.
 * [onClosed] runs once it is gone. [content] gets the way to close it.
 */
@Composable
internal fun EmberFullPage(onClosed: () -> Unit, content: @Composable (close: () -> Unit) -> Unit) {
    if (!emberUi()) return
    val calm = emberCalm()
    val shown = remember { Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    val closed by rememberUpdatedState(onClosed)
    FullPageWindow(onBack = { closing = true }, darkIcons = !Ember.colors.isDark) {
        WindowCountsAsUse()
        // Inside the window, and after its first frame: the window and the page are not yet there before it (P36.16).
        LaunchedEffect(closing) {
            if (!closing) withFrameNanos { }
            shown.animateTo(if (closing) 0f else 1f, EmberMotion.page(if (closing) EmberMotion.PopMs else EmberMotion.PushMs, calm))
            if (closing) closed()
        }
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val p = shown.value
                    when {
                        calm -> alpha = p
                        else -> translationX = (1f - p) * size.width
                    }
                }
                .background(Ember.colors.bg),
        ) { content { closing = true } }
    }
}

/** A full page's inside: the one page header, then a one-step column whose [actions] stay in view where they fit. */
@Composable
internal fun FullPageColumn(
    title: String,
    onClose: () -> Unit,
    /** Drawn in the middle of the header, beside the back button: for a page whose title is its own heading. */
    picture: (@Composable () -> Unit)? = null,
    actions: @Composable ColumnScope.() -> Unit,
    content: @Composable ColumnScope.(tight: Boolean) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val tight = maxHeight < 700.dp
        val tall = maxHeight >= 900.dp
        Column(Modifier.fillMaxSize()) {
            Box(contentAlignment = Alignment.Center) {
                FlowHeader(title, onClose, Modifier.padding(horizontal = 16.dp), back = true)
                picture?.invoke()
            }
            StepColumn(Modifier.weight(1f), centerVertically = tall, actions = actions) {
                content(tight)
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}
