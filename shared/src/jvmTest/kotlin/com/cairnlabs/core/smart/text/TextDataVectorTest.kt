package com.cairnlabs.core.smart.text

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * §27.2.1's test vector: the `data` a text shard holds for one picture with two lines, byte for byte
 * (`testvectors/smart-text/text-data.bin`). Run with `VAULT_REGENERATE_VECTORS=1` to write it.
 */
class TextDataVectorTest {
    private val file = File(File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")), "smart-text/text-data.bin")

    private fun lines() = listOf(
        ReadLine("BOARDING PASS".encodeToByteArray(), intArrayOf(1000, 2000, 30000, 2000, 30000, 5000, 1000, 5000), 97),
        ReadLine("Gate 14".encodeToByteArray(), intArrayOf(1000, 6000, 12000, 6000, 12000, 8000, 1000, 8000), 88),
    )

    @Test
    fun encodingMatchesTheVector() {
        val made = TextData.encode(lines())
        if (System.getenv("VAULT_REGENERATE_VECTORS") == "1") file.writeBytes(made)
        assertContentEquals(file.readBytes(), made)
    }

    @Test
    fun theVectorReadsBack() {
        val back = TextData.decode(file.readBytes())
        assertEquals(listOf("BOARDING PASS", "Gate 14"), back.map { it.text.decodeToString() })
        assertEquals(listOf(97, 88), back.map { it.confidence })
        assertContentEquals(intArrayOf(1000, 6000, 12000, 6000, 12000, 8000, 1000, 8000), back[1].corners)
    }
}
