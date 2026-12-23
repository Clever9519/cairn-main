package com.cairnlabs.core.settings

import com.cairnlabs.core.camera.CameraChoices
import com.cairnlabs.core.camera.FlashMode
import com.cairnlabs.core.camera.FocusTimeout
import com.cairnlabs.core.camera.GridKind
import com.cairnlabs.core.camera.PhotoOptions
import com.cairnlabs.core.camera.PhotoRatio
import com.cairnlabs.core.camera.SelfTimer
import com.cairnlabs.core.camera.ShutterMode
import com.cairnlabs.core.camera.VideoOptions
import com.cairnlabs.core.camera.VideoQuality
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** P8.10: `<filesDir>/camera`, the camera's settings (spec §1). */
class CameraSettingsStoreTest {

    @Test
    fun absentReadsAsTheDefaults() {
        val c = CameraSettingsStore(MemoryFileSystem()).read()
        assertEquals(CameraChoices(), c)
        assertEquals(true, c.photo.highestBack)
        assertEquals(false, c.photo.highestFront, "P8.9: the front camera's full-speed size")
        assertEquals(true, c.photo.mirrorFront, "GrapheneOS Camera's default")
        assertEquals(95, c.photo.jpegQuality)
        assertEquals(ShutterMode.FAST, c.photo.shutter, "P8.5")
        assertEquals(VideoQuality.FHD, c.video.quality)
        assertEquals(FocusTimeout.FIVE, c.focusTimeout)
    }

    @Test
    fun everyValueOfEveryFieldRoundTrips() {
        val fs = MemoryFileSystem()
        val store = CameraSettingsStore(fs)
        val samples = buildList {
            add(CameraChoices())
            GridKind.entries.forEach { add(CameraChoices(grid = it)) }
            SelfTimer.entries.forEach { add(CameraChoices(timer = it)) }
            PhotoRatio.entries.forEach { add(CameraChoices(ratio = it)) }
            FlashMode.entries.forEach { add(CameraChoices(flash = it)) }
            FocusTimeout.entries.forEach { add(CameraChoices(focusTimeout = it)) }
            ShutterMode.entries.forEach { add(CameraChoices(photo = PhotoOptions(shutter = it))) }
            VideoQuality.entries.forEach { add(CameraChoices(video = VideoOptions(quality = it))) }
            listOf(50, 77, 100).forEach { add(CameraChoices(photo = PhotoOptions(jpegQuality = it))) }
            // Every flag off, then every flag on.
            add(
                CameraChoices(
                    video = VideoOptions(fps60 = false, stabilised = false, mirrorFront = false),
                    sound = false,
                    photo = PhotoOptions(highestBack = false, highestFront = false, mirrorFront = false),
                    selfLight = false,
                    cameraSounds = false,
                    level = false,
                    autoScan = false,
                ),
            )
            add(
                CameraChoices(
                    video = VideoOptions(fps60 = true, stabilised = true, mirrorFront = true),
                    sound = true,
                    photo = PhotoOptions(highestBack = true, highestFront = true, mirrorFront = true),
                    selfLight = true,
                    cameraSounds = true,
                    level = true,
                ),
            )
        }
        for (c in samples) {
            store.write(c)
            assertEquals(c, store.read())
            assertEquals(CameraSettingsStore.SIZE, fs.readBytes(CameraSettingsStore.PATH).size)
        }
        assertEquals(listOf(CameraSettingsStore.PATH), fs.allFiles(), "outside vault/, and the temp file is gone")
    }

    @Test
    fun anyDamageReadsAsTheDefaults() {
        val good = CameraSettingsStore.encode(CameraChoices(grid = GridKind.GOLDEN, selfLight = true, video = VideoOptions(quality = VideoQuality.UHD)))
        for (i in good.indices) for (bit in 0 until 8) {
            val bad = good.copyOf().also { it[i] = (it[i].toInt() xor (1 shl bit)).toByte() }
            val fs = MemoryFileSystem()
            fs.writeDurably(CameraSettingsStore.PATH, bad)
            assertEquals(CameraChoices(), CameraSettingsStore(fs).read(), "byte $i bit $bit")
        }
        val fs = MemoryFileSystem()
        fs.writeDurably(CameraSettingsStore.PATH, good.copyOf(19))
        assertEquals(CameraChoices(), CameraSettingsStore(fs).read(), "wrong size")
    }

    @Test
    fun aValueOutOfRangeWithAGoodChecksumIsStillRefused() {
        fun withByte(at: Int, value: Int): ByteArray {
            val b = CameraSettingsStore.encode(CameraChoices())
            b[at] = value.toByte()
            val crc = com.cairnlabs.core.io.Crc32.of(b, 0, 16)
            for (i in 0 until 4) b[16 + i] = (crc ushr (8 * i)).toByte()
            return b
        }
        for ((at, value) in listOf(6 to 3, 7 to 49, 7 to 101, 8 to 2, 9 to 4, 10 to 4, 11 to 3, 12 to 1, 13 to 4, 5 to 8, 5 to 128, 14 to 1)) {
            assertEquals(null, CameraSettingsStore.decode(withByte(at, value)), "byte $at = $value")
        }
    }

    /** P34.3 (Owner's Q6, rule 8 approved 2026-12-17): flags bit 10 is "Auto scan off"; clear (and every old file) is on. */
    @Test
    fun autoScanIsOnUnlessBitTenSaysOff() {
        assertEquals(true, CameraChoices().autoScan, "on at first")
        val on = CameraSettingsStore.encode(CameraChoices())
        val off = CameraSettingsStore.encode(CameraChoices(autoScan = false))
        assertEquals(0, on[5].toInt() and 4, "bit 10 clear while on")
        assertEquals(4, off[5].toInt() and 4, "bit 10 set when turned off")
        for (i in 0 until 16) if (i != 5) assertEquals(on[i], off[i], "only byte 5 differs (byte $i)")
        assertEquals(false, CameraSettingsStore.decode(off)?.autoScan)
        assertEquals(true, CameraSettingsStore.decode(on)?.autoScan)
    }

    @Test
    fun deleteRemovesIt() {
        val fs = MemoryFileSystem()
        CameraSettingsStore(fs).write(CameraChoices(level = true))
        CameraSettingsStore(fs).delete()
        assertEquals(emptyList(), fs.allFiles())
    }

    @Test
    fun jpegQualityOutsideItsRangeCannotBeMade() {
        assertFailsWith<IllegalArgumentException> { PhotoOptions(jpegQuality = 49) }
        assertFailsWith<IllegalArgumentException> { PhotoOptions(jpegQuality = 101) }
    }
}
