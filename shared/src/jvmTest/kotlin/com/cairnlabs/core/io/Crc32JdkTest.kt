package com.cairnlabs.core.io

import java.util.zip.CRC32
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** Our common CRC32 against the JDK's, which spec §0 names as the reference. */
class Crc32JdkTest {

    @Test
    fun matchesJavaUtilZipOnRandomInputs() {
        val random = Random(1)
        repeat(500) {
            val bytes = random.nextBytes(random.nextInt(0, 3000))
            val jdk = CRC32().apply { update(bytes) }.value
            assertEquals(jdk, Crc32.of(bytes), "length ${bytes.size}")
        }
    }
}
