package com.cairnlabs.core.ui.ember

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.luminance

/**
 * For a screen that is drawn with Ember's parts in both looks: where Ember is off ([on] false), its tokens follow the
 * theme's light or dark, not Ember's dark default.
 */
@Composable
internal fun EmberTokensFor(on: Boolean, content: @Composable () -> Unit) {
    if (on) {
        content()
    } else {
        val colors = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) EmberDarkColors else EmberLightColors
        CompositionLocalProvider(LocalEmberColors provides colors, content = content)
    }
}
