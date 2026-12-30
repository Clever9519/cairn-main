package com.cairnlabs.core.ui

import androidx.compose.ui.platform.ClipEntry

internal actual fun clipText(entry: ClipEntry): String? = entry.clipData.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
