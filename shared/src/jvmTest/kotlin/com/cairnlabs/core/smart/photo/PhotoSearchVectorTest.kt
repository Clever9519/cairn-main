package com.cairnlabs.core.smart.photo

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.ManifestV2Codec
import com.cairnlabs.core.format.v2.SmartCategory
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.format.v2.SmartState
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * §27.2.3 and §27.8's test vectors (`testvectors/smart-photo/`): one photo's vector as a shard keeps it, and the plain
 * Manifest a backup of an area with photo search on and its own categories carries. Run with `VAULT_REGENERATE_VECTORS=1`
 * to write them.
 */
class PhotoSearchVectorTest {
    private val dir = File(File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")), "smart-photo")

    /** A unit vector with a known shape: component i is (i mod 7) − 3, scaled to length 1. */
    private fun vector(): FloatArray {
        val v = FloatArray(ClipModels.DIM) { ((it % 7) - 3).toFloat() }
        val n = sqrt(v.sumOf { (it * it).toDouble() }).toFloat()
        return FloatArray(v.size) { v[it] / n }
    }

    private fun id(b: Int) = ObjectId.of(ByteArray(16) { (b * 16 + it).toByte() })

    private fun manifest() = ManifestV2(
        generation = 6,
        items = listOf(ItemV2(id(1), id(2), ItemV2.MEDIA_PHOTO, "image/jpeg", 2_400_000, 1_766_000_000_000, 1_766_000_100_000, 4000, 3000)),
        smart = SmartState(
            shards = listOf(SmartShard(id(3), id(4), SmartShard.KIND_IMAGE_VECTORS, PHOTO_MODEL_ID, 0, 1)),
            photoSearchOn = true,
            categories = listOf(SmartCategory("People", "person\npeople\nselfie"), SmartCategory("Boats", "boat\nship")),
            categoriesChosen = true,
        ),
    )

    @Test
    fun vectorDataMatchesTheVector() {
        val file = File(dir, "photo-vector.bin")
        val made = PhotoVector.encode(vector())
        if (System.getenv("VAULT_REGENERATE_VECTORS") == "1") file.writeBytes(made)
        assertContentEquals(file.readBytes(), made)
        val back = PhotoVector.decode(file.readBytes())!!
        val v = vector()
        for (i in v.indices) assertTrue(abs(back[i] - v[i]) < 0.01f, "component $i")
    }

    @Test
    fun manifestMatchesTheVector() {
        val file = File(dir, "manifest-photo-search-on.bin")
        val made = ManifestV2Codec.encode(manifest())
        if (System.getenv("VAULT_REGENERATE_VECTORS") == "1") file.writeBytes(made)
        assertContentEquals(file.readBytes(), made)
        val back = ManifestV2Codec.decode(file.readBytes()).smart!!
        assertTrue(back.photoSearchOn && back.categoriesChosen)
        assertEquals(listOf("People", "Boats"), back.categories.map { it.name })
        assertEquals(listOf("boat", "ship"), back.categories[1].phrasings)
    }
}
