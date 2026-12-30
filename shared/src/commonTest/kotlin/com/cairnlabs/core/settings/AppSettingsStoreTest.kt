package com.cairnlabs.core.settings

import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P5.4 decision 1: `<filesDir>/settings`. */
class AppSettingsStoreTest {

    @Test
    fun absentReadsAsTheDefaults() {
        val s = AppSettingsStore(MemoryFileSystem()).read()
        assertEquals(AppSettings(), s)
        assertEquals(2, s.idleMinutes)
        assertEquals(true, s.showPatternTrail)
        assertEquals(false, s.autoWipe)
    }

    @Test
    fun everyCombinationRoundTrips() {
        val fs = MemoryFileSystem()
        val store = AppSettingsStore(fs)
        for (idle in AppSettings.IDLE_CHOICES) for (trail in listOf(true, false)) for (wipe in listOf(true, false)) for (disarmed in listOf(true, false)) for (maker in listOf(true, false)) {
            val s = AppSettings(idle, trail, wipe, disarmed, maker)
            store.write(s)
            assertEquals(s, store.read())
        }
        assertEquals(listOf(AppSettingsStore.PATH), fs.allFiles(), "outside vault/, and the temp file is gone")
    }

    @Test
    fun damageReadsAsTheDefaultsSoItCanNeverArmTheWipe() {
        val good = AppSettingsStore.encode(AppSettings(idleMinutes = 10, autoWipe = true))
        for (i in good.indices) for (bit in 0 until 8) {
            val bad = good.copyOf().also { it[i] = (it[i].toInt() xor (1 shl bit)).toByte() }
            val fs = MemoryFileSystem()
            fs.writeDurably(AppSettingsStore.PATH, bad)
            val read = AppSettingsStore(fs).read()
            assertEquals(AppSettings(), read, "byte $i bit $bit")
            assertFalse(read.autoWipe)
        }
        val fs = MemoryFileSystem()
        fs.writeDurably(AppSettingsStore.PATH, good.copyOf(15))
        assertEquals(AppSettings(), AppSettingsStore(fs).read(), "wrong size")
    }

    @Test
    fun deleteRemovesIt() {
        val fs = MemoryFileSystem()
        AppSettingsStore(fs).write(AppSettings(autoWipe = true))
        AppSettingsStore(fs).delete()
        assertEquals(emptyList(), fs.allFiles())
    }

    @Test
    fun onlyTheOfferedIdleTimesExist() {
        assertFailsWith<IllegalArgumentException> { AppSettings(idleMinutes = 3) }
        assertEquals(300_000L, AppSettings(idleMinutes = 5).idleTimeoutMs)
    }

    @Test
    fun theNoteBeforeThePhoneCameraIsShownByDefaultAndHiddenByFlagBit6() {
        assertFalse(AppSettings().hidePhoneCameraNote, "shown until the owner says otherwise")
        val bytes = AppSettingsStore.encode(AppSettings(hidePhoneCameraNote = true, showPatternTrail = false))
        assertEquals(64, bytes[5].toInt(), "spec v2 §17: bit 6")
        val other = AppSettingsStore.encode(AppSettings(showPatternTrail = false))
        for (i in 0 until 5) assertEquals(other[i], bytes[i], "only the flags byte and the CRC differ")
        val fs = MemoryFileSystem()
        val store = AppSettingsStore(fs)
        store.write(AppSettings(autoWipe = true, hidePhoneCameraNote = true))
        assertEquals(AppSettings(autoWipe = true, hidePhoneCameraNote = true), store.read(), "bit 6 beside the others")
        // Every bit of byte 5 is defined now: bit 4 the shuffled keypad (P15.5), bit 5 the panic lock (P15.6).
        for (bit in listOf(16, 32)) {
            val ok = AppSettingsStore.encode(AppSettings()).also {
                it[5] = (it[5].toInt() or bit).toByte()
                val crc = com.cairnlabs.core.io.Crc32.of(it, 0, 12)
                for (i in 0 until 4) it[12 + i] = (crc ushr (8 * i)).toByte()
            }
            assertTrue(AppSettingsStore.decode(ok) != null, "flag $bit is defined")
        }
    }

