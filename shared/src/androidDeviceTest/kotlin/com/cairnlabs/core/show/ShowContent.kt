package com.cairnlabs.core.show

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.pdf.PdfDocument
import com.cairnlabs.core.audio.AndroidWaveform
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.media.AndroidThumbnails
import com.cairnlabs.core.media.TestVideos
import com.cairnlabs.core.notes.JournalDays
import com.cairnlabs.core.notes.NoteEditorModel
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin

/** Made-up content, all drawn or generated here: shapes, tones and invented text. No real people. */
class ShowContent(private val vault: UnlockedVaultV2, private val scratch: File) {

    private val now = System.currentTimeMillis()
    private fun daysAgo(days: Int, hours: Int = 0) = now - days * 86_400_000L - hours * 3_600_000L

    /** The owner's vault; [less] for a decoy. */
    fun fill(less: Boolean) {
        val photos = photos(if (less) 7 else 30)
        if (less) {
            val album = vault.createAlbum("Garden", daysAgo(20))
            vault.addToAlbum(album.id, photos.take(3).map { it.id })
            file("Shopping list.txt", "text/plain", "Milk\nBread\nApples\n".encodeToByteArray(), null, daysAgo(3))
            note("Recipes to try", "Lentil soup, then the lemon cake.", daysAgo(2))
            return
        }
        video(1, 320, 240, daysAgo(4))
        video(2, 240, 320, daysAgo(41))
        val trip = vault.createAlbum("Hill trip", daysAgo(50))
        vault.addToAlbum(trip.id, photos.drop(2).take(9).map { it.id })
        val home = vault.createAlbum("Home repairs", daysAgo(30))
        vault.addToAlbum(home.id, photos.drop(14).take(5).map { it.id })
        vault.createAlbum("To sort", daysAgo(10))
        vault.setFavourite(photos[1].id, true)
        vault.moveToRecentlyDeleted(listOf(photos.last().id), daysAgo(1))

        recording("Meeting idea", 8, 330.0, daysAgo(1, 2))
        recording("Guitar riff", 14, 196.0, daysAgo(12))
        recording("Things to remember", 5, 440.0, daysAgo(37))

        val folder = vault.createAlbum("Flat papers", daysAgo(33), forFiles = true)
        val lease = pdf("Lease agreement.pdf", listOf("Lease agreement", "Page two: house rules"), ItemV2.SOURCE_IMPORT, daysAgo(33))
        val bill = pdf("Water bill November.pdf", listOf("Water bill, 420.00"), ItemV2.SOURCE_IMPORT, daysAgo(21))
        vault.addToAlbum(folder.id, listOf(lease.id, bill.id))
        pdf("Scan of warranty card.pdf", listOf("Warranty card, two years"), ItemV2.SOURCE_SCANNER, daysAgo(6))
        pdf("Boarding pass.pdf", listOf("Boarding pass, seat 14C"), ItemV2.SOURCE_IMPORT, daysAgo(16))
        file("Packing list.txt", "text/plain", "Torch\nCharger\nRain jacket\nSocks\n".encodeToByteArray(), null, daysAgo(52))

        note("Wi-Fi at the cabin", "Network is on the fridge. The router restarts from the switch behind the sofa.", daysAgo(0, 3))
        note("Gift ideas", "A plant for Asha's desk, a puzzle for Sam, the blue mug for Dad.", daysAgo(5))
        note("Car service", "Change the oil in March. Ask about the rattle near the back left door.", daysAgo(19))
        note("A very long title that should have to wrap or end with dots on a narrow screen", "Short body.", daysAgo(44))
        checklist("Weekend jobs", listOf("Water the plants" to true, "Fix the shelf" to false, "Return the library books" to false), daysAgo(2))
        journal("Rain all day", "Stayed in and sorted the old photos. Soup for dinner.", daysAgo(1))
        journal("First frost", "The garden was white until nine. Walked to the bakery.", daysAgo(9))
        withAttachments()
        // P36.19: two photos large and grainy enough for a smaller Drive copy to save space.
        vault.addToAlbum(trip.id, listOf(large(3600, 2700, 1, daysAgo(8)).id, large(2700, 3600, 2, daysAgo(27)).id))
    }

