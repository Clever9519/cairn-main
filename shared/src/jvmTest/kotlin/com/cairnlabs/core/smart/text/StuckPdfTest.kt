package com.cairnlabs.core.smart.text

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.scan.ScanArgb
import com.cairnlabs.core.smart.SmartLook
import com.cairnlabs.core.smart.smartFile
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Text reading with a PDF whose page never ends ([OwnThreadPdf], 2026-12-29), through the shared [TextModel]. */
class StuckPdfTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    /** The first piece of work (opening) runs at once; every page's never ends. Time passes only in [nap]. */
    private class Threads : DrawThreads {
        var time = 0L
        var started = 0
        override fun start(block: () -> Unit) {
            if (started++ == 0) block()
        }
        override fun now() = time
        override fun nap(ms: Long) {
            time += ms
        }
    }

    private object Paper : PdfPaper {
        override fun open() = 1
        override fun draw(index: Int, longSide: Int): ScanArgb? = null
        override fun same(pdf: ByteArray) = false
        override fun release() = Unit
    }

    private object Models : OcrModels {
        override val characters = listOf("a")
        override fun detect(input: FloatArray, height: Int, width: Int) = FloatArray(height * width)
        override fun recognize(input: FloatArray, count: Int, width: Int): RecOutput = error("nothing to read")
    }

    private val threads = Threads()

    private fun model(unlocked: () -> Boolean = { true }) =
        TextModel(TEXT_MODEL_ID, { Models }, { null }, { pdf -> OwnThreadPdf.open(pdf, { Paper }, LeftDraws(), threads, unlocked) })

    /** One page with a picture and no words. */
    private fun scan(v: UnlockedVaultV2): ItemV2 {
        val pdf = "%PDF-1.4\n1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj\n" +
            "3 0 obj << /Type /Page /Parent 2 0 R /Contents 4 0 R >> endobj\n4 0 obj << /Length 11 >>\nstream\nq /Im1 Do Q\nendstream endobj\ntrailer << /Root 1 0 R >>\n"
        return v.addItem(NewItemV2(ItemV2.MEDIA_FILE, "application/pdf", createdAt = 1, addedAt = 1, originalName = "a.pdf"), AppVaults.source(pdf.encodeToByteArray()), null)
    }

    @Test
    fun aPdfWhosePageNeverEndsIsSavedAsReadSoNoStartTriesItAgain() {
        AppVaults.create(MemoryFileSystem()).use { v ->
            val look = model().look(v.smartFile(scan(v))!!) { true }
            assertEquals(0, assertIs<SmartLook.Found>(look).data.size)
            assertEquals(2, threads.started, "opened, and its one page")
            assertTrue(threads.time in OwnThreadPdf.LIMIT_MS..OwnThreadPdf.LIMIT_MS + OwnThreadPdf.MAX_NAP_MS)
        }
    }

    @Test
    fun aLockWhileAPageIsDrawnEndsTheReadingAndSavesNothing() {
        AppVaults.create(MemoryFileSystem()).use { v ->
            val look = model(unlocked = { threads.time < 100 }).look(v.smartFile(scan(v))!!) { threads.time < 100 }
            assertTrue(threads.time < 200, "${threads.time}")
            assertTrue(look == SmartLook.Stopped || look == SmartLook.Unreadable, "tried again: $look")
        }
    }
}