    /** P15.6 (plan D6, spec v2 §17): panic lock is bit 5 of byte 5, off by default, beside the other bits. */
    @Test
    fun thePanicLockIsOffByDefaultAndStoredInFlagBit5() {
        assertFalse(AppSettings().panicLock, "a shake or a face-down phone locks nothing until the owner says so")
        val bytes = AppSettingsStore.encode(AppSettings(panicLock = true))
        assertEquals(32 or 1, bytes[5].toInt() and 0xFF, "bit 5 beside the pattern trail")
        val other = AppSettingsStore.encode(AppSettings())
        for (i in 0 until 5) assertEquals(other[i], bytes[i], "only the flags byte and the CRC differ")
        for (i in 6 until 12) assertEquals(other[i], bytes[i])
        val fs = MemoryFileSystem()
        val store = AppSettingsStore(fs)
        for (panic in listOf(true, false)) for (shuffle in listOf(true, false)) for (lock in listOf(true, false)) {
            val x = AppSettings(panicLock = panic, shuffleKeypad = shuffle, lockdownPending = lock, pinAfterRestart = true, lastSecretUnlockBoot = 9)
            store.write(x)
            assertEquals(x, store.read())
        }
        // A version 1 file never had it: a set bit 5 there is damage, read as the defaults.
        val v1 = versionOne(idle = 2, flags = 1 or 32)
        val f1 = MemoryFileSystem()
        f1.writeDurably(AppSettingsStore.PATH, v1)
        assertEquals(AppSettings(), AppSettingsStore(f1).read())
    }

    @Test
    fun theDroppedMakerDataBitIsWrittenZero() {
        // P21.21: "Remove camera maker data" is gone; bit 3 is never written.
        assertEquals(0, AppSettingsStore.encode(AppSettings(showPatternTrail = false))[5].toInt() and 8)
    }

    /** P15.3 (plan D6, spec v2 §17): version 2, sixteen bytes; bit 7, byte 6 bit 0 and the boot count at 8 to 11. */
    @Test
    fun versionTwoHoldsLockdownTheRestartRuleAndTheBootCountAndAllRoundTrip() {
        val none = AppSettings()
        assertFalse(none.lockdownPending)
        assertFalse(none.pinAfterRestart)
        assertEquals(0L, none.lastSecretUnlockBoot)
        val plain = AppSettingsStore.encode(none)
        assertEquals(16, plain.size)
        assertEquals(2, plain[3].toInt(), "version 2")
        val s = AppSettings(lockdownPending = true, pinAfterRestart = true, lastSecretUnlockBoot = 0xA1B2C3D4L, autoWipe = true)
        val bytes = AppSettingsStore.encode(s)
        assertEquals(128 or 2 or 1, bytes[5].toInt() and 0xFF, "bit 7 beside the auto-wipe bit and the pattern trail")
        assertEquals(1, bytes[6].toInt(), "byte 6 bit 0")
        assertEquals(0, bytes[7].toInt())
        assertEquals(listOf(0xD4, 0xC3, 0xB2, 0xA1), (8 until 12).map { bytes[it].toInt() and 0xFF }, "the boot count, little-endian")
        val fs = MemoryFileSystem()
        val store = AppSettingsStore(fs)
        for (lock in listOf(true, false)) for (pin in listOf(true, false)) for (boot in listOf(0L, 1L, 4_000_000_000L, 0xFFFF_FFFFL)) {
            val x = AppSettings(lockdownPending = lock, pinAfterRestart = pin, lastSecretUnlockBoot = boot, hidePhoneCameraNote = true)
            store.write(x)
            assertEquals(x, store.read())
        }
        assertEquals(listOf(AppSettingsStore.PATH), fs.allFiles())
        assertFailsWith<IllegalArgumentException> { AppSettings(lastSecretUnlockBoot = 0x1_0000_0000L) }
        assertFailsWith<IllegalArgumentException> { AppSettings(lastSecretUnlockBoot = -1) }
    }

    private fun versionOne(idle: Int, flags: Int, byte6: Int = 0): ByteArray = ByteArray(12).also {
        it[0] = 0x56; it[1] = 0x53; it[2] = 0x54; it[3] = 1
        it[4] = idle.toByte(); it[5] = flags.toByte(); it[6] = byte6.toByte()
        val crc = com.cairnlabs.core.io.Crc32.of(it, 0, 8)
        for (i in 0 until 4) it[8 + i] = (crc ushr (8 * i)).toByte()
    }

    /** A twelve-byte version 1 file, as P8.17 wrote it, still reads, with the three new settings at their defaults. */
    @Test
    fun aVersionOneFileStillReadsWithTheNewSettingsAtTheirDefaults() {
        val fs = MemoryFileSystem()
        fs.writeDurably(AppSettingsStore.PATH, versionOne(idle = 10, flags = 1 or 2 or 8 or 64))
        val read = AppSettingsStore(fs).read()
        assertEquals(AppSettings(idleMinutes = 10, showPatternTrail = true, autoWipe = true, hidePhoneCameraNote = true), read)
        assertFalse(read.lockdownPending)
        assertFalse(read.pinAfterRestart)
        assertEquals(0L, read.lastSecretUnlockBoot)
        // The next write is version 2, and keeps what version 1 held.
        AppSettingsStore(fs).write(read.copy(pinAfterRestart = true))
        assertEquals(16, fs.readBytes(AppSettingsStore.PATH).size)
        assertEquals(read.copy(pinAfterRestart = true), AppSettingsStore(fs).read())
        // Bit 7 and byte 6 did not exist in version 1: a version 1 file carrying either is damaged, so the defaults.
        fs.writeDurably(AppSettingsStore.PATH, versionOne(idle = 10, flags = 1 or 128))
        assertEquals(AppSettings(), AppSettingsStore(fs).read())
        fs.writeDurably(AppSettingsStore.PATH, versionOne(idle = 10, flags = 1, byte6 = 1))
        assertEquals(AppSettings(), AppSettingsStore(fs).read())
    }

