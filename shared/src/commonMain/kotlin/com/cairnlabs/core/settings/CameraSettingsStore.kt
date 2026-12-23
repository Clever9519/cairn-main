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
import com.cairnlabs.core.io.Crc32
import com.cairnlabs.core.io.VaultFileSystem

/**
 * `<filesDir>/camera` (P8.10; spec §1, §13): the camera's settings, twenty
 * bytes beside `settings`, outside `vault/`, so no backup carries them. Plain,
 * like `settings`: they say how the owner likes the camera, nothing about
 * what is in the vault.
 *
 * ```
 * 0   3  magic "VCS"
 * 3   1  version 1
 * 4   2  flags, little-endian: bit 0 highest size on the back camera, 1 on the
 *          front, 2 mirror front photos, 3 mirror front videos, 4 self
 *          illumination, 5 camera sounds, 6 level hint, 7 60 fps,
 *          8 stabilisation, 9 record sound, 10 Auto scan off (P34.3: Doc scan's
 *          Auto scan, on unless this bit is set; rule 8, Owner 2026-12-17)
 * 6   1  shutter: 0 fast, 1 zero shutter lag, 2 focused
 * 7   1  JPEG quality, 50–100
 * 8   1  shape: 0 4:3, 1 16:9
 * 9   1  grid: 0 off, 1 thirds, 2 quarters, 3 golden ratio
 * 10  1  self-timer seconds: 0, 3, 5, 8 or 10
 * 11  1  flash: 0 off, 1 auto, 2 on
 * 12  1  focus timeout seconds: 0 (until the next tap), 3, 5, 8 or 10
 * 13  1  video quality: 0 SD, 1 HD, 2 FHD, 3 UHD (4K)
 * 14  2  reserved, 0
 * 16  4  CRC32 of bytes 0–15, little-endian
 * ```
 *
 * A missing or damaged file reads as the defaults.
 */
class CameraSettingsStore(private val fs: VaultFileSystem) {

    fun read(): CameraChoices {
        val bytes = runCatching { if (fs.exists(PATH)) fs.readBytes(PATH) else null }.getOrNull() ?: return CameraChoices()
        return decode(bytes) ?: CameraChoices()
    }

    /** Atomic, as every other file: temp file, fsync, rename, fsync of `filesDir`. */
    fun write(choices: CameraChoices) {
        fs.writeDurably(TMP, encode(choices))
        fs.rename(TMP, PATH)
        fs.syncDirectory(ROOT)
    }

    /** With the vault: deleting it, or the auto-wipe, takes the camera back to its defaults. */
    fun delete() {
        fs.delete(TMP)
        fs.delete(PATH)
        fs.syncDirectory(ROOT)
    }

