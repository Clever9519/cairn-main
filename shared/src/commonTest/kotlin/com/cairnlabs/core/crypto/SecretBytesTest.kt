package com.cairnlabs.core.crypto

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SecretBytesTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun closeWipesTheUnderlyingArray() {
        // Holding the array the instance adopted is exactly what callers are
        // told not to do. It is done here because it is the only way to observe
        // the wipe from outside, which is the thing being tested.
        val backing = ByteArray(32) { 0x41 }
        val secret = SecretBytes.adopt(backing)

        assertTrue(backing.any { it != 0.toByte() }, "precondition")
        secret.close()
        assertContentEquals(ByteArray(32), backing, "close() must zero the bytes")
        assertTrue(secret.isClosed)
    }

    @Test
    fun closeIsIdempotent() {
        val secret = SecretBytes.random(32)
        secret.close()
        secret.close()
        assertTrue(secret.isClosed)
    }

    @Test
    fun useAfterCloseThrowsRatherThanReadingStaleKeyMaterial() {
        val secret = SecretBytes.random(32)
        secret.close()
        assertFailsWith<IllegalStateException> { secret.use { it.size } }
        assertFailsWith<IllegalStateException> { secret.copyToUnmanagedByteArray() }
    }

    @Test
    fun toStringNeverContainsTheBytes() {
        // CLAUDE.md rule 2 names logs and exception messages specifically. An
        // accidental "key is $key" must be harmless.
        val secret = SecretBytes.of(ByteArray(32) { 0x7F })
        val text = secret.toString()
        assertFalse(text.contains("7f", ignoreCase = true), "hex leaked: $text")
        assertFalse(text.contains("127"), "decimal leaked: $text")
        assertEquals("SecretBytes(size=32, closed=false)", text)
        secret.close()
        assertEquals("SecretBytes(size=32, closed=true)", secret.toString())
    }

    @Test
    fun ofCopiesSoTheCallerKeepsOwnership() {
        val source = ByteArray(32) { 0x22 }
        val secret = SecretBytes.of(source)
        secret.close()
        assertTrue(source.all { it == 0x22.toByte() }, "of() must not wipe the caller's array")
    }

    @Test
    fun adoptTakesOwnership() {
        val source = ByteArray(32) { 0x22 }
        SecretBytes.adopt(source).close()
        assertContentEquals(ByteArray(32), source, "adopt() owns and wipes the array")
    }

    @Test
    fun contentEqualsComparesContentsAndNeverMatchesAClosedInstance() {
        val a = SecretBytes.of(ByteArray(32) { 5 })
        val b = SecretBytes.of(ByteArray(32) { 5 })
        val c = SecretBytes.of(ByteArray(32) { 6 })
        val shorter = SecretBytes.of(ByteArray(16) { 5 })

        assertTrue(a.contentEquals(b))
        assertFalse(a.contentEquals(c))
        assertFalse(a.contentEquals(shorter))

        b.close()
        assertFalse(a.contentEquals(b), "a closed instance must never compare equal")
        assertFalse(b.contentEquals(b))

        listOf(a, c, shorter).forEach { it.close() }
    }

    @Test
    fun equalsAndHashCodeRefuseToAnswer() {
        // Deliberate: `==` on a key would silently answer the wrong question,
        // and hashCode would put information about the contents into a structure
        // nothing wipes. A loud failure is better than either.
        val secret = SecretBytes.random(32)
        assertFailsWith<UnsupportedOperationException> { secret == secret }
        assertFailsWith<UnsupportedOperationException> { secret.hashCode() }
        secret.close()
    }

    @Test
    fun randomIsTheRequestedSizeAndNotRepeated() {
        val a = SecretBytes.random(32)
        val b = SecretBytes.random(32)
        assertEquals(32, a.size)
        assertFalse(a.contentEquals(b))
        a.close()
        b.close()
    }

    @Test
    fun zeroesStartsZeroAndCanBeFilledInPlace() {
        val secret = SecretBytes.zeroes(32)
        secret.use { assertContentEquals(ByteArray(32), it) }
        secret.use { it.fill(3) }
        secret.use { assertContentEquals(ByteArray(32) { 3 }, it) }
        secret.close()
    }
}
