package com.cairnlabs.core.smart.colour

import com.cairnlabs.core.scan.ScanArgb
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals

/**
 * §27.2.2's test vector: the `data` a colour shard holds for a 128 × 64 picture whose left half is blue (30, 80, 220) and
 * right half white (250, 250, 250), byte for byte (`testvectors/smart-text/colour-data.bin`). Run with
 * `VAULT_REGENERATE_VECTORS=1` to write it.
 */
class ColourDataVectorTest {
    private val file = File(File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")), "smart-text/colour-data.bin")

    @Test
    fun measuringMatchesTheVector() {
        val blue = (0xFF shl 24) or (30 shl 16) or (80 shl 8) or 220
        val white = (0xFF shl 24) or (250 shl 16) or (250 shl 8) or 250
        val made = Colours.measure(ScanArgb(IntArray(128 * 64) { i -> if (i % 128 < 64) blue else white }, 128, 64))
        if (System.getenv("VAULT_REGENERATE_VECTORS") == "1") file.writeBytes(made)
        assertContentEquals(file.readBytes(), made)
    }
}
