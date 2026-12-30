package com.cairnlabs.core.unlock

import com.cairnlabs.core.crypto.VaultCrypto
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P5.1: the buffer the pads write into, and spec §3.2's encoding. */
class SecretEntryTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun aPatternIsItsDotIndicesOneByteEachInTheOrderTouched() {
        val entry = SecretEntry.pattern()
        for (dot in intArrayOf(6, 3, 0, 4, 8)) assertTrue(entry.appendDot(dot))
        val secret = entry.take()
        secret.use { assertContentEquals(byteArrayOf(6, 3, 0, 4, 8), it) }
        secret.close()
    }

    @Test
    fun aPinIsItsDigitsAsAscii() {
        val entry = SecretEntry.pin()
        for (d in intArrayOf(0, 1, 9, 8, 2, 7, 5, 0)) assertTrue(entry.appendDigit(d))
        val secret = entry.take()
        secret.use { assertContentEquals("01982750".encodeToByteArray(), it) }
        secret.close()
    }

    @Test
    fun theTwoEncodingsCannotCollide() {
        // Spec §3.2: 0x00–0x08 against 0x30–0x39.
        val pattern = SecretEntry.pattern().apply { for (d in 0..8) appendDot(d) }.take()
        val pin = SecretEntry.pin().apply { for (d in 0..9) appendDigit(d) }.take()
        pattern.use { bytes -> assertTrue(bytes.all { it in 0..8 }) }
        pin.use { bytes -> assertTrue(bytes.all { it in 0x30..0x39 }) }
        pattern.close()
        pin.close()
    }

    @Test
    fun aDotCannotBeUsedTwiceAndNineIsTheMost() {
        val entry = SecretEntry.pattern()
        assertTrue(entry.appendDot(4))
        assertFalse(entry.appendDot(4))
        assertEquals(1, entry.length)
        for (d in 0..8) entry.appendDot(d)
        assertEquals(9, entry.length)
        assertTrue(entry.isFull)
        assertFailsWith<IllegalArgumentException> { entry.appendDot(9) }
    }

    @Test
    fun aPinStopsAtSixteenDigits() {
        val entry = SecretEntry.pin()
        repeat(16) { assertTrue(entry.appendDigit(7)) }
        assertFalse(entry.appendDigit(7))
        assertEquals(16, entry.length)
    }

    @Test
    fun takeCopiesExactlyWhatWasEnteredAndLeavesTheEntry() {
        val entry = SecretEntry.pin()
        repeat(6) { entry.appendDigit(it) }
        val secret = entry.take()
        assertEquals(6, secret.size)
        assertEquals(6, entry.length, "the pattern pad keeps drawing it until the next touch")
        secret.close()
        entry.peek { bytes, length ->
            assertEquals(6, length)
            assertEquals('0'.code.toByte(), bytes[0], "closing the copy must not touch the entry")
        }
    }

    @Test
    fun clearAndRemoveLastZeroTheBytes() {
        val entry = SecretEntry.pin()
        repeat(8) { entry.appendDigit(9) }
        entry.removeLast()
        entry.peek { bytes, length ->
            assertEquals(7, length)
            assertEquals(0, bytes[7].toInt(), "the removed digit is zeroed")
        }
        entry.clear()
        entry.peek { bytes, length ->
            assertEquals(0, length)
            assertTrue(bytes.all { it == 0.toByte() }, "clear() wipes the whole buffer")
        }
        assertTrue(entry.appendDigit(1), "still usable after clear()")
    }

    @Test
    fun closeWipesAndRefusesFurtherUse() {
        val entry = SecretEntry.pattern()
        entry.appendDot(2)
        var buffer: ByteArray? = null
        entry.peek { bytes, _ -> buffer = bytes } // kept only to observe the wipe
        entry.close()
        entry.close()
        assertTrue(buffer!!.all { it == 0.toByte() })
        assertFailsWith<IllegalStateException> { entry.take() }
        assertFailsWith<IllegalStateException> { entry.appendDot(3) }
    }

    @Test
    fun aPinIsNeverReadBackForDisplay() {
        val entry = SecretEntry.pin()
        entry.appendDigit(5)
        assertFailsWith<IllegalStateException> { entry.dotAt(0) }
        assertFailsWith<IllegalStateException> { entry.appendDot(0) }
        assertFailsWith<IllegalStateException> { SecretEntry.pattern().appendDigit(0) }
    }

    @Test
    fun toStringNeverContainsTheSecret() {
        val entry = SecretEntry.pin()
        for (d in intArrayOf(4, 2, 4, 2, 4, 2)) entry.appendDigit(d)
        val text = entry.toString()
        assertFalse(text.contains("42"))
        assertEquals("SecretEntry(kind=PIN, length=6, closed=false)", text)
    }

    @Test
    fun takingNothingIsAnError() {
        assertFailsWith<IllegalStateException> { SecretEntry.pattern().take() }
    }
}
