package com.cairnlabs.core.smart

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.FaceAnchor
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.ManifestV2Codec
import com.cairnlabs.core.format.v2.SmartCategory
import com.cairnlabs.core.format.v2.SmartPerson
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.format.v2.SmartState
import com.cairnlabs.core.smart.face.FACE_MODEL_ID
import com.cairnlabs.core.smart.photo.PHOTO_MODEL_ID
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * §27.8 fields 3 and 4 and §27.9 fields 4 and 5's test vector (`testvectors/smart-corrections/`): the plain Manifest of an
 * area with photo search and faces on, a corrected category and a corrected person. Run with `VAULT_REGENERATE_VECTORS=1`
 * to write it.
 */
class SmartCorrectionsVectorTest {
    private val dir = File(File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")), "smart-corrections")

    private fun id(b: Int) = ObjectId.of(ByteArray(16) { (b * 16 + it).toByte() })

    private fun photo(n: Int) = ItemV2(id(n), id(n + 1), ItemV2.MEDIA_PHOTO, "image/jpeg", 2_400_000, 1_766_000_000_000, 1_766_000_100_000, width = 4000, height = 3000)

    private fun manifest() = ManifestV2(
        generation = 8,
        items = listOf(photo(1), photo(3), photo(5)),
        smart = SmartState(
            shards = listOf(
                SmartShard(id(7), id(8), SmartShard.KIND_IMAGE_VECTORS, PHOTO_MODEL_ID, 0, 3),
                SmartShard(id(9), id(10), SmartShard.KIND_FACES, FACE_MODEL_ID, 0, 3),
            ),
            photoSearchOn = true,
            categories = listOf(SmartCategory("Pets", "dog\ncat", added = listOf(id(5), id(1)), removed = listOf(id(3))), SmartCategory("Boats", "boat")),
            categoriesChosen = true,
            facesOn = true,
            people = listOf(
                SmartPerson("Grace", listOf(FaceAnchor(id(1), 0)), notFaces = listOf(FaceAnchor(id(3), 1)), also = listOf(id(5))),
                SmartPerson("Ada", emptyList(), also = listOf(id(3))),
            ),
        ),
    )

    @Test
    fun manifestMatchesTheVector() {
        val file = File(dir, "manifest-corrected.bin")
        val made = ManifestV2Codec.encode(manifest())
        if (System.getenv("VAULT_REGENERATE_VECTORS") == "1") file.apply { parentFile.mkdirs() }.writeBytes(made)
        assertContentEquals(file.readBytes(), made)
        assertEquals(9, file.readBytes()[1].toInt(), "schema_version 9")
        assertEquals(manifest().smart, ManifestV2Codec.decode(file.readBytes()).smart)
    }
}
