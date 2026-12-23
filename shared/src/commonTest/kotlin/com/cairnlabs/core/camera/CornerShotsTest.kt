package com.cairnlabs.core.camera

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** P22.12: the camera's corner after the viewer, the phone's camera and a delete. */
class CornerShotsTest {

    private fun item(n: Int, favourite: Boolean = false) = ItemV2(
        id = ObjectId.of(ByteArray(16) { n.toByte() }),
        thumbId = ObjectId.of(ByteArray(16) { 0x7f }),
        mediaType = ItemV2.MEDIA_PHOTO,
        mimeType = "image/jpeg",
        plaintextSize = 1000,
        createdAt = 0,
        addedAt = 1,
        width = 640,
        height = 360,
        durationMs = 0,
        albumIds = emptyList(),
        modifiedOnImport = false,
    ).let { if (favourite) it.copy(favourite = true) else it }

    @Test
    fun emptyUntilSomethingIsTaken() {
        assertNull(CornerShots().newest(listOf(item(1))), "a photo from before is not this camera's")
    }

    @Test
    fun theNewestThatIsStillInTheVault() {
        val shots = CornerShots()
        shots.add(item(1))
        shots.add(item(2))
        assertEquals(item(2).id, shots.newest(listOf(item(2), item(1), item(9)))?.id)
        assertEquals(item(1).id, shots.newest(listOf(item(1), item(9)))?.id, "the newest was deleted")
        assertNull(shots.newest(listOf(item(9))), "both were")
    }

    @Test
    fun itIsTheItemAsItIsNow() {
        val shots = CornerShots()
        shots.add(item(1))
        assertEquals(true, shots.newest(listOf(item(1, favourite = true)))?.favourite)
    }
}
