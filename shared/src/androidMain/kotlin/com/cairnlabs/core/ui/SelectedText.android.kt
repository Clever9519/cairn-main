package com.cairnlabs.core.ui

import androidx.compose.foundation.ComposeFoundationFlags
import androidx.compose.foundation.ExperimentalFoundationApi

/** Text chosen on screen or in a text field stays in the app until the owner copies it. */
object SelectedText {
    /**
     * Compose hands selected words, with the words around them, to Android's TextClassifier, which may be another app
     * (rules 2 and 3). This flag is the only way to it in foundation 1.12.1, for selectable text and for both kinds of text
     * field: off, no suggested selection and no classified text is asked for. Called before the first screen of the process.
     */
    @OptIn(ExperimentalFoundationApi::class)
    fun keepInTheApp() {
        ComposeFoundationFlags.isSmartSelectionEnabled = false
    }
}
