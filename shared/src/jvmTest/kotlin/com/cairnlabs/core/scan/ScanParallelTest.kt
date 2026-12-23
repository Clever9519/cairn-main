package com.cairnlabs.core.scan

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** P34: pages made on all cores match, pixel for pixel, pages made on one (Sealed Scan's ParallelPipelineTest). */
class ScanParallelTest {
    private fun same(what: String, make: () -> ScanArgb) {
        val one = try {
            ScanParallel.serial = true
            make()
        } finally {
            ScanParallel.serial = false
        }
        val all = make()
        assertEquals(one.width to one.height, all.width to all.height, what)
        assertContentEquals(one.px, all.px, what)
    }

    @Test
    fun everyLookAtStandardAndHigh() {
        // Smaller than Sealed's fixtures, still well over the size at which the work is shared out.
        for (make in listOf({ ScanPageFixtures.letter(1500, 2000) }, { ScanPageFixtures.picture(1500, 2000) }, { ScanPageFixtures.pinkForm(2000, 1500) })) {
            val p = make()
            for (look in CleanUp.entries) {
                same("${p.name} $look High") { ScanRender.render(p.img, p.quad, look, ScanMath.HIGH_SIDE) }
                same("${p.name} $look Standard") { ScanRender.render(p.img, p.quad, look, ScanMath.MAX_SIDE) }
            }
            same("${p.name} kept") { ScanRender.render(p.img, ScanQuad.UNIT, CleanUp.CLEAN, longSide = 2000, clean = false) }
            same("${p.name} rotate") { ScanRender.rotate(p.img) }
        }
    }
}
