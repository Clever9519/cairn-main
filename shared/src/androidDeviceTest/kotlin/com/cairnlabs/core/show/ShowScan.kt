package com.cairnlabs.core.show

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.AppHost
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.scan.AndroidScanPlatform
import com.cairnlabs.core.scan.MarkBox
import com.cairnlabs.core.scan.PageMark
import com.cairnlabs.core.scan.ScanModel
import com.cairnlabs.core.ui.ScanScreen
import com.cairnlabs.core.ui.ember.EmberRoot
import com.cairnlabs.core.ui.ember.rememberAppearance
import com.cairnlabs.core.ui.theme.VaultTheme
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * `scan=true`: the one-window scan editor alone, with four made-up pages put in as the camera would: two sheets, a
 * page with no edges to find, and a sheet with a black box.
 */
object ShowScan {
    var model: ScanModel? = null

    /** Off the main thread: each page is handed over and waited for. */
    fun fill(host: AppHost, vault: UnlockedVaultV2) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var made: ScanModel
        instrumentation.runOnMainSync {
            made = host.newScan(vault) {}
            made.oneWindow = host.emberUi
        }
        listOf("Electricity bill" to true, "Rent receipt" to true, "Close-up note" to false, "Prescription" to true).forEach { (title, sheet) ->
            val done = CountDownLatch(1)
            val jpeg = page(title, sheet)
            if (!sheet) {
                // Put in with no edges found, as the finder leaves a page it cannot make out.
                val platform = AndroidScanPlatform(instrumentation.targetContext.applicationContext)
                val image = checkNotNull(platform.decodeJpeg(jpeg))
                val thumbnail = platform.thumbnail(image, ScanModel.THUMBNAIL_SIDE)
                instrumentation.runOnMainSync { made.session.add(image, thumbnail = thumbnail, found = null) }
                return@forEach
            }
            instrumentation.runOnMainSync { made.addJpeg(jpeg) { done.countDown() } }
            done.await(30, TimeUnit.SECONDS)
        }
        instrumentation.runOnMainSync {
            made.review()
            made.openPage(made.session.pages[3].id)
            made.setMarks(listOf(PageMark.Hide(MarkBox(0.1f, 0.22f, 0.62f, 0.3f))))
            made.endUndo()
            made.openPage(made.session.pages[0].id)
            model = made
        }
    }

    /** A sheet of paper on a dark table, or (with no [sheet]) print that fills the whole photo, so no edges show. */
    fun page(title: String, sheet: Boolean): ByteArray {
        val bitmap = Bitmap.createBitmap(1200, 1600, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawColor(if (sheet) Color.rgb(58, 44, 36) else Color.rgb(226, 220, 208))
        if (sheet) {
            paint.color = Color.rgb(246, 243, 236)
            canvas.drawPath(
                Path().apply {
                    moveTo(150f, 170f)
                    lineTo(1060f, 210f)
                    lineTo(1030f, 1450f)
                    lineTo(120f, 1410f)
                    close()
                },
                paint,
            )
        }
        paint.color = Color.rgb(30, 28, 26)
        paint.textSize = 72f
        paint.isFakeBoldText = true
        canvas.drawText(title, 220f, 330f, paint)
        paint.color = Color.rgb(120, 112, 104)
        // With no sheet: one scrawl and nothing with straight sides for the finder to take for a page.
        if (!sheet) {
            canvas.drawCircle(600f, 900f, 90f, paint)
        } else for (i in 0..15) canvas.drawRect(220f, 430f + i * 58f, if (i % 4 == 3) 640f else 960f, 450f + i * 58f, paint)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    @Composable
    fun Page(host: AppHost, scan: ScanModel) {
        val appearance = rememberAppearance(host)
        EmberRoot(appearance) {
            VaultTheme(dark = appearance?.dark(false) == true, font = host.brandFont) {
                Surface(Modifier.fillMaxSize()) { ScanScreen(scan, onClose = {}, onOpen = {}, onDone = {}) }
            }
        }
    }
}
