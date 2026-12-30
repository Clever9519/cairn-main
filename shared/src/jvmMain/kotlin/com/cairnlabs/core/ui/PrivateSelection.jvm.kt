@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.cairnlabs.core.ui

import androidx.compose.ui.platform.ClipEntry
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable

internal actual fun clipText(entry: ClipEntry): String? =
    (entry.nativeClipEntry as? Transferable)?.takeIf { it.isDataFlavorSupported(DataFlavor.stringFlavor) }?.getTransferData(DataFlavor.stringFlavor) as? String
