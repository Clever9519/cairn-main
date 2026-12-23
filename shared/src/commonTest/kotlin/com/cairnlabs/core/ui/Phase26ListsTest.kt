package com.cairnlabs.core.ui

import com.cairnlabs.core.files.StarterFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** P26.6: Photos, Files and the lists (H4, M6, M7). */
class Phase26ListsTest {

    @Test
    fun anExampleChipIsScannedUnderTheNameOfOnePaper() {
        assertEquals("Prescription", scanNameFor("Prescriptions"))
        assertEquals("Lab report", scanNameFor("Lab reports"))
        assertEquals("Bank statement", scanNameFor("Bank statements"))
        assertEquals("Aadhaar", scanNameFor("Aadhaar"))
        assertEquals("ITR", scanNameFor("ITR"))
        assertEquals("PAN card", scanNameFor("PAN card"))
        assertEquals("Insurance policy", scanNameFor("Insurance policy"))
        for (starter in StarterFolder.entries) for (example in starter.examples) {
            assertNotEquals("", scanNameFor(example), example)
        }
    }

    @Test
    fun eachStarterFolderHasItsOwnToneAndIcon() {
        assertEquals(Tone.WARN, starterTone(StarterFolder.IDS), "the yellow ID card")
        assertEquals(Tone.ERROR, starterTone(StarterFolder.HEALTH), "the pink heart")
        assertEquals(StarterFolder.entries.size, StarterFolder.entries.map(::starterIcon).distinct().size)
    }

    @Test
    fun withNoAlbumsTheWayToMakeOneIsAChip() {
        assertEquals("Albums", ALBUMS_CHIP)
    }
}
