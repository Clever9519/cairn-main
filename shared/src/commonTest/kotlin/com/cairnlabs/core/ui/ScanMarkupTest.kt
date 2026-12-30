package com.cairnlabs.core.ui

import com.cairnlabs.core.camera.FlashMode
import com.cairnlabs.core.scan.CardStep
import com.cairnlabs.core.scan.MarkBox
import com.cairnlabs.core.scan.PageMark
import com.cairnlabs.core.scan.Signature
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P34.5: the pure parts of the markup page and the doc scan camera's buttons. */
class ScanMarkupTest {

    private val sign = PageMark.Sign(Signature(listOf(floatArrayOf(0f, 0f, 1f, 1f)), 2f), MarkBox(0.1f, 0.1f, 0.5f, 0.3f))

    @Test
    fun theHintFollowsWhatIsPicked() {
        assertEquals(MARKUP_BLACKOUT_HINT, markupHint(null, justSigned = false, blackOutPicked = true))
        assertEquals(MARKUP_SELECTED_HINT, markupHint(PageMark.Hide(MarkBox(0f, 0f, 0.2f, 0.2f)), justSigned = false, blackOutPicked = true))
        assertEquals(MARKUP_SIGNED_HINT, markupHint(sign, justSigned = true, blackOutPicked = false))
        assertEquals(MARKUP_SELECTED_HINT, markupHint(sign, justSigned = false, blackOutPicked = false))
        assertNull(markupHint(null, justSigned = false, blackOutPicked = false))
    }

    @Test
    fun aNewSignatureIsInTheMiddleAndKeepsItsShape() {
        val box = signatureBox(aspect = 2f, pageWidth = 1000, pageHeight = 1000)
        assertEquals(0.5f, (box.l + box.r) / 2f, 1e-4f)
        assertEquals(0.5f, (box.t + box.b) / 2f, 1e-4f)
        assertEquals(2f, box.width * 1000f / (box.height * 1000f), 1e-3f)
        // A tall, narrow scrawl is no taller than half the page.
        val tall = signatureBox(aspect = 0.2f, pageWidth = 1000, pageHeight = 1000)
        assertTrue(tall.height <= SIGN_MOST_HEIGHT + 1e-4f)
        assertEquals(0.2f, tall.width / tall.height, 1e-3f)
    }

    @Test
    fun aBlackBoxResizesFromACornerAndNeverVanishes() {
        val box = MarkBox(0.2f, 0.2f, 0.6f, 0.5f)
        // The bottom right corner pulled out: the top left stays.
        assertEquals(MarkBox(0.2f, 0.2f, 0.8f, 0.7f), resizedBox(box, 2, 0.8f, 0.7f, null, 100, 100))
        // The top left pulled past the other corner flips the box.
        assertEquals(MarkBox(0.6f, 0.5f, 0.9f, 0.8f), resizedBox(box, 0, 0.9f, 0.8f, null, 100, 100))
        // Off the page is the page's edge.
        assertEquals(1f, resizedBox(box, 2, 3f, 3f, null, 100, 100).r)
        // Too small: it stays as it was.
        assertEquals(box, resizedBox(box, 2, 0.201f, 0.201f, null, 100, 100))
    }

    @Test
    fun aSignatureKeepsItsShapeWhenResized() {
        val box = signatureBox(2f, 800, 1000)
        val bigger = resizedBox(box, 2, box.r + 0.2f, box.b + 0.01f, 2f, 800, 1000)
        assertEquals(2f, bigger.width * 800f / (bigger.height * 1000f), 1e-3f)
        assertEquals(box.l, bigger.l, 1e-4f)
        assertEquals(box.t, bigger.t, 1e-4f)
    }

    @Test
    fun theFlashButtonSaysWhatItIsAndWhatItDid() {
        assertEquals("Flash auto", scanFlashWords(FlashMode.AUTO, torch = false))
        assertEquals("Flash on", scanFlashWords(FlashMode.ON, torch = false))
        assertEquals("Torch on", scanFlashWords(FlashMode.OFF, torch = true))
        assertEquals("Flash off", scanFlashWords(FlashMode.OFF, torch = false))
        assertEquals("Flash auto · fires when it's dark", scanFlashToast(FlashMode.AUTO, torch = false))
        assertEquals("Torch on while you frame", scanFlashToast(FlashMode.OFF, torch = true))
        assertEquals("Flash off", scanFlashToast(FlashMode.OFF, torch = false))
    }

    @Test
    fun theCardButtonAndAutoToastsUseTheSpecsWords() {
        assertEquals("ID card, off", cardWords(null))
        assertEquals("ID card, the front", cardWords(CardStep.FRONT))
        assertEquals("ID card, the back", cardWords(CardStep.BACK))
        assertEquals("Auto scan on · hold the page still", autoToast(true))
        assertEquals("Auto scan off · tap the shutter", autoToast(false))
    }
}
