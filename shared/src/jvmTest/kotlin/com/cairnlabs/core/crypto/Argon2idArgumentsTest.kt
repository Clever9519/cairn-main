package com.cairnlabs.core.crypto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame

/**
 * The `crypto_pwhash` argument list, on both `size_t` widths.
 *
 * JNA sizes each native argument from its Kotlin type, so the type of each
 * element *is* the native layout. These tests pin it for 32-bit ABIs without a
 * 32-bit machine. They do not prove a 32-bit phone runs it — P4.1's
 * instrumented test on a 32-bit ABI does that. See the docs on [Argon2id].
 *
 * jvmTest rather than commonTest because [Argon2id.pwhashArguments] lives in
 * the JNA source set, which commonTest cannot see.
 */
class Argon2idArgumentsTest {

    private val out = ByteArray(32)
    private val password = byteArrayOf(0, 1, 2, 5, 8, 7)
    private val salt = ByteArray(VaultCrypto.SALT_BYTES) { it.toByte() }

    private fun arguments(sizeTBytes: Int, memLimit: Long = VaultCrypto.MEMLIMIT_MAX) =
        Argon2id.pwhashArguments(
            out = out,
            password = password,
            salt = salt,
            opsLimit = 3L,
            memLimit = memLimit,
            algorithm = 2,
            sizeTBytes = sizeTBytes,
        )

    @Test
    fun memlimitIsAnIntWhenSizeTIsFourBytes() {
        val memLimit = assertIs<Int>(arguments(sizeTBytes = 4)[6])
        assertEquals(VaultCrypto.MEMLIMIT_MAX.toInt(), memLimit)
    }

    @Test
    fun memlimitIsALongWhenSizeTIsEightBytes() {
        val memLimit = assertIs<Long>(arguments(sizeTBytes = 8)[6])
        assertEquals(VaultCrypto.MEMLIMIT_MAX, memLimit)
    }

    /**
     * Everything except memlimit is the same on both widths: the three
     * `unsigned long long` arguments are 8 bytes on every ABI, and `alg` is a
     * C `int`.
     */
    @Test
    fun otherArgumentsAreTheSameOnBothWidths() {
        for (width in listOf(4, 8)) {
            val args = arguments(sizeTBytes = width)
            assertEquals(8, args.size)
            assertSame(out, args[0])
            assertEquals(32L, assertIs<Long>(args[1]))
            assertSame(password, args[2])
            assertEquals(6L, assertIs<Long>(args[3]))
            assertSame(salt, args[4])
            assertEquals(3L, assertIs<Long>(args[5]))
            assertEquals(2, assertIs<Int>(args[7]))
        }
    }

    @Test
    fun everyMemoryRungFitsA32BitSizeT() {
        for (memLimit in Argon2idCalibrator.MEMORY_LADDER) {
            assertEquals(memLimit.toInt(), arguments(sizeTBytes = 4, memLimit = memLimit)[6])
        }
    }

    /** A truncated memlimit would run Argon2id at a cost the header does not name. */
    @Test
    fun memlimitTooLargeForA32BitSizeTIsRefused() {
        assertFailsWith<IllegalArgumentException> {
            arguments(sizeTBytes = 4, memLimit = Int.MAX_VALUE.toLong() + 1)
        }
    }

    @Test
    fun unknownSizeTWidthIsRefused() {
        assertFailsWith<IllegalStateException> { arguments(sizeTBytes = 2) }
    }
}
