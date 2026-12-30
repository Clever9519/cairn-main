package com.cairnlabs.core.ui

import com.cairnlabs.core.ui.ember.emberReduced
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.ui.theme.animationsOn

/*
 * The endless motion of the app, in one place (P21.9; plan rule 10): spinners, the wave on a progress bar and the
 * recording dot. With the system's "Remove animations" on, each holds still. Screens use these, never Material's
 * indicators directly (`MotionAccessSourceTest`). The cat and its floating icon are in Cat.kt.
 */

/** A still indicator tells a screen reader the same thing a moving one does: busy, with no figure. */
private fun Modifier.busy(): Modifier = clearAndSetSemantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }

/** The morphing "working" shape; one still shape with "Remove animations" on. */
@Composable
internal fun BusyIndicator(modifier: Modifier = Modifier) {
    if (animationsOn()) LoadingIndicator(modifier) else LoadingIndicator(progress = { 1f }, modifier = modifier.busy())
}

/** The spinning ring; three quarters of a still ring with "Remove animations" on. */
@Composable
internal fun BusyRing(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    if (animationsOn()) {
        CircularProgressIndicator(modifier, color = color)
    } else {
        CircularProgressIndicator(progress = { 0.75f }, modifier = modifier.busy(), color = color)
    }
}

/** A bar for work of unknown length; a still, empty track with "Remove animations" on. */
@Composable
internal fun BusyBar(modifier: Modifier = Modifier) {
    if (animationsOn()) {
        LinearWavyProgressIndicator(modifier = modifier)
    } else {
        LinearProgressIndicator(progress = { 0f }, modifier = modifier.busy(), drawStopIndicator = {})
    }
}

/** A progress bar filled to [progress] (0 to 1). Its wave runs along it, and stands still with "Remove animations" on. */
@Composable
internal fun WavyBar(progress: () -> Float, modifier: Modifier = Modifier) {
    val wavelength = WavyProgressIndicatorDefaults.LinearDeterminateWavelength
    LinearWavyProgressIndicator(progress = progress, modifier = modifier, waveSpeed = if (animationsOn()) wavelength else 0.dp)
}

/** How strong a breathing dot is: it fades to a quarter and back, and stays full with "Remove animations" on. */
@Composable
internal fun breathing(): State<Float> {
    // Ember's Reduce motion (Android) stops decorative loops too (motion.md 12); spinners keep turning.
    if (!animationsOn() || emberReduced()) return remember { mutableFloatStateOf(1f) }
    val transition = rememberInfiniteTransition(label = "breathing")
    return transition.animateFloat(1f, 0.25f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "dot")
}
