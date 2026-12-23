package com.cairnlabs.core.recovery

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri

/**
 * Draws [RecoveryWordsPage] as one A4 page with Android's own [PdfDocument] (no library, as the scanner, P18.6) and
 * writes it straight into the document the owner chose in the file picker (P19.2). Nothing goes through a temp file
 * or MediaStore (CLAUDE.md rules 3 and 6; rule 2's exception for this file). Worker thread.
 */
object AndroidRecoveryWordsPdf {

    private const val WIDTH = 595 // A4 at 72 points an inch
    private const val HEIGHT = 842
    private const val MARGIN = 56f

    /** Writes the page to [uri]; false if it could not be written (the caller then deletes the document). */
    fun write(context: Context, uri: Uri, words: List<String>, year: Int, month: Int, day: Int): Boolean {
        require(words.size == 12) { "12 words" }
        val pdf = PdfDocument()
        return try {
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(WIDTH, HEIGHT, 1).create())
            draw(page.canvas, words, year, month, day)
            pdf.finishPage(page)
            val out = context.contentResolver.openOutputStream(uri, "wt") ?: return false
            out.use { pdf.writeTo(it) }
            true
        } catch (e: Exception) {
            false
        } finally {
            pdf.close()
        }
    }

    private fun draw(canvas: android.graphics.Canvas, words: List<String>, year: Int, month: Int, day: Int) {
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 26f; typeface = Typeface.DEFAULT_BOLD }
        val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f }
        val number = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 15f; color = 0xFF666666.toInt() }
        val word = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 22f; typeface = Typeface.MONOSPACE }

        var y = MARGIN + 30f
        canvas.drawText(RecoveryWordsPage.TITLE, MARGIN, y, title)
        y += 26f
        canvas.drawText(RecoveryWordsPage.madeOn(year, month, day), MARGIN, y, body)

        // Two columns of six, read down the first then the second: 1–6 left, 7–12 right.
        val top = y + 54f
        val columnX = floatArrayOf(MARGIN, WIDTH / 2f + 10f)
        for (i in words.indices) {
            val x = columnX[i / 6]
            val rowY = top + (i % 6) * 44f
            canvas.drawText(RecoveryWordsPage.number(i), x, rowY, number)
            canvas.drawText(words[i], x + 34f, rowY, word)
        }

        y = top + 6 * 44f + 30f
        for (line in RecoveryWordsPage.NOTES) {
            canvas.drawText(line, MARGIN, y, body)
            y += 20f
        }
    }
}
