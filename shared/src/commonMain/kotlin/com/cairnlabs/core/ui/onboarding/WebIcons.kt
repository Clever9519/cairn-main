package com.cairnlabs.core.ui.onboarding

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** P31.11: the website's line icons (`Icon.astro`), for the pills under page 1's words, as on the website's hero. */
internal object WebIcons {
    val ShieldCheck: ImageVector by lazy { line("ShieldCheck", "M12 3 5 6v5c0 4.5 3 8.3 7 10 4-1.7 7-5.5 7-10V6l-7-3ZM9 12l2 2 4-4") }
    val User: ImageVector by lazy { line("User", "M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8ZM4 21c1-4 4.5-6 8-6s7 2 8 6") }
    val WifiOff: ImageVector by lazy {
        line("WifiOff", "M2.5 8.5A14 14 0 0 1 9 5.2M14.5 5.1a14 14 0 0 1 7 3.4M5.5 12a9.5 9.5 0 0 1 4-2.2M18.5 12a9.5 9.5 0 0 0-1.7-1.3M8.8 15.5a4.8 4.8 0 0 1 6.4 0M12 19h.01M3 3l18 18")
    }

    // P36.10: the new onboarding's rows, the approved prototype's own drawings.
    val Padlock: ImageVector by lazy { line("Padlock", "M7 10h10a2 2 0 0 1 2 2v6a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2v-6a2 2 0 0 1 2-2ZM8 10V7a4 4 0 0 1 8 0v3") }
    val Chip: ImageVector by lazy {
        line("Chip", "M9 7h6a2 2 0 0 1 2 2v6a2 2 0 0 1-2 2H9a2 2 0 0 1-2-2V9a2 2 0 0 1 2-2ZM10 3v4M14 3v4M10 17v4M14 17v4M3 10h4M3 14h4M17 10h4M17 14h4")
    }
    val Code: ImageVector by lazy { line("Code", "M8 7l-5 5 5 5M16 7l5 5-5 5M13 5l-2 14") }
    val NoAccount: ImageVector by lazy { line("NoAccount", "M8 8a4 4 0 1 0 8 0a4 4 0 1 0-8 0ZM5 20c1-4 4-6 7-6s6 2 7 6M4 4l16 16") }
    val NoServer: ImageVector by lazy {
        line("NoServer", "M6 4h12a2 2 0 0 1 2 2v3a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2ZM6 13h12a2 2 0 0 1 2 2v3a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2v-3a2 2 0 0 1 2-2ZM8 7.5h.01M8 16.5h.01M3 3l18 18")
    }
    val Plane: ImageVector by lazy { line("Plane", "M21 4L3 11l6 3 3 6zM9 14l5-5") }
    val Decoy: ImageVector by lazy { line("Decoy", "M6 4h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2ZM20 8v10a2 2 0 0 1-2 2H8") }
    val Bolt: ImageVector by lazy { line("Bolt", "M13 3L5 14h6l-1 7 8-11h-6z") }
    val Mask: ImageVector by lazy { line("Mask", "M4 6c5 2 11 2 16 0v6c0 5-4 8-8 8s-8-3-8-8zM8 11h2M14 11h2") }
    val Intruder: ImageVector by lazy { line("Intruder", "M4 8h3l2-3h6l2 3h3v11H4zM8.8 13a3.2 3.2 0 1 0 6.4 0a3.2 3.2 0 1 0-6.4 0Z") }
    val Phone: ImageVector by lazy { line("Phone", "M9 3h6a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H9a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2ZM11 18h2") }

    /** Stroked 2.2 wide in a 24-unit box, as the website draws its pills' icons; the icon's tint colours it. */
    private fun line(name: String, pathData: String): ImageVector =
        ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .addPath(
                pathData = addPathNodes(pathData),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            .build()
}