    companion object {
        /**
         * The camera's settings in a v2 vault (spec v2 §17, P14.7): the same
         * twenty bytes, in the open area's `AreaSettings.camera`, so each area
         * has its own and nothing is left outside the vault. Defaults if unset
         * or damaged.
         */
        fun choicesIn(vault: com.cairnlabs.core.engine.v2.UnlockedVaultV2): CameraChoices =
            vault.manifest.areaSettings?.camera?.let { decode(it) } ?: CameraChoices()

        /** Saves [choices] into the open area's settings (an index commit), keeping its other settings. Worker thread. */
        fun saveIn(vault: com.cairnlabs.core.engine.v2.UnlockedVaultV2, choices: CameraChoices) {
            val now = vault.manifest.areaSettings
            vault.setAreaSettings(
                com.cairnlabs.core.format.v2.AreaSettings(
                    camera = encode(choices),
                    gallerySort = now?.gallerySort ?: 0,
                    galleryFilter = now?.galleryFilter ?: 0,
                    backupReminderDays = now?.backupReminderDays ?: 0,
                ),
            )
        }

        const val PATH = "camera"
        const val TMP = "camera.tmp"
        private const val ROOT = ""
        const val SIZE = 20
        private val MAGIC = byteArrayOf(0x56, 0x43, 0x53) // "VCS"
        private const val VERSION: Byte = 1

        private const val HIGHEST_BACK = 1
        private const val HIGHEST_FRONT = 2
        private const val MIRROR_PHOTOS = 4
        private const val MIRROR_VIDEOS = 8
        private const val SELF_LIGHT = 16
        private const val SOUNDS = 32
        private const val LEVEL = 64
        private const val FPS60 = 128
        private const val STABILISED = 256
        private const val RECORD_SOUND = 512

        /** P34.3 (VAULT_FORMAT §17 log, 2026-12-17): set when the owner turned Doc scan's Auto scan off. */
        private const val AUTO_SCAN_OFF = 1024
        private const val ALL_FLAGS = 2047

        fun encode(c: CameraChoices): ByteArray {
            val out = ByteArray(SIZE)
            MAGIC.copyInto(out)
            out[3] = VERSION
            var flags = 0
            if (c.photo.highestBack) flags = flags or HIGHEST_BACK
            if (c.photo.highestFront) flags = flags or HIGHEST_FRONT
            if (c.photo.mirrorFront) flags = flags or MIRROR_PHOTOS
            if (c.video.mirrorFront) flags = flags or MIRROR_VIDEOS
            if (c.selfLight) flags = flags or SELF_LIGHT
            if (c.cameraSounds) flags = flags or SOUNDS
            if (c.level) flags = flags or LEVEL
            if (c.video.fps60) flags = flags or FPS60
            if (c.video.stabilised) flags = flags or STABILISED
            if (c.sound) flags = flags or RECORD_SOUND
            if (!c.autoScan) flags = flags or AUTO_SCAN_OFF
            out[4] = flags.toByte()
            out[5] = (flags ushr 8).toByte()
            out[6] = c.photo.shutter.ordinal.toByte()
            out[7] = c.photo.jpegQuality.toByte()
            out[8] = c.ratio.ordinal.toByte()
            out[9] = c.grid.ordinal.toByte()
            out[10] = c.timer.seconds.toByte()
            out[11] = c.flash.ordinal.toByte()
            out[12] = c.focusTimeout.seconds.toByte()
            out[13] = c.video.quality.ordinal.toByte()
            val crc = Crc32.of(out, 0, 16)
            for (i in 0 until 4) out[16 + i] = (crc ushr (8 * i)).toByte()
            return out
        }

        fun decode(bytes: ByteArray): CameraChoices? {
            if (bytes.size != SIZE) return null
            for (i in MAGIC.indices) if (bytes[i] != MAGIC[i]) return null
            if (bytes[3] != VERSION) return null
            var crc = 0L
            for (i in 0 until 4) crc = crc or ((bytes[16 + i].toLong() and 0xFF) shl (8 * i))
            if (crc != Crc32.of(bytes, 0, 16)) return null
            if (bytes[14] != 0.toByte() || bytes[15] != 0.toByte()) return null
            fun u8(at: Int) = bytes[at].toInt() and 0xFF
            val flags = u8(4) or (u8(5) shl 8)
            if (flags and ALL_FLAGS.inv() != 0) return null
            val shutter = ShutterMode.entries.getOrNull(u8(6)) ?: return null
            val quality = u8(7).takeIf { it in PhotoOptions.MIN_JPEG_QUALITY..100 } ?: return null
            val ratio = PhotoRatio.entries.getOrNull(u8(8)) ?: return null
            val grid = GridKind.entries.getOrNull(u8(9)) ?: return null
            val timer = SelfTimer.entries.firstOrNull { it.seconds == u8(10) } ?: return null
            val flash = FlashMode.entries.getOrNull(u8(11)) ?: return null
            val focus = FocusTimeout.entries.firstOrNull { it.seconds == u8(12) } ?: return null
            val videoQuality = VideoQuality.entries.getOrNull(u8(13)) ?: return null
            fun on(bit: Int) = flags and bit != 0
            return CameraChoices(
                grid = grid,
                timer = timer,
                ratio = ratio,
                video = VideoOptions(fps60 = on(FPS60), stabilised = on(STABILISED), quality = videoQuality, mirrorFront = on(MIRROR_VIDEOS)),
                sound = on(RECORD_SOUND),
                flash = flash,
                photo = PhotoOptions(
                    shutter = shutter,
                    highestBack = on(HIGHEST_BACK),
                    highestFront = on(HIGHEST_FRONT),
                    jpegQuality = quality,
                    mirrorFront = on(MIRROR_PHOTOS),
                ),
                focusTimeout = focus,
                selfLight = on(SELF_LIGHT),
                cameraSounds = on(SOUNDS),
                level = on(LEVEL),
                autoScan = !on(AUTO_SCAN_OFF),
            )
        }
    }
}
