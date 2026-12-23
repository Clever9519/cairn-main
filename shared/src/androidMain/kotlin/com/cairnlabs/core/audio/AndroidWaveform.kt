package com.cairnlabs.core.audio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.ByteArrayOutputStream

/**
 * A recording's thumbnail (P18.1, docs/VAULT_FORMAT.md §4): its waveform as
 * white bars on black, a JPEG of a few kilobytes. The screens draw it tinted,
 * reading brightness as coverage, so it suits either theme and can show what
 * has been played.
 */
object AndroidWaveform {
    const val WIDTH = 480
    const val HEIGHT = 120
    const val BARS = WaveformBars.COUNT

    /** The JPEG, or null if there is nothing to draw. Well under the 64 KiB a thumbnail may be. */
    fun render(levels: FloatArray): ByteArray? {
        if (levels.isEmpty()) return null
        val bars = WaveformBars.of(levels)
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.BLACK)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            val slot = WIDTH.toFloat() / BARS
            val barWidth = slot * 0.6f
            for ((i, level) in bars.withIndex()) {
                val h = maxOf(barWidth, level * HEIGHT * 0.9f)
                val x = i * slot + (slot - barWidth) / 2
                val top = (HEIGHT - h) / 2
                canvas.drawRoundRect(x, top, x + barWidth, top + h, barWidth / 2, barWidth / 2, paint)
            }
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
            return out.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }
}
