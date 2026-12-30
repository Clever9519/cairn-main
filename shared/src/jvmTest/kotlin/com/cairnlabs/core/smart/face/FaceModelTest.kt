package com.cairnlabs.core.smart.face

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.scan.ScanArgb
import com.cairnlabs.core.smart.ModelNotLoaded
import com.cairnlabs.core.smart.SmartFile
import com.cairnlabs.core.smart.SmartLook
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Face grouping's model apart from its networks: how a look ends, resting, and a face cut from a preview (2026-12-25). */
class FaceModelTest {
    private class NoFaces(private val bad: () -> Boolean) : FaceModels {
        var closed = false
        override fun detect(input: FloatArray): YuNetOutputs {
            if (bad()) throw ModelNotLoaded()
            fun zeros(n: Int) = YuNet.STRIDES.map { s -> FloatArray((YuNet.SIDE / s) * (YuNet.SIDE / s) * n) }
            return YuNetOutputs(zeros(1), zeros(1), zeros(4), zeros(10))
        }
        override fun embed(face: FloatArray): FloatArray = error("no face to look at")
        override fun close() { closed = true }
    }

    private val photo = SmartFile(ItemV2.MEDIA_PHOTO, "image/jpeg", 5) { error("not opened here") }
    private fun picture() = ScanArgb(IntArray(64 * 48) { -1 }, 64, 48)

    @Test
    fun aFailedLoadIsNoModelOnceARestIsNotAndTheLockForgetsIt() {
        val made = ArrayList<NoFaces>()
        var bad = false
        val model = FaceModel({ NoFaces { bad }.also { made += it } }, { _, _ -> picture() })
        assertEquals(0, FaceData.decode(assertIs<SmartLook.Found>(model.look(photo) { true }).data).size)
        model.rest()
        assertTrue(made.single().closed, "nothing left to read: gone from memory")
        assertIs<SmartLook.Found>(model.look(photo) { true })
        assertEquals(2, made.size)
        bad = true
        assertEquals(SmartLook.NoModel, model.look(photo) { true })
        bad = false
        assertEquals(SmartLook.NoModel, model.look(photo) { true }, "not again in this unlock")
        model.rest()
        assertEquals(SmartLook.NoModel, model.look(photo) { true }, "a rest is not the lock")
        model.close()
        assertIs<SmartLook.Found>(model.look(photo) { true })
        assertEquals(SmartLook.Unreadable, FaceModel({ NoFaces { false } }, { _, _ -> null }).look(photo) { true })
        assertEquals(SmartLook.NoModel, FaceModel({ null }, { _, _ -> picture() }).look(photo) { true })
    }

    private fun face(x: Double, y: Double, w: Double, h: Double): FaceRef {
        fun q(v: Double) = (v * FaceData.BOX_MAX).toInt()
        return FaceRef(ObjectId.of(ByteArray(16)), 0, q(x), q(y), q(w), q(h), 95, FloatArray(FaceData.DIM))
    }

    /** A preview is the square from the photo's middle, so the box's fractions of the whole photo do not fit it. */
    @Test
    fun aFaceIsFoundInThePreviewsMiddleSquare() {
        // A 4000 × 3000 photo: the preview shows x 500 to 3500, at 384 / 3000 of the size. A face 300 wide at (2000, 600).
        val sq = FaceCrop.squareInPreview(face(0.5, 0.2, 0.075, 0.1), 4000, 3000, 384)!!
        val whole = FaceCrop.square(face(0.5, 0.2, 0.075, 0.1), 4000, 3000)
        val scale = 384f / 3000f
        assertEquals((whole[0] - 500f) * scale, sq[0], 0.1f)
        assertEquals(whole[1] * scale, sq[1], 0.1f)
        assertEquals(whole[2] * scale, sq[2], 0.1f)
        // Upright, the cut is at the top and bottom.
        val tall = FaceCrop.squareInPreview(face(0.2, 0.5, 0.1, 0.075), 3000, 4000, 384)!!
        assertEquals((FaceCrop.square(face(0.2, 0.5, 0.1, 0.075), 3000, 4000)[1] - 500f) * scale, tall[1], 0.1f)
        // A square photo is its preview, smaller.
        assertEquals(384f, FaceCrop.squareInPreview(face(0.0, 0.0, 1.0, 1.0), 1000, 1000, 384)!!.let { (it[0] + it[2] / 2) * 2 }, 1f)
    }

    /** The black strip of the phone check 2026-12-28: a square around a face at an edge must not hang over it. */
    @Test
    fun aFaceAtAnEdgeIsCutFromInsideThePicture() {
        // 800 × 1600, a face 400 × 500 at the left edge: a square of 750, not the 775 of it from -175 to the left.
        val left = FaceCrop.square(face(0.0, 0.1, 0.5, 0.3125), 800, 1600)
        assertEquals(0f, left[0])
        assertEquals(750f, left[2], 0.5f)
        val corner = FaceCrop.square(face(0.9, 0.95, 0.1, 0.05), 1000, 1000)
        assertEquals(1000f - corner[2], corner[0], 0.01f)
        assertEquals(1000f - corner[2], corner[1], 0.01f)
        // In a preview the edge is the middle square's: a face just inside it keeps the box inside too.
        val preview = FaceCrop.squareInPreview(face(0.13, 0.2, 0.075, 0.1), 4000, 3000, 384)!!
        assertEquals(0f, preview[0])
    }

    @Test
    fun aFaceThePreviewDoesNotShowHasNoPicture() {
        assertNull(FaceCrop.squareInPreview(face(0.02, 0.2, 0.075, 0.1), 4000, 3000, 384), "left of the preview")
        assertNull(FaceCrop.squareInPreview(face(0.1, 0.2, 0.075, 0.1), 4000, 3000, 384), "cut by its edge")
        assertNull(FaceCrop.squareInPreview(face(0.5, 0.2, 0.075, 0.1), 0, 0, 384), "the photo's size is not known")
        assertNull(FaceCrop.squareInPreview(face(0.5, 0.2, 0.075, 0.1), 4000, 3000, 0))
    }

    @Test
    fun aWholePhotoIsItsMiddleSquare() {
        val whole = FaceRef.whole(ObjectId.of(ByteArray(16)))
        assertEquals(listOf(500f, 0f, 3000f), FaceCrop.square(whole, 4000, 3000).toList())
        // The preview is that square already, also when the photo's size is not known.
        assertEquals(listOf(0f, 0f, 384f), FaceCrop.squareInPreview(whole, 4000, 3000, 384)!!.toList())
        assertEquals(listOf(0f, 0f, 384f), FaceCrop.squareInPreview(whole, 0, 0, 384)!!.toList())
        assertNull(FaceCrop.squareInPreview(whole, 4000, 3000, 0))
    }
}
