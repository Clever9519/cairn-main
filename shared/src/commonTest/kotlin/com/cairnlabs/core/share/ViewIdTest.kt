package com.cairnlabs.core.share

import com.cairnlabs.core.crypto.VaultCrypto
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** P12-8: the share chooser's id from libsodium. */
class ViewIdTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun bytesAreReadLittleEndianWithoutSignSpill() {
        assertEquals(0x0807060504030201L, ViewId.fromLittleEndian(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)))
        assertEquals(-1L, ViewId.fromLittleEndian(ByteArray(8) { -1 }))
        assertEquals(0xFFL, ViewId.fromLittleEndian(byteArrayOf(-1, 0, 0, 0, 0, 0, 0, 0)), "a high byte does not fill the rest")
        assertEquals(Long.MIN_VALUE, ViewId.fromLittleEndian(byteArrayOf(0, 0, 0, 0, 0, 0, 0, -128)))
    }

    @Test
    fun idsAreNeverZeroAndDiffer() {
        val ids = List(64) { ViewId.next() }
        ids.forEach { assertNotEquals(0L, it) }
        assertEquals(64, ids.toSet().size)
    }
}