    /** Damage to a version 2 file never turns anything on: every single flipped bit reads as the defaults. */
    @Test
    fun damageToAVersionTwoFileReadsAsTheDefaultsWhateverItHeld() {
        val good = AppSettingsStore.encode(AppSettings(lockdownPending = true, pinAfterRestart = true, lastSecretUnlockBoot = 77, idleMinutes = 5))
        for (i in good.indices) for (bit in 0 until 8) {
            val bad = good.copyOf().also { it[i] = (it[i].toInt() xor (1 shl bit)).toByte() }
            val fs = MemoryFileSystem()
            fs.writeDurably(AppSettingsStore.PATH, bad)
            assertEquals(AppSettings(), AppSettingsStore(fs).read(), "byte $i bit $bit")
        }
        for (size in listOf(0, 3, 11, 12, 15, 17)) {
            val fs = MemoryFileSystem()
            fs.writeDurably(AppSettingsStore.PATH, good.copyOf(size))
            assertEquals(AppSettings(), AppSettingsStore(fs).read(), "size $size")
        }
        // Reserved bits with a good CRC are still refused (byte 6 bit 7, byte 7; P21.20 took byte 6 bit 1).
        for ((at, value) in listOf(6 to 128, 7 to 1)) {
            val bad = good.copyOf().also {
                it[at] = (it[at].toInt() or value).toByte()
                val crc = com.cairnlabs.core.io.Crc32.of(it, 0, 12)
                for (i in 0 until 4) it[12 + i] = (crc ushr (8 * i)).toByte()
            }
            val fs = MemoryFileSystem()
            fs.writeDurably(AppSettingsStore.PATH, bad)
            assertEquals(AppSettings(), AppSettingsStore(fs).read(), "reserved byte $at")
        }
    }

    /** P17.5 (plan E4, spec v2 §17): unlock history is byte 6 bit 6, off by default, beside the restart rule. */
    @Test
    fun unlockHistoryIsOffByDefaultAndStoredInByte6Bit6() {
        assertFalse(AppSettings().unlockHistory, "nothing is recorded until the owner says so")
        val on = AppSettingsStore.encode(AppSettings(unlockHistory = true))
        assertEquals(64, on[6].toInt() and 0xFF, "bit 6 of byte 6")
        val off = AppSettingsStore.encode(AppSettings())
        assertEquals(0, off[6].toInt())
        for (i in listOf(0, 1, 2, 3, 4, 5, 7, 8, 9, 10, 11)) assertEquals(off[i], on[i], "only byte 6 and the CRC differ ($i)")
        assertEquals(64 or 1, AppSettingsStore.encode(AppSettings(unlockHistory = true, pinAfterRestart = true))[6].toInt() and 0xFF, "beside bit 0")
        val fs = MemoryFileSystem()
        val store = AppSettingsStore(fs)
        for (history in listOf(true, false)) for (restart in listOf(true, false)) for (panic in listOf(true, false)) {
            val x = AppSettings(unlockHistory = history, pinAfterRestart = restart, panicLock = panic, lastSecretUnlockBoot = 5)
            store.write(x)
            assertEquals(x, store.read())
        }
        // Bit 7 stays refused (P21.20 took bit 1), and so does a choice (bits 3 to 5) while bit 2 is off (P17.4); a version 1 file never had byte 6's flags.
        for (bit in listOf(128, 8, 16, 32, 2 or 128)) {
            val bad = on.copyOf().also {
                it[6] = (it[6].toInt() or bit).toByte()
                val crc = com.cairnlabs.core.io.Crc32.of(it, 0, 12)
                for (i in 0 until 4) it[12 + i] = (crc ushr (8 * i)).toByte()
            }
            val f = MemoryFileSystem()
            f.writeDurably(AppSettingsStore.PATH, bad)
            assertEquals(AppSettings(), AppSettingsStore(f).read(), "byte 6 bits $bit")
        }
        val v1 = versionOne(idle = 2, flags = 1, byte6 = 64)
        val f1 = MemoryFileSystem()
        f1.writeDurably(AppSettingsStore.PATH, v1)
        assertEquals(AppSettings(), AppSettingsStore(f1).read(), "a version 1 file with it set is damage")
    }
}
