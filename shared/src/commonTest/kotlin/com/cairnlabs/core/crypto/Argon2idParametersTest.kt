package com.cairnlabs.core.crypto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Argon2idParametersTest {

    @Test
    fun theDefaultIsSixtyFourMiBAndThreePasses() {
        assertEquals(67_108_864L, Argon2idParameters.DEFAULT.memLimit)
        assertEquals(3L, Argon2idParameters.DEFAULT.opsLimit)
    }

    @Test
    fun theFloorIsNineteenMiBAndTwoPasses() {
        assertEquals(19_922_944L, Argon2idParameters.FLOOR.memLimit)
        assertEquals(2L, Argon2idParameters.FLOOR.opsLimit)
    }

    @Test
    fun outOfBoundsParametersCannotBeConstructedAtAll() {
        // Not merely rejected where they are used. Spec §2.1's bounds are a
        // format constraint, so a value outside them must not exist as an
        // object that could later be written into a header.
        assertFailsWith<IllegalArgumentException>("above the ceiling") {
            Argon2idParameters(3, VaultCrypto.MEMLIMIT_MAX + 1)
        }
        assertFailsWith<IllegalArgumentException>("below the floor") {
            Argon2idParameters(3, VaultCrypto.MEMLIMIT_MIN - 1)
        }
        assertFailsWith<IllegalArgumentException>("4 GiB") {
            Argon2idParameters(3, 4L * 1024 * 1024 * 1024)
        }
        assertFailsWith<IllegalArgumentException>("one pass") {
            Argon2idParameters(1, VaultCrypto.MEMLIMIT_MAX)
        }
        assertFailsWith<IllegalArgumentException>("zero passes") {
            Argon2idParameters(0, VaultCrypto.MEMLIMIT_MAX)
        }
        assertFailsWith<IllegalArgumentException>("absurd passes") {
            Argon2idParameters(Argon2idParameters.MAX_OPSLIMIT + 1, VaultCrypto.MEMLIMIT_MAX)
        }
    }

    @Test
    fun theBoundsThemselvesAreConstructible() {
        Argon2idParameters(VaultCrypto.OPSLIMIT_MIN, VaultCrypto.MEMLIMIT_MIN)
        Argon2idParameters(Argon2idParameters.MAX_OPSLIMIT, VaultCrypto.MEMLIMIT_MAX)
    }

    @Test
    fun toStringCarriesNoSecretsAndReadsInMiB() {
        val text = Argon2idParameters.DEFAULT.toString()
        assertTrue(text.contains("64 MiB"), text)
        assertTrue(text.contains("passes=3"), text)
    }

    @Test
    fun theDefaultIsAlsoTheMemoryCeiling() {
        // Spec §2.1 makes 64 MiB a ceiling rather than a default, so these two
        // being equal is load-bearing: calibration can only move down from here.
        assertEquals(VaultCrypto.MEMLIMIT_MAX, Argon2idParameters.DEFAULT.memLimit)
        assertFalse(
            Argon2idParameters.DEFAULT.memLimit < VaultCrypto.MEMLIMIT_MAX,
            "if the default were below the ceiling, calibration could raise it",
        )
    }
}
