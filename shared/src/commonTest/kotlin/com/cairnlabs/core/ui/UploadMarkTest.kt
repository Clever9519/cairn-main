package com.cairnlabs.core.ui

import androidx.compose.ui.unit.dp
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.WaitsForUpload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Cloud storage step 1c: the "not backed up yet" mark on a tile, and what a screen reader says of it. */
class UploadMarkTest {

    /** Left, top, right, bottom, in dp. */
    private class Mark(val l: Float, val t: Float, val r: Float, val b: Float) {
        fun meets(o: Mark) = l < o.r && o.l < r && t < o.b && o.t < b
    }

    /** At every column count of both looks, and at large text, it is clear of the other corners and never under the length. */
    @Test
    fun itMeetsNoOtherMarkAtAnyWidth() {
        val sizes = LinkedHashSet<Float>()
        for (width in 300..1400) {
            sizes += equalCells(width - 6, 2, photoColumns(width - 6, 2, 600, 88)).first().toFloat()
            val old = ((width - 6 + 3) / (108 + 3)).coerceAtLeast(1)
            sizes += equalCells(width - 6, 3, old).first().toFloat()
        }
        assertTrue(sizes.min() >= 88f)
        var shown = 0
        for (size in sizes) for (label in listOf(0f, 20f, 25f, 30f, 36f, 40f)) {
            if (!uploadMarkFits(size.dp, size.dp, label.dp)) continue
            shown++
            val bottom = size - 6 - if (label > 0) label + 4 else 0f
            val mark = Mark(size - 28, bottom - 22, size - 6, bottom)
            val topRight = Mark(size - 31, 6f, size - 6, 31f)
            val topLeft = Mark(6f, 6f, 31f, 31f)
            val timer = Mark(6f, size - 28, 28f, size - 6)
            for (other in listOf(topRight, topLeft, timer)) assertFalse(mark.meets(other), "$size, label $label")
        }
        assertTrue(shown > 0)
        assertTrue(sizes.all { uploadMarkFits(it.dp, it.dp, 0.dp) && uploadMarkFits(it.dp, it.dp, 20.dp) }, "there is room on every photo and, at normal text, every video")
        assertFalse(uploadMarkFits(88.dp, 88.dp, 36.dp), "very large text on the smallest tile: the length stays, the mark goes")
        assertFalse(uploadMarkFits(56.dp, 200.dp, 0.dp))
    }

    @Test
    fun itsPictureIsAnArrowInTwelveDots() {
        assertEquals("WaitsForUpload", VaultIcons.WaitsForUpload.name)
        assertEquals(960f, VaultIcons.WaitsForUpload.viewportWidth)
    }

    @Test
    fun aScreenReaderHearsItLast() {
        VaultCrypto.initialize()
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            fun item(type: Long, star: Boolean, timer: Long) = v.addItem(
                NewItemV2(type, "image/jpeg", 1, 1, width = 4, height = 3), TestVaultsV2.source(TestVaultsV2.content(50)), null,
            ).copy(favourite = star, deleteAfter = timer)
            val photo = item(ItemV2.MEDIA_PHOTO, star = false, timer = 0)
            assertEquals("Photo", tileDescription(photo, false))
            assertEquals("Photo, not backed up yet", tileDescription(photo, true))
            val video = item(ItemV2.MEDIA_VIDEO, star = true, timer = 99_000)
            assertEquals("Video, favourite, auto-delete timer set", tileDescription(video, false))
            assertEquals("Video, favourite, auto-delete timer set, not backed up yet", tileDescription(video, true))
        }
    }
}
