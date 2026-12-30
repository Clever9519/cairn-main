package com.cairnlabs.core.ui

import androidx.compose.ui.platform.ClipEntry

/** No shared screen with selectable text is shown on iPhone; nothing is copied rather than copied another way. */
internal actual fun clipText(entry: ClipEntry): String? = null
