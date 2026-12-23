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
