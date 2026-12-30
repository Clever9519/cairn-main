package com.cairnlabs.core.smart.text

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.ManifestV2Codec
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.format.v2.SmartState
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * §27.1 `text_on` and §27.7's index: the plain Manifest a backup of an area with text reading on carries (on a phone and in
 * a backup it is sealed as §8 says), byte for byte (`testvectors/smart-text/manifest-text-on.bin`). Run with
 * `VAULT_REGENERATE_VECTORS=1` to write it.
 */
class SmartSwitchVectorTest {
    private val file = File(File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")), "smart-text/manifest-text-on.bin")

    /** The id of the reader the vector was made with: the vector stays as it is when the app's reader changes. */
    private val MODEL_ID = "ppocrv6s-det-d1de8192-rec-63265309-r1"

    private fun id(b: Int) = ObjectId.of(ByteArray(16) { (b * 16 + it).toByte() })

    private fun manifest() = ManifestV2(
        generation = 5,
        items = listOf(ItemV2(id(1), id(2), ItemV2.MEDIA_PHOTO, "image/jpeg", 2_400_000, 1_766_000_000_000, 1_766_000_100_000, 4000, 3000)),
        smart = SmartState(shards = listOf(SmartShard(id(3), id(4), SmartShard.KIND_TEXT, MODEL_ID, 0, 1)), textOn = true),
    )

    @Test
    fun encodingMatchesTheVector() {
        val made = ManifestV2Codec.encode(manifest())
        if (System.getenv("VAULT_REGENERATE_VECTORS") == "1") file.writeBytes(made)
        assertContentEquals(file.readBytes(), made)
    }

    @Test
    fun theVectorReadsBack() {
        val back = ManifestV2Codec.decode(file.readBytes())
        assertEquals(9, file.readBytes()[1].toInt(), "schema_version 9")
        assertTrue(back.smart!!.textOn)
        assertEquals(listOf(SmartShard.KIND_TEXT), back.smart!!.shards.map { it.kind })
        assertEquals(MODEL_ID, back.smart!!.shards.single().modelId)
    }
}