    private fun large(w: Int, h: Int, seed: Int, at: Long): ItemV2 {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(90, 120, 150))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val random = java.util.Random(seed.toLong())
        repeat(60_000) {
            paint.color = Color.HSVToColor(floatArrayOf(random.nextInt(360).toFloat(), 0.6f, 0.3f + 0.7f * random.nextFloat()))
            canvas.drawCircle(random.nextInt(w).toFloat(), random.nextInt(h).toFloat(), 3f + random.nextInt(18), paint)
        }
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 96, out)
        bitmap.recycle()
        val jpeg = out.toByteArray()
        return vault.addItem(
            NewItemV2(
                ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = at, addedAt = at, width = w.toLong(), height = h.toLong(),
                originalName = "IMG_200$seed.jpg", source = ItemV2.SOURCE_IMPORT,
            ),
            source(jpeg),
            AndroidThumbnails.imageFromBytes(jpeg).jpeg,
        )
    }

    /** P36.19: notes with 3, 4 and 12 attachments. */
    private fun withAttachments() {
        val long = file(
            "A very long file name for the signed tenancy agreement, final copy, with every page and annex.txt",
            "text/plain", "Signed.\n".encodeToByteArray(), null, daysAgo(60),
        )
        val live = vault.items.filter { it.deletedAt == 0L }
        fun some(type: Long, count: Int) = live.filter { it.mediaType == type }.take(count)
        val photos = some(ItemV2.MEDIA_PHOTO, 8)
        val sound = some(ItemV2.MEDIA_AUDIO, 1)
        val files = some(ItemV2.MEDIA_FILE, 8).filter { it.id != long.id }
        attached("Three things", photos.take(1) + sound + long, daysAgo(0, 2))
        attached("Four things", photos.take(2) + sound + long, daysAgo(0, 1))
        attached("Twelve things", photos.take(6) + sound + long + some(ItemV2.MEDIA_VIDEO, 2) + files.take(2), daysAgo(0))
    }

    private fun attached(title: String, items: List<ItemV2>, at: Long) = editor(NoteKind.TEXT, at).let { e ->
        e.title = title
        e.body = "Keep these together. The receipts and the pictures from the visit are below."
        e.attach(items.map { it.id })
        check(e.saveNow {}) { "note not saved" }
    }

    private fun photos(count: Int): List<ItemV2> = (0 until count).map { i ->
        // Spread over about three months, newest first.
        val at = daysAgo(i * 3 + i % 2, i % 5)
        val (w, h) = when (i % 3) { 0 -> 1200 to 900; 1 -> 900 to 1200; else -> 1000 to 1000 }
        val jpeg = picture(w, h, i)
        val made = AndroidThumbnails.imageFromBytes(jpeg)
        vault.addItem(
            NewItemV2(
                ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = at, addedAt = at, width = w.toLong(), height = h.toLong(),
                originalName = "IMG_%04d.jpg".format(1000 + i), source = ItemV2.SOURCE_IMPORT,
            ),
            source(jpeg),
            made.jpeg,
        )
    }

    private fun picture(w: Int, h: Int, i: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val hue = (i * 47 % 360).toFloat()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            Color.HSVToColor(floatArrayOf(hue, 0.45f, 0.95f)), Color.HSVToColor(floatArrayOf((hue + 40) % 360, 0.7f, 0.5f)), Shader.TileMode.CLAMP,
        )
        canvas.drawPaint(paint)
        paint.shader = null
        paint.color = Color.HSVToColor(floatArrayOf((hue + 180) % 360, 0.55f, 0.95f))
        canvas.drawCircle(w * (0.25f + 0.1f * (i % 5)), h * 0.3f, w * 0.14f, paint)
        paint.color = Color.HSVToColor(floatArrayOf((hue + 120) % 360, 0.5f, 0.4f))
        when (i % 3) {
            0 -> canvas.drawPath(Path().apply { moveTo(0f, h * 1f); lineTo(w * 0.4f, h * 0.45f); lineTo(w * 0.8f, h * 1f); close() }, paint)
            1 -> canvas.drawRoundRect(w * 0.2f, h * 0.55f, w * 0.8f, h * 0.85f, 60f, 60f, paint)
            else -> canvas.drawOval(-w * 0.2f, h * 0.65f, w * 1.2f, h * 1.4f, paint)
        }
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private fun video(seconds: Int, w: Int, h: Int, at: Long) {
        val temp = File(scratch, "show-video.mp4")
        TestVideos.encode(temp, w, h, seconds)
        val made = AndroidThumbnails.videoFromFile(temp)
        val bytes = temp.readBytes()
        temp.delete()
        vault.addItem(
            NewItemV2(
                ItemV2.MEDIA_VIDEO, "video/mp4", createdAt = at, addedAt = at, width = made.details.width.toLong(),
                height = made.details.height.toLong(), durationMs = made.details.durationMs.toLong(),
                originalName = "VID_000$seconds.mp4", source = ItemV2.SOURCE_IMPORT,
            ),
            source(bytes),
            made.jpeg,
        )
    }

    /** A WAV tone that swells and fades. */
    private fun recording(name: String, seconds: Int, hz: Double, at: Long) {
        val rate = 8_000
        val samples = rate * seconds
        val wav = ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        wav.put("RIFF".toByteArray()).putInt(36 + samples * 2).put("WAVEfmt ".toByteArray())
        wav.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        wav.put("data".toByteArray()).putInt(samples * 2)
        fun level(n: Int) = (0.15 + 0.8 * Math.abs(sin(n * 9.0 / samples) * sin(n * 31.0 / samples))).toFloat()
        for (n in 0 until samples) wav.putShort((sin(2 * Math.PI * hz * n / rate) * level(n) * 12_000).toInt().toShort())
        val levels = FloatArray(200) { level(it * samples / 200) }
        vault.addItem(
            NewItemV2(
                ItemV2.MEDIA_AUDIO, "audio/wav", createdAt = at, addedAt = at, durationMs = seconds * 1000L,
                originalName = name, source = ItemV2.SOURCE_RECORDER,
            ),
            source(wav.array()),
            AndroidWaveform.render(levels),
        )
    }

    private fun pdf(name: String, pages: List<String>, from: Long, at: Long): ItemV2 {
        val doc = PdfDocument()
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.DKGRAY; textSize = 28f }
        fun draw(canvas: Canvas, heading: String) {
            canvas.drawColor(Color.WHITE)
            canvas.drawText(heading, 40f, 80f, ink)
            for (line in 0 until 14) canvas.drawRect(40f, 130f + line * 42f, 420f + (line * 37 % 130), 142f + line * 42f, ink)
        }
        pages.forEachIndexed { n, heading ->
            val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, n + 1).create())
            draw(page.canvas, heading)
            doc.finishPage(page)
        }
        val out = ByteArrayOutputStream()
        doc.writeTo(out)
        doc.close()
        val first = Bitmap.createBitmap(595, 842, Bitmap.Config.ARGB_8888)
        draw(Canvas(first), pages[0])
        val jpeg = ByteArrayOutputStream().also { first.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        first.recycle()
        return file(name, "application/pdf", out.toByteArray(), AndroidThumbnails.imageFromBytes(jpeg).jpeg, at, from, pages.size.toLong())
    }

    private fun file(
        name: String, mime: String, bytes: ByteArray, thumbnail: ByteArray?, at: Long,
        from: Long = ItemV2.SOURCE_IMPORT, pages: Long = 0,
    ): ItemV2 = vault.addItem(
        NewItemV2(ItemV2.MEDIA_FILE, mime, createdAt = at, addedAt = at, originalName = name, source = from, pageCount = pages),
        source(bytes),
        thumbnail,
    )

    /** Notes go through the app's own editor model, run on this thread. */
    private fun editor(kind: Long, at: Long) = NoteEditorModel(
        vault = vault, existing = null, newKind = kind, worker = { it() }, main = { it() }, clock = { at },
        zoneOffsetMs = { java.util.TimeZone.getDefault().getOffset(it) },
    )

    private fun note(title: String, body: String, at: Long) = editor(NoteKind.TEXT, at).let {
        it.title = title
        it.body = body
        check(it.saveNow {}) { "note not saved" }
    }

    private fun checklist(title: String, rows: List<Pair<String, Boolean>>, at: Long) = editor(NoteKind.CHECKLIST, at).let { e ->
        e.title = title
        rows.forEachIndexed { i, (text, done) ->
            val row = if (i == 0) e.rows.first() else e.addRow()
            row.text = text
            row.done = done
        }
        check(e.saveNow {}) { "checklist not saved" }
    }

    private fun journal(title: String, body: String, at: Long) = editor(NoteKind.JOURNAL, at).let {
        it.moveToDay(JournalDays.dayOf(at, java.util.TimeZone.getDefault().getOffset(at)))
        it.title = title
        it.body = body
        check(it.saveNow {}) { "journal not saved" }
    }
}
